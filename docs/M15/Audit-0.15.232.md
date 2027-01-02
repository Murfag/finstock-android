# FinStock 0.15.232 · сверка с 0.15.231

[Предыдущая сверка](Audit-0.15.231.md) · [Исходная ревизия](https://github.com/Murfag/finstock-android/commit/16ce872a879c28b62b18129a69ce6f7e37444333) · [Автоматические тесты](Verification-0.15.232.md) · [Запуск](https://github.com/Murfag/finstock-android/actions/runs/53218627698) · [Реестр задач](https://github.com/Murfag/finstock-android/blob/b2054d6b71de58b2ed715c4af4e9ade683c8cffc/docs/M15/TaskChecks.tsv)

## Сценарии

| Задачи и требования | Проверка | Ограничение |
|---|---|---|
| M03.00 · F11 | [Переводы на кредитный счёт без привязки](../M03/README.md#переводы-вне-графика-кредита) отражаются отдельно от погашений. | Условия распределения платежей определяются по выписке банка. |
| M13.03 · D03 | В [книге и печатном отчёте](../M13/README.md#переводы-вне-графика) видны дата, документ, зачисление и комиссия в соответствующих валютах. | Состав и печать форм должен проверить владелец. |

## Проверка на учебных данных

- После смены даты и суммы перевода проверены недоплата на день срока, остаток после привязки, снятие связи без изменения балансов и отмена операции.
- Для нескольких счетов проверены валюта источника и кредита, фильтр дат и договор без графика.
- В книге отчёта перевод на 125,25 ₽ с комиссией 2,75 ₽ переходит из отдельного листа в привязанные платежи. Остаток меняется с 1 500 ₽ до 1 374,75 ₽. Изменение ячейки C2 обнаружено при повторной сверке. Отбор по покупателю скрывает банковские данные.
- [На экране отчёта](Owner-checks.md#перевод-на-кредитный-счёт-без-привязки) проверены открытие перевода, возврат к графику и исключение зачисления после даты отчёта.

В [прогоне на эмуляторах](https://github.com/Murfag/finstock-android/actions/runs/53218627698/job/164803762554) проверены К01–К08, обновление и восстановление на Android 16 из копии Android 14. В [учебных файлах](https://github.com/Murfag/finstock-android/actions/runs/53218627698/artifacts/18434311686) проверены новый лист cards.xlsx до и после пересохранения в Calc и текст раздела cards.pdf на Android 16. В книге зачисление 125,25 RUB и комиссия 2,75 RUB сохранены числами. Платёж за следующий день не включён. Недоплата на день срока 900 RUB и остаток по первой строке 500 RUB не изменились.

## Контрольная книга и тесты

Сравнение [исходной книги](https://github.com/Murfag/finstock-android/blob/21a43612c58a461f14dc83417940c9823d4acded/docs/M00/FinStock-M00-progress.xlsx) с [текущей](https://github.com/Murfag/finstock-android/blob/b2054d6b71de58b2ed715c4af4e9ade683c8cffc/docs/M00/FinStock-M00-progress.xlsx) показало изменения в двух строках задач и двух строках требований в столбцах F и G. Остальные 27 файлов внутри книги совпали полностью. Обновлены те же две задачи в реестре проверок, перечень 58 контрольных примеров сохранён.

Технически готовы **79 из 98 задач**. Среди [19 открытых](Readiness.md) у девяти готов код, шесть проверяются на месте, четыре требуют доработки после сверки банковских условий и налоговых правил.

Сопоставлены пары «класс и метод» из двух успешных протоколов. Сохранены все проверки предыдущей версии. Было 497 тестов, добавлено ещё четыре.

- [JournalScreenTest.loanDebtReportShowsUnlinkedTransferWithoutReducingDebtAndReturnsToSchedule](https://github.com/Murfag/finstock-android/blob/16ce872a879c28b62b18129a69ce6f7e37444333/app/src/uiProbe/java/io/finstock/pilot/JournalScreenTest.kt#L1674)
- [LedgerTest.unlinkedLoanCreditTracksCorrectionLinkRemovalAndCancellationWithoutReposting](https://github.com/Murfag/finstock-android/blob/16ce872a879c28b62b18129a69ce6f7e37444333/app/src/uiProbe/java/io/finstock/pilot/LedgerTest.kt#L538)
- [LedgerTest.unlinkedLoanReportsRespectStartCurrencyAndMissingTermsAcrossAccounts](https://github.com/Murfag/finstock-android/blob/16ce872a879c28b62b18129a69ce6f7e37444333/app/src/uiProbe/java/io/finstock/pilot/LedgerTest.kt#L566)
- [ReportDbTest.unlinkedLoanSheetSeparatesJournalTransferAndFeeUntilMatched](https://github.com/Murfag/finstock-android/blob/16ce872a879c28b62b18129a69ce6f7e37444333/app/src/uiProbe/java/io/finstock/pilot/ReportDbTest.kt#L838)
