# FinStock 0.15.233 · сверка с 0.15.232

[Предыдущая сверка](Audit-0.15.232.md) · [Исходная ревизия](https://github.com/Murfag/finstock-android/commit/2f18317144795b2b594e9c86ea1a76abcb401556) · [Автоматические тесты](Verification-0.15.233.md) · [Запуск](https://github.com/Murfag/finstock-android/actions/runs/53223826282) · [Реестр задач](https://github.com/Murfag/finstock-android/blob/8d8c2604a73c54bd35961de66d77b5d147bfe562/docs/M15/TaskChecks.tsv)

## Сценарии

| Задачи и требования | Проверка | Ограничение |
|---|---|---|
| M03.00 · F11 | [Перевод на кредитную карту без привязки](../M03/README.md#переводы-без-выписки) показан один раз для всех выписок карты. | Выбор периода и применение льготы сверяются с банком. |
| M13.03 · D03 | В [учебной книге и PDF](../M13/README.md#переводы-на-карту-без-выписки) показаны дата, сумма, комиссия и документ. | Печать и состав отчётов ожидают проверки владельцем. |

## Проверка на учебных данных

- При [двух выписках](Owner-checks.md#перевод-между-двумя-выписками) зачисление 300 ₽ с комиссией 2,50 ₽ учтено один раз. Смена периода не изменила балансы или журнал. Сохранённая недоплата на 5 февраля учитывает только зачисления до этой даты включительно.
- Два разных документа с одинаковыми датами и суммами показаны отдельно. Перенос одного на будущую дату и отмена другого исключили оба из первоначальной сверки.
- Отчёт до привязки отделяет зачисление от платежей и не меняет остатки по двум срокам. Изменение комиссии в ячейке G2 обнаружено при сверке. После привязки перевод перешёл в зачисления по выписке.
- В отчёте о долгах проверено открытие документа, возврат к выбранной дате, отсутствие будущего перевода и сохранность обязательного платежа и суммы для льготы.

[Первый прогон](https://github.com/Murfag/finstock-android/actions/runs/53222510817/job/164816314257) остановился на семи денежных страницах PDF. При разборе обнаружен общий заголовок зачислений для вкладов и переводов. После [исправления](https://github.com/Murfag/finstock-android/commit/2f18317144795b2b594e9c86ea1a76abcb401556) переводы без привязки по кредитам и картам сгруппированы под собственным заголовком. Сохранён лимит в шесть денежных страниц учебного примера. На Android 16 проверено наличие обоих разделов на одной странице без заголовка про вклады.

В [успешном прогоне](https://github.com/Murfag/finstock-android/actions/runs/53223826282/job/164820572057) проверены К01–К08, обновление и восстановление с Android 14 на Android 16. До и после пересохранения [учебной книги](https://github.com/Murfag/finstock-android/actions/runs/53223826282/artifacts/18435529922) в Calc в выписке осталось 900 RUB. Перевод 46,25 RUB и комиссия 1,75 RUB показаны отдельно. Перевод на следующий день исключён.

## Контрольная книга и тесты

Сравнение [исходной книги](https://github.com/Murfag/finstock-android/blob/b2054d6b71de58b2ed715c4af4e9ade683c8cffc/docs/M00/FinStock-M00-progress.xlsx) с [текущей](https://github.com/Murfag/finstock-android/blob/8d8c2604a73c54bd35961de66d77b5d147bfe562/docs/M00/FinStock-M00-progress.xlsx) показало изменения в двух строках задач и двух строках требований в столбцах F и G. Остальные 27 файлов внутри книги совпали полностью. Обновлены те же две задачи в реестре проверок, перечень 58 контрольных примеров сохранён.

Технически готовы **79 из 98 задач**. Среди [19 открытых](Readiness.md) у девяти готов код, шесть проверяются на месте, четыре требуют доработки после сверки банковских условий и налоговых правил.

Сопоставлены пары «класс и метод» из двух успешных протоколов. Сохранены все проверки предыдущей версии. Был 501 тест, добавлено ещё четыре.

- [JournalScreenTest.pendingCardCreditOpensJournalAndKeepsTheSelectedReportDay](https://github.com/Murfag/finstock-android/blob/2f18317144795b2b594e9c86ea1a76abcb401556/app/src/uiProbe/java/io/finstock/pilot/JournalScreenTest.kt#L1758)
- [LedgerTest.pendingCardCreditAppearsOnceAcrossStatementsAndTracksReassignment](https://github.com/Murfag/finstock-android/blob/2f18317144795b2b594e9c86ea1a76abcb401556/app/src/uiProbe/java/io/finstock/pilot/LedgerTest.kt#L1322)
- [LedgerTest.pendingCardWindowKeepsEqualPaymentsDistinctAndDropsVoidedOrMovedTransfers](https://github.com/Murfag/finstock-android/blob/2f18317144795b2b594e9c86ea1a76abcb401556/app/src/uiProbe/java/io/finstock/pilot/LedgerTest.kt#L1358)
- [ReportDbTest.unassignedCardTransfersStayOutOfDeadlinesAndHaveTheirOwnReportCells](https://github.com/Murfag/finstock-android/blob/2f18317144795b2b594e9c86ea1a76abcb401556/app/src/uiProbe/java/io/finstock/pilot/ReportDbTest.kt#L931)
