# FinStock 0.15.189 · сверка с 0.15.186

[Предыдущая сверка](Audit-0.15.186.md) · [Исходная ревизия](https://github.com/Murfag/finstock-android/commit/917e09204117cf78b34fe0415150d364511199c6) · [Автоматические тесты](Verification-0.15.189.md) · [Запуск](https://github.com/Murfag/finstock-android/actions/runs/53092282921) · [Реестр задач](https://github.com/Murfag/finstock-android/blob/4ef30a807ed66cd86f7f942b4cbf73d28ee8abb0/docs/M15/TaskChecks.tsv)

## Сценарии

| Задачи и требования | Проверка | Ограничение |
|---|---|---|
| M03.00 · F11 | [Два платежа за день](Owner-checks.md#сроки-и-отмена-части-платежа). Ввод в разном порядке даёт 100 и 800 ₽ за два дня. С 28 февраля по 1 марта в високосном году прошло два дня. После отмены перевода на 300 ₽ счётчик снова показывает недостачу по второй цели | Сроки и суммы берутся из введённых данных. Решение о сохранении льготы требует сверки с банком |
| M13.03 · D03 | [Дневные суммы в Excel и PDF](../M13/README.md#зачисления-по-выпискам). В другом примере срок 1 февраля, обязательная сумма набрана 20 февраля. Задержка 19 дней. Нарастающий итог 900 ₽. Отбор покупателя исключает и сводку, и дневные строки карт | Требуются проверка новых форм в настольном Excel и решение о печати |
| M14.03 · D02 | [Разница по каждому рулону](../M14/README.md#отклонение-длины-от-справочной). Расхождения на −1 и +1 м не компенсируют друг друга в счётчике. У четвёртого рулона расчёт 280,875 м не становится измеренной длиной | Линейный коэффициент из записи может быть округлён |
| M14.04 · D02 | [Веса после справочных величин](../M14/README.md#справочные-величины-перед-весами) и [выбор материала](../M14/README.md#материал-в-подписи-рулона). До исправления нет поступлений. В пробе после выбора три рулона на 11 кг, исходная строка сохраняется. При повторе не создаются дубликаты | Требуется сверка наличия и исходных документов. В репозитории вымышленные примеры |

## Установка зависимостей

В [прогоне 0.15.188](https://github.com/Murfag/finstock-android/actions/runs/53091952666/job/164405262792) Gradle не получил плагин KSP. Тесты в этом задании не запускались. Версию плагина в следующей сборке оставили прежней. В контрольное число входят только тесты, подтверждённые журналом текущей ревизии.

## Контрольная книга и тесты

Сравнение [исходной книги](https://github.com/Murfag/finstock-android/blob/a2fa2b5941c9ce9437857c70c06f7772c2f03cb7/docs/M00/FinStock-M00-progress.xlsx) с [текущей](https://github.com/Murfag/finstock-android/blob/4ef30a807ed66cd86f7f942b4cbf73d28ee8abb0/docs/M00/FinStock-M00-progress.xlsx) показало изменения в четырёх строках задач и трёх строках требований в столбцах F и G. Остальные 27 файлов внутри книги совпали полностью. Обновлены те же четыре задачи в реестре проверок, перечень 58 контрольных примеров сохранён.

Технически готовы **79 из 98 задач**. Среди [19 открытых](Readiness.md) у девяти готов код, шесть проверяются на месте, четыре требуют доработки после сверки банковских условий и налоговых правил.

Сопоставлены пары «класс и метод» из двух успешных протоколов. Все 376 тестов предыдущей версии сохранились. Добавлены шесть.

- [LedgerTest.statementCompletionKeepsUnknownZeroAndEarlyTargetsDistinct](https://github.com/Murfag/finstock-android/blob/917e09204117cf78b34fe0415150d364511199c6/app/src/uiProbe/java/io/finstock/pilot/LedgerTest.kt#L685)
- [LedgerTest.statementCreditDaysGroupByPostingDayAndReopenAfterCancellation](https://github.com/Murfag/finstock-android/blob/917e09204117cf78b34fe0415150d364511199c6/app/src/uiProbe/java/io/finstock/pilot/LedgerTest.kt#L658)
- [MigrationDbTest.partialReferenceAndConflictingRollLabelsStayManual](https://github.com/Murfag/finstock-android/blob/917e09204117cf78b34fe0415150d364511199c6/app/src/uiProbe/java/io/finstock/pilot/MigrationDbTest.kt#L1686)
- [MigrationDbTest.referencePairNeverBecomesARollAndOnlyExplicitMeasurementsSurviveRestore](https://github.com/Murfag/finstock-android/blob/917e09204117cf78b34fe0415150d364511199c6/app/src/uiProbe/java/io/finstock/pilot/MigrationDbTest.kt#L1617)
- [MigrationDbTest.referenceReadingsCompareEachRollWithoutFillingUnknownLengths](https://github.com/Murfag/finstock-android/blob/917e09204117cf78b34fe0415150d364511199c6/app/src/uiProbe/java/io/finstock/pilot/MigrationDbTest.kt#L1670)
- [MigrationDbTest.rollLabelNeedsMaterialChoiceAndKeepsItsOwnAttributes](https://github.com/Murfag/finstock-android/blob/917e09204117cf78b34fe0415150d364511199c6/app/src/uiProbe/java/io/finstock/pilot/MigrationDbTest.kt#L1649)
