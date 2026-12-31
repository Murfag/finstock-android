package io.finstock.pilot

import android.app.Application
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.room.Room
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle
import java.util.UUID

open class PilotApplication : Application() {
    internal open fun connectMail(sender:String):MailSession?=gmail(this,sender)
    val db by lazy { Room.databaseBuilder(this, PilotDb::class.java, "pilot.db").build() }
    val access by lazy { Access(this) }
    val writer by lazy { DraftWriter(db.journal()) }
}

// Accepted keystrokes must not be overtaken by a later save or discard, even across recreation.
class DraftWriter(private val dao: Journal) {
    private val pending = Channel<suspend () -> Unit>(Channel.UNLIMITED)
    val failed = MutableStateFlow(false)
    init {
        CoroutineScope(SupervisorJob()+Dispatchers.IO).launch {
            for (write in pending) write()
        }
    }
    fun write(draft: Draft) {
        pending.trySend { failed.value = runCatching { dao.saveDraft(draft) }.isFailure }
    }
    suspend fun flush() {
        val barrier = CompletableDeferred<Unit>()
        pending.send { barrier.complete(Unit) }
        barrier.await()
    }
}

class MainActivity : ComponentActivity() {
    private var unlocked by mutableStateOf(false)
    private var session by mutableIntStateOf(0)
    override fun onStop() {
        unlocked = false
        session++
        super.onStop()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        val app = application as PilotApplication
        val initialDeal=if(intent.action==OPEN_DEAL) intent.data?.schemeSpecificPart.orEmpty() else ""
        setContent {
            MaterialTheme(colorScheme = lightColorScheme(primary = Color(0xff126451),
                secondaryContainer = Color(0xffd9eee6), onSecondaryContainer = Color(0xff113f34),
                background = Color(0xfff6f8f6), surface = Color(0xfff6f8f6))) {
                Surface(Modifier.fillMaxSize()) {
                    var backup by remember { mutableStateOf(false) }
                    var exchange by rememberSaveable { mutableStateOf(false) }
                    var reportRequest by remember { mutableStateOf<ReportExport?>(null) }
                    if(exchange) TransferScreen(app,unlocked,reportRequest) {exchange=false}
                    if (backup) BackupScreen(app.db.journal(), unlocked) { backup=false }
                    if (!unlocked) key(session) {
                        val generation = session
                        Gate(app.access,false, { finish() }) {
                            if (generation == session && lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED))
                                unlocked = true
                        }
                    } else if (!backup && !exchange) {
                        var change by remember { mutableStateOf(false) }
                        if (change) Gate(app.access,true,{change=false},{change=false})
                        else Home(app, initialDeal, lifecycleScope, { change=true }, { backup=true }, { unlocked=false },
                            {exchange=true},reportRequest) {request->
                            reportRequest=request
                            if(request!=null) exchange=true
                        }
                    }
                }
            }
        }
    }
}

val localDateFormat: DateTimeFormatter = DateTimeFormatter.ofPattern("dd.MM.uuuu").withResolverStyle(ResolverStyle.STRICT)
fun dateLabel(iso: String) = LocalDate.parse(iso).format(localDateFormat)
fun parseDate(value: String) = LocalDate.parse(value, localDateFormat).toString().also {
    require(it.length == 10 && !it.startsWith("0000"))
}

// Database transactions use Android's main dispatcher independently of Compose's
// animation clock. Cancelling the owning screen cancels its pending operations.
@Composable
fun journalScope(): CoroutineScope {
    val scope=remember { CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate) }
    DisposableEffect(scope) { onDispose { scope.cancel() } }
    return scope
}

@Composable
fun Sheet(content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding()
        .verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp), content=content)
}

@Composable
fun Field(value: String, title: String, change: (String) -> Unit) {
    OutlinedTextField(value, { if (it.length <= 256) change(it) }, Modifier.fillMaxWidth(),
        singleLine = true, label = { Text(title) })
}

@Composable
fun WalletForm(first: Boolean, dao: Journal, close: () -> Unit) {
    val scope = journalScope()
    var name by remember { mutableStateOf("") }
    var amount by remember { mutableStateOf("0") }
    var date by remember { mutableStateOf(dateLabel(LocalDate.now().toString())) }
    var type by remember { mutableStateOf(walletTypes.first()) }
    var basis by remember { mutableStateOf("") }
    var currency by remember { mutableStateOf("RUB") }
    var location by remember { mutableStateOf("") }
    var business by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    BackHandler { if (!busy) close() }
    Sheet {
        Text(if(first) "Первый кошелёк" else "Новый кошелёк",style=MaterialTheme.typography.headlineSmall)
        Field(name,"Название") { name=it }
        Choice("Тип",type,walletTypes,{it}) { type=it }
        Field(currency,"Код валюты · RUB, USD, EUR") { currency=it.uppercase().take(3) }
        Field(amount,"Начальный остаток") { amount=it }
        if(currency!="RUB") Field(basis,"Стоимость остатка, ₽ · если известна") { basis=it }
        Field(date,"На дату · ДД.ММ.ГГГГ") { date=it }
        Row {
            FilterChip(!business,{business=false},{ Text("Личный") })
            Spacer(Modifier.width(10.dp))
            FilterChip(business,{business=true},{ Text("Счёт ИП") })
        }
        if (first) Field(location,"Первый склад · необязательно") { location=it }
        Text("Начальный остаток не увеличивает доход.")
        if(error.isNotBlank()) Text(error,color=MaterialTheme.colorScheme.error)
        Button(enabled=!busy, onClick={
            busy=true
            val row=runCatching {
                val value=amount.trim().replace(',','.')
                require(value.matches(Regex("-?[0-9]{1,12}([.][0-9]{1,2})?")))
                Wallet(UUID.randomUUID().toString(), name.trim(), currency,
                    value.toBigDecimal().movePointRight(2).longValueExact(),parseDate(date),business,type=type,
                    openingRub=if(currency=="RUB" || basis.isBlank()) null else minor(basis))
            }.getOrNull()
            scope.launch {
                try {
                    requireNotNull(row)
                    if (first) dao.setup(Profile(location=location.trim()), row) else dao.addWallet(row)
                    close()
                } catch (_: IllegalArgumentException) {
                    error="Проверьте название, дату, валюту с двумя знаками и остаток. Название должно быть уникальным."
                } catch (_: Exception) { error="Не удалось записать кошелёк. Проверьте свободное место." }
                finally { busy=false }
            }
        }) { Text("Создать кошелёк") }
        TextButton(enabled=!busy,onClick=close) { Text("Назад") }
    }
}

@Composable
private fun Home(app: PilotApplication, initialDeal:String, owner: CoroutineScope, changePin: () -> Unit, backup: () -> Unit, lock: () -> Unit, exchange: () -> Unit,
                 resume:ReportExport?, exportReport:(ReportExport?)->Unit) {
    val dao = app.db.journal()
    var state by remember { mutableStateOf<Ledger?>(null) }
    var error by remember { mutableStateOf("") }
    var adding by remember { mutableStateOf(false) }
    var targetDeal by remember {mutableStateOf(initialDeal)}
    var restored by remember {mutableStateOf(resume)}
    var reportOpenedAt by remember {mutableStateOf<Long?>(null)}
    var module by remember { mutableStateOf(if(restored!=null) "Отчёты" else if(initialDeal.isEmpty()) "" else "Продажи") }
    // Use the return route once. A later visit to general file exchange must
    // never inherit the filters or write mode from this session.
    LaunchedEffect(Unit) {if(resume!=null) exportReport(null)}
    var retry by remember { mutableIntStateOf(0) }
    // Keep Room's Flow collection outside Compose's frame clock. Its lifetime is
    // limited to an unlocked home screen, including after an Activity restart.
    DisposableEffect(retry) {
        val job=owner.launch {
            try {
                app.writer.flush()
                dao.changes().collect { state=dao.ledger() }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) {
                error="Не удалось открыть журнал. Данные не сброшены. Проверьте свободное место и повторите."
            }
        }
        onDispose { job.cancel() }
    }
    val ledger=state
    val scope=journalScope()
    when {
        error.isNotEmpty() -> Sheet {
            Text(error)
            Button({ error=""; retry++ }) { Text("Повторить") }
        }
        ledger==null -> Sheet { Text("Загружаем журнал…") }
        module=="Отчёты" -> ReportScreen(app.db,restored,exportReport,reportOpenedAt) {
            restored=null
            reportOpenedAt=null
            module=""
        }
        module=="Налоги" -> TaxScreen(app.db) { module="" }
        module=="Продажи" -> SalesScreen(app.db,targetDeal) { targetDeal="";module="" }
        module=="Закупки" -> TradeScreen(app.db) { module="" }
        module=="Склад" -> StockScreen(app.db) { module="" }
        module=="Каталог" -> CatalogScreen(app.db) { module="" }
        module=="Производство" -> ProcessScreen(app.db) { module="" }
        adding -> WalletForm(ledger.wallets.isEmpty(),dao) { adding=false }
        ledger.wallets.isEmpty() -> Sheet {
            Text("FinStock",style=MaterialTheme.typography.headlineMedium)
            Text("Учёт на устройстве",style=MaterialTheme.typography.titleLarge)
            Text("Сборка для испытаний. Используйте вымышленные данные.")
            Button({adding=true},Modifier.fillMaxWidth()) { Text("Начать учёт") }
            Text("Для проверки переноса доступны файлы журнала FinStock M00. Будут созданы карта с 10 000 ₽ и пустой кошелёк USD.")
            var running by remember { mutableStateOf(false) }
            fun legacy(openBackup: Boolean) {
                if(running) return
                running=true
                scope.launch {
                    try {
                        dao.setup(Profile(),legacyWallets.first(),legacyWallets.last())
                        if(openBackup) backup()
                    } catch (_: Exception) { error="Проверьте место на устройстве и повторите." }
                    finally { running=false }
                }
            }
            OutlinedButton({legacy(true)},enabled=!running) { Text("Восстановить копию M00") }
            TextButton({legacy(false)},enabled=!running) { Text("Пример M00") }
            OutlinedButton(exchange,enabled=!running) {Text("Загрузить полную копию или Excel")}
        }
        else -> BookScreen(dao, app.writer, ledger, { adding=true }, changePin, backup, lock) {
            if(it=="Обмен файлами") exchange() else {
                if(it=="Отчёты") reportOpenedAt=System.nanoTime()
                module=it
            }
        }
    }
}
