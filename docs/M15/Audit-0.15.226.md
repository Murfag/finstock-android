# FinStock 0.15.226 · сверка с 0.15.225

[Предыдущая сверка](Audit-0.15.225.md) · [Исходная ревизия](https://github.com/Murfag/finstock-android/commit/cdd4a26bf12858939fcf6816553c0529210b1514) · [Автоматические тесты](Verification-0.15.226.md) · [Запуск](https://github.com/Murfag/finstock-android/actions/runs/53190685530) · [Реестр задач](https://github.com/Murfag/finstock-android/blob/2cca4ccd60413621c16a84ab126901a912fa2774/docs/M15/TaskChecks.tsv)

## Сценарии

| Задачи и требования | Проверка | Ограничение |
|---|---|---|
| M03.00 · F11 | [Кредиты на дату](../M03/README.md#кредиты-в-отчёте-о-долгах). Проверены две валюты, отсутствие графика, версии договора, позднее погашение, переплата, отмена и переход из графика к платежу | Внесённые проценты и комиссия хранятся одной суммой. Нужна сверка распределения с банковской выпиской |
| M13.03 · D03 | [Сверка графика и платежей](../M13/README.md#кредиты-в-общем-отчёте). Проверены раздельные таблицы, исключение будущего платежа, пустой срок недоплаты, изменение суммы в файле и отбор по покупателю | Требуется согласовать печатные формы и проверить настольный Excel |

## Проверка на учебных данных

В [примере погашения частями](Owner-checks.md#кредит-до-и-после-доплаты) к сроку внесено 600 ₽ из 1 500 ₽. Ещё 400 ₽ погашено позднее, 500 ₽ после даты отчёта. На 20 февраля недоплата в срок равна 900 ₽, текущий остаток по первому сроку 500 ₽, по всему кредиту 1 000 ₽. Проценты с комиссиями 30 ₽ не уменьшают основной долг.

В [первой проверке PDF на Android 16](https://github.com/Murfag/finstock-android/actions/runs/53187823419/job/164706034826) извлечённый текст не содержал цельной подписи «план долга 1500.00». Разметка графика теперь удерживает каждую пару из подписи и суммы на одной строке, если она помещается в колонку. Добавлена проверка узкой колонки, исходные требования к тексту PDF сохранены.

После правки восстановление Android 14 → 16 и чтение PDF прошли. Сверены [12 учебных книг Excel и 10 PDF](https://github.com/Murfag/finstock-android/actions/runs/53190685530/artifacts/18423755266). В книгах не найдено ячеек со значениями ошибок. В PDF координаты слов находятся в пределах страниц. Проверена вёрстка страниц 2 и 3 в cards.pdf. В cards.xlsx 21 лист. Суммы в двух новых таблицах проверены до и после пересохранения в LibreOffice Calc. Настольный Excel на этой версии не проверялся.

## Контрольная книга и тесты

Сравнение [исходной книги](https://github.com/Murfag/finstock-android/blob/d2bfb144c0447a745cf8d85e925d1c8978492347/docs/M00/FinStock-M00-progress.xlsx) с [текущей](https://github.com/Murfag/finstock-android/blob/2cca4ccd60413621c16a84ab126901a912fa2774/docs/M00/FinStock-M00-progress.xlsx) показало изменения в двух строках задач и двух строках требований в столбцах F и G. Остальные 27 файлов внутри книги совпали полностью. Обновлены те же две задачи в реестре проверок, перечень 58 контрольных примеров сохранён.

Технически готовы **79 из 98 задач**. Среди [19 открытых](Readiness.md) у девяти готов код, шесть проверяются на месте, четыре требуют доработки после сверки банковских условий и налоговых правил.

Сопоставлены пары «класс и метод» из двух успешных протоколов. Сохранены все проверки предыдущей версии. Было 473 теста, добавлено ещё четыре.

- [JournalScreenTest.loanDebtReportOpensOnlyLinkedPaymentsAndKeepsClosingDateOnReturn](https://github.com/Murfag/finstock-android/blob/cdd4a26bf12858939fcf6816553c0529210b1514/app/src/uiProbe/java/io/finstock/pilot/JournalScreenTest.kt#L1674)
- [LedgerTest.bankLoanCalendarKeepsCurrenciesAndUnknownTermsSeparateAndUsesLatestVersion](https://github.com/Murfag/finstock-android/blob/cdd4a26bf12858939fcf6816553c0529210b1514/app/src/uiProbe/java/io/finstock/pilot/LedgerTest.kt#L480)
- [LedgerTest.bankLoanCalendarReconcilesLatePaymentExcessAndCancellationWithoutOffsettingNextDate](https://github.com/Murfag/finstock-android/blob/cdd4a26bf12858939fcf6816553c0529210b1514/app/src/uiProbe/java/io/finstock/pilot/LedgerTest.kt#L509)
- [ReportDbTest.bankLoanExportSeparatesInstalmentsFromPaymentsAndVerifiesExactCells](https://github.com/Murfag/finstock-android/blob/cdd4a26bf12858939fcf6816553c0529210b1514/app/src/uiProbe/java/io/finstock/pilot/ReportDbTest.kt#L789)
