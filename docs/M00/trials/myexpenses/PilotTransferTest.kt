package pilot

import org.totschnig.myexpenses.db2.entities.Transaction
import org.junit.Test

class PilotTransferTest {
    @Test fun expenseAndExchange() {
        val expense = Transaction(id = 1, amount = -12550, accountId = 1, currency = "RUB", uuid = "e")
        check(!expense.isTransfer && 1000000L + expense.amount == 987450L)
        val out = Transaction(id = 2, amount = -830000, accountId = 1, currency = "RUB", uuid = "o",
            transferAccountId = 2, transferPeerId = 3)
        val into = Transaction(id = 3, amount = 10000, accountId = 2, currency = "USD", uuid = "i",
            transferAccountId = 1, transferPeerId = 2)
        check(out.isTransfer && into.isTransfer)
        check(out.transferPeerId == into.id && into.transferPeerId == out.id)
        check(out.transferAccountId == into.accountId && into.transferAccountId == out.accountId)
        check(1000000L + out.amount == 170000L && into.amount == 10000L)
    }
}
