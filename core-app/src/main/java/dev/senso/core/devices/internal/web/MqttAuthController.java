package dev.senso.core.devices.internal.web;

import dev.senso.contracts.messaging.Exchanges;
import dev.senso.contracts.messaging.RoutingKeys;
import dev.senso.core.devices.internal.service.GatewayService;
import dev.senso.core.shared.role.ApiRole;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseBody;

/** Внутренний протокол RabbitMQ HTTP auth. Публиковать через внешний прокси запрещено. */
@Controller
@ResponseBody
@ApiRole
@ConditionalOnProperty(name = "senso.devices.mqtt-auth.enabled", havingValue = "true")
@RequestMapping(
        path = "/internal/mqtt-auth",
        consumes = MediaType.APPLICATION_FORM_URLENCODED_VALUE,
        produces = MediaType.TEXT_PLAIN_VALUE)
public class MqttAuthController {
    private static final Pattern GATEWAY = Pattern.compile("[a-z0-9-]{3,64}");
    private static final Set<String> CHANNELS = Set.of("status", "telemetry", "events");
    private final GatewayService gateways;

    public MqttAuthController(GatewayService gateways) {
        this.gateways = gateways;
    }

    @PostMapping("/user")
    String user(@RequestParam Map<String, String> form) {
        String username = form.get("username");
        return decision(validUser(form)
                && form.containsKey("client_id")
                && gateways.authenticateMqtt(username, form.get("password")));
    }

    @PostMapping("/vhost")
    String vhost(@RequestParam Map<String, String> form) {
        return decision(validUser(form));
    }

    @PostMapping("/resource")
    String resource(@RequestParam Map<String, String> form) {
        return decision(canPublish(form) && "exchange".equals(form.get("resource")));
    }

    @PostMapping("/topic")
    String topic(@RequestParam Map<String, String> form) {
        String prefix = RoutingKeys.MQTT_PREFIX + "." + form.get("username") + ".";
        String key = form.getOrDefault("routing_key", "");
        return decision(
                canPublish(form) && key.startsWith(prefix) && CHANNELS.contains(key.substring(prefix.length())));
    }

    private static boolean validUser(Map<String, String> form) {
        return "senso".equals(form.get("vhost"))
                && GATEWAY.matcher(form.getOrDefault("username", "")).matches();
    }

    private static boolean canPublish(Map<String, String> form) {
        return validUser(form)
                && Exchanges.AMQ_TOPIC.equals(form.get("name"))
                && "write".equals(form.get("permission"));
    }

    private static String decision(boolean allowed) {
        return allowed ? "allow" : "deny";
    }
}
