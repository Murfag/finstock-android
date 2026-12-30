package pilot

import com.inventra.app.data.local.entity.*
import com.inventra.app.data.repository.InventraRepository
import java.lang.reflect.Proxy
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.runBlocking
import org.junit.Test

class InventraFlowTest {
    private var product = ProductEntity(id = "roll", name = "Film", unit = "kg")
    private val sales = mutableListOf<SaleEntity>()
    private val purchases = mutableListOf<StockPurchaseEntity>()

    private inline fun <reified T> dao(): T =
        Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, args ->
            when (method.name) {
                "getProductById" -> product
                "insertPurchase" -> { purchases.add(args[0] as StockPurchaseEntity); Unit }
                "insertSale" -> { sales.add(args[0] as SaleEntity); Unit }
                "deleteSale" -> { sales.remove(args[0] as SaleEntity); Unit }
                "updateStockStats" -> {
                    product = product.copy(currentStockQty = args[1] as Double, currentAvgCost = args[2] as Double)
                    Unit
                }
                else -> if (method.returnType == Flow::class.java) emptyFlow<Any>() else error(method.name)
            }
        } as T

    @Test fun purchasesAndSale() = runBlocking {
        val subject = InventraRepository(dao(), dao(), dao(), dao())
        for (price in listOf(180.0, 210.0)) {
            subject.addStockPurchase(StockPurchaseEntity(productId = "roll", quantity = 10.0,
                costPerUnit = price, totalCost = price * 10))
        }
        check(purchases.size == 2 && product.currentStockQty == 20.0)
        check(product.currentAvgCost == 195.0)
        check(subject.addSale("roll", 21.0, 300.0, 1, "").isFailure)
        check(sales.isEmpty() && product.currentStockQty == 20.0)
        subject.addSale("roll", 10.0, 300.0, 2, "").getOrThrow()
        check(product.currentStockQty == 10.0 && sales.single().totalCost == 1950.0)
        check(sales.single().profit == 1050.0)
        subject.deleteSale(sales.single())
        check(sales.isEmpty() && product.currentStockQty == 20.0)
        subject.addSale("roll", 5.0, 300.0, 3, "").getOrThrow()
        check(product.currentStockQty == 15.0 && sales.single().totalCost == 975.0)
    }
}
