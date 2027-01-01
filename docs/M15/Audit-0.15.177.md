# FinStock 0.15.177 · сверка с 0.15.173

[Предыдущая сверка](Audit-0.15.173.md) · [Исходная ревизия](https://github.com/Murfag/finstock-android/commit/75d308c5cff47d14a73cabe31835bcf95cc5e8d7) · [Автоматические тесты](Verification-0.15.177.md) · [Запуск](https://github.com/Murfag/finstock-android/actions/runs/53072033897) · [Реестр задач](https://github.com/Murfag/finstock-android/blob/c0e13b7aab462487b843333043edc6d219608e81/docs/M15/TaskChecks.tsv)

## Сценарии

| Задачи и требования | Проверка | Ограничение |
|---|---|---|
| M14.01 и M13.00 · D02, D03 | [Ведомость блокнота](../M14/README.md#история-выпуска-в-excel). Один расход 2,75 кг дал 12 изделий по 25 см и 8 по 30 см. В декабре учтены 20 изделий и 5,4 м. В январе два одинаковых веса с неизвестным выпуском вынесены отдельно | Книга содержит проверяемый архив. Реальные остатки нужно сверять по независимой ведомости |
| M12.03 · C05, R01 | [Сверка выручки](../M12/README.md#сверка-выручки-с-оплатами-покупателей). При поступлении 750 ₽, сумме вне выручки 50 ₽ и прежней оплате 200 ₽ выручка 900 ₽. Проверено возвращение к периоду из расшифровки | Используются действующие связи платежей и сделок. Даты назначения долей не ведутся отдельно |
| M13.01 и M13.03 · D03 | [Отчёт одного покупателя](../M13/README.md#отдельная-сверка-выручки). Проверены запись и повторное чтение XLSX, скрытие посторонних сумм, смена клиента и повторное согласие на сохранение | Есть учебная пара [revenue.xlsx и revenue.pdf](../M13/README.md#учебные-файлы-выручки) для проверки содержания и печати. Нужна [сверка новой формы](Owner-checks.md#выгрузка-выручки-одного-клиента) в редакторе и на устройстве владельца |

## Сбой и исправление

В запусках [0.15.174](https://github.com/Murfag/finstock-android/actions/runs/53068180364/job/164329185637) и [0.15.175](https://github.com/Murfag/finstock-android/actions/runs/53068727168/job/164330961507) JUnit отклонил класс MigrationDbTest. Функция проверки ведомости возвращала строку с результатом сравнения. В 0.15.176 тест проверяет текст результата и завершается без возвращаемого значения. Неполные прогоны не учитываются как успешные.

## Контрольная книга и тесты

Сравнение [исходной книги](https://github.com/Murfag/finstock-android/blob/8daceba36cdcecfea49da00cef1deceb80fbbded/docs/M00/FinStock-M00-progress.xlsx) с [текущей](https://github.com/Murfag/finstock-android/blob/c0e13b7aab462487b843333043edc6d219608e81/docs/M00/FinStock-M00-progress.xlsx) показало изменения в пяти строках задач и четырёх строках требований в столбцах F и G. Остальные 27 файлов внутри книги совпали полностью. Обновлены те же пять задач в реестре проверок, перечень 58 контрольных примеров сохранён.

Технически готовы **79 из 98 задач**. Среди [19 открытых](Readiness.md) у девяти готов код, шесть проверяются на месте, четыре требуют доработки после сверки банковских условий и налоговых правил.

Сопоставлены пары «класс и метод» из двух успешных протоколов. Все 355 тестов предыдущей версии сохранились. Добавлены семь.

- [JournalScreenTest.compareRevenueAndReceiptsReturnsToTheSameMonthAfterDetail](https://github.com/Murfag/finstock-android/blob/75d308c5cff47d14a73cabe31835bcf95cc5e8d7/app/src/uiProbe/java/io/finstock/pilot/JournalScreenTest.kt#L2556)
- [JournalScreenTest.revenueExportReturnsWithPeriodAndRequiresNewConsent](https://github.com/Murfag/finstock-android/blob/75d308c5cff47d14a73cabe31835bcf95cc5e8d7/app/src/uiProbe/java/io/finstock/pilot/JournalScreenTest.kt#L2592)
- [MigrationDbTest.correctedNotebookRunsUseOnlyApprovedAmountsAndNoFreeText](https://github.com/Murfag/finstock-android/blob/75d308c5cff47d14a73cabe31835bcf95cc5e8d7/app/src/uiProbe/java/io/finstock/pilot/MigrationDbTest.kt#L1842)
- [MigrationDbTest.trialWorkbookSplitsYearsAndCountsOneInputForTwoSizes](https://github.com/Murfag/finstock-android/blob/75d308c5cff47d14a73cabe31835bcf95cc5e8d7/app/src/uiProbe/java/io/finstock/pilot/MigrationDbTest.kt#L1819)
- [ReportDbTest.revenueCheckSplitsAReceiptAcrossMonthsClientsAndFreight](https://github.com/Murfag/finstock-android/blob/75d308c5cff47d14a73cabe31835bcf95cc5e8d7/app/src/uiProbe/java/io/finstock/pilot/ReportDbTest.kt#L1190)
- [ReportDbTest.revenueWorkbookKeepsSharesTiedToDealsAndHidesUnrelatedAmounts](https://github.com/Murfag/finstock-android/blob/75d308c5cff47d14a73cabe31835bcf95cc5e8d7/app/src/uiProbe/java/io/finstock/pilot/ReportDbTest.kt#L1239)
- [ReportDbTest.separateCustomerRevenueSampleMatchesSourcePayments](https://github.com/Murfag/finstock-android/blob/75d308c5cff47d14a73cabe31835bcf95cc5e8d7/app/src/uiProbe/java/io/finstock/pilot/ReportDbTest.kt#L1283)
