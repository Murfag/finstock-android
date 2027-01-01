# FinStock 0.15.222 · сверка с 0.15.221

[Предыдущая сверка](Audit-0.15.221.md) · [Исходная ревизия](https://github.com/Murfag/finstock-android/commit/1903e6b40b2e89f7cf517fc783bb4c81f6fbeb2d) · [Автоматические тесты](Verification-0.15.222.md) · [Запуск](https://github.com/Murfag/finstock-android/actions/runs/53167424294) · [Реестр задач](https://github.com/Murfag/finstock-android/blob/06e75c804ab94c5da968e9acf9dafd91f859be4f/docs/M15/TaskChecks.tsv)

## Сценарии

| Задачи и требования | Проверка | Ограничение |
|---|---|---|
| M14.04 · D02 | [Поступления из блокнота](../M14/README.md#остатки-строки-по-складам-на-дату). Два одинаковых рулона на разных складах, расход, отмена, оценка по документу, повтор и восстановление через книгу | Сверку с фактическим наличием выполняет владелец |
| M14.04 · D02 | [Даты в архиве](Owner-checks.md#сверка-строки-после-частичного-расхода). Проверены скрытие устаревшей суммы, просмотр без записи, учёт пакетов поштучно, пропуски стоимости и сумма сверх диапазона одного платежа | Оценка применяется с последними уточнениями |

## Контрольная книга и тесты

Сравнение [исходной книги](https://github.com/Murfag/finstock-android/blob/4752a2468c2237321dbf92024262ec38ad7c2294/docs/M00/FinStock-M00-progress.xlsx) с [текущей](https://github.com/Murfag/finstock-android/blob/06e75c804ab94c5da968e9acf9dafd91f859be4f/docs/M00/FinStock-M00-progress.xlsx) показало изменения в одной строке задач и одной строке требований в столбцах F и G. Остальные 27 файлов внутри книги совпали полностью. Обновлена та же задача в реестре проверок, перечень 58 контрольных примеров сохранён.

Технически готовы **79 из 98 задач**. Среди [19 открытых](Readiness.md) у девяти готов код, шесть проверяются на месте, четыре требуют доработки после сверки банковских условий и налоговых правил.

Сопоставлены пары «класс и метод» из двух успешных протоколов. Сохранены все проверки предыдущей версии. Было 456 тестов, добавлено ещё четыре.

- [JournalScreenTest.archiveReceiptShowsCostAndExcludesIssuesAfterSelectedDate](https://github.com/Murfag/finstock-android/blob/1903e6b40b2e89f7cf517fc783bb4c81f6fbeb2d/app/src/uiProbe/java/io/finstock/pilot/JournalScreenTest.kt#L2085)
- [MigrationDbTest.notebookBagBalanceKeepsUnitsAndDoesNotInferCostFromSalePrice](https://github.com/Murfag/finstock-android/blob/1903e6b40b2e89f7cf517fc783bb4c81f6fbeb2d/app/src/uiProbe/java/io/finstock/pilot/MigrationDbTest.kt#L170)
- [MigrationDbTest.notebookCutoffReconcilesAcrossSitesAfterRepricingReversalAndReplay](https://github.com/Murfag/finstock-android/blob/1903e6b40b2e89f7cf517fc783bb4c81f6fbeb2d/app/src/uiProbe/java/io/finstock/pilot/MigrationDbTest.kt#L111)
- [MigrationDbTest.notebookTotalsKeepUnknownRemaindersSeparateAndExceedLongSafely](https://github.com/Murfag/finstock-android/blob/1903e6b40b2e89f7cf517fc783bb4c81f6fbeb2d/app/src/uiProbe/java/io/finstock/pilot/MigrationDbTest.kt#L190)
