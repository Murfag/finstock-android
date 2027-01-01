# Полная книга FinStock-17.1

В [схеме Room 17](../../app/schemas/io.finstock.pilot.PilotDb/17.json) 52 таблицы, 382 столбца и 34 внешних ключа. Перед таблицами расположен лист «Описание». Его первая строка содержит версию, дату в формате ГГГГ-ММ-ДД и заголовок «Строк». Ниже идут номер листа, его имя и количество строк без заголовка.

Столбцы указаны по порядку. В скобках после имени стоит тип хранения в базе. I означает целое число, T означает текст. Знак вопроса разрешает отсутствие значения. На диске поля полной книги записаны текстом. Пустая ячейка передаёт SQL NULL, символ `∅` кодирует пустую строку. Правила для буквальных знаков и прежних книг приведены в [описании формата](README.md).

Идентификаторы сохраняйте дословно. Для составного ключа уникальна комбинация всех перечисленных полей. Имена в столбце связей слева от стрелки относятся к текущему листу. Имена справа указывают целевой лист и поля. Строки сортируются в порядке регистрации. При импорте приложение сверяет точные имена и порядок листов и столбцов.

| № | Лист | Ключ | Столбцы | Внешние ключи Room |
|---:|---|---|---|---|
| 2 | Attribute | variant, key | variant (T), key (T), value (T) | variant → Variant(id) |
| 3 | Category | id | id (T), kind (I), name (T), parent (T?), hidden (I) | parent → Category(id) |
| 4 | Completion | id | id (T), batch (T), stage (I), day (T), direct (I), note (T), span (T), estimated (I), loss (T), totalLoss (I) | — |
| 5 | Contract | wallet, version | wallet (T), version (I), type (T), other (T), start (T), end (T), terms (T), calendar (I), capitalise (I), minimum (I), monthly (I), daily (I), limit (I?), minimumDue (I?), graceAmount (I?), graceDate (T), due (T), comment (T) | wallet → Wallet(id)<br>other → Wallet(id) |
| 6 | Contribution | id | id (T), goal (T), day (T), amount (I), document (T?) | goal → Goal(id)<br>document → Document(id) |
| 7 | Credit | document, deal | document (T), deal (T), amount (I) | — |
| 8 | CustomerOrder | id | id (T), customer (T), day (T), due (T), note (T) | — |
| 9 | Deal | id | id (T), customer (T), day (T), note (T), orderId (T), currency (T), service (T), direct (I), freight (I), compensation (I), carrier (T), clientPays (I), kg (T) | — |
| 10 | Delivered | delivery, variant | delivery (T), variant (T), quantity (T), unit (T) | — |
| 11 | Dependency | parent, child | parent (T), child (T) | parent → Document(id)<br>child → Document(id) |
| 12 | Document | id | id (T), profile (I) | profile → Profile(id) |
| 13 | Draft | slot | slot (I), action (T), document (T), base (I), day (T), kind (I), wallet (T), target (T), amount (T), received (T), label (T), business (I), categoryId (T?), title (T), note (T), tags (T), rate (T), fee (T), incomeRub (T) | — |
| 14 | DueNotice | deal | deal (T), due (T), note (T), closed (I) | — |
| 15 | Entry | id | id (T), day (T), category (T), rub (I), usd (I), kind (I) | — |
| 16 | Goal | id | id (T), name (T), month (T), currency (T), amount (I) | — |
| 17 | Handover | id | id (T), deal (T), day (T), place (T) | — |
| 18 | HourGoal | id | id (I), rate (I?) | — |
| 19 | ItemType | id, version | id (T), version (I), name (T), unit (T), role (T), individual (I), partialUse (I), partialSale (I), archived (I), lengthTool (I) | unit → Measure(symbol) |
| 20 | Measure | symbol | symbol (T), dimension (T), factor (T), digits (I) | — |
| 21 | Movement | action, leg | action (T), leg (I), wallet (T), amount (I) | action → Revision(action)<br>wallet → Wallet(id) |
| 22 | Ordered | orderId, variant | orderId (T), variant (T), quantity (T), price (T), unit (T) | — |
| 23 | Outbound | id | id (T), task (T), due (I), attempts (I) | — |
| 24 | Party | id | id (T), name (T), phone (T), city (T), address (T), note (T), channel (T), supplier (I), customer (I), organization (T), source (T) | — |
| 25 | Place | id | id (T), name (T), primary (I), archived (I) | — |
| 26 | Production | id | id (T), recipe (T), version (I), qty (T), fromSite (T), toSite (T), orderRef (T), stage (I), state (T) | recipe, version → Recipe(id, version) |
| 27 | Profile | id | id (I), location (T) | — |
| 28 | Property | type, version, key | type (T), version (I), key (T), position (I), name (T), format (T), unit (T), required (I), preset (T), choices (T), hidden (I), left (T), operator (T), right (T) | type, version → ItemType(id, version) |
| 29 | Purchase | id, version | id (T), version (I), supplier (T), carrier (T?), place (T), day (T), freight (I), note (T), reason (T), orderRef (T) | supplier → Party(id)<br>carrier → Party(id)<br>place → Place(id) |
| 30 | PurchaseLine | bill, version, position | bill (T), version (I), position (I), variant (T), quantities (T), total (I), kg (T), batch (T), shipping (I?) | bill, version → Purchase(id, version)<br>variant → Variant(id) |
| 31 | Recipe | id, version | id (T), version (I), name (T), comment (T), draft (I) | — |
| 32 | Revision | action | action (T), document (T), version (I), day (T), kind (I), label (T), business (I), voided (I), source (T), recorded (I), categoryId (T?), title (T), note (T), tags (T), rate (T), incomeRub (I?) | document → Document(id) |
| 33 | Rule | recipe, version, position | recipe (T), version (I), position (I), role (T), name (T), formula (T), unit (T), once (T), lot (T), variant (T), minimum (T), maximum (T), factor (T), hint (T), property (T) | recipe, version → Recipe(id, version) |
| 34 | Settlement | wallet, period | wallet (T), period (T), forecast (I), document (T), actual (I), day (T), reason (T), version (I) | wallet → Wallet(id)<br>document → Document(id) |
| 35 | Sold | deal, variant | deal (T), variant (T), quantity (T), price (T), unit (T) | — |
| 36 | SourceRow | source, line | source (T), line (I), day (T), type (T), raw (T), note (T) | — |
| 37 | SpendingLimit | id | id (T), name (T), start (T), end (T), currency (T), amount (I), categoryId (T?), business (I?) | categoryId → Category(id) |
| 38 | StockItem | id | id (T), variant (T), place (T), batch (T), initial (T), cost (I?), source (T), original (T), measured (T), estimated (T), method (T), parameters (T), note (T) | variant → Variant(id)<br>place → Place(id) |
| 39 | StockMove | id | id (T), action (T), item (T), place (T), day (T), reason (T), before (T), after (T), amount (I?), reference (T) | item → StockItem(id)<br>place → Place(id) |
| 40 | SupplierShare | document, bill, role | document (T), bill (T), role (T), amount (I) | document → TradeLink(document) |
| 41 | Target | batch, position | batch (T), position (I), stage (I), role (T), variant (T), need (T), unit (T), base (T), baseUnit (T) | — |
| 42 | TaxAllocationChange | document, version, bill | document (T), version (I), bill (T), billVersion (I), priorAmount (I), nextAmount (I), changed (T), reason (T) | — |
| 43 | TaxBasis | bill, version, document | bill (T), version (I), document (T), revision (I), amount (I), included (I), reason (T) | — |
| 44 | TaxBill | id, version | id (T), version (I), business (I), regime (T), name (T), start (T), end (T), due (T), direction (T), amount (I), adjustment (I?), reason (T), source (T), changed (T), rule (T), confirmed (I) | — |
| 45 | TaxBinding | bill, version | bill (T), version (I), scope (T), revision (I) | — |
| 46 | TaxPayment | document, bill | document (T), bill (T), amount (I) | — |
| 47 | TaxScope | id, version | id (T), version (I), business (I), regime (T), direction (T), start (T), end (T), source (T), active (I) | — |
| 48 | TradeLink | document | document (T), bill (T), party (T), role (T), settledRub (I?) | document → Document(id)<br>party → Party(id) |
| 49 | Usage | action, item | action (T), item (T), quantity (T), directTo (I) | — |
| 50 | Variant | id | id (T), type (T), version (I), name (T), price (T), priceUnit (T), archived (I) | type, version → ItemType(id, version)<br>priceUnit → Measure(symbol) |
| 51 | Wallet | id | id (T), name (T), currency (T), opening (I), since (T), business (I), archived (I), profile (I), type (T), openingRub (I?) | profile → Profile(id) |
| 52 | WorkLog | id | id (T), reference (T), day (T), activity (T), minutes (I?), note (T) | — |
| 53 | YieldRow | action, position | action (T), position (I), item (T), weight (T), direct (I), length (T), allowance (T), timeShare (T) | — |

## Дополнительные связи документов

Таблица перечисляет ограничения самой базы. [Проверки приложения](../../app/src/main/java/io/finstock/pilot/Transfer.kt) дополнительно сопоставляют документы, версии, движения и суммы до замены данных.

- В Revision поле document ведёт к документу. Первичный ключ action связывает версию с проводками Movement. Денежная сумма в Movement хранится в минимальных единицах валюты кошелька.
- В закупке PurchaseLine ссылается на конкретную версию Purchase. Связи TradeLink и SupplierShare определяют назначение платежа. Зачёт settledRub указан в копейках.
- В выпуске Target.batch и Completion.batch указывают на Production.id. Usage.action и YieldRow.action указывают на Completion.id. Поле item связывает сырьё и выпущенные позиции со StockItem.
- В продаже Sold.deal, Handover.deal, DueNotice.deal и Credit.deal указывают на Deal.id. Delivered.delivery связывает строку передачи с Handover.id. Credit.document относится к документу оплаты.
- В налогах TaxBasis и TaxBinding используют пару bill и version для связи с TaxBill. TaxPayment связывает оплату с обязательством. TaxAllocationChange хранит изменения долей внутри одного платежа. Пара bill и billVersion указывает на версию начисления. Подтверждение начисления и движение денег учитываются отдельно.

Получить документ заново можно командой `python docs/M13/schema.py --write`. Проверка без перезаписи выполняется командой `python docs/M13/schema.py`. Для независимого сравнения синтетических книг укажите пути к файлам в конце команды. Этот режим использует openpyxl и рассчитан на доверенные тестовые файлы.
