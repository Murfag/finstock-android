# FinStock 0.15.220 · сверка с 0.15.219

[Предыдущая сверка](Audit-0.15.219.md) · [Исходная ревизия](https://github.com/Murfag/finstock-android/commit/c28719af911ba2a2c3e157e2750b8ea1edd34984) · [Автоматические тесты](Verification-0.15.220.md) · [Запуск](https://github.com/Murfag/finstock-android/actions/runs/53158799744) · [Реестр задач](https://github.com/Murfag/finstock-android/blob/4445c1200298aea27b952d198eba22d5aa046b01/docs/M15/TaskChecks.tsv)

## Сценарии

| Задачи и требования | Проверка | Ограничение |
|---|---|---|
| M11.02 · N04 | [Границы действия](../M11/README.md#срок-действия-версии-правила). Дата начала и окончания включены. Проверены пропуск дат, пересечение и две версии с одинаковыми суммами | В рабочем реестре нет формул |
| M11.04 · N04 | [Исправление и восстановление](../M11/README.md#учебная-проверка-в-room). Проверены исходная корректировка, один платёж, долг до и после, подмена версии и откат при повторной проверке | Нужны независимые примеры по Q7 |

## Контрольная книга и тесты

Сравнение [исходной книги](https://github.com/Murfag/finstock-android/blob/794063815be40ec03a4706490cab1f8b6740585c/docs/M00/FinStock-M00-progress.xlsx) с [текущей](https://github.com/Murfag/finstock-android/blob/4445c1200298aea27b952d198eba22d5aa046b01/docs/M00/FinStock-M00-progress.xlsx) показало изменения в двух строках задач и одной строке требований в столбцах F и G. Остальные 27 файлов внутри книги совпали полностью. Обновлены те же две задачи в реестре проверок, перечень 58 контрольных примеров сохранён.

Технически готовы **79 из 98 задач**. Среди [19 открытых](Readiness.md) у девяти готов код, шесть проверяются на месте, четыре требуют доработки после сверки банковских условий и налоговых правил.

Сопоставлены пары «класс и метод» из двух успешных протоколов. Сохранены все проверки предыдущей версии. Было 448 тестов, добавлено ещё четыре.

- [TaxDbTest.datedRuleRevisionReplaysAfterExpiryAndKeepsOnePayment](https://github.com/Murfag/finstock-android/blob/c28719af911ba2a2c3e157e2750b8ea1edd34984/app/src/uiProbe/java/io/finstock/pilot/TaxDbTest.kt#L72)
- [TaxDbTest.importRejectsSwappedRuleDateAndRevalidatesPreviewOnApply](https://github.com/Murfag/finstock-android/blob/c28719af911ba2a2c3e157e2750b8ea1edd34984/app/src/uiProbe/java/io/finstock/pilot/TaxDbTest.kt#L93)
- [TaxRulesTest.datedRuleWindowsSelectOneVersionAndRejectGapsAndOverlaps](https://github.com/Murfag/finstock-android/blob/c28719af911ba2a2c3e157e2750b8ea1edd34984/app/src/test/java/io/finstock/pilot/TaxRulesTest.kt#L38)
- [TaxRulesTest.replayUsesOriginalDecisionDayEvenWhenTwoVersionsGiveIdenticalAmounts](https://github.com/Murfag/finstock-android/blob/c28719af911ba2a2c3e157e2750b8ea1edd34984/app/src/test/java/io/finstock/pilot/TaxRulesTest.kt#L58)
