from __future__ import annotations

import base64
import json
import os
import secrets
import time
import urllib.parse
from uuid import uuid4

import pytest
from test_mqtt_integration import _bind_test_queue, _create_test_queue, _delete_test_queue, _request

from senso_emulator.config import EmulatorConfig
from senso_emulator.flood import run_flood
from senso_emulator.mqtt_transport import MqttTransport

pytestmark = pytest.mark.integration


def test_flood_delivery_on_disposable_broker():
    if os.environ.get("SENSO_RUN_MQTT_INTEGRATION") != "1":
        pytest.skip("set SENSO_RUN_MQTT_INTEGRATION=1")
    if os.environ.get("SENSO_MQTT_INTEGRATION_ISOLATED") != "1":
        pytest.skip("an explicitly isolated disposable broker is required")
    admin = os.environ.get("SENSO_RABBIT_ADMIN_USER")
    password = os.environ.get("SENSO_RABBIT_ADMIN_PASSWORD")
    if not admin or not password:
        pytest.fail("RabbitMQ management credentials are required")
    suffix = uuid4().hex
    gateway = f"gw-flood-{suffix}"
    queue = f"q.flood-test.{suffix}"
    gateway_password = secrets.token_urlsafe(24)
    vhost = os.environ.get("SENSO_RABBIT_VHOST", "/")
    user_path = urllib.parse.quote(gateway, safe="")
    vhost_path = urllib.parse.quote(vhost, safe="")
    created_user = created_queue = False
    sent = []

    class RecordingTransport(MqttTransport):
        def publish(self, message):
            result = super().publish(message)
            sent.append(message)
            return result

    try:
        _request(
            admin,
            password,
            "PUT",
            f"/api/users/{user_path}",
            {"password": gateway_password, "tags": []},
        )
        created_user = True
        _request(
            admin,
            password,
            "PUT",
            f"/api/permissions/{vhost_path}/{user_path}",
            {
                "configure": "^mqtt-.*",
                "write": "^(amq\\.topic|mqtt-.*)$",
                "read": "^(amq\\.topic|mqtt-.*)$",
            },
        )
        _request(
            admin,
            password,
            "PUT",
            f"/api/topic-permissions/{vhost_path}/{user_path}",
            {
                "exchange": "amq.topic",
                "write": f"^senso\\.v1\\.gw\\.{gateway}\\.(status|events|telemetry)$",
                "read": "^$",
            },
        )
        _create_test_queue(admin, password, vhost, queue)
        created_queue = True
        _bind_test_queue(admin, password, vhost, queue, f"senso.v1.gw.{gateway}.*")
        config = EmulatorConfig(
            os.environ.get("SENSO_MQTT_HOST", "localhost"),
            int(os.environ.get("SENSO_MQTT_PORT", "1883")),
            gateway,
            gateway_password,
        )
        stats = run_flood(config, 3, 100, transport_factory=RecordingTransport)
        deliveries = []
        deadline = time.monotonic() + config.timeout
        while len(deliveries) < 6 and time.monotonic() < deadline:
            deliveries.extend(
                _request(
                    admin,
                    password,
                    "POST",
                    f"/api/queues/{vhost_path}/{urllib.parse.quote(queue, safe='')}/get",
                    {"count": 10, "ackmode": "ack_requeue_false", "encoding": "base64"},
                )
            )
            if len(deliveries) < 6:
                time.sleep(0.05)
        payloads = [base64.b64decode(item["payload"]) for item in deliveries]
        assert payloads == [message.payload for message in sent]
        assert [item["routing_key"] for item in deliveries] == [
            f"senso.v1.gw.{gateway}.{channel}"
            for channel in ("status", "events", "telemetry", "telemetry", "telemetry", "status")
        ]
        documents = [json.loads(payload) for payload in payloads]
        assert [doc["seq"] for doc in documents] == list(range(6))
        assert len({doc["messageId"] for doc in documents}) == 6
        assert len({doc["bootId"] for doc in documents}) == 1
        assert (documents[0]["payload"]["state"], documents[-1]["payload"]["state"]) == (
            "ONLINE",
            "OFFLINE",
        )
        assert stats.confirmed == 3
    finally:
        try:
            if created_queue:
                _delete_test_queue(admin, password, vhost, queue)
        finally:
            if created_user:
                _request(admin, password, "DELETE", f"/api/users/{user_path}")
