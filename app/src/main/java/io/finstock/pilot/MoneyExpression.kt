package io.finstock.pilot

import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode

/** Decimal calculator, no scripts, variables or floating point. Round only the final monetary result to cents. */
object MoneyExpression {
    fun evaluate(input: String): Long {
        require(input.length in 1..128)
        val parser=Parser(input.replace(',','.').replace('×','*').replace('÷','/').replace('−','-'))
        val result=parser.sum(0)
        require(parser.peek()==null)
        return minor(result.setScale(2,RoundingMode.HALF_UP).toPlainString())
    }

    private class Parser(val value: String) {
        var offset=0
        fun peek(): Char? {
            while (value.getOrNull(offset)?.isWhitespace()==true) offset++
            return value.getOrNull(offset)
        }

        fun sum(depth: Int): BigDecimal {
            var total=product(depth)
            while(true) when(peek()) {
                '+' -> { offset++; total+=product(depth) }
                '-' -> { offset++; total-=product(depth) }
                else -> return total
            }
        }

        private fun product(depth: Int): BigDecimal {
            var value=atom(depth)
            while(true) when(peek()) {
                '*' -> { offset++; value*=atom(depth) }
                '/' -> {
                    offset++
                    val divisor=atom(depth)
                    require(divisor.signum()!=0) { "Деление на ноль" }
                    value=value.divide(divisor,MathContext.DECIMAL128)
                }
                else -> return value
            }
        }

        private fun atom(depth: Int): BigDecimal {
            require(depth<=12)
            if(peek()=='(') {
                offset++
                val part=sum(depth+1)
                require(peek()==')')
                offset++
                return part
            }
            val start=offset
            while (offset<value.length && value[offset] in "0123456789.") offset++
            val token=value.substring(start,offset)
            require(token.matches(Regex("[0-9]{1,12}([.][0-9]{1,2})?")))
            return token.toBigDecimal()
        }
    }
}
