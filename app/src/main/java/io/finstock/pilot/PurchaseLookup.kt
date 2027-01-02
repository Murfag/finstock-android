package io.finstock.pilot

import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.room.withTransaction
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

internal enum class Lookup { SUPPLIER, CARRIER, PLACE, ITEM }

// These are explicit directory writes. Receiving stock and recording payments
// require a separate confirmation, even for the first invoice of a new profile.
internal sealed interface PurchaseAddition {
    val id:String
    data class Contact(val party:Party,val existing:Boolean=false):PurchaseAddition {
        override val id get()=party.id
    }
    data class Location(val name:String,override val id:String=uid()):PurchaseAddition
    data class Product(val row:Variant,val fields:Map<String,String>,val duplicate:Boolean):PurchaseAddition {
        override val id get()=row.id
    }
}

internal suspend fun PilotDb.addForPurchase(input:PurchaseAddition):TradeState=withTransaction {
    require(input.id.isNotBlank())
    when(input) {
        is PurchaseAddition.Contact->{
            val current=tradeDao().parties().singleOrNull {it.id==input.id}
            if(input.existing) {
                check(current==input.party)
                if(!input.party.supplier) tradeDao().saveParty(input.party.copy(supplier=true))
            } else {
                check(current==null && input.party.supplier)
                tradeDao().saveParty(input.party)
            }
        }
        is PurchaseAddition.Location->{
            check(stockDao().places().none {it.id==input.id})
            stockDao().savePlace(Place(input.id,input.name))
        }
        is PurchaseAddition.Product->{
            val type=catalogDao().catalog().typeOf(input.row)
            require(type.role!="Услуга" && !input.row.archived)
            catalogDao().createVariant(input.row,input.fields,input.duplicate)
        }
    }
    tradingState()
}

internal class PurchaseLookup {
    var page by mutableStateOf<Lookup?>(null)
    var busy by mutableStateOf(false)
}

@Composable
internal fun PurchaseLookupEditor(db:PilotDb,state:TradeState,lookup:PurchaseLookup,page:Lookup,
    initial:Variant?,selected:(TradeState,String)->Unit) {
    val scope=journalScope()
    var problem by remember {mutableStateOf("")}
    var duplicate by remember {mutableStateOf(false)}
    fun submit(entry:PurchaseAddition) {
        if(lookup.busy) return
        lookup.busy=true
        problem=""
        scope.launch {
            try {
                val refreshed=db.addForPurchase(entry)
                selected(refreshed,entry.id)
                lookup.page=null
            } catch(e:CancellationException) {throw e}
            catch(_:MatchingVariant) {duplicate=true}
            catch(_:Exception) {
                problem=when(page) {
                    Lookup.PLACE->"Проверьте название склада. Такое место уже может быть в архиве или в списке."
                    Lookup.ITEM->"Проверьте название, характеристики, цену и единицы позиции."
                    else->"Не удалось выбрать контакт. Проверьте данные и актуальность карточки."
                }
            } finally {lookup.busy=false}
        }
    }
    Text("Запись сохранится в справочнике, даже если потом отменить закупку.")
    if(problem.isNotBlank()) Text(problem,color=MaterialTheme.colorScheme.error)
    when(page) {
        Lookup.SUPPLIER,Lookup.CARRIER->{
            val row=remember {Party(uid(),"")}
            PartyEditor(row,state.data.directory,forPurchase=true,busy=lookup.busy,
                pick={submit(PurchaseAddition.Contact(it,existing=true))}) {
                submit(PurchaseAddition.Contact(it))
            }
        }
        Lookup.PLACE->{
            var name by remember {mutableStateOf("")}
            Field(name,"Название склада") {name=it}
            Button({submit(PurchaseAddition.Location(name))},enabled=!lookup.busy && name.isNotBlank()) {
                Text("Сохранить склад")
            }
        }
        Lookup.ITEM->{
            val types=state.catalog.latest.filterNot {it.archived || it.role=="Услуга"}
            if(types.isEmpty()) {
                Text("В каталоге нет активных типов для складского учёта.")
                return
            }
            var type by remember {mutableStateOf(types.find {it.id==initial?.type} ?: types.first())}
            Choice("Тип позиции",type,types,{it.name}) {type=it;duplicate=false;problem=""}
            key(type) {
                VariantEditor(state.catalog,type,null,lookup.busy,duplicate,{duplicate=false}) {row,fields,allow->
                    submit(PurchaseAddition.Product(row,fields,allow))
                }
            }
        }
    }
}
