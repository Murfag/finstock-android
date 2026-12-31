package io.finstock.pilot

import android.app.Activity
import android.app.Instrumentation
import android.graphics.pdf.PdfRenderer
import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import androidx.room.Room
import java.io.File
import kotlinx.coroutines.runBlocking

// M12/M13. Print the same selection as the category test on the Android renderer.
class CashPdfCheck : Instrumentation() {
    override fun onCreate(arguments:Bundle?) {
        super.onCreate(arguments)
        start()
    }

    override fun onStart() {
        val result=Bundle()
        try {
            check(Build.VERSION.SDK_INT==36 && Build.MODEL.contains("sdk",true))
            val ctx=targetContext
            check(ctx.packageName=="io.finstock.pilot.monthly")
            runBlocking {
                Room.inMemoryDatabaseBuilder(ctx,PilotDb::class.java).build().withDatabase {db->
                    val j=db.journal()
                    val day="2026-03-14"
                    j.setup(Profile(),legacyWallets[0],legacyWallets[1])
                    val oil=Category("oil",0,"Масло","repair")
                    for(c in listOf(Category("car",0,"Авто"),Category("repair",0,"Сервис","car"),
                        oil,Category("store",0,"Покупки"),Category("refund",1,"Авто"))) j.saveCategory(c)
                    fun item(id:String,value:String,kind:Int=0,business:Boolean=true)=Draft(
                        kind=kind,day=day,wallet="card",categoryId=id,amount=value,
                        business=business,tags="Север, Заказ")
                    j.commit(item("car","40"))
                    j.commit(item("repair","60",business=false))
                    j.commit(item("oil","300"))
                    j.commit(item("refund","100",kind=1))
                    j.commit(Draft(kind=2,day=day,wallet="card",target="cash",amount="83",
                        received="1",fee="2",business=true))
                    val auto=CashSelection(branch=CashBranch("car",0,"Авто"))
                    suspend fun verify(id:String,selection:CashSelection,amount:String,items:Int,detail:String?) {
                        val request=CashExport(day,day,methods.first(),selection,"","Категория","По сумме")
                        val snap=cashStatement(j.ledger(),request)
                        val totals=snap.table("Итоги").rows
                        check(totals[1][2]==amount && totals.drop(2).all {it[2]=="0.00"})
                        check(snap.table("Движения по счетам").rows.size==items)
                        val data=Exchange.write(snap,true)
                        check(Exchange.checkReport(data,snap).contains(request.heading))
                        val pdf=File(ctx.cacheDir,"branch-$id.pdf")
                        pdf.writeBytes(printReport(snap))
                        val fd=ParcelFileDescriptor.open(pdf,ParcelFileDescriptor.MODE_READ_ONLY)
                        val text=PdfRenderer(fd).use {doc->
                            (0 until doc.pageCount).joinToString("") {n->
                                doc.openPage(n).use {page->page.textContents.joinToString("") {it.text}}
                            }
                        }.filterNot {it.isWhitespace()}
                        check(selection.branch!!.label.filterNot {it.isWhitespace()} in text)
                        check("9615.00" in text && amount in text)
                        if(detail!=null) check(detail in text)
                        if(id=="after") check("Масло" !in text && "300.00" !in text)
                        File(ctx.cacheDir,"branch-$id.xlsx").writeBytes(data)
                        result.putString(id,amount)
                    }
                    val business=auto.copy(purpose=CashPurpose.BUSINESS,tag=MovementTag("север"))
                    verify("all",auto,"400.00",3,"Масло")
                    verify("business",business,"340.00",2,"Масло")
                    j.saveCategory(oil.copy(name="Смазка",parent="store",hidden=true))
                    verify("after",business,"40.00",1,null)
                    verify("moved",auto.copy(branch=CashBranch("store",0,"Покупки")),"300.00",1,"Смазка")
                }
            }
            result.putString("result","PASS")
            finish(Activity.RESULT_OK,result)
        } catch(e:Exception) {
            result.putString("result","FAIL "+e.javaClass.simpleName)
            result.putInt("line",e.stackTrace.firstOrNull {it.fileName=="CashPdfCheck.kt"}?.lineNumber ?: -1)
            finish(Activity.RESULT_CANCELED,result)
        }
    }
}
