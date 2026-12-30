package io.finstock.pilot

import java.math.BigInteger

// Reserve independent names in each scope without ever changing the external
// ID, moving a child to another parent or merging two source records.
internal class PmNames(private val limit:Int) {
    private val assigned=java.util.TreeSet<String>(String.CASE_INSENSITIVE_ORDER)
    fun reserve(original:String,line:Int):String {
        if(original.length<=limit && assigned.add(original)) return original
        var n=1
        while(true) {
            val suffix=" · №"+line+(if(n==1) "" else "-"+n)
            var prefix=original.take(limit-suffix.length).trimEnd()
            if(prefix.lastOrNull()?.isHighSurrogate()==true) prefix=prefix.dropLast(1)
            val candidate=prefix+suffix
            if(assigned.add(candidate)) return candidate
            n++
        }
    }
}

data class PmFlow(val incoming:BigInteger=BigInteger.ZERO,val outgoing:BigInteger=BigInteger.ZERO,
                  val count:Int=0) {
    fun add(kind:Int,minor:Long):PmFlow {
        require(kind in 0..1 && minor>0)
        return if(kind==1) copy(incoming=incoming+minor.toBigInteger(),count=count+1)
            else copy(outgoing=outgoing+minor.toBigInteger(),count=count+1)
    }
}

data class PmSkipped(val line:Int,val day:String,val reason:String)

data class PmStatement(
    val id:String,val name:String,val currency:String,val archived:Boolean,val opening:Long,
    val flows:Map<String,PmFlow>,val skipped:List<PmSkipped>,val original:String
) {
    val closing=flows.values.fold(opening.toBigInteger()) {sum,f->sum+f.incoming-f.outgoing}.longValueExact()
    val posted=flows.values.sumOf {it.count}
    val total=posted+skipped.size
    fun difference(text:String):BigInteger? {
        val input=text.trim().replace('−','-').replace(',','.')
        if(!input.matches(Regex("[+-]?[0-9]{1,17}([.][0-9]{1,2})?"))) return null
        return input.toBigDecimal().movePointRight(2).toBigIntegerExact()-closing.toBigInteger()
    }
    fun matches(text:String)=difference(text)==BigInteger.ZERO
}

internal fun BigInteger.pmMoney():String=toBigDecimal(2).toPlainString().replace('.',',')
