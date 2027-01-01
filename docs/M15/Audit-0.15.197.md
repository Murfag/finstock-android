# FinStock 0.15.197 · сверка с 0.15.195

[Предыдущая сверка](Audit-0.15.195.md) · [Исходная ревизия](https://github.com/Murfag/finstock-android/commit/0eba5c3169367acbcba217833bd25c6e728329bc) · [Автоматические тесты](Verification-0.15.197.md) · [Запуск](https://github.com/Murfag/finstock-android/actions/runs/53105696472) · [Реестр задач](https://github.com/Murfag/finstock-android/blob/be5db9e917c3d4d811620922b5759a091cb9e7f6/docs/M15/TaskChecks.tsv)

## Сценарии

| Задачи и требования | Проверка | Ограничение |
|---|---|---|
| M03.02 · F10 | [Сверка после окончания срока](../M03/README.md#сверка-после-окончания-срока). Переключение между двумя датами проверено на форме. Для вкладов и накопительных счетов проверены зачисление на другой счёт, капитализация, фактическая дата, расхождение и отмена | Необходима проверка по выписке и договору владельца |
| M13.01 · D03 | [Цена за мг](../M13/README.md#сверка-цены-за-миллиграмм). Проверены сохранение реальной точности числовой ячейки, отказ при подмене значения и прежние ограничения полной книги. После расхода одного из двух одинаковых рулонов в отчёте проверяются код каждого, количество, метраж, цена и её единица | Требуются сверка новой ведомости в редакторе владельца и согласование печати |

## Контрольная книга и тесты

Сравнение [исходной книги](https://github.com/Murfag/finstock-android/blob/edc7096670367e6c81267ae33ff3f85a1c9504fd/docs/M00/FinStock-M00-progress.xlsx) с [текущей](https://github.com/Murfag/finstock-android/blob/be5db9e917c3d4d811620922b5759a091cb9e7f6/docs/M00/FinStock-M00-progress.xlsx) показало изменения в двух строках задач и двух строках требований в столбцах F и G. Остальные 27 файлов внутри книги совпали полностью. Обновлены те же две задачи в реестре проверок, перечень 58 контрольных примеров сохранён.

Технически готовы **79 из 98 задач**. Среди [19 открытых](Readiness.md) у девяти готов код, шесть проверяются на месте, четыре требуют доработки после сверки банковских условий и налоговых правил.

Сопоставлены пары «класс и метод» из двух успешных протоколов. Все 393 теста предыдущей версии сохранились. Добавлены пять.

- [JournalScreenTest.depositStatementSwitchesBetweenMaturityAndLateCreditWithoutReposting](https://github.com/Murfag/finstock-android/blob/0eba5c3169367acbcba217833bd25c6e728329bc/app/src/uiProbe/java/io/finstock/pilot/JournalScreenTest.kt#L2716)
- [LedgerTest.capitalisedLatePaymentNeverAddsFurtherDaysOrDoubleCountsTheBalance](https://github.com/Murfag/finstock-android/blob/0eba5c3169367acbcba217833bd25c6e728329bc/app/src/uiProbe/java/io/finstock/pilot/LedgerTest.kt#L1246)
- [LedgerTest.depositCutoffSeparatesLatePaymentFromUnconfirmedAndFuturePeriods](https://github.com/Murfag/finstock-android/blob/0eba5c3169367acbcba217833bd25c6e728329bc/app/src/uiProbe/java/io/finstock/pilot/LedgerTest.kt#L1219)
- [ReportDbTest.physicalStockSampleMatchesPriceUnitsAndIndependentCost](https://github.com/Murfag/finstock-android/blob/0eba5c3169367acbcba217833bd25c6e728329bc/app/src/uiProbe/java/io/finstock/pilot/ReportDbTest.kt#L1425)
- [TransferDbTest.reportExponentsStayExactAndNeverConvertBackupIdentifiers](https://github.com/Murfag/finstock-android/blob/0eba5c3169367acbcba217833bd25c6e728329bc/app/src/uiProbe/java/io/finstock/pilot/TransferDbTest.kt#L618)
