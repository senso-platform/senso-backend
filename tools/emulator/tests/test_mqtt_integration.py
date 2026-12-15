from __future__ import annotations

import base64
import json
import os
import re
import secrets
import time
import urllib.error
import urllib.parse
import urllib.request
from collections.abc import Iterator
from dataclasses import dataclass, field, replace
from uuid import uuid4

import paho.mqtt.client as mqtt
import pytest

from senso_emulator.config import EmulatorConfig, load_config, parse_args
from senso_emulator.scenarios import (
    run_anomaly,
    run_discover,
    run_duplicate,
    run_normal,
    run_offline,
    run_out_of_order,
)

pytestmark = pytest.mark.integration
_NOT_FOUND = object()


@dataclass(frozen=True)
class IntegrationResources:
    admin_user: str
    admin_password: str = field(repr=False)
    vhost: str
    queue: str
    gateway_id: str
    gateway_password: str = field(repr=False)

    def config(self, arguments: list[str]) -> EmulatorConfig:
        return replace(
            load_config(
                parse_args(arguments),
                {**os.environ, "SENSO_EMULATOR_PASSWORD": self.gateway_password},
            ),
            gateway_id=self.gateway_id,
            password=self.gateway_password,
        )


@pytest.fixture
def integration_resources() -> Iterator[IntegrationResources]:
    if os.environ.get("SENSO_RUN_MQTT_INTEGRATION") != "1":
        pytest.skip("set SENSO_RUN_MQTT_INTEGRATION=1 to run broker integration tests")
    if os.environ.get("SENSO_MQTT_INTEGRATION_ISOLATED") != "1":
        pytest.skip("integration test requires an explicitly isolated disposable broker")

    admin_user = os.environ.get("SENSO_RABBIT_ADMIN_USER")
    admin_password = os.environ.get("SENSO_RABBIT_ADMIN_PASSWORD")
    if not admin_user or not admin_password:
        pytest.fail("RabbitMQ management credentials are not configured")

    vhost = os.environ.get("SENSO_RABBIT_VHOST", "/")
    if _queue_exists(admin_user, admin_password, vhost, "q.ingest.raw"):
        pytest.fail("refusing to use a pre-existing q.ingest.raw; broker is not disposable")

    suffix = uuid4().hex
    queue = f"q.senso-emulator-test.{suffix}"
    gateway_id = f"gw-test-{suffix}"
    gateway_password = secrets.token_urlsafe(24)
    quoted_user = urllib.parse.quote(gateway_id, safe="")
    quoted_vhost = urllib.parse.quote(vhost, safe="")
    topic_prefix = f"^senso\\.v1\\.gw\\.{re.escape(gateway_id)}\\."
    user_created = False
    queue_created = False
    try:
        _request(
            admin_user,
            admin_password,
            "PUT",
            f"/api/users/{quoted_user}",
            {"password": gateway_password, "tags": []},
        )
        user_created = True
        _request(
            admin_user,
            admin_password,
            "PUT",
            f"/api/permissions/{quoted_vhost}/{quoted_user}",
            {
                "configure": "^mqtt-.*",
                "write": "^(amq\\.topic|mqtt-.*)$",
                "read": "^(amq\\.topic|mqtt-.*)$",
            },
        )
        _request(
            admin_user,
            admin_password,
            "PUT",
            f"/api/topic-permissions/{quoted_vhost}/{quoted_user}",
            {
                "exchange": "amq.topic",
                "write": topic_prefix + "(telemetry|events|status|ack)$",
                "read": topic_prefix + "cmd$",
            },
        )
        _create_test_queue(admin_user, admin_password, vhost, queue)
        queue_created = True
        _bind_test_queue(admin_user, admin_password, vhost, queue, f"senso.v1.gw.{gateway_id}.*")
        yield IntegrationResources(
            admin_user, admin_password, vhost, queue, gateway_id, gateway_password
        )
    finally:
        try:
            if queue_created:
                _delete_test_queue(admin_user, admin_password, vhost, queue)
        finally:
            if user_created:
                _request(admin_user, admin_password, "DELETE", f"/api/users/{quoted_user}")


def test_normal_once_delivers_complete_session_to_ingest_queue(
    integration_resources: IntegrationResources,
) -> None:
    resources = integration_resources
    config = resources.config(["normal", "--once"])
    result = run_normal(config)
    documents = _wait_for_messages(
        resources.admin_user,
        resources.admin_password,
        resources.vhost,
        resources.queue,
        timeout=config.timeout,
        expected_count=len(result.messages),
    )

    expected_ids = {message.document["messageId"] for message in result.messages}
    owned = [document for document in documents if document.get("messageId") in expected_ids]
    assert len(owned) == len(result.messages)
    assert {document["messageId"] for document in owned} == expected_ids
    assert all(document["gatewayId"] == config.gateway_id for document in owned)
    assert all(document["bootId"] == result.boot_id for document in owned)
    assert owned == [message.document for message in result.messages]
    assert [document["seq"] for document in owned] == list(range(len(owned)))
    assert [document["type"] for document in owned] == [
        "GATEWAY_STATUS",
        "DEVICE_INVENTORY",
        "DEVICE_DISCOVERED",
        "TELEMETRY",
        "GATEWAY_STATUS",
    ]
    assert owned[0]["payload"]["state"] == "ONLINE"
    assert owned[-1]["payload"]["state"] == "OFFLINE"


def test_out_of_order_delivers_five_messages_to_isolated_broker(
    integration_resources: IntegrationResources,
) -> None:
    resources = integration_resources
    config = resources.config(["out-of-order"])
    result = run_out_of_order(config)
    deliveries = _wait_for_deliveries(
        resources.admin_user,
        resources.admin_password,
        resources.vhost,
        resources.queue,
        timeout=config.timeout,
        expected_count=5,
    )
    payloads = [delivery.payload for delivery in deliveries]

    assert payloads == [message.payload for message in result.messages]
    assert [delivery.routing_key for delivery in deliveries] == [
        f"senso.v1.gw.{config.gateway_id}.{channel}"
        for channel in ("status", "events", "telemetry", "telemetry", "status")
    ]
    documents = [json.loads(payload) for payload in payloads]
    assert [document["seq"] for document in documents] == [0, 1, 3, 2, 4]
    assert len({document["messageId"] for document in documents}) == 5
    assert all(document["bootId"] == result.boot_id for document in documents)
    assert [document["type"] for document in documents] == [
        "GATEWAY_STATUS",
        "DEVICE_INVENTORY",
        "TELEMETRY",
        "TELEMETRY",
        "GATEWAY_STATUS",
    ]
    assert documents[2]["sentAt"] > documents[3]["sentAt"]


def test_offline_emits_retained_last_will_and_next_boot_replaces_status(
    integration_resources: IntegrationResources,
) -> None:
    resources = integration_resources
    admin_user, admin_password = resources.admin_user, resources.admin_password
    vhost, queue = resources.vhost, resources.queue
    offline_config = resources.config(["offline"])
    normal_config = resources.config(["normal", "--once"])

    offline_result = run_offline(offline_config)
    offline_documents = _wait_for_messages(
        admin_user,
        admin_password,
        vhost,
        queue,
        timeout=offline_config.timeout,
        expected_count=2,
    )
    retained_will = _read_retained_status(offline_config, admin_user, admin_password)
    _wait_for_gateway_connection_to_settle(
        admin_user,
        admin_password,
        offline_config.gateway_id,
        timeout=offline_config.timeout,
    )

    normal_result = run_normal(normal_config)
    normal_documents = _wait_for_messages(
        admin_user,
        admin_password,
        vhost,
        queue,
        timeout=normal_config.timeout,
        expected_count=len(normal_result.messages),
    )
    retained_after_normal = _read_retained_status(normal_config, admin_user, admin_password)

    assert offline_documents == [
        offline_result.online.document,
        offline_result.last_will.document,
    ]
    assert offline_documents[1]["type"] == "GATEWAY_STATUS"
    assert offline_documents[1]["payload"]["state"] == "OFFLINE"
    assert offline_documents[1]["bootId"] == offline_result.online.document["bootId"]
    assert offline_documents[1]["messageId"] == offline_result.last_will.document["messageId"]

    retained_will_document = json.loads(retained_will.payload)
    assert retained_will.topic == offline_result.last_will.topic
    assert retained_will.qos == 1
    assert retained_will.retain is True
    assert retained_will_document == offline_result.last_will.document

    assert normal_result.boot_id != offline_result.boot_id
    assert normal_documents == [message.document for message in normal_result.messages]
    assert normal_documents[0]["payload"]["state"] == "ONLINE"
    assert normal_documents[0]["bootId"] == normal_result.boot_id
    assert normal_documents[-1]["payload"]["state"] == "OFFLINE"
    assert normal_documents[-1]["bootId"] == normal_result.boot_id

    retained_after_normal_document = json.loads(retained_after_normal.payload)
    assert retained_after_normal.topic == normal_result.offline.topic
    assert retained_after_normal.qos == 1
    assert retained_after_normal.retain is True
    assert retained_after_normal_document == normal_result.offline.document


def test_event_scenarios_deliver_contract_messages_and_exact_duplicate_bytes(
    integration_resources: IntegrationResources,
) -> None:
    resources = integration_resources
    admin_user, admin_password = resources.admin_user, resources.admin_password
    vhost, queue = resources.vhost, resources.queue
    config = resources.config(["anomaly"])

    anomaly = run_anomaly(config)
    anomaly_payloads = _wait_for_payloads(
        admin_user,
        admin_password,
        vhost,
        queue,
        timeout=config.timeout,
        expected_count=len(anomaly.messages),
    )
    _wait_for_gateway_connection_to_settle(
        admin_user, admin_password, config.gateway_id, timeout=config.timeout
    )

    discover = run_discover(config)
    discover_payloads = _wait_for_payloads(
        admin_user,
        admin_password,
        vhost,
        queue,
        timeout=config.timeout,
        expected_count=len(discover.messages),
    )
    _wait_for_gateway_connection_to_settle(
        admin_user, admin_password, config.gateway_id, timeout=config.timeout
    )

    duplicate = run_duplicate(config)
    duplicate_payloads = _wait_for_payloads(
        admin_user,
        admin_password,
        vhost,
        queue,
        timeout=config.timeout,
        expected_count=len(duplicate.messages),
    )

    assert [json.loads(payload) for payload in anomaly_payloads] == [
        message.document for message in anomaly.messages
    ]
    assert anomaly.event.document["type"] == "SECURITY_EVENT"
    assert anomaly.event.document["payload"]["severity"] == "WARNING"

    assert [json.loads(payload) for payload in discover_payloads] == [
        message.document for message in discover.messages
    ]
    inventory_ids = {
        device["deviceId"] for device in discover.inventory.document["payload"]["devices"]
    }
    assert discover.discovered.document["payload"]["deviceId"] not in inventory_ids

    assert [json.loads(payload) for payload in duplicate_payloads] == [
        message.document for message in duplicate.messages
    ]
    assert duplicate_payloads[1] == duplicate_payloads[2] == duplicate.duplicate.payload


def _read_retained_status(
    config: EmulatorConfig,
    username: str,
    password: str,
) -> mqtt.MQTTMessage:
    topic = f"senso/v1/gw/{config.gateway_id}/status"
    messages: list[mqtt.MQTTMessage] = []
    callback_errors: list[str] = []
    client = mqtt.Client(
        callback_api_version=mqtt.CallbackAPIVersion.VERSION2,
        client_id=f"integration-observer-{uuid4()}",
        protocol=mqtt.MQTTv311,
        reconnect_on_failure=False,
    )
    client.connect_timeout = config.timeout
    client.username_pw_set(username, password)

    def on_connect(
        connected_client: mqtt.Client,
        userdata: object,
        flags: mqtt.ConnectFlags,
        reason_code: mqtt.ReasonCode,
        properties: mqtt.Properties | None,
    ) -> None:
        del userdata, flags, properties
        if reason_code.is_failure:
            callback_errors.append(f"observer connection rejected: {reason_code}")
            return
        result, _ = connected_client.subscribe(topic, qos=1)
        if result != mqtt.MQTT_ERR_SUCCESS:
            callback_errors.append(f"observer subscribe failed with code {result}")

    def on_message(
        connected_client: mqtt.Client,
        userdata: object,
        message: mqtt.MQTTMessage,
    ) -> None:
        del connected_client, userdata
        messages.append(message)

    client.on_connect = on_connect
    client.on_message = on_message
    connect_result = client.connect(config.host, config.port, keepalive=config.keepalive)
    if connect_result != mqtt.MQTT_ERR_SUCCESS:
        pytest.fail(f"observer connect failed with code {connect_result}")

    deadline = time.monotonic() + config.timeout
    while not messages and not callback_errors and time.monotonic() < deadline:
        loop_result = client.loop(timeout=0.1)
        if loop_result != mqtt.MQTT_ERR_SUCCESS:
            pytest.fail(f"observer network loop failed with code {loop_result}")

    disconnect_result = client.disconnect()
    if disconnect_result != mqtt.MQTT_ERR_SUCCESS:
        pytest.fail(f"observer disconnect failed with code {disconnect_result}")
    if callback_errors:
        pytest.fail(callback_errors[0])
    if not messages:
        pytest.fail(f"retained status was not received from {topic}")
    return messages[0]


def _wait_for_gateway_connection_to_settle(
    username: str,
    password: str,
    gateway_id: str,
    *,
    timeout: float,
) -> None:
    deadline = time.monotonic() + timeout
    absent_since: float | None = None
    while time.monotonic() < deadline:
        connections = _request(username, password, "GET", "/api/connections")
        gateway_connected = any(connection.get("user") == gateway_id for connection in connections)
        now = time.monotonic()
        if gateway_connected:
            absent_since = None
        elif absent_since is None:
            absent_since = now
        elif now - absent_since >= 0.25:
            return
        time.sleep(0.05)
    pytest.fail(f"MQTT connection for {gateway_id} did not settle before the timeout")


def _queue_exists(username: str, password: str, vhost: str, queue: str) -> bool:
    quoted_vhost = urllib.parse.quote(vhost, safe="")
    quoted_queue = urllib.parse.quote(queue, safe="")
    result = _request(
        username,
        password,
        "GET",
        f"/api/queues/{quoted_vhost}/{quoted_queue}",
        allow_not_found=True,
    )
    return result is not _NOT_FOUND


def _create_test_queue(username: str, password: str, vhost: str, queue: str) -> None:
    quoted_vhost = urllib.parse.quote(vhost, safe="")
    quoted_queue = urllib.parse.quote(queue, safe="")
    _request(
        username,
        password,
        "PUT",
        f"/api/queues/{quoted_vhost}/{quoted_queue}",
        {"durable": True, "auto_delete": False, "arguments": {}},
    )


def _bind_test_queue(
    username: str,
    password: str,
    vhost: str,
    queue: str,
    routing_key: str,
) -> None:
    quoted_vhost = urllib.parse.quote(vhost, safe="")
    quoted_queue = urllib.parse.quote(queue, safe="")
    _request(
        username,
        password,
        "POST",
        f"/api/bindings/{quoted_vhost}/e/amq.topic/q/{quoted_queue}",
        {"routing_key": routing_key, "arguments": {}},
    )


def _wait_for_messages(
    username: str,
    password: str,
    vhost: str,
    queue: str,
    *,
    timeout: float,
    expected_count: int,
) -> list[dict]:
    return [
        json.loads(payload)
        for payload in _wait_for_payloads(
            username,
            password,
            vhost,
            queue,
            timeout=timeout,
            expected_count=expected_count,
        )
    ]


def _wait_for_payloads(
    username: str,
    password: str,
    vhost: str,
    queue: str,
    *,
    timeout: float,
    expected_count: int,
) -> list[bytes]:
    return [
        delivery.payload
        for delivery in _wait_for_deliveries(
            username, password, vhost, queue, timeout=timeout, expected_count=expected_count
        )
    ]


@dataclass(frozen=True)
class Delivery:
    payload: bytes
    routing_key: str


def _wait_for_deliveries(
    username: str,
    password: str,
    vhost: str,
    queue: str,
    *,
    timeout: float,
    expected_count: int,
) -> list[Delivery]:
    quoted_vhost = urllib.parse.quote(vhost, safe="")
    quoted_queue = urllib.parse.quote(queue, safe="")
    deliveries: list[Delivery] = []
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline and len(deliveries) < expected_count:
        messages = _request(
            username,
            password,
            "POST",
            f"/api/queues/{quoted_vhost}/{quoted_queue}/get",
            {"count": 10, "ackmode": "ack_requeue_false", "encoding": "base64"},
        )
        for message in messages:
            deliveries.append(
                Delivery(base64.b64decode(message["payload"]), message["routing_key"])
            )
        if len(deliveries) < expected_count:
            time.sleep(0.1)
    if len(deliveries) < expected_count:
        pytest.fail(f"test queue did not receive {expected_count} messages before the timeout")
    return deliveries


def _delete_test_queue(username: str, password: str, vhost: str, queue: str) -> None:
    quoted_vhost = urllib.parse.quote(vhost, safe="")
    quoted_queue = urllib.parse.quote(queue, safe="")
    _request(username, password, "DELETE", f"/api/queues/{quoted_vhost}/{quoted_queue}")


def _request(
    username: str,
    password: str,
    method: str,
    path: str,
    document: dict | None = None,
    *,
    allow_not_found: bool = False,
) -> object:
    base_url = os.environ.get("SENSO_RABBIT_MANAGEMENT_URL", "http://localhost:15672")
    body = None if document is None else json.dumps(document).encode("utf-8")
    request = urllib.request.Request(f"{base_url.rstrip('/')}{path}", data=body, method=method)
    token = base64.b64encode(f"{username}:{password}".encode()).decode("ascii")
    request.add_header("Authorization", f"Basic {token}")
    request.add_header("Content-Type", "application/json")
    try:
        with urllib.request.urlopen(request, timeout=5) as response:
            response_body = response.read()
            if not response_body:
                return None
            return json.loads(response_body)
    except urllib.error.HTTPError as exc:
        if allow_not_found and exc.code == 404:
            return _NOT_FOUND
        pytest.fail(f"RabbitMQ management request {method} {path} failed: {exc}")
    except OSError as exc:
        pytest.fail(f"RabbitMQ management request {method} {path} failed: {exc}")
