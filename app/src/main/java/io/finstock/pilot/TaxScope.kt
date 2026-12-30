package io.finstock.pilot

import androidx.room.Entity
import java.time.LocalDate

@Entity(primaryKeys=["id","version"])
data class TaxScope(val id:String,val version:Int,val business:Boolean,val regime:String,
    val direction:String,val start:String,val end:String,val source:String,val active:Boolean=true) {
    fun checkVersion(old:TaxScope?) {
        require(id.isNotBlank() && version>0 && version==Math.incrementExact(old?.version ?: 0))
        require(old==null || old.business==business)
        require(regime in regimes && (regime==regimes.last() || business==(regime!=regimes[3])))
        require(direction.trim().isNotEmpty() && source.isNotBlank() && direction.length<=128 && source.length<=512)
        require(start.length==10 && end.length==10 && LocalDate.parse(start)<=LocalDate.parse(end))
    }
    fun checkOverlap(current:List<TaxScope>) {
        if(active) require(current.none {it.active && it.id!=id && it.business==business && it.regime==regime &&
            it.direction.trim().equals(direction.trim(),true) && start<=it.end && end>=it.start})
    }
    fun covers(h:TaxBill)=active && h.regime==regime && h.business==business && h.direction==direction &&
        h.start>=start && h.end<=end

    fun caption()=(if(business) "ИП" else "Личное")+" · "+direction+" · "+regime+" · "+
        dateLabel(start)+" — "+dateLabel(end)+" · версия "+version
}

@Entity(primaryKeys=["bill","version"])
data class TaxBinding(val bill:String,val version:Int,val scope:String,val revision:Int)

internal fun Taxes.validateScopes() {
    val records=scopes.associateBy {it.id to it.version}
    val bills=history.associateBy {it.id to it.version}
    for(x in scopes) {
        try {
            x.checkVersion(records[x.id to x.version-1])
            if(x in currentScopes) x.checkOverlap(currentScopes)
        } catch(_:IllegalArgumentException) {
            throw ImportIssue("TaxScope · проверьте профиль, направление, даты и версии · "+x.id.take(12))
        }
    }
    for(link in bindings) {
        val bill=bills[link.bill to link.version]
        val entry=records[link.scope to link.revision]
        if(bill==null || entry?.covers(bill)!=true)
            throw ImportIssue("TaxBinding · проверьте период и направление обязательства · "+link.bill.take(12))
    }
}
