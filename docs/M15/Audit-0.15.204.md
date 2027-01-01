# FinStock 0.15.204 · сверка с 0.15.203

[Предыдущая сверка](Audit-0.15.203.md) · [Исходная ревизия](https://github.com/Murfag/finstock-android/commit/57502d8e67a2ecb196430e909911173d6f1f09b7) · [Автоматические тесты](Verification-0.15.204.md) · [Запуск](https://github.com/Murfag/finstock-android/actions/runs/53120491540) · [Реестр задач](https://github.com/Murfag/finstock-android/blob/ecd637d41cfb3f1bcc920796c714898366c1f00d/docs/M15/TaskChecks.tsv)

## Сценарии

| Задачи и требования | Проверка | Ограничение |
|---|---|---|
| M03.00 · F11 | [Частичная оплата](../M03/README.md#частичное-погашение-кредита). Проверены платёж 29 февраля, доплата 2 марта, прежняя нехватка, изменение суммы из журнала, отмена, отказ при устаревших данных и повреждённых связях, перенос через Excel | Распределение по датам задаёт пользователь. Нужна сверка с условиями банка и отдельное подтверждение правил льготы |

## Контрольная книга и тесты

Сравнение [исходной книги](https://github.com/Murfag/finstock-android/blob/7457bd66ff2c8c30cbee4d5d398de004254e99a9/docs/M00/FinStock-M00-progress.xlsx) с [текущей](https://github.com/Murfag/finstock-android/blob/ecd637d41cfb3f1bcc920796c714898366c1f00d/docs/M00/FinStock-M00-progress.xlsx) показало изменения в одной строке задач и одной строке требований в столбцах F и G. Остальные 27 файлов внутри книги совпали полностью. Обновлена та же задача в реестре проверок, перечень 58 контрольных примеров сохранён.

Технически готовы **79 из 98 задач**. Среди [19 открытых](Readiness.md) у девяти готов код, шесть проверяются на месте, четыре требуют доработки после сверки банковских условий и налоговых правил.

Сопоставлены пары «класс и метод» из двух успешных протоколов. Сохранены все проверки предыдущей версии. Было 411 тестов, добавлено ещё три.

- [JournalScreenTest.loanScreenOffersOnlyRemainingPrincipalAndShowsDeadlineGap](https://github.com/Murfag/finstock-android/blob/57502d8e67a2ecb196430e909911173d6f1f09b7/app/src/uiProbe/java/io/finstock/pilot/JournalScreenTest.kt#L1436)
- [LedgerTest.correctingLegacyLoanPaymentReopensRowAndRejectsStaleTopUp](https://github.com/Murfag/finstock-android/blob/57502d8e67a2ecb196430e909911173d6f1f09b7/app/src/uiProbe/java/io/finstock/pilot/LedgerTest.kt#L480)
- [LedgerTest.splitInstalmentSeparatesChargesAndPreservesGapAfterLatePaymentAndRestore](https://github.com/Murfag/finstock-android/blob/57502d8e67a2ecb196430e909911173d6f1f09b7/app/src/uiProbe/java/io/finstock/pilot/LedgerTest.kt#L417)
