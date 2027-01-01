# FinStock 0.15.199 · сверка с 0.15.197

[Предыдущая сверка](Audit-0.15.197.md) · [Исходная ревизия](https://github.com/Murfag/finstock-android/commit/c379381b4b7a61367b82cbbe7ff2bf670dc6ded3) · [Автоматические тесты](Verification-0.15.199.md) · [Запуск](https://github.com/Murfag/finstock-android/actions/runs/53109357465) · [Реестр задач](https://github.com/Murfag/finstock-android/blob/e87a8fe43ae69af553fc6110cc26727ea6834360/docs/M15/TaskChecks.tsv)

## Сценарии

| Задачи и требования | Проверка | Ограничение |
|---|---|---|
| M11.04 · N04 | [Недоступные операции](../M11/README.md#проверка-недоступных-операций). Отмена, перенос за границу месяца, сохранение предыдущего решения и доли оплаты при восстановлении. В форме проверено удаление из черновика и возврат строки | Требуется отдельная проверка по контрольному примеру бухгалтера |
| M13.05 · D04 | [Остановка очереди](../M13/README.md#несколько-недель-после-отказа-gmail). Изолирован выбор недель того же расписания. На эмуляторе отдельно проверяется отказ 401, повторное разрешение одной недели и 403 на локальном обработчике | Доставка через реальный аккаунт Gmail остаётся открытой |

## Контрольная книга и тесты

Сравнение [исходной книги](https://github.com/Murfag/finstock-android/blob/be5db9e917c3d4d811620922b5759a091cb9e7f6/docs/M00/FinStock-M00-progress.xlsx) с [текущей](https://github.com/Murfag/finstock-android/blob/e87a8fe43ae69af553fc6110cc26727ea6834360/docs/M00/FinStock-M00-progress.xlsx) показало изменения в двух строках задач и двух строках требований в столбцах F и G. Остальные 27 файлов внутри книги совпали полностью. Обновлены те же две задачи в реестре проверок, перечень 58 контрольных примеров сохранён.

Технически готовы **79 из 98 задач**. Среди [19 открытых](Readiness.md) у девяти готов код, шесть проверяются на месте, четыре требуют доработки после сверки банковских условий и налоговых правил.

Сопоставлены пары «класс и метод» из двух успешных протоколов. Все 398 тестов предыдущей версии сохранились. Добавлены три.

- [JournalScreenTest.cancelledExpenseCanBeReviewedRemovedAndRestoredInsideTaxDraft](https://github.com/Murfag/finstock-android/blob/c379381b4b7a61367b82cbbe7ff2bf670dc6ded3/app/src/uiProbe/java/io/finstock/pilot/JournalScreenTest.kt#L2742)
- [MailTest.accessRejectionPausesOnlyUnsentWeeksOfTheSameSchedule](https://github.com/Murfag/finstock-android/blob/c379381b4b7a61367b82cbbe7ff2bf670dc6ded3/app/src/test/java/io/finstock/pilot/MailTest.kt#L54)
- [TaxDbTest.unavailableTaxSourcesKeepOriginalDetailsAndPaymentsAcrossRestore](https://github.com/Murfag/finstock-android/blob/c379381b4b7a61367b82cbbe7ff2bf670dc6ded3/app/src/uiProbe/java/io/finstock/pilot/TaxDbTest.kt#L581)
