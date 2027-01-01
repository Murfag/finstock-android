# FinStock 0.15.207 · сверка с 0.15.205

[Предыдущая сверка](Audit-0.15.205.md) · [Исходная ревизия](https://github.com/Murfag/finstock-android/commit/d59f322b0142344051356a38780bae6b8f0f6001) · [Автоматические тесты](Verification-0.15.207.md) · [Запуск](https://github.com/Murfag/finstock-android/actions/runs/53125086471) · [Реестр задач](https://github.com/Murfag/finstock-android/blob/efc9ca5b2319eba5e3ae97a77c728ddbe89fbe83/docs/M15/TaskChecks.tsv)

## Сценарии

| Задачи и требования | Проверка | Ограничение |
|---|---|---|
| M11.05 · N02 | [Проверка перед списанием](../M11/README.md#похожие-расходы-перед-оплатой). Расход из журнала гасит два начисления. Сверены отказ при изменении связей и оплат, явное подтверждение отдельного платежа и перенос через Excel | Сверка по счёту, дате и сумме. Фактическое назначение проверяет пользователь |
| M14.04 · D02 | [Несколько мест хранения](../M14/README.md#несколько-складов-в-одном-блокноте). Проверены раздельное размещение, архивный склад, ручной подсчёт, повторная проверка файла Excel и возврат исходного профиля | Для приёмки нужны фактические остатки. В одну строку включают товар одного склада |

## Контрольная книга и тесты

Сравнение [исходной книги](https://github.com/Murfag/finstock-android/blob/fea2e9d1eb60eab7b325b73bad6bffe12186e039/docs/M00/FinStock-M00-progress.xlsx) с [текущей](https://github.com/Murfag/finstock-android/blob/efc9ca5b2319eba5e3ae97a77c728ddbe89fbe83/docs/M00/FinStock-M00-progress.xlsx) показало изменения в двух строках задач и двух строках требований в столбцах F и G. Остальные 27 файлов внутри книги совпали полностью. Обновлены те же две задачи в реестре проверок, перечень 58 контрольных примеров сохранён.

Технически готовы **79 из 98 задач**. Среди [19 открытых](Readiness.md) у девяти готов код, шесть проверяются на месте, четыре требуют доработки после сверки банковских условий и налоговых правил.

Сопоставлены пары «класс и метод» из двух успешных протоколов. Сохранены все проверки предыдущей версии. Было 417 тестов, добавлено ещё пять.

- [JournalScreenTest.taxPaymentScreenCanReuseAnExpenseAndRevokesSeparateConsentOnEdit](https://github.com/Murfag/finstock-android/blob/d59f322b0142344051356a38780bae6b8f0f6001/app/src/uiProbe/java/io/finstock/pilot/JournalScreenTest.kt#L2426)
- [MigrationDbTest.excludedStockDoesNotCreateWarehousesAndArchivedDestinationRequiresCorrection](https://github.com/Murfag/finstock-android/blob/d59f322b0142344051356a38780bae6b8f0f6001/app/src/uiProbe/java/io/finstock/pilot/MigrationDbTest.kt#L69)
- [MigrationDbTest.oneNotebookRoutesEachLineToItsWarehouseAndRechecksOnlyMovedCounts](https://github.com/Murfag/finstock-android/blob/d59f322b0142344051356a38780bae6b8f0f6001/app/src/uiProbe/java/io/finstock/pilot/MigrationDbTest.kt#L16)
- [TaxDbTest.journalExpensePaysTwoTaxesOnceAndSurvivesRestore](https://github.com/Murfag/finstock-android/blob/d59f322b0142344051356a38780bae6b8f0f6001/app/src/uiProbe/java/io/finstock/pilot/TaxDbTest.kt#L16)
- [TaxDbTest.separateTaxDebitRequiresUnchangedRowsAndAllocation](https://github.com/Murfag/finstock-android/blob/d59f322b0142344051356a38780bae6b8f0f6001/app/src/uiProbe/java/io/finstock/pilot/TaxDbTest.kt#L60)
