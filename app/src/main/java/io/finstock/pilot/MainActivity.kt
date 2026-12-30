package io.finstock.pilot

import android.app.Application
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.room.Room
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.util.UUID

class PilotApplication : Application() {
    val db by lazy { Room.databaseBuilder(this, PilotDb::class.java, "pilot.db").build() }
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val db = (application as PilotApplication).db
        val dao = db.journal()
        // Room work belongs to the activity lifecycle, outside the UI frame clock.
        val entries = dao.observe().stateIn(lifecycleScope, SharingStarted.Eagerly, null)
        setContent {
            MaterialTheme(colorScheme = lightColorScheme(primary = Color(0xff13694b))) {
                Screen(dao, entries, lifecycleScope)
            }
        }
    }
}

@Composable
private fun Screen(dao: Journal, entries: StateFlow<List<Entry>?>, scope: CoroutineScope) {
    // Never present the opening amount as a live balance during Room's first read.
    // Header and rows must be derived from the same immutable emission.
    val ledger = entries.collectAsState().value
    if (ledger == null) {
        Surface(Modifier.fillMaxSize()) {
            Box(contentAlignment = Alignment.Center) { Text("Загружаем журнал…") }
        }
        return
    }
    val balances = remember(ledger) {
        display(1000000L + ledger.sumOf { it.rub }) to display(ledger.sumOf { it.usd })
    }
    var kind by rememberSaveable { mutableIntStateOf(-1) }
    var amount by rememberSaveable { mutableStateOf("") }
    var dollars by rememberSaveable { mutableStateOf("") }
    var label by rememberSaveable { mutableStateOf("") }
    var error by rememberSaveable { mutableStateOf("") }
    var saving by remember { mutableStateOf(false) }
    val titles = listOf("Расход", "Доход", "Обмен")
    val report = remember { example() }
    var info by rememberSaveable { mutableStateOf(false) }
    var remove by remember { mutableStateOf<Entry?>(null) }

    var backup by rememberSaveable { mutableStateOf(false) }
    if (backup) {
        BackupScreen(dao) { backup = false }
        return
    }

    fun reset() { kind = -1; amount = ""; dollars = ""; label = ""; error = "" }
    androidx.activity.compose.BackHandler(kind >= 0 && !saving) { reset() }
    // Lazy items may recompose once after reset. Capture the selected form for that frame.
    val form = kind
    Surface(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.safeDrawingPadding().imePadding().padding(horizontal = 18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item {
                Spacer(Modifier.height(10.dp))
                Text("FinStock   /   M00", style = MaterialTheme.typography.titleLarge)
                Text("Тестовый профиль · вводите только примеры", style = MaterialTheme.typography.bodySmall)
            }
            item {
                Card(colors = CardDefaults.cardColors(containerColor = Color(0xffe6f4eb))) {
                    Column(Modifier.fillMaxWidth().padding(16.dp)) {
                        Text("Личная карта", style = MaterialTheme.typography.labelLarge)
                        Text(balances.first + " ₽",
                             style = MaterialTheme.typography.headlineMedium)
                        Text("Наличные   " + balances.second + " USD")
                    }
                }
            }
            if (form < 0) {
                item {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        titles.forEachIndexed { index, text ->
                            FilledTonalButton(onClick = { kind = index }, contentPadding = PaddingValues(11.dp)) { Text(text) }
                        }
                    }
                }
                item {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        TextButton(onClick = { info = !info }) { Text("Пример ИП · К01–К07") }
                        TextButton(onClick = { backup = true }) { Text("Копия") }
                    }
                    if (info) {
                        Text("Отдельный расчёт по двум рулонам и двум платежам. С журналом не связан.")
                        Text("Счёт ИП   " + display(report.business) + " ₽")
                        Text("Запасы   " + display(report.inventory) + " ₽")
                        Text("Прибыль до налогов   " + display(report.beforeTax) + " ₽")
                        Text("Чистая прибыль   " + display(report.net) + " ₽")
                    }
                }
                item { Text("Последние операции", style = MaterialTheme.typography.titleMedium) }
                if (ledger.isEmpty()) item { Text("Начальный остаток карты 10 000 ₽. Пока записей нет.") }
                items(ledger, key = { it.id }) { row ->
                    ListItem(headlineContent = { Text(row.category) },
                        supportingContent = { Text(row.day + " · " + titles[row.kind]) },
                        trailingContent = {
                            Column {
                                Text(display(row.rub) + " ₽", color =
                                    listOf(Color(0xffad2820),Color(0xff14633b),Color(0xff195793))[row.kind])
                                if (row.usd > 0) Text("+" + display(row.usd) + " USD")
                                TextButton(onClick = { remove = row }) { Text("Отменить") }
                            }
                        })
                    HorizontalDivider()
                }
            } else {
                item(key = "form-$form") {
                    Text(titles[form] + " · " + LocalDate.now(), style = MaterialTheme.typography.titleMedium)
                    OutlinedTextField(amount, { amount = it }, Modifier.fillMaxWidth(), singleLine = true,
                        label = { Text(if (form == 2) "Списать с карты, ₽" else "Сумма, ₽") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
                    if (form == 2) {
                        OutlinedTextField(dollars, { dollars = it }, Modifier.fillMaxWidth(), singleLine = true,
                            label = { Text("Получить наличными, USD") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
                        val rate = runCatching { minor(amount).toBigDecimal().divide(
                            minor(dollars).toBigDecimal(), 4, java.math.RoundingMode.HALF_UP) }.getOrNull()
                        if (rate != null) Text("1 USD ≈ $rate ₽")
                    } else {
                        OutlinedTextField(label, { label = it }, Modifier.fillMaxWidth(), singleLine = true,
                            label = { Text("Категория") })
                    }
                    if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error)
                    Row {
                        Button(enabled = !saving, onClick = {
                            if (kind == form && !saving) {
                                val row = runCatching { Entry(UUID.randomUUID().toString(), LocalDate.now().toString(),
                                    if (form == 2) "Карта → Наличные" else label.trim(),
                                    if (form == 1) minor(amount) else -minor(amount),
                                    if (form == 2) minor(dollars) else 0L, form) }.getOrNull()
                                if (row == null) error = "Заполните поля. Суммы должны быть больше нуля, до двух знаков после запятой."
                                else {
                                    saving = true
                                    scope.launch {
                                        try { dao.post(row); reset() }
                                        catch (e: android.database.SQLException) { error = "Запись не сохранена" }
                                        finally { saving = false }
                                    }
                                }
                            }
                        }) { Text("Сохранить") }
                        TextButton(enabled = !saving, onClick = { reset() }) { Text("Назад") }
                    }
                }
            }
        }
    }
    remove?.let { row ->
        AlertDialog(onDismissRequest = { remove = null }, title = { Text("Отменить запись?") },
            text = { Text(row.category + " · " + display(row.rub) + " ₽") },
            confirmButton = { TextButton(onClick = { remove = null; scope.launch { dao.remove(row) } }) { Text("Удалить") } },
            dismissButton = { TextButton(onClick = { remove = null }) { Text("Назад") } })
    }
}
