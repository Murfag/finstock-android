# FinStock 0.15.170 · сверка с 0.15.163

[Предыдущая сверка](Audit-0.15.163.md) · [Исходная ревизия](https://github.com/Murfag/finstock-android/commit/a4e421b4a943d35b23724e10531aef44895dd2e2) · [Проверки](https://github.com/Murfag/finstock-android/actions/runs/53059518158) · [Протокол](Verification-0.15.170.md) · [Связь с планом](https://github.com/Murfag/finstock-android/blob/2ae876521ec0c1243c7b384d0c071cd84aba901e/docs/M15/TaskChecks.tsv)

## Объём и статус

В [прошлой книге](https://github.com/Murfag/finstock-android/blob/cdbb9477a65f304722ad9d9367be5db4e411aaf7/docs/M00/FinStock-M00-progress.xlsx) и [проверенной версии](https://github.com/Murfag/finstock-android/blob/2ae876521ec0c1243c7b384d0c071cd84aba901e/docs/M00/FinStock-M00-progress.xlsx) совпали номера, формулировки и статусы 98 задач и 58 требований. Обновлены отметки о проверках в шести строках каждого листа. Остальные данные книги совпали при сравнении файлов, включая лист 17 сценариев. В реестре проверок изменились те же шесть задач. Состав 58 контрольных примеров сохранён.

**Готовы 79 из 98 задач.** Среди [19 открытых](Readiness.md) для девяти готов код, для шести нужна работа на месте, для четырёх реализация частичная. Эти четыре задачи касаются условий конкретного банка, утверждения применимых налоговых правил и перерасчёта прошлых периодов по ним. Проверки на учебных данных не заменяют независимую сверку.

| Задача | Изменение | Граница проверки |
|---|---|---|
| M11.04 · N04 | [Суммы по общей операции](../M11/README.md#доли-одной-операции-в-разных-начислениях) перепроверяются при сохранении корректировки | Автоматический расчёт по режимам ожидает контрольных примеров бухгалтера |
| M12.03 · F04, R03 | [Семь периодов](../M12/README.md#быстрый-выбор-периода) и различие между движением и остатком на начало | Первый прогон 0.15.168 на стыке лет потребовал явного выбора диапазона. На телефоне нужно проверить привычные фильтры |
| M12.05 · R01 | [Три способа отбора](../M12/README.md#сравнение-способов-отбора-сделок) сверены по составу и порядку, отдельно замерена подготовка | Синтетический объём, время полного отчёта на Infinix ещё не измерено |
| M13.04 · D04 | [Сверка исходного файла](../M13/README.md#сверка-файла-на-другом-телефоне) перед заменой данных | Сравнение с известной суммой защищает от ошибки выбора. Сохранность исходной суммы обеспечивает владелец |
| M13.05 · D04 | [Почтовое вложение](../M13/README.md#полная-копия-в-почтовом-вложении) декодировано отдельно и проверено на другом эмуляторе | Реальная отправка Gmail и отзыв доступа не проверялись |
| M14.04 · D02 | [Стоимость начального поступления](../M14/README.md#начальная-стоимость-партии) с распределением до копейки по исходным количествам | Нужны подтверждённые исходные суммы, дата среза и год архива |

## Дополнительные тесты

В журнале прогона 346 успешных тестов в 29 классах. Все 332 имени из предыдущего протокола сохранились. Ниже приведены 14 новых методов со ссылками на проверенную ревизию. Отдельные сценарии эмулятора в это количество не входят.

| Класс | Новый тест |
|---|---|
| JournalScreenTest | [attachmentPickerRejectsAnotherFileAfterRecreationAndAllowsExplicitReset](https://github.com/Murfag/finstock-android/blob/a4e421b4a943d35b23724e10531aef44895dd2e2/app/src/uiProbe/java/io/finstock/pilot/JournalScreenTest.kt#L1020) |
| JournalScreenTest | [backupFromAnotherPhoneUsesOnlyTheVerifiedBytesBeforePreview](https://github.com/Murfag/finstock-android/blob/a4e421b4a943d35b23724e10531aef44895dd2e2/app/src/uiProbe/java/io/finstock/pilot/JournalScreenTest.kt#L998) |
| JournalScreenTest | [openingBatchPreviewsOriginalSharesAndResetsApprovalAfterEdit](https://github.com/Murfag/finstock-android/blob/a4e421b4a943d35b23724e10531aef44895dd2e2/app/src/uiProbe/java/io/finstock/pilot/JournalScreenTest.kt#L2443) |
| JournalScreenTest | [sevenDayShortcutRefreshesCashWithoutChangingSection](https://github.com/Murfag/finstock-android/blob/a4e421b4a943d35b23724e10531aef44895dd2e2/app/src/uiProbe/java/io/finstock/pilot/JournalScreenTest.kt#L2477) |
| JournalScreenTest | [sharedTaxOperationShowsExcessAndRecomputesTheDraft](https://github.com/Murfag/finstock-android/blob/a4e421b4a943d35b23724e10531aef44895dd2e2/app/src/uiProbe/java/io/finstock/pilot/JournalScreenTest.kt#L2411) |
| MigrationDbTest | [oneNotebookReceiptCostsEveryRollOnceAndPreservesOtherLines](https://github.com/Murfag/finstock-android/blob/a4e421b4a943d35b23724e10531aef44895dd2e2/app/src/uiProbe/java/io/finstock/pilot/MigrationDbTest.kt#L1715) |
| MigrationDbTest | [openingGroupDoesNotReplaceAnIndividualValueOrPriceOtherIntakes](https://github.com/Murfag/finstock-android/blob/a4e421b4a943d35b23724e10531aef44895dd2e2/app/src/uiProbe/java/io/finstock/pilot/MigrationDbTest.kt#L1750) |
| ReportDbTest | [compactDatesKeepOpenBoundsEarlyYearsAndFallbackOrder](https://github.com/Murfag/finstock-android/blob/a4e421b4a943d35b23724e10531aef44895dd2e2/app/src/uiProbe/java/io/finstock/pilot/ReportDbTest.kt#L784) |
| ReportDbTest | [dealWindowsMatchFullScanAcrossFiveYearsAndClientFilters](https://github.com/Murfag/finstock-android/blob/a4e421b4a943d35b23724e10531aef44895dd2e2/app/src/uiProbe/java/io/finstock/pilot/ReportDbTest.kt#L780) |
| ReportDbTest | [decemberExpenseCanBeInOpeningBalanceOrInTheSevenDayBreakdown](https://github.com/Murfag/finstock-android/blob/a4e421b4a943d35b23724e10531aef44895dd2e2/app/src/uiProbe/java/io/finstock/pilot/ReportDbTest.kt#L1174) |
| ReportDbTest | [fulfillmentAndRecognitionShareOneRowAndKeepJournalOrder](https://github.com/Murfag/finstock-android/blob/a4e421b4a943d35b23724e10531aef44895dd2e2/app/src/uiProbe/java/io/finstock/pilot/ReportDbTest.kt#L801) |
| ReportDbTest | [reportShortcutsCoverLeapDaysAndYearBoundaries](https://github.com/Murfag/finstock-android/blob/a4e421b4a943d35b23724e10531aef44895dd2e2/app/src/uiProbe/java/io/finstock/pilot/ReportDbTest.kt#L1162) |
| TaxDbTest | [revisedSiblingShareInvalidatesAcceptedOverrideAndKeepsPayment](https://github.com/Murfag/finstock-android/blob/a4e421b4a943d35b23724e10531aef44895dd2e2/app/src/uiProbe/java/io/finstock/pilot/TaxDbTest.kt#L415) |
| TaxDbTest | [sharedPortionsRespectOwnerLatestExclusionsAndRevisedEvidence](https://github.com/Murfag/finstock-android/blob/a4e421b4a943d35b23724e10531aef44895dd2e2/app/src/uiProbe/java/io/finstock/pilot/TaxDbTest.kt#L453) |
