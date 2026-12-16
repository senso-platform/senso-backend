package dev.senso.core.alerts;

import static dev.senso.core.support.OwnershipTestSupport.STRANGER;
import static dev.senso.core.support.OwnershipTestSupport.assertHiddenFromStranger;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import dev.senso.contracts.internal.ValidatedMessageV1;
import dev.senso.contracts.messaging.Exchanges;
import dev.senso.contracts.messaging.RoutingKeys;
import dev.senso.contracts.mqtt.Envelope;
import dev.senso.contracts.mqtt.MessageType;
import dev.senso.contracts.mqtt.payload.DeviceDiscoveredPayload;
import dev.senso.contracts.mqtt.payload.SecurityEventPayload;
import dev.senso.core.IntegrationTestBase;
import dev.senso.core.alerts.api.AlertCommands;
import dev.senso.core.alerts.api.AlertFilter;
import dev.senso.core.alerts.api.AlertQueries;
import dev.senso.core.alerts.api.AlertSeverity;
import dev.senso.core.alerts.api.AlertSource;
import dev.senso.core.alerts.api.AlertStatus;
import dev.senso.core.alerts.api.AlertSummary;
import dev.senso.core.alerts.api.AlertView;
import dev.senso.core.devices.api.DeviceView;
import dev.senso.core.devices.api.GatewayView;
import dev.senso.core.devices.internal.service.DeviceDiscoveryService;
import dev.senso.core.devices.internal.service.DeviceService;
import dev.senso.core.devices.internal.service.GatewayService;
import dev.senso.kernel.error.ConflictException;
import dev.senso.kernel.error.NotFoundException;
import dev.senso.kernel.id.Ids;
import dev.senso.kernel.page.Cursor;
import dev.senso.kernel.page.CursorPage;
import dev.senso.kernel.page.PageRequestParams;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.modulith.test.ApplicationModuleTest;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;

/**
 * End-to-end worker test: a message on {@code senso.validated} (as ingest publishes it) becomes an alert in the
 * {@code alerts} schema, survives redelivery, extends by fingerprint and supports the owner lifecycle.
 *
 * <p>Every test creates its own owner and gateway, so tests do not see each other's rows. The listener is bound to
 * the shared queue, hence {@code @DirtiesContext} at class level.
 */
@ActiveProfiles("worker")
@ApplicationModuleTest(
        mode = ApplicationModuleTest.BootstrapMode.ALL_DEPENDENCIES,
        webEnvironment = SpringBootTest.WebEnvironment.NONE)
@TestPropertySource(
        properties = {
            "spring.flyway.enabled=true",
            "spring.rabbitmq.listener.simple.retry.initial-interval=50ms",
            "spring.rabbitmq.listener.simple.retry.max-interval=100ms"
        })
@DirtiesContext
class AlertsIT extends IntegrationTestBase {

    private static final Duration WAIT = Duration.ofSeconds(15);
    private static final Instant DETECTED = Instant.parse("2026-12-03T09:00:00Z");

    @Autowired
    RabbitTemplate rabbitTemplate;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    GatewayService gateways;

    @Autowired
    DeviceDiscoveryService discovery;

    @Autowired
    DeviceService devices;

    @Autowired
    AlertQueries queries;

    @Autowired
    AlertCommands commands;

    private UUID owner;
    private GatewayView gateway;
    private DeviceView device;

    @BeforeEach
    void ownerAndGateway() {
        owner = createOwner();
        gateway = gateways.create(owner, "alerts-it").gateway();
        discovery.discover(
                gateway.externalId(),
                Ids.newId(),
                DETECTED,
                new DeviceDiscoveredPayload("sensor-1", "TEMPERATURE", null, Map.of("label", "fridge")));
        device = devices.list(owner, gateway.id(), new PageRequestParams(50, null))
                .items()
                .getFirst();
        device = devices.approve(owner, device.id());
    }

    @Test
    void securityEventOpensOneAlertAndResolvesTheDevice() {
        UUID messageId = Ids.newId();
        publish(messageId, payload());
        UUID alertId = awaitAlert();

        Map<String, Object> row = jdbc.queryForMap("""
                SELECT owner_id, gateway_id, device_id, source, severity, code, message, status, occurrences,
                       first_occurred_at, last_occurred_at
                FROM alerts.alerts WHERE id = ?
                """, alertId);
        assertThat(row.get("owner_id")).isEqualTo(owner);
        assertThat(row.get("gateway_id")).isEqualTo(gateway.id());
        assertThat(row.get("device_id")).isEqualTo(device.id());
        assertThat(row.get("source")).isEqualTo("GATEWAY_IDS");
        assertThat(row.get("severity")).isEqualTo("CRITICAL");
        assertThat(row.get("code")).isEqualTo("PHYSICAL_ANOMALY");
        assertThat(row.get("message")).isEqualTo("Температура -500.0 °C вне физически допустимого диапазона");
        assertThat(row.get("status")).isEqualTo("OPEN");
        assertThat(row.get("occurrences")).isEqualTo(1);
        assertThat(instant(row.get("first_occurred_at"))).isEqualTo(DETECTED);
        assertThat(instant(row.get("last_occurred_at"))).isEqualTo(DETECTED);
        assertThat(details(alertId)).contains("temperature", "detector", "ids");

        AlertView view = queries.find(owner, alertId);
        assertThat(view.ownerId()).isEqualTo(owner);
        assertThat(view.deviceId()).isEqualTo(device.id());
        assertThat(view.details()).containsKey("detector");
        assertThat(view.occurrences()).isEqualTo(1);

        assertThat(historyActions(alertId)).containsExactly("RAISED");
        AlertSummary summary = queries.summary(owner);
        assertThat(summary.open()).isEqualTo(1);
        assertThat(summary.criticalUnresolved()).isEqualTo(1);
        assertThat(summary.unresolved()).isEqualTo(1);
    }

    @Test
    void redeliveryOfTheSameMessageIdDoesNotCreateOrExtendTheAlert() {
        UUID messageId = Ids.newId();
        publish(messageId, payload());
        UUID alertId = awaitAlert();

        publish(messageId, payload());

        await().during(Duration.ofSeconds(1)).atMost(WAIT).untilAsserted(() -> {
            assertThat(alertCount()).isEqualTo(1);
            assertThat(occurrences(alertId)).isEqualTo(1);
            assertThat(historyActions(alertId)).containsExactly("RAISED");
        });
    }

    @Test
    void aNewMessageWithTheSameFingerprintExtendsTheOpenAlert() {
        UUID alertId = awaitAfterPublishing(Ids.newId(), payload());
        publish(Ids.newId(), payload(DETECTED.plusSeconds(10), "CRITICAL"));

        await().atMost(WAIT).untilAsserted(() -> {
            assertThat(alertCount()).isEqualTo(1);
            assertThat(occurrences(alertId)).isEqualTo(2);
            assertThat(lastOccurredAt(alertId)).isEqualTo(DETECTED.plusSeconds(10));
            assertThat(firstOccurredAt(alertId)).isEqualTo(DETECTED);
        });
    }

    @Test
    void acknowledgeResolveAndReopenOnANewOccurrence() {
        UUID alertId = awaitAfterPublishing(Ids.newId(), payload());

        AlertView acknowledged = commands.acknowledge(owner, alertId);
        assertThat(acknowledged.status()).isEqualTo(AlertStatus.ACKNOWLEDGED);
        assertThat(acknowledged.acknowledgedBy()).isEqualTo(owner);
        assertThat(historyActions(alertId)).containsExactly("RAISED", "ACKNOWLEDGED");

        AlertView resolved = commands.resolve(owner, alertId);
        assertThat(resolved.status()).isEqualTo(AlertStatus.RESOLVED);
        assertThat(resolved.resolvedBy()).isEqualTo(owner);
        assertThat(historyActions(alertId)).containsExactly("RAISED", "ACKNOWLEDGED", "RESOLVED");
        assertThat(queries.history(owner, alertId))
                .extracting(item -> item.action())
                .containsExactly("RAISED", "ACKNOWLEDGED", "RESOLVED");
        assertThat(commands.resolve(owner, alertId).status()).isEqualTo(AlertStatus.RESOLVED);

        publish(Ids.newId(), payload(DETECTED.plusSeconds(60), "CRITICAL"));

        await().atMost(WAIT).untilAsserted(() -> assertThat(alertCount()).isEqualTo(2));
        UUID reopened = jdbc.queryForObject(
                "SELECT id FROM alerts.alerts WHERE gateway_id = ? AND status = 'OPEN'", UUID.class, gateway.id());
        assertThat(reopened).isNotEqualTo(alertId);
        assertThat(queries.find(owner, alertId).status()).isEqualTo(AlertStatus.RESOLVED);
        assertThat(queries.find(owner, reopened).status()).isEqualTo(AlertStatus.OPEN);
        assertThatThrownBy(() -> commands.acknowledge(owner, alertId)).isInstanceOf(ConflictException.class);
    }

    @Test
    void strangerCannotReadOrChangeAlertsAndListsStayOwnerScoped() {
        UUID alertId = awaitAfterPublishing(Ids.newId(), payload());

        assertHiddenFromStranger(() -> queries.find(STRANGER, alertId));
        assertHiddenFromStranger(() -> queries.history(STRANGER, alertId));
        assertHiddenFromStranger(() -> commands.acknowledge(STRANGER, alertId));
        assertHiddenFromStranger(() -> commands.resolve(STRANGER, alertId));
        assertThat(queries.list(STRANGER, AlertFilter.empty(), new PageRequestParams(50, null))
                        .items())
                .isEmpty();
        assertThat(queries.summary(STRANGER)).isEqualTo(new AlertSummary(0, 0, 0, 0, 0, 0));

        assertThat(queries.list(owner, AlertFilter.empty(), new PageRequestParams(50, null))
                        .items())
                .extracting(AlertView::id)
                .containsExactly(alertId);
        assertThat(queries.list(
                                owner,
                                new AlertFilter(null, null, AlertSeverity.INFO, null, null, null, null),
                                new PageRequestParams(50, null))
                        .items())
                .isEmpty();
    }

    @Test
    void gatewayLevelEventHasNoDeviceAndInvalidOwnerIsRejected() {
        SecurityEventPayload payload = new SecurityEventPayload(
                null, "WARNING", "SIGNATURE_INVALID", "signature invalid", DETECTED, null, null);
        UUID alertId = awaitAfterPublishing(Ids.newId(), payload);

        assertThat(jdbc.queryForObject("SELECT device_id FROM alerts.alerts WHERE id = ?", UUID.class, alertId))
                .isNull();
        assertThatThrownBy(() -> queries.find(null, alertId)).isInstanceOf(NotFoundException.class);
    }

    @Test
    void filtersAndCursorTraverseAlertsNewestFirst() {
        UUID oldest = awaitAfterPublishing(Ids.newId(), payload(DETECTED, "INFO", "VALUE_OUT_OF_RANGE"));
        UUID middle = awaitAfterPublishing(Ids.newId(), payload(DETECTED.plusSeconds(10), "WARNING", "SPIKE"));
        UUID newest =
                awaitAfterPublishing(Ids.newId(), payload(DETECTED.plusSeconds(20), "CRITICAL", "TAMPER_SUSPECTED"));

        List<UUID> seen = new ArrayList<>();
        String cursor = null;
        do {
            CursorPage<AlertView> page = queries.list(owner, AlertFilter.empty(), new PageRequestParams(1, cursor));
            page.items().forEach(alert -> seen.add(alert.id()));
            cursor = page.nextCursor();
        } while (cursor != null);

        assertThat(seen).containsExactly(newest, middle, oldest).doesNotHaveDuplicates();
        assertThat(Cursor.decode(queries.list(owner, AlertFilter.empty(), new PageRequestParams(2, null))
                                .nextCursor())
                        .timestamp())
                .isEqualTo(DETECTED.plusSeconds(10));
        assertThat(queries.list(
                                owner,
                                new AlertFilter(null, null, null, null, null, DETECTED.plusSeconds(5), null),
                                new PageRequestParams(50, null))
                        .items())
                .extracting(AlertView::id)
                .containsExactly(newest, middle);
        assertThat(queries.list(
                                owner,
                                new AlertFilter(
                                        null, null, null, AlertStatus.OPEN, AlertSource.GATEWAY_IDS, null, null),
                                new PageRequestParams(50, null))
                        .items())
                .hasSize(3);
        assertThat(queries.list(
                                owner,
                                new AlertFilter(null, null, null, AlertStatus.RESOLVED, null, null, null),
                                new PageRequestParams(50, null))
                        .items())
                .isEmpty();
    }

    private UUID awaitAfterPublishing(UUID messageId, SecurityEventPayload payload) {
        publish(messageId, payload);
        return awaitAlert();
    }

    private UUID awaitAlert() {
        await().atMost(WAIT).untilAsserted(() -> assertThat(alertCount()).isGreaterThanOrEqualTo(1));
        return jdbc.queryForObject(
                "SELECT id FROM alerts.alerts WHERE gateway_id = ? ORDER BY first_occurred_at DESC, id DESC LIMIT 1",
                UUID.class,
                gateway.id());
    }

    private void publish(UUID messageId, SecurityEventPayload payload) {
        Envelope envelope = new Envelope(
                1, messageId, gateway.externalId(), MessageType.SECURITY_EVENT, DETECTED, "boot-1", 1L, payload, null);
        rabbitTemplate.convertAndSend(
                Exchanges.VALIDATED,
                RoutingKeys.SECURITY_EVENT_V1,
                new ValidatedMessageV1(envelope, DETECTED.plusSeconds(1), gateway.externalId(), false));
    }

    private SecurityEventPayload payload() {
        return payload(DETECTED, "CRITICAL");
    }

    private SecurityEventPayload payload(Instant detectedAt, String severity) {
        return payload(detectedAt, severity, "PHYSICAL_ANOMALY");
    }

    private SecurityEventPayload payload(Instant detectedAt, String severity, String code) {
        return new SecurityEventPayload(
                "sensor-1",
                severity,
                code,
                "Температура -500.0 °C вне физически допустимого диапазона",
                detectedAt,
                new SecurityEventPayload.Detector("ids", "0.3.1"),
                Map.of("metric", "temperature", "value", -500.0));
    }

    private int alertCount() {
        return jdbc.queryForObject(
                "SELECT count(*) FROM alerts.alerts WHERE gateway_id = ?", Integer.class, gateway.id());
    }

    private int occurrences(UUID alertId) {
        return jdbc.queryForObject("SELECT occurrences FROM alerts.alerts WHERE id = ?", Integer.class, alertId);
    }

    private Instant firstOccurredAt(UUID alertId) {
        return jdbc.queryForObject(
                        "SELECT first_occurred_at FROM alerts.alerts WHERE id = ?", OffsetDateTime.class, alertId)
                .toInstant();
    }

    private Instant lastOccurredAt(UUID alertId) {
        return jdbc.queryForObject(
                        "SELECT last_occurred_at FROM alerts.alerts WHERE id = ?", OffsetDateTime.class, alertId)
                .toInstant();
    }

    private List<String> historyActions(UUID alertId) {
        return jdbc.queryForList(
                "SELECT action FROM alerts.alert_history WHERE alert_id = ? ORDER BY id", String.class, alertId);
    }

    private String details(UUID alertId) {
        return jdbc.queryForObject("SELECT details::text FROM alerts.alerts WHERE id = ?", String.class, alertId);
    }

    private UUID createOwner() {
        UUID id = Ids.newId();
        jdbc.update("""
                INSERT INTO identity.users (id, email, display_name, password_hash)
                VALUES (?, ?, 'alerts test', 'unused-test-hash')
                """, id, id + "@alerts.test");
        return id;
    }

    private static Instant instant(Object value) {
        if (value instanceof OffsetDateTime offset) {
            return offset.toInstant();
        }
        if (value instanceof java.sql.Timestamp timestamp) {
            return timestamp.toInstant();
        }
        throw new AssertionError("Unexpected timestamp type: " + value);
    }
}
