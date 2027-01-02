package io.finstock.pilot

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "ru-rRU-w411dp-h891dp")
class JournalScreenTest {
    // Room emits from its disk executor. Queue its continuations on the Compose
    // test clock instead of running recomposition on the emitting thread.
    @OptIn(ExperimentalTestApi::class)
    @get:Rule val ui = createAndroidComposeRule<MainActivity>(
        effectContext = kotlinx.coroutines.test.StandardTestDispatcher()
    )

    @org.junit.Before
    fun firstUse() {
        awaitText("Создайте PIN")
        type(0, "184203")
        type(1, "184203")
        ui.onNode(isToggleable()).performClick()
        click("Сохранить PIN")
        click("Пример M00")
        awaitText("10000,00 ₽")
    }

    private fun unlock() {
        awaitText("Введите PIN")
        ui.onNodeWithText("10000,00 ₽").assertDoesNotExist()
        type(0, "184203")
        click("Войти")
    }

    private fun click(label: String) {
        awaitText(label)
        ui.onNodeWithText(label).performClick()
    }
    private fun type(index: Int, value: String) =
        ui.onAllNodes(hasSetTextAction())[index].performTextInput(value)

    private fun awaitText(value: String) {
        try {
            ui.waitUntil(timeoutMillis = 15000) {
                val issues=ui.onAllNodes(hasText("Не удалось открыть журнал",substring=true) or hasText("Проверьте место",substring=true)).fetchSemanticsNodes()
                if(issues.isNotEmpty()) error(issues.first().config[androidx.compose.ui.semantics.SemanticsProperties.Text].toString())
                ui.onAllNodesWithText(value).fetchSemanticsNodes().size == 1
            }
        } catch (e: ComposeTimeoutException) {
            val views=listOf("Не удалось загрузить каталог.","Загружаем каталог…","Каталог","Проверьте обязательные поля","Сохранить шаблон","Проверьте названия полей","Новая позиция","Назад","Войти")
                .filter { ui.onAllNodesWithText(it,substring=true).fetchSemanticsNodes().isNotEmpty() }
            throw AssertionError("Missing expected synthetic label: $value. Found $views", e)
        }
        ui.onNodeWithText(value).assertIsDisplayed()
    }

    private fun reverseExchange() {
        // Select the exchange by its two currency amounts, independent of lazy list order.
        val undo = hasText("Отменить") and hasClickAction() and
            hasAnyAncestor(hasText("+100,00 USD") and hasText("-8300,00 ₽"))
        ui.onNode(undo).performClick()
        ui.onNodeWithText("Карта → Наличные · -8300,00 ₽").assertExists()
        ui.onNodeWithText("Остатки после отмены").assertExists()
        click("Удалить")
    }

    @Test fun expensePickerReturnsToDraftAndPostsOnlyToChosenWallet() {
        val db=(ui.activity.application as PilotApplication).db
        kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            for(i in 1..18) db.journal().addWallet(Wallet("other-"+i,"Резерв "+i,"RUB",i*100L,"2024-01-01",business=true))
        }
        awaitText("Все кошельки · 20")
        click("Расход")
        type(0,"10")
        type(1,"Транспорт")
        tapBatch("Счёт · Карта · ₽")
        awaitText("Счёт списания")
        ui.onNode(hasSetTextAction()).performTextReplacement("usd")
        awaitText("Найдено · 1 из 20")
        click("К операции")
        revealBatch("Счёт · Карта · ₽")
        ui.onAllNodes(hasSetTextAction())[1].assertTextContains("Транспорт")
        tapBatch("Счёт · Карта · ₽")
        awaitText("Найдено · 20 из 20")
        ui.onNode(hasSetTextAction()).performTextReplacement("резерв 18")
        tapBatch("Резерв 18   18,00 ₽")
        revealBatch("Счёт · Резерв 18 · ₽")
        tapBatch("Сохранить")
        revealBatch("Все кошельки · 20")
        kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            val ledger=db.journal().ledger()
            val row=ledger.live.single()
            check(row.wallet=="other-18" && !row.revision.business && row.amount == -1000L)
            check(ledger.balances["card"]==1000000L && ledger.balances["other-18"]==800L)
        }
    }

    @Test fun transferPickerProtectsAmountFeeAndRateWhenSwitchingCurrency() {
        val db=(ui.activity.application as PilotApplication).db
        kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            for(i in 1..6) db.journal().addWallet(Wallet("usd-"+i,"Доллар "+i,"USD",if(i==6) 2000L else 0L,"2024-01-01",openingRub=if(i==6) 166000L else null))
        }
        awaitText("Все кошельки · 8")
        tapBatch("Перевод")
        revealBatch("Откуда · Карта · ₽")
        type(0,"8300")
        type(2,"83")
        type(3,"15")
        tapBatch("Куда · Наличные · USD")
        awaitText("Счёт зачисления")
        ui.onNode(hasSetTextAction()).performTextReplacement("RUB")
        awaitText("Найдено · 0 из 7")
        ui.onNode(hasSetTextAction()).performTextReplacement("Доллар 6")
        tapBatch("Доллар 6   20,00 USD")
        revealBatch("Куда · Доллар 6 · USD")
        ui.onAllNodes(hasSetTextAction())[2].assertTextContains("83")
        tapBatch("Откуда · Карта · ₽")
        awaitText("Счёт списания")
        ui.onNode(hasSetTextAction()).performTextReplacement("Доллар 6")
        tapBatch("Доллар 6   20,00 USD")
        tapBatch("Оставить как есть")
        revealBatch("Всего к списанию · 8315,00 ₽")
        ui.onAllNodes(hasSetTextAction())[2].assertTextContains("83")
        tapBatch("Откуда · Карта · ₽")
        awaitText("Счёт списания")
        ui.onNode(hasSetTextAction()).performTextReplacement("Доллар 6")
        tapBatch("Доллар 6   20,00 USD")
        tapBatch("Сменить счёт")
        revealBatch("Откуда · Доллар 6 · USD")
        revealBatch("Куда · Карта · ₽")
        for(index in 0..3) {
            val node=ui.onAllNodes(hasSetTextAction())[index].fetchSemanticsNode()
            check(node.config[androidx.compose.ui.semantics.SemanticsProperties.EditableText].text.isEmpty())
        }
        type(0,"10")
        type(1,"830")
        tapBatch("Сохранить")
        revealBatch("Все кошельки · 8")
        kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            val row=db.journal().ledger().live.single()
            check(row.wallet=="usd-6" && row.target=="card" && row.fee==0L && row.received==83000L)
        }
    }

    @Test fun recipientCurrencyClearsOnlyCreditAndIncomeSwitchDropsBasis() {
        val card=legacyWallets.first()
        val cash=legacyWallets.last()
        val second=card.copy(id="second")
        val row=Draft(kind=2,wallet=card.id,target=cash.id,amount="8300",fee="15",received="100")
        check(row.changeWallet(card,cash,WalletSide.TARGET,cash).next==row)
        val change=row.changeWallet(card,cash,WalletSide.TARGET,second)
        check(change.next==row.copy(target=second.id,received="") && change.cleared==listOf("сумму зачисления"))
        val income=Draft(kind=1,wallet=cash.id,amount="100",incomeRub="8300",note="Тест",business=true)
        val move=income.changeWallet(cash,null,WalletSide.SOURCE,card)
        check(move.next==income.copy(wallet=card.id,amount="",incomeRub="") && move.cleared.size==2)
    }

    @Test fun journalKeepsActionsAboveLongWalletListAndFiltersByNameOrCurrency() {
        val db=(ui.activity.application as PilotApplication).db
        kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            val dao=db.journal()
            for(i in 1..18) dao.addWallet(Wallet("other-"+i,"Резерв "+i,"RUB",i*100L,"2024-01-01"))
        }
        awaitText("Все кошельки · 20")
        ui.onNodeWithText("Расход").assertIsDisplayed()
        ui.onNodeWithText("Резерв 18   18,00 ₽").assertDoesNotExist()
        click("Все кошельки · 20")
        awaitText("Найдено · 20 из 20")
        val input=ui.onNode(hasSetTextAction())
        input.performTextReplacement("usd")
        awaitText("Найдено · 1 из 20")
        awaitText("Наличные   0,00 USD")
        input.performTextReplacement("резерв 18")
        awaitText("Резерв 18   18,00 ₽")
        input.performTextReplacement("поле без совпадений")
        click("Сбросить поиск")
        awaitText("Найдено · 20 из 20")
        click("К журналу")
        click("Расход")
        type(0,"10")
        type(1,"Транспорт")
        click("Сохранить")
        awaitText("9990,00 ₽")
        awaitText("Все кошельки · 20")
    }

    @Test
    @Config(sdk=[34],qualifiers="ru-rRU-w360dp-h891dp")
    fun narrowJournalReturnsToScrolledOperationWithLongAmount() {
        val db=(ui.activity.application as PilotApplication).db
        kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            val dao=db.journal()
            check(dao.commit(Draft(kind=1,wallet="card",label="Давнее поступление",amount="123456789012.34",day="2024-03-01")))
            for(i in 1..20) check(dao.commit(Draft(kind=0,wallet="card",label="Поездка "+i,amount="1",day="2024-03-02")))
        }
        awaitText("123456798992,34 ₽")
        // A lazy list can compose the last entry before the entire amount is visible.
        // Give StandardTestDispatcher a frame between bounded scroll requests.
        val list=ui.onNodeWithTag("book-journal")
        for(step in 0 until 12) {
            list.performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.ScrollBy) {
                it(0f,2000f)
            }
            ui.mainClock.advanceTimeBy(240)
            if(ui.onNodeWithText("123456789012,34 ₽").isDisplayed()) break
        }
        ui.onNodeWithText("Давнее поступление").assertIsDisplayed()
        ui.onNodeWithText("123456789012,34 ₽").assertIsDisplayed()
        ui.onNodeWithText("Давнее поступление").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        awaitText("История операции")
        click("К журналу")
        awaitText("Давнее поступление")
        ui.onNodeWithText("123456789012,34 ₽").assertIsDisplayed()
        ui.onNodeWithText("Настройки").assertDoesNotExist()
    }

    @Test fun expenseSurvivesRecreationAndCanBeRemoved() {
        awaitText("10000,00 ₽")
        click("Расход")
        type(0, "125,50")
        type(1, "Транспорт")
        click("Сохранить")
        awaitText("9874,50 ₽")
        awaitText("Транспорт")
        ui.activityRule.scenario.recreate()
        unlock()
        awaitText("9874,50 ₽")
        awaitText("-125,50 ₽")
        click("Отменить")
        click("Назад")
        awaitText("9874,50 ₽")
        click("Отменить")
        click("Удалить")
        awaitText("10000,00 ₽")
        ui.onNodeWithText("Транспорт").assertDoesNotExist()
    }

    @Test fun incomeThenExchangeAndReverseBothLegs() {
        click("Доход")
        type(0, "125.50")
        type(1, "Тест")
        click("Сохранить")
        awaitText("10125,50 ₽")
        click("Обмен")
        type(0, "8300")
        type(1, "100")
        click("Сохранить")
        awaitText("1825,50 ₽")
        awaitText("Наличные   100,00 USD")
        ui.activityRule.scenario.recreate()
        unlock()
        awaitText("1825,50 ₽")
        awaitText("Наличные   100,00 USD")
        reverseExchange()
        awaitText("10125,50 ₽")
        awaitText("Наличные   0,00 USD")
    }

    // M00.03, rows 7–10. Reference observations and FinStock expectations are separate.
    @Test fun sameCashFlowAsOfflineReferenceThenExchange() {
        awaitText("10000,00 ₽")
        click("Расход")
        type(0, "125,50")
        type(1, "Другое")
        click("Сохранить")
        awaitText("9874,50 ₽")
        click("Доход")
        type(0, "800")
        type(1, "Зарплата")
        click("Сохранить")
        awaitText("10674,50 ₽")
        awaitText("Зарплата")
        ui.activityRule.scenario.recreate()
        unlock()
        awaitText("10674,50 ₽")
        awaitText("Зарплата")

        click("Обмен")
        type(0, "8300")
        type(1, "100")
        click("Сохранить")
        awaitText("2374,50 ₽")
        awaitText("Наличные   100,00 USD")
        val dao = (ui.activity.application as PilotApplication).db.journal()
        val rows = kotlinx.coroutines.runBlocking { dao.snapshot() }
        org.junit.Assert.assertEquals(listOf(0, 1, 2), rows.map { it.kind })
        org.junit.Assert.assertEquals(listOf(-12550L, 80000L, -830000L), rows.map { it.rub })
        org.junit.Assert.assertEquals(listOf(0L, 0L, 10000L), rows.map { it.usd })
        org.junit.Assert.assertEquals(67450L, rows.filter { it.kind != 2 }.sumOf { it.rub })
        reverseExchange()
        awaitText("10674,50 ₽")
        awaitText("Наличные   0,00 USD")
        org.junit.Assert.assertEquals(rows.take(2), kotlinx.coroutines.runBlocking { dao.snapshot() })
    }

    @Test fun exchangeAloneSeparatesBothCurrencyBalances() {
        awaitText("10000,00 ₽")
        click("Обмен")
        type(0, "8300")
        type(1, "100")
        click("Сохранить")
        awaitText("1700,00 ₽")
        awaitText("Наличные   100,00 USD")
        ui.activityRule.scenario.recreate()
        unlock()
        awaitText("1700,00 ₽")
        awaitText("Наличные   100,00 USD")
    }

    @Test fun backupRequiresAcknowledgementAndLeavesJournalAlone() {
        click("Копия")
        ui.onNodeWithText("Выбрать файл").assertIsNotEnabled()
        click("Создать копию")
        ui.onNodeWithText("Выбрать место").assertIsNotEnabled()
        ui.onNode(isToggleable()).performClick()
        ui.onNodeWithText("Выбрать место").assertIsEnabled()
        click("К журналу")
        awaitText("10000,00 ₽")
    }

    @Test fun restoreDoesNotReplaceOrDuplicate() {
        val dao = (ui.activity.application as PilotApplication).db.journal()
        val rows = listOf(Entry("1", "2026-12-30", "Кафе", -12550, 0, 0))
        kotlinx.coroutines.runBlocking {
            check(runCatching { dao.restoreEmpty(rows + rows) }.isFailure)
            check(dao.snapshot().isEmpty())
            check(dao.restoreEmpty(rows))
            check(!dao.restoreEmpty(rows))
            check(runCatching { dao.restoreEmpty(emptyList()) }.isFailure)
            check(dao.snapshot() == rows)
        }
        awaitText("9874,50 ₽")
    }

    @Test fun invalidInputNeverPosts() {
        click("Расход")
        type(0, "1,005")
        type(1, "Брак")
        click("Сохранить")
        ui.waitUntil(10000) { ui.onAllNodesWithText("Заполните поля",substring=true).fetchSemanticsNodes().size == 1 }
        ui.onNodeWithText("Заполните поля", substring = true).assertExists()
        click("Назад")
        awaitText("10000,00 ₽")
        ui.onNodeWithText("Брак").assertDoesNotExist()
    }

    @Test fun draftEditCancelAndHistory() {
        click("Расход")
        type(0,"258,35")
        type(1,"Метро")
        ui.activityRule.scenario.recreate()
        unlock()
        awaitText("258,35")
        awaitText("Метро")
        click("Сохранить")
        awaitText("9741,65 ₽")
        click("Метро")
        click("Исправить")
        ui.onAllNodes(hasSetTextAction())[0].performTextReplacement("100")
        click("Сохранить")
        awaitText("9900,00 ₽")
        click("Метро")
        awaitText("Версия 2 · Расход")
        awaitText("Версия 1 · Расход")
        click("К журналу")
        click("Отменить")
        click("Удалить")
        awaitText("10000,00 ₽")
        click("Отменённые")
        click("Метро")
        awaitText("Версия 3 · Отмена")
        ui.onNodeWithText("Исправить").assertDoesNotExist()
    }

    @Test fun categoryAndSearchAndCalculator() {
        click("Расход")
        type(0,"100+25,50")
        awaitText("= 125,50 ₽")
        click("Выбрать или создать категорию")
        click("Создать категорию")
        type(0,"Поездки")
        click("Сохранить категорию")
        awaitText("Создать категорию")
        click("Поездки")
        click("Сохранить")
        awaitText("9874,50 ₽")
        click("Фильтр")
        type(0,"не найдено")
        ui.onNodeWithText("Применить").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        awaitText("Найдено · 0")
        click("Сбросить отбор")
        awaitText("Поездки")
    }

    @Test fun exchangeWithFeeHasNoIncome() {
        click("Обмен")
        type(0,"8300")
        type(2,"83")
        type(3,"15")
        click("Сохранить")
        awaitText("1685,00 ₽")
        awaitText("Наличные   100,00 USD")
        awaitText("Сбор −15,00 ₽")
        fun present(label:String) {
            ui.waitUntil(15000) {ui.onAllNodesWithText(label).fetchSemanticsNodes().size==1}
        }
        ui.onNode(hasText("+100,00 USD") and hasText("-8300,00 ₽") and hasClickAction())
            .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        present("Введённый курс · 1 USD = 83 RUB")
        ui.onNodeWithText("Как изменились остатки")
            .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        present("Стоимость комиссии · 15,00 ₽")
        ui.onNodeWithText("После · 1685,00 RUB").assertExists()
        ui.onNodeWithText("После · 100,00 USD · 8300,00 ₽").assertExists()
        click("К журналу")
        awaitText("Сбор −15,00 ₽")
        reverseExchange()
        awaitText("10000,00 ₽")
    }
    @Test fun warnBeforeLimitAndConfirmOnce() {
        click("Настройки")
        click("Лимиты и цели")
        click("+ Лимит")
        type(0,"Покупки")
        type(1,"100")
        ui.onNodeWithText("Сохранить").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        awaitText("Покупки · 100,00 RUB")
        click("Назад")
        click("Расход")
        type(0,"150")
        type(1,"Запчасти")
        click("Сохранить")
        awaitText("Покупки · превышение на 50,00 RUB")
        click("Подтвердить")
        awaitText("9850,00 ₽")
        click("Настройки")
        click("Лимиты и цели")
        awaitText("Превышение 50,00 RUB")
        click("Операции")
        awaitText("Найдено · 1")
        awaitText("Запчасти")
    }
    @Test fun similarFilmCardConvertsWidthBeforeDuplicateCheck() {
        val db=(ui.activity.application as PilotApplication).db
        kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            val dao=db.catalogDao()
            dao.seed()
            dao.createVariant(Variant("original","film",1,"Лента","295","кг"),
                mapOf("material" to "ПВД","width" to "23,5","gauge" to "80"))
            val old=starterTemplates().first {it.type.id=="film"}
            dao.saveTemplate(Template(old.type.copy(version=2),old.fields.map {
                it.copy(version=2,unit=if(it.key=="width") "мм" else it.unit)
            }))
        }
        click("Каталог")
        revealBatch("Найдено · 1")
        tapBatch("Лента")
        revealBatch("Ширина · 23,5 см")
        tapBatch("Создать похожую")
        revealBatch("Ширина · 23,5 см → 235 мм")
        tapBatch("Сохранить позицию")
        revealBatch("Есть позиция с такими свойствами. Сохранить ещё одну?")
        tapBatch("Создать ещё одну")
        revealBatch("Найдено · 2")
        kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            val book=db.catalogDao().catalog()
            val copy=book.variants.single {it.version==2}
            check(book.values[copy.id]?.get("width")=="235")
            check(book.values["original"]?.get("width")=="23,5")
        }
    }

    @Test fun customProductWithoutCode() {
        click("Каталог")
        click("+ Тип")
        type(0,"Шнур")
        fun action(label:String) {
            ui.onNodeWithText(label).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        }
        for(name in listOf("Материал","Цвет","Длина")) {
            action("Добавить поле")
            type(0,name)
            if(name=="Длина") {
                action("Значение · Текст")
                action("Число")
                action("Единица · Нет")
                action("м")
            }
            action("Применить поле")
        }
        action("Предпросмотр")
        action("Сохранить шаблон")
        awaitText("Тип · Шнур")
        click("Новая позиция")
        type(1,"Хлопок");type(2,"Синий");type(3,"2,5")
        action("Сохранить позицию")
        awaitText("Найдено · 1")
        click("Шнур")
        awaitText("Длина · 2,5 м")
    }
    @Test fun catalogPagesKeepPositionOnReturnAndResetOnSearch() {
        val db=(ui.activity.application as PilotApplication).db
        kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            val dao=db.catalogDao()
            dao.seed()
            for(i in 1..32) {
                val code=i.toString().padStart(2,'0')
                dao.createVariant(Variant(code,"film",1,"Серия "+code,"","кг"),
                    mapOf("material" to "ПВД","width" to i.toString(),"gauge" to "80"))
            }
        }
        fun tap(label:String) {
            awaitText(label)
            ui.onNodeWithText(label).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        }
        click("Каталог")
        awaitText("Найдено · 32")
        ui.onNodeWithText("Серия 31").assertDoesNotExist()
        tap("Далее")
        tap("Серия 31")
        awaitText("В архив")
        tap("Назад")
        awaitText("31–32 из 32")
        ui.onNodeWithText("Серия 31").assertExists()
        ui.onAllNodes(hasSetTextAction())[0].performTextReplacement("серия 01")
        awaitText("Найдено · 1")
        ui.onNodeWithText("Серия 01").assertExists()
        ui.onNodeWithText("Серия 31").assertDoesNotExist()
        ui.onAllNodes(hasSetTextAction())[0].performTextClearance()
        awaitText("1–30 из 32")
    }

    @Test fun annualChartOpensRecognizedMonthAndServiceTime() {
        val db=(ui.activity.application as PilotApplication).db
        val day=java.time.LocalDate.now().toString()
        kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            db.tradeDao().saveParty(Party("client","Покупатель",customer=true))
            val sales=Sales(db)
            val d=Deal("job","client",day,service="Уход")
            sales.create(d,listOf(Sold(d.id,"hours","1","2500","услуга")))
            db.workshopDao().record(WorkLog("time",d.id,day,"Услуга",120,"Визит"))
            sales.deliver(Handover("done",d.id,day),emptyMap())
            sales.receipt("client",SettlementInput("",day,250000L,"card"),mapOf(d.id to 250000L))
            db.journal().commit(Draft(wallet="card",kind=0,label="Аренда",business=true,amount="300",day=day))
            TaxBook(db).record(TaxBill("month",1,true,regimes[0],"Сбор",day,day,day,"",15000L,
                source="Пример",confirmed=true),emptyList())
        }
        fun findChartRow(label:String) {
            ui.waitUntil(15000) {ui.onAllNodesWithText(label).fetchSemanticsNodes().size==1}
            ui.onNodeWithText(label).assertExists()
        }
        fun tap(label:String) {
            ui.waitUntil(15000) {ui.onAllNodesWithText(label).fetchSemanticsNodes().size==1}
            ui.onNodeWithText(label).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        }
        click("Настройки")
        tap("Отчёты")
        tap(day.take(7)+" · 2500,00 ₽")
        ui.onNodeWithTag("monthly-results").assertDoesNotExist()
        awaitText("Расшифровка · 2500,00 ₽")
        tap(dateLabel(day)+" · Покупатель · Уход · job · 2500,00 ₽")
        awaitText("Трудозатраты · 120 мин")
        ui.onNodeWithText(dateLabel(day)+" · Услуга · 120 мин · Визит").assertExists()
        ui.onNodeWithText("Признано "+dateLabel(day)+" · 2500,00 ₽").assertExists()
        ui.onNodeWithText("Зачтено · 2500,00 ₽ · остаток · 0,00 ₽").assertExists()
        ui.onNodeWithText("Списано со склада · По экземпляру · 0,00 ₽").assertExists()
        tap("Назад")
        tap("Назад")
        ui.waitUntil(15000) {ui.onAllNodesWithText(day.take(7)+" · 2500,00 ₽").fetchSemanticsNodes().size==1}
        ui.onNodeWithTag("monthly-results").assertContentDescriptionEquals(
            "Результат сделок за "+day.take(4)+". Суммы по месяцам ниже.")
        tap("По месяцам · Результат сделок")
        tap("До налогов")
        findChartRow(day.take(7)+" · 2200,00 ₽")
        tap("По месяцам · До налогов")
        tap("Чистая прибыль")
        tap(day.take(7)+" · 2050,00 ₽")
        awaitText("Расшифровка · 2050,00 ₽")
        tap(dateLabel(day)+" · Налог ИП · Сбор · -150,00 ₽")
        awaitText("Начислено · 150,00 ₽")
        tap("Назад")
        tap("Назад")
        findChartRow("По месяцам · Чистая прибыль")
        findChartRow(day.take(7)+" · 2050,00 ₽")
    }

    @Test fun accountPurposeAndTagKeepOneExpenseAndTheFullClosingBalance() {
        val db=(ui.activity.application as PilotApplication).db
        kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            val j=db.journal()
            j.commit(Draft(kind=0,wallet="card",amount="200",label="Продукты",tags="Дом"))
            j.commit(Draft(kind=0,wallet="card",amount="350",label="Доставка",business=true,tags="Заказ, Юг"))
            j.commit(Draft(kind=0,wallet="card",amount="40",label="Тара",business=true,tags="Заказ"))
            j.commit(Draft(kind=1,wallet="card",amount="90",label="Подарок"))
        }
        click("Настройки")
        tapBatch("Отчёты")
        tapBatch("Раздел · Бизнес")
        tapBatch("Деньги")
        revealBatch("Всего · Расходы · 590,00 ₽")
        tapBatch("Счёт отчёта · Все счета")
        tapBatch("Карта · RUB")
        tapBatch("Назначение · Все операции")
        tapBatch("ИП")
        revealBatch("Всего · Расходы · 390,00 ₽")
        tapBatch("Метка операции · Все метки")
        tapBatch("«Юг»")
        revealBatch("Движения по отбору · Карта · -350,00 ₽")
        revealBatch("На конец · 9500,00 RUB")
        ui.onNodeWithText("Всего 0,00 USD").assertDoesNotExist()
        tapBatch("Всего · Расходы · 350,00 ₽")
        revealBatch("Расшифровка · 350,00 ₽")
        ui.onNodeWithText("Доставка",substring=true).assertExists()
        ui.onNodeWithText("Тара",substring=true).assertDoesNotExist()
        tapBatch("Назад")
        revealBatch("Счёт отчёта · Карта · RUB")
        revealBatch("Метка операции · «Юг»")
        tapBatch("Назначение · ИП")
        tapBatch("Личные")
        revealBatch("По этому отбору движений нет.")
        revealBatch("На конец · 9500,00 RUB")
        tapBatch("Сбросить отбор денег")
        revealBatch("Всего · Расходы · 590,00 ₽")
        revealBatch("Всего 0,00 USD")
        revealBatch("Всего · Поступления · 90,00 ₽")
    }

    @Test fun walletReportKeepsCurrencyAndTransferLegOnReturn() {
        val db=(ui.activity.application as PilotApplication).db
        kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            db.journal().commit(Draft(kind=2,wallet="card",target="cash",amount="8300",received="100",fee="5"))
        }
        fun find(label:String) {
            ui.waitUntil(15000) {ui.onAllNodesWithText(label).fetchSemanticsNodes().size==1}
        }
        fun tap(label:String) {
            find(label)
            ui.onNodeWithText(label).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        }
        fun show(label:String) {
            find(label)
            ui.onNodeWithText(label).assertExists()
        }
        click("Настройки")
        tap("Отчёты")
        tap("Раздел · Бизнес")
        tap("Деньги")
        show("Всего 1695,00 RUB")
        show("Всего 100,00 USD")
        val deposit="Движения · Наличные · 8300,00 ₽"
        show(deposit)
        tap(deposit)
        awaitText("Расшифровка · 8300,00 ₽")
        ui.onNodeWithText("100,00 USD",substring=true).assertExists()
        tap("Назад")
        find("Раздел · Деньги")
        show("Всего 100,00 USD")
    }
    @Test fun warehouseReportReturnsToSelectedMethodAndRoll() {
        val db=(ui.activity.application as PilotApplication).db
        val day=java.time.LocalDate.now().toString()
        kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            db.catalogDao().seed()
            db.catalogDao().createVariant(Variant("v","film",1,"Полотно","295","кг"),mapOf("material" to "ПВД","width" to "20","gauge" to "80"))
            val dao=db.stockDao()
            dao.savePlace(Place("s","Ангар"))
            dao.receive("opening","v","s",day,"Партия",START_STOCK,listOf(Intake("10",180000)))
        }
        fun tap(label:String) {
            ui.waitUntil(15000) {ui.onAllNodesWithText(label).fetchSemanticsNodes().size==1}
            ui.onNodeWithText(label).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        }
        click("Настройки")
        tap("Отчёты")
        tap("Раздел · Бизнес")
        tap("Склад")
        tap("Оценка · По экземпляру")
        tap("FIFO")
        tap("Рассчитать")
        tap("Сортировка · Как в отчёте")
        tap("По сумме")
        tap("Изменение стоимости запасов · 0,00 ₽")
        val basis="По экземпляру · 1800,00 ₽ → FIFO · 1800,00 ₽"
        tap(dateLabel(day)+" · Полотно · Ангар · 0,00 ₽\n"+basis)
        ui.onNodeWithText(basis).assertExists()
        tap("Движения · 1")
        ui.onNodeWithText("0 → 10 кг",substring=true).assertExists()
        tap("Назад")
        ui.onNodeWithText("Расшифровка · 0,00 ₽").assertExists()
        tap("Назад")
        ui.onNodeWithText("Сортировка · По сумме").assertExists()
        tap("Поступления · 1800,00 ₽")
        val receipt=kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            db.analytics().stockTurnover(day,day,"FIFO").incoming.single()
        }
        tap(dateLabel(day)+" · "+receipt.title+" · 1800,00 ₽")
        ui.waitUntil(15000) {ui.onAllNodesWithText("Движение "+receipt.stockMove).fetchSemanticsNodes().size==1}
        ui.onNodeWithText("Количество · 0 → 10 кг").assertExists()
        tap("Назад")
        tap("Назад")
        val item="Полотно · Ангар · 1800,00 ₽"
        tap(item)
        tap("Как получилась стоимость FIFO")
        ui.waitUntil(15000) {ui.onAllNodesWithText("Состав остатка по FIFO").fetchSemanticsNodes().size==1}
        ui.onNodeWithText(dateLabel(day)+" · 10 кг · 1800,00 ₽").assertExists()
        tap("Скрыть расчёт FIFO")
        tap("Движения · 1")
        ui.onNodeWithText("0 → 10 кг",substring=true).assertExists()
        tap("Назад")
        ui.onNodeWithText("Расшифровка · 1800,00 ₽").assertExists()
        tap("Назад")
        ui.onNodeWithText("Оценка · FIFO").assertExists()
        ui.onNodeWithText("Раздел · Склад").assertExists()
        ui.onNodeWithText("Сортировка · По сумме").assertExists()
        ui.waitUntil(15000) {ui.onAllNodesWithText(item).fetchSemanticsNodes().size==1}
        ui.onNodeWithText(item).assertExists()
    }
    @Test fun warehouseReturnPreviewRestoresTwoRowsAndShowsLaterConflict() {
        val db=(ui.activity.application as PilotApplication).db
        val day=java.time.LocalDate.now().toString()
        val ids=kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            val c=db.catalogDao()
            c.seed()
            c.createVariant(Variant("v","tape",1,"Скотч","20","шт"),emptyMap())
            val dao=db.stockDao()
            dao.savePlace(Place("s","Ангар"))
            val items=dao.receive("a","v","s",day,"",START_STOCK,
                listOf(Intake("6",600L),Intake("8",800L),Intake("10",1000L),Intake("12",1200L)))
            dao.issue("first","s",day,SHIP,mapOf(items[0] to "2",items[1] to "3"),"Отправка")
            dao.issue("second","s",day,USE,mapOf(items[2] to "1",items[3] to "1"))
            dao.issue("third","s",day,USE,mapOf(items[3] to "1"))
            items
        }
        fun ready(label:String) {
            ui.waitUntil(15000) {ui.onAllNodesWithText(label).fetchSemanticsNodes().size==1}
        }
        fun tap(label:String) {
            ready(label)
            ui.onNodeWithText(label).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        }
        click("Настройки")
        tap("Склад")
        val product=hasText("Скотч") and hasClickAction()
        ui.waitUntil(15000) {ui.onAllNodes(product).fetchSemanticsNodes().size==1}
        ui.onNode(product).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        tap("История · "+ids[2].take(8))
        tap("Отменить последнее выбытие")
        ready("Отмена недоступна. Есть последующие движения по позициям · 1")
        ui.onNodeWithText("Вернуть").assertDoesNotExist()
        tap("Закрыть")
        tap("Назад")
        tap("История · "+ids[0].take(8))
        tap("Отменить последнее выбытие")
        ready("К возврату · 5 шт")
        ready("Стоимость по экземплярам · 5,00 ₽")
        ready("4 → 6 шт · 2,00 ₽")
        ready("5 → 8 шт · 3,00 ₽")
        tap("Вернуть")
        ready("История · "+ids[1].take(8))
        tap("История · "+ids[1].take(8))
        ready(dateLabel(day)+" · Отмена выбытия")
        ui.onNodeWithText("Отменить последнее выбытие").assertDoesNotExist()
        kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            check(db.stockDao().actionRows("reverse/first").size==2)
            check(db.stockDao().actionRows("reverse/second").isEmpty())
        }
    }

    @Test fun receiptFromStockReturnsToSameUnitHistory() {
        val db=(ui.activity.application as PilotApplication).db
        val id=kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            db.catalogDao().seed()
            db.catalogDao().createVariant(Variant("v","film",1,"Лента","25","кг"),mapOf("material" to "ПВД","width" to "20","gauge" to "80"))
            db.stockDao().savePlace(Place("s","Ангар"))
            db.tradeDao().saveParty(Party("p","Поставщик ленты"))
            Purchases(db).receive(Purchase("receipt",1,"p",null,"s",java.time.LocalDate.now().toString(),0),
                listOf(PurchasePart("v",listOf("10"),12000L,batch="Тест")))
            db.stockDao().items().single().id
        }
        fun tap(label:String) {
            ui.waitUntil(15000) {ui.onAllNodesWithText(label).fetchSemanticsNodes().size==1}
            ui.onNodeWithText(label).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        }
        click("Настройки")
        tap("Склад")
        tap("Лента")
        tap("История · "+id.take(8))
        tap("Открыть закупку")
        ui.waitUntil(15000) {ui.onAllNodesWithText("Поставщик ленты").fetchSemanticsNodes().isNotEmpty()}
        tap("Назад")
        ui.waitUntil(15000) {ui.onAllNodesWithText("№ "+id).fetchSemanticsNodes().size==1}
        ui.onNodeWithText("Партия · Тест").assertExists()
    }

    @Test fun moveSelectedRollOnScreenAndReadItsRoute() {
        val db=(ui.activity.application as PilotApplication).db
        val day=java.time.LocalDate.now().toString()
        val id=kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            db.catalogDao().seed()
            db.catalogDao().createVariant(Variant("f","film",1,"Лента","295","кг"),
                mapOf("material" to "ПВД","width" to "20","gauge" to "80"))
            val dao=db.stockDao()
            dao.savePlace(Place("s","Ангар"))
            dao.savePlace(Place("h","Дом"))
            dao.receive("receipt","f","s",day,"",START_STOCK,listOf(Intake("5",10000))).single()
        }
        click("Настройки")
        tapBatch("Склад")
        tapBatch("Лента")
        tapBatch("Выбрать все")
        tapBatch("Переместить на другой склад")
        revealBatch("Экземпляров · 1 · всего 5 кг")
        ui.onNodeWithText("Записать перемещение").assertIsNotEnabled()
        toggleBatch(0)
        tapBatch("Записать перемещение")
        revealBatch("Место · Дом")
        tapBatch("Лента")
        tapBatch("История · "+id.take(8))
        revealBatch("Ангар → Дом · 5 кг")
        kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            check(db.stockDao().moves().count {it.reason==RELOCATE}==1)
            check(db.stockDao().items().single().id==id)
        }
    }

    @Test fun stockRangeSurvivesNavigationAndCustomerPriceResets() {
        val db=(ui.activity.application as PilotApplication).db
        val day=java.time.LocalDate.now().toString()
        kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            db.tradeDao().saveParty(Party("client","Точка",customer=true))
            db.catalogDao().seed()
            db.catalogDao().createVariant(Variant("f","film",1,"Рукав","295","кг"),
                mapOf("material" to "ПВД","width" to "20","gauge" to "80"))
            db.stockDao().savePlace(Place("s","Склад образцов"))
            db.stockDao().receive("r","f","s",day,"",START_STOCK,listOf(Intake("5"),Intake("4,7")))
            Sales(db).create(Deal("a","client",day),listOf(Sold("a","f","1","250","кг")))
        }
        fun tap(label:String) {
            val button=hasText(label) and hasClickAction()
            ui.waitUntil(15000) {ui.onAllNodes(button).fetchSemanticsNodes().size==1}
            ui.onNode(button).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        }
        click("Настройки")
        tap("Склад")
        tap("Свойства и остаток")
        ui.onNode(hasText("Остаток от") and hasSetTextAction()).performTextReplacement("5")
        tap("Рукав")
        tap("Выбрать все")
        tap("Цена для клиента · Из каталога")
        tap("Точка · client")
        ui.waitUntil(15000) {ui.onAllNodesWithText("1250,00 ₽",substring=true).fetchSemanticsNodes().size==1}
        ui.onNodeWithText("4,7 кг",substring=true).assertDoesNotExist()
        tap("Назад")
        tap("Рукав")
        tap("Выбрать все")
        ui.waitUntil(15000) {ui.onAllNodesWithText("1475,00 ₽",substring=true).fetchSemanticsNodes().size==1}
        ui.onNodeWithText("1250,00 ₽",substring=true).assertDoesNotExist()
    }

    @Test fun selectWholeUnitsAndReviewBeforeDelivery() {
        val db=(ui.activity.application as PilotApplication).db
        val ids=kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            db.tradeDao().saveParty(Party("customer","Магазин",city="Город",customer=true))
            db.catalogDao().seed()
            db.catalogDao().createVariant(Variant("f","film",1,"Рукав","295","кг"),mapOf("material" to "ПВД","width" to "20","gauge" to "80"))
            val stock=db.stockDao()
            stock.savePlace(Place("s","Ангар"))
            stock.receive("r","f","s",java.time.LocalDate.now().toString(),"",START_STOCK,listOf(Intake("5",100000),Intake("5",100000),Intake("4,7",94000)))
        }
        fun tap(label:String) {
            ui.waitUntil(15000) {ui.onAllNodesWithText(label).fetchSemanticsNodes().size==1}
            ui.onNodeWithText(label).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        }
        click("Настройки")
        tap("Продажи и услуги")
        tap("Магазин · Город")
        tap("Прямая продажа")
        tap("Выбрать экземпляры · 3")
        ui.onNodeWithText("Добавить строку").assertIsNotEnabled()
        ui.onNodeWithText("Количество, кг").assertDoesNotExist()
        tap("Ангар · 5 кг · "+ids[0].take(6))
        tap("Ангар · 4,7 кг · "+ids[2].take(6))
        ui.onNodeWithText("Выбрано 2 экз. · 9,7 кг · 2861,50 ₽").assertExists()
        tap("Добавить строку")
        tap("Взять вес товаров · 9,7 кг")
        tap("Открыть продажу")
        tap("Отгрузить")
        ui.onNodeWithText("Рукав · выбрано 9,7 кг").assertExists()
        tap("Подтвердить отгрузку")
        ui.waitUntil(15000) {ui.onAllNodesWithText("Полная оплата · ожидается").fetchSemanticsNodes().size==1}
        kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            val s=db.salesState()
            check(s.stock.active().single().item.id==ids[1])
            val d=s.data.deals.single()
            check(d.kg=="9,7" && s.result(d).due==286150L)
        }
    }

    @Test fun orderShortageStartsLinkedProductionWithoutReducingStock() {
        val db=(ui.activity.application as PilotApplication).db
        kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            val catalog=db.catalogDao()
            catalog.seed()
            catalog.createVariant(Variant("kit","pack",1,"Набор","99","шт"),emptyMap())
            catalog.createVariant(Variant("part","cap",1,"Деталь","5","шт"),emptyMap())
            val dao=db.stockDao()
            dao.savePlace(Place("s","Ангар"))
            val day=java.time.LocalDate.now().toString()
            dao.receive("ready","kit","s",day,"",START_STOCK,listOf(Intake("4",800)))
            dao.receive("pieces","part","s",day,"",START_STOCK,listOf(Intake("50",5000)))
            val plan=ProcessPlan(Recipe("kit",0,"Сборка набора"),listOf(
                Rule(role=STAGE,name="Сборка"),Rule(role=INPUT,name="Деталь",unit="шт",variant="part",formula="2"),
                Rule(role=OUTPUT,name="Набор",unit="шт",variant="kit",formula="1")))
            db.recipeDao().save(plan,dao.snapshot(catalog.catalog()),"s","1",false)
            db.tradeDao().saveParty(Party("client","Покупатель",city="Город",customer=true))
        }
        fun tap(label:String) {
            try {
                ui.waitUntil(15000) {ui.onAllNodesWithText(label).fetchSemanticsNodes().size==1}
            } catch(e:ComposeTimeoutException) {throw AssertionError("Missing test control: "+label,e)}
            ui.onNodeWithText(label).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        }
        click("Настройки")
        tap("Продажи и услуги")
        tap("Покупатель · Город")
        tap("Новый заказ")
        ui.onAllNodes(hasSetTextAction())[4].performTextReplacement("20")
        tap("Добавить строку")
        tap("Сохранить заказ")
        tap("Запланировать 16 шт")
        ui.waitUntil(15000) {ui.onAllNodesWithText("Подобран процесс по позиции заказа").fetchSemanticsNodes().size==1}
        tap("Выбрать другой процесс")
        ui.onNodeWithText("Выпускают позицию заказа").assertExists()
        tap("Сборка набора · версия 1")
        ui.waitUntil(15000) {ui.onAllNodesWithText("Проверить потребность").fetchSemanticsNodes().size==1}
        ui.onAllNodes(hasSetTextAction())[2].performTextReplacement("15")
        tap("Проверить потребность")
        ui.onNodeWithText("Запустить производство").assertIsNotEnabled()
        ui.onNodeWithText("Подтверждаю отличие от потребности заказа").assertExists()
        tap("Назад")
        ui.onAllNodes(hasSetTextAction())[2].performTextReplacement("16")
        tap("Проверить потребность")
        ui.onNodeWithText("Запустить производство").assertIsEnabled()
        ui.onNodeWithText("32 шт").assertExists()
        tap("Запустить производство")
        tap("Пауза")
        ui.waitUntil(15000) {ui.onAllNodesWithText("Продолжить").fetchSemanticsNodes().size==1}
        kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            val s=db.salesState()
            val b=s.shop.batches.single()
            check(b.orderRef==s.data.orders.single().id && b.qty=="16" && b.state==PAUSED)
            check(s.shop.plans.single {it.role==INPUT}.need=="32")
            check(s.stock.active().map {it.quantity.label()}==listOf("4","50"))
        }
    }

    @Test fun cashBalanceBreakdownRetainsQueryAndOrderAfterOpeningTheFee() {
        val db=(ui.activity.application as PilotApplication).db
        val day=java.time.LocalDate.now().toString()
        kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            db.journal().commit(Draft(kind=2,wallet="card",target="cash",amount="8300",received="100",fee="5",day=day))
        }
        fun showRow(label:String) {
            ui.waitUntil(15000) {ui.onAllNodesWithText(label).fetchSemanticsNodes().size==1}
            // The on-device gesture probe separately verifies scrolling and
            // visibility. This test exercises the filter and navigation state.
            ui.onNodeWithText(label).assertExists()
        }
        fun tap(label:String) {
            showRow(label)
            ui.onNodeWithText(label).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        }
        click("Настройки")
        tap("Отчёты")
        tap("Раздел · Бизнес")
        tap("Деньги")
        tap("На конец · 1695,00 RUB")
        awaitText("Расшифровка · 1695,00 ₽")
        ui.onNodeWithText("До операций · Карта · 10000,00 RUB",substring=true).assertExists()
        tap("Порядок · Как в отчёте")
        tap("По возрастанию суммы")
        type(0,"комисс")
        showRow("Отобрано 1 из 3 · -5,00 ₽")
        ui.onNodeWithText("Комиссия",substring=true,ignoreCase=false)
            .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        awaitText(dateLabel(day)+" · -5,00 ₽")
        tap("Назад")
        showRow("Порядок · По возрастанию суммы")
        showRow("Отобрано 1 из 3 · -5,00 ₽")
        tap("Назад")
        tap("Всего 100,00 USD")
        awaitText("Расшифровка · 8300,00 ₽")
        ui.onNodeWithText("До операций · Наличные · 0,00 USD",substring=true).assertExists()
        showRow("Порядок · Как в отчёте")
    }

    @Test fun receivedAttachmentUsesSelectedBytesAndLeavesScheduleAndJournalIntact() {
        val app=ui.activity.application as PilotApplication
        val prefs=app.getSharedPreferences("schedule",android.content.Context.MODE_PRIVATE)
        val plan=MailPlan(app)
        kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            val original=app.db.exportAll()
            val code=JournalBackup.recoveryCode()
            val received=FullBackup.seal(original,code)
            val digest=java.util.Base64.getEncoder().encodeToString(
                java.security.MessageDigest.getInstance("SHA-256").digest(received))
            suspend fun checkFile(bytes:ByteArray,key:String)=plan.reviewAttachment(bytes,key,"").message
            val noHistory=checkFile(received,code)
            check("нет контрольных сумм" in noHistory && "Таблицы совпадают" in noHistory)
            check(prefs.edit().putString("digest_2024-02-05",digest)
                .putString("copy_2024-02-05","queue:example").commit())
            val queue=prefs.all.toMap()
            val verified=checkFile(received,code)
            check("неделю с 05.02.2024" in verified && code !in verified)
            val different=FullBackup.seal(original,code)
            check("Совпадений с сохранёнными" in checkFile(different,code))
            val bad=received.copyOf(received.size-1)
            check(runCatching {checkFile(bad,code)}.exceptionOrNull() is ImportIssue)
            check(runCatching {checkFile(received,JournalBackup.recoveryCode())}.exceptionOrNull() is ImportIssue)
            check(runCatching {checkFile(received,"")}.exceptionOrNull() is ImportIssue)
            check(prefs.all==queue && app.db.exportAll().sheets==original.sheets)
        }
    }

    @Test fun backupFromAnotherPhoneUsesOnlyTheVerifiedBytesBeforePreview() {
        val app=ui.activity.application as PilotApplication
        val key=JournalBackup.recoveryCode()
        kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            val before=app.db.exportAll()
            val source=FullBackup.seal(before,key)
            val hex=backupDigest(source)
            val pasted=hex.uppercase().chunked(8).joinToString(" \n")
            val receipt=MailPlan(app).reviewAttachment(source,key,pasted)
            check(receipt.digest==hex && "нет контрольных сумм" in receipt.message)
            val another=FullBackup.seal(before,key)
            check(another.size==source.size && another.contentEquals(source).not())
            val error=runCatching {openBackupFile(another,key,receipt.digest)}.exceptionOrNull()
            check(error is ImportIssue && "Выбран другой файл" in error.detail)
            check(openBackupFile(source,key,receipt.digest).snapshot==before)
            check(openBackupFile(another,key,"").snapshot==before)
            check(runCatching {openBackupFile(source,key," ")}.isFailure)
            check(runCatching {openBackupFile(source,key,"f".repeat(63))}.isFailure)
            check(app.db.exportAll().sheets==before.sheets)
        }
    }

    @Test fun attachmentPickerRejectsAnotherFileAfterRecreationAndAllowsExplicitReset() {
        val app=ui.activity.application as PilotApplication
        val key=JournalBackup.recoveryCode()
        fun snapshot()=kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {app.db.exportAll()}
        val before=snapshot()
        val first=FullBackup.seal(before,key)
        val path=java.io.File(app.cacheDir,"training-attachment.fsb")
        fun tap(label:String) {
            awaitText(label)
            ui.onNodeWithText(label).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        }
        fun enter() {
            ui.onNode(hasSetTextAction() and hasText("Ключ восстановления")).performTextReplacement(key)
        }
        fun pick(action:String,bytes:ByteArray?) {
            enter()
            tap(action)
            val activity=ui.activity
            ui.runOnIdle {
                val request=org.robolectric.Shadows.shadowOf(activity).nextStartedActivityForResult
                check(request.intent.action==android.content.Intent.ACTION_OPEN_DOCUMENT)
                val result=if(bytes==null) android.app.Activity.RESULT_CANCELED else android.app.Activity.RESULT_OK
                val data=if(bytes==null) null else {
                    path.writeBytes(bytes)
                    android.content.Intent().setData(android.net.Uri.fromFile(path))
                }
                check(activity.activityResultRegistry.dispatchResult(request.requestCode,result,data))
            }
        }
        try {
            click("Настройки")
            tap("Excel, PDF и полная копия")
            val restore="Проверить копию"
            val review="Проверить вложение без замены"
            pick(review,first)
            val pinned="Проверено вложение · SHA-256"
            awaitText(pinned)
            ui.onNodeWithText(restore).assertIsNotEnabled()
            ui.activityRule.scenario.recreate()
            unlock()
            awaitText(pinned)
            ui.onNodeWithText(restore).assertIsNotEnabled()
            pick(restore,FullBackup.seal(before,key))
            awaitText("Выбран другой файл. Контрольная сумма не совпадает. Журнал не изменён.")
            ui.onNodeWithText("Подтвердить замену").assertDoesNotExist()
            ui.onNodeWithText(restore).assertIsNotEnabled()
            pick(restore,null)
            awaitText("Выбор отменён")
            ui.onNodeWithText(restore).assertIsNotEnabled()
            tap("Выбрать другую копию")
            ui.onNodeWithText(pinned).assertDoesNotExist()
            tap("Сверить SHA-256 со старым телефоном")
            enter()
            ui.onNodeWithText(restore).assertIsNotEnabled()
            ui.onNode(hasSetTextAction() and hasText("SHA-256 исходного файла")).performTextReplacement(backupDigest(first))
            ui.onNodeWithText(restore).assertIsEnabled()
            pick(restore,first)
            awaitText("Полное совпадение, загрузка не требуется")
            check(snapshot().sheets==before.sheets)
        } finally {path.delete()}
    }

    @Test fun attachmentReviewUsesSeparateReadOnlyActionAndRequiresKey() {
        click("Настройки")
        awaitText("Excel, PDF и полная копия")
        ui.onNodeWithText("Excel, PDF и полная копия").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        val action="Проверить вложение без замены"
        awaitText(action)
        ui.onNodeWithText(action).assertIsNotEnabled()
        ui.onNode(hasSetTextAction() and hasText("Ключ восстановления")).performTextReplacement("a".repeat(43))
        ui.onNodeWithText(action).assertIsEnabled()
        ui.onNodeWithText("Подтвердить замену").assertDoesNotExist()
        ui.onNodeWithText("Выгрузить полную книгу").assertIsNotEnabled()
    }

    @Test fun localRehearsalWithoutExportConsentOrSavedKey() {
        val db=(ui.activity.application as PilotApplication).db
        fun snapshot()=kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {db.exportAll().sheets}
        val before=snapshot()
        fun tap(label:String) {
            ui.waitUntil(15000) {ui.onAllNodesWithText(label).fetchSemanticsNodes().size==1}
            ui.onNodeWithText(label).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        }
        click("Настройки")
        tap("Excel, PDF и полная копия")
        tap("Сверить смену периодов")
        ui.waitUntil(30000) {ui.onAllNodesWithText("Сверка периодов прошла",substring=true).fetchSemanticsNodes().size==1}
        ui.onNodeWithText("Полный расчёт ·",substring=true).assertExists()
        ui.onNodeWithText("По индексу ·",substring=true).assertExists()
        ui.onNodeWithText("Выгрузить полную книгу").assertIsNotEnabled()
        check(snapshot()==before)
        tap("Проверить отчёты и восстановление")
        ui.waitUntil(30000) {ui.onAllNodesWithText("Пробное восстановление прошло",substring=true).fetchSemanticsNodes().size==1}
        ui.onNodeWithText("Копия не сохранена",substring=true).assertExists()
        ui.onNodeWithText("Выгрузить полную книгу").assertIsNotEnabled()
        check(snapshot()==before)
    }

    private fun prepareBatch() {
        val db=(ui.activity.application as PilotApplication).db
        kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            val cat=db.catalogDao()
            cat.seed()
            for(id in listOf("raw","done")) cat.createVariant(Variant(id,"pack",1,id,"","шт"),emptyMap())
            val stock=db.stockDao()
            stock.savePlace(Place("s","Цех"))
            stock.receive("supply","raw","s","2026-03-29","",START_STOCK,listOf(Intake("2",1000)))
            val rules=listOf(Rule(role=STAGE,name="Сборка"),
                Rule(role=INPUT,name="Сырьё",unit="шт",variant="raw",formula="2"),
                Rule(role=OUTPUT,name="Изделие",unit="шт",variant="done",formula="1"))
            db.recipeDao().save(ProcessPlan(Recipe("p",0,"Моя сборка"),rules),stock.snapshot(cat.catalog()),"s","1",false)
            Workshop(db).start(Production("batch","p",1,"1","s","s"))
        }
    }

    private fun revealBatch(label:String) {
        ui.waitUntil(15000) {ui.onAllNodesWithText(label).fetchSemanticsNodes().size==1}
        // The device path tests physical gestures and keyboard visibility.
        // This dispatcher drives form state, including off-screen controls.
        ui.onNodeWithText(label).assertExists()
    }

    private fun tapBatch(label:String) {
        revealBatch(label)
        ui.onNodeWithText(label).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
    }

    private fun toggleBatch(i:Int) {
        ui.onAllNodes(isToggleable())[i].performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
    }
    private fun reachCompletionForm() {
        prepareBatch()
        click("Настройки")
        tapBatch("Производство")
        tapBatch("Работы и выпуск")
        tapBatch("Моя сборка · 1 · batch · В работе")
        tapBatch("Завершить этап")
        awaitText("Фактический расход")
        toggleBatch(1)
        awaitText("Расход 2 · остаток 0 шт")
    }

    @Test fun openMaterialDrillDownHidesTheLaterLossAndReturnsToTheSamePeriod() {
        prepareBatch()
        val db=(ui.activity.application as PilotApplication).db
        val source=kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            val batch=db.workshopDao().batches().single()
            val raw=db.stockDao().items().single().id
            val loss=Completion("gap",batch.id,1,"2026-04-04",700,"Апрельский брак",totalLoss=true)
            Workshop(db).finish(batch,loss,listOf(Usage(loss.id,raw,"2")),emptyList(),"2026-03-31")
            db.analytics().materialPeriod("2026-03-01","2026-03-31",methods.first()).closing.single()
        }
        fun period(first:String,last:String) {
            listOf(first,last).forEachIndexed {index,value->
                ui.onAllNodes(hasSetTextAction())[index]
                    .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.SetText) {enter->
                        check(enter(androidx.compose.ui.text.AnnotatedString(value)))
                    }
                ui.mainClock.advanceTimeBy(100)
            }
            tapBatch("Рассчитать")
        }
        click("Настройки")
        tapBatch("Отчёты")
        tapBatch("Раздел · Бизнес")
        tapBatch("Производство")
        period("01.03.2026","31.03.2026")
        tapBatch("Сырьё до закрытия этапа · 10,00 ₽")
        tapBatch("31.03.2026 · "+source.title+" · 10,00 ₽")
        revealBatch("Списание 31.03.2026 · 2 → 0 шт")
        revealBatch("На конец периода этап не закрыт. На прибыль это списание пока не влияет.")
        ui.onNodeWithText("Апрельский брак").assertDoesNotExist()
        ui.onNodeWithText("04.04.2026",substring=true).assertDoesNotExist()
        tapBatch("Назад")
        revealBatch("Расшифровка · 10,00 ₽")
        tapBatch("Назад")
        revealBatch("Списано сырья за период · 10,00 ₽")
        period("01.04.2026","04.04.2026")
        revealBatch("Влияние потерь на прибыль · "+rubles(-1700L))
        tapBatch("Сырьё на начало периода · 10,00 ₽")
        tapBatch("31.03.2026 · "+source.title.substringBefore(" · без влияния")+" · 10,00 ₽")
        revealBatch("Апрельский брак")
        revealBatch("Материалы и прямые затраты · 17,00 ₽")
        revealBatch("Источник · Начальный остаток · 29.03.2026")
        repeat(2) {tapBatch("Назад")}
        tapBatch("Из чего сложилась стоимость")
        tapBatch("Источник сырья")
        revealBatch("Источник · Начальный остаток · 29.03.2026")
        tapBatch("Скрыть источник")
        revealBatch("Источник сырья")
        ui.onNodeWithText("Источник · Начальный остаток · 29.03.2026").assertDoesNotExist()
        tapBatch("Назад")
        revealBatch("Настройки")
    }

    @Test fun lossFormChecksEarlierIssueDateBeforePosting() {
        val db=(ui.activity.application as PilotApplication).db
        reachCompletionForm()
        toggleBatch(3)
        revealBatch("Дата расхода сырья · если раньше")
        fun enterField(index:Int,value:String) {
            ui.onAllNodes(hasSetTextAction())[index].assertExists()
                .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.SetText) {enter->
                    check(enter(androidx.compose.ui.text.AnnotatedString(value)))
                }
        }
        enterField(0,dateLabel("2026-04-04"))
        enterField(3,dateLabel("2026-04-05"))
        enterField(5,"Сверка")
        tapBatch("Проверить и провести")
        revealBatch("Дата расхода должна совпадать с датой этапа или предшествовать подтверждению полной потери.")
        tapBatch("Вернуться")
        enterField(3,dateLabel("2026-03-31"))
        tapBatch("Проверить и провести")
        revealBatch(lossDates("2026-03-31","2026-04-04"))
        tapBatch("Провести")
        revealBatch("Исправить последний проведённый этап")
        kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            check(db.workshopDao().finished().single().day=="2026-04-04")
            check(db.stockDao().moves().single {it.reason==USE}.day=="2026-03-31")
        }
    }

    @Test fun inspectProductionRetainsExtrasAfterLossToggleAndBack() {
        val db=(ui.activity.application as PilotApplication).db
        reachCompletionForm()
        // Set the amount without keeping the keyboard open while the field
        // is hidden and restored. The device test uses keyboard input.
        ui.onAllNodes(hasSetTextAction())[5].assertExists()
            .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.SetText) {enter->
                check(enter(androidx.compose.ui.text.AnnotatedString("7,50")))
            }
        toggleBatch(3)
        ui.onNodeWithText("Доплаты за отдельные изделия",substring=true).assertExists()
        toggleBatch(3)
        revealBatch("7,50")
        tapBatch("Назад")
        tapBatch("Продолжить ввод")
        tapBatch("Проверить и провести")
        revealBatch("Себестоимость выпуска · 17,50 ₽")
        tapBatch("Вернуться")
        revealBatch("7,50")
        tapBatch("Проверить и провести")
        tapBatch("Провести")
        revealBatch("Исправить последний проведённый этап")
        kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            check(db.workshopDao().finished().size==1)
            check(db.stockDao().snapshot(db.catalogDao().catalog()).active().single().remainingCost==1750L)
        }
    }

    @Test fun boxedPriceIsConsistentFromQuoteToShipment() {
        val db=(ui.activity.application as PilotApplication).db
        val day=java.time.LocalDate.now().toString()
        val item=kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            db.tradeDao().saveParty(Party("buyer","Киоск",city="Город",customer=true))
            val catalog=db.catalogDao()
            catalog.seed()
            catalog.addUnit(Measure("коробка","Количество","100",0))
            val v=Variant("goods","pack",1,"Упаковка","354","коробка")
            catalog.createVariant(v,emptyMap())
            val stock=db.stockDao()
            stock.savePlace(Place("s","Склад"))
            val id=stock.receive("r",v.id,"s",day,"",START_STOCK,listOf(Intake("249",24900))).single()
            val book=stock.snapshot(catalog.catalog())
            check(book.quote(v,book.active()).second==88146L)
            id
        }
        fun reveal(label:String) {
            ui.waitUntil(15000) {ui.onAllNodesWithText(label).fetchSemanticsNodes().size==1}
            val node=ui.onNodeWithText(label)
            // Advance the Compose test clock between bounded scroll gestures.
            // A synchronous scroll-to loop can stall on StandardTestDispatcher.
            for(step in 0 until 16) {
                if(node.isDisplayed()) break
                ui.onNode(hasScrollAction() and hasAnyDescendant(hasText(label)))
                    .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.ScrollBy) {
                        it(0f,320f)
                    }
                ui.mainClock.advanceTimeBy(200)
            }
            node.assertIsDisplayed()
        }
        fun tap(label:String) {
            reveal(label)
            ui.onNodeWithText(label).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        }
        click("Настройки")
        tap("Продажи и услуги")
        tap("Киоск · Город")
        tap("Прямая продажа")
        tap("Переключить на · коробка")
        ui.onAllNodes(hasSetTextAction())[3].performTextReplacement("0,5")
        ui.onNodeWithText("Добавить строку").assertIsNotEnabled()
        ui.onAllNodes(hasSetTextAction())[3].performTextReplacement("2")
        reveal("К отгрузке · 200 шт")
        tap("Переключить на · шт")
        ui.onAllNodes(hasSetTextAction())[3].assertTextContains("200")
        tap("Переключить на · коробка")
        reveal("По каталогу · 354 ₽/коробка · 708,00 ₽")
        tap("Добавить строку")
        reveal("Указано строк 1 · 708,00 ₽")
        tap("Открыть продажу")
        reveal("Отгрузить")
        kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            val s=db.salesState()
            val d=s.data.deals.single()
            val line=s.sold(d.id).single()
            check(line.quantity=="200" && line.unit=="шт" && line.price=="3,54")
            check(s.result(d).due==70800L)
            Sales(db).deliver(Handover("shipment",d.id,day,"s"),mapOf(item to line.quantity))
            val after=db.salesState()
            check(after.pending(line).signum()==0)
            check(after.stock.active().single().quantity.label()=="49")
            check(after.stock.quote(after.trade.item(line.variant),after.stock.active()).second==17346L)
        }
    }

    @Test fun maturityDialogSeparatesAccruedInterestFromTheActualReturn() {
        val db=(ui.activity.application as PilotApplication).db
        val c=Contract("card",1,DEPOSIT,"out","2024-01-30","2024-01-31",
            "30.01.2024 31.01.2024 10",calendar=365,capitalise=true)
        kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            val dao=db.journal()
            dao.addWallet(Wallet("out","Получатель","RUB",0,c.start))
            dao.saveContract(c)
            dao.settle("card",1,c.end,c.end,500,0,"Фактические проценты")
        }
        click("Настройки")
        tapBatch("Банковские продукты")
        tapBatch("Закрыть вклад")
        revealBatch("Подтверждено процентов к дате возврата · 5,00 RUB")
        revealBatch("Перевод на счёт «Получатель» · 10005,00 RUB")
        tapBatch("Закрыть")
        // Let Compose process the Room invalidation before querying the DAO.
        // The archived deposit disappears and the next wallet becomes active.
        revealBatch("Счёт · Наличные")
        kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            val ledger=db.journal().ledger()
            check(ledger.payment("card","CLOSE")?.received==1000500L)
            check(ledger.balances["out"]==1000500L && ledger.balances["card"]==0L)
        }
    }

    @Test fun calendarHidesFutureMoneyAndOpensTheChosenCardAndPeriod() {
        val db=(ui.activity.application as PilotApplication).db
        val jan=Contract("extra",1,CREDIT,"card","2024-01-01","2024-01-31",minimumDue=32500,
            due="2024-02-05",graceAmount=70000,graceDate="2024-02-20")
        kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            val dao=db.journal()
            dao.addWallet(Wallet("extra","Вторая карта","RUB",-100000,jan.start,type=CREDIT))
            dao.saveContract(jan)
            dao.settle("extra",1,jan.end,"2024-02-06",32500,100,"")
            dao.saveContract(jan.copy(version=2,start="2024-02-01",end="2024-02-29",
                minimumDue=50000,due="2024-03-05",graceDate="2024-03-20"))
        }
        fun find(label:String) {
            ui.waitUntil(15000) {ui.onAllNodesWithText(label).fetchSemanticsNodes().size==1}
        }
        fun tap(label:String) {
            find(label)
            ui.onNodeWithText(label).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        }
        click("Настройки")
        tap("Банковские продукты")
        tap("Сроки по всем картам")
        find("Показать сроки")
        ui.onAllNodes(hasSetTextAction())[0].performTextReplacement("05.02.2024")
        tap("Показать сроки")
        find("Осталось на выбранную дату · 325,00 RUB")
        find("На 05.02.2024 не хватало 325,00 RUB")
        ui.onNodeWithText("Зачислено на 05.02.2024 · 325,00 RUB").assertDoesNotExist()
        ui.onAllNodes(hasSetTextAction())[0].performTextReplacement("06.02.2024")
        tap("Показать сроки")
        find("Зачислено на 06.02.2024 · 325,00 RUB")
        find("Осталось на выбранную дату · 0,00 RUB")
        find("На 05.02.2024 не хватало 325,00 RUB")
        find("Сумма набрана 06.02.2024 · позже срока на 1 дн.")
        tap("Вся выписка · Вторая карта · 31.01.2024")
        find("Выписка 2 из 2 · сначала новые")
        find("Зачислено по выписке · 325,00 RUB")
    }

    @Test fun cardCorrectionAndCancellationShowShortfallsBeforeCommit() {
        val dao=(ui.activity.application as PilotApplication).db.journal()
        val terms=Contract("card",1,CREDIT,"source","2024-01-01","2024-01-31",
            minimumDue=10000,due="2024-02-05",graceAmount=15000,graceDate="2024-02-10")
        kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            dao.addWallet(Wallet("source","Счёт","RUB",50000,terms.start))
            dao.saveContract(terms)
            dao.settle("card",1,terms.end,terms.due,4000,300,"Часть")
        }
        fun tap(value:String) {
            awaitText(value)
            ui.onNodeWithText(value).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        }
        awaitText("10040,00 ₽")
        tap("Погашение")
        tap("Исправить")
        awaitText("Сохранить")
        ui.onAllNodes(hasSetTextAction())[0].performTextReplacement("50")
        tap("Сохранить")
        awaitText("Обязательный платёж · не хватает к 05.02.2024 · 60,00 → 50,00 RUB")
        tap("Подтвердить")
        awaitText("10050,00 ₽")
        tap("Отменить")
        awaitText("Зачислено · 50,00 → 0,00 RUB")
        awaitText("Для льготы · не хватает к 10.02.2024 · 100,00 → 150,00 RUB")
        tap("Удалить")
        awaitText("10000,00 ₽")
        kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            check(terms.cardProgress(dao.ledger()).rows.isEmpty())
            check(dao.ledger().balances.getValue("source")==50000L)
        }
    }

    @Test fun loanCutoffIsReadOnlyAndCanRevisitPaidLateInstalments() {
        val db=(ui.activity.application as PilotApplication).db
        val c=Contract("card",1,LOAN,"source","2024-02-01","2024-02-29","29.02.2024 1500 50")
        kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            val dao=db.journal()
            dao.addWallet(Wallet("source","Источник","RUB",250000,c.start))
            dao.saveContract(c)
            for((day,value) in listOf(c.end to 60000L,"2024-03-02" to 90000L)) {
                val state=c.loanSchedule(dao.ledger()).single()
                dao.settle(c.wallet,1,state.key(value),day,value,if(day==c.end) 2000L else 3000L,
                    "Часть",reviewedLoan=state)
            }
        }
        click("Настройки")
        tapBatch("Банковские продукты")
        tapBatch("Долг по графику на дату")
        fun date(value:String) {
            ui.onNode(hasSetTextAction()).performTextReplacement(value)
            ui.mainClock.advanceTimeBy(100)
        }
        date("31.01.2024")
        ui.onNodeWithText("Сверить график").assertIsNotEnabled()
        date("01.03.2024")
        tapBatch("Сверить график")
        revealBatch("Просрочено по графику · 900,00 RUB")
        revealBatch("Проценты и комиссии · 20,00 RUB")
        revealBatch("Платежей после выбранной даты · 1. Они исключены из сверки.")
        ui.onNodeWithText("Погасить").assertDoesNotExist()
        date("02.03.2024")
        tapBatch("Сверить график")
        revealBatch("Просрочено по графику · 0,00 RUB")
        revealBatch("Основной долг по строке погашен 02.03.2024")
        revealBatch("Не хватало в срок · 900,00 RUB")
        revealBatch("Проценты и комиссии · 50,00 RUB")
        tapBatch("Назад")
        revealBatch("Осталось по строке графика · 0,00 RUB")
        kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            check(db.journal().ledger().settlements.size==2)
        }
    }

    @Test fun loanScreenOffersOnlyRemainingPrincipalAndShowsDeadlineGap() {
        val db=(ui.activity.application as PilotApplication).db
        val c=Contract("card",1,LOAN,"source","2024-02-01","2024-02-29","29.02.2024 1500 50")
        kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            db.journal().addWallet(Wallet("source","Источник","RUB",250000,c.start))
            db.journal().saveContract(c)
        }
        fun field(index:Int,text:String) {
            ui.onAllNodes(hasSetTextAction())[index].performTextReplacement(text)
            ui.mainClock.advanceTimeBy(100)
        }
        val confirm="Подтвердить по выписке"
        click("Настройки")
        tapBatch("Банковские продукты")
        tapBatch("Погасить")
        revealBatch("Остаток основного долга по графику · 1500,00 RUB")
        field(0,"29.02.2024")
        field(1,"1500,01")
        ui.onNodeWithText(confirm).assertIsNotEnabled()
        field(1,"600")
        field(2,"20")
        revealBatch("Спишется со счёта · 620,00 RUB")
        ui.onNodeWithText(confirm).assertIsNotEnabled()
        field(3,"Частично")
        tapBatch(confirm)
        tapBatch("Доплатить по графику")
        revealBatch("Остаток основного долга по графику · 900,00 RUB")
        revealBatch("Спишется со счёта · 930,00 RUB")
        field(0,"02.03.2024")
        field(3,"Доплата")
        tapBatch(confirm)
        revealBatch("Осталось по строке графика · 0,00 RUB")
        revealBatch("К 29.02.2024 не хватало по основному долгу 900,00 RUB")
        ui.onNodeWithText("Доплатить по графику").assertDoesNotExist()
    }

    @Test fun newCardPaymentRecalculatesOnDateChangeAndRequiresPartialReason() {
        val db=(ui.activity.application as PilotApplication).db
        val terms=Contract("card",1,CREDIT,"source","2024-01-01","2024-01-31",
            minimumDue=10000,due="2024-02-05",graceAmount=15000,graceDate="2024-02-10")
        kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            db.journal().addWallet(Wallet("source","Тестовый счёт","RUB",50000,"2024-02-01"))
            db.journal().saveContract(terms)
        }
        fun find(label:String) {
            ui.waitUntil(15000) {ui.onAllNodesWithText(label).fetchSemanticsNodes().size==1}
        }
        fun tap(label:String) {
            find(label)
            ui.onNodeWithText(label).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        }
        fun field(index:Int,text:String) {
            ui.onAllNodes(hasSetTextAction())[index].performTextReplacement(text)
            ui.mainClock.advanceTimeBy(100)
        }
        click("Настройки")
        tap("Банковские продукты")
        tap("Внести платёж")
        find("По плану 100,00 RUB")
        val submit="Подтвердить по выписке"
        field(0,"31.01.2024")
        find("Счета доступны с 01.02.2024")
        ui.onNodeWithText(submit).assertIsNotEnabled()
        field(0,"05.02.2024")
        field(1,"40")
        field(2,"3")
        find("Спишется с учётом комиссии · 43,00 RUB")
        find("100,00 → 60,00 RUB")
        find("150,00 → 110,00 RUB")
        field(0,"06.02.2024")
        find("100,00 → 100,00 RUB")
        find("Перевод позже срока")
        ui.onNodeWithText(submit).assertIsNotEnabled()
        field(3,"Частичное погашение")
        ui.onNodeWithText(submit).assertIsEnabled()
        tap(submit)
        find("Зачислено по выписке · 40,00 RUB")
        kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            val ledger=db.journal().ledger()
            check(ledger.balances.getValue("source")==45700L)
            check(terms.cardProgress(ledger).rows.single().fee==300L)
        }
    }

    @Test fun switchingCardStatementsKeepsPaymentWithTheChosenMonth() {
        val db=(ui.activity.application as PilotApplication).db
        val first=Contract("card",1,CREDIT,"source","2024-01-01","2024-01-31",minimumDue=32500,
            due="2024-02-05",graceAmount=70000,graceDate="2024-02-20")
        val second=first.copy(version=2,other="second",start="2024-02-01",end="2024-02-29",
            minimumDue=55000,due="2024-03-05",graceDate="2024-03-20")
        kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            val dao=db.journal()
            dao.addWallet(Wallet("source","Счёт А","RUB",100000,first.start))
            dao.addWallet(Wallet("second","Счёт Б","RUB",100000,first.start))
            dao.saveContract(first)
            dao.saveContract(second)
        }
        fun find(label:String) {
            ui.waitUntil(15000) {ui.onAllNodesWithText(label).fetchSemanticsNodes().size==1}
            ui.onNodeWithText(label).assertExists()
        }
        fun tap(label:String) {
            find(label)
            ui.onNodeWithText(label).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        }
        click("Настройки")
        tap("Банковские продукты")
        find("Откуда погашать · Счёт Б")
        tap("Предыдущая выписка")
        find("Откуда погашать · Счёт А")
        tap("Внести платёж")
        find("Списание со счёта · Счёт А")
        find("По плану 325,00 RUB")
        ui.onAllNodes(hasSetTextAction())[0].performTextReplacement("06.02.2024")
        tap("Подтвердить по выписке")
        find("Зачислено по выписке · 325,00 RUB")
        find("Разница до обязательной суммы на дату платежа · 325,00")
        find("Разница до суммы для льготы на её дату · 375,00")
        tap("Следующая выписка")
        find("Зачислено по выписке · 0,00 RUB")
        find("Откуда погашать · Счёт Б")
        kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            val ledger=db.journal().ledger()
            check(ledger.live.single().wallet=="source" && ledger.live.single().target=="card")
            check(first.cardProgress(ledger).paid()==32500L && second.cardProgress(ledger).paid()==0L)
        }
    }

    @Test fun taxDebtReportOpensPersonalPaymentsAndHidesBalancesForOneBuyer() {
        val db=(ui.activity.application as PilotApplication).db
        val day="2024-03-31"
        val bill=TaxBill("personal",1,false,regimes[3],"Сверка вклада","2024-01-01","2024-02-29",
            day,"Личное",9000L,source="Уведомление",confirmed=true)
        kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            db.tradeDao().saveParty(Party("buyer","Заказчик",supplier=false,customer=true))
            val tax=TaxBook(db)
            tax.record(bill,emptyList())
            tax.pay(SettlementInput("","2024-03-05",1250L,"card"),mapOf(bill.id to 1250L))
            tax.pay(SettlementInput("","2024-04-03",7750L,"card"),mapOf(bill.id to 7750L))
        }
        click("Настройки")
        tapBatch("Отчёты")
        tapBatch("Раздел · Бизнес")
        tapBatch("Долги")
        revealBatch("Покупатель на дату · Все")
        ui.onAllNodes(hasSetTextAction())[0].performTextReplacement("31.03.2024")
        ui.onAllNodes(hasSetTextAction())[1].performTextReplacement("31.03.2024")
        tapBatch("Рассчитать")
        revealBatch("Личные · К оплате · 77,50 ₽")
        tapBatch("Личные · В том числе срок в этот день · 77,50 ₽")
        tapBatch("31.03.2024 · Сверка вклада · "+bill.regime+" · срок 31.03.2024 · 77,50 ₽")
        revealBatch("Личное обязательство")
        revealBatch("Оплачено · 12,50 ₽")
        revealBatch("К оплате · 77,50 ₽")
        ui.onNodeWithText("03.04.2024",substring=true).assertDoesNotExist()
        tapBatch("Назад")
        revealBatch("Расшифровка · 77,50 ₽")
        tapBatch("Назад")
        revealBatch("Налоги и взносы на 31.03.2024")
        tapBatch("Покупатель на дату · Все")
        tapBatch("Заказчик")
        tapBatch("Рассчитать")
        revealBatch("Покупатели на 31.03.2024")
        ui.onNodeWithText("Налоги и взносы на 31.03.2024").assertDoesNotExist()
    }

    @Test fun loanDebtReportShowsUnlinkedTransferWithoutReducingDebtAndReturnsToSchedule() {
        val db=(ui.activity.application as PilotApplication).db
        val c=Contract("loan",1,LOAN,"card","2024-02-01","2024-02-29","29.02.2024 1500 50")
        kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            val dao=db.journal()
            dao.addWallet(Wallet("loan","Станок","RUB",-150000,c.start,type=LOAN))
            dao.saveContract(c)
            check(dao.commit(Draft(kind=2,wallet="card",target="loan",day=c.end,amount="125,25",fee="2,75")))
            check(dao.commit(Draft(kind=2,wallet="card",target="loan",day="2024-03-02",amount="50")))
        }
        click("Настройки")
        tapBatch("Отчёты")
        tapBatch("Раздел · Бизнес")
        tapBatch("Долги")
        revealBatch("Покупатель на дату · Все")
        for(i in 0..1) ui.onAllNodes(hasSetTextAction())[i]
            .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.SetText) {enter->
                check(enter(androidx.compose.ui.text.AnnotatedString("01.03.2024")))
            }
        tapBatch("Рассчитать")
        revealBatch("Станок · вне графика 125,25 RUB · переводов 1")
        tapBatch("Станок · график кредита")
        revealBatch("Остаток основного долга · 1500,00 RUB")
        revealBatch("Зачислено вне графика · 125,25 RUB")
        ui.onNodeWithText("02.03.2024 · без привязки 50,00 RUB").assertDoesNotExist()
        tapBatch("29.02.2024 · без привязки 125,25 RUB")
        revealBatch("Перевод без привязки от 29.02.2024")
        revealBatch("Перевод не уменьшает долг по графику.")
        tapBatch("Назад")
        revealBatch("Не хватало в срок · 1500,00 RUB")
    }

    @Test fun loanDebtReportOpensOnlyLinkedPaymentsAndKeepsClosingDateOnReturn() {
        val db=(ui.activity.application as PilotApplication).db
        val c=Contract("loan",1,LOAN,"card","2024-02-01","2024-03-31",
            "29.02.2024 1500 50\n31.03.2024 500 10")
        kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            val dao=db.journal()
            dao.addWallet(Wallet("loan","Станок","RUB",-200000,c.start,type=LOAN))
            dao.saveContract(c)
            for((day,amount) in listOf("2024-02-28" to 60000L,"2024-03-02" to 90000L)) {
                val row=c.loanSchedule(dao.ledger()).first()
                dao.settle(c.wallet,1,row.key(amount),day,amount,if(amount==60000L) 2000L else 3000L,
                    "Часть",reviewedLoan=row)
            }
            db.tradeDao().saveParty(Party("buyer","Заказчик",supplier=false,customer=true))
        }
        click("Настройки")
        tapBatch("Отчёты")
        tapBatch("Раздел · Бизнес")
        tapBatch("Долги")
        revealBatch("Покупатель на дату · Все")
        fun date(index:Int,value:String) {
            ui.onAllNodes(hasSetTextAction())[index]
                .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.SetText) {enter->
                    check(enter(androidx.compose.ui.text.AnnotatedString(value)))
                }
        }
        date(0,"01.03.2024")
        date(1,"01.03.2024")
        tapBatch("Рассчитать")
        revealBatch("Банковские кредиты на 01.03.2024")
        revealBatch("В том числе просрочено · 900,00 RUB")
        revealBatch("Первый непогашенный срок · 29.02.2024 · 900,00 RUB")
        tapBatch("Станок · график кредита")
        revealBatch("Остаток основного долга · 1400,00 RUB")
        ui.onNodeWithText("02.03.2024 · основной долг 900,00 RUB · проценты и комиссия 30,00 RUB").assertDoesNotExist()
        tapBatch("28.02.2024 · основной долг 600,00 RUB · проценты и комиссия 20,00 RUB")
        revealBatch("Платёж по кредиту от 28.02.2024")
        revealBatch("Проценты и комиссия · 20,00 RUB")
        tapBatch("Назад")
        revealBatch("Не хватало в срок · 900,00 RUB")
        tapBatch("Назад")
        revealBatch("Банковские кредиты на 01.03.2024")
        date(1,"02.03.2024")
        tapBatch("Рассчитать")
        revealBatch("Первый непогашенный срок · 31.03.2024 · 500,00 RUB")
        tapBatch("Покупатель на дату · Все")
        tapBatch("Заказчик")
        tapBatch("Рассчитать")
        revealBatch("Покупатели на 02.03.2024")
        ui.onNodeWithText("Банковские кредиты на 02.03.2024").assertDoesNotExist()
    }

    @Test fun pendingCardCreditOpensJournalAndKeepsTheSelectedReportDay() {
        val db=(ui.activity.application as PilotApplication).db
        val c=Contract("cc",1,CREDIT,"card","2024-01-01","2024-01-31",minimumDue=35000,
            due="2024-02-01",graceAmount=90000,graceDate="2024-02-20")
        kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            val dao=db.journal()
            dao.addWallet(Wallet("cc","Резерв","RUB",-90000,c.start,type=CREDIT))
            dao.saveContract(c)
            check(dao.commit(Draft(kind=2,wallet="card",target="cc",day=c.due,amount="46,25",fee="1,75")))
            check(dao.commit(Draft(kind=2,wallet="card",target="cc",day=c.graceDate,amount="800")))
        }
        click("Настройки")
        tapBatch("Отчёты")
        tapBatch("Раздел · Бизнес")
        tapBatch("Долги")
        revealBatch("Покупатель на дату · Все")
        ui.onAllNodes(hasSetTextAction())[0].performTextReplacement("02.02.2024")
        ui.onAllNodes(hasSetTextAction())[1].performTextReplacement("05.02.2024")
        tapBatch("Рассчитать")
        tapBatch("Резерв · без выписки 46,25 RUB · переводов 1")
        ui.onNodeWithText("20.02.2024 · без выписки 800,00 RUB").assertDoesNotExist()
        tapBatch("01.02.2024 · без выписки 46,25 RUB")
        revealBatch("Перевод без выписки от 01.02.2024")
        revealBatch("Комиссия · 1,75 RUB")
        tapBatch("Назад")
        revealBatch("Кредитные карты на 05.02.2024")
        revealBatch("Остаток обязательного платежа · 350,00 RUB")
        revealBatch("До суммы для льготы · 900,00 RUB")
        tapBatch("Резерв · выписка 31.01.2024")
        revealBatch("На эту дату зачислений нет.")
    }

    @Test fun cardDebtReportOpensOnlyCreditsThroughClosingAndRetainsDate() {
        val db=(ui.activity.application as PilotApplication).db
        val c=Contract("cc",1,CREDIT,"card","2024-01-01","2024-01-31",minimumDue=35000,
            due="2024-02-01",graceAmount=90000,graceDate="2024-02-20")
        kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            val dao=db.journal()
            dao.addWallet(Wallet("cc","Резерв","RUB",-90000,c.start,type=CREDIT))
            dao.saveContract(c)
            dao.settle(c.wallet,1,c.end,c.due,10000,150,"Часть")
            dao.settle(c.wallet,1,c.end+"/2",c.graceDate,80000,0,"Остаток")
            db.tradeDao().saveParty(Party("buyer","Заказчик",supplier=false,customer=true))
        }
        click("Настройки")
        tapBatch("Отчёты")
        tapBatch("Раздел · Бизнес")
        tapBatch("Долги")
        revealBatch("Покупатель на дату · Все")
        ui.onAllNodes(hasSetTextAction())[0].performTextReplacement("02.02.2024")
        ui.onAllNodes(hasSetTextAction())[1].performTextReplacement("05.02.2024")
        tapBatch("Рассчитать")
        revealBatch("Кредитные карты на 05.02.2024")
        revealBatch("Остаток обязательного платежа · 250,00 RUB")
        revealBatch("До суммы для льготы · 800,00 RUB")
        tapBatch("Резерв · выписка 31.01.2024")
        revealBatch("Зачислено на 05.02.2024 · 100,00 RUB")
        ui.onNodeWithText("20.02.2024 · +800,00 RUB").assertDoesNotExist()
        tapBatch("01.02.2024 · +100,00 RUB")
        revealBatch("Зачисление от 01.02.2024")
        revealBatch("Комиссия · 1,50 RUB")
        tapBatch("Назад")
        revealBatch("На 01.02.2024 не хватало 250,00 RUB")
        tapBatch("Назад")
        revealBatch("Кредитные карты на 05.02.2024")
        ui.onAllNodes(hasSetTextAction())[1].performTextReplacement("20.02.2024")
        tapBatch("Рассчитать")
        revealBatch("Кредитные карты на 20.02.2024")
        revealBatch("До суммы для льготы · 0,00 RUB")
        tapBatch("Резерв · выписка 31.01.2024")
        revealBatch("Зачислено на 20.02.2024 · 900,00 RUB")
        revealBatch("На 01.02.2024 не хватало 250,00 RUB")
        revealBatch("К 20.02.2024 сумма внесена")
        revealBatch("Сумма набрана 20.02.2024 · позже срока на 19 дн.")
        revealBatch("Сумма набрана 20.02.2024 · в день срока")
        tapBatch("Назад")
        tapBatch("Покупатель на дату · Все")
        tapBatch("Заказчик")
        tapBatch("Рассчитать")
        revealBatch("Покупатели на 20.02.2024")
        ui.onNodeWithText("Кредитные карты на 20.02.2024").assertDoesNotExist()
    }

    @Test fun importedLoanReportUsesTheSelectedClosingDayOnScreenAndInExcel() {
        val app=ui.activity.application as PilotApplication
        val db=app.db
        val name=kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            val clean=androidx.room.Room.inMemoryDatabaseBuilder(app,PilotDb::class.java).build()
            try {
                val options=Cutover("2026-12-30",2026,"Склад","Europe/Moscow",emptyMap())
                val review=clean.migrate(app,financeLoanSample,true,options)
                val loans=review.archive.filter {it.type==LOAN_REVIEW}.map {it.line}.toSet()
                check(loans.size==2)
                val trial=clean.migrate(app,financeLoanSample,true,options.copy(loans=loans))
                db.replace(db.inspect(trial.trial.next))
            } finally {clean.close()}
            val a=db.analytics()
            val from="2024-01-01"
            val before=statementRows(a,from,from,methods.first())
            val after=statementRows(a,from,"2024-01-02",methods.first())
            check(before.table("Займы · я должен").rows.single()[2]=="700.00")
            check(after.table("Займы · я должен").rows.isEmpty())
            a.book.wallets.first {it.id=="loan-in"}.name
        }
        fun find(label:String) {
            ui.waitUntil(15000) {ui.onAllNodesWithText(label).fetchSemanticsNodes().size==1}
        }
        fun tap(label:String) {
            find(label)
            ui.onNodeWithText(label).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        }
        click("Настройки")
        tap("Отчёты")
        tap("Раздел · Бизнес")
        tap("Долги")
        find("Мне должны · 300,00 ₽")
        ui.onAllNodes(hasSetTextAction())[0].performTextReplacement("01.01.2024")
        ui.onAllNodes(hasSetTextAction())[1].performTextReplacement("01.01.2024")
        tap("Рассчитать")
        tap("Я должен · 700,00 ₽")
        tap("01.01.2024 · "+name+" · 700,00 ₽")
        find("Расчёты с даты открытия. Плюс увеличивает сумму к получению или уменьшает долг.")
        tap("Назад")
        find("Расшифровка · 700,00 ₽")
        tap("Назад")
        find("Займы из FinancePM на 01.01.2024")
        ui.onAllNodes(hasSetTextAction())[1].performTextReplacement("02.01.2024")
        tap("Рассчитать")
        find("Займы из FinancePM на 02.01.2024")
        find("Я должен · 0,00 ₽")
        find("Мне должны · 300,00 ₽")
        find("Закрыто или без остатка · 1")
        tap("Назад")
        find("Настройки")
        ui.waitForIdle()
    }

    @Test fun hourlyRateOpensProfitAndMissingWorkShowsItsSource() {
        val db=(ui.activity.application as PilotApplication).db
        val day=java.time.LocalDate.now().toString()
        kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            db.journal().commit(Draft(kind=0,wallet="card",label="Аренда",business=true,amount="300",day=day))
            db.workshopDao().record(WorkLog("one","Маршрут",day,"Поездка",90))
            db.workshopDao().record(WorkLog("two","Заказ 12",day,"Звонок",null,"Уточнение"))
        }
        fun reveal(label:String) {
            ui.waitUntil(15000) {ui.onAllNodesWithText(label).fetchSemanticsNodes().size==1}
            val node=ui.onNodeWithText(label)
            if(!node.isDisplayed()) {
                // The sheet restores its previous scroll position after detail navigation.
                // Start at the top, then advance the Compose clock between bounded scrolls.
                val panel=ui.onNode(hasScrollAction() and hasAnyDescendant(hasText(label)))
                for(step in 0..24) {
                    if(node.isDisplayed()) break
                    panel.performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.ScrollBy) {
                        it(0f,if(step==0) -12000f else 280f)
                    }
                    ui.mainClock.advanceTimeBy(200)
                }
            }
            node.assertIsDisplayed()
        }
        fun tap(label:String) {
            reveal(label)
            ui.onNodeWithText(label).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        }
        click("Настройки")
        tap("Отчёты")
        tap("Время по датам работ · 1 ч 30 мин")
        reveal("Поездка · 90 мин")
        reveal("Только без длительности · 1")
        ui.onAllNodes(isToggleable()).onLast()
            .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        tap("Звонок · без длительности · 1")
        reveal("Основание · Заказ 12")
        ui.onNodeWithText("Поездка · 90 мин").assertDoesNotExist()
        tap("После налогов за час · -200,00 ₽")
        reveal("Расшифровка · -300,00 ₽")
        tap("Назад")
        reveal("После налогов за час · -200,00 ₽")
        reveal("Основание · Заказ 12")
        tap("Назад")
        awaitText("Настройки")
        ui.waitForIdle()
    }

    @Test fun citySummaryKeepsCutoffOnDrillDownAndSeparatesUnappliedMoney() {
        val db=(ui.activity.application as PilotApplication).db
        val first="2024-01-10"
        val end="2024-01-31"
        val next="2024-02-04"
        kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            db.tradeDao().saveParty(Party("person","Покупатель",city="Город",customer=true))
            val sales=Sales(db)
            sales.receipt("person",SettlementInput("",first,13500L,"card"),emptyMap())
            val deal=Deal("visit","person",first,service="Консультация")
            sales.create(deal,listOf(Sold(deal.id,"service","1","900","услуга")))
            sales.deliver(Handover("completed",deal.id,first),emptyMap())
            sales.receipt("person",SettlementInput("",first,20000L,"card"),mapOf(deal.id to 20000L))
            sales.receipt("person",SettlementInput("",next,70000L,"card"),mapOf(deal.id to 70000L))
        }
        fun find(label:String) {
            ui.waitUntil(15000) {ui.onAllNodesWithText(label).fetchSemanticsNodes().size==1}
        }
        fun tap(label:String) {
            find(label)
            ui.onNodeWithText(label).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        }
        click("Настройки")
        tap("Отчёты")
        tap("Раздел · Бизнес")
        tap("Клиенты")
        tap("Сгруппировать по · Клиент")
        tap("Город")
        find("Осталось по сделкам на дату · 0,00 ₽")
        ui.onAllNodes(hasSetTextAction())[0].performTextReplacement(dateLabel(end))
        ui.onAllNodes(hasSetTextAction())[1].performTextReplacement(dateLabel(end))
        tap("Рассчитать")
        find("Свободные авансы на дату · 135,00 ₽")
        tap("Осталось по сделкам на дату · 700,00 ₽")
        tap(dateLabel(first)+" · Покупатель · Консультация · visit · 700,00 ₽")
        find("Зачтено · 200,00 ₽ · остаток · 700,00 ₽")
        find("На "+dateLabel(end))
        ui.onNodeWithText(dateLabel(next),substring=true).assertDoesNotExist()
        tap("Назад")
        find("Расшифровка · 700,00 ₽")
        tap("Назад")
        find("Сгруппировать по · Город")
        ui.onAllNodes(hasSetTextAction())[1].performTextReplacement(dateLabel(next))
        tap("Рассчитать")
        find("Поступило с авансами · 700,00 ₽")
        find("Осталось по сделкам на дату · 0,00 ₽")
        tap("Назад")
        find("Настройки")
        ui.waitForIdle()
    }

    @Test fun closingCustomerDebtOpensOnlyReceiptsThroughTheSelectedDay() {
        val db=(ui.activity.application as PilotApplication).db
        val first="2024-01-10"
        val end="2024-01-31"
        val next="2024-02-04"
        kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            db.tradeDao().saveParty(Party("person","Покупатель",customer=true))
            val sales=Sales(db)
            val deal=Deal("visit","person",first,service="Консультация")
            sales.create(deal,listOf(Sold(deal.id,"service","1","900","услуга")))
            sales.deliver(Handover("completed",deal.id,first),emptyMap())
            sales.receipt("person",SettlementInput("",first,20000L,"card"),mapOf(deal.id to 20000L))
            sales.receipt("person",SettlementInput("",next,70000L,"card"),mapOf(deal.id to 70000L))
        }
        fun find(label:String) {
            ui.waitUntil(15000) {ui.onAllNodesWithText(label).fetchSemanticsNodes().size==1}
        }
        fun tap(label:String) {
            find(label)
            ui.onNodeWithText(label).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        }
        click("Настройки")
        tap("Отчёты")
        tap("Раздел · Бизнес")
        tap("Долги")
        find("Осталось по сделкам на дату · 0,00 ₽")
        ui.onAllNodes(hasSetTextAction())[0].performTextReplacement(dateLabel(end))
        ui.onAllNodes(hasSetTextAction())[1].performTextReplacement(dateLabel(end))
        tap("Рассчитать")
        tap("Осталось по сделкам на дату · 700,00 ₽")
        tap(dateLabel(first)+" · Покупатель · Консультация · visit · 700,00 ₽")
        find("Зачтено · 200,00 ₽ · остаток · 700,00 ₽")
        find("На "+dateLabel(end))
        ui.onNodeWithText(dateLabel(next),substring=true).assertDoesNotExist()
        tap("Назад")
        find("Расшифровка · 700,00 ₽")
        tap("Назад")
        find("Покупатели на "+dateLabel(end))
        ui.onAllNodes(hasSetTextAction())[1].performTextReplacement(dateLabel(next))
        tap("Рассчитать")
        find("Покупатели на "+dateLabel(next))
        find("Осталось по сделкам на дату · 0,00 ₽")
        tap("Назад")
        find("Настройки")
        ui.waitForIdle()
    }

    @Test fun supplierDebtDetailsRespectTheLastDayOfTheReport() {
        val db=(ui.activity.application as PilotApplication).db
        val day="2024-01-10"
        val end="2024-01-31"
        val after="2024-02-08"
        kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            db.tradeDao().saveParty(Party("p","Оптовик"))
            db.catalogDao().seed()
            db.catalogDao().createVariant(Variant("v","tape",1,"Лента","200","шт"),emptyMap())
            db.stockDao().savePlace(Place("s","Ангар"))
            val p=Purchases(db)
            p.receive(Purchase("bill",1,"p",null,"s",day,0L),listOf(PurchasePart("v",listOf("4"),80000L)))
            val credit=db.supplierAdvance("p",SettlementInput(SUPPLIER_CASH,day,10000L,"card"))
            db.distributeSupplierPayment(credit,emptyList(),listOf(SupplierShare(credit,"bill","Товар",10000L)))
            p.pay("bill",SettlementInput("Товар",after,70000L,"card"))
        }
        fun find(label:String) {
            ui.waitUntil(15000) {ui.onAllNodesWithText(label).fetchSemanticsNodes().size==1}
        }
        fun tap(label:String) {
            find(label)
            ui.onNodeWithText(label).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        }
        click("Настройки")
        tap("Отчёты")
        tap("Раздел · Бизнес")
        tap("Долги")
        find("Долг по закупкам на дату · 0,00 ₽")
        ui.onAllNodes(hasSetTextAction())[0].performTextReplacement(dateLabel(end))
        ui.onAllNodes(hasSetTextAction())[1].performTextReplacement(dateLabel(end))
        tap("Рассчитать")
        tap("Долг по закупкам на дату · 700,00 ₽")
        tap(dateLabel(day)+" · Оптовик · Товар · bill · 700,00 ₽")
        find("На "+dateLabel(end)+" · остаток 700,00 ₽")
        ui.onNodeWithText("зачтено из аванса",substring=true).assertExists()
        ui.onNodeWithText(dateLabel(after),substring=true).assertDoesNotExist()
        tap("Назад")
        find("Расшифровка · 700,00 ₽")
        tap("Назад")
        find("Закупки на "+dateLabel(end))
        ui.onAllNodes(hasSetTextAction())[1].performTextReplacement(dateLabel(after))
        tap("Рассчитать")
        find("Закупки на "+dateLabel(after))
        find("Долг по закупкам на дату · 0,00 ₽")
        tap("Назад")
        find("Настройки")
        ui.waitForIdle()
    }

    @Test fun paidTripOpensReceiptAndOriginalPostingWithoutCreatingAnotherExpense() {
        val db=(ui.activity.application as PilotApplication).db
        val day=java.time.LocalDate.now().toString()
        val fuel=Draft(kind=0,wallet="card",amount="3500",day=day,business=true,label="Поездка за плёнкой")
        kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            db.catalogDao().seed()
            db.catalogDao().createVariant(Variant("v","film",1,"Рукав","295","кг"),
                mapOf("material" to "ПВД","width" to "20","gauge" to "80"))
            db.stockDao().savePlace(Place("s","Ангар"))
            db.tradeDao().saveParty(Party("p","Поставщик"))
            db.tradeDao().saveParty(Party("c","Заправка"))
            db.journal().commit(fuel)
            Purchases(db).receive(Purchase("trip",1,"p","c","s",day,350000L),
                listOf(PurchasePart("v",listOf("90","110"),3600000L)),
                listOf(SettlementInput("Доставка",day,350000L,"card",fuel.document)))
        }
        click("Настройки")
        tapBatch("Отчёты")
        tapBatch("Раздел · Бизнес")
        tapBatch("Долги")
        revealBatch("К оплате за доставку до склада · 0,00 ₽")
        revealBatch("Зачтено за доставку до склада · 3500,00 ₽")
        tapBatch("По принятым накладным · 3500,00 ₽")
        tapBatch(dateLabel(day)+" · Заправка · до склада · trip · 3500,00 ₽")
        revealBatch("Масса · 200 кг · доставка 17,50 ₽/кг")
        revealBatch("200 кг · с доставкой 39500,00 ₽")
        revealBatch("Себестоимость по строке · 197,50 ₽/кг")
        revealBatch("На "+dateLabel(day)+" · остаток 0,00 ₽")
        tapBatch("Открыть платёж · Поездка за плёнкой · 3500,00 ₽")
        revealBatch("Документ "+fuel.document)
        revealBatch("Карта · -3500,00 RUB")
        tapBatch("Назад")
        revealBatch("Закупка trip · версия 1")
        tapBatch("Назад")
        revealBatch("Расшифровка · 3500,00 ₽")
        tapBatch("Назад")
        revealBatch("Доставка до склада на "+dateLabel(day))
        kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            val ledger=db.journal().ledger()
            check(ledger.live.single().revision.document==fuel.document && ledger.balances["card"]==650000L)
            check(db.analytics().report(day,day,methods.first()).common.isEmpty())
            check(db.stockDao().items().sumOf {requireNotNull(it.cost)}==3950000L)
        }
    }

    @Test fun carrierBalanceOpensDealWithOnlyThePaymentsMadeByMonthEnd() {
        val db=(ui.activity.application as PilotApplication).db
        val day="2024-01-10"
        val end="2024-01-31"
        val next="2024-02-10"
        kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            db.tradeDao().saveParty(Party("u","Магазин",customer=true))
            val sales=Sales(db)
            val d=Deal("visit","u",day,service="Выезд",freight=40000L,compensation=15000L,carrier="Курьер",kg="130")
            sales.create(d,listOf(Sold(d.id,"work","1","1000","услуга")))
            sales.payFreight(d.id,SettlementInput(OUTBOUND_FREIGHT,day,12500L,"card"))
            sales.payFreight(d.id,SettlementInput(OUTBOUND_FREIGHT,next,27500L,"card"))
        }
        fun find(label:String) {
            ui.waitUntil(15000) {ui.onAllNodesWithText(label).fetchSemanticsNodes().size==1}
        }
        fun tap(label:String) {
            find(label)
            ui.onNodeWithText(label).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        }
        click("Настройки")
        tap("Отчёты")
        tap("Раздел · Бизнес")
        tap("Долги")
        find("Осталось перевозчикам · 0,00 ₽")
        ui.onAllNodes(hasSetTextAction())[0].performTextReplacement(dateLabel(end))
        ui.onAllNodes(hasSetTextAction())[1].performTextReplacement(dateLabel(end))
        tap("Рассчитать")
        find("Затраты ИП после согласованного возмещения · 250,00 ₽")
        tap("Осталось перевозчикам · 275,00 ₽")
        tap(dateLabel(day)+" · Курьер · Магазин · visit · 275,00 ₽")
        find("Перевозчику уплачено · 125,00 ₽ · осталось 275,00 ₽")
        find("Затраты ИП с учётом договорённости · 250,00 ₽")
        ui.onNodeWithText(dateLabel(next),substring=true).assertDoesNotExist()
        tap("Назад")
        find("Расшифровка · 275,00 ₽")
        tap("Назад")
        find("Отправки клиентам на "+dateLabel(end))
        ui.onAllNodes(hasSetTextAction())[1].performTextReplacement(dateLabel(next))
        tap("Рассчитать")
        find("Отправки клиентам на "+dateLabel(next))
        find("Осталось перевозчикам · 0,00 ₽")
        tap("Назад")
        find("Настройки")
        ui.waitForIdle()
    }

    @Test fun compareTaxDecisionsUsesRecordedAmountsAndFiltersLaterChanges() {
        val db=(ui.activity.application as PilotApplication).db
        val day="2024-03-01"
        val h=TaxBill("review",1,true,regimes[0],"Тест сверки",day,day,"2024-03-31","Торговля",1000,source="Документ")
        val cost=Draft(kind=0,wallet="card",day=day,business=true,amount="900",label="Поставка")
        val cash=Draft(kind=1,wallet="card",day=day,business=true,amount="1200",label="Покупатель")
        kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            val j=db.journal()
            val t=TaxBook(db)
            check(j.commit(cost))
            check(j.commit(cash))
            val expense=TaxBasis(h.id,1,cost.document,1,40000,true,"Часть расхода")
            val income=TaxBasis(h.id,1,cash.document,1,120000,true,"Выписка")
            t.record(h,listOf(expense,income))
            t.pay(SettlementInput("",day,900L,"card"),mapOf(h.id to 900L))
            check(j.commit(j.history(cash.document).first().edit().copy(amount="1500")))
            t.record(h.copy(version=2,adjustment=850,reason="Повторная сверка"),listOf(
                expense.copy(version=2),income.copy(version=2,revision=2,amount=140000,reason="По документу")))
            check(j.commit(j.history(cash.document).first().edit().copy(amount="1600")))
        }
        click("Настройки")
        tapBatch("Налоги")
        tapBatch("31.03.2024 · ИП · Тест сверки · Переплата 0,50 ₽")
        tapBatch("Сравнить версии 1 и 2")
        revealBatch("Изменение начисления · -1,50 ₽")
        revealBatch("Изменение разницы доходов и расходов · 200,00 ₽")
        revealBatch("Сравнение с учётом всех внесённых платежей · 9,00 ₽")
        revealBatch("По версии 1 · Осталось 1,00 ₽")
        revealBatch("По версии 2 · Переплата 0,50 ₽")
        revealBatch("Итог версии 1 · 10,00 ₽")
        revealBatch("Итог версии 2 · 8,50 ₽")
        revealBatch("После версии 2 изменено или отменено в журнале · 1")
        revealBatch("Показано · 2 из 2")
        tapBatch("Показать · Все строки")
        tapBatch("Изменено в журнале")
        revealBatch("Показано · 1 из 2")
        revealBatch("Поступление · 1200,00 ₽")
        revealBatch("Поступление · 1500,00 ₽")
        revealBatch("Включено · 1400,00 ₽ · По документу")
        revealBatch("Сейчас в журнале · версия 3 · 01.03.2024")
        ui.onNodeWithText("Поставка",substring=true).assertDoesNotExist()
        tapBatch("Назад")
        tapBatch("Исходные операции версии 1")
        revealBatch("Итог версии 1 · 10,00 ₽")
        ui.onNodeWithText("Итог версии 2 · 8,50 ₽").assertDoesNotExist()
        tapBatch("Назад")
        revealBatch("Уточнить начисление")
    }

    @Test fun archiveReceiptShowsCostAndExcludesIssuesAfterSelectedDate() {
        val app=ui.activity.application as PilotApplication
        val db=app.db
        val original=kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            val raw="ПНД\n14см45мк 280р/кг 4кг;4кг;2кг"
            val options=Cutover("2026-12-30",2026,"Склад","Europe/Moscow",emptyMap())
            val trial=db.migrate(app,raw,false,options)
            db.replace(trial.trial)
            val dao=db.stockDao()
            val row=trial.archive.single {it.line==2}
            val items=dao.notebookLine(row)
            dao.issue("cut",items.first().siteId,"2026-12-31",USE,mapOf(items.first().itemId to "1"))
            val stock=dao.snapshot(db.catalogDao().catalog())
            db.completeOpeningGroup(checkNotNull(stock.openingGroup(items.first().itemId)),10001L,"Ведомость")
            db.exportAll().sheets
        }
        click("Настройки")
        tapBatch("Excel, PDF и полная копия")
        tapBatch("Архив и спорные строки")
        tapBatch("Поступления по строке 2")
        revealBatch("В наличии · 9 кг · 90,01 ₽")
        fun setDay(value:String) {
            ui.onNode(hasText("Остаток на дату · ДД.ММ.ГГГГ") and hasSetTextAction()).performTextReplacement(value)
            ui.mainClock.advanceTimeBy(100)
        }
        setDay("29.12.2026")
        ui.onNodeWithText("Сверить строку 2").assertIsNotEnabled()
        ui.onNodeWithText("В наличии · 9 кг · 90,01 ₽").assertDoesNotExist()
        setDay("30.12.2026")
        tapBatch("Сверить строку 2")
        revealBatch("В наличии · 10 кг · 100,01 ₽")
        revealBatch("Есть более поздние движения у 1 из 3. Они исключены.")
        tapBatch("Все даты строки 2")
        revealBatch("Выбыло · 1 кг · 10,00 ₽")
        tapBatch("Скрыть поступления")
        tapBatch("Закрыть архив")
        kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            check(db.exportAll().sheets==original)
        }
    }

    @Test fun reviewArchiveOnlySettingsOpensPlansAndPhotoWarnings() {
        val db=(ui.activity.application as PilotApplication).db
        val a=SourceRow("pm-demo",1,"",REVIEW,"""{"id":"31","name":"Связь"}""","plan_operations · Только архив, без движений")
        val b=SourceRow("pm-demo",2,"",REVIEW,"""{"id":"32"}""","transaction_photos · Только архив, без движений")
        kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            db.sourceDao().store(listOf(a,b))
        }
        click("Настройки")
        tapBatch("Excel, PDF и полная копия")
        tapBatch("Архив и спорные строки")
        revealBatch("Только в архиве FinancePM · строк 2")
        revealBatch("Сохраните оригиналы фотографий отдельно.")
        tapBatch("Что проверить после переноса")
        tapBatch("Планы без проводки · 1")
        revealBatch("План · ID 31 · Связь")
        revealBatch("Строк 1 · страница 1 из 1")
        tapBatch("Ссылки на фотографии · 1")
        revealBatch("Запись о фотографии · ID 32")
        ui.onNodeWithText("План · ID 31 · Связь").assertDoesNotExist()
        tapBatch("Снять отбор по замечанию")
        revealBatch("Строк 2 · страница 1 из 1")
        tapBatch("Закрыть архив")
        revealBatch("Проверить financePM.data")
    }

    @Test fun warehouseFilterKeepsChosenSiteAndOrderAfterOpeningLength() {
        val db=(ui.activity.application as PilotApplication).db
        val day=java.time.LocalDate.now().toString()
        kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            val cat=db.catalogDao()
            cat.seed()
            cat.createVariant(Variant("v","film",1,"Полотно","295","кг"),
                mapOf("material" to "ПВД","width" to "20","gauge" to "80"))
            val dao=db.stockDao()
            dao.savePlace(Place("a","Ангар"))
            dao.savePlace(Place("b","Дом"))
            val length=LengthResult(number("4"),number("80"),null,"Замер")
            dao.receive("first","v","a",day,"",START_STOCK,listOf(Intake("4",40000,length)))
            dao.receive("other","v","b",day,"",START_STOCK,listOf(Intake("3")))
        }
        fun shown(label:String) {
            ui.waitUntil(15000) {ui.onAllNodesWithText(label).fetchSemanticsNodes().size==1}
        }
        fun tap(label:String) {
            shown(label)
            ui.onNodeWithText(label).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        }
        click("Настройки")
        tap("Отчёты")
        tap("Раздел · Бизнес")
        tap("Склад")
        shown("Остаток · 7 кг")
        shown("Позиции без стоимости · 1")
        tap("Место хранения · Все склады")
        tap("Ангар")
        shown("Остаток · 4 кг")
        shown("Поступления · 400,00 ₽")
        ui.onNodeWithText("Без метража · 1 экз.").assertDoesNotExist()
        tap("Сортировка · Как в отчёте")
        tap("По сумме")
        tap("Метраж по замеру · 80 м")
        tap(dateLabel(day)+" · Полотно · Ангар · 4 кг · по замеру 80 м · 400,00 ₽")
        shown("Всего 4 кг")
        tap("Назад")
        tap("Назад")
        shown("Место хранения · Ангар")
        shown("Сортировка · По сумме")
        shown("Остаток · 4 кг")
        tap("Место хранения · Ангар")
        tap("Дом")
        shown("Без метража · 1 экз.")
        shown("Остаток · 3 кг")
        shown("Позиции без стоимости · 1")
        ui.onNodeWithText("Метраж по замеру · 80 м").assertDoesNotExist()
    }

    @Test fun purchaseComparisonKeepsReportAmountsWhileEditingTrialRevenue() {
        val db=(ui.activity.application as PilotApplication).db
        val day=java.time.LocalDate.now().toString()
        kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            val cat=db.catalogDao()
            cat.seed()
            cat.createVariant(Variant("one","film",1,"Рулон","200","кг"),
                mapOf("material" to "ПВД","width" to "20","gauge" to "80"))
            val dao=db.stockDao()
            dao.savePlace(Place("a","Склад"))
            val chosen=dao.receive("open","one","a",day,"",START_STOCK,listOf(Intake("5",5000L),Intake("5",15000L))).last()
            dao.issue("sold","a",day,SHIP,mapOf(chosen to "5"))
        }
        click("Настройки")
        tapBatch("Закупки")
        tapBatch("Сравнить методы оценки")
        revealBatch("Списано 150,00 ₽ · остаток 50,00 ₽")
        revealBatch("Списано 100,00 ₽ · остаток 100,00 ₽")
        revealBatch("Списано 50,00 ₽ · остаток 150,00 ₽")
        // Keep the Robolectric IME closed between edits and release the
        // comparison's composition before launching the next activity.
        fun replaceField(index:Int,value:String) {
            ui.onAllNodes(hasSetTextAction())[index]
                .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.SetText) {enter->
                    check(enter(androidx.compose.ui.text.AnnotatedString(value)))
                }
        }
        replaceField(1,"200")
        revealBatch("Прибыль 50,00 ₽ · разница 0,00 ₽")
        revealBatch("Прибыль 150,00 ₽ · разница 100,00 ₽")
        replaceField(1,"250")
        revealBatch("Прибыль 150,00 ₽ · разница 50,00 ₽")
        replaceField(0,"01.01.2020")
        ui.waitUntil(15000) {ui.onAllNodesWithText("Списано 0,00 ₽ · остаток 0,00 ₽").fetchSemanticsNodes().size==3}
        ui.onNodeWithText("Списано 50,00 ₽ · остаток 150,00 ₽").assertDoesNotExist()
        tapBatch("Назад")
        revealBatch("Сравнить методы оценки")
        ui.onNodeWithText("Сравнение методов").assertDoesNotExist()
        ui.waitForIdle()
    }

    @Test fun warehouseRouteOpensTheDispatchValuationInTheReport() {
        val db=(ui.activity.application as PilotApplication).db
        val day=java.time.LocalDate.now().toString()
        val id=kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            val cat=db.catalogDao()
            cat.seed()
            cat.createVariant(Variant("one","film",1,"Рулон","200","кг"),
                mapOf("material" to "ПВД","width" to "20","gauge" to "80"))
            val dao=db.stockDao()
            dao.savePlace(Place("a","Стеллаж"))
            dao.savePlace(Place("b","Цех"))
            val chosen=dao.receive("open","one","a",day,"",START_STOCK,listOf(Intake("5",5000L),Intake("5",15000L))).last()
            val s=dao.snapshot(cat.catalog())
            dao.relocate(Relocation("to-shop",s.places.single {it.id=="a"},s.places.single {it.id=="b"},day,
                s.active().filter {it.item.id==chosen}))
            chosen
        }
        fun show(label:String) {
            ui.waitUntil(15000) {ui.onAllNodesWithText(label).fetchSemanticsNodes().size==1}
        }
        fun tap(label:String) {
            show(label)
            ui.onNodeWithText(label).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        }
        click("Настройки")
        tap("Отчёты")
        tap("Раздел · Бизнес")
        tap("Склад")
        tap("Оценка · По экземпляру")
        tap("FIFO")
        tap("Рассчитать")
        tap("Перемещения между складами · 1")
        tap(dateLabel(day)+" · Стеллаж → Цех · Рулон · 5 кг · "+id+" · по экземпляру 150,00 ₽ · 50,00 ₽")
        show("Перенос стоимости · Стеллаж → Цех")
        show("Из каких поступлений списана стоимость")
    }

    @Test fun openingWarehouseExportKeepsScopeAndRequiresNewConsentOnReturn() {
        val db=(ui.activity.application as PilotApplication).db
        val day=java.time.LocalDate.now().toString()
        kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            val cat=db.catalogDao()
            cat.seed()
            cat.createVariant(Variant("one","film",1,"Рулон","200","кг"),
                mapOf("material" to "ПВД","width" to "20","gauge" to "80"))
            val dao=db.stockDao()
            dao.savePlace(Place("store","Стеллаж"))
            dao.receive("open","one","store",day,"",START_STOCK,listOf(Intake("5",15000)))
        }
        fun show(label:String) {
            ui.waitUntil(15000) {ui.onAllNodesWithText(label).fetchSemanticsNodes().size==1}
        }
        fun tap(label:String) {
            show(label)
            ui.onNodeWithText(label).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        }
        click("Настройки")
        tap("Отчёты")
        tap("Раздел · Бизнес")
        tap("Склад")
        tap("Оценка · По экземпляру")
        tap("FIFO")
        tap("Рассчитать")
        tap("Место хранения · Все склады")
        tap("Стеллаж")
        tap("Сортировка · Как в отчёте")
        tap("По сумме")
        tap("Склад в Excel и PDF")
        show("Отчёт по складу")
        show("Место хранения · Стеллаж")
        show("Сортировка остатков · По сумме")
        ui.onNodeWithText("Выгрузить полную книгу").assertDoesNotExist()
        ui.onNodeWithText("Отчёт Excel").assertIsNotEnabled()
        ui.onNodeWithText("Отчёт PDF").assertIsNotEnabled()
        ui.onNodeWithText("Сверить отчёт Excel с журналом").assertIsEnabled()
        ui.onNode(isToggleable()).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        ui.onNodeWithText("Отчёт Excel").assertIsEnabled()
        ui.onNodeWithText("Отчёт PDF").assertIsEnabled()
        tap("Назад")
        show("Раздел · Склад")
        show("Место хранения · Стеллаж")
        show("Оценка · FIFO")
        show("Сортировка · По сумме")
        show("Остаток · 5 кг")
        tap("Склад в Excel и PDF")
        show("Отчёт по складу")
        ui.onNodeWithText("Отчёт Excel").assertIsNotEnabled()
    }

    @Test fun cashExportReturnsToSelectedTagAccountGroupingAndOrder() {
        val db=(ui.activity.application as PilotApplication).db
        kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            val j=db.journal()
            j.commit(Draft(kind=0,wallet="card",amount="200",label="Продукты",tags="Дом"))
            j.commit(Draft(kind=0,wallet="card",amount="350",label="Доставка",business=true,tags="Заказ, Юг"))
        }
        fun show(label:String) {
            ui.waitUntil(15000) {ui.onAllNodesWithText(label).fetchSemanticsNodes().size==1}
        }
        fun tap(label:String) {
            show(label)
            ui.onNodeWithText(label).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        }
        click("Настройки")
        tap("Отчёты")
        tap("Раздел · Бизнес")
        tap("Деньги")
        tap("Счёт отчёта · Все счета")
        tap("Карта · RUB")
        tap("Назначение · Все операции")
        tap("ИП")
        tap("Метка операции · Все метки")
        tap("«Юг»")
        tap("Группировка · Категория")
        tap("День")
        tap("Сортировка · Как в отчёте")
        tap("По названию")
        show("Всего · Расходы · 350,00 ₽")
        tap("Деньги в Excel и PDF")
        show("Отчёт о деньгах")
        show("Карта · RUB · ИП · «Юг» · Группировка · День")
        show("Сортировка групп · По названию")
        ui.onNodeWithText("Отчёт Excel").assertIsNotEnabled()
        ui.onNodeWithText("Отчёт PDF").assertIsNotEnabled()
        ui.onNodeWithText("Сверить отчёт Excel с журналом").assertIsEnabled()
        tap("Назад")
        show("Метка операции · «Юг»")
        show("Назначение · ИП")
        show("Счёт отчёта · Карта · RUB")
        show("Группировка · День")
        show("Сортировка · По названию")
        show("На конец · 9450,00 RUB")
        show("Всего · Расходы · 350,00 ₽")
    }

    @Test fun cashCategorySearchAndExportKeepOneExpenseTreeAcrossNavigation() {
        val db=(ui.activity.application as PilotApplication).db
        kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            val j=db.journal()
            j.saveCategory(Category("auto",0,"Авто"))
            j.saveCategory(Category("parts",0,"Запчасти","auto"))
            j.saveCategory(Category("refund",1,"Авто"))
            j.commit(Draft(kind=0,wallet="card",amount="50",categoryId="parts"))
            j.commit(Draft(kind=1,wallet="card",amount="20",categoryId="refund"))
        }
        fun show(label:String) {
            ui.waitUntil(15000) {ui.onAllNodesWithText(label).fetchSemanticsNodes().size==1}
        }
        fun tap(label:String) {
            show(label)
            ui.onNodeWithText(label).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        }
        click("Настройки")
        tap("Отчёты")
        tap("Раздел · Бизнес")
        tap("Деньги")
        tap("Ветка категорий · Все категории")
        show("Категории за период")
        ui.onNode(hasSetTextAction()).performTextReplacement("нет совпадений")
        show("Совпадений нет")
        ui.onNode(hasSetTextAction()).performTextReplacement("авто")
        show("Расходы · Авто → Запчасти")
        show("Доходы · Авто")
        tap("Расходы · Авто")
        show("Всего · Расходы · 50,00 ₽")
        show("На конец · 9970,00 RUB")
        ui.onNodeWithText("Всего · Поступления · 20,00 ₽").assertDoesNotExist()
        tap("Всего · Расходы · 50,00 ₽")
        show("Расшифровка · 50,00 ₽")
        tap("Назад")
        show("Ветка категорий · Расходы · Авто")
        tap("Деньги в Excel и PDF")
        show("Все счета · Все операции · Все метки · Расходы · Авто · Группировка · Категория")
        tap("Назад")
        show("Ветка категорий · Расходы · Авто")
        tap("Сбросить отбор денег")
        show("Всего · Поступления · 20,00 ₽")
    }

    @Test fun reportTimingsCoverPeriodAndDrillWithoutRecordingAnInvalidDate() {
        fun show(label:String) {
            ui.waitUntil(15000) {ui.onAllNodesWithText(label).fetchSemanticsNodes().size==1}
        }
        fun tap(label:String) {
            show(label)
            val node=ui.onNodeWithText(label)
            ui.waitUntil(15000) {ui.onAllNodes(hasText(label) and isEnabled()).fetchSemanticsNodes().size==1}
            node.performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        }
        fun measured(label:String) {
            val match=hasText(label+" · ",substring=true) and hasText(" мс",substring=true)
            ui.waitUntil(15000) {ui.onAllNodes(match).fetchSemanticsNodes().size==1}
        }
        click("Настройки")
        tap("Отчёты")
        show("Выручка · 0,00 ₽")
        tap("Время отклика")
        measured("Открытие отчётов")
        show("Смена периода · Нет замеров")
        tap("Назад")
        ui.onAllNodes(hasSetTextAction())[0].performTextReplacement("32.01.2024")
        tap("Рассчитать")
        show("Не удалось рассчитать отчёт. Проверьте даты и исходные данные.")
        tap("Время отклика")
        show("Смена периода · Нет замеров")
        tap("Назад")
        ui.onAllNodes(hasSetTextAction())[0].performTextReplacement("01.01.2024")
        ui.onAllNodes(hasSetTextAction())[1].performTextReplacement("31.01.2024")
        tap("Рассчитать")
        show("Выручка · 0,00 ₽")
        tap("Время отклика")
        measured("Смена периода")
        tap("Назад")
        tap("Рассчитать")
        tap("Время отклика")
        measured("Пересчёт")
        tap("Назад")
        tap("Выручка · 0,00 ₽")
        show("Расшифровка · 0,00 ₽")
        tap("Время отклика")
        measured("Переход к расшифровке")
        measured("Открытие отчётов")
        tap("Показать сводку замеров")
        tap("Копировать сводку")
        show("Сводка скопирована")
        val manager=ui.activity.getSystemService(android.content.ClipboardManager::class.java)
        val summary=requireNotNull(manager.primaryClip).getItemAt(0).text.toString()
        check("Android API 34" in summary && "Операций в журнале · до 100" in summary)
        check(ReportStep.entries.all {it.title+" · первый замер" in summary})
        check(listOf("31.01.2024","0,00","10000","Карта","₽").none {it in summary})
        tap("Сбросить замеры")
        ui.onNodeWithText("Копировать сводку").assertDoesNotExist()
        show("Переход к расшифровке · Нет замеров")
        show("Открытие отчётов · Нет замеров")
        tap("Назад")
        show("Расшифровка · 0,00 ₽")
        tap("Назад")
        show("31.01.2024")
    }

    @Test fun creditCardReusesJournalPaymentWithoutRepostingTheFee() {
        val db=(ui.activity.application as PilotApplication).db
        val jan=Contract("card",1,CREDIT,"source","2024-01-01","2024-01-31",minimumDue=32500,
            due="2024-02-05",graceAmount=70000,graceDate="2024-02-20")
        val before=kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            val dao=db.journal()
            dao.addWallet(Wallet("source","Счёт А","RUB",100000,jan.start))
            dao.saveContract(jan)
            dao.commit(Draft(kind=2,wallet="source",target="card",amount="325",fee="2",day="2024-02-06"))
            check(dao.cardTransfers(jan).single().entry.fee==200L)
            dao.ledger()
        }
        fun find(label:String) {
            try {
                ui.waitUntil(15000) {ui.onAllNodesWithText(label).fetchSemanticsNodes().size==1}
            } catch(e:ComposeTimeoutException) {
                val visible=listOf("Переводы из журнала","Загрузка переводов…","Выписка изменилась",
                    "Не удалось проверить переводы","Подходящих переводов нет","Комиссия отдельно",
                    "Выбрать перевод","Привязать перевод","Снять привязку","Проверьте условия и даты",
                    "Зачислено по выписке","Снять без отмены перевода","Поиск по дате").filter {
                    ui.onAllNodesWithText(it,substring=true).fetchSemanticsNodes().isNotEmpty()
                }
                throw AssertionError("Missing synthetic label: $label. Visible controls: $visible",e)
            }
        }
        fun tap(label:String) {
            find(label)
            ui.onNodeWithText(label).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        }
        click("Настройки")
        tap("Банковские продукты")
        tap("Переводы из журнала")
        find("Выбрать перевод")
        find("Комиссия отдельно · 2,00 RUB")
        tap("Выбрать перевод")
        find("Зачислено по выписке · 0,00 → 325,00 RUB")
        find("325,00 → 325,00 RUB")
        find("Перевод позже срока")
        find("700,00 → 375,00 RUB")
        tap("Привязать перевод")
        find("Зачислено по выписке · 325,00 RUB")
        find("Разница до обязательной суммы на дату платежа · 325,00")
        tap("Переводы из журнала")
        tap("Снять привязку")
        find("325,00 → 325,00 RUB")
        find("375,00 → 700,00 RUB")
        tap("Снять без отмены перевода")
        find("Зачислено по выписке · 0,00 RUB")
        kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            check(db.journal().ledger()==before)
        }
    }

    @Test fun stockDraftAfterUnlockKeepsOnlyExplicitlyConfirmedRolls() {
        val db=(ui.activity.application as PilotApplication).db
        val day=java.time.LocalDate.now().toString()
        val ids=kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            db.catalogDao().seed()
            db.catalogDao().createVariant(Variant("f","film",1,"Рукав","295","кг"),
                mapOf("material" to "ПВД","width" to "20","gauge" to "80"))
            val stock=db.stockDao()
            stock.savePlace(Place("s","Ангар"))
            stock.receive("receipt","f","s",day,"",START_STOCK,listOf(Intake("5"),Intake("5")))
        }
        fun tap(label:String) {
            val button=hasText(label) and hasClickAction()
            ui.waitUntil(15000) {ui.onAllNodes(button).fetchSemanticsNodes().size==1}
            ui.onNode(button).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        }
        click("Настройки")
        tap("Склад")
        tap("Рукав")
        tap("Выбрать все")
        tap("Оформить выбытие")
        val field=hasText("Основание или номер документа") and hasSetTextAction()
        ui.waitUntil(15000) {ui.onAllNodes(field).fetchSemanticsNodes().size==1}
        ui.onNode(field).performTextReplacement("Партия 12")
        tap("Сохранить черновик и выйти")
        ui.waitUntil(15000) {ui.onAllNodesWithText("Продолжить выбытие").fetchSemanticsNodes().size==1}
        kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            check(db.stockDao().moves().size==2)
            db.stockDao().issue("other","s",day,SHIP,mapOf(ids.last() to "5"))
        }
        ui.activityRule.scenario.recreate()
        unlock()
        click("Настройки")
        tap("Склад")
        tap("Продолжить выбытие")
        ui.waitUntil(15000) {ui.onAllNodesWithText("Позиция недоступна или уже выбыла").fetchSemanticsNodes().size==1}
        ui.onNode(field).assertTextContains("Партия 12")
        ui.onNodeWithText("Провести со склада").assertIsNotEnabled()
        tap("Убрать из выбытия · № "+ids.last().take(8))
        tap("Провести со склада")
        ui.waitUntil(15000) {ui.onAllNodesWithText("На эту дату остатков нет").fetchSemanticsNodes().size==1}
        ui.onNodeWithText("Продолжить выбытие").assertDoesNotExist()
        val dir=ui.activity.noBackupFilesDir
        kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            val rows=db.stockDao().moves()
            check(rows.size==4 && rows.single {it.reference=="Партия 12"}.item==ids.first())
            check(IssueDraftFile(dir).load()==null)
        }
    }

    @Test fun journalPreviewShowsTaxImpactAndRestoresEditAfterGoingBack() {
        val db=(ui.activity.application as PilotApplication).db
        val day="2024-03-31"
        val cost=Draft(kind=0,wallet="card",amount="900",label="Доставка",business=true,day=day)
        val h=TaxBill("journal",1,true,regimes[0],"Проверка марта",day,day,day,"",6000L,
            source="Учебный документ",confirmed=true)
        kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            check(db.journal().commit(cost))
            TaxBook(db).record(h,listOf(TaxBasis(h.id,1,cost.document,1,40000L,true,"Доля")))
        }
        click("Доставка")
        revealBatch("Связи с налогами")
        revealBatch("Включено 400,00 ₽ · версия операции 1")
        tapBatch("Исправить")
        revealBatch("Сохранить")
        ui.onAllNodes(hasSetTextAction())[0].performTextReplacement("150")
        tapBatch("Сохранить")
        revealBatch("Проверьте изменения")
        val warning="Потребуют сверки в разделе «Налоги» · 1"
        ui.waitUntil(15000) {ui.onAllNodesWithText(warning,substring=true).fetchSemanticsNodes().isNotEmpty()}
        ui.onNode(hasText("Назад") and hasAnyAncestor(isDialog())).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        revealBatch("150")
        kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            check(!db.taxes().stale(h) && db.journal().history(cost.document).size==1)
        }
        tapBatch("Сохранить")
        tapBatch("Подтвердить")
        awaitText("9850,00 ₽")
        click("Доставка")
        revealBatch("Требуется сверка исходной операции")
        revealBatch("Включено 400,00 ₽ · версия операции 1")
        tapBatch("К журналу")
        click("Отменить")
        ui.waitUntil(15000) {ui.onAllNodesWithText(warning,substring=true).fetchSemanticsNodes().isNotEmpty()}
        click("Удалить")
        awaitText("10000,00 ₽")
        kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            val state=db.taxes()
            check(state.stale(h) && state.due(h)==6000L && state.book.live.isEmpty())
        }
    }

    @Test fun journalPaymentHistoryExplainsSharesAndNeverOffersDeleteOrRepeat() {
        val db=(ui.activity.application as PilotApplication).db
        val day="2024-03-31"
        val tx=Draft(kind=0,wallet="card",amount="100",label="Оплата взносов",business=true,day=day)
        kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            val tax=TaxBook(db)
            val h=TaxBill("one",1,true,regimes[1],"Первое",day,day,day,"",6000L,source="Учебное")
            tax.record(h,emptyList())
            tax.record(h.copy(id="two",name="Второе",amount=4000L),emptyList())
            check(db.journal().commit(tx))
            val input=SettlementInput("",day,10000L,"card").copy(existing=tx.document)
            tax.pay(input,mapOf("one" to 6000L,"two" to 4000L))
        }
        click("Оплата взносов")
        revealBatch("Из этой операции зачтено 60,00 ₽")
        revealBatch("Из этой операции зачтено 40,00 ₽")
        ui.onNodeWithText("Исправить").assertDoesNotExist()
        ui.onNodeWithText("Повторить").assertDoesNotExist()
        tapBatch("К журналу")
        click("Отменить")
        revealBatch("Налоговый платёж")
        ui.onNodeWithText("Удалить").assertDoesNotExist()
        click("Назад")
        awaitText("9900,00 ₽")
        kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            val s=db.taxes()
            check(s.book.live.single().revision.document==tx.document && s.latest.all {s.due(it)==0L})
        }
    }

    @Test fun customerReceiptShowsLostRecognitionBeforeSavingAndUnlinking() {
        val db=(ui.activity.application as PilotApplication).db
        val day=java.time.LocalDate.now().toString()
        val d=Deal("abc","p",day,service="Замер")
        kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            db.tradeDao().saveParty(Party("p","Проверка оплаты",city="Город",customer=true))
            val sales=Sales(db)
            sales.create(d,listOf(Sold(d.id,"svc","1","100","услуга")))
            sales.deliver(Handover("done",d.id,day),emptyMap())
            sales.receipt("p",SettlementInput("",day,10000L,"card"),mapOf(d.id to 10000L))
        }
        click("Настройки")
        tapBatch("Продажи и услуги")
        tapBatch("Проверка оплаты · Город")
        tapBatch("Исправить дату или сумму")
        revealBatch("Причина изменения")
        fun edit(label:String,value:String) {
            ui.onNode(hasText(label) and hasSetTextAction()).performTextReplacement(value)
            ui.mainClock.advanceTimeBy(100)
        }
        edit("Зачтено, ₽ · пусто для снятия","80")
        revealBatch("Долг · 0,00 ₽ → 20,00 ₽")
        revealBatch("Признание прибыли · "+dateLabel(day)+" → нет")
        ui.onNodeWithText("Сохранить исправление").assertIsNotEnabled()
        edit("Причина изменения","Исправлен зачёт")
        tapBatch("Сохранить исправление")
        revealBatch("Долг покупателя за всё время 20,00 ₽")
        tapBatch("Снять зачёты и отвязать")
        revealBatch("Долг · 20,00 ₽ → 100,00 ₽")
        tapBatch("Снять зачёты")
        revealBatch("Долг покупателя за всё время 100,00 ₽")
        kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            val state=db.salesState()
            check(state.receipts.isEmpty() && state.trade.book.live.single().amount==10000L)
        }
    }

    @Test fun changeTaxSplitFromDetailAndKeepOneJournalExpense() {
        val db=(ui.activity.application as PilotApplication).db
        val day="2024-03-31"
        val a=TaxBill("first",1,true,regimes[1],"Услуги",day,day,day,"",12000L,source="Справка")
        val b=a.copy(id="second",name="Торговля",amount=4000L)
        kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            val tax=TaxBook(db)
            tax.record(a,emptyList())
            tax.record(b,emptyList())
            tax.pay(SettlementInput("",day,12000L,"card"),mapOf(a.id to 12000L))
        }
        click("Настройки")
        tapBatch("Налоги")
        tapBatch("31.03.2024 · ИП · Услуги · Оплачено")
        tapBatch("Изменить распределение")
        val confirm="Сохранить распределение"
        revealBatch(confirm)
        fun edit(label:String,value:String) {
            ui.onNode(hasText(label) and hasSetTextAction()).performTextReplacement(value)
            ui.mainClock.advanceTimeBy(100)
        }
        edit("Услуги · к 31.03.2024","80")
        revealBatch("Осталось распределить 40,00 ₽")
        edit("Торговля · к 31.03.2024","40")
        ui.onNodeWithText(confirm).assertIsNotEnabled()
        edit("Причина исправления","Сверка по квитанции")
        revealBatch("Оплачено → Осталось 40,00 ₽")
        revealBatch("Осталось 40,00 ₽ → Оплачено")
        tapBatch(confirm)
        revealBatch("История распределения")
        revealBatch("Сверка по квитанции")
        tapBatch("Изменить распределение")
        revealBatch("Предыдущие распределения")
        revealBatch("Торговля · № second · версия 1 · 0,00 ₽ → 40,00 ₽")
        kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            val s=db.taxes()
            check(s.book.live.size==1 && s.payments.size==2 && s.allocationChanges.size==2)
            check(s.due(a)==4000L && s.due(b)==0L)
        }
    }

    @Test fun taxPaymentScreenCanReuseAnExpenseAndRevokesSeparateConsentOnEdit() {
        val db=(ui.activity.application as PilotApplication).db
        val day="2024-03-31"
        val h=TaxBill("existing",1,true,regimes[1],"Проверка оплаты",day,day,day,"",12000L,source="Справка")
        val tx=Draft(kind=0,wallet="card",amount="120",day=day,label="Оплата",business=true)
        kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            TaxBook(db).record(h,emptyList())
            check(db.journal().commit(tx))
        }
        click("Настройки")
        tapBatch("Налоги")
        tapBatch("31.03.2024 · ИП · Проверка оплаты · Осталось 120,00 ₽")
        tapBatch("Оплатить или привязать расход")
        revealBatch("Дата платежа")
        fun edit(label:String,value:String) {
            ui.onNode(hasText(label) and hasSetTextAction()).performTextReplacement(value)
            ui.mainClock.advanceTimeBy(100)
        }
        edit("Дата платежа","31.03.2024")
        val confirm="Подтвердить оплату"
        val link="Привязать этот расход"
        revealBatch(link)
        ui.onNodeWithText(confirm).assertIsNotEnabled()
        toggleBatch(0)
        ui.onNodeWithText(confirm).assertIsEnabled()
        edit("Проверка оплаты · к 31.03.2024","100")
        edit("Проверка оплаты · к 31.03.2024","120")
        revealBatch(link)
        ui.onNodeWithText(confirm).assertIsNotEnabled()
        tapBatch(link)
        revealBatch("Будет привязан выбранный расход. Повторного списания не будет.")
        tapBatch(confirm)
        revealBatch("Платежи по обязательству")
        kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            val s=db.taxes()
            check(s.payments.single().document==tx.document && s.book.live.size==1)
            check(s.due(h)==0L)
        }
    }

    @Test fun taxMonthPreviewSurvivesSavingAndComparisonWhenBillAmountDoesNotChange() {
        val db=(ui.activity.application as PilotApplication).db
        val h=TaxBill("monthly",1,true,regimes[1],"Проверка месяца","2024-03-01","2024-03-31",
            "2024-05-01","Услуги",12000L,source="Уведомление")
        kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            TaxBook(db).record(h,emptyList())
        }
        click("Настройки")
        tapBatch("Налоги")
        tapBatch("01.05.2024 · ИП · Проверка месяца · Осталось 120,00 ₽")
        tapBatch("Уточнить начисление")
        fun edit(label:String,value:String)=ui.onNode(hasText(label) and hasSetTextAction()).performTextReplacement(value)
        edit("Конец периода","30.04.2024")
        edit("Причина изменения","Уточнена дата")
        fun impact() {
            revealBatch("03.2024 · изменение чистой прибыли +120,00 ₽")
            revealBatch("04.2024 · изменение чистой прибыли -120,00 ₽")
        }
        impact()
        tapBatch("Записать начисление")
        tapBatch("Сравнить версии 1 и 2")
        revealBatch("Изменение начисления · 0,00 ₽")
        impact()
    }

    @Test fun taxCorrectionShowsOriginalSelectionAndRequiresRenewedOverrideChoice() {
        val db=(ui.activity.application as PilotApplication).db
        val day="2024-03-01"
        val bill=TaxBill("confirm",1,true,regimes[0],"Проверка выбора",day,day,"2024-03-31",
            "Торговля",1000L,adjustment=850L,source="Справка",reason="Уточнение")
        val cash=Draft(kind=1,wallet="card",day=day,business=true,amount="1200",label="Заказ")
        kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            val j=db.journal()
            check(j.commit(cash))
            TaxBook(db).record(bill,listOf(TaxBasis(bill.id,1,cash.document,1,110000L,true,"Выписка")))
        }
        click("Настройки")
        tapBatch("Налоги")
        tapBatch("31.03.2024 · ИП · Проверка выбора · Осталось 8,50 ₽")
        tapBatch("Уточнить начисление")
        revealBatch("Операции к версии 1 · добавлено 0 · убрано 0 · изменено 0")
        fun field(label:String)=ui.onNode(hasText(label) and hasSetTextAction())
        field("Причина изменения").performTextReplacement("Учебная сверка")
        field("Исходное начисление, ₽").performTextReplacement("12")
        revealBatch("Без корректировки · 12,00 ₽ · Осталось 12,00 ₽")
        revealBatch("С корректировкой · 8,50 ₽ · Осталось 8,50 ₽")
        ui.onNodeWithText("Записать начисление").assertIsNotEnabled()
        tapBatch("Оставить прежнюю корректировку")
        ui.onNodeWithText("Записать начисление").assertIsEnabled()
        field("Исходное начисление, ₽").performTextReplacement("13")
        revealBatch("Оставить прежнюю корректировку")
        ui.onNodeWithText("Записать начисление").assertIsNotEnabled()
        tapBatch("Снять корректировку и взять исходное начисление")
        tapBatch("Записать начисление")
        revealBatch("Начислено 13,00 ₽ · оплачено 0,00 ₽")
        kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            val s=db.taxes()
            check(s.history.size==2 && s.history.last()==bill && s.latest.single().adjustment==null)
            check(s.sources(s.latest.single()).single().amount==110000L)
        }
    }

    @Test fun sharedTaxOperationShowsExcessAndRecomputesTheDraft() {
        val db=(ui.activity.application as PilotApplication).db
        val day="2024-03-01"
        val a=TaxBill("first",1,true,regimes[0],"Основная часть",day,day,"2024-03-31","Пример",1000L,source="Ведомость")
        val cash=Draft(kind=1,wallet="card",day=day,business=true,amount="900",label="Поступление")
        kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            check(db.journal().commit(cash))
            val tax=TaxBook(db)
            val line=TaxBasis(a.id,1,cash.document,1,60000L,true,"Первая доля")
            tax.record(a,listOf(line))
            tax.record(a.copy(id="second",name="Другое начисление"),listOf(line.copy(bill="second",amount=40000L,reason="Вторая доля")))
        }
        click("Настройки")
        tapBatch("Налоги")
        tapBatch("31.03.2024 · ИП · Основная часть · Осталось 10,00 ₽")
        tapBatch("Сверить доли по обязательствам · 1")
        revealBatch("Другое начисление · версия начисления 1 · 400,00 ₽")
        revealBatch("Основание · Вторая доля")
        revealBatch("Выбрано 1000,00 ₽ из 900,00 ₽")
        revealBatch("Сверх суммы операции · 100,00 ₽")
        tapBatch("Уточнить начисление")
        tapBatch("Сверить доли по обязательствам · 1")
        revealBatch("Показать исходные операции · выбрано 1")
        toggleBatch(0)
        ui.onNode(hasText("Учитываемая сумма, ₽") and hasSetTextAction()).performTextReplacement("500")
        revealBatch("Выбранные части совпадают с суммой операции.")
        ui.onNodeWithText("Сверх суммы операции · 100,00 ₽").assertDoesNotExist()
        kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            check(db.taxes().sources(a).single().amount==60000L)
        }
    }

    @Test fun openingBatchPreviewsOriginalSharesAndResetsApprovalAfterEdit() {
        val db=(ui.activity.application as PilotApplication).db
        val id=kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            db.catalogDao().seed()
            db.catalogDao().createVariant(Variant("f","film",1,"Полотно для проверки","290","кг"),
                mapOf("material" to "ПВД","width" to "20","gauge" to "80"))
            db.stockDao().savePlace(Place("s","Хранение"))
            db.stockDao().receive("open","f","s",java.time.LocalDate.now().toString(),"Документ",START_STOCK,
                listOf(Intake("2"),Intake("3"))).first()
        }
        click("Настройки")
        tapBatch("Склад")
        tapBatch("Полотно для проверки")
        tapBatch("История · "+id.take(8))
        tapBatch("Стоимость всей партии · 2 экз.")
        revealBatch("Исходное количество · 5 кг")
        fun field(name:String)=ui.onNode(hasText(name) and hasSetTextAction())
        field("Стоимость всей партии, ₽").performTextReplacement("100")
        field("Документ или основание").performTextReplacement("Ведомость")
        revealBatch("Стоимость · 40,00 ₽ · в остатке 40,00 ₽")
        revealBatch("Стоимость · 60,00 ₽ · в остатке 60,00 ₽")
        toggleBatch(0)
        ui.onNodeWithText("Записать стоимость партии").assertIsEnabled()
        field("Стоимость всей партии, ₽").performTextReplacement("150")
        ui.onNodeWithText("Записать стоимость партии").assertIsNotEnabled()
        revealBatch("Стоимость · 90,00 ₽ · в остатке 90,00 ₽")
        toggleBatch(0)
        tapBatch("Записать стоимость партии")
        revealBatch("Выбрать все")
        kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            check(db.stockDao().items().map {it.cost}==listOf(6000L,9000L))
        }
    }

    @Test fun sevenDayShortcutRefreshesCashWithoutChangingSection() {
        val db=(ui.activity.application as PilotApplication).db
        val now=java.time.LocalDate.now()
        kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            val j=db.journal()
            check(j.commit(Draft(kind=0,wallet="card",day=now.minusDays(6).toString(),amount="7",label="На границе")))
            check(j.commit(Draft(kind=0,wallet="card",day=now.minusDays(7).toString(),amount="3",label="Раньше")))
        }
        click("Настройки")
        tapBatch("Отчёты")
        tapBatch("Раздел · Бизнес")
        tapBatch("Деньги")
        revealBatch("На конец · 9990,00 RUB")
        tapBatch("Период")
        tapBatch("Последние 7 дней")
        revealBatch("Движения · Карта · -7,00 ₽")
        revealBatch("Раздел · Деньги")
        revealBatch("На конец · 9990,00 RUB")
        tapBatch("Период")
        tapBatch("Сегодня")
        revealBatch("На конец · 9990,00 RUB")
        ui.onNodeWithText("Движения · Карта · -7,00 ₽").assertDoesNotExist()
    }

    @Test fun correctingCardTermsShowsBothDeadlinesAndResetsConsentOnEachEdit() {
        val db=(ui.activity.application as PilotApplication).db
        val c=Contract("card",1,CREDIT,"source","2024-01-01","2024-01-31",minimumDue=10000L,
            due="2024-02-05",graceAmount=15000L,graceDate="2024-02-10")
        kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            val dao=db.journal()
            dao.addWallet(Wallet("source","Расчётный","RUB",50000L,c.start))
            dao.saveContract(c)
            dao.settle("card",1,c.end,"2024-02-06",4000L,300L,"Часть")
        }
        click("Настройки")
        tapBatch("Банковские продукты")
        tapBatch("Изменить условия или добавить выписку")
        fun field(name:String)=ui.onNode(hasText(name) and hasSetTextAction())
        field("Внести до · ДД.ММ.ГГГГ").performTextReplacement("06.02.2024")
        revealBatch("Было · 05.02.2024 · 100,00 RUB · не хватает 100,00 RUB")
        revealBatch("Станет · 06.02.2024 · 100,00 RUB · не хватает 60,00 RUB")
        revealBatch("Станет · 10.02.2024 · 150,00 RUB · не хватает 110,00 RUB")
        ui.onNodeWithText("Сохранить условия").assertIsNotEnabled()
        toggleBatch(0)
        ui.onNodeWithText("Сохранить условия").assertIsEnabled()
        field("Для сохранения льготы").performTextReplacement("170")
        ui.onNodeWithText("Сохранить условия").assertIsNotEnabled()
        revealBatch("Станет · 10.02.2024 · 170,00 RUB · не хватает 130,00 RUB")
        toggleBatch(0)
        tapBatch("Сохранить условия")
        revealBatch("Разница до суммы для льготы на её дату · 130,00")
        tapBatch("История условий")
        revealBatch("Срок платежа · 05.02.2024")
        revealBatch("Срок платежа · 06.02.2024")
    }

    @Test fun depositDayViewDistinguishesReceivedInterestFromRecalculatedTotal() {
        val db=(ui.activity.application as PilotApplication).db
        val c=Contract("card",1,DEPOSIT,"out","2024-02-28","2024-02-29",
            "28.02.2024 28.02.2024 10\n29.02.2024 29.02.2024 20",calendar=0,capitalise=true)
        kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            val dao=db.journal()
            dao.addWallet(Wallet("out","Получатель","RUB",0,c.start))
            dao.saveContract(c)
            dao.settle("card",1,c.end,c.end,800L,0,"Уточнение")
        }
        click("Настройки")
        tapBatch("Банковские продукты")
        tapBatch("По дням · 29.02.2024")
        revealBatch("28.02.2024 · 10% годовых · дней в году 366")
        revealBatch("29.02.2024 · 20% годовых · дней в году 366")
        revealBatch("Итог по текущим данным · 8,20 RUB")
        revealBatch("С начала периода · 2,73 RUB")
        revealBatch("С начала периода · 8,20 RUB")
        revealBatch("Получено · 8,00 RUB · 29.02.2024")
        tapBatch("Скрыть расчёт по дням")
        ui.onNodeWithText("С начала периода · 8,20 RUB").assertDoesNotExist()
    }

    @Test fun compareRevenueAndReceiptsReturnsToTheSameMonthAfterDetail() {
        val db=(ui.activity.application as PilotApplication).db
        val first="2024-01-10"
        val next="2024-02-04"
        kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            db.tradeDao().saveParty(Party("person","Покупатель",customer=true))
            val sales=Sales(db)
            val deal=Deal("visit","person",first,service="Консультация")
            sales.create(deal,listOf(Sold(deal.id,"service","1","900","услуга")))
            sales.deliver(Handover("done",deal.id,first),emptyMap())
            sales.receipt("person",SettlementInput("",first,20000L,"card"),mapOf(deal.id to 20000L))
            sales.receipt("person",SettlementInput("",next,75000L,"card"),mapOf(deal.id to 70000L))
        }
        click("Настройки")
        tapBatch("Отчёты")
        revealBatch("Сверить с оплатами покупателей")
        ui.onAllNodes(hasSetTextAction())[0].performTextReplacement("01.02.2024")
        ui.onAllNodes(hasSetTextAction())[1].performTextReplacement("29.02.2024")
        tapBatch("Рассчитать")
        revealBatch("Выручка · 900,00 ₽")
        tapBatch("Сверить с оплатами покупателей")
        revealBatch("Получено за период · 750,00 ₽")
        revealBatch("Вычесть · пока вне выручки · 50,00 ₽")
        revealBatch("Выручка по оплатам совпала · 900,00 ₽")
        tapBatch("Добавить · из прежних оплат · 200,00 ₽")
        revealBatch("Расшифровка · 200,00 ₽")
        tapBatch("Назад")
        revealBatch("Выручка по оплатам совпала · 900,00 ₽")
        ui.onAllNodes(hasSetTextAction())[0].performTextReplacement("01.01.2024")
        tapBatch("Рассчитать")
        tapBatch("Сверить с оплатами покупателей")
        revealBatch("Получено за период · 950,00 ₽")
        revealBatch("Добавить · из прежних оплат · 0,00 ₽")
        revealBatch("Выручка по оплатам совпала · 900,00 ₽")
    }

    @Test fun revenueExportReturnsWithPeriodAndRequiresNewConsent() {
        click("Настройки")
        tapBatch("Отчёты")
        revealBatch("Сверить с оплатами покупателей")
        ui.onAllNodes(hasSetTextAction())[0].performTextReplacement("01.02.2024")
        ui.onAllNodes(hasSetTextAction())[1].performTextReplacement("29.02.2024")
        tapBatch("Рассчитать")
        tapBatch("Сверить с оплатами покупателей")
        tapBatch("Сверка выручки в Excel и PDF")
        revealBatch("Сверка выручки")
        revealBatch(dateLabel("2024-02-01")+" — "+dateLabel("2024-02-29"))
        ui.onNodeWithText("Отчёт Excel").assertIsNotEnabled()
        ui.onNodeWithText("Отчёт PDF").assertIsNotEnabled()
        ui.onNodeWithText("Сверить отчёт Excel с журналом").assertIsEnabled()
        toggleBatch(0)
        ui.onNodeWithText("Отчёт PDF").assertIsEnabled()
        tapBatch("Назад")
        revealBatch("Скрыть сверку выручки")
        tapBatch("Сверка выручки в Excel и PDF")
        revealBatch(dateLabel("2024-02-01")+" — "+dateLabel("2024-02-29"))
        ui.onNodeWithText("Отчёт Excel").assertIsNotEnabled()
    }

    @Test fun reviewUnselectedTaxRowsKeepsDecisionVisibleUntilExplicitRefresh() {
        val db=(ui.activity.application as PilotApplication).db
        val day="2024-03-01"
        val h=TaxBill("sources",1,true,regimes[0],"Учебный расчёт",day,day,"2024-03-31","Торговля",1000L,source="Пример")
        val cost=Draft(kind=0,wallet="card",day=day,business=true,amount="35",label="Упаковка")
        kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            TaxBook(db).record(h,emptyList())
            check(db.journal().commit(cost))
            check(db.journal().commit(Draft(kind=1,wallet="card",day=day,business=false,amount="70",label="Подарок")))
        }
        click("Настройки")
        tapBatch("Налоги")
        tapBatch("31.03.2024 · ИП · Учебный расчёт · Осталось 10,00 ₽")
        revealBatch("Вне выбора · ИП · 1 · доходы 0,00 ₽ · расходы 35,00 ₽")
        tapBatch("Уточнить начисление")
        revealBatch("Показать исходные операции · выбрано 0")
        toggleBatch(0)
        tapBatch("Показать невыбранные операции")
        revealBatch("Не выбрано · ИП · 1")
        toggleBatch(2)
        revealBatch("Не выбрано · ИП · 0")
        ui.onNode(hasText("Основание включения или исключения") and hasSetTextAction()).performTextReplacement("Сверка")
        tapBatch("Обновить список невыбранных")
        ui.onNodeWithText("Включено в расчёт").assertDoesNotExist()
        tapBatch("Показать все операции периода")
        ui.onNode(hasText("Основание включения или исключения") and hasSetTextAction()).assertTextContains("Сверка")
        kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            check(db.taxes().sources(h).isEmpty() && db.taxes().due(h)==1000L)
        }
    }

    @Test fun existingCreditOpensJournalAndLinksWithoutAnotherDebit() {
        val db=(ui.activity.application as PilotApplication).db
        val terms=Contract("card",1,CREDIT,"source","2024-01-01","2024-01-31",
            minimumDue=10000,due="2024-02-05",graceAmount=15000,graceDate="2024-02-10")
        val original=Draft(kind=2,wallet="source",target="card",amount="100",fee="3",day=terms.due)
        kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            val dao=db.journal()
            dao.addWallet(Wallet("source","Тестовый счёт","RUB",50000,"2024-02-01"))
            dao.saveContract(terms)
            check(dao.commit(original))
        }
        click("Настройки")
        tapBatch("Банковские продукты")
        tapBatch("Внести платёж")
        revealBatch("По плану 100,00 RUB")
        ui.onAllNodes(hasSetTextAction())[0].performTextReplacement("05.02.2024")
        revealBatch("Похожие переводы · 1")
        val submit="Подтвердить по выписке"
        ui.onNodeWithText(submit).assertIsNotEnabled()
        tapBatch("Это отдельный платёж")
        ui.onNodeWithText(submit).assertIsEnabled()
        ui.onAllNodes(hasSetTextAction())[2].performTextReplacement("3")
        revealBatch("Спишется с учётом комиссии · 103,00 RUB")
        ui.onNodeWithText(submit).assertIsNotEnabled()
        tapBatch("Это отдельный платёж")
        tapBatch("Проверить переводы из журнала")
        revealBatch("Выбрать перевод")
        tapBatch("Назад")
        revealBatch("Спишется с учётом комиссии · 103,00 RUB")
        revealBatch("Похожие переводы · 1")
        ui.onNodeWithText(submit).assertIsNotEnabled()
        tapBatch("Проверить переводы из журнала")
        tapBatch("Выбрать перевод")
        tapBatch("Привязать перевод")
        revealBatch("Зачислено по выписке · 100,00 RUB")
        kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            val ledger=db.journal().ledger()
            check(ledger.balances.getValue("source")==39700L)
            check(terms.cardProgress(ledger).rows.single().revision.document==original.document)
        }
    }

    @Test fun referenceAmountsRemainLocalAndResetOnAppliedPeriodChange() {
        click("Настройки")
        tapBatch("Отчёты")
        tapBatch("Разобрать прибыль по статьям")
        tapBatch("Сравнить с ведомостью")
        val field="Сумма по ведомости, ₽"
        fun enter(value:String)=ui.onNode(hasText(field) and hasSetTextAction()).performTextReplacement(value)
        revealBatch("Введите сумму для сравнения")
        enter("0,01")
        revealBatch("В отчёте меньше на 0,01 ₽")
        tapBatch("Скрыть сверку с ведомостью")
        tapBatch("Сравнить с ведомостью")
        revealBatch("В отчёте меньше на 0,01 ₽")
        tapBatch("Очистить суммы ведомости")
        revealBatch("Введите сумму для сравнения")
        enter("0")
        revealBatch("Совпало · 1   Расхождений · 0   Не сверено · 0")
        ui.onAllNodes(hasSetTextAction())[0].performTextReplacement("01.02.2024")
        ui.onAllNodes(hasSetTextAction())[1].performTextReplacement("29.02.2024")
        tapBatch("Рассчитать")
        tapBatch("Разобрать прибыль по статьям")
        tapBatch("Сравнить с ведомостью")
        revealBatch("Введите сумму для сравнения")
        ui.onNodeWithText("Очистить суммы ведомости").assertDoesNotExist()
    }

    @Test fun profitComponentReportReturnsToSamePeriodWithFreshConsent() {
        click("Настройки")
        tapBatch("Отчёты")
        revealBatch("Разобрать прибыль по статьям")
        ui.onAllNodes(hasSetTextAction())[0].performTextReplacement("01.02.2024")
        ui.onAllNodes(hasSetTextAction())[1].performTextReplacement("29.02.2024")
        tapBatch("Рассчитать")
        tapBatch("Разобрать прибыль по статьям")
        revealBatch("Суммы по статьям совпали с отчётом.")
        tapBatch("Статьи прибыли в Excel и PDF")
        revealBatch("Прибыль по статьям")
        revealBatch(dateLabel("2024-02-01")+" — "+dateLabel("2024-02-29"))
        ui.onNodeWithText("Отчёт Excel").assertIsNotEnabled()
        toggleBatch(0)
        ui.onNodeWithText("Отчёт PDF").assertIsEnabled()
        tapBatch("Назад")
        revealBatch("Скрыть статьи прибыли")
        tapBatch("Статьи прибыли в Excel и PDF")
        ui.onNodeWithText("Отчёт PDF").assertIsNotEnabled()
    }

    @Test fun interestPeriodDrillDownHidesLaterPaymentWhenAsOfChanges() {
        val db=(ui.activity.application as PilotApplication).db
        val c=Contract("card",1,DEPOSIT,"out","2024-02-28","2024-02-29",
            "28.02.2024 29.02.2024 10",calendar=0,capitalise=true)
        val before=kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            val dao=db.journal()
            dao.addWallet(Wallet("out","Получатель","RUB",0,c.start))
            dao.saveContract(c)
            dao.settle("card",1,c.end,"2024-03-01",550L,0,"По выписке")
            dao.ledger()
        }
        click("Настройки")
        tapBatch("Банковские продукты")
        tapBatch("Выплаты на дату сверки")
        revealBatch("Зачислено 01.03.2024 · 5,50 RUB")
        revealBatch("Отклонение · 0,04 RUB")
        tapBatch("Сверить на конец срока")
        revealBatch("Завершённые периоды без подтверждения · 5,46 RUB")
        tapBatch("Выплаты на дату сверки")
        revealBatch("29.02.2024 · Без подтверждения")
        revealBatch("План выплаты · 5,46 RUB")
        ui.onNodeWithText("Зачислено 01.03.2024 · 5,50 RUB").assertDoesNotExist()
        ui.onNodeWithText("Отклонение · 0,04 RUB").assertDoesNotExist()
        kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            check(db.journal().ledger()==before)
        }
    }

    @Test fun depositStatementSwitchesBetweenMaturityAndLateCreditWithoutReposting() {
        val db=(ui.activity.application as PilotApplication).db
        val c=Contract("card",1,DEPOSIT,"out","2024-02-28","2024-02-29",
            "28.02.2024 29.02.2024 10",calendar=0,capitalise=true)
        val initial=kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            val dao=db.journal()
            dao.addWallet(Wallet("out","Получатель","RUB",0,c.start))
            dao.saveContract(c)
            dao.settle("card",1,c.end,"2024-03-01",550L,0,"По выписке")
            dao.ledger()
        }
        click("Настройки")
        tapBatch("Банковские продукты")
        revealBatch("Из них после окончания срока · 5,50 RUB")
        revealBatch("Факт минус план по этим выплатам · 0,04 RUB")
        tapBatch("Сверить на конец срока")
        revealBatch("Завершённые периоды без подтверждения · 5,46 RUB")
        revealBatch("Получено к этой дате · 0,00 RUB")
        ui.onNodeWithText("Из них после окончания срока · 5,50 RUB").assertDoesNotExist()
        tapBatch("Сверить на сегодня")
        revealBatch("Получено к этой дате · 5,50 RUB")
        kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            check(db.journal().ledger()==initial)
        }
    }

    @Test fun cancelledExpenseCanBeReviewedRemovedAndRestoredInsideTaxDraft() {
        val db=(ui.activity.application as PilotApplication).db
        val day="2024-03-01"
        val h=TaxBill("removed",1,true,regimes[0],"Уточнение марта",day,day,"2024-03-31","Торговля",1000,source="Пример")
        val cost=Draft(kind=0,wallet="card",day=day,business=true,amount="90",label="Поставка")
        val line=TaxBasis(h.id,1,cost.document,1,4200,true,"Проверка доли")
        val prefix=cost.document.take(8)
        val before=kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            val j=db.journal()
            check(j.commit(cost))
            TaxBook(db).record(h,listOf(line))
            check(j.commit(j.history(cost.document).first().edit(),cancel=true))
            db.taxes()
        }
        click("Настройки")
        tapBatch("Налоги")
        tapBatch("31.03.2024 · ИП · Уточнение марта · Осталось 10,00 ₽")
        tapBatch("Уточнить начисление")
        ui.onNode(hasText("Причина изменения") and hasSetTextAction()).performTextReplacement("Отмена")
        tapBatch("Проверить исходные операции")
        revealBatch("Расход по документу · 90,00 ₽")
        revealBatch("Включено · 42,00 ₽")
        revealBatch("Основание · Проверка доли")
        revealBatch("В журнале операция отменена")
        ui.onNodeWithText("Записать начисление").assertIsNotEnabled()
        tapBatch("Убрать из уточнения · "+prefix)
        revealBatch("Убрано из уточнения · 1")
        ui.onNodeWithText("Записать начисление").assertIsEnabled()
        tapBatch("Вернуть в уточнение · Поставка · "+prefix)
        revealBatch("Основание · Проверка доли")
        ui.onNodeWithText("Записать начисление").assertIsNotEnabled()
        kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            check(db.taxes()==before)
        }
    }

    @Test fun lateJournalExpenseCanReturnFromConfirmedPeriodNoticeWithoutPosting() {
        val db=(ui.activity.application as PilotApplication).db
        val day=java.time.LocalDate.now().toString()
        val bill=TaxBill("test",1,false,regimes.last(),"Учебный период",day,day,day,"",1000L,
            source="Пример",confirmed=true)
        kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            TaxBook(db).record(bill,emptyList())
        }
        click("Расход")
        type(0,"45")
        type(1,"Упаковка")
        tapBatch("Сохранить")
        val notice="Сверенные начисления без решения по операции · 1"
        ui.waitUntil(15000) {ui.onAllNodesWithText(notice).fetchSemanticsNodes().isNotEmpty()}
        ui.onNode(hasText("Назад") and hasAnyAncestor(isDialog())).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        revealBatch("45")
        kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            check(db.journal().ledger().live.isEmpty())
        }
        tapBatch("Сохранить")
        tapBatch("Подтвердить")
        awaitText("9955,00 ₽")
        click("Упаковка")
        revealBatch("Вне выбора в сверенных начислениях · 1")
        tapBatch("К журналу")
        click("Отменить")
        ui.waitUntil(15000) {ui.onAllNodesWithText(notice).fetchSemanticsNodes().isNotEmpty()}
        click("Удалить")
        awaitText("10000,00 ₽")
        kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            val state=db.taxes()
            check(state.basis.isEmpty() && state.latest.single()==bill && state.book.live.isEmpty())
        }
    }

    @Test fun processScreenKeepsTheDraftWhenCopyingAPublishedVersion() {
        prepareBatch()
        val db=(ui.activity.application as PilotApplication).db
        val pending=kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            val dao=db.recipeDao()
            val first=dao.versions().single()
            val draft=ProcessPlan(first.copy(name="Сборка с запасом"),dao.rules(first.id,1).map {
                if(it.role==INPUT) it.copy(formula="3") else it
            })
            dao.save(draft,db.stockDao().snapshot(db.catalogDao().catalog()),"s","1",true)
            requireNotNull(dao.readDraft(first.id))
        }
        click("Настройки")
        tapBatch("Производство")
        tapBatch("Моя сборка · версия 1")
        revealBatch("Открыть черновик")
        ui.onNodeWithText("Сохранить новую версию").assertDoesNotExist()
        ui.onNodeWithText("Сохранить черновик").assertDoesNotExist()
        tapBatch("Создать копию")
        tapBatch("Сохранить новую версию")
        revealBatch("Моя сборка · копия · версия 1")
        tapBatch("Моя сборка · версия 1")
        tapBatch("Открыть черновик")
        revealBatch("Черновик процесса")
        revealBatch("Сборка с запасом")
        kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            check(db.recipeDao().readDraft("p")==pending)
        }
        tapBatch("Сохранить новую версию")
        revealBatch("Сборка с запасом · версия 2")
        kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            val dao=db.recipeDao()
            check(dao.readDraft("p")==null)
            check(dao.rules("p",2).single {it.role==INPUT}.formula=="3")
            check(dao.rules("p",1).single {it.role==INPUT}.formula=="2")
            check(db.workshopDao().batches().single().version==1)
        }
    }

    @Test fun weeklyHistoryPresentsCreationAndAcceptanceBesideTheCorrectCopy() {
        val app=ui.activity.application as PilotApplication
        val prefs=app.getSharedPreferences("schedule",android.content.Context.MODE_PRIVATE)
        check(prefs.edit().putString("copy_2026-02-02","sent:hidden")
            .putString("owner_2026-02-02","former")
            .putString("createdAt_2026-02-02","2026-02-03T11:03:02+03:00")
            .putString("acceptedAt_2026-02-02","2026-02-10T20:18:19+04:00")
            .putString("accepted","hidden-receipt")
            .putString("copy_2026-02-09","uncertain")
            .putString("acceptedAt_2026-02-09","2026-02-13T18:39:13Z").commit())
        try {
            click("Настройки")
            tapBatch("Excel, PDF и полная копия")
            tapBatch("Еженедельные копии и Gmail")
            revealBatch("Неделя с 02.02.2026")
            revealBatch("Прежнее расписание")
            revealBatch("Создана · 03.02.2026 11:03:02 UTC+03:00")
            revealBatch("Gmail принял · 10.02.2026 20:18:19 UTC+04:00")
            revealBatch("Неделя с 09.02.2026")
            ui.onNodeWithText("13.02.2026",substring=true).assertDoesNotExist()
            ui.onNodeWithText("hidden",substring=true).assertDoesNotExist()
            check(!MailPlan(app).active && prefs.getString("copy_2026-02-09",null)=="uncertain")
        } finally {
            prefs.edit().remove("copy_2026-02-02").remove("owner_2026-02-02")
                .remove("createdAt_2026-02-02").remove("acceptedAt_2026-02-02")
                .remove("copy_2026-02-09").remove("acceptedAt_2026-02-09").remove("accepted").commit()
        }
    }

    @Test fun customerFileConsentIsIndependentOfFullWorkbookAndClearsOnChange() {
        val db=(ui.activity.application as PilotApplication).db
        kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            db.tradeDao().saveParty(Party("limited","Учебный покупатель",customer=true))
        }
        fun approveReport() {
            ui.onAllNodes(isToggleable()).onLast()
                .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
            ui.onNodeWithText("Отчёт PDF").assertIsEnabled()
            ui.onNodeWithText("Выгрузить полную книгу").assertIsNotEnabled()
        }
        click("Настройки")
        tapBatch("Excel, PDF и полная копия")
        tapBatch("Клиент для отчёта · Все")
        tapBatch("Учебный покупатель")
        revealBatch("Содержание · Внутренний отчёт")
        approveReport()
        tapBatch("Содержание · Внутренний отчёт")
        tapBatch("Только расчёты")
        revealBatch("Содержание · Только расчёты")
        ui.onNodeWithText("Отчёт PDF").assertIsNotEnabled()
        ui.onNodeWithText("Отчёт Excel").assertIsNotEnabled()
        ui.onNodeWithText("Сверить отчёт Excel с журналом").assertIsEnabled()
        approveReport()
        tapBatch("Клиент для отчёта · Учебный покупатель")
        tapBatch("Все")
        ui.onNodeWithText("Содержание · Только расчёты").assertDoesNotExist()
        ui.onNodeWithText("Отчёт Excel").assertIsNotEnabled()
        ui.onNodeWithText("Выгрузить полную книгу").assertIsNotEnabled()
    }

    @Test fun openingCorrectionRequiresNewConsentAfterChangeAndShowsHistory() {
        val db=(ui.activity.application as PilotApplication).db
        kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            val contact=Party("opening","Покупатель",supplier=false,customer=true)
            db.tradeDao().saveParty(contact)
            val debt=db.addTradeOpening(contact,true,"А1","2026-03-31",30000L)
            check(db.journal().commit(debt.tradePayment("card","2026-04-01",11000L)))
        }
        click("Настройки")
        tapBatch("Закупки")
        tapBatch("Контрагенты")
        tapBatch("Долги до переноса")
        tapBatch("Исправить сумму")
        revealBatch("Уже погашено · 110,00 ₽")
        fun enter(index:Int,value:String) {
            ui.onAllNodes(hasSetTextAction())[index]
                .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.SetText) {set->
                    check(set(androidx.compose.ui.text.AnnotatedString(value)))
                }
        }
        enter(0,"109")
        revealBatch("Сумма меньше погашений. Сначала сверьте платежи в журнале.")
        enter(0,"240")
        enter(1,"Сверка с актом")
        revealBatch("Остаток долга · 190,00 → 130,00 ₽")
        toggleBatch(0)
        ui.onNodeWithText("Сохранить исправление").assertIsEnabled()
        enter(0,"250")
        revealBatch("Остаток долга · 190,00 → 140,00 ₽")
        ui.onNodeWithText("Сохранить исправление").assertIsNotEnabled()
        toggleBatch(0)
        tapBatch("Сохранить исправление")
        tapBatch("Исправления · 1")
        revealBatch("Сверка с актом")
        revealBatch("31.03.2026 · 250,00 ₽ · осталось 140,00 ₽")
        tapBatch("Назад")
        tapBatch("Назад")
    }

    @Test fun taxDetailAndEditorKeepForeignOperationsOutOfRubleSelection() {
        val db=(ui.activity.application as PilotApplication).db
        val day="2024-03-01"
        val h=TaxBill("fx",1,true,regimes.first(),"Валютная сверка",day,day,"2024-03-31","Торговля",1000L,source="Пример")
        kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            val j=db.journal()
            check(j.commit(Draft(kind=1,wallet="cash",day=day,business=true,amount="20.25",incomeRub="2000",label="Оплата")))
            check(j.commit(Draft(kind=0,wallet="cash",day=day,business=true,amount="5",label="Пакеты")))
            check(j.commit(Draft(kind=0,wallet="cash",day=day,business=false,amount="7",label="Личное")))
            TaxBook(db).record(h,emptyList())
        }
        click("Настройки")
        tapBatch("Налоги")
        tapBatch("31.03.2024 · ИП · Валютная сверка · Осталось 10,00 ₽")
        revealBatch("Валютные операции · ИП · 2")
        revealBatch("USD · доходы 20,25 · расходы 5,00")
        tapBatch("Показать операции USD")
        revealBatch("01.03.2024 · Доход · 20,25 USD")
        revealBatch("01.03.2024 · Расход · 5,00 USD")
        ui.onNodeWithText("01.03.2024 · Расход · 7,00 USD").assertDoesNotExist()
        tapBatch("Скрыть операции USD")
        tapBatch("Уточнить начисление")
        revealBatch("Валютные операции · ИП · 2")
        tapBatch("Показать операции USD")
        revealBatch("01.03.2024 · Доход · 20,25 USD")
        toggleBatch(0)
        revealBatch("Не выбрано · ИП · 0")
        ui.onNodeWithText("Включено в расчёт").assertDoesNotExist()
        kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            check(db.taxes().sources(h).isEmpty() && db.taxes().due(h)==1000L)
        }
    }

    @Test fun backupBalancePreviewShowsBothValuesAndClosesWithoutReplacingProfile() {
        val app=ui.activity.application as PilotApplication
        val code=JournalBackup.recoveryCode()
        fun snapshot()=kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {app.db.exportAll()}
        val before=snapshot()
        val incoming=before.copy(sheets=before.sheets.map {sheet->
            if(sheet.name!="Wallet") sheet else sheet.copy(rows=sheet.rows.map {r->
                if(r[sheet.columns.indexOf("id")]!="card") r else r.toMutableList().apply {
                    set(sheet.columns.indexOf("opening"),"1200000")
                }
            })
        })
        val file=java.io.File(app.cacheDir,"training-balances.fsb")
        try {
            file.writeBytes(FullBackup.seal(incoming,code))
            click("Настройки")
            tapBatch("Excel, PDF и полная копия")
            revealBatch("Проверить копию")
            ui.onNode(hasSetTextAction() and hasText("Ключ восстановления")).performTextReplacement(code)
            tapBatch("Проверить копию")
            val activity=ui.activity
            ui.runOnIdle {
                val request=org.robolectric.Shadows.shadowOf(activity).nextStartedActivityForResult
                check(request.intent.action==android.content.Intent.ACTION_OPEN_DOCUMENT)
                val data=android.content.Intent().setData(android.net.Uri.fromFile(file))
                check(activity.activityResultRegistry.dispatchResult(request.requestCode,android.app.Activity.RESULT_OK,data))
            }
            tapBatch("Сравнить остатки до замены")
            revealBatch("Было · Карта · 10000,00 RUB · card")
            revealBatch("Стало · Карта · 12000,00 RUB · card")
            ui.onNodeWithText("Подтвердить замену").assertDoesNotExist()
            tapBatch("К проверке файла")
            ui.onNodeWithText("Подтвердить замену").assertIsNotEnabled()
            tapBatch("Закрыть сверку")
            tapBatch("Закрыть без загрузки")
            revealBatch("Сверка отменена. Журнал не изменён.")
            check(snapshot().sheets==before.sheets)
        } finally {file.delete()}
    }

    @Test fun clientCardCanSettlePriorBalanceWithoutCreatingAnAdvance() {
        val db=(ui.activity.application as PilotApplication).db
        val cutoff=java.time.LocalDate.now().minusDays(2).toString()
        val p=Party("prior","Сверка",city="Город",customer=true,supplier=false)
        kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            db.tradeDao().saveParty(p)
            db.addTradeOpening(p,true,"А1",cutoff,30000L)
        }
        click("Настройки")
        tapBatch("Продажи и услуги")
        tapBatch("Сверка · Город")
        revealBatch("Долг покупателя за всё время 300,00 ₽")
        revealBatch("До переноса · А1 · на конец периода 300,00 ₽")
        tapBatch("Долги до переноса")
        tapBatch("Внести погашение")
        tapBatch("Записать получение")
        revealBatch(dateLabel(cutoff)+" · 300,00 ₽ · осталось 0,00 ₽")
        tapBatch("Назад")
        revealBatch("Долг покупателя за всё время 0,00 ₽")
        revealBatch("На конец периода · долг 0,00 ₽ · аванс 0,00 ₽")
        kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            val state=db.salesState()
            check(state.receipts.isEmpty() && state.trade.book.live.size==1)
        }
    }

    @Test fun supplierHistoryReturnsToSelectedCutoffAndContactSearch() {
        val db=(ui.activity.application as PilotApplication).db
        kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            db.catalogDao().seed()
            db.catalogDao().createVariant(Variant("v","tape",1,"Лента","200","шт"),emptyMap())
            db.stockDao().savePlace(Place("s","Ангар"))
            db.tradeDao().saveParty(Party("p","Поставщик",address="Береговая"))
            db.tradeDao().saveParty(Party("q","Другой контакт"))
            val p=Purchases(db)
            p.receive(Purchase("one",1,"p","p","s","2026-03-31",8000L),
                listOf(PurchasePart("v",listOf("5"),80000L,weightKg="2")))
            p.pay("one",SettlementInput("Доставка","2026-04-01",8000L,"card"))
        }
        click("Настройки")
        tapBatch("Закупки")
        tapBatch("Контрагенты")
        val search="Имя, телефон, город или адрес"
        ui.onNode(hasText(search) and hasSetTextAction()).performTextReplacement("Береговая")
        tapBatch("Расчёты по закупкам")
        revealBatch("Наш долг · 800,00 ₽")
        ui.onNode(hasText("На конец дня · ДД.ММ.ГГГГ") and hasSetTextAction()).performTextReplacement("31.03.2026")
        revealBatch("Наш долг · 880,00 ₽")
        tapBatch("31.03.2026 · Доставка · № one")
        revealBatch("31.03.2026 · № one · версия 1")
        tapBatch("Назад")
        revealBatch("За доставку до склада · 80,00 ₽")
        tapBatch("Долги до переноса")
        revealBatch("Добавить остаток")
        tapBatch("Назад")
        revealBatch("Наш долг · 880,00 ₽")
        tapBatch("Назад")
        revealBatch("Контрагенты")
        ui.onNode(hasText(search) and hasSetTextAction()).assertTextContains("Береговая")
        ui.onNodeWithText("Другой контакт").assertDoesNotExist()
    }

    @Test fun firstPurchaseCreatesItsDirectoriesAndPostsOnlyAfterConfirmation() {
        val db=(ui.activity.application as PilotApplication).db
        fun field(label:String,value:String) {
            ui.onNode(hasText(label) and hasSetTextAction()).performTextReplacement(value)
        }
        click("Настройки")
        tapBatch("Закупки")
        tapBatch("Новая закупка")
        revealBatch("Приёмка")
        field("Описание","Первая приёмка")
        field("Заказ · номер или ссылка","Заказ А")
        tapBatch("Добавить склад")
        field("Название склада","Мастерская")
        tapBatch("Сохранить склад")
        revealBatch("Склад · Мастерская")
        tapBatch("Добавить поставщика")
        field("Имя или организация","Материалы")
        tapBatch("Сохранить контакт")
        revealBatch("Поставщик · Материалы")
        tapBatch("Создать позицию")
        tapBatch("Тип позиции · Плёнка")
        tapBatch("Скотч")
        revealBatch("Скотч · версия 1")
        field("Название позиции","Лента")
        tapBatch("Сохранить позицию")
        revealBatch("Добавить строку")
        field("Количество в шт","5")
        field("Цена, ₽/шт","20")
        field("Общая масса строки в кг · для доставки","2")
        tapBatch("Добавить строку")
        revealBatch("Лента · 5 · 100,00 ₽")
        field("Входящая доставка, ₽","15")
        field("Поставщику, ₽ · пусто для оплаты позже","40")
        tapBatch("Добавить перевозчика")
        field("Имя или организация","Транспорт")
        tapBatch("Сохранить контакт")
        revealBatch("Перевозчик · Транспорт")
        revealBatch("Лента · 5 · 100,00 ₽")
        kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            val before=db.tradingState()
            check(before.book.live.isEmpty() && before.stock.items.isEmpty() && before.data.latest.isEmpty())
        }
        tapBatch("Принять на склад")
        revealBatch("Осталось оплатить 60,00 ₽")
        revealBatch("Осталось оплатить 15,00 ₽")
        kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            val state=db.tradingState()
            val h=state.data.latest.single()
            check(h.note=="Первая приёмка" && h.orderRef=="Заказ А" && h.freight==1500L)
            check(state.name(h.carrier)=="Транспорт" && state.name(h.supplier)=="Материалы")
            check(state.stock.items.single().place==h.place && state.book.live.single().amount == -4000L)
        }
    }

    @Test fun purchaseCanReuseBuyerAndKeepUnfinishedLineAcrossEditors() {
        val db=(ui.activity.application as PilotApplication).db
        val buyer=Party("buyer","Оптовик",customer=true,supplier=false,city="Город")
        kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            db.tradeDao().saveParty(buyer)
            db.stockDao().savePlace(Place("wh","Основной"))
            db.catalogDao().seed()
            db.catalogDao().createVariant(Variant("v","tape",1,"Лента","","шт"),emptyMap())
        }
        fun field(label:String,value:String) {
            ui.onNode(hasText(label) and hasSetTextAction()).performTextReplacement(value)
        }
        click("Настройки")
        tapBatch("Закупки")
        tapBatch("Новая закупка")
        revealBatch("Приёмка")
        field("Количество в шт","3")
        field("Цена, ₽/шт","30")
        tapBatch("Добавить склад")
        field("Название склада","Отменённый склад")
        tapBatch("Назад")
        tapBatch("Добавить поставщика")
        field("Имя или организация","Оптовик")
        tapBatch("Добавить роль поставщика · Оптовик · Город")
        revealBatch("Поставщик · Оптовик")
        tapBatch("Создать позицию")
        field("Название позиции","Лента новая")
        tapBatch("Сохранить позицию")
        revealBatch("После добавления начатой строки будет выбрана позиция «Лента новая».")
        tapBatch("Добавить строку")
        revealBatch("Лента · 3 · 90,00 ₽")
        revealBatch("Позиция · Лента новая · Лента новая")
        tapBatch("Назад")
        revealBatch("Новая закупка")
        kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            val state=db.tradingState()
            check(state.data.directory.single()==buyer.copy(supplier=true))
            check(state.places.single().name=="Основной" && state.catalog.variants.size==2)
            check(state.book.live.isEmpty() && state.stock.items.isEmpty() && state.data.latest.isEmpty())
        }
    }

    @Test fun disablingBuyerKeepsHistoryAndExplicitReactivationInCard() {
        val db=(ui.activity.application as PilotApplication).db
        val day=java.time.LocalDate.now().toString()
        val p=Party("buyer","Партнёр",city="Город",customer=true)
        kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            db.tradeDao().saveParty(p)
            Sales(db).create(Deal("old",p.id,day,service="Работа"),listOf(Sold("old","svc","1","100","услуга")))
        }
        click("Настройки")
        tapBatch("Продажи и услуги")
        tapBatch("Партнёр · Город")
        tapBatch("Изменить контакт")
        revealBatch("Покупатель")
        toggleBatch(1)
        revealBatch("История и долги сохранятся. Для новых документов снова включите нужную роль.")
        tapBatch("Сохранить контакт")
        revealBatch("Погасить долг по сделкам")
        revealBatch("Долг покупателя за всё время 100,00 ₽")
        ui.onNodeWithText("Прямая продажа").assertDoesNotExist()
        tapBatch("Назад")
        tapBatch("Партнёр · История покупателя · Город")
        tapBatch("Вернуть роль покупателя")
        tapBatch("Сохранить контакт")
        revealBatch("Прямая продажа")
        revealBatch("Долг покупателя за всё время 100,00 ₽")
        kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            check(db.tradeDao().parties().single()==p)
            check(db.journal().ledger().live.isEmpty() && db.salesDao().deals().single().id=="old")
        }
    }

    @Test fun unlinkOnlyAdvanceReturnsToListAndPreservesContactAndMoney() {
        val db=(ui.activity.application as PilotApplication).db
        val day=java.time.LocalDate.now().toString()
        val p=Party("only","Партнёр",city="Город",customer=true)
        val doc=kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            db.tradeDao().saveParty(p)
            val id=Sales(db).receipt(p.id,SettlementInput("",day,2500L,"card"),emptyMap())
            db.tradeDao().saveParty(p.copy(customer=false))
            id
        }
        click("Настройки")
        tapBatch("Продажи и услуги")
        tapBatch("Партнёр · История покупателя · Город")
        tapBatch("Снять зачёты и отвязать")
        revealBatch("Свободный аванс по этому платежу уменьшится на "+rubles(2500L))
        revealBatch("Чтобы снова записать эту сумму как аванс, верните контакту роль покупателя.")
        tapBatch("Назад")
        revealBatch("Свободный аванс · "+dateLabel(day)+" · "+rubles(2500L))
        tapBatch("Снять зачёты и отвязать")
        tapBatch("Снять зачёты")
        revealBatch("Платёж отвязан. Деньги остались на счёте, контакт сохранён.")
        tapBatch("Партнёр · Добавить роль покупателя")
        tapBatch("Назад")
        revealBatch("Добавить клиента")
        ui.onNodeWithText("Партнёр · История покупателя · Город").assertDoesNotExist()
        kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            val state=db.salesState()
            check(state.trade.data.directory.single()==p.copy(customer=false))
            check(state.historyClients.isEmpty() && state.receipts.isEmpty())
            check(state.cash.keys==setOf(doc) && state.cash.getValue(doc).amount==2500L)
        }
    }

    @Test fun unlinkLastVisiblePaymentKeepsInactiveBuyerWithEarlierAdvance() {
        val db=(ui.activity.application as PilotApplication).db
        val today=java.time.LocalDate.now()
        val old=today.minusYears(1).toString()
        val p=Party("two","Партнёр",city="Город",customer=true)
        kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            db.tradeDao().saveParty(p)
            val sales=Sales(db)
            sales.receipt(p.id,SettlementInput("",old,3500L,"card"),emptyMap())
            sales.receipt(p.id,SettlementInput("",today.toString(),2500L,"card"),emptyMap())
            db.tradeDao().saveParty(p.copy(customer=false))
        }
        click("Настройки")
        tapBatch("Продажи и услуги")
        tapBatch("Партнёр · История покупателя · Город")
        tapBatch("Снять зачёты и отвязать")
        tapBatch("Снять зачёты")
        revealBatch("Вернуть роль покупателя")
        revealBatch("На конец периода · долг "+rubles(0L)+" · аванс "+rubles(3500L))
        ui.onNodeWithText("Снять зачёты и отвязать").assertDoesNotExist()
        tapBatch("Назад")
        revealBatch("Партнёр · История покупателя · Город")
        kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            val state=db.salesState()
            check(state.receipts.size==1 && state.cash.size==2)
            check(state.advance(state.receipts.keys.single())==3500L && state.clients.isEmpty())
        }
    }
}
