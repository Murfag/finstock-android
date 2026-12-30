package io.finstock.pilot

import androidx.sqlite.db.SupportSQLiteDatabase
import java.time.LocalDate
import java.time.YearMonth

// Resolve references before Room can coerce integers into booleans. Workbook rows
// are inserted in order, while the application's queries sort by date or name.
internal fun SupportSQLiteDatabase.checkFinancialSheets() {
    fun checkRows(sheet:String, statement:String, validate:android.database.Cursor.(String)->Unit) {
        query(statement).use { c ->
            while(c.moveToNext()) c.validate("$sheet · строка ${c.position+2} · ")
        }
    }
    fun ensure(valid:Boolean, location:String) {
        if(!valid) throw ImportIssue(location)
    }
    val names=sortedSetOf(String.CASE_INSENSITIVE_ORDER)
    val currencies=mutableSetOf<String>()
    checkRows("Wallet","SELECT id,name,currency,opening,openingRub,since FROM Wallet ORDER BY rowid") { at ->
        ensure(getString(0).isNotBlank(),at+"id")
        val name=getString(1)
        ensure(name.isNotBlank() && name.length<=80 && names.add(name),at+"name · требуется уникальное название")
        val currency=getString(2)
        currencies.add(currency)
        val amount=getLong(3)
        ensure(amount in -99999999999999L..99999999999999L,at+"opening")
        ensure(isNull(4) || (amount>0 && currency!="RUB" && getLong(4)>0),at+"openingRub")
        ensure(isIsoDay(getString(5)),at+"since")
    }
    checkRows("Revision","""SELECT r.categoryId,c.kind,r.kind,r.rate,w.currency,z.currency,
        m.amount,n.amount,r.incomeRub,r.version,r.label,r.document,r.action
        FROM Revision r LEFT JOIN Category c ON r.categoryId=c.id
        LEFT JOIN Movement m ON m.action=r.action AND m.leg=0
        LEFT JOIN Movement n ON n.action=r.action AND n.leg=1
        LEFT JOIN Wallet w ON m.wallet=w.id LEFT JOIN Wallet z ON n.wallet=z.id ORDER BY r.rowid""") { at ->
        val kind=getLong(2)
        ensure(kind in 0L..2L,at+"kind")
        ensure(isNull(0) || (!isNull(1) && kind<2 && getLong(1)==kind),at+"categoryId · категория не соответствует операции")
        val rate=getString(3)
        if(rate.isNotEmpty()) {
            val credit=runCatching { transferCredit(Draft(kind=2,wallet="",rate=rate),false,Math.negateExact(getLong(6))) }.getOrNull()
            ensure(kind==2L && getString(4)!=getString(5) && credit==getLong(7),at+"rate · курс не соответствует суммам перевода")
        }
        ensure(isNull(8) || (kind==1L && getString(4)!="RUB" && getLong(8)>0),at+"incomeRub")
        ensure(getLong(9) in 1L..Int.MAX_VALUE.toLong(),at+"version")
        ensure(getString(10).length in 1..1024,at+"label")
        ensure(getString(11).isNotBlank() && getString(12).isNotBlank(),at+"document / action")
    }
    checkRows("SpendingLimit","""SELECT s.name,s.currency,s.amount,s.start,s.end,s.categoryId,c.kind
        FROM SpendingLimit s LEFT JOIN Category c ON s.categoryId=c.id ORDER BY s.rowid""") { at ->
        ensure(getString(0).isNotBlank(),at+"name")
        ensure(getString(1) in currencies,at+"currency")
        ensure(getLong(2)>0,at+"amount")
        ensure(isIsoDay(getString(3)),at+"start")
        ensure(isIsoDay(getString(4)) && getString(3)<=getString(4),at+"end")
        ensure(isNull(5) || getLong(6)==0L,at+"categoryId · выберите категорию расходов")
    }
    checkRows("Goal","SELECT name,currency,amount,month FROM Goal ORDER BY rowid") { at ->
        ensure(getString(0).isNotBlank(),at+"name")
        ensure(getString(1) in currencies,at+"currency")
        ensure(getLong(2)>0,at+"amount")
        val month=getString(3)
        ensure(month.length==7 && runCatching {YearMonth.parse(month).toString()==month}.getOrDefault(false),at+"month")
    }
    // A linked transfer can have been moved or cancelled after the contribution
    // was linked. Only a genuine historical match is needed. Progress uses the live one.
    checkRows("Contribution","""SELECT a.day,a.document,a.amount,g.month,EXISTS(
        SELECT 1 FROM Revision r JOIN Movement m ON m.action=r.action AND m.leg=1
        JOIN Wallet w ON w.id=m.wallet
        WHERE r.document=a.document AND r.kind=2 AND r.voided=0 AND w.currency=g.currency
        AND substr(r.day,1,7)=g.month),EXISTS(
        SELECT 1 FROM Revision r JOIN Movement m ON m.action=r.action AND m.leg=1
        JOIN Wallet w ON w.id=m.wallet
        WHERE r.document=a.document AND r.kind=2 AND r.voided=0 AND w.currency=g.currency
        AND substr(r.day,1,7)=g.month AND (a.day='' OR r.day=a.day))
        FROM Contribution a JOIN Goal g ON a.goal=g.id ORDER BY a.rowid""") { at ->
        if(isNull(1)) {
            ensure(isIsoDay(getString(0)) && getString(0).startsWith(getString(3)),at+"day")
            ensure(getLong(2)>0,at+"amount")
        } else {
            ensure(getLong(2)==0L,at+"amount · сумма берётся из перевода")
            ensure(getLong(4)==1L,at+"document · нет перевода в валюте и месяце цели")
            ensure(getLong(5)==1L,at+"day · дата не соответствует переводу")
        }
    }
}

private fun isIsoDay(s:String)=s.length==10 && runCatching {LocalDate.parse(s).toString()==s}.getOrDefault(false)
