from __future__ import annotations

import logging
import random
import time
from collections.abc import Callable
from dataclasses import dataclass
from datetime import UTC, datetime
from uuid import uuid4

from uuid6 import uuid7

from senso_emulator.config import EmulatorConfig
from senso_emulator.messages import (
    OutboundMessage,
    build_device_inventory,
    build_gateway_status,
    build_telemetry,
    format_utc_milliseconds,
)
from senso_emulator.mqtt_transport import MqttTransport, MqttTransportError
from senso_emulator.simulation import build_device_plan, generate_telemetry_samples

LOGGER = logging.getLogger(__name__)
_CLOCK_CHECKS = 100
_CLOCK_WAIT = 0.001


@dataclass
class FloodStats:
    requested: int
    target_rate: int
    attempted: int = 0
    confirmed: int = 0
    errors: int = 0
    elapsed: float = 0.0

    @property
    def actual_rate(self) -> float:
        return self.confirmed / self.elapsed if self.elapsed > 0 else 0.0


def run_flood(
    config: EmulatorConfig,
    messages: int,
    rate: int,
    *,
    transport_factory: Callable[[EmulatorConfig, OutboundMessage], MqttTransport] = MqttTransport,
    clock: Callable[[], datetime] | None = None,
    monotonic: Callable[[], float] | None = None,
    sleeper: Callable[[float], None] | None = None,
) -> FloodStats:
    if not 1 <= messages <= 100000 or not 1 <= rate <= 100:
        raise ValueError("invalid flood limits")
    clock = clock or (lambda: datetime.now(UTC))
    monotonic = monotonic or time.monotonic
    sleeper = sleeper or time.sleep
    stats = FloodStats(requested=messages, target_rate=rate)
    boot_id = str(uuid4())
    devices = build_device_plan(2, 0).inventory
    rng = random.Random(0)
    stage = "initialization"
    started: float | None = None
    transport: MqttTransport | None = None
    try:
        will = build_gateway_status(
            gateway_id=config.gateway_id,
            boot_id=boot_id,
            state="OFFLINE",
            message_id=uuid7(),
            sent_at=clock(),
        )
        transport = transport_factory(config, will)
        stage = "connect"
        transport.connect()
        stage = "ONLINE"
        transport.publish(
            build_gateway_status(
                gateway_id=config.gateway_id,
                boot_id=boot_id,
                state="ONLINE",
                message_id=uuid7(),
                sent_at=clock(),
                seq=0,
                device_count=len(devices),
            )
        )
        stage = "DEVICE_INVENTORY"
        transport.publish(
            build_device_inventory(
                gateway_id=config.gateway_id,
                boot_id=boot_id,
                devices=devices,
                message_id=uuid7(),
                sent_at=clock(),
                seq=1,
            )
        )
        stage = "TELEMETRY"
        previous_ts: str | None = None
        previous_start: float | None = None
        for index in range(messages):
            if previous_start is not None:
                delay = previous_start + 1.0 / rate - monotonic()
                if delay > 0:
                    sleeper(delay)
            sampled_at = _next_timestamp(clock, sleeper, previous_ts)
            previous_ts = format_utc_milliseconds(sampled_at)
            message = build_telemetry(
                gateway_id=config.gateway_id,
                boot_id=boot_id,
                samples=generate_telemetry_samples(devices, sampled_at, rng),
                message_id=uuid7(),
                sent_at=sampled_at,
                seq=index + 2,
            )
            previous_start = monotonic()
            if started is None:
                started = previous_start
            stats.attempted += 1
            try:
                transport.publish(message)
            except MqttTransportError:
                stats.errors += 1
                raise
            stats.confirmed += 1
            stats.elapsed = max(0.0, monotonic() - started)
        stage = "OFFLINE"
        transport.publish(
            build_gateway_status(
                gateway_id=config.gateway_id,
                boot_id=boot_id,
                state="OFFLINE",
                message_id=uuid7(),
                sent_at=clock(),
                seq=messages + 2,
                device_count=len(devices),
            )
        )
        stage = "DISCONNECT"
        transport.disconnect_gracefully()
        return stats
    except BaseException:
        if started is not None and stage == "TELEMETRY":
            stats.elapsed = max(0.0, monotonic() - started)
        LOGGER.error("Flood session stopped at stage %s; delivery may be unconfirmed", stage)
        if transport is not None:
            try:
                transport.abort()
            except BaseException:
                LOGGER.warning("Flood abort cleanup failed")
        raise
    finally:
        LOGGER.info(
            "Flood telemetry: requested=%d attempted=%d confirmed=%d errors=%d "
            "elapsed=%.6f target_rate=%d actual_rate=%.3f",
            stats.requested,
            stats.attempted,
            stats.confirmed,
            stats.errors,
            stats.elapsed,
            stats.target_rate,
            stats.actual_rate,
        )


def _next_timestamp(
    clock: Callable[[], datetime], sleeper: Callable[[float], None], previous: str | None
) -> datetime:
    for attempt in range(_CLOCK_CHECKS):
        current = clock()
        if previous is None or format_utc_milliseconds(current) > previous:
            return current
        if attempt + 1 < _CLOCK_CHECKS:
            sleeper(_CLOCK_WAIT)
    raise MqttTransportError("UTC clock did not advance to a new millisecond")
