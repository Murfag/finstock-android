# FinStock 0.15.227 · сверка с 0.15.226

[Предыдущая сверка](Audit-0.15.226.md) · [Исходная ревизия](https://github.com/Murfag/finstock-android/commit/010ff1e7b6bfea5495f92db59caef05ccdf2f714) · [Автоматические тесты](Verification-0.15.227.md) · [Запуск](https://github.com/Murfag/finstock-android/actions/runs/53194476424) · [Реестр задач](https://github.com/Murfag/finstock-android/blob/343a56dd9148444263db8b84f1e7edc5948d038e/docs/M15/TaskChecks.tsv)

## Сценарии

| Задачи и требования | Проверка | Ограничение |
|---|---|---|
| M03.00 · F10 | [Выплаты на дату сверки](../M03/README.md#выплаты-на-дату-сверки). Проверены смена дня, позднее зачисление, закрытие вклада, неполные условия и отличие неизвестной суммы от нуля | Требуется сверка параметров конкретного банка |
| M13.03 · D03 | [Вклад и накопительный счёт](../M13/README.md#проценты-по-периодам). Проверены текущий пересчёт и сохранённый план, документ, неполученная выплата, отклонение и отбор по клиенту | Формы и настольный Excel нуждаются в приёмке |

## Проверка на учебных данных

В [примере](Owner-checks.md#план-и-факт-по-процентам) на 20 февраля по первому периоду поступило 19,80 ₽ вместо 20 ₽. За второй выплата 180 ₽ ожидает подтверждения. Она проведена только 21 февраля и на предыдущий день не попадает. Ещё 40 ₽ составляют план за полный третий период.

Дополнительно на копии учебной книги с контрольными строками проверены семь искажений. Скрипт отклонил неверный знак разницы, подстановку нулевого отклонения до выплаты, преждевременную сумму и ссылку, неверную границу периода и подмену двух чисел текстом.

В [первой сборке](https://github.com/Murfag/finstock-android/actions/runs/53194061969) компилятор отклонил вызов преобразования копеек в десятичную сумму. В [исправленной версии](https://github.com/Murfag/finstock-android/commit/010ff1e7b6bfea5495f92db59caef05ccdf2f714) масштаб задан явно. Все проверки выполнены повторно.

[Архив с учебными отчётами](https://github.com/Murfag/finstock-android/actions/runs/53194476424/artifacts/18423769104) включает 12 книг и 10 PDF. Пройдено восстановление К01–К08 с Android 14 на Android 16. В cards.xlsx проверены суммы, типы ячеек, даты, отсутствие преждевременной ссылки на документ до и после пересохранения в LibreOffice Calc. На Android 16 проверено извлечение текста cards.pdf с планом 180 ₽, датой выплаты 1 февраля, отклонением −0,20 ₽ и двумя статусами без подтверждённого зачисления. Ручной просмотр новой страницы PDF и проверка настольного Excel не проводились.

## Контрольная книга и тесты

Сравнение [исходной книги](https://github.com/Murfag/finstock-android/blob/2cca4ccd60413621c16a84ab126901a912fa2774/docs/M00/FinStock-M00-progress.xlsx) с [текущей](https://github.com/Murfag/finstock-android/blob/343a56dd9148444263db8b84f1e7edc5948d038e/docs/M00/FinStock-M00-progress.xlsx) показало изменения в двух строках задач и двух строках требований в столбцах F и G. Остальные 27 файлов внутри книги совпали полностью. Обновлены те же две задачи в реестре проверок, перечень 58 контрольных примеров сохранён.

Технически готовы **79 из 98 задач**. Среди [19 открытых](Readiness.md) у девяти готов код, шесть проверяются на месте, четыре требуют доработки после сверки банковских условий и налоговых правил.

Сопоставлены пары «класс и метод» из двух успешных протоколов. Сохранены все проверки предыдущей версии. Было 477 тестов, добавлено ещё четыре.

- [JournalScreenTest.interestPeriodDrillDownHidesLaterPaymentWhenAsOfChanges](https://github.com/Murfag/finstock-android/blob/010ff1e7b6bfea5495f92db59caef05ccdf2f714/app/src/uiProbe/java/io/finstock/pilot/JournalScreenTest.kt#L3245)
- [LedgerTest.interestHistoryRetainsClosedDepositAndDoesNotCountItsReturn](https://github.com/Murfag/finstock-android/blob/010ff1e7b6bfea5495f92db59caef05ccdf2f714/app/src/uiProbe/java/io/finstock/pilot/LedgerTest.kt#L1727)
- [LedgerTest.missingRatesAndInvalidBalanceDoNotHideOtherInterestOrConfirmedMoney](https://github.com/Murfag/finstock-android/blob/010ff1e7b6bfea5495f92db59caef05ccdf2f714/app/src/uiProbe/java/io/finstock/pilot/LedgerTest.kt#L1750)
- [ReportDbTest.interestRowsKeepOriginalForecastSeparateFromRevisedRatesAndLaterCredits](https://github.com/Murfag/finstock-android/blob/010ff1e7b6bfea5495f92db59caef05ccdf2f714/app/src/uiProbe/java/io/finstock/pilot/ReportDbTest.kt#L789)
