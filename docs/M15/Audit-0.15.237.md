# FinStock 0.15.237 · сверка с 0.15.236

[Предыдущая сверка](Audit-0.15.236.md) · [Исходная ревизия](https://github.com/Murfag/finstock-android/commit/a80e09f164b1c07c5bf13d0dfa5e35ab8b39e285) · [Автоматические тесты](Verification-0.15.237.md) · [Запуск](https://github.com/Murfag/finstock-android/actions/runs/53242931021) · [Реестр задач](https://github.com/Murfag/finstock-android/blob/0fe6d715cd432659ab7601f188e401fee1e15e0b/docs/M15/TaskChecks.tsv)

## Сценарии

| Задачи и требования | Проверка | Ограничение |
|---|---|---|
| M11.03 · N04 | [Рублёвый расход ИП с личной карты](../M11/README.md#запись-за-сверенный-период) влияет на управленческий результат. До решения владельца он остаётся в списке невыбранных операций. | Подтверждение проводки не включает её в налоговый расчёт. |
| M11.04 · N01 и N04 | [Перед изменением даты](Owner-checks.md#поздняя-запись-в-журнале) проверяются оба периода. Учтены действующие версии и прямые связи. | Рабочие формулы требуют согласованных примеров. Предупреждение действует для ручной записи из журнала. |

## Проверка на учебных данных

Сверены даты начала и конца периода, отбор личных и предпринимательских операций, валютные кошельки и смена назначения. При расходе ИП 35 ₽ и трёх начислениях по 12 ₽ результат за период до налогов составил −35 ₽, после налогов −71 ₽. В предупреждение вошло одно начисление с отметкой сверки у действующей версии. Оба неподтверждённых начисления сохранены в отчёте.

Проверены отклонение устаревшего подтверждения после изменения версии начисления, перенос на следующий месяц, повторное чтение Excel, отмена после восстановления и отсутствие двойного предупреждения для явно исключённой суммы. В форме Compose проверены возврат к вводу 45 ₽, сохранение, история операции и отмена. Примеры выполнены с Room и Robolectric API 34. Реальные ставки и данные владельца не использовались.

В [первом прогоне](https://github.com/Murfag/finstock-android/actions/runs/53241569463/job/164877835842) пять сценариев Compose не дождались сведений о налогах и действий в истории и при отмене. [Исправление](https://github.com/Murfag/finstock-android/commit/a80e09f164b1c07c5bf13d0dfa5e35ab8b39e285) загружает сведения по сохранённой записи по идентификатору. Для просмотра не создаётся черновик и не запускается транзакция записи. При подтверждении приложение заново сверяет данные внутри транзакции. После восстановления из Excel тест сравнивает оба способа получения предупреждения.

[Сквозная проверка](https://github.com/Murfag/finstock-android/actions/runs/53242931021/job/164882195210) завершила К01–К08 на Android 14 с переносом на Android 16, сверкой XLSX и повторным чтением с диска.

## Контрольная книга и тесты

Сравнение [исходной книги](https://github.com/Murfag/finstock-android/blob/677e5811da05c5fd60aa25b10f189692bc078051/docs/M00/FinStock-M00-progress.xlsx) с [текущей](https://github.com/Murfag/finstock-android/blob/0fe6d715cd432659ab7601f188e401fee1e15e0b/docs/M00/FinStock-M00-progress.xlsx) показало изменения в двух строках задач и двух строках требований в столбцах F и G. Остальные 27 файлов внутри книги совпали полностью. Обновлены те же две задачи в реестре проверок, перечень 58 контрольных примеров сохранён.

Технически готовы **79 из 98 задач**. Среди [19 открытых](Readiness.md) у девяти готов код, шесть проверяются на месте, четыре требуют доработки после сверки банковских условий и налоговых правил.

Сопоставлены пары «класс и метод» из двух успешных протоколов. Сохранены все проверки предыдущей версии. Было 519 тестов, добавлено ещё пять.

- [JournalScreenTest.lateJournalExpenseCanReturnFromConfirmedPeriodNoticeWithoutPosting](https://github.com/Murfag/finstock-android/blob/a80e09f164b1c07c5bf13d0dfa5e35ab8b39e285/app/src/uiProbe/java/io/finstock/pilot/JournalScreenTest.kt#L3399)
- [TaxDbTest.confirmedPeriodNoticeBeforeNewExpenseKeepsBillAndProfitSeparate](https://github.com/Murfag/finstock-android/blob/a80e09f164b1c07c5bf13d0dfa5e35ab8b39e285/app/src/uiProbe/java/io/finstock/pilot/TaxDbTest.kt#L1178)
- [TaxDbTest.journalPeriodReviewTracksBothDatesAndCancellationAcrossRestore](https://github.com/Murfag/finstock-android/blob/a80e09f164b1c07c5bf13d0dfa5e35ab8b39e285/app/src/uiProbe/java/io/finstock/pilot/TaxDbTest.kt#L1238)
- [TaxDbTest.linkedDecisionAndUnselectedPeriodNeverWarnTwiceForSameBill](https://github.com/Murfag/finstock-android/blob/a80e09f164b1c07c5bf13d0dfa5e35ab8b39e285/app/src/uiProbe/java/io/finstock/pilot/TaxDbTest.kt#L1278)
- [TaxDbTest.periodNoticeRejectsNewConfirmationAndRevisedBillBeforePosting](https://github.com/Murfag/finstock-android/blob/a80e09f164b1c07c5bf13d0dfa5e35ab8b39e285/app/src/uiProbe/java/io/finstock/pilot/TaxDbTest.kt#L1213)

## Восемь решений из спецификации

Названия и условия приведены по [спецификации 1.0](https://github.com/Murfag/finstock-android/blob/a80e09f164b1c07c5bf13d0dfa5e35ab8b39e285/docs/Функциональная_спецификация_1.0.docx). Номера ведут к коду выполненных примеров на этой ревизии. Для первых двух решений результат можно сверить в [общем сценарии](https://github.com/Murfag/finstock-android/blob/a80e09f164b1c07c5bf13d0dfa5e35ab8b39e285/app/src/scenarios/java/io/finstock/pilot/Acceptance.kt#L7). Все суммы учебные. Состояние приёмки сохранено.

### Q1. Продажа

> Фактическая прибыль появляется, когда выполнены оба условия — полная оплата и исполнение. Используется более поздняя дата. Один заказ может включать несколько самостоятельных продаж.

В двух вариантах расчёта прибыль по продаже 4 000 ₽ возникает после отгрузки и полной оплаты. При полной предоплате накануне отгрузки в первый день прибыли нет. Дополнительно проверен заказ с двумя поступлениями. Проверки [1](https://github.com/Murfag/finstock-android/blob/a80e09f164b1c07c5bf13d0dfa5e35ab8b39e285/app/src/uiProbe/java/io/finstock/pilot/AcceptanceDbTest.kt#L16 "AcceptanceDbTest.k01ThroughK08"), [2](https://github.com/Murfag/finstock-android/blob/a80e09f164b1c07c5bf13d0dfa5e35ab8b39e285/app/src/uiProbe/java/io/finstock/pilot/AcceptanceDbTest.kt#L17 "AcceptanceDbTest.k01ThroughK08PaidInFullBeforeShipment"), [3](https://github.com/Murfag/finstock-android/blob/a80e09f164b1c07c5bf13d0dfa5e35ab8b39e285/app/src/uiProbe/java/io/finstock/pilot/SalesDbTest.kt#L255 "SalesDbTest.splitOrderWithPausedBatchAndTwoReceipts").

**Осталось проверить**

Сверить даты исполнения и окончательной оплаты по каждой продаже одного заказа.

### Q2. Доход ИП

> Личная аналитика учитывает чистую прибыль бизнеса после аренды и налогов. Перевод себе меняет остатки кошельков без повторного дохода. Результат до налогов доступен отдельно.

В К01–К08 результат до налогов 3 200 ₽, после налогов 3 000 ₽. Личный результат также 3 000 ₽ при переводе себе 1 500 ₽. Проверены остатки 49 500 ₽ и 11 500 ₽. Проверки [1](https://github.com/Murfag/finstock-android/blob/a80e09f164b1c07c5bf13d0dfa5e35ab8b39e285/app/src/uiProbe/java/io/finstock/pilot/AcceptanceDbTest.kt#L16 "AcceptanceDbTest.k01ThroughK08"), [2](https://github.com/Murfag/finstock-android/blob/a80e09f164b1c07c5bf13d0dfa5e35ab8b39e285/app/src/uiProbe/java/io/finstock/pilot/ReportDbTest.kt#L255 "ReportDbTest.recognitionRentTaxPersonalTransferAndLoss").

**Осталось проверить**

Сопоставить с независимым итогом месяца. Отдельно проверить аренду и начисления.

### Q3. Стоимость

> Сохраняется фактическая стоимость выбранного экземпляра. Средневзвешенная стоимость и FIFO доступны для сравнения без изменения исходных движений.

При продаже половины выпуска стоимость проданной части и остатка совпадает для каждой из трёх оценок. После сравнения полная выгрузка базы осталась прежней. Проверки [1](https://github.com/Murfag/finstock-android/blob/a80e09f164b1c07c5bf13d0dfa5e35ab8b39e285/app/src/uiProbe/java/io/finstock/pilot/WorkshopDbTest.kt#L523 "WorkshopDbTest.comparisonValuesProductionBeforeAndAfterDispatchAndPartialSale"), [2](https://github.com/Murfag/finstock-android/blob/a80e09f164b1c07c5bf13d0dfa5e35ab8b39e285/app/src/uiProbe/java/io/finstock/pilot/WorkshopDbTest.kt#L262 "WorkshopDbTest.materialSourceKeepsPhysicalInvoiceLineWhenValuationChanges").

**Осталось проверить**

Для двух внешне одинаковых рулонов с разной ценой сверить физическую отгрузку и оценку по выбранному экземпляру.

### Q4. Потери

> Брак увеличивает стоимость годной продукции. Показатель потерь виден отдельно. Время хранится с датой работы. В доходности учитывается доля труда, соответствующая проданному выпуску.

Из 270 м после выпуска 500 штук с отрезом 0,50 м остаётся 20 м потерь при нулевом остатке. В отдельном примере частичной продажи на дату отчёта учтено 1,5 ч при результате 1 200 ₽, или 800 ₽/ч. Проверки [1](https://github.com/Murfag/finstock-android/blob/a80e09f164b1c07c5bf13d0dfa5e35ab8b39e285/app/src/uiProbe/java/io/finstock/pilot/WorkshopDbTest.kt#L83 "WorkshopDbTest.splitTimeAndMoney"), [2](https://github.com/Murfag/finstock-android/blob/a80e09f164b1c07c5bf13d0dfa5e35ab8b39e285/app/src/uiProbe/java/io/finstock/pilot/ReportDbTest.kt#L533 "ReportDbTest.partialSaleUsesOnlyStageAndDealMinutesKnownAtCutoff"), [3](https://github.com/Murfag/finstock-android/blob/a80e09f164b1c07c5bf13d0dfa5e35ab8b39e285/app/src/uiProbe/java/io/finstock/pilot/WorkshopDbTest.kt#L638 "WorkshopDbTest.independentCostAndTimeWeightsConserveKopecks"), [4](https://github.com/Murfag/finstock-android/blob/a80e09f164b1c07c5bf13d0dfa5e35ab8b39e285/app/src/uiProbe/java/io/finstock/pilot/WorkshopDbTest.kt#L389 "WorkshopDbTest.confirmedTotalLossIsExpensedOnce").

**Осталось проверить**

Проверить долю труда на нескольких выходах и согласовать месяц признания полной потери.

### Q5. Шаблоны

> Доступны фиксированные нормы, параметры и зависимости, формулы, несколько этапов и выходов. Пользователь создаёт новые процессы без написания кода.

Для двухэтапного процесса после правки нормы завершённая партия сохраняет расход 10, новая требует 8. Для комплекта потребность 25 единиц округляется до закупки 30. Проверен отказ при цикле формул. Проверки [1](https://github.com/Murfag/finstock-android/blob/a80e09f164b1c07c5bf13d0dfa5e35ab8b39e285/app/src/uiProbe/java/io/finstock/pilot/AcceptanceDbTest.kt#L86 "AcceptanceDbTest.customTwoStageRunKeepsItsOwnNorms"), [2](https://github.com/Murfag/finstock-android/blob/a80e09f164b1c07c5bf13d0dfa5e35ab8b39e285/app/src/uiProbe/java/io/finstock/pilot/RecipeDbTest.kt#L70 "RecipeDbTest.kitsAndIntermediate"), [3](https://github.com/Murfag/finstock-android/blob/a80e09f164b1c07c5bf13d0dfa5e35ab8b39e285/app/src/uiProbe/java/io/finstock/pilot/RecipeDbTest.kt#L80 "RecipeDbTest.rejectInvalidExpressions").

**Осталось проверить**

На телефоне создать новый процесс и проверить входные параметры, округление и выпуск двух видов продукции.

### Q6. Переход

> Переносится доступная финансовая история, проверенные остатки и история производства. Старая выработка не списывает запасы повторно. Стоимость может быть неизвестной.

В учебном переносе финансовой истории три операции, в том числе один перевод. В отдельном опыте архив весов повторно прочитан после восстановления без появления запасов. Проверки [1](https://github.com/Murfag/finstock-android/blob/a80e09f164b1c07c5bf13d0dfa5e35ab8b39e285/app/src/uiProbe/java/io/finstock/pilot/MigrationDbTest.kt#L1060 "MigrationDbTest.stageAndRestore"), [2](https://github.com/Murfag/finstock-android/blob/a80e09f164b1c07c5bf13d0dfa5e35ab8b39e285/app/src/uiProbe/java/io/finstock/pilot/MigrationDbTest.kt#L1529 "MigrationDbTest.archivedWeightsDoNotInventPiecesStockOrFinance"), [3](https://github.com/Murfag/finstock-android/blob/a80e09f164b1c07c5bf13d0dfa5e35ab8b39e285/app/src/uiProbe/java/io/finstock/pilot/MigrationDbTest.kt#L1209 "MigrationDbTest.cutoverListsEveryRollAndPreservesMultiplicitiesOnRestore"), [4](https://github.com/Murfag/finstock-android/blob/a80e09f164b1c07c5bf13d0dfa5e35ab8b39e285/app/src/uiProbe/java/io/finstock/pilot/AcceptanceDbTest.kt#L20 "AcceptanceDbTest.delayedFreightAndUnknownOpeningValue").

**Осталось проверить**

Сверить срез, долги и непривязанные строки. Сохранить исходные файлы вне публичного репозитория.

### Q7. Налоги

> Автоматический расчёт поддерживаемых обязательств сочетается с ручной корректировкой и проверкой правил. Отдельно видны начисления, оплаты и задолженность.

В ручном примере долг равен 6 500 ₽. Проверено предупреждение о расходе за сверенный период. Условный расчёт выполняется в тестах, реестр рабочих формул пуст. Проверки [1](https://github.com/Murfag/finstock-android/blob/a80e09f164b1c07c5bf13d0dfa5e35ab8b39e285/app/src/uiProbe/java/io/finstock/pilot/TaxDbTest.kt#L811 "TaxDbTest.taxesAreNotDoubleExpenses"), [2](https://github.com/Murfag/finstock-android/blob/a80e09f164b1c07c5bf13d0dfa5e35ab8b39e285/app/src/uiProbe/java/io/finstock/pilot/TaxDbTest.kt#L1178 "TaxDbTest.confirmedPeriodNoticeBeforeNewExpenseKeepsBillAndProfitSeparate"), [3](https://github.com/Murfag/finstock-android/blob/a80e09f164b1c07c5bf13d0dfa5e35ab8b39e285/app/src/test/java/io/finstock/pilot/TaxRulesTest.kt#L77 "TaxRulesTest.illustrativeAnnualTraceAndFailClosedRegistry"), [4](https://github.com/Murfag/finstock-android/blob/a80e09f164b1c07c5bf13d0dfa5e35ab8b39e285/app/src/uiProbe/java/io/finstock/pilot/TaxDbTest.kt#L559 "TaxDbTest.closedPeriodRevisionReplaysBothSelectionsWithoutChangingPaymentAfterRestore").

**Осталось проверить**

Нужны согласованные с бухгалтером случаи, версии правил и повторная проверка после корректировки. Автоматический расчёт остаётся открытым.

### Q8. Вариант А

> Разработка идёт последовательно по полным модулям. Завершение продукта требует интеграции и приёмки всех согласованных функций, включая менее приоритетные.

Восстановление и возврат проверены на учебных данных. Проверены записи обо всех 98 задачах, 58 требованиях и 17 сценариях. По реестру открыто 19 задач. Проверки [1](https://github.com/Murfag/finstock-android/blob/a80e09f164b1c07c5bf13d0dfa5e35ab8b39e285/app/src/uiProbe/java/io/finstock/pilot/TransferDbTest.kt#L207 "TransferDbTest.transferAllAndRollback"), [2](https://github.com/Murfag/finstock-android/blob/a80e09f164b1c07c5bf13d0dfa5e35ab8b39e285/app/src/uiProbe/java/io/finstock/pilot/AcceptanceDbTest.kt#L152 "AcceptanceDbTest.offlineMonthBoundarySurvivesReopensAndRetroactiveCorrection").

**Осталось проверить**

Завершить проверку всех модулей, включая физическое устройство, получение копии, постоянную подпись и согласованный перенос.

