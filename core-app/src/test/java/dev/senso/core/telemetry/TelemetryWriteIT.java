package dev.senso.core.telemetry;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import dev.senso.contracts.internal.ValidatedMessageV1;
import dev.senso.contracts.messaging.Exchanges;
import dev.senso.contracts.messaging.Headers;
import dev.senso.contracts.messaging.RoutingKeys;
import dev.senso.contracts.mqtt.Envelope;
import dev.senso.contracts.mqtt.payload.DeviceDiscoveredPayload;
import dev.senso.contracts.mqtt.payload.TelemetryPayload;
import dev.senso.core.IntegrationTestBase;
import dev.senso.core.devices.api.DeviceQueries;
import dev.senso.core.devices.internal.service.DeviceDiscoveryService;
import dev.senso.core.devices.internal.service.DeviceService;
import dev.senso.core.devices.internal.service.GatewayService;
import dev.senso.core.support.OwnershipTestSupport;
import dev.senso.core.telemetry.internal.persistence.Measurement;
import dev.senso.core.telemetry.internal.persistence.MeasurementWriter;
import dev.senso.core.telemetry.internal.service.TelemetryQueryService;
import dev.senso.kernel.id.Ids;
import dev.senso.openapi.model.LoginResponse;
import dev.senso.openapi.model.MeasurementDto;
import dev.senso.openapi.model.TelemetryHistoryDto;
import dev.senso.openapi.model.UserDto;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.dao.TransientDataAccessResourceException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

/**
 * Телеметрия от валидированного пакета до БД, HTTP и SSE. В профиле {@code local} работают обе роли.
 *
 * <p>{@code @DirtiesContext}: контекст с AMQP-листенером не оставляем в кэше — иначе он забирал бы сообщения
 * других тестов из общей очереди {@code q.telemetry.writer}.
 */
@ActiveProfiles("local")
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "spring.rabbitmq.listener.simple.retry.initial-interval=50ms",
            "spring.rabbitmq.listener.simple.retry.max-interval=100ms"
        })
@DirtiesContext
class TelemetryWriteIT extends IntegrationTestBase {

    private static final Path EXAMPLE = Path.of("..", "contracts", "mqtt", "examples", "valid", "telemetry.json");
    private static final Duration WAIT = Duration.ofSeconds(15);
    private static final String FRIDGE = "sensor-fridge-01";
    private static final String HALL = "sensor-hall-02";
    private static final String HISTORY =
            "/devices/{id}/measurements?metric=temperature&from={from}&to={to}&resolution={resolution}";

    @MockitoSpyBean
    MeasurementWriter writer;

    @Autowired
    RabbitTemplate rabbitTemplate;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    GatewayService gateways;

    @Autowired
    DeviceDiscoveryService discovery;

    @Autowired
    DeviceService catalog;

    @Autowired
    DeviceQueries devices;

    @Autowired
    TelemetryQueryService queries;

    @Autowired
    JsonMapper jsonMapper;

    @Autowired
    Clock clock;

    @LocalServerPort
    int port;

    private String gatewayId;
    private UUID fridgeId;
    private UUID hallId;
    private Instant ts;
    private UserSession owner;
    private RestClient http;

    @BeforeEach
    void uniqueGateway() {
        http = RestClient.create("http://localhost:" + port + "/api/v1");
        owner = registerUser();
        gatewayId = gateways.create(owner.id(), "Telemetry test").gateway().externalId();
        ts = clock.instant().truncatedTo(ChronoUnit.SECONDS);
        fridgeId = discover(FRIDGE);
        hallId = discover(HALL);
        catalog.approve(owner.id(), fridgeId);
        catalog.approve(owner.id(), hallId);
    }

    @Test
    void everyMetricOfEverySampleIsWritten() {
        publish(message());

        await().atMost(WAIT).untilAsserted(() -> assertThat(rowCount()).isEqualTo(4));
        assertThat(jdbc.queryForList(
                        "SELECT metric FROM telemetry.measurements WHERE device_id = ?", String.class, fridgeId))
                .containsExactlyInAnyOrder("temperature", "humidity");
    }

    @Test
    void redeliveredMessageDoesNotCreateDuplicates() {
        ValidatedMessageV1 message = message();

        publish(message);
        await().atMost(WAIT).untilAsserted(() -> assertThat(rowCount()).isEqualTo(4));
        publish(message);

        verify(writer, timeout(WAIT.toMillis()).times(2)).write(argThat(this::ownRows), any());
        assertThat(rowCount()).isEqualTo(4);
    }

    @Test
    void failedWriteIsRetriedAndStoredExactlyOnce() {
        doAnswer(invocation -> {
                    invocation.callRealMethod();
                    throw new TransientDataAccessResourceException("simulated database failure");
                })
                .doCallRealMethod()
                .when(writer)
                .write(argThat(this::ownRows), any());

        publish(message());

        await().atMost(WAIT).untilAsserted(() -> assertThat(rowCount()).isEqualTo(4));
        verify(writer, times(2)).write(argThat(this::ownRows), any());
    }

    @Test
    void latestAndHistoryUsePlatformDeviceAndEnforceOwnership() {
        publish(message());
        await().atMost(WAIT).untilAsserted(() -> assertThat(rowCount()).isEqualTo(4));

        MeasurementDto[] latest = http.get()
                .uri("/devices/{id}/latest", hallId)
                .headers(headers -> headers.setBearerAuth(owner.token()))
                .retrieve()
                .body(MeasurementDto[].class);
        assertThat(latest)
                .allSatisfy(row -> assertThat(row.getDeviceId()).isEqualTo(hallId))
                .extracting(MeasurementDto::getMetric)
                .containsExactly("co2_ppm", "temperature");

        var history = history(ts, ts.plusSeconds(1), "raw");
        assertThat(history.getResolution()).isEqualTo("raw");
        assertThat(history.getPoints()).singleElement().satisfies(point -> {
            assertThat(point.getTs().toInstant()).isEqualTo(ts);
            assertThat(point.getValue()).isEqualTo(21.7);
        });
        assertThat(history(ts.minusSeconds(1), ts, "raw").getPoints()).isEmpty();
        assertThat(history(ts.plusNanos(1), ts.plusSeconds(1), "raw").getPoints())
                .isEmpty();
        assertThat(history(ts, ts.plusNanos(1), "raw").getPoints()).hasSize(1);

        Instant hour = ts.truncatedTo(ChronoUnit.HOURS);
        var hourly = history(hour, hour.plusSeconds(3600), "1h");
        assertThat(hourly.getResolution()).isEqualTo("1h");
        assertThat(hourly.getPoints()).singleElement().satisfies(point -> {
            assertThat(point.getTs().toInstant()).isEqualTo(hour);
            assertThat(point.getValue()).isEqualTo(21.7);
            assertThat(point.getMin()).isEqualTo(21.7);
            assertThat(point.getMax()).isEqualTo(21.7);
            assertThat(point.getSamples()).isEqualTo(1L);
        });
        assertThat(history(hour.minusSeconds(6 * 3600), hour.plusSeconds(3600), "raw")
                        .getResolution())
                .isEqualTo("1m");

        UserSession stranger = registerUser();
        OwnershipTestSupport.assertHiddenFromStranger(() -> queries.latest(stranger.id(), hallId));
        OwnershipTestSupport.assertHiddenFromStranger(
                () -> queries.history(stranger.id(), hallId, "temperature", ts, ts.plusSeconds(1), "raw"));
        int latestStatus = http.get()
                .uri("/devices/{id}/latest", hallId)
                .headers(headers -> headers.setBearerAuth(stranger.token()))
                .exchange((request, response) -> response.getStatusCode().value());
        int historyStatus = http.get()
                .uri(HISTORY, hallId, ts, ts.plusSeconds(1), "raw")
                .headers(headers -> headers.setBearerAuth(stranger.token()))
                .exchange((request, response) -> response.getStatusCode().value());
        assertThat(latestStatus).isEqualTo(404);
        assertThat(historyStatus).isEqualTo(404);
    }

    @Test
    void committedMeasurementsReachSseSubscriber() throws Exception {
        var request = HttpRequest.newBuilder(
                        URI.create("http://localhost:" + port + "/api/v1/stream?deviceIds=" + fridgeId))
                .header("Accept", "text/event-stream")
                .header("Authorization", "Bearer " + owner.token())
                .GET()
                .build();
        try (var client = HttpClient.newHttpClient()) {
            var response = client.send(request, HttpResponse.BodyHandlers.ofLines());
            assertThat(response.statusCode()).isEqualTo(200);
            try (var body = response.body()) {
                var lines = new CopyOnWriteArrayList<String>();
                var reader = Thread.ofVirtual().start(() -> body.forEach(lines::add));
                try {
                    await().atMost(WAIT).until(() -> lines.stream().anyMatch(line -> line.contains("stream.ready")));
                    publish(message());
                    await().atMost(WAIT).untilAsserted(() -> {
                        assertThat(lines).anyMatch(line -> line.startsWith("event:") && line.contains("telemetry"));
                        assertThat(lines)
                                .anyMatch(line -> line.startsWith("data:") && line.contains("\"temperature\":4.2"));
                        assertThat(rowCount()).isEqualTo(4);
                    });
                } finally {
                    reader.interrupt();
                }
            }
        }
    }

    private void publish(ValidatedMessageV1 message) {
        rabbitTemplate.convertAndSend(Exchanges.VALIDATED, RoutingKeys.TELEMETRY_V1, message, raw -> {
            raw.getMessageProperties()
                    .setHeader(
                            Headers.X_MESSAGE_ID, message.envelope().messageId().toString());
            raw.getMessageProperties().setHeader(Headers.X_GATEWAY_ID, message.gatewayId());
            return raw;
        });
    }

    /** Пример из контракта, переписанный на gatewayId этого теста, — так его отдал бы ingest. */
    private ValidatedMessageV1 message() {
        Envelope example = jsonMapper.readValue(EXAMPLE.toFile(), Envelope.class);
        var payload = jsonMapper.convertValue(example.payload(), TelemetryPayload.class);
        var samples = payload.samples().stream()
                .map(sample -> new TelemetryPayload.Sample(sample.deviceId(), ts, sample.metrics()))
                .toList();
        Envelope envelope = new Envelope(
                example.schemaVersion(),
                Ids.newId(),
                gatewayId,
                example.type(),
                ts,
                example.bootId(),
                example.seq(),
                new TelemetryPayload(samples),
                example.signature());
        return new ValidatedMessageV1(envelope, ts, gatewayId, false);
    }

    private UUID discover(String externalId) {
        discovery.discover(
                gatewayId,
                Ids.newId(),
                ts,
                new DeviceDiscoveredPayload(externalId, "TEMPERATURE", List.of(), Map.of()));
        return devices.resolveAnyStatus(gatewayId, externalId).orElseThrow().id();
    }

    private UserSession registerUser() {
        String email = Ids.newId() + "@telemetry.example";
        String password = "Test-password-123!";
        var user = http.post()
                .uri("/auth/register")
                .body(Map.of("email", email, "password", password, "displayName", "Telemetry test"))
                .retrieve()
                .body(UserDto.class);
        var session = http.post()
                .uri("/auth/login")
                .body(Map.of("email", email, "password", password))
                .retrieve()
                .body(LoginResponse.class);
        return new UserSession(user.getId(), session.getAccessToken());
    }

    private TelemetryHistoryDto history(Instant from, Instant to, String resolution) {
        return http.get()
                .uri(HISTORY, hallId, from, to, resolution)
                .headers(headers -> headers.setBearerAuth(owner.token()))
                .retrieve()
                .body(TelemetryHistoryDto.class);
    }

    private int rowCount() {
        return jdbc.queryForObject(
                "SELECT count(*) FROM telemetry.measurements WHERE device_id IN (?, ?)",
                Integer.class,
                fridgeId,
                hallId);
    }

    private boolean ownRows(List<Measurement> rows) {
        return rows != null
                && !rows.isEmpty()
                && rows.stream().allMatch(row -> List.of(fridgeId, hallId).contains(row.deviceId()));
    }

    private record UserSession(UUID id, String token) {}
}
