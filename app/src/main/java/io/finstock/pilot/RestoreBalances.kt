package io.finstock.pilot

import android.content.Context
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.room.withTransaction
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

// In a restore, the same total can conceal a change of document or debtor.
// Keep both the contact totals and the individual open documents.
internal fun Analytics.documentBalances():List<String> = buildList {
    for(deal in sales.data.deals) {
        val due=results.getValue(deal.id).due
        if(due!=0L) add("К оплате по сделке · "+sales.trade.name(deal.customer)+" · "+rubles(due)+
            " · "+deal.id+" · контакт "+deal.customer)
    }
    for((caption,rows) in listOf("Закупка" to supplierDues,"Отправка" to carrierDues,
        "Аванс покупателя" to buyerAdvances,"Аванс поставщику" to supplierAdvances)) {
        for(r in rows) add(caption+" · "+r.title+" · "+rubles(r.value)+" · "+r.document)
    }
    for(n in sales.data.notices.filterNot {it.closed})
        add("Напоминание по сделке · "+n.deal+" · "+n.due)
}

internal class RestoreBalances(val before:List<String>,val incoming:List<String>) {
    val differences=controlDelta(before,incoming)
}

internal suspend fun PilotDb.restoreBalances(context:Context,trial:TransferPreview):RestoreBalances =
    withContext(Dispatchers.IO) {
        val live=this@restoreBalances
        suspend fun unchanged() {
            if(live.exportAll().sheets!=trial.original.sheets)
                throw ImportIssue("Профиль изменился. Закройте сверку и выберите файл заново.")
        }
        val before=live.withTransaction {
            unchanged()
            live.controlTotals(identify=true)
        }
        ensureActive()
        val incoming=restoreInMemory(context,trial.next,identify=true)
        ensureActive()
        val report=RestoreBalances(before,incoming)
        unchanged()
        report
    }

@Composable
internal fun RestoreBalancesPanel(report:RestoreBalances,back:()->Unit) {
    var tab by remember(report) {mutableIntStateOf(0)}
    TextButton(back) {Text("К проверке файла")}
    Text("Остатки до замены",style=MaterialTheme.typography.headlineSmall)
    Text("Файл открыт в отдельной временной базе. Текущий профиль сохранён. Учтены все записи, включая будущие даты.")
    Text("«Было» показывает строки текущего профиля, «Стало» — строки из файла. Для одной изменённой суммы видны обе строки.")
    Text("Сверка остатков не охватывает все поля. Для проверки документов и настроек откройте «Сравнить по листам».")
    val sections=listOf("Различия" to report.differences,"Сейчас" to report.before,"В файле" to report.incoming)
    for((i,section) in sections.withIndex()) {
        TextButton({tab=i},enabled=tab!=i) {Text(section.first+" · "+section.second.size)}
    }
    key(tab) {ControlLines(sections[tab].second)}
}
