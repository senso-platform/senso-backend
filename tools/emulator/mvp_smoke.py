"""Проверка локального стенда. Создаёт двух пользователей, шлюз, устройство и алерт."""

import json
import os
import secrets
from datetime import UTC, datetime, timedelta
from itertools import count
from time import monotonic, sleep
from urllib.error import HTTPError
from urllib.parse import urlencode
from urllib.request import Request, urlopen

from uuid6 import uuid7

from senso_emulator import messages as mqtt
from senso_emulator.config import EmulatorConfig
from senso_emulator.mqtt_transport import MqttTransport

HOST = os.getenv("SENSO_DEMO_HOST", "localhost")
BASE = f"http://{HOST}:8080/api/v1"


def api(path, token=None, body=None, *, expected=None):
    request = Request(BASE + path)
    if token:
        request.add_header("Authorization", "Bearer " + token)
    if body is not None:
        request.add_header("Content-Type", "application/json")
        request.data = json.dumps(body).encode()
    try:
        response = urlopen(request, timeout=15)
    except HTTPError as error:
        if expected != error.code:
            raise
        response = error
    with response:
        if expected and response.status != expected:
            raise AssertionError(f"{path}: HTTP {response.status}, ожидался {expected}")
        return json.load(response)


def login():
    credentials = {"email": f"{uuid7()}@example.test", "password": secrets.token_urlsafe(24)}
    api("/auth/register", body={**credentials, "displayName": "MVP smoke"}, expected=201)
    token = api("/auth/login", body=credentials)["accessToken"]
    assert api("/users/me", token)["email"] == credentials["email"]
    return token


def eventually(read):
    deadline = monotonic() + 15
    while monotonic() < deadline:
        result = read()
        if result:
            return result
        sleep(0.25)
    raise TimeoutError("За 15 секунд не пришло ожидаемое обновление")


def run():
    owner, stranger = login(), login()
    created = api("/gateways", owner, {"name": "MVP smoke"}, expected=201)
    gateway = created["gateway"]
    config = EmulatorConfig(
        HOST,
        int(os.getenv("SENSO_MQTT_PORT", "1883")),
        gateway["externalId"],
        created["mqttPassword"],
    )
    sequence = count(1)
    boot = str(uuid7())

    def envelope():
        return dict(
            gateway_id=config.gateway_id,
            boot_id=boot,
            message_id=uuid7(),
            sent_at=datetime.now(UTC),
            seq=next(sequence),
        )

    device = mqtt.Device("sensor-mvp", "TEMPERATURE", (mqtt.Capability("temperature", "CEL"),))
    transport = MqttTransport(config, mqtt.build_gateway_status(**envelope(), state="OFFLINE"))
    try:
        transport.connect()
        print("JWT и MQTT подключены")
        transport.publish(mqtt.build_gateway_status(**envelope(), state="ONLINE"))
        transport.publish(mqtt.build_device_discovered(**envelope(), device=device))
        transport.publish(mqtt.build_device_inventory(**envelope(), devices=[device]))
        eventually(lambda: api("/gateways/" + gateway["id"], owner)["state"] == "ONLINE")
        devices = eventually(lambda: api("/devices?gatewayId=" + gateway["id"], owner)["items"])
        assert len(devices) == 1 and devices[0]["status"] == "PENDING"
        path = "/devices/" + devices[0]["id"]
        assert api(path + ":approve", owner, {})["status"] == "ACTIVE"
        print("Шлюз онлайн, устройство подтверждено")
        with urlopen(
            Request(
                BASE + "/stream?deviceIds=" + devices[0]["id"],
                headers={"Authorization": "Bearer " + owner, "Accept": "text/event-stream"},
            ),
            timeout=15,
        ) as stream:
            now = datetime.now(UTC)
            sample = mqtt.TelemetrySample(device.device_id, now, {"temperature": 35.5})
            transport.publish(mqtt.build_telemetry(**envelope(), samples=[sample]))
            anomaly = mqtt.build_security_event(
                **envelope(),
                severity="CRITICAL",
                code="PHYSICAL_ANOMALY",
                message="MVP smoke",
                device_id=device.device_id,
                detected_at=now,
            )
            transport.publish(anomaly)
            transport.publish(anomaly)
            assert eventually(lambda: api(path + "/latest", owner))[0]["value"] == 35.5
            for resolution in ("raw", "1m", "1h"):
                query = urlencode(
                    {
                        "metric": "temperature",
                        "from": (now - timedelta(hours=1)).isoformat(),
                        "to": (now + timedelta(minutes=1)).isoformat(),
                        "resolution": resolution,
                    }
                )
                history = api(path + "/measurements?" + query, owner)
                assert history["points"][0]["value"] == 35.5
                api(path + "/measurements?" + query, stranger, expected=404)
            alerts = eventually(lambda: api("/alerts?severity=CRITICAL", owner)["items"])
            assert len(alerts) == 1 and alerts[0]["occurrences"] == 1
            alert = "/alerts/" + alerts[0]["id"]
            assert api("/alerts/summary", owner)["unresolved"] == 1
            for foreign in (path, path + "/latest", alert, alert + "/history"):
                api(foreign, stranger, expected=404)
            assert api("/alerts", stranger)["items"] == []
            for action in (":acknowledge", ":resolve"):
                api(alert + action, stranger, {}, expected=404)
                api(alert + action, owner, {})
            assert api("/alerts/summary", owner)["unresolved"] == 0
            assert [item["action"] for item in api(alert + "/history", owner)["items"]] == [
                "RAISED",
                "ACKNOWLEDGED",
                "RESOLVED",
            ]
            print("Графики, алерты, история и изоляция владельцев проверены")
            missing = {"stream.ready", "telemetry", "alert.created", "alert.updated"}
            deadline = monotonic() + 15
            for line in stream:
                if line.startswith(b"event:"):
                    missing.discard(line.decode().split(":", 1)[1].strip())
                if not missing or monotonic() > deadline:
                    break
            assert not missing, f"Не получены SSE {missing}"
            print("SSE проверен")
        transport.publish(mqtt.build_gateway_status(**envelope(), state="OFFLINE"))
        transport.disconnect_gracefully()
    finally:
        transport.close()


if __name__ == "__main__":
    run()
