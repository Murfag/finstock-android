# FinStock 0.15.196 · сверка с 0.15.195

[Предыдущая сверка](Audit-0.15.195.md) · [Исходная ревизия](https://github.com/Murfag/finstock-android/commit/393493c8012b5c2a195f10d6ba5ad1448241bd8f) · [Автоматические тесты](Verification-0.15.196.md) · [Запуск](https://github.com/Murfag/finstock-android/actions/runs/53105115052) · [Реестр задач](https://github.com/Murfag/finstock-android/blob/98daefa738dd93c2c8a4c935310ac090eeb36def/docs/M15/TaskChecks.tsv)

## Сценарии

| Задачи и требования | Проверка | Ограничение |
|---|---|---|
| M13.01 · D03 | [Цена за мг](../M13/README.md#сверка-цены-за-миллиграмм). Проверены сохранение реальной точности числовой ячейки, отказ при подмене значения и прежние ограничения полной книги. После расхода одного из двух одинаковых рулонов в отчёте проверяются код каждого, количество, метраж, цена и её единица | Требуются сверка новой ведомости в редакторе владельца и согласование печати |

## Контрольная книга и тесты

Сравнение [исходной книги](https://github.com/Murfag/finstock-android/blob/edc7096670367e6c81267ae33ff3f85a1c9504fd/docs/M00/FinStock-M00-progress.xlsx) с [текущей](https://github.com/Murfag/finstock-android/blob/98daefa738dd93c2c8a4c935310ac090eeb36def/docs/M00/FinStock-M00-progress.xlsx) показало изменения в одной строке задач и одной строке требований в столбцах F и G. Остальные 27 файлов внутри книги совпали полностью. Обновлена та же задача в реестре проверок, перечень 58 контрольных примеров сохранён.

Технически готовы **79 из 98 задач**. Среди [19 открытых](Readiness.md) у девяти готов код, шесть проверяются на месте, четыре требуют доработки после сверки банковских условий и налоговых правил.

Сопоставлены пары «класс и метод» из двух успешных протоколов. Все 393 теста предыдущей версии сохранились. Добавлены два.

- [ReportDbTest.physicalStockSampleMatchesPriceUnitsAndIndependentCost](https://github.com/Murfag/finstock-android/blob/393493c8012b5c2a195f10d6ba5ad1448241bd8f/app/src/uiProbe/java/io/finstock/pilot/ReportDbTest.kt#L1425)
- [TransferDbTest.reportExponentsStayExactAndNeverConvertBackupIdentifiers](https://github.com/Murfag/finstock-android/blob/393493c8012b5c2a195f10d6ba5ad1448241bd8f/app/src/uiProbe/java/io/finstock/pilot/TransferDbTest.kt#L618)
