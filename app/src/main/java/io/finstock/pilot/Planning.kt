package io.finstock.pilot

import androidx.room.*
import java.time.LocalDate
import java.time.YearMonth

@Entity(foreignKeys=[ForeignKey(Category::class,["id"],["categoryId"])],indices=[Index("categoryId")])
data class SpendingLimit(@PrimaryKey val id:String,val name:String,val start:String,val end:String,
                         val currency:String,val amount:Long,val categoryId:String?,val business:Boolean?) {
    fun filter()=MoneyFilter(since=start,until=end,business=business,category=categoryId.orEmpty())
    fun items(book:Ledger):List<Posted> {
        val accounts=book.wallets.associateBy { it.id }
        return filter().select(book).filter { row ->
            accounts.getValue(row.wallet).currency==currency && (row.revision.kind==0 || row.fee>0)
        }
    }
    fun spent(book:Ledger)=items(book).fold(0L) { total,row ->
        Math.addExact(total,if(row.revision.kind==0) -row.amount else row.fee)
    }
}

@Entity
data class Goal(@PrimaryKey val id:String,val name:String,val month:String,val currency:String,val amount:Long)

@Entity(foreignKeys=[ForeignKey(Goal::class,["id"],["goal"]),ForeignKey(Document::class,["id"],["document"])],
    indices=[Index("goal"),Index("document",unique=true)])
data class Contribution(@PrimaryKey val id:String,val goal:String,val day:String,val amount:Long,val document:String?)

data class Plans(val limits:List<SpendingLimit> = emptyList(),val goals:List<Goal> = emptyList(),
                 val contributions:List<Contribution> = emptyList()) {
    fun progress(goal:Goal,book:Ledger):List<Pair<Contribution,Long>> {
        val current=book.live.associateBy { it.revision.document }
        val currency=book.wallets.associate { it.id to it.currency }
        return contributions.filter { it.goal==goal.id }.map { c ->
            val linked=current[c.document]
            val amount=when {
                c.document==null -> c.amount
                linked==null || linked.revision.kind!=2 -> 0L
                !linked.revision.day.startsWith(goal.month) || currency[linked.target]!=goal.currency -> 0L
                else -> requireNotNull(linked.received)
            }
            c to amount
        }
    }
}

fun limitWarnings(draft:Draft,book:Ledger):List<String> {
    if(book.plans.limits.isEmpty() || draft.kind==1) return emptyList()
    val from=book.wallets.first { it.id==draft.wallet }
    val amount=if(draft.kind==0) MoneyExpression.evaluate(draft.amount)
        else if(draft.fee.isNotBlank()) MoneyExpression.evaluate(draft.fee) else return emptyList()
    val tree=Directory(book.categories)
    val category=draft.categoryId ?: book.categories.find {
        it.kind==draft.kind && it.parent==null && it.name.equals(draft.label.trim(),true)
    }?.id
    return book.plans.limits.mapNotNull { limit ->
        if(from.currency!=limit.currency || draft.day !in limit.start..limit.end ||
            limit.business?.let { it!=draft.business }==true ||
            (limit.categoryId!=null && (category==null || tree.branch(category).none { it.id==limit.categoryId }))) return@mapNotNull null
        val spent=limit.items(book).filterNot { it.revision.document==draft.document }
            .fold(amount) { sum,row -> Math.addExact(sum,if(row.revision.kind==0) -row.amount else row.fee) }
        if(spent>limit.amount) limit.name+" · превышение на "+display(spent-limit.amount)+" "+limit.currency else null
    }
}
