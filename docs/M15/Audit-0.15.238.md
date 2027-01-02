# FinStock 0.15.238 · сверка с 0.15.237

[Предыдущая сверка](Audit-0.15.237.md) · [Исходная ревизия](https://github.com/Murfag/finstock-android/commit/d555bf327890952c8ad2a4df4267bbd854144cb8) · [Автоматические тесты](Verification-0.15.238.md) · [Запуск](https://github.com/Murfag/finstock-android/actions/runs/53246433694) · [Реестр задач](https://github.com/Murfag/finstock-android/blob/75341dd59b38d855e09437cfacc4432664753d54/docs/M15/TaskChecks.tsv)

## Сценарии

Для M07.01 и P01 проверено, что сохранённая незавершённая рецептура остаётся доступной при открытии опубликованного процесса.

- В [редакторе производства](../M07/README.md#сохранённый-черновик-и-опубликованная-версия) открыли опубликованную сборку с нормой две детали. Сохранили черновик с расходом три детали. Из версии 1 сделали отдельную копию. После публикации черновика получилась версия 2. Ранее начатая партия осталась на первой версии.
- Для двухэтапной фасовки изменили расход этикеток с одной до двух на изделие без изменения названия процесса. Для десяти изделий план потребовал 20 этикеток. Сохранение из устаревшей формы отклонено как до, так и после публикации.
- Для нарезки с отсутствующим выходом последнего этапа неудачная публикация сохранила все строки черновика. После возвращения выхода появилась следующая версия. Отдельно проверены копия незавершённого процесса и запрет перезаписи из исторической версии.

Проверки выполнены на учебных данных с Room и Robolectric API 34. Для проверки на телефоне есть [отдельный маршрут](Owner-checks.md#черновик-производства-и-копия). Версия базы и формат обмена прежние.

[Сквозная проверка](https://github.com/Murfag/finstock-android/actions/runs/53246433694/job/164893457342) завершила К01–К08 на Android 14 с переносом на Android 16, сверкой XLSX и повторным чтением с диска.

## Контрольная книга и тесты

Сравнение [исходной книги](https://github.com/Murfag/finstock-android/blob/0fe6d715cd432659ab7601f188e401fee1e15e0b/docs/M00/FinStock-M00-progress.xlsx) с [текущей](https://github.com/Murfag/finstock-android/blob/75341dd59b38d855e09437cfacc4432664753d54/docs/M00/FinStock-M00-progress.xlsx) показало изменения в одной строке задач и одной строке требований в столбцах F и G. Остальные 27 файлов внутри книги совпали полностью. Обновлена та же задача в реестре проверок, перечень 58 контрольных примеров сохранён.

Технически готовы **79 из 98 задач**. Среди [19 открытых](Readiness.md) у девяти готов код, шесть проверяются на месте, четыре требуют доработки после сверки банковских условий и налоговых правил.

Сопоставлены пары «класс и метод» из двух успешных протоколов. Сохранены все проверки предыдущей версии. Было 524 теста, добавлено ещё пять.

- [JournalScreenTest.processScreenKeepsTheDraftWhenCopyingAPublishedVersion](https://github.com/Murfag/finstock-android/blob/d555bf327890952c8ad2a4df4267bbd854144cb8/app/src/uiProbe/java/io/finstock/pilot/JournalScreenTest.kt#L3434)
- [RecipeDbTest.copyingADraftCreatesAnIndependentVersionAndKeepsTheOriginal](https://github.com/Murfag/finstock-android/blob/d555bf327890952c8ad2a4df4267bbd854144cb8/app/src/uiProbe/java/io/finstock/pilot/RecipeDbTest.kt#L136)
- [RecipeDbTest.historicalVersionCannotBecomeACurrentDraftByAccident](https://github.com/Murfag/finstock-android/blob/d555bf327890952c8ad2a4df4267bbd854144cb8/app/src/uiProbe/java/io/finstock/pilot/RecipeDbTest.kt#L149)
- [RecipeDbTest.publishingAnotherVersionCannotEraseAnUnfinishedProcess](https://github.com/Murfag/finstock-android/blob/d555bf327890952c8ad2a4df4267bbd854144cb8/app/src/uiProbe/java/io/finstock/pilot/RecipeDbTest.kt#L87)
- [RecipeDbTest.twoStageDraftComparesRulesEvenWithTheSameHeader](https://github.com/Murfag/finstock-android/blob/d555bf327890952c8ad2a4df4267bbd854144cb8/app/src/uiProbe/java/io/finstock/pilot/RecipeDbTest.kt#L110)

## Восемь решений из спецификации

Названия и условия приведены по [спецификации 1.0](https://github.com/Murfag/finstock-android/blob/d555bf327890952c8ad2a4df4267bbd854144cb8/docs/Функциональная_спецификация_1.0.docx). Номера ведут к коду выполненных примеров на этой ревизии. Для первых двух решений результат можно сверить в [общем сценарии](https://github.com/Murfag/finstock-android/blob/d555bf327890952c8ad2a4df4267bbd854144cb8/app/src/scenarios/java/io/finstock/pilot/Acceptance.kt#L7). Все суммы учебные. Состояние приёмки сохранено.

### Q1. Продажа

> Фактическая прибыль появляется, когда выполнены оба условия — полная оплата и исполнение. Используется более поздняя дата. Один заказ может включать несколько самостоятельных продаж.

В двух вариантах расчёта прибыль по продаже 4 000 ₽ возникает после отгрузки и полной оплаты. При полной предоплате накануне отгрузки в первый день прибыли нет. Дополнительно проверен заказ с двумя поступлениями. Проверки [1](https://github.com/Murfag/finstock-android/blob/d555bf327890952c8ad2a4df4267bbd854144cb8/app/src/uiProbe/java/io/finstock/pilot/AcceptanceDbTest.kt#L16 "AcceptanceDbTest.k01ThroughK08"), [2](https://github.com/Murfag/finstock-android/blob/d555bf327890952c8ad2a4df4267bbd854144cb8/app/src/uiProbe/java/io/finstock/pilot/AcceptanceDbTest.kt#L17 "AcceptanceDbTest.k01ThroughK08PaidInFullBeforeShipment"), [3](https://github.com/Murfag/finstock-android/blob/d555bf327890952c8ad2a4df4267bbd854144cb8/app/src/uiProbe/java/io/finstock/pilot/SalesDbTest.kt#L255 "SalesDbTest.splitOrderWithPausedBatchAndTwoReceipts").

**Осталось проверить**

Сверить даты исполнения и окончательной оплаты по каждой продаже одного заказа.

### Q2. Доход ИП

> Личная аналитика учитывает чистую прибыль бизнеса после аренды и налогов. Перевод себе меняет остатки кошельков без повторного дохода. Результат до налогов доступен отдельно.

В К01–К08 результат до налогов 3 200 ₽, после налогов 3 000 ₽. Личный результат также 3 000 ₽ при переводе себе 1 500 ₽. Проверены остатки 49 500 ₽ и 11 500 ₽. Проверки [1](https://github.com/Murfag/finstock-android/blob/d555bf327890952c8ad2a4df4267bbd854144cb8/app/src/uiProbe/java/io/finstock/pilot/AcceptanceDbTest.kt#L16 "AcceptanceDbTest.k01ThroughK08"), [2](https://github.com/Murfag/finstock-android/blob/d555bf327890952c8ad2a4df4267bbd854144cb8/app/src/uiProbe/java/io/finstock/pilot/ReportDbTest.kt#L255 "ReportDbTest.recognitionRentTaxPersonalTransferAndLoss").

**Осталось проверить**

Сопоставить с независимым итогом месяца. Отдельно проверить аренду и начисления.

### Q3. Стоимость

> Сохраняется фактическая стоимость выбранного экземпляра. Средневзвешенная стоимость и FIFO доступны для сравнения без изменения исходных движений.

При продаже половины выпуска стоимость проданной части и остатка совпадает для каждой из трёх оценок. После сравнения полная выгрузка базы осталась прежней. Проверки [1](https://github.com/Murfag/finstock-android/blob/d555bf327890952c8ad2a4df4267bbd854144cb8/app/src/uiProbe/java/io/finstock/pilot/WorkshopDbTest.kt#L523 "WorkshopDbTest.comparisonValuesProductionBeforeAndAfterDispatchAndPartialSale"), [2](https://github.com/Murfag/finstock-android/blob/d555bf327890952c8ad2a4df4267bbd854144cb8/app/src/uiProbe/java/io/finstock/pilot/WorkshopDbTest.kt#L262 "WorkshopDbTest.materialSourceKeepsPhysicalInvoiceLineWhenValuationChanges").

**Осталось проверить**

Для двух внешне одинаковых рулонов с разной ценой сверить физическую отгрузку и оценку по выбранному экземпляру.

### Q4. Потери

> Брак увеличивает стоимость годной продукции. Показатель потерь виден отдельно. Время хранится с датой работы. В доходности учитывается доля труда, соответствующая проданному выпуску.

Из 270 м после выпуска 500 штук с отрезом 0,50 м остаётся 20 м потерь при нулевом остатке. В отдельном примере частичной продажи на дату отчёта учтено 1,5 ч при результате 1 200 ₽, или 800 ₽/ч. Проверки [1](https://github.com/Murfag/finstock-android/blob/d555bf327890952c8ad2a4df4267bbd854144cb8/app/src/uiProbe/java/io/finstock/pilot/WorkshopDbTest.kt#L83 "WorkshopDbTest.splitTimeAndMoney"), [2](https://github.com/Murfag/finstock-android/blob/d555bf327890952c8ad2a4df4267bbd854144cb8/app/src/uiProbe/java/io/finstock/pilot/ReportDbTest.kt#L533 "ReportDbTest.partialSaleUsesOnlyStageAndDealMinutesKnownAtCutoff"), [3](https://github.com/Murfag/finstock-android/blob/d555bf327890952c8ad2a4df4267bbd854144cb8/app/src/uiProbe/java/io/finstock/pilot/WorkshopDbTest.kt#L638 "WorkshopDbTest.independentCostAndTimeWeightsConserveKopecks"), [4](https://github.com/Murfag/finstock-android/blob/d555bf327890952c8ad2a4df4267bbd854144cb8/app/src/uiProbe/java/io/finstock/pilot/WorkshopDbTest.kt#L389 "WorkshopDbTest.confirmedTotalLossIsExpensedOnce").

**Осталось проверить**

Проверить долю труда на нескольких выходах и согласовать месяц признания полной потери.

### Q5. Шаблоны

> Доступны фиксированные нормы, параметры и зависимости, формулы, несколько этапов и выходов. Пользователь создаёт новые процессы без написания кода.

В сохранённом процессе фасовки после изменения нормы для десяти изделий требуется 20 этикеток. В редакторе сборки публикация новой нормы сохраняет старую партию. Проверены версия, копирование и отказ при цикле формул. Проверки [1](https://github.com/Murfag/finstock-android/blob/d555bf327890952c8ad2a4df4267bbd854144cb8/app/src/uiProbe/java/io/finstock/pilot/AcceptanceDbTest.kt#L86 "AcceptanceDbTest.customTwoStageRunKeepsItsOwnNorms"), [2](https://github.com/Murfag/finstock-android/blob/d555bf327890952c8ad2a4df4267bbd854144cb8/app/src/uiProbe/java/io/finstock/pilot/RecipeDbTest.kt#L70 "RecipeDbTest.kitsAndIntermediate"), [3](https://github.com/Murfag/finstock-android/blob/d555bf327890952c8ad2a4df4267bbd854144cb8/app/src/uiProbe/java/io/finstock/pilot/RecipeDbTest.kt#L80 "RecipeDbTest.rejectInvalidExpressions"), [4](https://github.com/Murfag/finstock-android/blob/d555bf327890952c8ad2a4df4267bbd854144cb8/app/src/uiProbe/java/io/finstock/pilot/RecipeDbTest.kt#L110 "RecipeDbTest.twoStageDraftComparesRulesEvenWithTheSameHeader"), [5](https://github.com/Murfag/finstock-android/blob/d555bf327890952c8ad2a4df4267bbd854144cb8/app/src/uiProbe/java/io/finstock/pilot/JournalScreenTest.kt#L3434 "JournalScreenTest.processScreenKeepsTheDraftWhenCopyingAPublishedVersion").

**Осталось проверить**

Ввести реальные нормы, проверить свои единицы и переход между этапами в разные дни.

### Q6. Переход

> Переносится доступная финансовая история, проверенные остатки и история производства. Старая выработка не списывает запасы повторно. Стоимость может быть неизвестной.

В учебном переносе финансовой истории три операции, в том числе один перевод. В отдельном опыте архив весов повторно прочитан после восстановления без появления запасов. Проверки [1](https://github.com/Murfag/finstock-android/blob/d555bf327890952c8ad2a4df4267bbd854144cb8/app/src/uiProbe/java/io/finstock/pilot/MigrationDbTest.kt#L1060 "MigrationDbTest.stageAndRestore"), [2](https://github.com/Murfag/finstock-android/blob/d555bf327890952c8ad2a4df4267bbd854144cb8/app/src/uiProbe/java/io/finstock/pilot/MigrationDbTest.kt#L1529 "MigrationDbTest.archivedWeightsDoNotInventPiecesStockOrFinance"), [3](https://github.com/Murfag/finstock-android/blob/d555bf327890952c8ad2a4df4267bbd854144cb8/app/src/uiProbe/java/io/finstock/pilot/MigrationDbTest.kt#L1209 "MigrationDbTest.cutoverListsEveryRollAndPreservesMultiplicitiesOnRestore"), [4](https://github.com/Murfag/finstock-android/blob/d555bf327890952c8ad2a4df4267bbd854144cb8/app/src/uiProbe/java/io/finstock/pilot/AcceptanceDbTest.kt#L20 "AcceptanceDbTest.delayedFreightAndUnknownOpeningValue").

**Осталось проверить**

Сверить срез, долги и непривязанные строки. Сохранить исходные файлы вне публичного репозитория.

### Q7. Налоги

> Автоматический расчёт поддерживаемых обязательств сочетается с ручной корректировкой и проверкой правил. Отдельно видны начисления, оплаты и задолженность.

В ручном примере долг равен 6 500 ₽. Проверено предупреждение о расходе за сверенный период. Условный расчёт выполняется в тестах, реестр рабочих формул пуст. Проверки [1](https://github.com/Murfag/finstock-android/blob/d555bf327890952c8ad2a4df4267bbd854144cb8/app/src/uiProbe/java/io/finstock/pilot/TaxDbTest.kt#L811 "TaxDbTest.taxesAreNotDoubleExpenses"), [2](https://github.com/Murfag/finstock-android/blob/d555bf327890952c8ad2a4df4267bbd854144cb8/app/src/uiProbe/java/io/finstock/pilot/TaxDbTest.kt#L1178 "TaxDbTest.confirmedPeriodNoticeBeforeNewExpenseKeepsBillAndProfitSeparate"), [3](https://github.com/Murfag/finstock-android/blob/d555bf327890952c8ad2a4df4267bbd854144cb8/app/src/test/java/io/finstock/pilot/TaxRulesTest.kt#L77 "TaxRulesTest.illustrativeAnnualTraceAndFailClosedRegistry"), [4](https://github.com/Murfag/finstock-android/blob/d555bf327890952c8ad2a4df4267bbd854144cb8/app/src/uiProbe/java/io/finstock/pilot/TaxDbTest.kt#L559 "TaxDbTest.closedPeriodRevisionReplaysBothSelectionsWithoutChangingPaymentAfterRestore").

**Осталось проверить**

Нужны согласованные с бухгалтером случаи, версии правил и повторная проверка после корректировки. Автоматический расчёт остаётся открытым.

### Q8. Вариант А

> Разработка идёт последовательно по полным модулям. Завершение продукта требует интеграции и приёмки всех согласованных функций, включая менее приоритетные.

Восстановление и возврат проверены на учебных данных. Проверены записи обо всех 98 задачах, 58 требованиях и 17 сценариях. По реестру открыто 19 задач. Проверки [1](https://github.com/Murfag/finstock-android/blob/d555bf327890952c8ad2a4df4267bbd854144cb8/app/src/uiProbe/java/io/finstock/pilot/TransferDbTest.kt#L207 "TransferDbTest.transferAllAndRollback"), [2](https://github.com/Murfag/finstock-android/blob/d555bf327890952c8ad2a4df4267bbd854144cb8/app/src/uiProbe/java/io/finstock/pilot/AcceptanceDbTest.kt#L152 "AcceptanceDbTest.offlineMonthBoundarySurvivesReopensAndRetroactiveCorrection").

**Осталось проверить**

Завершить проверку всех модулей, включая физическое устройство, получение копии, постоянную подпись и согласованный перенос.

