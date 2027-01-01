# FinStock 0.15.217 · сверка с 0.15.215

[Предыдущая сверка](Audit-0.15.215.md) · [Исходная ревизия](https://github.com/Murfag/finstock-android/commit/c11549d32c428101e3ea63b7affc7dabfa537386) · [Автоматические тесты](Verification-0.15.217.md) · [Запуск](https://github.com/Murfag/finstock-android/actions/runs/53144430437) · [Реестр задач](https://github.com/Murfag/finstock-android/blob/40bc1bde1a6eb2188b1fc554741de9224418051d/docs/M15/TaskChecks.tsv)

## Сценарии

| Задачи и требования | Проверка | Ограничение |
|---|---|---|
| M11.05 · N02 | [Перенос долей](Owner-checks.md#перенос-части-налогового-платежа). Проверены ввод, расчёт остатков, исторические версии, повторная запись, смена начисления и оплата во время правки. Тот же расход и сумма сохраняются после восстановления | Нужна сверка на документах владельца |
| M13 | [Схема 17](../M13/Workbook.md) и полная книга 17.1. Проверены старые копии с 12.1 по 16.2, обратное чтение и отклонение нарушений в последовательности, долях и ссылках | Настольный Excel и пользовательская история в испытаниях не участвовали |

## Контрольная книга и тесты

Сравнение [исходной книги](https://github.com/Murfag/finstock-android/blob/8675303f04db9513cb33d6af67d3e5e8202089e7/docs/M00/FinStock-M00-progress.xlsx) с [текущей](https://github.com/Murfag/finstock-android/blob/40bc1bde1a6eb2188b1fc554741de9224418051d/docs/M00/FinStock-M00-progress.xlsx) показало изменения в одной строке задач и одной строке требований в столбцах F и G. Остальные 27 файлов внутри книги совпали полностью. Обновлена та же задача в реестре проверок, перечень 58 контрольных примеров сохранён.

Технически готовы **79 из 98 задач**. Среди [19 открытых](Readiness.md) у девяти готов код, шесть проверяются на месте, четыре требуют доработки после сверки банковских условий и налоговых правил.

Сопоставлены пары «класс и метод» из двух успешных протоколов. Сохранены все проверки предыдущей версии. Было 435 тестов, добавлено ещё четыре.

- [JournalScreenTest.changeTaxSplitFromDetailAndKeepOneJournalExpense](https://github.com/Murfag/finstock-android/blob/c11549d32c428101e3ea63b7affc7dabfa537386/app/src/uiProbe/java/io/finstock/pilot/JournalScreenTest.kt#L2498)
- [TaxDbTest.paymentCorrectionChecksOwnerAmountAndConcurrentChanges](https://github.com/Murfag/finstock-android/blob/c11549d32c428101e3ea63b7affc7dabfa537386/app/src/uiProbe/java/io/finstock/pilot/TaxDbTest.kt#L56)
- [TaxDbTest.redistributePaymentOnceWithoutRepostingAndRestoreHistory](https://github.com/Murfag/finstock-android/blob/c11549d32c428101e3ea63b7affc7dabfa537386/app/src/uiProbe/java/io/finstock/pilot/TaxDbTest.kt#L16)
- [TaxDbTest.rejectBrokenAllocationHistoryBeforeReplacingDatabase](https://github.com/Murfag/finstock-android/blob/c11549d32c428101e3ea63b7affc7dabfa537386/app/src/uiProbe/java/io/finstock/pilot/TaxDbTest.kt#L93)
