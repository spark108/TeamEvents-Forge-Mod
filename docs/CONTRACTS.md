# Контракты TeamEvents

Корневой пакет `ru.spark108.teamevents`. Java 8, Forge 1.7.10, встроенная Gson 2.2.4. Избегать API поздних версий Gson (`deepCopy`, `parseString`, `strictness`).

`api.Ports` — сигнатуры шины. Формат всех ответов: `{"ok":true,"code":"ok", ...данные}`; ошибки имеют `ok:false`, стабильный snake_case `code`. Системные ошибки не передают SQL или исключения игроку. Клиент передаёт UUID запроса, никогда не определяет Actor. Идентификаторы испытаний: `[a-z0-9_-]{1,48}`. UUID в JSON в каноническом формате.

## Маршруты

- `list` — page с нуля, size, query, filter, category. Ответ items, page, more, admin. `info` — id, ответ challenge, status, occupied, nextPlace, endsAt, team, eligible, reason, rewards.
- `submit` — id, опциональный teamId из разрешённых островов. Ответ id, place, submissionId. Только игровой шлюз вызывает reserve/complete; клиент и команды не видят внутренний токен.
- `top` — id по желанию, period, metric (COUNT/POINTS), scope (PLAYER/TEAM), page/size. `history`, `rewards` — page/size. Ответ items, page, more. `reward.claim` — id строки, назначенной вызывающему; отсутствие id — первая ожидающая.
- `team.info`, `team.create`/ `team.rename` (name), `team.invite`/ `team.kick`/ `team.transfer` (player), `team.accept`/ `team.decline` (teamId), `team.leave`, `team.select` (id, player), `team.recipient` (id, player), `team.disband`. Ответ team/invites/choices где применимо; player — проверенный сервером псевдоним или UUID цели. Внешний состав в server-side externalTeam, выбранная цель сверяется с ним.
- `admin.list`, `admin.get` (id; challenge), `admin.save` (challenge, revision; -1 при создании), `admin.clone` (id,newId), `admin.state` (id, state, revision), `admin.delete`/ `admin.reset` (id, confirm), `admin.results` (id, page,size), `admin.inspect` (player), `admin.disqualify` (submissionId,confirm), `admin.operations`, `admin.operation.resolve` (operation,confirm), `admin.audit`, `admin.reward.inspect`/ `admin.reward.retry` (id, confirm), `admin.reward.cancel` (id,confirm), `admin.wipe` (confirm), `admin.backup`, `admin.import`/ `admin.export` (id как безопасное имя файла, игровая сторона управляет файловым маршрутом), `admin.capture` (снимок предмета в руке игрока), `admin.certificate` (id, уникальный выпуск).
- Все серверные admin-маршруты проверяют отдельные разрешения admin/wipe/rewards. Шлюз обрабатывает действия со снимком предмета, выдачей, сертификатами и файлами. Store вновь проверяет авторизацию на своей границе. Команды и сеть вызывают один Gateway.

## DTO

Испытание: id, title, description, rules, icon (registry ID), category, type (INDIVIDUAL/TEAM), period (SINGLE/DAILY/WEEKLY/MONTHLY/INTERVAL), openAt/closeAt (UTC epoch ms, 0 означает отсутствие границы), intervalStart (UTC epoch ms), intervalSeconds, places (0 безлимит), minimumMembers, maximumMembers, allowSolo, minMembershipSeconds, stableRoster, permission, lockNewMembers, status (DRAFT/ACTIVE/PAUSED/DISABLED), visible, priority, revision, submitter (ANY_MEMBER/LEADER_ONLY/LEADER_SELECTED), recipient (SUBMITTER/LEADER/ALL_MEMBERS/MEMBERS_EXCEPT_SUBMITTER/LEADER_CHOICE), split, conditions[], rewards[].

Условия — плоский массив предметов: type ITEM (или MULTIPLE_ITEMS с вложенным items[]), item registry ID, count, metadata (-1 любое), damage (-1 любое), nbt (SNBT, пустой без шаблона), exactNbt, consume, uniqueCertificate. Награда: type COMMAND/ITEM/CURRENCY/POINTS/EXPERIENCE, first/last (0/0 за участие), amount (целое), item, metadata, nbt, command, currency. Формат общих полей одинаков в примере и редакторе.

Снимок команды: id, name, leader (UUID), source (STANDALONE/SOLO/SKYBLOCK), revision (постоянный номер или хеш), members[] с id, name, role (LEADER/MEMBER/TRUST), joinedAt UTC ms. Команда всегда содержит лидера и сдающего; сольный ID сервер получает из UUID с отдельным namespace.

`reserve` проверяет бизнес-правила и создаёт PREPARED до воздействия на инвентарь. Ответ operation, conditions, team, challengeId. Повторный requestId может вернуть готовый результат (`submissionId`, без `operation`) или отказ. Игровая сторона повторно сверяет снимок внешнего провайдера и предметы, фиксирует возможные серийные номера через внутренний `certificate.arm` (operation, serials[]), затем изымает и сохраняет инвентарь. `complete` атомарно фиксирует место, снимки, блокировки и записи наград. `abort` снимает подготовку только при гарантированном отсутствии внешнего эффекта, иначе выставляет REVIEW_REQUIRED. Динамические мутации, которые способны менять допуск/место, сериализуются с активной подготовкой. Внутренние действия `certificate.arm` и `certificate.issue` недоступны на стороне транспорта как сырые действия.

`takeReward` ставит PROCESSING перед побочным эффектом. Ответ с полями id (числовой), type, amount, item, metadata, nbt, command, currency, playerId, playerName, teamId, teamName, leader, submitter, eventId, place. Отсутствие работы: `no_rewards`. `finishReward` принимает DELIVERED, PENDING, FAILED или REVIEW_REQUIRED. Передача клиенту закрытых шаблонов допускается только в админ-ответах. PROCESSING и PREPARED после аварии переходят в REVIEW_REQUIRED.

## Подключение

- `storage.EventStore` реализует Ports.Store. Конструктор `EventStore(String jdbcUrl, String user, String password, java.time.Clock clock, java.time.ZoneId zone, java.nio.file.Path backups)` открывает базу, проводит миграции и восстановление.
- `game.GameGateway` реализует Ports.Gateway. Конструктор `GameGateway(Ports.Scheduler scheduler, boolean skyblock, boolean includeTrust, String economyProvider, String economyCommand, String permissionProvider, java.nio.file.Path imports)`. Статический `registerItems()` вызывается на preInit.
- `network.EventNetwork`: конструктор `EventNetwork(Ports.GatewayProvider gateway, int cooldownMillis, int pageLimit, int packetLimit)`; `register()` вызывается на preInit, `open(EntityPlayerMP player, boolean admin)`; `invalidate()` доступен для управляющих событий. `command.EventCommand(EventNetwork network, Ports.GatewayProvider gateway)`. `client.ClientUi.install(EventNetwork network)` вызывается только из клиентского прокси. Все пакеты принимают только явный список маршрутов.


## Уточнения при интеграции

- `reserve` возвращает `endsAt` для повторной проверки временной границы перед изъятием.
- `history` и `history.details` доступны администраторам. `history.details` принимает `submissionId` и возвращает полный снимок записи. Списки используют сокращённые снимки. `admin.reward.list` возвращает страницы выплат с учётом разрешения на их управление.
- `admin.reward.list` с `conflictsOnly=true` показывает выплаты в `FAILED` и `REVIEW_REQUIRED`. `admin.reward.issue` и `admin.reward.resolve` принимают `id` и одноразовый `confirm`. Выдача использует сохранённого получателя и параметры выплаты, а отметка о ручной выдаче закрывает запись со статусом `DELIVERED` и причиной `reward_manually_delivered`.
- Игрокам доступны опубликованные и открытые по расписанию испытания. Испытание с занятыми местами доступно для просмотра до окончания, а сдача ограничена лимитом мест.
- Для `team.disband` и опасных административных операций сервер сначала возвращает `confirmation_required` и одноразовый `token`. Повторный запрос с этим токеном в поле `confirm` авторизуется заново.
- Командный провайдер экономики принимает `{player}`, `{player_uuid}`, `{team_name}`, `{team_id}`, `{leader}`, `{submitter}`, `{event_id}`, `{place}`, `{amount}`, `{currency}`. Команды наград требуют отдельного права управления выплатами.
