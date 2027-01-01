# FinStock 0.15.215 · сверка с 0.15.213

[Предыдущая сверка](Audit-0.15.213.md) · [Исходная ревизия](https://github.com/Murfag/finstock-android/commit/f9ff61787935483001a4193ee967cff44edebb4b) · [Автоматические тесты](Verification-0.15.215.md) · [Запуск](https://github.com/Murfag/finstock-android/actions/runs/53139188653) · [Реестр задач](https://github.com/Murfag/finstock-android/blob/8675303f04db9513cb33d6af67d3e5e8202089e7/docs/M15/TaskChecks.tsv)

## Сценарии

| Задачи и требования | Проверка | Ограничение |
|---|---|---|
| M11.04 · N04 | [Расход в двух начислениях](Owner-checks.md#расход-в-двух-начислениях). Проверены выбор только действующих решений, изменение суммы и периода, отказ при новой оплате, отмена основания после восстановления и защита распределённого платежа. Проверены [возврат к правке](Owner-checks.md#возврат-из-предупреждения-в-журнале) и недоступность повторного списания в истории | Проверка связей по ручным начислениям. Для применения налоговых формул нужны согласованные примеры |

## Контрольная книга и тесты

Сравнение [исходной книги](https://github.com/Murfag/finstock-android/blob/259ee5e96d4850028854c0a66812a013b3dfee00/docs/M00/FinStock-M00-progress.xlsx) с [текущей](https://github.com/Murfag/finstock-android/blob/8675303f04db9513cb33d6af67d3e5e8202089e7/docs/M00/FinStock-M00-progress.xlsx) показало изменения в одной строке задач и одной строке требований в столбцах F и G. Остальные 27 файлов внутри книги совпали полностью. Обновлена та же задача в реестре проверок, перечень 58 контрольных примеров сохранён.

Технически готовы **79 из 98 задач**. Среди [19 открытых](Readiness.md) у девяти готов код, шесть проверяются на месте, четыре требуют доработки после сверки банковских условий и налоговых правил.

Сопоставлены пары «класс и метод» из двух успешных протоколов. Сохранены все проверки предыдущей версии. Был 431 тест, добавлено ещё четыре.

- [JournalScreenTest.journalPaymentHistoryExplainsSharesAndNeverOffersDeleteOrRepeat](https://github.com/Murfag/finstock-android/blob/f9ff61787935483001a4193ee967cff44edebb4b/app/src/uiProbe/java/io/finstock/pilot/JournalScreenTest.kt#L2468)
- [JournalScreenTest.journalPreviewShowsTaxImpactAndRestoresEditAfterGoingBack](https://github.com/Murfag/finstock-android/blob/f9ff61787935483001a4193ee967cff44edebb4b/app/src/uiProbe/java/io/finstock/pilot/JournalScreenTest.kt#L2426)
- [TaxDbTest.journalShowsBothPaymentSharesAndBlocksStaleCancellation](https://github.com/Murfag/finstock-android/blob/f9ff61787935483001a4193ee967cff44edebb4b/app/src/uiProbe/java/io/finstock/pilot/TaxDbTest.kt#L68)
- [TaxDbTest.journalTaxWarningUsesCurrentDecisionsAndRejectsChangedPaymentsBeforeEdit](https://github.com/Murfag/finstock-android/blob/f9ff61787935483001a4193ee967cff44edebb4b/app/src/uiProbe/java/io/finstock/pilot/TaxDbTest.kt#L16)
