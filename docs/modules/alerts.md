# alerts

Алерты от IDS шлюза: приём `SECURITY_EVENT`, дедупликация, жизненный цикл и счётчики для бейджа.
Схема БД `alerts`. Разрешённые зависимости: `shared`, `devices::api`.

## Модель и хранение

- `alerts.alerts`: UUIDv7, `owner_id` (денормализован из шлюза), `gateway_id`, nullable `device_id`,
  `source` (`GATEWAY_IDS` сегодня; `SYSTEM`/`SERVER_RULE` зарезервированы ADR), `severity`
  (`INFO/WARNING/CRITICAL`), `code`, `message`, `details` JSONB, `status` (`OPEN/ACKNOWLEDGED/RESOLVED`),
  `fingerprint`, `occurrences`, `first/last_occurred_at`, аудит подтверждения и закрытия.
- `alerts.alert_history`: append-only история `RAISED/ACKNOWLEDGED/RESOLVED` с актором и временем.
- `alerts.processed_messages`: `(gateway_id, message_id)` — идемпотентность приёма; TTL 7 дней, чистит
  `ProcessedMessagesCleanup` под ShedLock.
- Внешних ключей между схемами нет: `owner_id`, `gateway_id`, `device_id` — логические ссылки.
- Миграция: `V202612030900__alerts_lifecycle.sql`; уникальный частичный индекс
  `ux_alerts_open_fingerprint` покрывает только `OPEN/ACKNOWLEDGED`. Пока алерт открыт, повторное событие
  увеличивает `occurrences` и `last_occurred_at`; после `RESOLVED` следующее событие открывает новую запись.
- Индексы под фильтры журнала: владелец+время, устройство+время, владелец+severity (открытые),
  владелец+status/source/gateway. Сортировка keyset — `(last_occurred_at DESC, id DESC)`.

## Приём события

`AlertsListener` (`@WorkerRole`) читает `q.alerts.inbound` — binding `senso.validated` / `security.event.v1`.
Топология (`AlertsTopology`) объявляет quorum-очередь с DLX `senso.dlq` / `failed`; ошибка обработки проходит
3 повтора листенера и уходит в `q.dlq.failed`. Ack — после коммита транзакции.

`AlertIngestService` в одной транзакции:

1. Находит шлюз через `DeviceQueries.resolveGateway` (`devices::api`) и берёт `owner_id`.
2. Валидирует payload: severity из каталога, `code` по `^[A-Z0-9_]{3,64}$`, message 1..2000. Невалидное
   сообщение не помечается обработанным — транзакция откатывается, листенер повторит и отправит в DLQ.
3. Резервирует `(gateway_id, message_id)` в `processed_messages`; повтор того же сообщения — no-op и метрика
   `alerts_ingest_total{result="duplicate"}`. Дедупликация по `messageId` важнее, чем по fingerprint:
   retransmission не должна накручивать `occurrences`.
4. Ищет устройство через `DeviceQueries.resolveAnyStatus` (алерт фиксируется и для `PENDING/DISABLED`,
   владелец всё равно определяется шлюзом). Если устройства нет — `device_id = null`.
5. Делает `INSERT ... ON CONFLICT (fingerprint) WHERE status IN ('OPEN','ACKNOWLEDGED') DO UPDATE`:
   инкремент `occurrences`, `LEAST(first_occurred_at)`, `GREATEST(last_occurred_at)`, обновление severity,
   message, details. Одна SQL-операция исключает гонку двух доставок одной серии.
6. При открытии пишет `RAISED` в историю и публикует `AlertRaisedV1` через outbox Spring Modulith
   (`@Externalized` → `senso.notifications` / `alert.created`). При продлении события нет.

Fingerprint — `sha256(gatewayExternalId | deviceExternalId | code)` (hex). Используются внешние id, а не
platform UUID: fingerprint не меняется, если устройство обнаружено после первого алерта. Событие уровня шлюза
(`deviceId == null`) — отдельная серия.

`details` — JSONB, собранный из `payload.details` плюс `detector{name,version}` (payload wins при коллизии).
Текст шлюза хранится и отдаётся как есть, без интерпретации как HTML/SQL.

## Жизненный цикл и запросы

`AlertService` реализует `AlertQueries` и `AlertCommands`; проверка владельца — в сервисе: чужой алерт
неотличим от несуществующего (`NotFoundException` → 404).

- `find/1` — владелец и алерт; `list` — фильтры `deviceId`, `gatewayId`, `severity`, `status`, `source`,
  `from`, `to` и keyset-курсор; `summary` — открытые/подтверждённые/закрытые и открытые по severity.
- `acknowledge`: `OPEN → ACKNOWLEDGED`, повтор идемпотентен, `RESOLVED → ACKNOWLEDGED` — `ConflictException`.
- `resolve`: `OPEN/ACKNOWLEDGED → RESOLVED`, повтор идемпотентен.
- Смена статуса пишет историю и публикует `AlertStateChangedV1` (`alert.updated`) через outbox.
- Команды блокируют строку алерта (`PESSIMISTIC_WRITE`), чтобы два инстанса не переписали аудит.

REST-эндпоинты `GET /alerts`, `GET /alerts/{id}`, `POST /alerts/{id}:acknowledge|resolve`, `GET /alerts/summary`
пока не добавлены: их нет в `contracts/openapi/senso-api.v1.yaml`, а в проекте ещё отсутствуют security
filter chain и реализация `CurrentUserId`. Публичный сервисный API уже готов для тонкого контроллера.
Следующий PR: согласовать контракт в `senso-contracts`, затем добавить `@ApiRole`-контроллер и негативные
HTTP-тесты на владение.

## Публичный API

`AlertQueries` — `AlertView find(ownerId, alertId)`, `CursorPage<AlertView> list(ownerId, AlertFilter, params)`,
`AlertSummary summary(ownerId)`.

`AlertCommands` — `acknowledge(ownerId, alertId)`, `resolve(ownerId, alertId)`.

События в `alerts.api.events`: `AlertRaisedV1`, `AlertStateChangedV1`. Поля — только `UUID`, `String`, `Instant`,
`int`; оба события внешне публикуются через outbox в `senso.notifications`.

## Метрики и логи

- `alerts_raised_total{severity,source}` — новые алерты (имя метрики Micrometer `alerts.raised`; Prometheus
  резервирует суффикс `_created` для timestamp-серий, поэтому `alerts.created` было бы экспортировано как
  `alerts_total`).
- `alerts_ingest_total{result=created|updated|duplicate}` — обработка входящих событий.
- `alerts_state_changed_total{status=acknowledged|resolved}` — переходы жизненного цикла.
- `alerts_open` — gauge по БД (незакрытые алерты).
- MDC: `gatewayId`, `messageId`, `deviceId`, `userId` (и `alertId` для команд). Текст алерта и MQTT-пароли
  не логируются.

## Проверки

Unit: `AlertTest` (переходы, идемпотентность, defensive JSON), `AlertFingerprintTest`,
`AlertIngestServiceTest` (дедупликация, outbox, неизвестный шлюз, невалидный payload),
`AlertServiceTest` (владение, курсор, фильтры, сводка).

`AlertsIT` — Testcontainers PostgreSQL и RabbitMQ: сообщение в `senso.validated` → строка в `alerts.alerts`,
повтор `messageId` не меняет алерт, новое сообщение с тем же fingerprint инкрементит `occurrences`,
ack/resolve пишут историю, после `RESOLVED` событие открывает новый алерт, чужой владелец не видит данные,
фильтры и курсор обходят журнал без дублей и пропусков.
