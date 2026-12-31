package io.finstock.pilot

// Canonical ISO dates already sort in calendar order. Keep that order in a
// compact integer without allocating substrings or parsing calendar objects.
// Unusual keys use the original string comparison, including open bounds.
private fun dateOrderKey(day:String):Int {
    if(day.length!=10 || day[4]!='-' || day[7]!='-') return -1
    var value=0
    for(i in 0..9) {
        if(i==4 || i==7) continue
        val digit=day[i]-'0'
        if(digit !in 0..9) return -1
        value=value*10+digit
    }
    return value
}

// The arrays are owned by one immutable Analytics snapshot. Position i always
// refers to deals[i], so client filters and valuation comparisons stay aligned.
internal class DealPeriodIndex(private val deals:List<Deal>,private val results:Map<String,DealResult>) {
    private val delivered=IntArray(deals.size)
    private val earned=IntArray(deals.size)
    private val compact:Boolean

    init {
        var valid=true
        for((i,deal) in deals.withIndex()) {
            val result=results.getValue(deal.id)
            val date=result.fulfilled
            val paid=result.recognized
            delivered[i]=if(date==null) Int.MAX_VALUE else dateOrderKey(date)
            earned[i]=when {
                paid==null -> Int.MAX_VALUE
                paid==date -> delivered[i]
                else -> dateOrderKey(paid)
            }
            if(delivered[i]<0 || earned[i]<0) {
                valid=false
                break
            }
        }
        compact=valid
    }

    fun select(first:String,last:String,client:String):List<Deal> {
        require(first<=last)
        val start=dateOrderKey(first)
        val end=dateOrderKey(last)
        val all=client.isBlank()
        if(!compact || start<0 || end<0) return deals.filter {deal->
            if(!all && deal.customer!=client) return@filter false
            val result=results.getValue(deal.id)
            val done=result.fulfilled ?: return@filter false
            done<=last && (result.recognized?.takeIf {it<=last} ?: done)>=first
        }
        val rows=ArrayList<Deal>()
        for(i in delivered.indices) {
            val done=delivered[i]
            if(done>end) continue
            // Until full payment, include a delivery only in its own period.
            val paid=earned[i]
            if((if(paid<=end) paid else done)<start) continue
            val deal=deals[i]
            if(all || client==deal.customer) rows.add(deal)
        }
        return rows
    }
}
