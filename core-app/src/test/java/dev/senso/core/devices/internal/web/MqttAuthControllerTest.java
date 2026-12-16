package dev.senso.core.devices.internal.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import dev.senso.contracts.messaging.Exchanges;
import dev.senso.contracts.messaging.RoutingKeys;
import dev.senso.core.devices.internal.service.GatewayService;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

class MqttAuthControllerTest {
    private final GatewayService gateways = mock(GatewayService.class);
    private final MqttAuthController auth = new MqttAuthController(gateways);
    private final Map<String, String> form = new HashMap<>(Map.of(
            "vhost",
            "senso",
            "username",
            "gw-test",
            "client_id",
            "gw-test",
            "permission",
            "write",
            "name",
            Exchanges.AMQ_TOPIC,
            "resource",
            "exchange"));

    @Test
    void checksPasswordAndMqttContext() {
        when(gateways.authenticateMqtt("gw-test", "valid")).thenReturn(true);
        form.put("password", "other");
        assertThat(auth.user(form)).isEqualTo("deny");
        form.put("password", "valid");
        assertThat(auth.user(form)).isEqualTo("allow");
        form.remove("client_id");
        assertThat(auth.user(form)).isEqualTo("deny");
        form.put("vhost", "/");
        assertThat(auth.vhost(form)).isEqualTo("deny");
    }

    @Test
    void onlyOwnPublishingChannelsAreAvailable() {
        assertThat(auth.resource(form)).isEqualTo("allow");
        for (String suffix :
                new String[] {".gw-another.status", ".gw-test.#", ".gw-test.cmd", ".gw-test.events.more"}) {
            form.put("routing_key", RoutingKeys.MQTT_PREFIX + suffix);
            assertThat(auth.topic(form)).isEqualTo("deny");
        }
        form.put("routing_key", RoutingKeys.MQTT_PREFIX + ".gw-test.telemetry");
        assertThat(auth.topic(form)).isEqualTo("allow");
        form.put("permission", "read");
        assertThat(auth.topic(form)).isEqualTo("deny");
        assertThat(auth.resource(form)).isEqualTo("deny");
    }
}
