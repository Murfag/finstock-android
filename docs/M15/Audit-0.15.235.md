# FinStock 0.15.235 · сверка с 0.15.234

[Предыдущая сверка](Audit-0.15.234.md) · [Исходная ревизия](https://github.com/Murfag/finstock-android/commit/7823f7164b2de0db04524421cada8e43562a7c88) · [Автоматические тесты](Verification-0.15.235.md) · [Запуск](https://github.com/Murfag/finstock-android/actions/runs/53234134725) · [Реестр задач](https://github.com/Murfag/finstock-android/blob/4d76b0c35b919b0f8fd9c0820d32a404afbb6f68/docs/M15/TaskChecks.tsv)

## Сценарии

| Задачи и требования | Проверка | Ограничение |
|---|---|---|
| M14.03 · D02 | [Предложение уточнить единицы](../M14/README.md#неполные-единицы-веса) сохраняет порядок и повторы весов. Неполная подпись материала прерывает действие предыдущего заголовка. | Единица измерения уточняется по исходной записи. Подтверждение фактического расхода требуется отдельно. |
| M14.05 · D02 | [Пробный перенос](Owner-checks.md#килограммы-в-истории-рулонов), исходный текст и исправление, ведомость, возврат и повтор. | Согласованные остатки владельца и дата среза требуются для окончательного переноса. |

## Проверка на учебных данных

Указаны три веса 3 кг, 1,75 и 3. До подтверждения расхода список не входит в итоги. После двух подтверждений остаются три экземпляра, всего 7,75 кг, количество изделий неизвестно. Повторное чтение не создаёт новых движений, суммы и склад сохраняются. Проверены смешанные единицы, дроби, цены, обрезки, отсутствие даты и слишком длинное исправление.

После заголовка без толщины две следующие записи не наследуют старый размер. После уточнения заголовка на 17 см и 60 мкм тест суммирует 7 кг, из них 5 кг без данных о выпуске. При смене ширины на 18 см требуется повторная сверка 5 кг. Это проверка в Room с Robolectric API 34. Ручное прохождение формы на телефоне владельца предстоит.

В [первом прогоне](https://github.com/Murfag/finstock-android/actions/runs/53233606408) новый тест ошибочно относил латинскую c перед кириллической м к нераспознанным единицам. [Обработка текста](../../app/src/main/java/io/finstock/pilot/BagNotes.kt) уже приводит такое обозначение к «см». [Исправление теста](https://github.com/Murfag/finstock-android/commit/7823f7164b2de0db04524421cada8e43562a7c88) отдельно проверяет сохранение этой совместимости и реакцию на повреждённую подпись. Логику приложения между прогонами не меняли.

В [проверке Android 14 и 16](https://github.com/Murfag/finstock-android/actions/runs/53234134725/job/164853953020) учебные ведомости счетов и рулонов прочитаны обратно на обеих версиях Android. Сценарии К01–К08 прошли с переносом на второе устройство и сверкой после открытия базы. Для [учебных отчётов](https://github.com/Murfag/finstock-android/actions/runs/53234134725/artifacts/18441420188) действуют отдельные проверки. В обеих ведомостях сверены все ячейки и контрольные числа в XLSX из Android и после обработки в Calc. В примере размеров отдельно видны 1 кг с известным выпуском и два рулона по 0,25 кг без количества изделий. Пример с пропущенными единицами проверялся в тестах Kotlin и Room.

## Контрольная книга и тесты

Сравнение [исходной книги](https://github.com/Murfag/finstock-android/blob/fd9d0a014a977266641bd540005d19ced724b89c/docs/M00/FinStock-M00-progress.xlsx) с [текущей](https://github.com/Murfag/finstock-android/blob/4d76b0c35b919b0f8fd9c0820d32a404afbb6f68/docs/M00/FinStock-M00-progress.xlsx) показало изменения в двух строках задач и одной строке требований в столбцах F и G. Остальные 27 файлов внутри книги совпали полностью. Обновлены те же две задачи в реестре проверок, перечень 58 контрольных примеров сохранён.

Технически готовы **79 из 98 задач**. Среди [19 открытых](Readiness.md) у девяти готов код, шесть проверяются на месте, четыре требуют доработки после сверки банковских условий и налоговых правил.

Сопоставлены пары «класс и метод» из двух успешных протоколов. Сохранены все проверки предыдущей версии. Было 509 тестов, добавлено ещё пять.

- [MigrationDbTest.brokenHeadingCannotCarryOldApprovalIntoAnotherRollGroup](https://github.com/Murfag/finstock-android/blob/7823f7164b2de0db04524421cada8e43562a7c88/app/src/uiProbe/java/io/finstock/pilot/MigrationDbTest.kt#L3024)
- [MigrationDbTest.repairedUnitListExportsEveryRollOnlyAfterSeparateConfirmation](https://github.com/Murfag/finstock-android/blob/7823f7164b2de0db04524421cada8e43562a7c88/app/src/uiProbe/java/io/finstock/pilot/MigrationDbTest.kt#L2989)
- [NotebookTest.incompleteSizeHeaderStopsPreviousDimensionsUntilCorrected](https://github.com/Murfag/finstock-android/blob/7823f7164b2de0db04524421cada8e43562a7c88/app/src/test/java/io/finstock/pilot/NotebookTest.kt#L258)
- [NotebookTest.missingUnitsAreNeverInferredFromCountsDatesOrScrap](https://github.com/Murfag/finstock-android/blob/7823f7164b2de0db04524421cada8e43562a7c88/app/src/test/java/io/finstock/pilot/NotebookTest.kt#L243)
- [NotebookTest.partialKilogramListRequiresAnEditBeforeConsumptionReview](https://github.com/Murfag/finstock-android/blob/7823f7164b2de0db04524421cada8e43562a7c88/app/src/test/java/io/finstock/pilot/NotebookTest.kt#L228)
