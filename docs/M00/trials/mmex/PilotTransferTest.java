package pilot;

import com.money.manager.ex.core.TransactionTypes;
import com.money.manager.ex.domainmodel.AccountTransaction;
import info.javaperformance.money.MoneyFactory;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
public class PilotTransferTest {
    @Test public void withdrawalAndExchange() {
        var expense = AccountTransaction.create(1, 1, TransactionTypes.Withdrawal, 1, MoneyFactory.fromDouble(125.50));
        expense.setStatus("");
        assertEquals(9874.50, 10000 + expense.getRealSignedAmount().toDouble(), 0.0);
        expense.setStatus("V");
        assertEquals(0.0, expense.getRealSignedAmount().toDouble(), 0.0);
        var fx = AccountTransaction.create(1, 1, TransactionTypes.Transfer, 1, MoneyFactory.fromDouble(8300));
        fx.setStatus("");
        fx.setToAccountId(2L);
        fx.setToAmount(MoneyFactory.fromDouble(100));
        assertEquals(1700.0, 10000 - fx.getAmount().toDouble(), 0.0);
        assertEquals(100.0, fx.getToAmount().toDouble(), 0.0);
        assertEquals(2L, fx.getToAccountId().longValue());
        assertEquals(0.0, fx.getRealSignedAmount().toDouble(), 0.0);
    }

    @Test public void correctedDepositAndExchange() {
        var income = AccountTransaction.create(1, 1, TransactionTypes.Deposit, 1, MoneyFactory.fromDouble(800));
        income.setStatus("");
        var fx = AccountTransaction.create(1, 1, TransactionTypes.Transfer, 1, MoneyFactory.fromDouble(8300));
        fx.setStatus("");
        fx.setToAccountId(2L);
        fx.setToAmount(MoneyFactory.fromDouble(100));
        assertEquals(2500, 10000 + income.getRealSignedAmount().toDouble() - fx.getAmount().toDouble(), 0.0);
        assertEquals(100, fx.getToAmount().toDouble(), 0.0);
        assertEquals(800, income.getRealSignedAmount().toDouble()+fx.getRealSignedAmount().toDouble(), 0.0);
        income.setAmount(MoneyFactory.fromDouble(900));
        assertEquals(900, income.getRealSignedAmount().toDouble(), 0.0);
    }
}
