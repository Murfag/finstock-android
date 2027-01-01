# FinStock 0.15.173 · сверка с 0.15.170

[Предыдущая сверка](Audit-0.15.170.md) · [Исходная ревизия](https://github.com/Murfag/finstock-android/commit/35d020565bb2e09c1408dcc11bbe76e2a1570bea) · [Тесты](Verification-0.15.173.md) · [Сборка](https://github.com/Murfag/finstock-android/actions/runs/53064585779) · [Связь с планом](https://github.com/Murfag/finstock-android/blob/8daceba36cdcecfea49da00cef1deceb80fbbded/docs/M15/TaskChecks.tsv)

## Что проверено

| Требование и задача | Контрольный пример | Граница проверки |
|---|---|---|
| F11 · M03.00 | [Выписка по карте](Owner-checks.md#уточнение-двух-сроков-выписки). Зачислено 40 ₽ 6 февраля. При переносе срока с 5 на 6 февраля недостача по обязательному платежу сократилась со 100 до 60 ₽. Комиссия 3 ₽ осталась расходом | Остаток к дате не подтверждает сохранение льготы банком |
| F10 · M03.02 | [Разные ставки 28 и 29 февраля](Owner-checks.md#расчёт-процентов-по-дням). Расчёт за период 8,20 ₽, поступило 8 ₽. Проверены смена года, округление и замена плановой капитализации фактической | Условия конкретного вклада и расчёт банка нужно сверить по документам |
| D02 · M14.04 | [Блокнот с декабрём и январём](Owner-checks.md#два-года-в-блокноте). После выбора годов декабрь содержит 9 кг и 70 изделий, январь 2 кг и 20 изделий. После повтора и чтения выгрузки итоги совпадают. Архив не создаёт складские и денежные операции | Выбор года по документам и сверка реальных остатков остаются за владельцем |

## Проверка контрольной книги

При сравнении [версии 0.15.170](https://github.com/Murfag/finstock-android/blob/2ae876521ec0c1243c7b384d0c071cd84aba901e/docs/M00/FinStock-M00-progress.xlsx) и [версии 0.15.173](https://github.com/Murfag/finstock-android/blob/8daceba36cdcecfea49da00cef1deceb80fbbded/docs/M00/FinStock-M00-progress.xlsx) изменились три строки листа задач и три строки листа требований. За пределами столбцов F и G данные этих строк совпали. Остальные 27 файлов внутри книги совпали целиком. В реестре задач обновлены ссылки на проверки тех же трёх задач. Список 58 контрольных примеров не изменился.

**Технически готовы 79 из 98 задач.** Для [19 открытых задач](Readiness.md) нужна независимая приёмка. Для девяти готов код, для шести требуется работа на месте, четыре выполнены частично. Для автоматического налогового расчёта ещё нужны проверенные правила и примеры.

## Девять новых тестов

Сопоставлены пары «класс и метод» в четырёх протоколах. Все 346 тестов исходной версии сохранились. Успешно прошли [349 тестов в 0.15.171](Verification-0.15.171.md), [353 в 0.15.172](Verification-0.15.172.md) и [355 в 0.15.173](Verification-0.15.173.md). Во всех трёх запусках 29 классов. В таблице приведены ссылки на код последней из трёх сборок.

| Первый прогон | Проверка |
|---|---|
| 0.15.171 | [JournalScreenTest.correctingCardTermsShowsBothDeadlinesAndResetsConsentOnEachEdit](https://github.com/Murfag/finstock-android/blob/35d020565bb2e09c1408dcc11bbe76e2a1570bea/app/src/uiProbe/java/io/finstock/pilot/JournalScreenTest.kt#L2501) |
| 0.15.171 | [LedgerTest.statementAndPostedDayCannotMovePastOneAnother](https://github.com/Murfag/finstock-android/blob/35d020565bb2e09c1408dcc11bbe76e2a1570bea/app/src/uiProbe/java/io/finstock/pilot/LedgerTest.kt#L977) |
| 0.15.171 | [LedgerTest.statementCorrectionRechecksPaymentsAndRepricesNeitherFeesNorOtherMonths](https://github.com/Murfag/finstock-android/blob/35d020565bb2e09c1408dcc11bbe76e2a1570bea/app/src/uiProbe/java/io/finstock/pilot/LedgerTest.kt#L943) |
| 0.15.172 | [BankMathTest.dailyTraceUsesEachYearAndOneMinimumAcrossRates](https://github.com/Murfag/finstock-android/blob/35d020565bb2e09c1408dcc11bbe76e2a1570bea/app/src/test/java/io/finstock/pilot/BankMathTest.kt#L36) |
| 0.15.172 | [BankMathTest.halfKopeckIsRoundedOnlyAtTheConfiguredBoundary](https://github.com/Murfag/finstock-android/blob/35d020565bb2e09c1408dcc11bbe76e2a1570bea/app/src/test/java/io/finstock/pilot/BankMathTest.kt#L51) |
| 0.15.172 | [JournalScreenTest.depositDayViewDistinguishesReceivedInterestFromRecalculatedTotal](https://github.com/Murfag/finstock-android/blob/35d020565bb2e09c1408dcc11bbe76e2a1570bea/app/src/uiProbe/java/io/finstock/pilot/JournalScreenTest.kt#L2533) |
| 0.15.172 | [LedgerTest.depositDetailReplacesForecastOnlyAfterActualInterestArrives](https://github.com/Murfag/finstock-android/blob/35d020565bb2e09c1408dcc11bbe76e2a1570bea/app/src/uiProbe/java/io/finstock/pilot/LedgerTest.kt#L1004) |
| 0.15.173 | [MigrationDbTest.twoNotebookYearsRequireExplicitChoicesAndSurviveReplayWithoutPosting](https://github.com/Murfag/finstock-android/blob/35d020565bb2e09c1408dcc11bbe76e2a1570bea/app/src/uiProbe/java/io/finstock/pilot/MigrationDbTest.kt#L1773) |
| 0.15.173 | [NotebookTest.yearlessBlocksNeverOverwriteExplicitEditedOrIgnoredDates](https://github.com/Murfag/finstock-android/blob/35d020565bb2e09c1408dcc11bbe76e2a1570bea/app/src/test/java/io/finstock/pilot/NotebookTest.kt#L155) |

Здесь учтены проверки JVM и Robolectric. Испытания на эмуляторах, на телефоне владельца и на реальных данных учитываются отдельно.
