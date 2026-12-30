package io.finstock.pilot

import androidx.compose.material3.*
import androidx.compose.runtime.*
import java.time.LocalDate

@Composable
internal fun ScopeEditor(s:Taxes,old:TaxScope?,save:(TaxScope)->Unit) {
    val now=LocalDate.now()
    val id=remember {old?.id ?: uid()}
    var regime by remember {mutableStateOf(old?.regime ?: regimes.first())}
    var business by remember {mutableStateOf(old?.business ?: true)}
    var direction by remember {mutableStateOf(old?.direction.orEmpty())}
    var start by remember {mutableStateOf(dateLabel(old?.start ?: now.withDayOfYear(1).toString()))}
    var end by remember {mutableStateOf(dateLabel(old?.end ?: now.withMonth(12).withDayOfMonth(31).toString()))}
    var source by remember {mutableStateOf(old?.source.orEmpty())}
    var active by remember {mutableStateOf(old?.active ?: true)}
    var error by remember {mutableStateOf(false)}
    Text("Направление и режим",style=MaterialTheme.typography.titleLarge)
    Text("Укажите фактические границы из документа. Привязка не создаёт начислений и платежей.")
    Choice("Вид",regime,regimes.filter {old==null || it==regimes.last() || old.business==(it!=regimes[3])},{it}) {
        regime=it;business=old?.business ?: (it!=regimes[3])
    }
    if(old==null && regime==regimes.last()) ToggleLabel("Относится к ИП",business) {business=it}
    Text(if(business) "ИП" else "Личное")
    Field(direction,"Направление или источник дохода") {direction=it}
    Field(start,"С даты включительно") {start=it}
    Field(end,"По дату включительно") {end=it}
    Field(source,"Документ или основание") {source=it}
    if(old!=null) {
        ToggleLabel("Доступно для начислений",active) {active=it}
        Text("Прежние начисления сохранят свои условия. Потребуется сверка привязки.")
    }
    Button({
        val result=runCatching {
            TaxScope(id,Math.incrementExact(old?.version ?: 0),business,regime,direction.trim(),
                parseDate(start),parseDate(end),source.trim(),active).also {
                it.checkVersion(old);it.checkOverlap(s.currentScopes)
            }
        }
        error=result.isFailure
        result.getOrNull()?.let(save)
    }) {Text(if(old==null) "Сохранить направление" else "Сохранить новую версию")}
    if(error) Text("Проверьте направление, источник и даты. У одного направления не должно быть двух пересекающихся периодов одного режима.")
    if(old!=null) for(x in s.scopes.filter {it.id==id}) {
        HorizontalDivider()
        Text(x.caption()+" · "+x.source+if(x.active) "" else " · архив")
    }
}
