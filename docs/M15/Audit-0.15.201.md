# FinStock 0.15.201 · сверка с 0.15.199

[Предыдущая сверка](Audit-0.15.199.md) · [Исходная ревизия](https://github.com/Murfag/finstock-android/commit/0b7f712b93a8c230d291513b44723526d30b7db1) · [Автоматические тесты](Verification-0.15.201.md) · [Запуск](https://github.com/Murfag/finstock-android/actions/runs/53112907698) · [Реестр задач](https://github.com/Murfag/finstock-android/blob/b3852048e102f383c06daaaea7758104fbeb8008/docs/M15/TaskChecks.tsv)

## Сценарии

| Задачи и требования | Проверка | Ограничение |
|---|---|---|
| M13.04 · D04 | [Проверка файла для возврата](../M13/README.md#копия-для-возврата-перед-заменой). Проверены потеря доступа, повторная выгрузка тех же данных с тем же ключом, изменение расписания и журнала, восстановление на чистой установке | Требуется испытание на выбранном устройстве с каталогом владельца |
| M14.04 · D02 | [Повторы среди начальных остатков](../M14/README.md#одинаковый-состав-в-блокноте). Веса и длины сопоставляются парами с учётом количества. Проверены разные цены, разные длины, отдельные партии пакетов, исключение одной строки и смена ведомости | Нужна независимая сверка фактического наличия |

## Контрольная книга и тесты

Сравнение [исходной книги](https://github.com/Murfag/finstock-android/blob/e87a8fe43ae69af553fc6110cc26727ea6834360/docs/M00/FinStock-M00-progress.xlsx) с [текущей](https://github.com/Murfag/finstock-android/blob/b3852048e102f383c06daaaea7758104fbeb8008/docs/M00/FinStock-M00-progress.xlsx) показало изменения в двух строках задач и двух строках требований в столбцах F и G. Остальные 27 файлов внутри книги совпали полностью. Обновлены те же две задачи в реестре проверок, перечень 58 контрольных примеров сохранён.

Технически готовы **79 из 98 задач**. Среди [19 открытых](Readiness.md) у девяти готов код, шесть проверяются на месте, четыре требуют доработки после сверки банковских условий и налоговых правил.

Сопоставлены пары «класс и метод» из двух успешных протоколов. Сохранены все проверки предыдущей версии. Был 401 тест, добавлено ещё пять.

- [MigrationDbTest.matchingBagLotsKeepBothPricesAndSeparatePhysicalQuantities](https://github.com/Murfag/finstock-android/blob/0b7f712b93a8c230d291513b44723526d30b7db1/app/src/uiProbe/java/io/finstock/pilot/MigrationDbTest.kt#L2216)
- [MigrationDbTest.notebookRepeatWarningNeverRemovesRollsWithoutAnExplicitExclusion](https://github.com/Murfag/finstock-android/blob/0b7f712b93a8c230d291513b44723526d30b7db1/app/src/uiProbe/java/io/finstock/pilot/MigrationDbTest.kt#L2187)
- [MigrationDbTest.repeatWarningUsesEveryRollAndKeepsMeasuredLengthPairedWithWeight](https://github.com/Murfag/finstock-android/blob/0b7f712b93a8c230d291513b44723526d30b7db1/app/src/uiProbe/java/io/finstock/pilot/MigrationDbTest.kt#L2170)
- [TransferDbTest.replacementRequiresTheSameReadableSafetyCopyAndRechecksTheSchedule](https://github.com/Murfag/finstock-android/blob/0b7f712b93a8c230d291513b44723526d30b7db1/app/src/uiProbe/java/io/finstock/pilot/TransferDbTest.kt#L632)
- [TransferDbTest.verifiedSafetyCopyDoesNotAllowReplacingALaterJournalRevision](https://github.com/Murfag/finstock-android/blob/0b7f712b93a8c230d291513b44723526d30b7db1/app/src/uiProbe/java/io/finstock/pilot/TransferDbTest.kt#L676)
