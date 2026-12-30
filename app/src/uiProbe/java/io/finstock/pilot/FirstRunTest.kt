package io.finstock.pilot

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34], qualifiers="ru-rRU-w411dp-h891dp")
class FirstRunTest {
    @OptIn(ExperimentalTestApi::class)
    @get:Rule val ui = createAndroidComposeRule<MainActivity>(
        effectContext=kotlinx.coroutines.test.StandardTestDispatcher()
    )
    private fun expect(text: String) {
        try {
            ui.waitUntil(10000) {
                for (prefix in listOf("Не удалось","Проверьте название","Проверьте место")) {
                    if(ui.onAllNodesWithText(prefix,substring=true).fetchSemanticsNodes().isNotEmpty()) error(prefix)
                }
                ui.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
            }
        } catch (_: ComposeTimeoutException) {
            val stages=listOf("Создайте PIN","Введите PIN","Загружаем журнал…","Начать учёт",
                "Не удалось открыть журнал. Данные не сброшены.","Первый кошелёк","Операции")
            error("Expected $text. Current stages "+stages.filter { ui.onAllNodesWithText(it).fetchSemanticsNodes().isNotEmpty() })
        }
    }
    private fun click(text: String) {
        expect(text)
        ui.onNodeWithText(text).assertIsEnabled().performClick()
    }
    private fun field(index: Int,value: String) = ui.onAllNodes(hasSetTextAction())[index].performTextReplacement(value)

    @Test fun noDemoBalanceAndGateAfterLock() {
        expect("Создайте PIN")
        field(0,"927835")
        field(1,"927835")
        ui.onNodeWithText("Сохранить PIN").assertIsNotEnabled()
        ui.onNode(isToggleable()).performClick()
        click("Сохранить PIN")
        click("Начать учёт")
        field(0,"Кошелёк")
        field(2,"4321.50")
        click("Создать кошелёк")
        expect("4321,50 ₽")
        ui.onNodeWithText("10000,00 ₽").assertDoesNotExist()
        click("Настройки")
        click("Заблокировать")
        expect("Введите PIN")
        ui.onNodeWithText("4321,50 ₽").assertDoesNotExist()
        field(0,"927830")
        click("Войти")
        expect("Код не подошёл")
        field(0,"927835")
        click("Войти")
        expect("4321,50 ₽")
    }
}
