package io.finstock.pilot

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec
import kotlinx.coroutines.*

/** Local screen lock. No copy of the PIN or recovery secret in preferences or saved instance state. */
class Access(context: Context, private val now: () -> Long = System::currentTimeMillis) {
    private val prefs = context.getSharedPreferences("access", Context.MODE_PRIVATE)
    val initialized get() = prefs.contains("pin")
    private fun encode(bytes: ByteArray) = Base64.getEncoder().encodeToString(bytes)
    private fun random() = ByteArray(16).also { SecureRandom().nextBytes(it) }
    fun newRecovery() = Base64.getUrlEncoder().withoutPadding().encodeToString(random())
    private fun digest(raw: String) = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray())
    private fun derive(value: String, salt: ByteArray): ByteArray {
        val spec = PBEKeySpec(value.toCharArray(), salt, 600000, 256)
        return try { SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded }
        finally { spec.clearPassword() }
    }

    sealed interface Result {
        data object Granted : Result
        data object Invalid : Result
        data class Delay(val seconds: Long) : Result
    }

    @Synchronized
    fun enter(secret: String, replacement: String? = null, recovery: Boolean = false,
              newRecovery: String? = null): Result {
        val first = !initialized
        if (first) require(secret.isEmpty() && !recovery && replacement != null)
        if (replacement != null) require(Regex("[0-9]{6}").matches(replacement))
        if (first || recovery) require(newRecovery?.length == 22 && replacement != null)
        if (!first) {
            val wait = prefs.getLong("until",0) - now()
            if (wait > 0) return Result.Delay((wait+999)/1000)
            val actual = if (recovery) digest(secret) else
                derive(secret, Base64.getDecoder().decode(prefs.getString("salt",null)))
            val expected = Base64.getDecoder().decode(prefs.getString(if (recovery) "recovery" else "pin",null))
            if (!MessageDigest.isEqual(actual, expected)) {
                val count = (prefs.getInt("attempts",0) + 1).coerceAtMost(12)
                val penalty = if (count < 5) 0L else (30000L shl (count-5)).coerceAtMost(900000)
                check(prefs.edit().putInt("attempts",count).putLong("until",now()+penalty).commit())
                return Result.Invalid
            }
        }
        val update = prefs.edit().remove("attempts").remove("until")
        if (replacement != null) {
            val salt = random()
            update.putString("pin",encode(derive(replacement,salt))).putString("salt",encode(salt))
        }
        if (first || recovery) update.putString("recovery",encode(digest(requireNotNull(newRecovery))))
        check(update.commit())
        return Result.Granted
    }
}

@Composable
private fun Secret(value: String, title: String, pin: Boolean = true, change: (String) -> Unit) {
    OutlinedTextField(value, { text ->
        if (pin) change(text.filter { it in '0'..'9' }.take(6)) else change(text.trim().take(22))
    }, Modifier.fillMaxWidth(), singleLine = true, label = { Text(title) },
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = if (pin) KeyboardType.NumberPassword else KeyboardType.Password))
}

@Composable
fun Gate(access: Access, changePin: Boolean, leave: () -> Unit, success: () -> Unit) {
    val scope = rememberCoroutineScope()
    val first = remember { !access.initialized }
    var reset by remember { mutableStateOf(false) }
    var old by remember(reset) { mutableStateOf("") }
    var pin by remember(reset) { mutableStateOf("") }
    var again by remember(reset) { mutableStateOf("") }
    val replacing = first || reset || changePin
    val token = remember(reset) { if (first || reset) access.newRecovery() else null }
    var saved by remember(reset) { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember(reset) { mutableStateOf("") }
    BackHandler { if (!busy) { if (reset) reset=false else leave() } }
    Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("FinStock", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        Text(when {
            first -> "Создайте PIN"
            reset -> "Восстановление доступа"
            changePin -> "Смена PIN"
            else -> "Введите PIN"
        }, style = MaterialTheme.typography.headlineSmall)
        if (!first) Secret(old, if (reset) "Код восстановления доступа" else "Текущий PIN", !reset) { old=it }
        if (replacing) {
            Secret(pin,"Новый PIN · 6 цифр") { pin=it }
            Secret(again,"Повторите PIN") { again=it }
        }
        if (token != null) {
            Text("Сохраните код отдельно. Он позволит задать новый PIN на этом устройстве. После выхода код не показывается.")
            Text(token, style = MaterialTheme.typography.titleMedium)
            Row {
                Checkbox(saved,{ saved=it })
                Text("Код сохранён", Modifier.padding(top=12.dp))
            }
        }
        if (error.isNotBlank()) Text(error,color=MaterialTheme.colorScheme.error)
        Button(enabled = !busy && (first || old.length == if(reset) 22 else 6) &&
            (!replacing || (pin.length == 6 && again.length == 6)) && (token == null || saved),
            onClick = {
                if (pin != again) { error="Коды не совпадают"; return@Button }
                if (busy) return@Button
                busy=true
                val input=old
                val next=pin.takeIf { replacing }
                val recovering=reset
                scope.launch {
                    try {
                        when (val result=withContext(Dispatchers.IO) { access.enter(input,next,recovering,token) }) {
                            Access.Result.Granted -> success()
                            Access.Result.Invalid -> { old="";error="Код не подошёл" }
                            is Access.Result.Delay -> error="Повторите через ${result.seconds} с"
                        }
                    } catch (e: CancellationException) { throw e }
                    catch (_: Exception) { error="Не удалось проверить доступ. Откройте приложение заново." }
                    finally { busy=false }
                }
            }, modifier=Modifier.fillMaxWidth()) { Text(if (replacing) "Сохранить PIN" else "Войти") }
        if (!first && !changePin) TextButton(enabled=!busy,onClick={reset=!reset}) {
            Text(if (reset) "Вернуться ко входу" else "Забыли PIN?")
        }
        if (changePin) TextButton(enabled=!busy,onClick=leave) { Text("Назад") }
    }
}
