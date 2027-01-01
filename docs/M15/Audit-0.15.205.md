# FinStock 0.15.205 · сверка с 0.15.203

[Предыдущая сверка](Audit-0.15.203.md) · [Исходная ревизия](https://github.com/Murfag/finstock-android/commit/580fd8642e18b10880889ddbbdbf12a3757e5b2d) · [Автоматические тесты](Verification-0.15.205.md) · [Запуск](https://github.com/Murfag/finstock-android/actions/runs/53121067751) · [Реестр задач](https://github.com/Murfag/finstock-android/blob/fea2e9d1eb60eab7b325b73bad6bffe12186e039/docs/M15/TaskChecks.tsv)

## Сценарии

| Задачи и требования | Проверка | Ограничение |
|---|---|---|
| M03.00 · F11 | [Частичная оплата](../M03/README.md#частичное-погашение-кредита). Проверены платёж 29 февраля, доплата 2 марта, прежняя нехватка, изменение суммы из журнала, отмена, отказ при устаревших данных и повреждённых связях, перенос через Excel | Распределение по датам задаёт пользователь. Нужна сверка с условиями банка и отдельное подтверждение правил льготы |
| M11.04 · N04 | [Изменение прибыли](../M11/README.md#изменение-прибыли-по-месяцам). Сопоставлены суммы до и после корректировки в общем отчёте и по месяцам. Проверены новый платёж до сохранения, отмена ручной поправки, смена срока, личный налог и повторное открытие версий после переноса | Проверена логика ручного ввода. Расчёт по налоговым правилам требует независимых данных бухгалтера |

## Контрольная книга и тесты

Сравнение [исходной книги](https://github.com/Murfag/finstock-android/blob/7457bd66ff2c8c30cbee4d5d398de004254e99a9/docs/M00/FinStock-M00-progress.xlsx) с [текущей](https://github.com/Murfag/finstock-android/blob/fea2e9d1eb60eab7b325b73bad6bffe12186e039/docs/M00/FinStock-M00-progress.xlsx) показало изменения в двух строках задач и двух строках требований в столбцах F и G. Остальные 27 файлов внутри книги совпали полностью. Обновлены те же две задачи в реестре проверок, перечень 58 контрольных примеров сохранён.

Технически готовы **79 из 98 задач**. Среди [19 открытых](Readiness.md) у девяти готов код, шесть проверяются на месте, четыре требуют доработки после сверки банковских условий и налоговых правил.

Сопоставлены пары «класс и метод» из двух успешных протоколов. Сохранены все проверки предыдущей версии. Было 411 тестов, добавлено ещё шесть.

- [JournalScreenTest.loanScreenOffersOnlyRemainingPrincipalAndShowsDeadlineGap](https://github.com/Murfag/finstock-android/blob/580fd8642e18b10880889ddbbdbf12a3757e5b2d/app/src/uiProbe/java/io/finstock/pilot/JournalScreenTest.kt#L1436)
- [JournalScreenTest.taxMonthPreviewSurvivesSavingAndComparisonWhenBillAmountDoesNotChange](https://github.com/Murfag/finstock-android/blob/580fd8642e18b10880889ddbbdbf12a3757e5b2d/app/src/uiProbe/java/io/finstock/pilot/JournalScreenTest.kt#L2426)
- [LedgerTest.correctingLegacyLoanPaymentReopensRowAndRejectsStaleTopUp](https://github.com/Murfag/finstock-android/blob/580fd8642e18b10880889ddbbdbf12a3757e5b2d/app/src/uiProbe/java/io/finstock/pilot/LedgerTest.kt#L480)
- [LedgerTest.splitInstalmentSeparatesChargesAndPreservesGapAfterLatePaymentAndRestore](https://github.com/Murfag/finstock-android/blob/580fd8642e18b10880889ddbbdbf12a3757e5b2d/app/src/uiProbe/java/io/finstock/pilot/LedgerTest.kt#L417)
- [TaxDbTest.movingBillAcrossYearsMatchesMonthlyProfitAndRejectsChangedPayments](https://github.com/Murfag/finstock-android/blob/580fd8642e18b10880889ddbbdbf12a3757e5b2d/app/src/uiProbe/java/io/finstock/pilot/TaxDbTest.kt#L16)
- [TaxDbTest.sameMonthRevisionsUseTheNetChangeAndExcludePersonalTaxes](https://github.com/Murfag/finstock-android/blob/580fd8642e18b10880889ddbbdbf12a3757e5b2d/app/src/uiProbe/java/io/finstock/pilot/TaxDbTest.kt#L57)
