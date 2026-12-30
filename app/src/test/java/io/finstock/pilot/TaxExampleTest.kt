package io.finstock.pilot

import org.junit.Test

class TaxExampleTest {
    // Official illustrative amounts only. No regional rate is selected by the app.
    @Test fun checkPublishedAnnualExampleInWholeRubles() {
        val proceeds=25000000L
        val costs=24000000L
        val ordinary=(proceeds-costs)*15/100
        val floor=proceeds/100
        check(ordinary==150000L && maxOf(ordinary,floor)==250000L)
    }
}
