# FinStock 0.15.206 · сверка с 0.15.205

[Предыдущая сверка](Audit-0.15.205.md) · [Исходная ревизия](https://github.com/Murfag/finstock-android/commit/8790377d9c000848aea654163ae6b71d62b37dbf) · [Автоматические тесты](Verification-0.15.206.md) · [Запуск](https://github.com/Murfag/finstock-android/actions/runs/53124471098) · [Реестр задач](https://github.com/Murfag/finstock-android/blob/4170620310d6c6c8e77b17c03469975392a28c95/docs/M15/TaskChecks.tsv)

## Сценарии

| Задачи и требования | Проверка | Ограничение |
|---|---|---|
| M11.05 · N02 | [Проверка перед списанием](../M11/README.md#похожие-расходы-перед-оплатой). Расход из журнала гасит два начисления. Сверены отказ при изменении связей и оплат, явное подтверждение отдельного платежа и перенос через Excel | Сверка по счёту, дате и сумме. Фактическое назначение проверяет пользователь |

## Контрольная книга и тесты

Сравнение [исходной книги](https://github.com/Murfag/finstock-android/blob/fea2e9d1eb60eab7b325b73bad6bffe12186e039/docs/M00/FinStock-M00-progress.xlsx) с [текущей](https://github.com/Murfag/finstock-android/blob/4170620310d6c6c8e77b17c03469975392a28c95/docs/M00/FinStock-M00-progress.xlsx) показало изменения в одной строке задач и одной строке требований в столбцах F и G. Остальные 27 файлов внутри книги совпали полностью. Обновлена та же задача в реестре проверок, перечень 58 контрольных примеров сохранён.

Технически готовы **79 из 98 задач**. Среди [19 открытых](Readiness.md) у девяти готов код, шесть проверяются на месте, четыре требуют доработки после сверки банковских условий и налоговых правил.

Сопоставлены пары «класс и метод» из двух успешных протоколов. Сохранены все проверки предыдущей версии. Было 417 тестов, добавлено ещё три.

- [JournalScreenTest.taxPaymentScreenCanReuseAnExpenseAndRevokesSeparateConsentOnEdit](https://github.com/Murfag/finstock-android/blob/8790377d9c000848aea654163ae6b71d62b37dbf/app/src/uiProbe/java/io/finstock/pilot/JournalScreenTest.kt#L2426)
- [TaxDbTest.journalExpensePaysTwoTaxesOnceAndSurvivesRestore](https://github.com/Murfag/finstock-android/blob/8790377d9c000848aea654163ae6b71d62b37dbf/app/src/uiProbe/java/io/finstock/pilot/TaxDbTest.kt#L16)
- [TaxDbTest.separateTaxDebitRequiresUnchangedRowsAndAllocation](https://github.com/Murfag/finstock-android/blob/8790377d9c000848aea654163ae6b71d62b37dbf/app/src/uiProbe/java/io/finstock/pilot/TaxDbTest.kt#L60)
