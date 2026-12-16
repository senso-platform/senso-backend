# Подключение фронта и шлюза к MVP

[OpenAPI 1.1.0](../../contracts/openapi/senso-api.v1.yaml) описывает 25 операций под `/api/v1`.
SCRUM-117 отвечает за сессии, SCRUM-118 за HTTP API алертов, SCRUM-119 за общий контракт.
Две новые миграции добавляют индексы и ключ регистрации шлюза, а также чтение свежих данных в агрегатах Timescale.

## Локальный запуск

Нужны JDK 21, Docker и заполненный `deploy/.env` по образцу `deploy/.env.example`.
Если файл уже есть, сохраните свои значения. Из корня бэкенда в PowerShell выполните

```powershell
docker compose -f deploy/docker-compose.yml -f deploy/docker-compose.mqtt-auth.yml up -d
.\mvnw.cmd verify
```

В двух терминалах запустите приложения. Для Core укажите порт из `SENSO_DB_PORT`
в `deploy/.env`. В примере ниже это 5432. Приложения сами файл Compose не читают.
Если меняли остальные значения из примера, передайте их в окружение соответствующих процессов.

```powershell
$env:SENSO_DB_URL = "jdbc:postgresql://localhost:5432/senso"
java -jar core-app/target/core-app-0.1.0-SNAPSHOT.jar --spring.profiles.active=local --senso.devices.mqtt-auth.enabled=true
```

```powershell
java -jar ingest-app/target/ingest-app-0.1.0-SNAPSHOT.jar --spring.profiles.active=local
```

Дождитесь готовности обоих приложений на портах 8080 и 8082. Роль `local` совмещает API и worker.
Локальная пара RSA генерируется при старте, поэтому после перезапуска потребуется новый access-токен.

Дополнительный файл Compose направляет [HTTP auth RabbitMQ](https://github.com/rabbitmq/rabbitmq-server/tree/main/deps/rabbitmq_auth_backend_http)
на `host.docker.internal:8080`. Учётные записи из definitions остаются у брокера. Для новых шлюзов
Core сверяет MQTT-пароль с BCrypt-хэшем. Разрешена публикация только в собственные каналы
`telemetry`, `events`, `status`. Прокси фронта должен пересылать только `/api` и никогда
не публиковать `/internal/`. Включайте адаптер только в закрытой сети. Вне локального стенда нужен TLS.
Без дополнительного файла Compose брокер продолжает использовать статические учётные записи.

## Проверка без экранов фронта

В третьем терминале из корня проекта выполните

```powershell
docker build -t senso-emulator:mvp tools/emulator
docker run --rm --entrypoint python -e SENSO_DEMO_HOST=host.docker.internal -e SENSO_MQTT_PORT=1883 senso-emulator:mvp /app/mvp_smoke.py
```

Укажите опубликованный MQTT-порт вашего стенда. [Сценарий](../../tools/emulator/mvp_smoke.py)
создаёт двух тестовых пользователей, шлюз, устройство и алерт. Данные остаются в локальной БД.
Проверяются регистрация и вход, MQTT с выданным паролем, пять типов сообщений, подтверждение
устройства, три разрешения графика, повторная доставка одного события IDS, история, закрытие
алерта, чужие объекты и четыре события SSE. Успешный прогон заканчивается строкой «SSE проверен».

## Клиент React

В `senso-frontend` установите зависимости через `npm ci` и выполните

```sh
npx --no-install openapi-typescript ../senso-backend/contracts/openapi/senso-api.v1.yaml --output src/shared/api/generated/schema.d.ts
npm run typecheck
npm run dev
```

Штатная команда `npm run api:generate` читает соседний `../senso-contracts`. Для неё этот репозиторий
должен быть на той же ревизии, что и сабмодуль. Vite уже проксирует `/api` на Core.
Открывайте приложение на `localhost`, при размещении на другом хосте используйте HTTPS для Secure cookie.

### Сессия

1. `POST /auth/register` принимает `email`, `displayName`, `password`. После 201 отдельно вызовите
   `POST /auth/login` с почтой и паролем.
2. Храните `accessToken` в памяти 15 минут и отправляйте `Authorization: Bearer <token>`.
   `GET /users/me` возвращает профиль. Публичный JWKS находится на Core по `/.well-known/jwks.json`.
3. При перезагрузке или истечении JWT вызовите `POST /auth/refresh` без тела. Браузер отправляет
   `refresh_token` автоматически. Cookie ограничена путём `/api/v1/auth`, имеет флаги HttpOnly,
   Secure и SameSite=Strict. Срок нового refresh-токена составляет 7 дней. Сериализуйте refresh
   между запросами и вкладками. Повторное использование старой cookie отзывает семейство.
4. `POST /auth/logout` требует Bearer и очищает cookie. Удалите access-токен и закройте SSE.
   Уже выданный JWT остаётся действительным до `exp`.

Ошибки имеют тип `application/problem+json`. Показывайте `traceId` при обращении в поддержку.
При валидации полей `errors` содержит массив объектов `{field, message}`. Чужие объекты возвращают 404.

### Экраны

Все пути таблицы относятся к `/api/v1`. Для списков используются `limit` (1–100, по умолчанию 50)
и непрозрачный `cursor`. Передавайте `nextCursor` следующему запросу с теми же фильтрами.
Отсутствие поля означает конец списка.

| Экран | Запросы и поведение |
| --- | --- |
| Шлюзы | `GET /gateways`, `GET /gateways/{id}`. `POST /gateways` и `PATCH /gateways/{id}` принимают `{"name":"Лаборатория"}`. Создание возвращает `gateway` и одноразово `mqttPassword`. Повтор `Idempotency-Key` (UUID) того же владельца даёт 409. |
| Устройства | `GET /devices?gatewayId=…&status=PENDING`, также фильтры `connectivity`, `type`, `q` (начало имени или внешнего id). `GET` и `PATCH /devices/{id}`. Смена статуса через `POST /devices/{id}:approve`, `:reject`, `:disable`, `:enable`. |
| Графики | `GET /devices/{id}/latest` и `GET /devices/{id}/measurements?metric=temperature&from=2026-12-16T09:00:00Z&to=2026-12-16T10:00:00Z&resolution=raw`. Ответ содержит фактическое `resolution` и `points` по возрастанию. |
| Алерты | `GET /alerts` с фильтрами `deviceId`, `gatewayId`, `status`, `severity`, `source`, `from`, `to`. Для бейджа берите `unresolved` из `GET /alerts/summary`. Карточка и история доступны по `GET /alerts/{id}` и `GET /alerts/{id}/history`. Действия — `POST /alerts/{id}:acknowledge` и `POST /alerts/{id}:resolve`. |
| SSE | `GET /stream?deviceIds=<uuid>,<uuid>` с Bearer и `Accept: text/event-stream`. Используйте потоковый fetch. При переподключении перечитывайте данные через REST. [События и лимиты](../modules/realtime.md). |

### Идентификаторы и графики

В HTTP используйте платформенные UUID. Для MQTT логин и поле `gatewayId` равны `gateway.externalId`.
Внешний идентификатор датчика берётся из сообщений шлюза. После discovery подтвердите устройство
и отправьте **новое** измерение. Запись начинается только с `ACTIVE`. Прежние данные временного
резолвера UUIDv5 автоматически не переносятся. Старый `/debug/devices/…` удалён, поэтому прежний
скрипт демонстрации из репозитория шлюза нужно адаптировать к регистрации и Bearer.

Время передавайте в UTC. Диапазон графика включает `from` и исключает `to`. Для агрегатов
фильтруется начало интервала. При превышении 6 часов или 10 000 точек `raw` переключается на
более крупное разрешение. Максимум для `1m` составляет 6 суток, для `1h` — 365 суток.
У агрегатов `value` означает среднее, дополнительно доступны `min`, `max`, `samples`.
