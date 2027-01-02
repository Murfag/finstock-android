# FinStock 0.15.239 · сверка с 0.15.238

[Предыдущая сверка](Audit-0.15.238.md) · [Исходная ревизия](https://github.com/Murfag/finstock-android/commit/630d9f2bd8c9b6ca803fc1b13f69b54694e1a1f8) · [Автоматические тесты](Verification-0.15.239.md) · [Запуск](https://github.com/Murfag/finstock-android/actions/runs/53249916857) · [Реестр задач](https://github.com/Murfag/finstock-android/blob/25dcce508ffe90fab55464c92865be68f6525fce/docs/M15/TaskChecks.tsv)

## Сценарии

По M13.05 и D04 проверили [историю каждой недели](../M13/README.md#даты-недельной-копии). На учебном примере копию от 6 января с отметкой UTC+03:00 приняли 14 января с отметкой UTC+07:00. Приём связан с неделей от 5 января. У следующей копии сохранилась собственная дата создания без приписанной отправки.

- Тесты проверили, что общая дата прошлой версии и время изменения файла не подставляются в карточку. Недопустимые значения не отображаются. Отказ, пауза, временная ошибка и неподтверждённый ответ не дают отметку об успешной отправке.
- На экране Compose показали даты у предыдущего расписания и отдельно неизвестный результат следующей недели. Открытие истории сохранило состояние очереди.
- На эмуляторе Android 14 при повторном создании и смене расписания сохранилось время первой локальной копии. На Android 16 после отказа доступа, прерванного запроса и ограничения частоты ответ с идентификатором появился у одного файла. Время приёма сохранилось после потери файла и отключения расписания.

Транспорт в эмуляторе заменён локальным тестовым обработчиком. Реальные письма не отправляли. [Получение и восстановление у владельца](Owner-checks.md#даты-одной-копии) остаются открытыми.

[Сквозная проверка](https://github.com/Murfag/finstock-android/actions/runs/53249916857/job/164904580955) завершила К01–К08 на Android 14 с переносом на Android 16, сверкой XLSX и повторным чтением с диска.

## Контрольная книга и тесты

Сравнение [исходной книги](https://github.com/Murfag/finstock-android/blob/75341dd59b38d855e09437cfacc4432664753d54/docs/M00/FinStock-M00-progress.xlsx) с [текущей](https://github.com/Murfag/finstock-android/blob/25dcce508ffe90fab55464c92865be68f6525fce/docs/M00/FinStock-M00-progress.xlsx) показало изменения в одной строке задач и одной строке требований в столбцах F и G. Остальные 27 файлов внутри книги совпали полностью. Обновлена та же задача в реестре проверок, перечень 58 контрольных примеров сохранён.

Технически готовы **79 из 98 задач**. Среди [19 открытых](Readiness.md) у девяти готов код, шесть проверяются на месте, четыре требуют доработки после сверки банковских условий и налоговых правил.

Сопоставлены пары «класс и метод» из двух успешных протоколов. Сохранены все проверки предыдущей версии. Было 529 тестов, добавлено ещё пять.

- [JournalScreenTest.weeklyHistoryPresentsCreationAndAcceptanceBesideTheCorrectCopy](https://github.com/Murfag/finstock-android/blob/630d9f2bd8c9b6ca803fc1b13f69b54694e1a1f8/app/src/uiProbe/java/io/finstock/pilot/JournalScreenTest.kt#L3473)
- [MailTest.changedScheduleRetainsTheOldReceiptWithoutClaimingANewSend](https://github.com/Murfag/finstock-android/blob/630d9f2bd8c9b6ca803fc1b13f69b54694e1a1f8/app/src/test/java/io/finstock/pilot/MailTest.kt#L169)
- [MailTest.delayedMailKeepsSeparateCreationAndReceiptTimesPerWeek](https://github.com/Murfag/finstock-android/blob/630d9f2bd8c9b6ca803fc1b13f69b54694e1a1f8/app/src/test/java/io/finstock/pilot/MailTest.kt#L129)
- [MailTest.oldSummaryAndFileModificationNeverSupplyWeeklyDates](https://github.com/Murfag/finstock-android/blob/630d9f2bd8c9b6ca803fc1b13f69b54694e1a1f8/app/src/test/java/io/finstock/pilot/MailTest.kt#L145)
- [MailTest.receiptTimeRequiresConfirmedAcceptanceAndNeverDisplaysArbitraryMetadata](https://github.com/Murfag/finstock-android/blob/630d9f2bd8c9b6ca803fc1b13f69b54694e1a1f8/app/src/test/java/io/finstock/pilot/MailTest.kt#L156)

## Восемь решений из спецификации

Названия и условия приведены по [спецификации 1.0](https://github.com/Murfag/finstock-android/blob/630d9f2bd8c9b6ca803fc1b13f69b54694e1a1f8/docs/Функциональная_спецификация_1.0.docx). Номера ведут к коду выполненных примеров на этой ревизии. Для первых двух решений результат можно сверить в [общем сценарии](https://github.com/Murfag/finstock-android/blob/630d9f2bd8c9b6ca803fc1b13f69b54694e1a1f8/app/src/scenarios/java/io/finstock/pilot/Acceptance.kt#L7). Все суммы учебные. Состояние приёмки сохранено.

### Q1. Продажа

> Фактическая прибыль появляется, когда выполнены оба условия — полная оплата и исполнение. Используется более поздняя дата. Один заказ может включать несколько самостоятельных продаж.

В двух вариантах расчёта прибыль по продаже 4 000 ₽ возникает после отгрузки и полной оплаты. При полной предоплате накануне отгрузки в первый день прибыли нет. Дополнительно проверен заказ с двумя поступлениями. Проверки [1](https://github.com/Murfag/finstock-android/blob/630d9f2bd8c9b6ca803fc1b13f69b54694e1a1f8/app/src/uiProbe/java/io/finstock/pilot/AcceptanceDbTest.kt#L16 "AcceptanceDbTest.k01ThroughK08"), [2](https://github.com/Murfag/finstock-android/blob/630d9f2bd8c9b6ca803fc1b13f69b54694e1a1f8/app/src/uiProbe/java/io/finstock/pilot/AcceptanceDbTest.kt#L17 "AcceptanceDbTest.k01ThroughK08PaidInFullBeforeShipment"), [3](https://github.com/Murfag/finstock-android/blob/630d9f2bd8c9b6ca803fc1b13f69b54694e1a1f8/app/src/uiProbe/java/io/finstock/pilot/SalesDbTest.kt#L255 "SalesDbTest.splitOrderWithPausedBatchAndTwoReceipts").

**Осталось проверить**

Сверить даты исполнения и окончательной оплаты по каждой продаже одного заказа.

### Q2. Доход ИП

> Личная аналитика учитывает чистую прибыль бизнеса после аренды и налогов. Перевод себе меняет остатки кошельков без повторного дохода. Результат до налогов доступен отдельно.

В К01–К08 результат до налогов 3 200 ₽, после налогов 3 000 ₽. Личный результат также 3 000 ₽ при переводе себе 1 500 ₽. Проверены остатки 49 500 ₽ и 11 500 ₽. Проверки [1](https://github.com/Murfag/finstock-android/blob/630d9f2bd8c9b6ca803fc1b13f69b54694e1a1f8/app/src/uiProbe/java/io/finstock/pilot/AcceptanceDbTest.kt#L16 "AcceptanceDbTest.k01ThroughK08"), [2](https://github.com/Murfag/finstock-android/blob/630d9f2bd8c9b6ca803fc1b13f69b54694e1a1f8/app/src/uiProbe/java/io/finstock/pilot/ReportDbTest.kt#L255 "ReportDbTest.recognitionRentTaxPersonalTransferAndLoss").

**Осталось проверить**

Сопоставить с независимым итогом месяца. Отдельно проверить аренду и начисления.

### Q3. Стоимость

> Сохраняется фактическая стоимость выбранного экземпляра. Средневзвешенная стоимость и FIFO доступны для сравнения без изменения исходных движений.

При продаже половины выпуска стоимость проданной части и остатка совпадает для каждой из трёх оценок. После сравнения полная выгрузка базы осталась прежней. Проверки [1](https://github.com/Murfag/finstock-android/blob/630d9f2bd8c9b6ca803fc1b13f69b54694e1a1f8/app/src/uiProbe/java/io/finstock/pilot/WorkshopDbTest.kt#L523 "WorkshopDbTest.comparisonValuesProductionBeforeAndAfterDispatchAndPartialSale"), [2](https://github.com/Murfag/finstock-android/blob/630d9f2bd8c9b6ca803fc1b13f69b54694e1a1f8/app/src/uiProbe/java/io/finstock/pilot/WorkshopDbTest.kt#L262 "WorkshopDbTest.materialSourceKeepsPhysicalInvoiceLineWhenValuationChanges").

**Осталось проверить**

Для двух внешне одинаковых рулонов с разной ценой сверить физическую отгрузку и оценку по выбранному экземпляру.

### Q4. Потери

> Брак увеличивает стоимость годной продукции. Показатель потерь виден отдельно. Время хранится с датой работы. В доходности учитывается доля труда, соответствующая проданному выпуску.

Из 270 м после выпуска 500 штук с отрезом 0,50 м остаётся 20 м потерь при нулевом остатке. В отдельном примере частичной продажи на дату отчёта учтено 1,5 ч при результате 1 200 ₽, или 800 ₽/ч. Проверки [1](https://github.com/Murfag/finstock-android/blob/630d9f2bd8c9b6ca803fc1b13f69b54694e1a1f8/app/src/uiProbe/java/io/finstock/pilot/WorkshopDbTest.kt#L83 "WorkshopDbTest.splitTimeAndMoney"), [2](https://github.com/Murfag/finstock-android/blob/630d9f2bd8c9b6ca803fc1b13f69b54694e1a1f8/app/src/uiProbe/java/io/finstock/pilot/ReportDbTest.kt#L533 "ReportDbTest.partialSaleUsesOnlyStageAndDealMinutesKnownAtCutoff"), [3](https://github.com/Murfag/finstock-android/blob/630d9f2bd8c9b6ca803fc1b13f69b54694e1a1f8/app/src/uiProbe/java/io/finstock/pilot/WorkshopDbTest.kt#L638 "WorkshopDbTest.independentCostAndTimeWeightsConserveKopecks"), [4](https://github.com/Murfag/finstock-android/blob/630d9f2bd8c9b6ca803fc1b13f69b54694e1a1f8/app/src/uiProbe/java/io/finstock/pilot/WorkshopDbTest.kt#L389 "WorkshopDbTest.confirmedTotalLossIsExpensedOnce").

**Осталось проверить**

Проверить долю труда на нескольких выходах и согласовать месяц признания полной потери.

### Q5. Шаблоны

> Доступны фиксированные нормы, параметры и зависимости, формулы, несколько этапов и выходов. Пользователь создаёт новые процессы без написания кода.

В сохранённом процессе фасовки после изменения нормы для десяти изделий требуется 20 этикеток. В редакторе сборки публикация новой нормы сохраняет старую партию. Проверены версия, копирование и отказ при цикле формул. Проверки [1](https://github.com/Murfag/finstock-android/blob/630d9f2bd8c9b6ca803fc1b13f69b54694e1a1f8/app/src/uiProbe/java/io/finstock/pilot/AcceptanceDbTest.kt#L86 "AcceptanceDbTest.customTwoStageRunKeepsItsOwnNorms"), [2](https://github.com/Murfag/finstock-android/blob/630d9f2bd8c9b6ca803fc1b13f69b54694e1a1f8/app/src/uiProbe/java/io/finstock/pilot/RecipeDbTest.kt#L70 "RecipeDbTest.kitsAndIntermediate"), [3](https://github.com/Murfag/finstock-android/blob/630d9f2bd8c9b6ca803fc1b13f69b54694e1a1f8/app/src/uiProbe/java/io/finstock/pilot/RecipeDbTest.kt#L80 "RecipeDbTest.rejectInvalidExpressions"), [4](https://github.com/Murfag/finstock-android/blob/630d9f2bd8c9b6ca803fc1b13f69b54694e1a1f8/app/src/uiProbe/java/io/finstock/pilot/RecipeDbTest.kt#L110 "RecipeDbTest.twoStageDraftComparesRulesEvenWithTheSameHeader"), [5](https://github.com/Murfag/finstock-android/blob/630d9f2bd8c9b6ca803fc1b13f69b54694e1a1f8/app/src/uiProbe/java/io/finstock/pilot/JournalScreenTest.kt#L3434 "JournalScreenTest.processScreenKeepsTheDraftWhenCopyingAPublishedVersion").

**Осталось проверить**

Ввести реальные нормы, проверить свои единицы и переход между этапами в разные дни.

### Q6. Переход

> Переносится доступная финансовая история, проверенные остатки и история производства. Старая выработка не списывает запасы повторно. Стоимость может быть неизвестной.

В учебном переносе финансовой истории три операции, в том числе один перевод. В отдельном опыте архив весов повторно прочитан после восстановления без появления запасов. Проверки [1](https://github.com/Murfag/finstock-android/blob/630d9f2bd8c9b6ca803fc1b13f69b54694e1a1f8/app/src/uiProbe/java/io/finstock/pilot/MigrationDbTest.kt#L1060 "MigrationDbTest.stageAndRestore"), [2](https://github.com/Murfag/finstock-android/blob/630d9f2bd8c9b6ca803fc1b13f69b54694e1a1f8/app/src/uiProbe/java/io/finstock/pilot/MigrationDbTest.kt#L1529 "MigrationDbTest.archivedWeightsDoNotInventPiecesStockOrFinance"), [3](https://github.com/Murfag/finstock-android/blob/630d9f2bd8c9b6ca803fc1b13f69b54694e1a1f8/app/src/uiProbe/java/io/finstock/pilot/MigrationDbTest.kt#L1209 "MigrationDbTest.cutoverListsEveryRollAndPreservesMultiplicitiesOnRestore"), [4](https://github.com/Murfag/finstock-android/blob/630d9f2bd8c9b6ca803fc1b13f69b54694e1a1f8/app/src/uiProbe/java/io/finstock/pilot/AcceptanceDbTest.kt#L20 "AcceptanceDbTest.delayedFreightAndUnknownOpeningValue").

**Осталось проверить**

Сверить срез, долги и непривязанные строки. Сохранить исходные файлы вне публичного репозитория.

### Q7. Налоги

> Автоматический расчёт поддерживаемых обязательств сочетается с ручной корректировкой и проверкой правил. Отдельно видны начисления, оплаты и задолженность.

В ручном примере долг равен 6 500 ₽. Проверено предупреждение о расходе за сверенный период. Условный расчёт выполняется в тестах, реестр рабочих формул пуст. Проверки [1](https://github.com/Murfag/finstock-android/blob/630d9f2bd8c9b6ca803fc1b13f69b54694e1a1f8/app/src/uiProbe/java/io/finstock/pilot/TaxDbTest.kt#L811 "TaxDbTest.taxesAreNotDoubleExpenses"), [2](https://github.com/Murfag/finstock-android/blob/630d9f2bd8c9b6ca803fc1b13f69b54694e1a1f8/app/src/uiProbe/java/io/finstock/pilot/TaxDbTest.kt#L1178 "TaxDbTest.confirmedPeriodNoticeBeforeNewExpenseKeepsBillAndProfitSeparate"), [3](https://github.com/Murfag/finstock-android/blob/630d9f2bd8c9b6ca803fc1b13f69b54694e1a1f8/app/src/test/java/io/finstock/pilot/TaxRulesTest.kt#L77 "TaxRulesTest.illustrativeAnnualTraceAndFailClosedRegistry"), [4](https://github.com/Murfag/finstock-android/blob/630d9f2bd8c9b6ca803fc1b13f69b54694e1a1f8/app/src/uiProbe/java/io/finstock/pilot/TaxDbTest.kt#L559 "TaxDbTest.closedPeriodRevisionReplaysBothSelectionsWithoutChangingPaymentAfterRestore").

**Осталось проверить**

Нужны согласованные с бухгалтером случаи, версии правил и повторная проверка после корректировки. Автоматический расчёт остаётся открытым.

### Q8. Вариант А

> Разработка идёт последовательно по полным модулям. Завершение продукта требует интеграции и приёмки всех согласованных функций, включая менее приоритетные.

Восстановление и возврат проверены на учебных данных. Проверены записи обо всех 98 задачах, 58 требованиях и 17 сценариях. По реестру открыто 19 задач. Проверки [1](https://github.com/Murfag/finstock-android/blob/630d9f2bd8c9b6ca803fc1b13f69b54694e1a1f8/app/src/uiProbe/java/io/finstock/pilot/TransferDbTest.kt#L207 "TransferDbTest.transferAllAndRollback"), [2](https://github.com/Murfag/finstock-android/blob/630d9f2bd8c9b6ca803fc1b13f69b54694e1a1f8/app/src/uiProbe/java/io/finstock/pilot/AcceptanceDbTest.kt#L152 "AcceptanceDbTest.offlineMonthBoundarySurvivesReopensAndRetroactiveCorrection"), [3](https://github.com/Murfag/finstock-android/blob/630d9f2bd8c9b6ca803fc1b13f69b54694e1a1f8/app/src/uiProbe/java/io/finstock/pilot/JournalScreenTest.kt#L3473 "JournalScreenTest.weeklyHistoryPresentsCreationAndAcceptanceBesideTheCorrectCopy").

**Осталось проверить**

Завершить проверку всех модулей, включая физическое устройство, получение копии, постоянную подпись и согласованный перенос.

