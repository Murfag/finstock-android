package io.finstock.pilot

import java.time.LocalDate

// Used only by synthetic device and JVM tests. The independent linear scan
// deliberately mirrors report inclusion, not the event-bucket implementation.
internal fun dealPeriodProbe():String {
    val days=List(1850) {LocalDate.of(2020,1,1).plusDays(it.toLong()).toString()}
    val deals=List(12600) {i->Deal("item"+i,"client"+(i%5),days[(i*37)%1800])}
    val results=deals.withIndex().associate { (i,deal)->
        val offset=(i*37)%1800+i%4
        val delivered=if(i%11==0) null else days[offset]
        val paid=if(i%7==0) null else days[offset+i%31]
        val earned=if(delivered==null) null else paid
        deal.id to DealResult(100L,if(paid==null) 0L else 100L,delivered,earned,80L,null,paid)
    }
    val begin=System.nanoTime()
    val index=DealPeriodIndex(deals,results)
    val build=System.nanoTime()-begin
    var scan=0L
    var indexed=0L
    fun compare(first:String,last:String,client:String,round:Int) {
        val span=first..last
        fun full():List<Deal> {
            val start=System.nanoTime()
            val rows=deals.filter {deal->
                if(client.isNotBlank() && deal.customer!=client) return@filter false
                val result=results.getValue(deal.id)
                val delivery=result.fulfilled ?: return@filter false
                if(delivery>last) return@filter false
                val paid=result.recognized
                if(paid==null || paid>last) delivery in span else paid in span
            }
            if(round>=0) scan+=System.nanoTime()-start
            return rows
        }
        fun fast():List<Deal> {
            val start=System.nanoTime()
            val rows=index.select(first,last,client)
            if(round>=0) indexed+=System.nanoTime()-start
            return rows
        }
        check(if(round%2==0) full()==fast() else fast()==full())
    }
    compare(days.first(),days.last(),"",-1)
    compare(days[100],days[106],"client3",-1)
    compare(days[1800],days.last(),"",-1)
    for(i in 0 until 12) {
        val at=20+i*157
        compare(days[at],days[at+6],if(i%3==0) "client"+(i%5) else "",i)
    }
    return listOf(build,scan,indexed).joinToString(",") {(it/1000L).toString()}
}
