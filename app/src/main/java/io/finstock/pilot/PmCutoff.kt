package io.finstock.pilot

import java.math.BigInteger
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

// Keep only the movement identity and arithmetic inputs after JSON comparison.
// No journal or current wallet balances participate in this reconciliation.
internal data class PmAuditEvent(val id:String,val line:Int,val millis:Long?,val signed:Long?)
internal class PmAuditAccount(
    val name:String,val status:String,val currencyId:String,val precision:String?,
    val symbol:String?,val code:String?,val opening:Long?,val disputed:Boolean,
    val events:List<PmAuditEvent>
)
internal class PmAccountPair(val id:String,val old:PmAuditAccount?,val new:PmAuditAccount?)

internal data class PmDayTotal(val opening:Long,val flow:PmFlow,val later:Int) {
    val closing:BigInteger get()=opening.toBigInteger()+flow.incoming-flow.outgoing
    fun summary(label:String)=label+" · начало "+opening.toBigInteger().pmMoney()+
        " · поступило "+flow.incoming.pmMoney()+" · списано "+flow.outgoing.pmMoney()+
        " · итог "+closing.pmMoney()+" · операций "+flow.count+" · позже "+later
}

internal class PmDayReview(
    val title:String,val problem:String="",val old:PmDayTotal?=null,val new:PmDayTotal?=null,
    val details:List<String> = emptyList()
) {
    val delta:BigInteger? get()=if(old!=null && new!=null) new.closing-old.closing else null
    val different get()=problem.isNotEmpty() || details.isNotEmpty() || old?.opening!=new?.opening
    fun summary()=if(problem.isNotEmpty()) title+" · нужна сверка · "+problem else
        title+" · разница "+requireNotNull(delta).pmMoney()+" · отличий движений "+details.size+
            "\n"+requireNotNull(old).summary("Исходный")+"\n"+requireNotNull(new).summary("Выбранный")
}

// Compare active entries *within* the cutoff by ID. A move between two wallets
// appears on both. Formatting-only changes remain in the general comparison.
internal fun List<PmAccountPair>.onDay(day:LocalDate,zone:ZoneId):List<PmDayReview> {
    val until=day.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
    return map {pair->
        val old=pair.old
        val new=pair.new
        val name=(new ?: requireNotNull(old)).name+" · ID "+pair.id
        if(old==null || new==null) return@map PmDayReview(name,
            if(old==null) "новый счёт" else "нет в выбранном файле")
        if(old.code==null || old.code!=new.code || old.currencyId!=new.currencyId ||
            old.symbol!=new.symbol || old.precision!=new.precision ||
            old.status !in listOf("0","1") || old.status!=new.status)
            return@map PmDayReview(name,"проверьте валюту, точность и статус")
        val title=name+" · "+old.code
        fun problem(a:PmAuditAccount):String? {
            if(a.disputed) return "спорная связь перевода в файле"
            if(a.opening==null) return "начальный остаток"
            for(m in a.events) {
                val reason=when {
                    m.millis==null -> "дата"
                    m.millis>=until -> continue
                    m.signed==null -> "статус, сумма или направление"
                    else -> continue
                }
                return "№ "+m.line+" · ID "+m.id+" · "+reason
            }
            return null
        }
        val issues=listOfNotNull(problem(old)?.let {"исходный · "+it},problem(new)?.let {"выбранный · "+it})
        if(issues.isNotEmpty()) return@map PmDayReview(title,issues.joinToString(" · "))
        fun through(a:PmAuditAccount)=a.events.filter {requireNotNull(it.millis)<until}.associateBy {it.id}
        val left=through(old)
        val right=through(new)
        fun total(a:PmAuditAccount,inScope:Map<String,PmAuditEvent>):PmDayTotal {
            val flow=inScope.values.fold(PmFlow()) {sum,m->
                val v=requireNotNull(m.signed)
                if(v>0) sum.add(1,v) else sum.add(0,-v)
            }
            return PmDayTotal(requireNotNull(a.opening),flow,a.events.size-inScope.size)
        }
        fun describe(m:PmAuditEvent?):String {
            if(m==null) return "нет в срезе"
            val at=Instant.ofEpochMilli(requireNotNull(m.millis)).atZone(zone).toOffsetDateTime()
            return "№ "+m.line+" · "+at+" · "+requireNotNull(m.signed).toBigInteger().pmMoney()
        }
        val differences=(left.keys+right.keys).mapNotNull {id->
            val a=left[id]
            val b=right[id]
            if(a?.signed==b?.signed && a?.millis==b?.millis) null
            else "Операция ID "+id+" · "+describe(a)+" → "+describe(b)
        }
        PmDayReview(title,old=total(old,left),new=total(new,right),details=differences)
    }.sortedByDescending {it.different}
}
