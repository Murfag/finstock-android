# FinStock 0.15.218 · сверка с 0.15.217

[Предыдущая сверка](Audit-0.15.217.md) · [Исходная ревизия](https://github.com/Murfag/finstock-android/commit/ba3079dcb5d01646dda429058e2d162db9fd823b) · [Автоматические тесты](Verification-0.15.218.md) · [Запуск](https://github.com/Murfag/finstock-android/actions/runs/53147948568) · [Реестр задач](https://github.com/Murfag/finstock-android/blob/82f931cf6cba8e4ceaad8dae1f591d8ecc193358/docs/M15/TaskChecks.tsv)

## Сценарии

| Задачи и требования | Проверка | Ограничение |
|---|---|---|
| M10.04 · C05 | [Оплата и зачёт](../M10/README.md#исправление-оплаты-покупателя). Отклонены устаревшие правки и отвязки после зачёта аванса. Проверены закрытый и просроченный сроки, выбор напоминания и сохранение денег на счёте | Фактическая доставка уведомлений зависит от настроек устройства |
| M12.03 · R01 | [Две продажи за три месяца](Owner-checks.md#правка-платежа-за-две-продажи). Сопоставлены предварительный расчёт, отчёт по выручке, распределение денег и повторное чтение книги | Значения синтетические. Нужна сверка с ведомостью владельца |

## Контрольная книга и тесты

Сравнение [исходной книги](https://github.com/Murfag/finstock-android/blob/40bc1bde1a6eb2188b1fc554741de9224418051d/docs/M00/FinStock-M00-progress.xlsx) с [текущей](https://github.com/Murfag/finstock-android/blob/82f931cf6cba8e4ceaad8dae1f591d8ecc193358/docs/M00/FinStock-M00-progress.xlsx) показало изменения в двух строках задач и двух строках требований в столбцах F и G. Остальные 27 файлов внутри книги совпали полностью. Обновлены те же две задачи в реестре проверок, перечень 58 контрольных примеров сохранён.

Технически готовы **79 из 98 задач**. Среди [19 открытых](Readiness.md) у девяти готов код, шесть проверяются на месте, четыре требуют доработки после сверки банковских условий и налоговых правил.

Сопоставлены пары «класс и метод» из двух успешных протоколов. Сохранены все проверки предыдущей версии. Было 439 тестов, добавлено ещё пять.

- [JournalScreenTest.customerReceiptShowsLostRecognitionBeforeSavingAndUnlinking](https://github.com/Murfag/finstock-android/blob/ba3079dcb5d01646dda429058e2d162db9fd823b/app/src/uiProbe/java/io/finstock/pilot/JournalScreenTest.kt#L2498)
- [SalesDbTest.receiptPreviewMatchesReportsAcrossMonthsAndKeepsOtherPayments](https://github.com/Murfag/finstock-android/blob/ba3079dcb5d01646dda429058e2d162db9fd823b/app/src/uiProbe/java/io/finstock/pilot/SalesDbTest.kt#L50)
- [SalesDbTest.receiptRejectsChangedOrExpiredReminderAndRollsBack](https://github.com/Murfag/finstock-android/blob/ba3079dcb5d01646dda429058e2d162db9fd823b/app/src/uiProbe/java/io/finstock/pilot/SalesDbTest.kt#L98)
- [SalesDbTest.receiptReviewRejectsAdvanceUsedAfterOpeningBothForms](https://github.com/Murfag/finstock-android/blob/ba3079dcb5d01646dda429058e2d162db9fd823b/app/src/uiProbe/java/io/finstock/pilot/SalesDbTest.kt#L31)
- [SalesDbTest.unlinkLeavesCashAndOnlyReopensSelectedFutureNotice](https://github.com/Murfag/finstock-android/blob/ba3079dcb5d01646dda429058e2d162db9fd823b/app/src/uiProbe/java/io/finstock/pilot/SalesDbTest.kt#L81)
