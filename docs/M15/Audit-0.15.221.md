# FinStock 0.15.221 · сверка с 0.15.220

[Предыдущая сверка](Audit-0.15.220.md) · [Исходная ревизия](https://github.com/Murfag/finstock-android/commit/03700ae90e84dac9b2a4067c80b75726965f7eab) · [Автоматические тесты](Verification-0.15.221.md) · [Запуск](https://github.com/Murfag/finstock-android/actions/runs/53163560365) · [Реестр задач](https://github.com/Murfag/finstock-android/blob/4752a2468c2237321dbf92024262ec38ad7c2294/docs/M15/TaskChecks.tsv)

## Сценарии

| Задачи и требования | Проверка | Ограничение |
|---|---|---|
| M03.00 · F11 | [Долг на дату](../M03/README.md#долг-по-графику-на-дату). Сверены несколько зачислений в один день, досрочная оплата, срок сегодня, просрочка, исправление даты, оплата после срока и отмена | Условия зачёта и льготы требуют проверки с договором |
| M03.00 · F11 | [Сценарий проверки](Owner-checks.md#долг-в-день-платежа-и-после). Проверены просмотр без повторной оплаты, возврат в график, восстановление зашифрованной копии и отказ при удалении срока с действующим платежом из последней версии договора | В расчёт входят только привязанные платежи |

## Контрольная книга и тесты

Сравнение [исходной книги](https://github.com/Murfag/finstock-android/blob/4445c1200298aea27b952d198eba22d5aa046b01/docs/M00/FinStock-M00-progress.xlsx) с [текущей](https://github.com/Murfag/finstock-android/blob/4752a2468c2237321dbf92024262ec38ad7c2294/docs/M00/FinStock-M00-progress.xlsx) показало изменения в одной строке задач и одной строке требований в столбцах F и G. Остальные 27 файлов внутри книги совпали полностью. Обновлена та же задача в реестре проверок, перечень 58 контрольных примеров сохранён.

Технически готовы **79 из 98 задач**. Среди [19 открытых](Readiness.md) у девяти готов код, шесть проверяются на месте, четыре требуют доработки после сверки банковских условий и налоговых правил.

Сопоставлены пары «класс и метод» из двух успешных протоколов. Сохранены все проверки предыдущей версии. Было 452 теста, добавлено ещё четыре.

- [JournalScreenTest.loanCutoffIsReadOnlyAndCanRevisitPaidLateInstalments](https://github.com/Murfag/finstock-android/blob/03700ae90e84dac9b2a4067c80b75726965f7eab/app/src/uiProbe/java/io/finstock/pilot/JournalScreenTest.kt#L1436)
- [LedgerTest.loanCutoffCountsOnlyLinkedPrincipalAndSkipsPrepaidNextDate](https://github.com/Murfag/finstock-android/blob/03700ae90e84dac9b2a4067c80b75726965f7eab/app/src/uiProbe/java/io/finstock/pilot/LedgerTest.kt#L480)
- [LedgerTest.loanCutoffDistinguishesDueDayArrearsLateCompletionAndCancelledMoney](https://github.com/Murfag/finstock-android/blob/03700ae90e84dac9b2a4067c80b75726965f7eab/app/src/uiProbe/java/io/finstock/pilot/LedgerTest.kt#L505)
- [LedgerTest.restoreCannotHideLiveLoanPaymentByDroppingItsDueDate](https://github.com/Murfag/finstock-android/blob/03700ae90e84dac9b2a4067c80b75726965f7eab/app/src/uiProbe/java/io/finstock/pilot/LedgerTest.kt#L560)
