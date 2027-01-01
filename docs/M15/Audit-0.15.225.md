# FinStock 0.15.225 · сверка с 0.15.224

[Предыдущая сверка](Audit-0.15.224.md) · [Исходная ревизия](https://github.com/Murfag/finstock-android/commit/f52926766734f885801bda9e822f6aae6b5be001) · [Автоматические тесты](Verification-0.15.225.md) · [Запуск](https://github.com/Murfag/finstock-android/actions/runs/53183235440) · [Реестр задач](https://github.com/Murfag/finstock-android/blob/d2bfb144c0447a745cf8d85e925d1c8978492347/docs/M15/TaskChecks.tsv)

## Сценарии

| Задачи и требования | Проверка | Ограничение |
|---|---|---|
| M06.04 · Z04 | [Сравнение стоимости выпуска](../M06/README.md#сравнение-стоимости-выпуска). Проверены три метода на продаже половины партии после перемещения, изменение пробной выручки, выбор даты, неизвестный остаток при известном расходе и отмена списания | Пробная выручка вводится за все выбытия с начала учёта по дату. Для прибыли с учётом оплат и общих расходов нужен отчёт по бизнесу |

## Повтор проверки интерфейса

В [первом прогоне](https://github.com/Murfag/finstock-android/actions/runs/53178628456/job/164676986181) после редактирования пробной выручки несколько следующих тестов не смогли дождаться готовности Compose. Задание остановилось по времени. Самостоятельная проверка на Android 14 и 16 прошла. Для повторного прогона изменён только сценарий интерфейса. В нём поля заполняются через действие SetText, затем проверяются возврат к списку закупок и завершение отрисовки. Все проверки сумм сохранены. Точная причина сбоя ожидания в первом прогоне не установлена.

## Контрольная книга и тесты

Сравнение [исходной книги](https://github.com/Murfag/finstock-android/blob/042a984a4028e172d05d65aef9e6eed2f901ed40/docs/M00/FinStock-M00-progress.xlsx) с [текущей](https://github.com/Murfag/finstock-android/blob/d2bfb144c0447a745cf8d85e925d1c8978492347/docs/M00/FinStock-M00-progress.xlsx) показало изменения в одной строке задач и одной строке требований в столбцах F и G. Остальные 27 файлов внутри книги совпали полностью. Обновлена та же задача в реестре проверок, перечень 58 контрольных примеров сохранён.

Технически готовы **79 из 98 задач**. Среди [19 открытых](Readiness.md) у девяти готов код, шесть проверяются на месте, четыре требуют доработки после сверки банковских условий и налоговых правил.

Сопоставлены пары «класс и метод» из двух успешных протоколов. Сохранены все проверки предыдущей версии. Было 470 тестов, добавлено ещё три.

- [JournalScreenTest.purchaseComparisonKeepsReportAmountsWhileEditingTrialRevenue](https://github.com/Murfag/finstock-android/blob/f52926766734f885801bda9e822f6aae6b5be001/app/src/uiProbe/java/io/finstock/pilot/JournalScreenTest.kt#L2233)
- [ReportDbTest.comparisonSeparatesUnpricedBalanceFromKnownDebitAndReversal](https://github.com/Murfag/finstock-android/blob/f52926766734f885801bda9e822f6aae6b5be001/app/src/uiProbe/java/io/finstock/pilot/ReportDbTest.kt#L1004)
- [WorkshopDbTest.comparisonValuesProductionBeforeAndAfterDispatchAndPartialSale](https://github.com/Murfag/finstock-android/blob/f52926766734f885801bda9e822f6aae6b5be001/app/src/uiProbe/java/io/finstock/pilot/WorkshopDbTest.kt#L523)
