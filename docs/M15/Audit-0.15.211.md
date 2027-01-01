# FinStock 0.15.211 · сверка с 0.15.207

[Предыдущая сверка](Audit-0.15.207.md) · [Исходная ревизия](https://github.com/Murfag/finstock-android/commit/eb1313bd47b9763b0c1823c1e8dda06ab0307b79) · [Автоматические тесты](Verification-0.15.211.md) · [Запуск](https://github.com/Murfag/finstock-android/actions/runs/53130995373) · [Реестр задач](https://github.com/Murfag/finstock-android/blob/bc69165ccb6ba60692a9174de7fb5dee765d21c3/docs/M15/TaskChecks.tsv)

## Сценарии

| Задачи и требования | Проверка | Ограничение |
|---|---|---|
| M14.04 · D02 | [Рулоны из одной строки](Owner-checks.md#три-рулона-в-одной-строке). Сверка метража при равных весах, смена назначения, возврат к общему складу, повтор, Excel и восстановление. [Единая стоимость строки](Owner-checks.md#один-документ-на-два-склада) с выбывшим рулоном, архив, отклонение устаревшей оценки, сверка строк 2 и 20 | Физическое размещение подтверждает владелец. При вводе одних весов различить рулоны одинаковой массы нельзя |

## Контрольная книга и тесты

Сравнение [исходной книги](https://github.com/Murfag/finstock-android/blob/efc9ca5b2319eba5e3ae97a77c728ddbe89fbe83/docs/M00/FinStock-M00-progress.xlsx) с [текущей](https://github.com/Murfag/finstock-android/blob/bc69165ccb6ba60692a9174de7fb5dee765d21c3/docs/M00/FinStock-M00-progress.xlsx) показало изменения в одной строке задач и одной строке требований в столбцах F и G. Остальные 27 файлов внутри книги совпали полностью. Обновлена та же задача в реестре проверок, перечень 58 контрольных примеров сохранён.

Технически готовы **79 из 98 задач**. Среди [19 открытых](Readiness.md) у девяти готов код, шесть проверяются на месте, четыре требуют доработки после сверки банковских условий и налоговых правил.

Сопоставлены пары «класс и метод» из двух успешных протоколов. Сохранены все проверки предыдущей версии. Было 422 теста, добавлено ещё четыре.

- [MigrationDbTest.archiveOrdersRollTenAfterNineAndNeverMixesLinesTwoAndTwenty](https://github.com/Murfag/finstock-android/blob/eb1313bd47b9763b0c1823c1e8dda06ab0307b79/app/src/uiProbe/java/io/finstock/pilot/MigrationDbTest.kt#L62)
- [MigrationDbTest.mixedRollWarehousesKeepSourceOrderCountsAndBackup](https://github.com/Murfag/finstock-android/blob/eb1313bd47b9763b0c1823c1e8dda06ab0307b79/app/src/uiProbe/java/io/finstock/pilot/MigrationDbTest.kt#L87)
- [MigrationDbTest.oneOpeningDocumentForMixedSitesRepricesConsumedRollAndKeepsArchiveLinks](https://github.com/Murfag/finstock-android/blob/eb1313bd47b9763b0c1823c1e8dda06ab0307b79/app/src/uiProbe/java/io/finstock/pilot/MigrationDbTest.kt#L16)
- [MigrationDbTest.rollRoutingRejectsChangedOrderAndResetsToOneWarehouse](https://github.com/Murfag/finstock-android/blob/eb1313bd47b9763b0c1823c1e8dda06ab0307b79/app/src/uiProbe/java/io/finstock/pilot/MigrationDbTest.kt#L141)
