# FinStock 0.15.186 · сверка с 0.15.183

[Предыдущая сверка](Audit-0.15.183.md) · [Исходная ревизия](https://github.com/Murfag/finstock-android/commit/a1664b3f80b8534bd6ae58ccf40ceb0c5adf4b0c) · [Автоматические тесты](Verification-0.15.186.md) · [Запуск](https://github.com/Murfag/finstock-android/actions/runs/53088279808) · [Реестр задач](https://github.com/Murfag/finstock-android/blob/a2fa2b5941c9ce9437857c70c06f7772c2f03cb7/docs/M15/TaskChecks.tsv)

## Сценарии

| Задачи и требования | Проверка | Ограничение |
|---|---|---|
| M11.02 · N04 | [Проверка сохранённых оснований](../M11/README.md#сохранённые-основания). Выход за границу периода, неподтверждённая сумма, пустое основание и подмена версии отвергаются даже при совпадении итоговой суммы | Нужны подтверждённые условия и примеры бухгалтера. Реестр для работы пуст |
| M11.04 · N04 | [Исправление исходного расхода](Owner-checks.md#исправление-расхода-после-оплаты). Две ручные версии 120 и 10 ₽ при одном платеже 90 ₽. Вместо долга 30 ₽ получается переплата 80 ₽. Проверены повтор вычисления по учебному правилу, отклонение устаревшей строки и восстановление истории из Excel | Платежи берутся из текущего журнала. Исторические остатки на конкретный день проверяются в отчёте на дату |
| M12.02 · R02 | [Прибыль по статьям](../M12/README.md#прибыль-по-статьям). Частичная оплата в марте и доплата в апреле. Выручка 2 700 ₽ включает возмещение доставки 200 ₽. Отдельно вычтены доставка 400 ₽ и прямые затраты 100 ₽. Проверено выявление расхождения и отсутствие оценки для рулона без цены | Месяц полной потери и закрытие на независимых данных ожидают сверки владельцем |
| M13.01 · D03 | [Отбор покупателя](../M13/README.md#статьи-прибыли-в-excel-и-pdf). По одному клиенту итог 2 200 ₽ без аренды, налогов и личных данных владельца. Повторное открытие выгрузки сохраняет даты и требует нового согласия | Сверку новых форм в настольном Excel предстоит провести отдельно |
| M13.03 · D03 | [Второй пример](../M13/README.md#учебный-пример-прибыли) включает потерю 57 ₽. Аренда 300 ₽ и начисление 150 ₽ приводят к чистой прибыли 1 693 ₽. Платёж 90 ₽ повторно не вычитается. Отдельное поступление 50 ₽ увеличивает личный доход до 1 743 ₽ | Нужны согласование полей и проверка печати |

## Запуск на предыдущей версии

В [прогоне 0.15.184](https://github.com/Murfag/finstock-android/actions/runs/53086449811/job/164387836111) выполнены 373 теста, затем в проверке release при первом запуске старого приложения со схемой 12 на одноразовом устройстве не появилась доступная кнопка сохранения PIN. До отправки формы и установки новой сборки сценарий не дошёл. Причина не установлена. Этот прогон не засчитан как успешная проверка обновления. [Отдельная проверка debug той же ревизии](https://github.com/Murfag/finstock-android/actions/runs/53086449811/job/164387836571) прошла, включая обновление с 0.13.1, К01–К08 на Android 14 и восстановление на Android 16.

В [проверке 0.15.185](https://github.com/Murfag/finstock-android/actions/runs/53087070708/job/164389823739) прошли запуск, обновление с 0.13.1, вход с прежним PIN, проверка остатка, отмена расхода и ввод на экране 320 × 640 с масштабом шрифта 1,5. [Между ревизиями](https://github.com/Murfag/finstock-android/compare/0609024629616b7a0a1944faa9237ed9eb7587c6...39245fffd6d5f0040e3b43a4a14c32dead92d090) обработка первого запуска и сценарий ввода не менялись. Успех на другой установке сам по себе не объясняет первоначальный сбой.

## Контрольная книга и тесты

Сравнение [исходной книги](https://github.com/Murfag/finstock-android/blob/f32f9992cd80bf040e082615b959587a95fcdb0a/docs/M00/FinStock-M00-progress.xlsx) с [текущей](https://github.com/Murfag/finstock-android/blob/a2fa2b5941c9ce9437857c70c06f7772c2f03cb7/docs/M00/FinStock-M00-progress.xlsx) показало изменения в пяти строках задач и трёх строках требований в столбцах F и G. Остальные 27 файлов внутри книги совпали полностью. Обновлены те же пять задач в реестре проверок, перечень 58 контрольных примеров сохранён.

Технически готовы **79 из 98 задач**. Среди [19 открытых](Readiness.md) у девяти готов код, шесть проверяются на месте, четыре требуют доработки после сверки банковских условий и налоговых правил.

Сопоставлены пары «класс и метод» из двух успешных протоколов. Все 370 тестов предыдущей версии сохранились. Добавлены шесть.

- [JournalScreenTest.profitComponentReportReturnsToSamePeriodWithFreshConsent](https://github.com/Murfag/finstock-android/blob/a1664b3f80b8534bd6ae58ccf40ceb0c5adf4b0c/app/src/uiProbe/java/io/finstock/pilot/JournalScreenTest.kt#L2692)
- [ReportDbTest.profitBridgeRetainsUnknownStockCostAndSeparatesBuyerPaidFreight](https://github.com/Murfag/finstock-android/blob/a1664b3f80b8534bd6ae58ccf40ceb0c5adf4b0c/app/src/uiProbe/java/io/finstock/pilot/ReportDbTest.kt#L1346)
- [ReportDbTest.profitComponentsRebuildPaidServiceAcrossPeriodsWithoutLeakingPersonalIncome](https://github.com/Murfag/finstock-android/blob/a1664b3f80b8534bd6ae58ccf40ceb0c5adf4b0c/app/src/uiProbe/java/io/finstock/pilot/ReportDbTest.kt#L1313)
- [ReportDbTest.profitSampleReconcilesConfirmedLossInNextMonthAndTaxOnlyOnce](https://github.com/Murfag/finstock-android/blob/a1664b3f80b8534bd6ae58ccf40ceb0c5adf4b0c/app/src/uiProbe/java/io/finstock/pilot/ReportDbTest.kt#L1302)
- [TaxDbTest.closedPeriodRevisionReplaysBothSelectionsWithoutChangingPaymentAfterRestore](https://github.com/Murfag/finstock-android/blob/a1664b3f80b8534bd6ae58ccf40ceb0c5adf4b0c/app/src/uiProbe/java/io/finstock/pilot/TaxDbTest.kt#L16)
- [TaxRulesTest.replayChecksAmountsPeriodAndReasonsEvenIfTheMinimumWouldBeUnchanged](https://github.com/Murfag/finstock-android/blob/a1664b3f80b8534bd6ae58ccf40ceb0c5adf4b0c/app/src/test/java/io/finstock/pilot/TaxRulesTest.kt#L68)
