import com.ezylang.evalex.Expression;
import java.math.BigDecimal;

public final class FormulaProbe {
    public static void main(String[] args) throws Exception {
        BigDecimal metres = new Expression("qty * (length + allowance) / 100")
            .with("qty",2000).with("length",35).with("allowance",2).evaluate().getNumberValue();
        if (metres.compareTo(new BigDecimal("740"))!=0) throw new AssertionError();
        Expression first = new Expression("second + 1");
        Expression second = new Expression("first + 1");
        if (first.getUndefinedVariables().isEmpty() || second.getUndefinedVariables().isEmpty())
            throw new AssertionError();
        BigDecimal invalidUnits = new Expression("kg + pieces").with("kg",1).with("pieces",2)
            .evaluate().getNumberValue();
        if (invalidUnits.compareTo(new BigDecimal("3"))!=0) throw new AssertionError();
        System.out.println("PASS EvalEx: 740 m, two unresolved references, raw kg + pieces accepted");
    }
}
