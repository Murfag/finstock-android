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
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    private fun click(label: String) = ui.onNodeWithText(label).performClick()
    private fun type(index: Int, value: String) =
        ui.onAllNodes(hasSetTextAction())[index].performTextInput(value)

    private fun awaitText(value: String) {
        ui.waitUntil(timeoutMillis = 15000) {
            ui.onAllNodesWithText(value).fetchSemanticsNodes().size == 1
        }
        ui.onNodeWithText(value).assertIsDisplayed()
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
        awaitText("1825,50 ₽")
        awaitText("Наличные   100,00 USD")
        ui.onAllNodesWithText("Отменить")[0].performClick()
        click("Удалить")
        awaitText("10125,50 ₽")
        awaitText("Наличные   0,00 USD")
    }

    @Test fun invalidInputNeverPosts() {
        click("Расход")
        type(0, "1,005")
        type(1, "Брак")
        click("Сохранить")
        ui.onNodeWithText("Заполните поля", substring = true).assertExists()
        click("Назад")
        awaitText("10000,00 ₽")
        ui.onNodeWithText("Брак").assertDoesNotExist()
    }
}
