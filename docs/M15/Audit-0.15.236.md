# FinStock 0.15.236 · сверка с 0.15.235

[Предыдущая сверка](Audit-0.15.235.md) · [Исходная ревизия](https://github.com/Murfag/finstock-android/commit/e4d849ae5d5c5e6c898519f0e77df1898bf93755) · [Автоматические тесты](Verification-0.15.236.md) · [Запуск](https://github.com/Murfag/finstock-android/actions/runs/53237898044) · [Реестр задач](https://github.com/Murfag/finstock-android/blob/677e5811da05c5fd60aa25b10f189692bc078051/docs/M15/TaskChecks.tsv)

## Сценарии

| Задачи и требования | Проверка | Ограничение |
|---|---|---|
| M02.01 · F08 | [Стоимость начального остатка](../M02/README.md#пересчёт-начальной-стоимости-валюты) пересчитывается перед записью в одной транзакции. Изменение версии затронутого документа отменяет подтверждение, даже если суммы совпали. | Фактическую стоимость исходной валюты вводит владелец. |
| M02.04 · F06 и F08 | [Обмен, комиссия и расход в третьей валюте](Owner-checks.md#исправление-стоимости-валюты) сверены с балансами и проведёнными документами. | Метод средней стоимости по кошельку ждёт приёмки. |

## Проверка на учебных данных

Исправление начальной стоимости 100 USD с 8 300 до 8 500 ₽ меняет среднюю стоимость после второй покупки с 88 до 89 ₽ за доллар. В первом тесте меняются перевод, комиссия и расход в EUR. Номиналы и версии проведённых документов сохраняются. В дополнительных примерах проверены выбор неизвестной стоимости, округление при полном выбытии, отменённая операция и нехватка валюты.

В отдельном примере для ИП изменение начальной стоимости 100 USD с 8 300 до 8 600 ₽ пересчитывает комиссию в 1 USD с 83 до 86 ₽. В движениях Excel видны −4 300, +4 300 и −86 ₽. Результат по расходам равен −86 ₽. Проверены отчёт, повторное чтение Excel и полная выгрузка. Эти сценарии используют Room с Robolectric API 34. Ручную проверку формы на телефоне владельца ещё предстоит выполнить.

[Сквозной прогон](https://github.com/Murfag/finstock-android/actions/runs/53237898044/job/164866101506) завершил К01–К08 на Android 14 с переносом на Android 16, повторным открытием базы и сверкой Excel. Для [учебных файлов](https://github.com/Murfag/finstock-android/actions/runs/53237898044/artifacts/18440899968) проверены, в частности, 21 раздел и 57 строк остатков, 12 показателей по картам, валюты, пропуски и контрольные суммы. Сценарий исправления стоимости валюты с комиссией проверялся в тесте Room отдельно от этого архива.

## Контрольная книга и тесты

Сравнение [исходной книги](https://github.com/Murfag/finstock-android/blob/4d76b0c35b919b0f8fd9c0820d32a404afbb6f68/docs/M00/FinStock-M00-progress.xlsx) с [текущей](https://github.com/Murfag/finstock-android/blob/677e5811da05c5fd60aa25b10f189692bc078051/docs/M00/FinStock-M00-progress.xlsx) показало изменения в двух строках задач и двух строках требований в столбцах F и G. Остальные 27 файлов внутри книги совпали полностью. Обновлены те же две задачи в реестре проверок, перечень 58 контрольных примеров сохранён.

Технически готовы **79 из 98 задач**. Среди [19 открытых](Readiness.md) у девяти готов код, шесть проверяются на месте, четыре требуют доработки после сверки банковских условий и налоговых правил.

Сопоставлены пары «класс и метод» из двух успешных протоколов. Сохранены все проверки предыдущей версии. Было 514 тестов, добавлено ещё пять.

- [LedgerTest.openingBasisPreviewFollowsFeesAndSpendingAcrossWallets](https://github.com/Murfag/finstock-android/blob/e4d849ae5d5c5e6c898519f0e77df1898bf93755/app/src/uiProbe/java/io/finstock/pilot/LedgerTest.kt#L1911)
- [LedgerTest.openingRepricingSkipsCancelledOperationsAndNeverInventsCostForOverdraft](https://github.com/Murfag/finstock-android/blob/e4d849ae5d5c5e6c898519f0e77df1898bf93755/app/src/uiProbe/java/io/finstock/pilot/LedgerTest.kt#L1985)
- [LedgerTest.staleOpeningReviewRejectsSameAmountRevisionAndWalletChanges](https://github.com/Murfag/finstock-android/blob/e4d849ae5d5c5e6c898519f0e77df1898bf93755/app/src/uiProbe/java/io/finstock/pilot/LedgerTest.kt#L1938)
- [LedgerTest.unknownOpeningCostRemainsUnknownUntilApprovedAndStopsAtZero](https://github.com/Murfag/finstock-android/blob/e4d849ae5d5c5e6c898519f0e77df1898bf93755/app/src/uiProbe/java/io/finstock/pilot/LedgerTest.kt#L1960)
- [ReportDbTest.confirmedOpeningRepricingFlowsToReportAndWorkbookWithoutTransferIncome](https://github.com/Murfag/finstock-android/blob/e4d849ae5d5c5e6c898519f0e77df1898bf93755/app/src/uiProbe/java/io/finstock/pilot/ReportDbTest.kt#L1795)
