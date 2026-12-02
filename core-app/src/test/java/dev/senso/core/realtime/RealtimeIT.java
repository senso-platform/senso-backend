package dev.senso.core.realtime;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.when;

import dev.senso.contracts.messaging.Exchanges;
import dev.senso.contracts.messaging.RoutingKeys;
import dev.senso.core.IntegrationTestBase;
import dev.senso.core.devices.api.Connectivity;
import dev.senso.core.devices.api.DeviceQueries;
import dev.senso.core.devices.api.DeviceStatus;
import dev.senso.core.devices.api.DeviceView;
import dev.senso.core.realtime.internal.RealtimeStreamService;
import dev.senso.core.realtime.internal.SseConnectionRegistry;
import dev.senso.core.realtime.internal.web.RealtimeStreamController;
import dev.senso.core.shared.web.ApiPathConfig;
import dev.senso.kernel.error.NotFoundException;
import dev.senso.kernel.id.Ids;
import dev.senso.kernel.security.CurrentUserId;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.modulith.test.ApplicationModuleTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/** Интеграционный тест realtime с настоящими RabbitMQ и HTTP. */
@ActiveProfiles("api")
@ApplicationModuleTest(
        mode = ApplicationModuleTest.BootstrapMode.STANDALONE,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(RealtimeIT.HeaderAuthentication.class)
class RealtimeIT extends IntegrationTestBase {

    static final String USER_HEADER = "X-Test-User";

    @MockitoBean
    DeviceQueries devices;

    @Autowired
    RabbitTemplate rabbit;

    @Autowired
    SseConnectionRegistry registry;

    @LocalServerPort
    int port;

    private final HttpClient http = HttpClient.newHttpClient();
    private final List<SseClient> clients = new ArrayList<>();

    private UUID owner;
    private UUID stranger;
    private UUID ownDevice;

    @BeforeEach
    void ownership() {
        owner = Ids.newId();
        stranger = Ids.newId();
        ownDevice = Ids.newId();
        // Своё устройство только ownDevice у owner.
        when(devices.find(any(), any())).thenThrow(new NotFoundException("Device not found"));
        doReturn(view(ownDevice)).when(devices).find(owner, ownDevice);
    }

    @AfterEach
    void closeClients() {
        clients.forEach(SseClient::close);
    }

    @Test
    void alertReachesOnlyItsOwner() throws Exception {
        SseClient ownerStream = connect(owner);
        SseClient strangerStream = connect(stranger);
        awaitReady(ownerStream);
        awaitReady(strangerStream);
        String alertId = Ids.newId().toString();

        publish(
                Exchanges.NOTIFICATIONS,
                "alert.created",
                "{\"ownerId\":\"%s\",\"alertId\":\"%s\",\"severity\":\"CRITICAL\"}".formatted(owner, alertId));

        await().atMost(Duration.ofSeconds(5)).until(() -> ownerStream.received("alert.created", alertId));
        await().during(Duration.ofMillis(500))
                .atMost(Duration.ofSeconds(2))
                .until(() -> !strangerStream.received("alert.created", alertId));
    }

    @Test
    void liveTelemetryReachesOnlySubscriberOfOwnDevice() throws Exception {
        SseClient subscriber = connect(owner, ownDevice);
        SseClient ownerWithoutSubscription = connect(owner);
        awaitReady(subscriber);
        awaitReady(ownerWithoutSubscription);

        publish(
                Exchanges.LIVE,
                RoutingKeys.liveDevice(ownDevice),
                "{\"deviceId\":\"%s\",\"ts\":\"2026-12-02T10:00:00Z\",\"metrics\":{\"temperature\":4.2}}"
                        .formatted(ownDevice));

        await().atMost(Duration.ofSeconds(5)).until(() -> subscriber.received("telemetry", "4.2"));
        await().during(Duration.ofMillis(500))
                .atMost(Duration.ofSeconds(2))
                .until(() -> !ownerWithoutSubscription.received("telemetry", "4.2"));
    }

    @Test
    void subscriptionToForeignDeviceIsNotFoundAndOpensNothing() throws Exception {
        SseClient attempt = connect(stranger, ownDevice);

        assertThat(attempt.status()).isEqualTo(404);
        assertThat(registry.connectionsOfUser(stranger)).isEmpty();
    }

    @Test
    void streamWithoutAuthenticationIsUnauthorized() throws Exception {
        assertThat(connect(null).status()).isEqualTo(401);
    }

    @Test
    void tooManyDevicesIsBadRequest() throws Exception {
        UUID[] tooMany = Stream.generate(Ids::newId).limit(21).toArray(UUID[]::new);

        assertThat(connect(owner, tooMany).status()).isEqualTo(400);
    }

    private SseClient connect(UUID user, UUID... deviceIds) throws Exception {
        String query = deviceIds.length == 0
                ? ""
                : "?deviceIds=" + Arrays.stream(deviceIds).map(UUID::toString).collect(Collectors.joining(","));
        HttpRequest.Builder request = HttpRequest.newBuilder(
                        URI.create("http://localhost:" + port + ApiPathConfig.API_PREFIX + RealtimeStreamController.PATH + query))
                .header("Accept", "text/event-stream")
                .GET();
        if (user != null) {
            request.header(USER_HEADER, user.toString());
        }
        SseClient client = new SseClient(http.send(request.build(), HttpResponse.BodyHandlers.ofLines()));
        clients.add(client);
        return client;
    }

    private static void awaitReady(SseClient client) {
        assertThat(client.status()).isEqualTo(200);
        await().atMost(Duration.ofSeconds(5)).until(() -> client.received(RealtimeStreamService.READY_EVENT, ""));
    }

    private void publish(String exchange, String routingKey, String json) {
        MessageProperties properties = new MessageProperties();
        properties.setContentType(MessageProperties.CONTENT_TYPE_JSON);
        rabbit.send(exchange, routingKey, new Message(json.getBytes(UTF_8), properties));
    }

    private static DeviceView view(UUID deviceId) {
        return new DeviceView(
                deviceId,
                Ids.newId(),
                "sensor-fridge-01",
                "Fridge",
                "TEMPERATURE",
                DeviceStatus.ACTIVE,
                List.of(),
                Map.of(),
                Connectivity.ONLINE,
                null,
                null,
                null,
                Instant.parse("2026-12-01T00:00:00Z"));
    }

    /** Простой SSE-клиент для теста. */
    static final class SseClient {

        private final HttpResponse<Stream<String>> response;
        private final List<String> lines = new CopyOnWriteArrayList<>();

        SseClient(HttpResponse<Stream<String>> response) {
            this.response = response;
            Thread.ofVirtual().start(() -> {
                try {
                    response.body().forEach(lines::add);
                } catch (RuntimeException closed) {
                    // Поток закрыт тестом.
                }
            });
        }

        int status() {
            return response.statusCode();
        }

        /** Пришло ли событие с нужными данными. */
        boolean received(String event, String fragment) {
            List<String> snapshot = List.copyOf(lines);
            for (int i = 0; i < snapshot.size(); i++) {
                if (!snapshot.get(i).startsWith("event:")
                        || !snapshot.get(i).substring("event:".length()).trim().equals(event)) {
                    continue;
                }
                for (int j = i + 1; j < snapshot.size() && !snapshot.get(j).isEmpty(); j++) {
                    if (snapshot.get(j).startsWith("data:") && snapshot.get(j).contains(fragment)) {
                        return true;
                    }
                }
            }
            return false;
        }

        void close() {
            response.body().close();
        }
    }

    /** Тестовый пользователь из заголовка X-Test-User. */
    static class HeaderAuthentication {

        @Bean
        CurrentUserId testCurrentUserId() {
            return () -> {
                if (!(RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes)) {
                    return Optional.empty();
                }
                String header = attributes.getRequest().getHeader(USER_HEADER);
                return header == null ? Optional.empty() : Optional.of(UUID.fromString(header));
            };
        }
    }
}
