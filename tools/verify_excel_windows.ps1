# PowerShell 7, Windows, desktop Excel. Inputs must be fresh synthetic monthlyProfit exports.
param([Parameter(Mandatory)][string]$Report, [Parameter(Mandatory)][string]$Full,
      [Parameter(Mandatory)][string]$OutputDirectory, [string]$StageDirectory)
$ErrorActionPreference = 'Stop'
$Report = (Resolve-Path -LiteralPath $Report).Path
$Full = (Resolve-Path -LiteralPath $Full).Path
$destination = Join-Path (Resolve-Path -LiteralPath $OutputDirectory).Path 'monthly-editor.xlsx'
if (Test-Path -LiteralPath $destination) { throw 'Use a new output directory' }
$stage = @()
$examples = @()
if ($StageDirectory) {
    foreach ($i in 0..2) {
        $name = "stage-$i.xlsx"
        if (Test-Path -LiteralPath (Join-Path $OutputDirectory $name)) { throw 'Output already exists' }
        $stage += (Resolve-Path -LiteralPath (Join-Path $StageDirectory $name)).Path
    }
    foreach ($name in @('cards.xlsx','balances.xlsx','materials-march.xlsx','materials-april.xlsx','trial-accounts.xlsx','trial-rolls.xlsx','revenue.xlsx','profit.xlsx','stock.xlsx')) {
        $source = Join-Path $StageDirectory $name
        if (Test-Path -LiteralPath $source) {
            if (Test-Path -LiteralPath (Join-Path $OutputDirectory $name)) { throw 'Output already exists' }
            $examples += (Resolve-Path -LiteralPath $source).Path
        }
    }
}
foreach ($path in (@($Report,$Full) + $stage + $examples)) {
    $zip = [IO.Compression.ZipFile]::OpenRead($path)
    try {
        foreach ($entry in $zip.Entries) {
            if ($entry.FullName -cnotmatch '^(\[Content_Types\]\.xml|_rels/\.rels|xl/(_rels/workbook\.xml\.rels|workbook\.xml|styles\.xml|worksheets/sheet\d+\.xml))$' -or $entry.Length -gt 1MB) {
                throw 'Unexpected part for synthetic test'
            }
            $reader = [IO.StreamReader]::new($entry.Open())
            try {
                if ($reader.ReadToEnd() -match '<!DOCTYPE|TargetMode|<(?:\w+:)?f[\s/>]') {
                    throw 'Unexpected active content'
                }
            } finally { $reader.Dispose() }
        }
    } finally { $zip.Dispose() }
}
function Test-NumericColumn($sheet, [double[]]$expected) {
    if ($sheet.UsedRange.Rows.Count -ne 1+$expected.Length -or !$sheet.AutoFilterMode -or
        !$sheet.Range("A1").Font.Bold) { throw "Unexpected sheet layout $($sheet.Name)" }
    for ($i=0; $i -lt $expected.Length; $i++) {
        $cell = $sheet.Cells.Item(($i+2),3)
        if ($cell.Value2 -isnot [double] -or $cell.Value2 -ne $expected[$i] -or
            $cell.NumberFormat -notin @('#,##0.00',$localFormat) -or $cell.Text -match '#') {
            throw "Unexpected amount or format in $($sheet.Name) row $($i+2)"
        }
    }
}
$excel = New-Object -ComObject Excel.Application
$book = $null
$owned = $false
try {
    if ($excel.Workbooks.Count -or $excel.Visible) { throw 'Expected an isolated Excel instance' }
    $owned = $true
    $excel.Visible = $false
    $excel.DisplayAlerts = $false
    $excel.AutomationSecurity = 3
    $excel.EnableEvents = $false
    $excel.AskToUpdateLinks = $false
    $localFormat = '#' + $excel.International(4) + '##0' + $excel.International(3) + '00'
    $book = $excel.Workbooks.Open($Report,0,$true)
    Test-NumericColumn $book.Worksheets.Item('Прибыль по месяцам') @(2500,2500,2500,-300,-300,-150)
    Test-NumericColumn $book.Worksheets.Item('Сверка налогов ИП') @(150,-150,0)
    $totals = $book.Worksheets.Item('Итоги').UsedRange.Value2
    $found = 0
    for ($row=1; $row -le $totals.GetLength(0); $row++) {
        if ($totals[$row,2] -eq 'Чистая прибыль' -and $totals[$row,3] -eq 2050) { $found++ }
    }
    if ($found -ne 1) { throw 'Net profit mismatch' }
    Write-Output "Excel $($excel.Version) build $($excel.Build), $($book.Worksheets.Count) report sheets verified"
    $book.Close($false)
    $book = $null
    $book = $excel.Workbooks.Open($Full,0,$true)
    if ($book.Worksheets.Count -ne 52 -or $book.Worksheets.Item('Описание').Range("A1").Value2 -ne 'FinStock-16.2') {
        throw 'Unexpected source format'
    }
    $book.SaveAs($destination,51)
    Write-Output '52 exchange sheets saved. Run editorCopy on the paired emulator.'
    for ($i=0; $i -lt $stage.Count; $i++) {
        $book.Close($false)
        $book = $null
        $book = $excel.Workbooks.Open($stage[$i],0,$true)
        Test-NumericColumn $book.Worksheets.Item('Этапы производства') @((63.50-20*$i))
        Test-NumericColumn $book.Worksheets.Item('В том числе потери сырья') @(@(20,13.33,6.67)[$i])
        $book.SaveAs((Join-Path (Split-Path $destination) "stage-$i.xlsx"),51)
        Write-Output "Verified and saved production sample $i"
    }
    foreach ($source in $examples) {
        $book.Close($false)
        $book = $null
        $book = $excel.Workbooks.Open($source,0,$true)
        $name = Split-Path $source -Leaf
        $book.SaveAs((Join-Path (Split-Path $destination) $name),51)
        Write-Output "Saved $name for check_stage_examples.py"
    }
} finally {
    try { if ($book) { $book.Close($false) } }
    finally {
        if ($owned) { $excel.Quit() }
        [void][Runtime.InteropServices.Marshal]::FinalReleaseComObject($excel)
    }
}
