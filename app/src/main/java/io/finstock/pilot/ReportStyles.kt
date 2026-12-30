package io.finstock.pilot

// Report sheets only. The lossless exchange profile retains its original XML.
internal fun reportStart(namespace:String,columns:Int)=buildString {
    append("""<worksheet xmlns="$namespace"><sheetViews><sheetView workbookViewId="0" showGridLines="0">""")
    append("""<pane ySplit="1" topLeftCell="A2" activePane="bottomLeft" state="frozen"/>""")
    append("""<selection pane="bottomLeft" activeCell="A2" sqref="A2"/></sheetView></sheetViews><cols>""")
    for(i in 1..columns) {
        val width=when(i) {1->17;2->64;3->24;else->42}
        append("""<col min="$i" max="$i" width="$width" customWidth="1"/>""")
    }
    append("</cols><sheetData>")
}

internal fun reportStyles(namespace:String)="""
<styleSheet xmlns="$namespace">
  <fonts count="2">
    <font><sz val="11"/><color rgb="FF162D40"/><name val="Calibri"/></font>
    <font><b/><sz val="11"/><color rgb="FFFFFFFF"/><name val="Calibri"/></font>
  </fonts>
  <fills count="3">
    <fill><patternFill patternType="none"/></fill>
    <fill><patternFill patternType="gray125"/></fill>
    <fill><patternFill patternType="solid"><fgColor rgb="FF075E58"/><bgColor indexed="64"/></patternFill></fill>
  </fills>
  <borders count="1"><border><left/><right/><top/><bottom/><diagonal/></border></borders>
  <cellStyleXfs count="1"><xf numFmtId="0" fontId="0" fillId="0" borderId="0"/></cellStyleXfs>
  <cellXfs count="4">
    <xf numFmtId="0" fontId="0" fillId="0" borderId="0" xfId="0"/>
    <xf numFmtId="0" fontId="1" fillId="2" borderId="0" xfId="0" applyFont="1" applyFill="1" applyAlignment="1"><alignment vertical="center"/></xf>
    <xf numFmtId="0" fontId="0" fillId="0" borderId="0" xfId="0" applyAlignment="1"><alignment vertical="top" wrapText="1"/></xf>
    <xf numFmtId="4" fontId="0" fillId="0" borderId="0" xfId="0" applyNumberFormat="1" applyAlignment="1"><alignment vertical="top"/></xf>
  </cellXfs>
  <cellStyles count="1"><cellStyle name="Normal" xfId="0" builtinId="0"/></cellStyles>
</styleSheet>
""".trimIndent()
