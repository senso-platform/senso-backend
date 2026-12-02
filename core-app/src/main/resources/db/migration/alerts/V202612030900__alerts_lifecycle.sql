-- Схема alerts: алерты IDS шлюза, история жизненного цикла и дедупликация сообщений (ADR-0001 §8.4).
-- Внешних ключей между схемами нет: owner_id, gateway_id и device_id — логические ссылки.
CREATE SCHEMA IF NOT EXISTS alerts;

CREATE TABLE alerts.alerts
(
    id                uuid PRIMARY KEY,
    owner_id          uuid         NOT NULL,
    gateway_id        uuid         NOT NULL,
    device_id         uuid,
    source            varchar(16)  NOT NULL
                      CHECK (source IN ('GATEWAY_IDS', 'SYSTEM', 'SERVER_RULE')),
    severity          varchar(16)  NOT NULL
                      CHECK (severity IN ('INFO', 'WARNING', 'CRITICAL')),
    code              varchar(64)  NOT NULL
                      CHECK (code ~ '^[A-Z0-9_]{3,64}$'),
    message           text         NOT NULL
                      CHECK (char_length(message) BETWEEN 1 AND 2000),
    details           jsonb        NOT NULL DEFAULT '{}'::jsonb
                      CHECK (jsonb_typeof(details) = 'object'),
    status            varchar(16)  NOT NULL DEFAULT 'OPEN'
                      CHECK (status IN ('OPEN', 'ACKNOWLEDGED', 'RESOLVED')),
    fingerprint       varchar(128) NOT NULL,
    occurrences       int          NOT NULL DEFAULT 1
                      CHECK (occurrences > 0),
    first_occurred_at timestamptz  NOT NULL,
    last_occurred_at  timestamptz  NOT NULL,
    acknowledged_by   uuid,
    acknowledged_at   timestamptz,
    resolved_by       uuid,
    resolved_at       timestamptz,
    created_at        timestamptz  NOT NULL,
    CONSTRAINT ck_alerts_occurrence_order CHECK (last_occurred_at >= first_occurred_at)
);

-- Пока алерт OPEN/ACKNOWLEDGED, повторное событие с тем же fingerprint инкрементит occurrences.
-- RESOLVED выведен из индекса, поэтому следующее событие открывает новую запись.
CREATE UNIQUE INDEX ux_alerts_open_fingerprint ON alerts.alerts (fingerprint)
    WHERE status IN ('OPEN', 'ACKNOWLEDGED');

-- Основной порядок журнала: keyset-пагинация по (last_occurred_at, id).
CREATE INDEX ix_alerts_owner_time ON alerts.alerts (owner_id, last_occurred_at DESC, id DESC);
CREATE INDEX ix_alerts_device_time ON alerts.alerts (device_id, last_occurred_at DESC);
CREATE INDEX ix_alerts_open ON alerts.alerts (owner_id, severity, last_occurred_at DESC)
    WHERE status <> 'RESOLVED';
-- Фильтры списка: status/source/gateway в паре с владельцем.
CREATE INDEX ix_alerts_owner_status_time ON alerts.alerts (owner_id, status, last_occurred_at DESC, id DESC);
CREATE INDEX ix_alerts_owner_source_time ON alerts.alerts (owner_id, source, last_occurred_at DESC, id DESC);
CREATE INDEX ix_alerts_owner_gateway_time ON alerts.alerts (owner_id, gateway_id, last_occurred_at DESC, id DESC);

CREATE TABLE alerts.alert_history
(
    id       bigserial PRIMARY KEY,
    alert_id uuid        NOT NULL REFERENCES alerts.alerts (id) ON DELETE CASCADE,
    at       timestamptz NOT NULL,
    actor    uuid,
    action   varchar(32) NOT NULL
             CHECK (action IN ('RAISED', 'ACKNOWLEDGED', 'RESOLVED')),
    details  jsonb       NOT NULL DEFAULT '{}'::jsonb
             CHECK (jsonb_typeof(details) = 'object')
);

CREATE INDEX ix_alert_history_alert_at ON alerts.alert_history (alert_id, at DESC, id DESC);

-- Идемпотентность приёма SECURITY_EVENT: повтор с тем же (gateway_id, message_id) ничего не меняет.
-- TTL записи чистит планировщик модуля.
CREATE TABLE alerts.processed_messages
(
    gateway_id   uuid        NOT NULL,
    message_id   uuid        NOT NULL,
    processed_at timestamptz NOT NULL,
    PRIMARY KEY (gateway_id, message_id)
);

CREATE INDEX ix_alerts_processed_at ON alerts.processed_messages (processed_at);
