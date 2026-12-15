from __future__ import annotations

import json
import weakref
from datetime import UTC, datetime, timedelta
from uuid import UUID

import pytest
from jsonschema import Draft202012Validator, FormatChecker

from senso_emulator.__main__ import main
from senso_emulator.config import EmulatorConfig, parse_args
from senso_emulator.flood import run_flood
from senso_emulator.mqtt_transport import MqttTransportError


class FakeTime:
    def __init__(self) -> None:
        self.now = 0.0
        self.sleeps: list[float] = []

    def monotonic(self) -> float:
        return self.now

    def sleep(self, seconds: float) -> None:
        self.sleeps.append(seconds)
        self.now += seconds

    def utc(self) -> datetime:
        return datetime(2026, 1, 1, tzinfo=UTC) + timedelta(seconds=self.now)


class FakeTransport:
    def __init__(self, config, will) -> None:
        self.will = will
        self.calls = []
        self.messages = []
        self.fail_at = None
        self.delay = 0.0
        self.timer = None

    def connect(self) -> None:
        self.calls.append("connect")

    def publish(self, message) -> int:
        self.messages.append(message)
        self.calls.append(message.document["type"])
        if self.fail_at == len(self.messages):
            raise MqttTransportError("unconfirmed")
        if self.timer and message.document["type"] == "TELEMETRY":
            self.timer.now += self.delay
        return len(self.messages)

    def disconnect_gracefully(self) -> None:
        self.calls.append("disconnect")

    def abort(self) -> None:
        self.calls.append("abort")


@pytest.fixture
def setup_flood():
    timer = FakeTime()
    config = EmulatorConfig("localhost", 1883, "gw-test-01", "secret")
    fake = FakeTransport(config, None)
    fake.timer = timer

    def factory(config, will):
        fake.will = will
        return fake

    kwargs = dict(
        transport_factory=factory,
        clock=timer.utc,
        monotonic=timer.monotonic,
        sleeper=timer.sleep,
    )
    return config, fake, timer, kwargs


@pytest.mark.parametrize(
    "arguments", [[], ["--messages", "1", "--rate", "1"], ["--messages", "100000", "--rate", "100"]]
)
def test_flood_cli_limits(arguments):
    args = parse_args(["flood", *arguments])
    assert 1 <= args.messages <= 100000
    assert 1 <= args.rate <= 100
    if not arguments:
        assert (args.messages, args.rate) == (100, 10)


@pytest.mark.parametrize(
    "option,value",
    [
        ("--messages", "0"),
        ("--messages", "100001"),
        ("--rate", "0"),
        ("--rate", "101"),
        ("--rate", "1.5"),
        ("--messages", "abc"),
    ],
)
def test_flood_cli_rejects_invalid(option, value):
    with pytest.raises(SystemExit) as exc:
        parse_args(["flood", option, value])
    assert exc.value.code == 2


def test_flood_session_contracts(
    setup_flood, envelope_schema, gateway_status_schema, device_inventory_schema, telemetry_schema
):
    config, fake, timer, kwargs = setup_flood
    stats = run_flood(config, 3, 10, **kwargs)
    documents = [m.document for m in fake.messages]
    assert fake.calls == [
        "connect",
        "GATEWAY_STATUS",
        "DEVICE_INVENTORY",
        "TELEMETRY",
        "TELEMETRY",
        "TELEMETRY",
        "GATEWAY_STATUS",
        "disconnect",
    ]
    assert [d["seq"] for d in documents] == list(range(6))
    assert len({d["bootId"] for d in documents}) == 1
    assert fake.will.document["bootId"] == documents[0]["bootId"]
    assert fake.will.document["payload"]["state"] == "OFFLINE"
    assert fake.will.qos == 1 and fake.will.retain
    ids = [UUID(d["messageId"]) for d in documents]
    assert len(set(ids)) == 6 and all(i.version == 7 for i in ids)
    assert [m.retain for m in fake.messages] == [True, False, False, False, False, True]
    assert all(m.qos == 1 for m in fake.messages)
    assert [m.topic.rsplit("/", 1)[-1] for m in fake.messages] == [
        "status",
        "events",
        "telemetry",
        "telemetry",
        "telemetry",
        "status",
    ]
    schemas = [
        gateway_status_schema,
        device_inventory_schema,
        telemetry_schema,
        telemetry_schema,
        telemetry_schema,
        gateway_status_schema,
    ]
    for m, schema in zip(fake.messages, schemas, strict=True):
        Draft202012Validator(envelope_schema, format_checker=FormatChecker()).validate(m.document)
        Draft202012Validator(schema, format_checker=FormatChecker()).validate(m.document["payload"])
        assert json.loads(m.payload) == m.document
    ts = [d["payload"]["samples"][0]["ts"] for d in documents[2:-1]]
    assert len(set(ts)) == 3 and ts == sorted(ts)
    assert all(datetime.fromisoformat(value) <= timer.utc() for value in ts)
    assert (stats.requested, stats.attempted, stats.confirmed, stats.errors) == (3, 3, 3, 0)
    assert timer.sleeps == pytest.approx([0.1, 0.1])


def test_slow_puback_no_catchup(setup_flood):
    config, fake, timer, kwargs = setup_flood
    fake.delay = 0.2
    stats = run_flood(config, 3, 10, **kwargs)
    assert timer.sleeps == []
    assert stats.actual_rate == pytest.approx(5)


@pytest.mark.parametrize("fail_at", [1, 2, 3, 4, 5, 6])
def test_publish_error_aborts_and_reports(setup_flood, fail_at, caplog):
    caplog.set_level("INFO", logger="senso_emulator.flood")
    config, fake, _, kwargs = setup_flood
    fake.fail_at = fail_at
    with pytest.raises(MqttTransportError, match="unconfirmed"):
        run_flood(config, 3, 10, **kwargs)
    assert fake.calls[-1] == "abort"
    assert "disconnect" not in fake.calls
    assert "requested=3" in caplog.text


def test_stalled_clock_is_bounded(setup_flood):
    config, fake, timer, kwargs = setup_flood
    kwargs["clock"] = lambda: datetime(2026, 1, 1, tzinfo=UTC)
    with pytest.raises(MqttTransportError, match="clock did not advance"):
        run_flood(config, 2, 10, **kwargs)
    assert len(timer.sleeps) == 100
    assert fake.calls[-1] == "abort"


def test_backwards_clock_is_bounded(setup_flood):
    config, fake, timer, kwargs = setup_flood
    values = iter([datetime(2026, 1, 1, tzinfo=UTC)] * 4)
    last = datetime(2025, 1, 1, tzinfo=UTC)
    kwargs["clock"] = lambda: next(values, last)
    with pytest.raises(MqttTransportError, match="clock did not advance"):
        run_flood(config, 2, 10, **kwargs)
    assert fake.calls[-1] == "abort"
    assert len(timer.sleeps) <= 100


def test_ctrl_c_aborts_and_cli_returns_130(setup_flood, monkeypatch, caplog):
    caplog.set_level("INFO", logger="senso_emulator.flood")
    config, fake, _, kwargs = setup_flood

    def interrupt(_message):
        raise KeyboardInterrupt

    fake.publish = interrupt
    with pytest.raises(KeyboardInterrupt):
        run_flood(config, 3, 10, **kwargs)
    assert fake.calls[-1] == "abort"
    assert "requested=3" in caplog.text
    monkeypatch.setenv("SENSO_EMULATOR_PASSWORD", "secret")
    monkeypatch.setattr("senso_emulator.__main__.run_flood", lambda *_: interrupt(None))
    assert main(["flood"]) == 130


@pytest.mark.parametrize("stage", ["connect", "disconnect_gracefully"])
def test_session_failure_preserves_original_error(setup_flood, stage, caplog):
    config, fake, _, kwargs = setup_flood
    caplog.set_level("INFO", logger="senso_emulator.flood")

    def fail():
        raise MqttTransportError("original")

    def fail_abort():
        raise RuntimeError("cleanup")

    setattr(fake, stage, fail)
    fake.abort = fail_abort
    with pytest.raises(MqttTransportError, match="original"):
        run_flood(config, 2, 10, **kwargs)
    assert "cleanup failed" in caplog.text
    assert "requested=2" in caplog.text


def test_interrupt_during_telemetry_reports_partial_statistics(setup_flood, caplog):
    config, fake, _, kwargs = setup_flood
    caplog.set_level("INFO", logger="senso_emulator.flood")
    publish = fake.publish

    def interrupt(message):
        if message.document["seq"] == 3:
            raise KeyboardInterrupt
        return publish(message)

    fake.publish = interrupt
    with pytest.raises(KeyboardInterrupt):
        run_flood(config, 3, 10, **kwargs)
    assert "attempted=2 confirmed=1 errors=0" in caplog.text
    assert fake.calls[-1] == "abort"


def test_runner_does_not_retain_published_messages(setup_flood):
    config, fake, _, kwargs = setup_flood
    references = []

    def publish(message):
        references.append(weakref.ref(message))
        assert sum(ref() is not None for ref in references) <= 2
        return 1

    fake.publish = publish
    result = run_flood(config, 1000, 100, **kwargs)
    assert result.confirmed == 1000
    assert all(ref() is None for ref in references)
