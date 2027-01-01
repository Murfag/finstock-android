package io.finstock.pilot

// Historical references point to the revision that was current at the time.
// Corrections and cancellations in the journal must survive a round trip.
internal suspend fun PilotDb.verifyBankAndTax(tax:Taxes,rules:RuleBook=approvedRules) {
    val book=tax.book
    val current=book.rows.associateBy {it.revision.document}
    val revisions=mutableMapOf<String,Map<Int,Posted>>()
    suspend fun historical(id:String,version:Int):Posted {
        val row=current.getValue(id)
        if(row.revision.version==version) return row
        return revisions.getOrPut(id) {journal().history(id).associateBy {it.revision.version}}.getValue(version)
    }
    val contracts=book.contracts.associateBy {it.wallet to it.version}
    // Validate the old rate calendars independently of later withdrawals and closures.
    val empty=Ledger(book.wallets.map {it.copy(archived=false,opening=0)},emptyList(),null)
    val dates=mutableMapOf<Pair<String,Int>,Set<String>>()
    for(c in book.contracts) verifyReference("Contract",c.wallet,c.version) {
        c.validate(empty)
        if(c.version>1) {
            val old=contracts.getValue(c.wallet to c.version-1)
            require(old.type==c.type && (c.type==CREDIT || old.start==c.start))
        }
    }
    // Active payments must also be visible under the latest schedule. Validate
    // amounts against the original contract, independently of revised amounts.
    val currentLoans=book.contracts.filter {it.type==LOAN}.groupBy {it.wallet}
        .mapValues {(_,versions)->versions.maxBy {it.version}}
    val loanSlots=mutableMapOf<Pair<String,String>,MutableSet<Int>>()
    val loanTotals=mutableMapOf<Triple<String,Int,String>,Long>()
    val schedules=mutableMapOf<Pair<String,Int>,Map<String,Installment>>()
    for(p in book.settlements) {
        val first=try {historical(p.document,1)} catch(_:NoSuchElementException) {
            throw ImportIssue("Settlement · не найдена исходная операция")
        }
        verifyReference("Settlement",p.wallet,p.version) {
            val key=p.wallet to p.version
            val c=contracts.getValue(key)
            val latest=current.getValue(p.document)
            require(latest.wallet==first.wallet && latest.target==first.target && latest.revision.kind==first.revision.kind)
            require(p.day==first.revision.day && !first.revision.voided && p.actual>=0 && p.forecast>=0)
            require(p.reason.length<=256 && (p.actual==p.forecast || p.reason.isNotBlank()))
            when {
                p.period=="CLOSE" -> {
                    require(c.type in listOf(SAVINGS,DEPOSIT) && p.day>=c.end && p.forecast==p.actual)
                    require(first.wallet==p.wallet && first.target==c.other && first.received==p.actual)
                }
                c.type==LOAN -> {
                    val scheduled=schedules.getOrPut(key) {c.schedule().associateBy {it.date}}.getValue(p.statementEnd)
                    if(!latest.revision.voided) {
                        val active=currentLoans.getValue(c.wallet)
                        val effective=schedules.getOrPut(active.wallet to active.version) {
                            active.schedule().associateBy {it.date}
                        }
                        if(p.statementEnd !in effective) throw ImportIssue(
                            "Settlement · в действующем графике нет срока "+dateLabel(p.statementEnd)+" с погашением")
                    }
                    val amount=requireNotNull(first.received)
                    require(first.wallet==c.other && first.target==c.wallet && amount in 1..scheduled.principal)
                    require(p.forecast==scheduled.interest && p.actual==first.fee)
                    require(amount==scheduled.principal || p.reason.isNotBlank())
                    val slot=if(p.period==scheduled.date) {
                        require(amount==scheduled.principal)
                        1
                    } else {
                        val n=p.period.substringAfter("/").toInt()
                        require(n>0 && p.period==scheduled.date+"/"+n && (n>1 || amount<scheduled.principal))
                        require(p.day>=c.start)
                        n
                    }
                    require(loanSlots.getOrPut(c.wallet to scheduled.date) {mutableSetOf()}.add(slot))
                    // Later journal corrections and contract revisions are reconciled on screen.
                    // Unchanged live payments under a single schedule may not overfill the row.
                    if(!latest.revision.voided && latest.revision.version==1) {
                        val row=Triple(c.wallet,c.version,scheduled.date)
                        val paid=Math.addExact(loanTotals[row] ?: 0L,amount)
                        require(paid<=scheduled.principal)
                        loanTotals[row]=paid
                    }
                }
                c.type==CREDIT -> {
                    val slot=p.period.removePrefix(c.end+"/").toIntOrNull()
                    require(p.period==c.end || (slot!=null && slot>=2 && p.period==c.end+"/"+slot))
                    require(first.wallet==c.other && first.target==c.wallet && first.received==p.actual)
                }
                else -> {
                    require(p.period in dates.getOrPut(key) {c.projection(empty).map {it.date}.toSet()})
                    require(first.revision.kind==1 && first.wallet==(if(c.capitalise) c.wallet else c.other))
                    require(first.amount==p.actual)
                }
            }
        }
    }
    for(slots in loanSlots.values) {
        if(slots.maxOrNull()!=slots.size)
            throw ImportIssue("Settlement · в последовательности платежей по кредиту пропущена часть")
    }
    tax.validateScopes()
    val bills=tax.history.associateBy {it.id to it.version}
    for(h in tax.history) verifyReference("TaxBill",h.id,h.version) {
        require(h.version>=1)
        validateTaxBill(h,bills[h.id to h.version-1],rules)
    }
    for(item in tax.basis) verifyReference("TaxBasis",item.bill,item.version) {
        val h=bills.getValue(item.bill to item.version)
        validateTaxBasis(h,item,historical(item.document,item.revision),book)
    }
    for(h in tax.history.filter {it.rule!=MANUAL_RULE}) {
        val sources=tax.sources(h).map {it to historical(it.document,it.revision)}
        verifyReference("TaxBill",h.id,h.version) {
            val scope=requireNotNull(tax.scope(h))
            rules.forRecord(scope,h).verifyStored(scope,h,sources)
        }
    }
    val latest=tax.latest.associateBy {it.id}
    val currencies=book.wallets.associate {it.id to it.currency}
    for((doc,parts) in tax.payments.groupBy {it.document}) verifyReference("TaxPayment",doc,1) {
        val row=tax.cash.getValue(doc)
        require(currencies[row.wallet]=="RUB" && row.revision.kind==0)
        require(parts.all {it.amount>0 && latest.getValue(it.bill).business==row.revision.business})
        require(parts.fold(0L) {a,p->Math.addExact(a,p.amount)} == Math.negateExact(row.amount))
        require(book.settlements.none {it.document==doc})
    }
    val allocations=tax.payments.groupBy {it.document}
    for((doc,changes) in tax.allocationChanges.groupBy {it.document}) {
        var previous:Map<String,Long>?=null
        val versions=changes.groupBy {it.version}.toSortedMap()
        for((index,entry) in versions.entries.withIndex()) verifyReference("TaxAllocationChange",doc,entry.key) {
            require(entry.key==index+1)
            val rows=entry.value
            val first=rows.first()
            val payment=tax.cash.getValue(doc)
            val total=Math.negateExact(payment.amount)
            require(java.time.LocalDate.parse(first.changed).toString()==first.changed)
            require(first.reason.isNotBlank() && first.reason.length<=256)
            require(rows.distinctBy {it.bill}.size==rows.size)
            require(rows.all {
                it.reason==first.reason && it.changed==first.changed &&
                    bills.getValue(it.bill to it.billVersion).business==payment.revision.business &&
                    it.priorAmount>=0 && it.nextAmount>=0 && (it.priorAmount>0 || it.nextAmount>0)
            })
            val before=rows.associate {it.bill to it.priorAmount}.filterValues {it>0}
            val after=rows.associate {it.bill to it.nextAmount}.filterValues {it>0}
            require(before!=after && (previous==null || before==previous))
            for(parts in listOf(before,after)) require(parts.values.fold(0L) {a,b->Math.addExact(a,b)}==total)
            if(entry.key==versions.size) require(after==allocations.getValue(doc).associate {it.bill to it.amount})
            previous=after
        }
    }
    for(h in latest.values) verifyReference("TaxPayment",h.id,h.version) {tax.due(h)}
}

private inline fun verifyReference(table:String,id:String,version:Int,validate:()->Unit) {
    try {validate()} catch(e:ImportIssue) {throw e} catch(e:Exception) {
        if(e is kotlinx.coroutines.CancellationException) throw e
        throw ImportIssue(table+" · "+id.take(12)+" · версия "+version+" · проверьте условия, даты, суммы и связи с операциями")
    }
}
