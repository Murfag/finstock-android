package io.finstock.pilot

import org.junit.Test

class MoneyExpressionTest {
    @Test fun decimalArithmetic() {
        for ((input, expected) in mapOf("125,50" to 12550L, "1+2*3" to 700L, "(2,25 + 0.75) × 4" to 1200L,
            "1 ÷ 3 * 3" to 100L, "0.01 / 2" to 1L, "5 - 2 - 1" to 200L, "2 × (3−1)" to 400L))
            check(MoneyExpression.evaluate(input)==expected)
    }

    @Test fun rejectInvalidBeforePosting() {
        for (input in listOf("0","1,005","2 - 2","5/(3-3)","1e6","1 2","(3","5)","-9","1+",
            "9".repeat(13), "1+".repeat(70)+"1","(".repeat(13)+"1"+")".repeat(13)))
            check(runCatching { MoneyExpression.evaluate(input) }.isFailure)
    }
}
