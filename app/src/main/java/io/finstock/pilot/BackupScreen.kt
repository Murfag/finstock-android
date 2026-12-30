package io.finstock.pilot

import android.app.Activity
import android.net.Uri
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import java.io.IOException
import java.time.LocalDate

@Composable
fun BackupScreen(dao: Journal, visible: Boolean, close: () -> Unit) {
    val context = LocalContext.current
    val resolver = context.contentResolver
    val scope = journalScope()
    var code by remember { mutableStateOf("") }
    var typed by remember { mutableStateOf("") }
    var safe by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    var preview by remember { mutableStateOf<List<Entry>?>(null) }

    DisposableEffect(context) {
        val window = (context as? Activity)?.window
        val flag = WindowManager.LayoutParams.FLAG_SECURE
        val added = window?.attributes?.flags?.and(flag) == 0
        if (added) window?.addFlags(flag)
        onDispose { if (added) window?.clearFlags(flag) }
    }

    fun task(block: suspend () -> String) {
        if (busy) return
        busy = true
        message = ""
        scope.launch {
            try {
                message = block()
            } catch (e: CancellationException) {
                throw e
            } catch (_: SecurityException) {
                message = "Нет доступа к файлу. Выберите его заново."
            } catch (e: IOException) {
                message = e.storageMessage("Не удалось прочитать или записать файл. Проверьте место и доступ.")
            } catch (_: Exception) {
                message = "Проверка не пройдена. Проверьте ключ, формат и размер файла. Журнал сохранён."
            } finally { busy = false }
        }
    }

    fun read(uri: Uri) = resolver.openInputStream(uri)?.use { JournalBackup.readBounded(it) }
        ?: throw IOException()

    val save = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/octet-stream")
    ) { uri ->
        if (uri == null) message = "Сохранение отменено."
        else if (code.isEmpty()) message = "Сеанс прерван. Создайте копию заново."
        else task {
            val secret = code
            val rows = dao.snapshot()
            val size = withContext(Dispatchers.IO) {
                val bytes = JournalBackup.seal(rows, secret)
                resolver.openOutputStream(uri, "wt")?.use { it.write(bytes) } ?: throw IOException()
                check(JournalBackup.open(read(uri), secret) == rows)
                bytes.size
            }
            code = ""
            safe = false
            "Копия проверена. Записей — ${rows.size}, размер — $size байт. Дата — ${LocalDate.now()}."
        }
    }
    val load = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) message = "Открытие отменено."
        else task {
            val secret = typed
            val rows = withContext(Dispatchers.IO) { JournalBackup.open(read(uri), secret) }
            typed = ""
            val existing = dao.snapshot()
            when {
                existing == rows -> "Совпадает с текущим журналом. Дубликатов нет."
                existing.isNotEmpty() -> "Журнал уже содержит записи. Восстановление возможно только в пустой журнал."
                else -> { preview = rows; "Копия проверена." }
            }
        }
    }
    if (!visible) return
    BackHandler { if (!busy) close() }
    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.safeDrawingPadding().imePadding().verticalScroll(rememberScrollState()).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Копия журнала", style = MaterialTheme.typography.headlineSmall)
            Text("Только тестовые операции FinStock. Выберите локальную папку для работы без сети. Предел — 25 000 записей и 8 МиБ.")
            if (message.isNotBlank()) Text(message, style = MaterialTheme.typography.bodyLarge)
            if (busy) LinearProgressIndicator()
            if (code.isEmpty()) {
                Button(enabled = !busy, onClick = {
                    typed = ""
                    message = ""
                    code = JournalBackup.recoveryCode()
                }) { Text("Создать копию") }
                HorizontalDivider()
                Text("Восстановление", style = MaterialTheme.typography.titleMedium)
                OutlinedTextField(typed, { if (it.trim().length <= 43) typed = it.trim() },
                    enabled = !busy, singleLine = true, label = { Text("Ключ восстановления") },
                    visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
                OutlinedButton(enabled = !busy && typed.length == 43,
                    onClick = { load.launch(arrayOf("*/*")) }) { Text("Выбрать файл") }
                Text("Действующий журнал не будет заменён.")
            } else {
                Text("Сохраните этот ключ отдельно от файла. У каждой копии свой ключ. Восстановить его после выхода нельзя.")
                SelectionContainer { Text(code, style = MaterialTheme.typography.titleMedium) }
                Row {
                    Checkbox(safe, { safe = it }, enabled = !busy)
                    Text("Я сохранил ключ отдельно", modifier = Modifier.padding(top = 12.dp))
                }
                Button(enabled = safe && !busy, onClick = {
                    save.launch("FinStock-${LocalDate.now()}.fsb")
                }) { Text("Выбрать место") }
            }
            TextButton(enabled = !busy, onClick = close) { Text("К журналу") }
        }
    }
    preview?.let { rows ->
        AlertDialog(onDismissRequest = { preview = null },
            title = { Text("Восстановить журнал?") },
            text = { Text("Записей — ${rows.size}. На карте будет ${display(1000000L + rows.sumOf { it.rub })} ₽, наличными — ${display(rows.sumOf { it.usd })} USD.") },
            confirmButton = { TextButton(onClick = {
                preview = null
                task {
                    if (dao.restoreEmpty(rows)) "Журнал восстановлен." else "Эти записи уже есть."
                }
            }) { Text("Восстановить") } },
            dismissButton = { TextButton(onClick = { preview = null; message = "Восстановление отменено." }) { Text("Отмена") } })
    }
}
