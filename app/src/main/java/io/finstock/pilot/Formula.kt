package io.finstock.pilot

import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode

data class FormulaValue(val amount:BigDecimal,val dimension:String="")
data class FormulaField(val key:String,val expression:String,val unit:String="",val minimum:String="",val maximum:String="")

class Formulas(fields:List<FormulaField>,units:List<Measure>,quantity:String) {
    private val byName=fields.associateBy { it.key }
    private val measures=units.associateBy { it.symbol }
    private val active=mutableSetOf<String>()
    private val calculated=mutableMapOf("qty" to FormulaValue(number(quantity).also { require(it.signum()>0) }))
    init {
        require(fields.size<=64 && byName.size==fields.size)
        require(fields.all { it.key!="qty" && it.key.matches(Regex("[\\p{L}_][\\p{L}_0-9]{0,31}")) })
    }
    private fun resolve(key:String):FormulaValue {
        calculated[key]?.let { return it }
        require(active.add(key)) { "Цикл формул" }
        try {
            val field=byName.getValue(key)
            val answer=value(field.expression,field.unit)
            if(field.minimum.isNotBlank()) require(answer>=number(field.minimum))
            if(field.maximum.isNotBlank()) require(answer<=number(field.maximum))
            val measure=if(field.unit.isBlank()) null else measures.getValue(field.unit)
            val result=FormulaValue(answer*(measure?.let {number(it.factor,12)} ?: BigDecimal.ONE),measure?.dimension.orEmpty())
            calculated[key]=result
            return result
        } finally {active.remove(key)}
    }
    fun validate() {byName.keys.forEach { resolve(it) }}
    fun value(input:String,unit:String):BigDecimal {
        val raw=Parser(input).evaluate()
        if(unit.isBlank()) { require(raw.dimension.isBlank());return raw.amount }
        val target=measures.getValue(unit)
        if(raw.dimension.isBlank()) return raw.amount
        require(target.dimension==raw.dimension)
        return raw.amount.divide(number(target.factor,12),12,RoundingMode.HALF_UP).stripTrailingZeros()
    }

    private inner class Parser(input:String) {
        val text=input.trim().replace(',','.').replace('×','*').replace('÷','/').replace('−','-')
        var index=0
        fun next():Char? {
            while(text.getOrNull(index)?.isWhitespace()==true) index++
            return text.getOrNull(index)
        }
        fun evaluate():FormulaValue {
            require(text.length in 1..256)
            val answer=sum(0)
            require(next()==null)
            require(answer.amount.abs()<BigDecimal("1E16"))
            return answer
        }
        fun sum(depth:Int):FormulaValue {
            var a=product(depth)
            while(true) {
                val op=next()
                if(op!='+' && op!='-') return a
                index++
                val b=product(depth)
                require(a.dimension==b.dimension) { "Несовместимые единицы" }
                a=a.copy(amount=if(op=='+') a.amount+b.amount else a.amount-b.amount)
            }
        }
        fun product(depth:Int):FormulaValue {
            var a=atom(depth)
            while(true) {
                val op=next()
                if(op!='*' && op!='/') return a
                index++
                val b=atom(depth)
                if(op=='*') {
                    require(a.dimension.isBlank() || b.dimension.isBlank())
                    a=FormulaValue(a.amount.multiply(b.amount,MathContext.DECIMAL128),a.dimension.ifBlank {b.dimension})
                } else {
                    require(b.amount.signum()!=0 && (b.dimension.isBlank() || a.dimension==b.dimension))
                    a=FormulaValue(a.amount.divide(b.amount,MathContext.DECIMAL128),if(b.dimension.isBlank()) a.dimension else "")
                }
            }
        }
        fun atom(depth:Int):FormulaValue {
            require(depth<=16)
            val c=requireNotNull(next())
            if(c=='-') {index++;val value=atom(depth+1);return value.copy(amount= -value.amount)}
            if(c=='(') {index++;val result=sum(depth+1);require(next()==')');index++;return result}
            val start=index
            if(c.isLetter() || c=='_') {
                while(index<text.length && (text[index].isLetterOrDigit() || text[index]=='_')) index++
                return resolve(text.substring(start,index))
            }
            while(index<text.length && (text[index].isDigit() || text[index]=='.')) index++
            return FormulaValue(number(text.substring(start,index),12))
        }
    }
}
