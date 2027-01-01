# FinStock 0.15.213 · сверка с 0.15.211

[Предыдущая сверка](Audit-0.15.211.md) · [Исходная ревизия](https://github.com/Murfag/finstock-android/commit/7e7ccb9b90419b40afb2c1f28bf033b2a97615f2) · [Автоматические тесты](Verification-0.15.213.md) · [Запуск](https://github.com/Murfag/finstock-android/actions/runs/53135249195) · [Реестр задач](https://github.com/Murfag/finstock-android/blob/259ee5e96d4850028854c0a66812a013b3dfee00/docs/M15/TaskChecks.tsv)

## Сценарии

| Задачи и требования | Проверка | Ограничение |
|---|---|---|
| M03.00 · F11 | [Перевод из журнала](Owner-checks.md#перевод-в-счёт-кредита). Проверены расчёт остатка и нехватки к сроку, поздняя доплата, отказ при устаревшей сверке, снятие привязки и повторное чтение полной книги. [Сравнение перед исправлением](Owner-checks.md#перенос-платежа-за-дату-графика) учитывает дату, сумму и комиссию. Прежний тест повторной доплаты дополнен подтверждением совпадения | Один перевод относится к одному сроку. Распределение по условиям конкретного договора и карточная льгота требуют сверки по выписке |

## Контрольная книга и тесты

Сравнение [исходной книги](https://github.com/Murfag/finstock-android/blob/bc69165ccb6ba60692a9174de7fb5dee765d21c3/docs/M00/FinStock-M00-progress.xlsx) с [текущей](https://github.com/Murfag/finstock-android/blob/259ee5e96d4850028854c0a66812a013b3dfee00/docs/M00/FinStock-M00-progress.xlsx) показало изменения в одной строке задач и одной строке требований в столбцах F и G. Остальные 27 файлов внутри книги совпали полностью. Обновлена та же задача в реестре проверок, перечень 58 контрольных примеров сохранён.

Технически готовы **79 из 98 задач**. Среди [19 открытых](Readiness.md) у девяти готов код, шесть проверяются на месте, четыре требуют доработки после сверки банковских условий и налоговых правил.

Сопоставлены пары «класс и метод» из двух успешных протоколов. Сохранены все проверки предыдущей версии. Было 426 тестов, добавлено ещё пять.

- [LedgerTest.detachingTransferPreservesCancelledSlotsAndFullPaymentKey](https://github.com/Murfag/finstock-android/blob/7e7ccb9b90419b40afb2c1f28bf033b2a97615f2/app/src/uiProbe/java/io/finstock/pilot/LedgerTest.kt#L654)
- [LedgerTest.loanDuplicateReviewAndMatchFailWhenJournalOrContractChanges](https://github.com/Murfag/finstock-android/blob/7e7ccb9b90419b40afb2c1f28bf033b2a97615f2/app/src/uiProbe/java/io/finstock/pilot/LedgerTest.kt#L611)
- [LedgerTest.loanJournalEditShowsDeadlineAndRejectsStalePaymentOrContract](https://github.com/Murfag/finstock-android/blob/7e7ccb9b90419b40afb2c1f28bf033b2a97615f2/app/src/uiProbe/java/io/finstock/pilot/LedgerTest.kt#L480)
- [LedgerTest.matchLoanJournalTransferPreservesBalancesDeadlineAndPortableSchedule](https://github.com/Murfag/finstock-android/blob/7e7ccb9b90419b40afb2c1f28bf033b2a97615f2/app/src/uiProbe/java/io/finstock/pilot/LedgerTest.kt#L556)
- [LedgerTest.removingLoanMatchInvalidatesJournalConfirmationWithoutEditingMoney](https://github.com/Murfag/finstock-android/blob/7e7ccb9b90419b40afb2c1f28bf033b2a97615f2/app/src/uiProbe/java/io/finstock/pilot/LedgerTest.kt#L533)
