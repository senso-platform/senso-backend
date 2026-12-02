# realtime

SSE-поток для браузера: новые алерты, события устройств и шлюзов, живые значения телеметрии
(ADR-0001 §9.3). Модуль только **доставляет** чужие события: ничего не хранит (схемы БД нет), бизнес-правил
алертов и телеметрии не содержит. Работает только в роли `api`.
Разрешённые зависимости: `devices::api` (проверка прав на устройство), `alerts::api` (пока не используется),
инфраструктура `shared`.

## Зачем отдельный модуль

`telemetry` и `alerts` отвечают за данные: принять, проверить, сохранить, отдать историю. `realtime` отвечает за
соединения с браузерами: кто подключён, на что подписан, кому положено событие, что делать при обрыве. Это
другой жизненный цикл (соединение живёт минуты, держится в памяти конкретного инстанса `core-api`) и другая роль
(`api`, а запись телеметрии и алертов — `worker`). Если поместить SSE в `telemetry`, алертам пришлось бы ходить в
`telemetry`, и наоборот.

## Как устроено

```
senso.notifications (fanout) ─► анонимная очередь инстанса ─► NotificationsListener ─┐
                                                                                     ├► RealtimeDispatcher ─► SseConnectionRegistry ─► SSE
senso.live (topic, device.<uuid>) ─► анонимная очередь ─► LiveTelemetryListener ─► LiveValueThrottle ┘
GET /api/v1/stream ─► RealtimeStreamController ─► RealtimeStreamService ─► DeviceQueries.find (права)
                                                                       └► SseConnectionRegistry ─► LiveBindings (привязки device.<uuid>)
```

| Класс | Пакет | Ответственность |
| --- | --- | --- |
| `RealtimeProperties` | `internal` | Настройки `senso.realtime.*` (значения по умолчанию из ADR) |
| `RealtimeConfiguration` | `internal` | Подключает настройки в роли api |
| `SseConnection` | `internal` | Одно соединение: пользователь, устройства, срок, монотонный `id`, отправка, закрытие |
| `SseConnectionRegistry` | `internal` | Реестр соединений инстанса, адресация по владельцу и по устройству, счётчик подписчиков |
| `LiveValueThrottle` | `internal` | Не чаще 1 значения в секунду на устройство, лишнее сжимается до последнего |
| `RealtimeDispatcher` | `internal` | Рассылка, удаление ушедших клиентов, heartbeat, закрытие по сроку, метрики |
| `RealtimeStreamService` | `internal` | Открытие потока: лимиты, проверка прав, регистрация, событие `stream.ready` |
| `RealtimeStreamController` | `internal.web` | `GET /api/v1/stream` |
| `RealtimeTopology` | `internal.messaging` | Анонимные очереди инстанса, привязка к `senso.notifications`, объявление обменников |
| `LiveBindings` | `internal.messaging` | Динамические привязки `device.<uuid>`, восстановление после переподключения к брокеру |
| `NotificationsListener` | `internal.messaging` | `senso.notifications` → владельцу |
| `LiveTelemetryListener` | `internal.messaging` | `senso.live` → подписчикам устройства |
| `RealtimeMaintenance` | `internal.messaging` | Heartbeat каждые 15 с; раз в 250 мс отложенные значения и закрытие просроченных потоков |

Диаграммы: [компоненты](../uml/realtime-components.puml), [классы](../uml/realtime-class-diagram.puml),
[доставка телеметрии](../uml/realtime-telemetry-sequence.puml),
[подключение и права](../uml/realtime-connect-sequence.puml).

### Почему анонимные очереди

SSE-соединение живёт в памяти одного процесса. Если бы все инстансы `core-api` читали общую очередь, событие для
пользователя могло бы достаться инстансу, у которого нет его соединения. Поэтому у каждого инстанса своя очередь:
fanout кладёт копию уведомления в каждую, инстанс сам отбрасывает то, что не адресовано его соединениям. Очереди
exclusive и auto-delete (исчезают вместе с инстансом), поэтому они не quorum и без DLX — осознанное исключение из
AGENTS.md §6: потеря на «последней миле» допустима, состояние клиент перезапрашивает через REST.

## Входящие сообщения (ожидаемые форматы)

Публикаторов пока нет: события alerts/devices и публикатор `senso.live` в telemetry не реализованы. Форматы ниже
— предложение realtime для владельцев этих модулей.

### `senso.notifications` (fanout, публикуют alerts и devices через outbox, `@Externalized`)

- **Ключ маршрутизации = имя SSE-события**: `alert.created`, `alert.updated`, `device.updated`, `gateway.status`.
  Fanout не маршрутизирует по ключу, но передаёт его с сообщением. С Spring Modulith это
  `@Externalized("senso.notifications::alert.created")`.
- **Тело** — JSON-объект с обязательным `ownerId` (UUID). Весь объект уходит владельцу в `data:` как есть
  (переформатированный в одну строку), поэтому в событии не должно быть полей, которые владельцу видеть нельзя.

```json
{ "ownerId": "0195...", "alertId": "0195...", "deviceId": "0195...", "severity": "CRITICAL",
  "code": "PHYSICAL_ANOMALY", "occurredAt": "2026-12-02T10:15:30Z" }
```

Отбрасываются (лог WARN + метрика `realtime.messages.dropped{source="notifications",reason}`): ключ не похож на
имя события (`[a-z][a-z0-9_-]*(.[a-z][a-z0-9_-]*)*`, до 64 символов), имена `telemetry` и `stream.*` (их
отправляет сам realtime), тело не JSON-объект, нет `ownerId`. Повторов нет.

### `senso.live` (topic, публикует telemetry после коммита записи)

- Ключ `device.<uuid>` — `RoutingKeys.liveDevice(deviceId)` из `messaging-contracts`.
- Тело — JSON-объект с обязательным `deviceId`, **равным uuid из ключа**; иначе сообщение отбрасывается
  (`reason="device-mismatch"`): ошибка публикатора не должна показать владельцу устройства A значения устройства B.

```json
{ "deviceId": "0195...", "ts": "2026-12-02T10:15:29.500Z", "metrics": { "temperature": 4.2, "humidity": 41.0 } }
```

## Исходящий поток: `GET /api/v1/stream`

| Параметр | Значение |
| --- | --- |
| Заголовки запроса | `Authorization: Bearer <access JWT>`, `Accept: text/event-stream` |
| `deviceIds` | Необязательный, UUID через запятую, не больше 20. Только для живой телеметрии |
| Ответ | `200 text/event-stream`, заголовки `Cache-Control: no-cache`, `X-Accel-Buffering: no` |
| Ошибки (RFC 9457) | `401` нет пользователя; `400` больше 20 устройств или не UUID; `404` хотя бы одно устройство чужое или не существует (поток не открывается); `429` больше 5 потоков у пользователя |

События:

| `event` | Когда | `data` |
| --- | --- | --- |
| `stream.ready` | Сразу после открытия | `{"connectionId","deviceIds","closesAt"}` |
| `alert.created`, `alert.updated`, `device.updated`, `gateway.status` | Событие владельца | Тело уведомления |
| `telemetry` | Живое значение подписанного устройства, не чаще 1 в секунду | Тело из `senso.live` |
| комментарий `: heartbeat` | Каждые 15 секунд | — |

`id` растёт монотонно в пределах соединения. `Last-Event-ID` при переподключении не используется: пропущенное
не досылается (ADR-0001 §9.3). Поток закрывается сервером через 15 минут (срок access-токена).

## Безопасность и разграничение доступа

- Пользователь берётся только из `CurrentUserId` (проверенный JWT), никогда из параметров.
  **Пока в `shared.security` нет реализации `CurrentUserId`, поток всегда отвечает 401.**
- Права на каждое устройство из `deviceIds` проверяет `devices` (`DeviceQueries.find`). Один чужой id — `404`,
  поток не открывается.
- Уведомления адресуются по `ownerId`: соединения других пользователей их не получают ни при каких условиях.
- Живые значения уходят только соединениям, подписанным на устройство; привязка в брокере есть только у
  проверенных устройств; `deviceId` тела сверяется с ключом.
- Изменение прав во время соединения (устройство отключили, шлюз удалили) применяется не позже чем через 15
  минут, при следующем подключении. Событий devices, на которые можно было бы реагировать сразу, пока нет.
- Лимиты: 20 устройств на поток, 5 потоков на пользователя (на инстанс), 1 значение в секунду на устройство.

## Подключение фронтенда

Нативный `EventSource` не передаёт `Authorization`, поэтому `@microsoft/fetch-event-source`:

```ts
import { fetchEventSource } from '@microsoft/fetch-event-source';

const ctrl = new AbortController();
await fetchEventSource(`/api/v1/stream?deviceIds=${ids.join(',')}`, {
  headers: { Authorization: `Bearer ${accessToken}` },
  signal: ctrl.signal,
  openWhenHidden: true,
  onmessage(ev) {
    if (ev.event === 'telemetry') updateLive(JSON.parse(ev.data));
    if (ev.event.startsWith('alert.')) refreshBadge(JSON.parse(ev.data));
  },
  async onclose() {
    // сервер закрыл поток (истёк срок): обновить токен, перечитать состояние и подключиться снова
    await refreshAccessToken();
    await reloadAlertSummaryAndCards();   // GET /alerts/summary, карточки
    throw new Error('reconnect');          // fetch-event-source переподключится
  },
});
```

После любого переподключения клиент перезапрашивает состояние через REST: пропущенное поток не досылает.
Через nginx: `proxy_buffering off; proxy_read_timeout 1h;`.

## Метрики

`sse.connections` (gauge, Prometheus `sse_connections`), `sse.events.sent{event}` (`sse_events_sent_total`),
`realtime.messages.dropped{source,reason}`.

## Тесты

| Тест | Что проверяет |
| --- | --- |
| `SseConnectionTest` | Монотонные `id`, поведение после ухода клиента, повторное закрытие |
| `LiveValueThrottleTest` | 1 значение в секунду, сжатие до последнего, независимость устройств, очистка |
| `SseConnectionRegistryTest` | Адресация по владельцу/устройству, привязки «первый/последний», откат при сбое брокера |
| `RealtimeDispatcherTest` | Событие только владельцу, удаление ушедших клиентов, heartbeat, закрытие по сроку |
| `NotificationsListenerTest` | Доставка владельцу, отброс мусора и опасных имён событий без исключений |
| `LiveTelemetryListenerTest` | Доставка подписчикам, несовпадение `deviceId`, неверный ключ, троттлинг |
| `RealtimeStreamServiceTest` | Чужое устройство → 404 и ничего не зарегистрировано, лимиты 400/429 |
| `RealtimeStreamControllerTest` | 401 без пользователя, 400 на не-UUID, 404, асинхронный ответ |
| `RealtimeIT` | Настоящие RabbitMQ и HTTP: алерт только владельцу, телеметрия только подписчику, 404/401/400 |
| `ArchitectureTest` | Границы модуля и роли листенеров/планировщиков (общий тест проекта) |

```bash
./mvnw spotless:apply
./mvnw -pl core-app -am test -Dtest='*Realtime*,*Sse*,*LiveValue*,*Notifications*,*LiveTelemetry*' -Dsurefire.failIfNoSpecifiedTests=false
./mvnw verify   # всё, нужен Docker
```

## Ручная проверка

Полностью вручную поток можно проверить, только когда появится проверка JWT (`shared.security`): сейчас
`/stream` отвечает 401 любому запросу, и это правильно. До этого сквозную проверку делает `RealtimeIT`.

1. `docker compose -f deploy/docker-compose.yml up -d` — PostgreSQL и RabbitMQ.
2. `./mvnw -pl core-app -am spring-boot:run -Dspring-boot.run.profiles=local`.
3. Без токена: `curl -i -N http://localhost:8080/api/v1/stream` → `401`, `application/problem+json`.
4. После появления security: получить access-токен через вход (путь — по контракту identity), затем
   `curl -N -H "Authorization: Bearer $TOKEN" -H "Accept: text/event-stream" "http://localhost:8080/api/v1/stream?deviceIds=<uuid своего устройства>"`
   — сразу придёт `event:stream.ready`, раз в 15 с `:heartbeat`.
5. Сгенерировать событие владельца (management UI http://localhost:15672, `senso-admin` / пароль из
   `deploy/.env`, или HTTP API):

   ```bash
   curl -u senso-admin:admin-dev-pass -H 'content-type: application/json' \
     -X POST http://localhost:15672/api/exchanges/senso/senso.notifications/publish \
     -d '{"properties":{},"routing_key":"alert.created","payload":"{\"ownerId\":\"<uuid пользователя>\",\"alertId\":\"test-1\"}","payload_encoding":"string"}'
   ```

   Живое значение — то же в обменник `senso.live` с `routing_key` `device.<uuid>` и телом
   `{"deviceId":"<uuid>","metrics":{"temperature":4.2}}`.
6. Разграничение: второй пользователь со своим токеном не получает событие с чужим `ownerId`; запрос с чужим
   `deviceIds` → `404`.
7. Отключение: прервать `curl` (Ctrl+C) — в течение 15 с (heartbeat) соединение исчезнет из метрики
   `sse_connections` (`/actuator/prometheus`), а привязка `device.<uuid>` — из очереди
   `senso.realtime.live.*` в management UI. Повторный `curl` снова получает `stream.ready`.

## Ограничения и открытые вопросы

- **Нет проверки JWT** (`shared.security`, реализация `CurrentUserId`): без неё поток всегда `401`.
- **Срок токена недоступен realtime**: поток закрывается через 15 минут после открытия, а не точно в `exp`. Когда
  появится security, стоит отдавать `exp` (например, через `platform-kernel`) и закрывать по нему.
- **`/stream` нет в OpenAPI-контракте**, контроллер не реализует сгенерированный интерфейс. Решить с TL.
- **Нет публикаторов**: события alerts/devices в `senso.notifications` и `senso.live` в telemetry.
- Изменение прав применяется при переподключении (до 15 минут), а не мгновенно.
- Медленный клиент может задержать рассылку на инстансе: отправка синхронная, в потоке листенера.
- Поиск соединений пользователя — перебор реестра инстанса (достаточно для MVP).
- Сгенерированные контроллеры identity сейчас отвечают по путям без `/api/v1` (контракт задаёт его в `servers`),
  а `/stream` — по `/api/v1/stream`, как в ADR. Способ задания префикса нужно согласовать.
