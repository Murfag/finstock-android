# FinStock 0.15.250 · сверка с 0.15.249

[Предыдущая сверка](Audit-0.15.249.md) · [Исходная ревизия](https://github.com/Murfag/finstock-android/commit/45eb3a8d251d7bf3b9b1eeff5a129779701b30e4) · [Автоматические тесты](Verification-0.15.250.md) · [Запуск](https://github.com/Murfag/finstock-android/actions/runs/53288763997) · [Реестр задач](https://github.com/Murfag/finstock-android/blob/becabfe1432c80570a2d43fa411eb7326f4e7eb7/docs/M15/TaskChecks.tsv)

## Сценарии

Для M04.03, M06.02, M09.01 и требований Z01, C01 проверена [первая приёмка](../M06/README.md#первая-закупка). Три проверки используют Room, две проходят экран Compose на Robolectric API 34.

- В форме созданы склад, поставщик, товар и перевозчик. До подтверждения не было ни приёмки, ни движения денег. Пять единиц по 20 ₽, доставка 15 ₽ и один платёж 40 ₽ оставили долги 60 ₽ и 15 ₽. Описание и ссылка на заказ сохранены.
- Из формы покупателю добавлена роль поставщика. Сохранилась строка на 90 ₽, после её добавления выбрана следующая позиция. Отмена закупки оставила контакты и каталог без движений по складу и деньгам.
- При выборе существующей карточки сохранены её идентификатор, роль покупателя и реквизиты. Попытки перезаписать более свежую заметку и создать запись с занятым идентификатором отклонены.
- Проверены архивное название склада, совпадение идентификатора места и попытка принять услугу на склад. Новых записей по ним не возникло.
- Проверены обязательные свойства плёнки и совпадение ширины 20 и 20,0 см. При превышении суммы оплаты приёмка откатилась. После повторного ввода без оплаты приняты два отдельных рулона по 5 кг.

[Проверка на устройстве владельца](Owner-checks.md#приёмка-без-готовых-справочников) остаётся открытой. Сохранение введённых полей проверено для переходов внутри формы. Восстановление незаписанной закупки после завершения процесса этим прогоном не проверялось.

[Сквозная проверка](https://github.com/Murfag/finstock-android/actions/runs/53288763997/job/165028143517) завершила К01–К08 на Android 14 с переносом на Android 16, сверкой XLSX и повторным чтением с диска.

## Контрольная книга и тесты

Сравнение [исходной книги](https://github.com/Murfag/finstock-android/blob/09b768c04132c352f02b851e44f45eb10c9e918c/docs/M00/FinStock-M00-progress.xlsx) с [текущей](https://github.com/Murfag/finstock-android/blob/becabfe1432c80570a2d43fa411eb7326f4e7eb7/docs/M00/FinStock-M00-progress.xlsx) показало изменения в трёх строках задач и двух строках требований в столбцах F и G. На листе «Сквозные испытания» обновлены только F–H в 17 строках. Статусы и ожидаемые результаты сохранены. Остальные 26 файлов внутри книги совпали полностью. Обновлены те же три задачи в реестре проверок, перечень 58 контрольных примеров сохранён.

Технически готовы **79 из 98 задач**. Среди [19 открытых](Readiness.md) у девяти готов код, шесть проверяются на месте, четыре требуют доработки после сверки банковских условий и налоговых правил.

Сопоставлены пары «класс и метод» из двух успешных протоколов. Сохранены все проверки предыдущей версии. Было 584 теста, добавлено ещё пять.

- [JournalScreenTest.firstPurchaseCreatesItsDirectoriesAndPostsOnlyAfterConfirmation](https://github.com/Murfag/finstock-android/blob/45eb3a8d251d7bf3b9b1eeff5a129779701b30e4/app/src/uiProbe/java/io/finstock/pilot/JournalScreenTest.kt#L3707)
- [JournalScreenTest.purchaseCanReuseBuyerAndKeepUnfinishedLineAcrossEditors](https://github.com/Murfag/finstock-android/blob/45eb3a8d251d7bf3b9b1eeff5a129779701b30e4/app/src/uiProbe/java/io/finstock/pilot/JournalScreenTest.kt#L3761)
- [PurchaseDbTest.purchaseLookupKeepsExistingBuyerAndRefusesStaleContact](https://github.com/Murfag/finstock-android/blob/45eb3a8d251d7bf3b9b1eeff5a129779701b30e4/app/src/uiProbe/java/io/finstock/pilot/PurchaseDbTest.kt#L739)
- [PurchaseDbTest.purchaseLookupRejectsArchivedLocationsAndServicesWithoutStockEffects](https://github.com/Murfag/finstock-android/blob/45eb3a8d251d7bf3b9b1eeff5a129779701b30e4/app/src/uiProbe/java/io/finstock/pilot/PurchaseDbTest.kt#L757)
- [PurchaseDbTest.purchaseLookupValidatesTemplateAndDuplicateBeforeReceivingTwoRolls](https://github.com/Murfag/finstock-android/blob/45eb3a8d251d7bf3b9b1eeff5a129779701b30e4/app/src/uiProbe/java/io/finstock/pilot/PurchaseDbTest.kt#L775)

## Сквозные сценарии

Столбец «Факт» в [контрольной книге](https://github.com/Murfag/finstock-android/blob/becabfe1432c80570a2d43fa411eb7326f4e7eb7/docs/M00/FinStock-M00-progress.xlsx) отражает автоматические проверки. Для каждого сценария ниже доступны исходные проверки на этой сборке. Владелец пока не принимал ни один из 17 сценариев.

| Код | Что проверено на учебных данных | Подтверждение |
|---|---|---|
| К01 | ИП 50 000 ₽, карта 10 000 ₽. Журнал движений и склад пусты. | [Цепочка](https://github.com/Murfag/finstock-android/blob/45eb3a8d251d7bf3b9b1eeff5a129779701b30e4/app/src/scenarios/java/io/finstock/pilot/Acceptance.kt#L7) |
| К02 | ИП 46 000 ₽. Два рулона по 2 000 ₽ с учётом доставки. | [Цепочка](https://github.com/Murfag/finstock-android/blob/45eb3a8d251d7bf3b9b1eeff5a129779701b30e4/app/src/scenarios/java/io/finstock/pilot/Acceptance.kt#L7) |
| К03 | По 1 000 ₽ на размер. Пакет стоит 5 или 4 ₽. Остался второй рулон. | [Цепочка](https://github.com/Murfag/finstock-android/blob/45eb3a8d251d7bf3b9b1eeff5a129779701b30e4/app/src/scenarios/java/io/finstock/pilot/Acceptance.kt#L7) |
| К04 | ИП 48 000 ₽. Долг и ожидаемая прибыль по 4 000 ₽. Прибыль ещё не признана. | [Цепочка](https://github.com/Murfag/finstock-android/blob/45eb3a8d251d7bf3b9b1eeff5a129779701b30e4/app/src/scenarios/java/io/finstock/pilot/Acceptance.kt#L7) |
| К05 | ИП 52 000 ₽. Долг погашен. Прибыль 4 000 ₽, заработок 1 000 ₽ за час. | [Цепочка](https://github.com/Murfag/finstock-android/blob/45eb3a8d251d7bf3b9b1eeff5a129779701b30e4/app/src/scenarios/java/io/finstock/pilot/Acceptance.kt#L7) |
| К06 | ИП 51 000 ₽. Прибыль до налогов 3 200 ₽, после 3 000 ₽. | [Цепочка](https://github.com/Murfag/finstock-android/blob/45eb3a8d251d7bf3b9b1eeff5a129779701b30e4/app/src/scenarios/java/io/finstock/pilot/Acceptance.kt#L7) |
| К07 | ИП 49 500 ₽, карта 11 500 ₽. Личный доход ИП 3 000 ₽. В запасах 2 000 ₽. | [Цепочка](https://github.com/Murfag/finstock-android/blob/45eb3a8d251d7bf3b9b1eeff5a129779701b30e4/app/src/scenarios/java/io/finstock/pilot/Acceptance.kt#L7) |
| К08 | После восстановления совпали таблицы и итог. Остался один рулон, долг закрыт. | [Цепочка](https://github.com/Murfag/finstock-android/blob/45eb3a8d251d7bf3b9b1eeff5a129779701b30e4/app/src/scenarios/java/io/finstock/pilot/Acceptance.kt#L7) · [Перенос](https://github.com/Murfag/finstock-android/blob/45eb3a8d251d7bf3b9b1eeff5a129779701b30e4/app/src/scenarios/java/io/finstock/pilot/Acceptance.kt#L228) |
| И01 | Ноябрьский аванс 1 000 ₽ за 10 шт. После декабрьской отгрузки одна прибыль 400 ₽. | [Тест](https://github.com/Murfag/finstock-android/blob/45eb3a8d251d7bf3b9b1eeff5a129779701b30e4/app/src/uiProbe/java/io/finstock/pilot/AcceptanceDbTest.kt#L17) · [Заказ товара](https://github.com/Murfag/finstock-android/blob/45eb3a8d251d7bf3b9b1eeff5a129779701b30e4/app/src/uiProbe/java/io/finstock/pilot/SalesDbTest.kt#L541) · [Услуга](https://github.com/Murfag/finstock-android/blob/45eb3a8d251d7bf3b9b1eeff5a129779701b30e4/app/src/uiProbe/java/io/finstock/pilot/SalesDbTest.kt#L478) |
| И02 | Две продажи по одному заказу. Долг по второй не открывает первую заново. | [Тест](https://github.com/Murfag/finstock-android/blob/45eb3a8d251d7bf3b9b1eeff5a129779701b30e4/app/src/uiProbe/java/io/finstock/pilot/SalesDbTest.kt#L255) |
| И03 | Из 200 ₽ доставки по 100 ₽ на продажу и запас. При оплате прибыль не изменилась. | [Тест](https://github.com/Murfag/finstock-android/blob/45eb3a8d251d7bf3b9b1eeff5a129779701b30e4/app/src/uiProbe/java/io/finstock/pilot/AcceptanceDbTest.kt#L20) |
| И04 | Снова появился долг 1 000 ₽. После правки прибыль 2 500 ₽ в январе. Три версии. | [Тест](https://github.com/Murfag/finstock-android/blob/45eb3a8d251d7bf3b9b1eeff5a129779701b30e4/app/src/uiProbe/java/io/finstock/pilot/SalesDbTest.kt#L478) |
| И05 | Норма изменилась с 10 до 8. Стоимость двух прежних выходов 600 ₽ и 400,01 ₽. | [Тест](https://github.com/Murfag/finstock-android/blob/45eb3a8d251d7bf3b9b1eeff5a129779701b30e4/app/src/uiProbe/java/io/finstock/pilot/AcceptanceDbTest.kt#L86) |
| И06 | Выручка 1 500 ₽. До уточнения стоимости прибыль неизвестна, затем 500 ₽. | [Тест](https://github.com/Murfag/finstock-android/blob/45eb3a8d251d7bf3b9b1eeff5a129779701b30e4/app/src/uiProbe/java/io/finstock/pilot/AcceptanceDbTest.kt#L20) |
| И07 | До замены можно увидеть изменения остатков. Проверены отмена, повреждение файла и откат. | [Тест](https://github.com/Murfag/finstock-android/blob/45eb3a8d251d7bf3b9b1eeff5a129779701b30e4/app/src/uiProbe/java/io/finstock/pilot/AcceptanceDbTest.kt#L128) · [Проверка перед заменой](https://github.com/Murfag/finstock-android/blob/45eb3a8d251d7bf3b9b1eeff5a129779701b30e4/app/src/uiProbe/java/io/finstock/pilot/JournalScreenTest.kt#L3605) · [Неполные файлы](https://github.com/Murfag/finstock-android/blob/45eb3a8d251d7bf3b9b1eeff5a129779701b30e4/app/src/uiProbe/java/io/finstock/pilot/TransferDbTest.kt#L757) · [Заполненный диск](https://github.com/Murfag/finstock-android/blob/45eb3a8d251d7bf3b9b1eeff5a129779701b30e4/app/src/uiProbe/java/io/finstock/pilot/AcceptanceDbTest.kt#L148) · [Копия журнала](https://github.com/Murfag/finstock-android/blob/45eb3a8d251d7bf3b9b1eeff5a129779701b30e4/app/src/test/java/io/finstock/pilot/JournalBackupTest.kt#L19) |
| И08 | Пробная отправка после возврата сети прошла один раз. Суммы и склад прежние. | [Тест](https://github.com/Murfag/finstock-android/blob/45eb3a8d251d7bf3b9b1eeff5a129779701b30e4/app/src/uiProbe/java/io/finstock/pilot/AcceptanceDbTest.kt#L152) · [Очередь](https://github.com/Murfag/finstock-android/blob/45eb3a8d251d7bf3b9b1eeff5a129779701b30e4/tools/transfer-device.py#L694) |
| И09 | Для расчётов одного клиента проверены поля Excel, текст PDF и перенос. Осталась приёмка. | [Тест](https://github.com/Murfag/finstock-android/blob/45eb3a8d251d7bf3b9b1eeff5a129779701b30e4/app/src/uiProbe/java/io/finstock/pilot/WorkshopDbTest.kt#L436) · [Файл покупателя](https://github.com/Murfag/finstock-android/blob/45eb3a8d251d7bf3b9b1eeff5a129779701b30e4/app/src/uiProbe/java/io/finstock/pilot/ReportDbTest.kt#L1819) · [Печать](https://github.com/Murfag/finstock-android/blob/45eb3a8d251d7bf3b9b1eeff5a129779701b30e4/app/src/scenarios/java/io/finstock/pilot/Acceptance.kt#L503) · [Длинная запись](https://github.com/Murfag/finstock-android/blob/45eb3a8d251d7bf3b9b1eeff5a129779701b30e4/app/src/scenarios/java/io/finstock/pilot/Acceptance.kt#L510) |

При полной предоплате цепочка К01–К08 отдельно проверяет момент отгрузки в пределах одного месяца. Для И01 переход между месяцами проверен на товаре и на услуге. В И07 для полной копии проверены отказ при подмене и повторное открытие, для копии журнала также проверены повреждение и неверный код.

При И08 на эмуляторе работает тестовый обработчик Gmail. Реальные доставка и отзыв доступа остаются открытыми. Для И09 нужны сверка экрана и печатных форм на устройстве владельца и подтверждение состава отчётов. [Ход проверки на эмуляторах](https://github.com/Murfag/finstock-android/actions/runs/53288763997/job/165028143517).

## Восемь решений из спецификации

Названия и условия приведены по [спецификации 1.0](https://github.com/Murfag/finstock-android/blob/45eb3a8d251d7bf3b9b1eeff5a129779701b30e4/docs/Функциональная_спецификация_1.0.docx). Номера ведут к коду выполненных примеров на этой ревизии. Для первых двух решений результат можно сверить в [общем сценарии](https://github.com/Murfag/finstock-android/blob/45eb3a8d251d7bf3b9b1eeff5a129779701b30e4/app/src/scenarios/java/io/finstock/pilot/Acceptance.kt#L7). Все суммы учебные. Состояние приёмки сохранено.

### Q1. Продажа

> Фактическая прибыль появляется, когда выполнены оба условия — полная оплата и исполнение. Используется более поздняя дата. Один заказ может включать несколько самостоятельных продаж.

В двух вариантах расчёта прибыль по продаже 4 000 ₽ возникает после отгрузки и полной оплаты. При полной предоплате накануне отгрузки в первый день прибыли нет. Дополнительно проверен заказ с двумя поступлениями. Проверки [1](https://github.com/Murfag/finstock-android/blob/45eb3a8d251d7bf3b9b1eeff5a129779701b30e4/app/src/uiProbe/java/io/finstock/pilot/AcceptanceDbTest.kt#L16 "AcceptanceDbTest.k01ThroughK08"), [2](https://github.com/Murfag/finstock-android/blob/45eb3a8d251d7bf3b9b1eeff5a129779701b30e4/app/src/uiProbe/java/io/finstock/pilot/AcceptanceDbTest.kt#L17 "AcceptanceDbTest.k01ThroughK08PaidInFullBeforeShipment"), [3](https://github.com/Murfag/finstock-android/blob/45eb3a8d251d7bf3b9b1eeff5a129779701b30e4/app/src/uiProbe/java/io/finstock/pilot/SalesDbTest.kt#L255 "SalesDbTest.splitOrderWithPausedBatchAndTwoReceipts").

**Осталось проверить**

Сверить даты исполнения и окончательной оплаты по каждой продаже одного заказа.

### Q2. Доход ИП

> Личная аналитика учитывает чистую прибыль бизнеса после аренды и налогов. Перевод себе меняет остатки кошельков без повторного дохода. Результат до налогов доступен отдельно.

В К01–К08 результат до налогов 3 200 ₽, после налогов 3 000 ₽. Личный результат также 3 000 ₽ при переводе себе 1 500 ₽. Проверены остатки 49 500 ₽ и 11 500 ₽. Проверки [1](https://github.com/Murfag/finstock-android/blob/45eb3a8d251d7bf3b9b1eeff5a129779701b30e4/app/src/uiProbe/java/io/finstock/pilot/AcceptanceDbTest.kt#L16 "AcceptanceDbTest.k01ThroughK08"), [2](https://github.com/Murfag/finstock-android/blob/45eb3a8d251d7bf3b9b1eeff5a129779701b30e4/app/src/uiProbe/java/io/finstock/pilot/ReportDbTest.kt#L255 "ReportDbTest.recognitionRentTaxPersonalTransferAndLoss").

**Осталось проверить**

Сопоставить с независимым итогом месяца. Отдельно проверить аренду и начисления.

### Q3. Стоимость

> Сохраняется фактическая стоимость выбранного экземпляра. Средневзвешенная стоимость и FIFO доступны для сравнения без изменения исходных движений.

При продаже половины выпуска стоимость проданной части и остатка совпадает для каждой из трёх оценок. После сравнения полная выгрузка базы осталась прежней. Проверки [1](https://github.com/Murfag/finstock-android/blob/45eb3a8d251d7bf3b9b1eeff5a129779701b30e4/app/src/uiProbe/java/io/finstock/pilot/WorkshopDbTest.kt#L523 "WorkshopDbTest.comparisonValuesProductionBeforeAndAfterDispatchAndPartialSale"), [2](https://github.com/Murfag/finstock-android/blob/45eb3a8d251d7bf3b9b1eeff5a129779701b30e4/app/src/uiProbe/java/io/finstock/pilot/WorkshopDbTest.kt#L262 "WorkshopDbTest.materialSourceKeepsPhysicalInvoiceLineWhenValuationChanges").

**Осталось проверить**

Для двух внешне одинаковых рулонов с разной ценой сверить физическую отгрузку и оценку по выбранному экземпляру.

### Q4. Потери

> Брак увеличивает стоимость годной продукции. Показатель потерь виден отдельно. Время хранится с датой работы. В доходности учитывается доля труда, соответствующая проданному выпуску.

Из 270 м после выпуска 500 штук с отрезом 0,50 м остаётся 20 м потерь при нулевом остатке. В отдельном примере частичной продажи на дату отчёта учтено 1,5 ч при результате 1 200 ₽, или 800 ₽/ч. Проверки [1](https://github.com/Murfag/finstock-android/blob/45eb3a8d251d7bf3b9b1eeff5a129779701b30e4/app/src/uiProbe/java/io/finstock/pilot/WorkshopDbTest.kt#L83 "WorkshopDbTest.splitTimeAndMoney"), [2](https://github.com/Murfag/finstock-android/blob/45eb3a8d251d7bf3b9b1eeff5a129779701b30e4/app/src/uiProbe/java/io/finstock/pilot/ReportDbTest.kt#L533 "ReportDbTest.partialSaleUsesOnlyStageAndDealMinutesKnownAtCutoff"), [3](https://github.com/Murfag/finstock-android/blob/45eb3a8d251d7bf3b9b1eeff5a129779701b30e4/app/src/uiProbe/java/io/finstock/pilot/WorkshopDbTest.kt#L638 "WorkshopDbTest.independentCostAndTimeWeightsConserveKopecks"), [4](https://github.com/Murfag/finstock-android/blob/45eb3a8d251d7bf3b9b1eeff5a129779701b30e4/app/src/uiProbe/java/io/finstock/pilot/WorkshopDbTest.kt#L389 "WorkshopDbTest.confirmedTotalLossIsExpensedOnce").

**Осталось проверить**

Проверить долю труда на нескольких выходах и согласовать месяц признания полной потери.

### Q5. Шаблоны

> Доступны фиксированные нормы, параметры и зависимости, формулы, несколько этапов и выходов. Пользователь создаёт новые процессы без написания кода.

В сохранённом процессе фасовки после изменения нормы для десяти изделий требуется 20 этикеток. В редакторе сборки публикация новой нормы сохраняет старую партию. Проверены версия, копирование и отказ при цикле формул. Проверки [1](https://github.com/Murfag/finstock-android/blob/45eb3a8d251d7bf3b9b1eeff5a129779701b30e4/app/src/uiProbe/java/io/finstock/pilot/AcceptanceDbTest.kt#L86 "AcceptanceDbTest.customTwoStageRunKeepsItsOwnNorms"), [2](https://github.com/Murfag/finstock-android/blob/45eb3a8d251d7bf3b9b1eeff5a129779701b30e4/app/src/uiProbe/java/io/finstock/pilot/RecipeDbTest.kt#L70 "RecipeDbTest.kitsAndIntermediate"), [3](https://github.com/Murfag/finstock-android/blob/45eb3a8d251d7bf3b9b1eeff5a129779701b30e4/app/src/uiProbe/java/io/finstock/pilot/RecipeDbTest.kt#L80 "RecipeDbTest.rejectInvalidExpressions"), [4](https://github.com/Murfag/finstock-android/blob/45eb3a8d251d7bf3b9b1eeff5a129779701b30e4/app/src/uiProbe/java/io/finstock/pilot/RecipeDbTest.kt#L110 "RecipeDbTest.twoStageDraftComparesRulesEvenWithTheSameHeader"), [5](https://github.com/Murfag/finstock-android/blob/45eb3a8d251d7bf3b9b1eeff5a129779701b30e4/app/src/uiProbe/java/io/finstock/pilot/JournalScreenTest.kt#L3434 "JournalScreenTest.processScreenKeepsTheDraftWhenCopyingAPublishedVersion").

**Осталось проверить**

Ввести реальные нормы, проверить свои единицы и переход между этапами в разные дни.

### Q6. Переход

> Переносится доступная финансовая история, проверенные остатки и история производства. Старая выработка не списывает запасы повторно. Стоимость может быть неизвестной.

В учебном переносе финансовой истории три операции, в том числе один перевод. В отдельном опыте архив весов повторно прочитан после восстановления без появления запасов. Проверки [1](https://github.com/Murfag/finstock-android/blob/45eb3a8d251d7bf3b9b1eeff5a129779701b30e4/app/src/uiProbe/java/io/finstock/pilot/MigrationDbTest.kt#L1060 "MigrationDbTest.stageAndRestore"), [2](https://github.com/Murfag/finstock-android/blob/45eb3a8d251d7bf3b9b1eeff5a129779701b30e4/app/src/uiProbe/java/io/finstock/pilot/MigrationDbTest.kt#L1529 "MigrationDbTest.archivedWeightsDoNotInventPiecesStockOrFinance"), [3](https://github.com/Murfag/finstock-android/blob/45eb3a8d251d7bf3b9b1eeff5a129779701b30e4/app/src/uiProbe/java/io/finstock/pilot/MigrationDbTest.kt#L1209 "MigrationDbTest.cutoverListsEveryRollAndPreservesMultiplicitiesOnRestore"), [4](https://github.com/Murfag/finstock-android/blob/45eb3a8d251d7bf3b9b1eeff5a129779701b30e4/app/src/uiProbe/java/io/finstock/pilot/AcceptanceDbTest.kt#L20 "AcceptanceDbTest.delayedFreightAndUnknownOpeningValue"), [5](https://github.com/Murfag/finstock-android/blob/45eb3a8d251d7bf3b9b1eeff5a129779701b30e4/app/src/uiProbe/java/io/finstock/pilot/MigrationDbTest.kt#L3045 "MigrationDbTest.correctedShiftSeparatesMonthlyUsageAndRequiresNewMassConfirmation"), [6](https://github.com/Murfag/finstock-android/blob/45eb3a8d251d7bf3b9b1eeff5a129779701b30e4/app/src/uiProbe/java/io/finstock/pilot/MigrationDbTest.kt#L3072 "MigrationDbTest.replacingADateWithTextCannotReuseEarlierProductionOrApproval").

**Осталось проверить**

Сверить срез, долги и непривязанные строки. Сохранить исходные файлы вне публичного репозитория.

### Q7. Налоги

> Автоматический расчёт поддерживаемых обязательств сочетается с ручной корректировкой и проверкой правил. Отдельно видны начисления, оплаты и задолженность.

В ручном примере долг равен 6 500 ₽. Проверено предупреждение о расходе за сверенный период. Условный расчёт выполняется в тестах, реестр рабочих формул пуст. Проверки [1](https://github.com/Murfag/finstock-android/blob/45eb3a8d251d7bf3b9b1eeff5a129779701b30e4/app/src/uiProbe/java/io/finstock/pilot/TaxDbTest.kt#L811 "TaxDbTest.taxesAreNotDoubleExpenses"), [2](https://github.com/Murfag/finstock-android/blob/45eb3a8d251d7bf3b9b1eeff5a129779701b30e4/app/src/uiProbe/java/io/finstock/pilot/TaxDbTest.kt#L1178 "TaxDbTest.confirmedPeriodNoticeBeforeNewExpenseKeepsBillAndProfitSeparate"), [3](https://github.com/Murfag/finstock-android/blob/45eb3a8d251d7bf3b9b1eeff5a129779701b30e4/app/src/test/java/io/finstock/pilot/TaxRulesTest.kt#L77 "TaxRulesTest.illustrativeAnnualTraceAndFailClosedRegistry"), [4](https://github.com/Murfag/finstock-android/blob/45eb3a8d251d7bf3b9b1eeff5a129779701b30e4/app/src/uiProbe/java/io/finstock/pilot/TaxDbTest.kt#L559 "TaxDbTest.closedPeriodRevisionReplaysBothSelectionsWithoutChangingPaymentAfterRestore").

**Осталось проверить**

Нужны согласованные с бухгалтером случаи, версии правил и повторная проверка после корректировки. Автоматический расчёт остаётся открытым.

### Q8. Вариант А

> Разработка идёт последовательно по полным модулям. Завершение продукта требует интеграции и приёмки всех согласованных функций, включая менее приоритетные.

Восстановление и возврат проверены на учебных данных. Проверены записи обо всех 98 задачах, 58 требованиях и 17 сценариях. По реестру открыто 19 задач. Проверки [1](https://github.com/Murfag/finstock-android/blob/45eb3a8d251d7bf3b9b1eeff5a129779701b30e4/app/src/uiProbe/java/io/finstock/pilot/TransferDbTest.kt#L207 "TransferDbTest.transferAllAndRollback"), [2](https://github.com/Murfag/finstock-android/blob/45eb3a8d251d7bf3b9b1eeff5a129779701b30e4/app/src/uiProbe/java/io/finstock/pilot/AcceptanceDbTest.kt#L152 "AcceptanceDbTest.offlineMonthBoundarySurvivesReopensAndRetroactiveCorrection"), [3](https://github.com/Murfag/finstock-android/blob/45eb3a8d251d7bf3b9b1eeff5a129779701b30e4/app/src/uiProbe/java/io/finstock/pilot/JournalScreenTest.kt#L3473 "JournalScreenTest.weeklyHistoryPresentsCreationAndAcceptanceBesideTheCorrectCopy").

**Осталось проверить**

Завершить проверку всех модулей, включая физическое устройство, получение копии, постоянную подпись и согласованный перенос.

