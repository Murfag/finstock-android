# FinStock 0.15.223 · сверка с 0.15.222

[Предыдущая сверка](Audit-0.15.222.md) · [Исходная ревизия](https://github.com/Murfag/finstock-android/commit/55966d557608cdf78d74ab4484146121ccafcc4b) · [Автоматические тесты](Verification-0.15.223.md) · [Запуск](https://github.com/Murfag/finstock-android/actions/runs/53172770512) · [Реестр задач](https://github.com/Murfag/finstock-android/blob/da26a59c1f7d412c101612a89ca2b47198db6f54/docs/M15/TaskChecks.tsv)

## Сценарии

| Задачи и требования | Проверка | Ограничение |
|---|---|---|
| M05.01 · S05 | [Перемещение остатка](../M05/README.md#перемещение-между-складами). Проверены маршрут в интерфейсе, идентификатор, продажа с нового места и откат группы при изменившемся остатке | Выбранный экземпляр переносится целиком |
| M06.04 · Z04 | [Оценка по складам](Owner-checks.md#перемещение-двух-одинаковых-рулонов). Проверены стоимость входа и выхода, сумма по двум складам, отчёт по одному складу и последующий расход | В сравнении используются три метода, физический экземпляр один и тот же |
| M14.04 · D02 | [Архив на дату](../M14/README.md#перемещение-после-переноса-блокнота). Проверены уточнение стоимости, повтор исходного файла, чтение книги и отказ при искажении перемещения | Нужно сопоставить с фактическими остатками |

## Контрольная книга и тесты

Сравнение [исходной книги](https://github.com/Murfag/finstock-android/blob/06e75c804ab94c5da968e9acf9dafd91f859be4f/docs/M00/FinStock-M00-progress.xlsx) с [текущей](https://github.com/Murfag/finstock-android/blob/da26a59c1f7d412c101612a89ca2b47198db6f54/docs/M00/FinStock-M00-progress.xlsx) показало изменения в трёх строках задач и трёх строках требований в столбцах F и G. Остальные 27 файлов внутри книги совпали полностью. Обновлены те же три задачи в реестре проверок, перечень 58 контрольных примеров сохранён.

Технически готовы **79 из 98 задач**. Среди [19 открытых](Readiness.md) у девяти готов код, шесть проверяются на месте, четыре требуют доработки после сверки банковских условий и налоговых правил.

Сопоставлены пары «класс и метод» из двух успешных протоколов. Сохранены все проверки предыдущей версии. Было 460 тестов, добавлено ещё пять.

- [JournalScreenTest.moveSelectedRollOnScreenAndReadItsRoute](https://github.com/Murfag/finstock-android/blob/55966d557608cdf78d74ab4484146121ccafcc4b/app/src/uiProbe/java/io/finstock/pilot/JournalScreenTest.kt#L799)
- [MigrationDbTest.relocatedNotebookRollKeepsOpeningGroupAndRejectsBrokenRouteInExcel](https://github.com/Murfag/finstock-android/blob/55966d557608cdf78d74ab4484146121ccafcc4b/app/src/uiProbe/java/io/finstock/pilot/MigrationDbTest.kt#L111)
- [ReportDbTest.transferCarriesTheChosenValuationAcrossSitesWithoutCreatingGlobalTurnover](https://github.com/Murfag/finstock-android/blob/55966d557608cdf78d74ab4484146121ccafcc4b/app/src/uiProbe/java/io/finstock/pilot/ReportDbTest.kt#L1004)
- [StockDbTest.moveRemainderKeepsItsIdHistoryAndBlocksAnOldIssueDraft](https://github.com/Murfag/finstock-android/blob/55966d557608cdf78d74ab4484146121ccafcc4b/app/src/uiProbe/java/io/finstock/pilot/StockDbTest.kt#L16)
- [StockDbTest.staleMultiItemMoveRollsBackEvenWhenFirstUnitWasStillAvailable](https://github.com/Murfag/finstock-android/blob/55966d557608cdf78d74ab4484146121ccafcc4b/app/src/uiProbe/java/io/finstock/pilot/StockDbTest.kt#L62)
