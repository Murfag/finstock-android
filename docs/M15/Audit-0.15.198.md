# FinStock 0.15.198 · сверка с 0.15.197

[Предыдущая сверка](Audit-0.15.197.md) · [Исходная ревизия](https://github.com/Murfag/finstock-android/commit/263a081fd7565918c14de1b57bd63bba5f77d2cb) · [Автоматические тесты](Verification-0.15.198.md) · [Запуск](https://github.com/Murfag/finstock-android/actions/runs/53108903717) · [Реестр задач](https://github.com/Murfag/finstock-android/blob/7890e9a7f9af08a3c820ce5e2dde8fce9494df6d/docs/M15/TaskChecks.tsv)

## Сценарии

| Задачи и требования | Проверка | Ограничение |
|---|---|---|
| M11.04 · N04 | [Недоступные операции](../M11/README.md#проверка-недоступных-операций). Отмена, перенос за границу месяца, сохранение предыдущего решения и доли оплаты при восстановлении. В форме проверено удаление из черновика и возврат строки | Требуется отдельная проверка по контрольному примеру бухгалтера |

## Контрольная книга и тесты

Сравнение [исходной книги](https://github.com/Murfag/finstock-android/blob/be5db9e917c3d4d811620922b5759a091cb9e7f6/docs/M00/FinStock-M00-progress.xlsx) с [текущей](https://github.com/Murfag/finstock-android/blob/7890e9a7f9af08a3c820ce5e2dde8fce9494df6d/docs/M00/FinStock-M00-progress.xlsx) показало изменения в одной строке задач и одной строке требований в столбцах F и G. Остальные 27 файлов внутри книги совпали полностью. Обновлена та же задача в реестре проверок, перечень 58 контрольных примеров сохранён.

Технически готовы **79 из 98 задач**. Среди [19 открытых](Readiness.md) у девяти готов код, шесть проверяются на месте, четыре требуют доработки после сверки банковских условий и налоговых правил.

Сопоставлены пары «класс и метод» из двух успешных протоколов. Все 398 тестов предыдущей версии сохранились. Добавлены два.

- [JournalScreenTest.cancelledExpenseCanBeReviewedRemovedAndRestoredInsideTaxDraft](https://github.com/Murfag/finstock-android/blob/263a081fd7565918c14de1b57bd63bba5f77d2cb/app/src/uiProbe/java/io/finstock/pilot/JournalScreenTest.kt#L2742)
- [TaxDbTest.unavailableTaxSourcesKeepOriginalDetailsAndPaymentsAcrossRestore](https://github.com/Murfag/finstock-android/blob/263a081fd7565918c14de1b57bd63bba5f77d2cb/app/src/uiProbe/java/io/finstock/pilot/TaxDbTest.kt#L581)
