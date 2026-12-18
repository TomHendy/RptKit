# Smoke test: makes a blank report, edits it, adds a table and groups (one by month, then by quarter) and removes one,
# adds parameters and removes one, adds a bar chart, makes it a horizontal line chart and moves it to a group header,
# adds a command and changes its SQL, adds a stored procedure and moves it to another with a new parameter, imports the
# charted report as a subreport and changes its chart's type, adds an empty subreport, reads the edits back, checks a
# formula, runs a session, and checks that an edit RptKit cannot make, or a report Crystal Reports could not open, fails,
# writes nothing and says why.
#   powershell -ExecutionPolicy Bypass -File test\smoke.ps1                      the source checkout's rptkit.cmd
#   powershell -ExecutionPolicy Bypass -File test\smoke.ps1 <unpacked release>   a release's rptkit.cmd
# Works in a temporary folder and prints PASS or what failed.
param([string]$Dir = (Join-Path $PSScriptRoot '..'))
$ErrorActionPreference = 'Stop'
$Dir = (Resolve-Path $Dir).Path
$rptkit = Join-Path $Dir 'rptkit.cmd'
$tmp = Join-Path ([IO.Path]::GetTempPath()) ("rptkit-smoke-" + [Guid]::NewGuid())
New-Item -ItemType Directory -Path $tmp | Out-Null

# Runs rptkit.cmd; returns its exit code, and what it printed on stdout and stderr in $script:out and $script:err.
function Invoke-Rptkit([string[]]$arguments, [string]$stdin = $null) {
	$errFile = Join-Path $tmp 'stderr.txt'
	# Windows PowerShell turns a native command's stderr lines into errors, which 'Stop' would make fatal.
	$ErrorActionPreference = 'Continue'
	# Before PowerShell 7.3, embedded double quotes reach the native command unescaped and are stripped.
	if ($PSVersionTable.PSVersion -lt [version]'7.3') { $arguments = @($arguments | ForEach-Object { $_ -replace '"', '\"' }) }
	if ($stdin) { $o = $stdin | & $rptkit @arguments 2> $errFile } else { $o = & $rptkit @arguments 2> $errFile }
	$code = $LASTEXITCODE
	$ErrorActionPreference = 'Stop'
	$script:out = ($o -join "`n")
	$script:err = if (Test-Path $errFile) { (Get-Content $errFile) -join "`n" } else { '' }
	return $code
}

# Runs rptkit.cmd and returns its stdout; a non-zero exit fails the step.
function Run([string]$step, [string[]]$arguments) {
	if ((Invoke-Rptkit $arguments) -ne 0) {
		Write-Host $script:out
		Write-Host $script:err
		throw "FAIL: $step"
	}
	return $script:out
}

try {
	Write-Host (Run 'version' @('version'))
	Run 'new' @('new', "$tmp\blank.rpt") | Out-Null
	Run 'edit' @('edit', "$tmp\blank.rpt", (Join-Path $PSScriptRoot 'smoke.json'), "$tmp\edited.rpt") | Out-Null
	if ((Run 'inspect' @('inspect', "$tmp\edited.rpt", 'object:Title', '5')) -notmatch '"RptKit smoke test"') { throw 'FAIL: the title was not read back' }
	if ((Run 'inspect' @('inspect', "$tmp\edited.rpt", 'object:Greeting')) -notmatch '"EnableSuppress": "PageNumber > 1"') { throw 'FAIL: the condition formula was not read back' }
	if ((Run 'inspect' @('inspect', "$tmp\edited.rpt", 'object:PageNo', '5')) -notmatch '"DataSource": "PageNumber"') { throw 'FAIL: the special field was not read back' }
	if ((Run 'inspect' @('inspect', "$tmp\edited.rpt", 'object:Printed', '5')) -notmatch '"DataSource": "\{@greeting\}"') { throw 'FAIL: the field inside the text was not read back' }
	if ((Run 'inspect' @('inspect', "$tmp\edited.rpt", 'object:Shown', '1')) -notmatch '"DataSource": "\{@greeting\}"') { throw 'FAIL: the field object does not show its new field' }
	if ((Run 'inspect' @('inspect', "$tmp\edited.rpt", 'printoptions', '1')) -notmatch '"Landscape"') { throw 'FAIL: the orientation was not read back' }
	if ((Run 'inspect' @('inspect', "$tmp\edited.rpt", 'summaryinfo', '1')) -notmatch '"Smoke test"') { throw 'FAIL: the summary information was not read back' }
	if ((Run 'checkformula' @('checkformula', '"a" & "b"')) -notmatch '"ok": *true') { throw 'FAIL: checkformula' }

	# A table, a group on each of two of its fields (the second added before the first), and one of them removed.
	Run 'edit: groups' @('edit', "$tmp\edited.rpt", (Join-Path $PSScriptRoot 'groups.json'), "$tmp\grouped.rpt") | Out-Null
	if ((Run 'inspect' @('inspect', "$tmp\grouped.rpt", 'group:1', '2')) -notmatch '"FormulaForm": "\{Orders.Country\}"') { throw 'FAIL: the group added first was not read back' }
	if ((Run 'inspect' @('inspect', "$tmp\grouped.rpt", 'group:3', '2')) -notmatch '"DateCondition": "Quarterly"') { throw "FAIL: the date group's condition was not read back" }
	$city = Run 'inspect' @('inspect', "$tmp\grouped.rpt", 'group:2', '2')
	if ($city -notmatch '"FormulaForm": "\{Orders.City\}"' -or $city -notmatch '"DescendingOrder"') { throw 'FAIL: the group added last was not read back' }
	if ((Run 'inspect' @('inspect', "$tmp\grouped.rpt", 'area:CityHeader', '1')) -notmatch '"GroupHeader"') { throw "FAIL: the group's header was not read back" }
	$ungroup = Join-Path $tmp 'ungroup.json'
	Set-Content -Path $ungroup -Value '[{"remove": "group:1"}]' -Encoding ASCII
	Run 'edit: remove group' @('edit', "$tmp\grouped.rpt", $ungroup, "$tmp\ungrouped.rpt") | Out-Null
	if ((Run 'inspect' @('inspect', "$tmp\ungrouped.rpt", 'group:1', '2')) -notmatch '"FormulaForm": "\{Orders.City\}"') { throw 'FAIL: the group left was not read back' }

	# Two parameters, one used by the record selection and the other removed.
	Run 'edit: parameters' @('edit', "$tmp\grouped.rpt", (Join-Path $PSScriptRoot 'parameters.json'), "$tmp\prompted.rpt") | Out-Null
	if ((Run 'inspect' @('inspect', "$tmp\prompted.rpt", 'parameter:Region', '1')) -notmatch '"Description": "Which country\?"') { throw 'FAIL: the parameter added was not read back' }
	if ((Run 'inspect' @('inspect', "$tmp\prompted.rpt")) -match '"Since"') { throw 'FAIL: the parameter removed is still there' }

	# A bar chart made a horizontal line chart, and moved to a group header.
	Run 'edit: charts' @('edit', "$tmp\grouped.rpt", (Join-Path $PSScriptRoot 'charts.json'), "$tmp\charted.rpt") | Out-Null
	$style = Run 'inspect' @('inspect', "$tmp\charted.rpt", 'object:Sales', '2')
	if ($style -notmatch '"Type": "Line"' -or $style -notmatch '"IsVertical": false') { throw "FAIL: the chart's new type was not read back" }
	if ($style -notmatch '"SectionName": "CountryHeaderSection1"') { throw "FAIL: the chart's new section was not read back" }

	# A command, and its SQL changed.
	Run 'edit: commands' @('edit', "$tmp\grouped.rpt", (Join-Path $PSScriptRoot 'commands.json'), "$tmp\command.rpt") | Out-Null
	$command = Run 'inspect' @('inspect', "$tmp\command.rpt", 'table:Recent', '1')
	if ($command -notmatch [regex]::Escape('"CommandText": "SELECT Country, MAX(OrderDate) AS OrderDate FROM Orders GROUP BY Country"')) { throw "FAIL: the command's new SQL was not read back" }

	# A stored procedure, moved to another that takes a new parameter.
	Run 'edit: procedures' @('edit', "$tmp\grouped.rpt", (Join-Path $PSScriptRoot 'procedures.json'), "$tmp\procedure.rpt") | Out-Null
	if ((Run 'inspect' @('inspect', "$tmp\procedure.rpt", 'table:Sales', '2')) -notmatch [regex]::Escape('"(ParameterField @Since)"')) { throw "FAIL: the procedure's new parameter was not read back" }
	if ((Run 'inspect' @('inspect', "$tmp\procedure.rpt", 'parameter:@Since', '1')) -notmatch '"ParameterType": "StoredProcedureParameter"') { throw "FAIL: the procedure's report parameter was not read back" }

	# The charted report imported as a subreport, its chart made an area chart, and an empty subreport.
	$subreports = Join-Path $tmp 'subreports.json'
	$charted = "$tmp\charted.rpt".Replace('\', '/')
	Set-Content -Path $subreports -Encoding ASCII -Value ('[{"add": "object:Charted", "kind": "subreport", "file": "' + $charted + '", "section": "ReportFooterSection1"},' +
		' {"set": "subreport:Charted/object:Sales", "values": {"ChartStyle.Type": "Area"}},' +
		' {"add": "object:Notes", "kind": "subreport", "section": "ReportHeaderSection1"}]')
	Run 'edit: subreports' @('edit', "$tmp\grouped.rpt", $subreports, "$tmp\imported.rpt") | Out-Null
	$outline = Run 'inspect' @('inspect', "$tmp\imported.rpt")
	if ($outline -notmatch '"Scope": "subreport:Charted"' -or $outline -notmatch '"Scope": "subreport:Notes"') { throw 'FAIL: the new subreports were not read back' }
	if ((Run 'inspect' @('inspect', "$tmp\imported.rpt", 'subreport:Charted/object:Sales', '2')) -notmatch '"Type": "Area"') { throw "FAIL: the imported subreport's chart's new type was not read back" }
	if ((Run 'inspect' @('inspect', "$tmp\imported.rpt", 'subreport:Charted', '1')) -match '"PageHeader') { throw 'FAIL: the imported subreport still has a page header' }

	# An edit RptKit cannot make: exit 1, nothing written, and the error says to use the designer.
	$parameter = Join-Path $tmp 'parameter.json'
	Set-Content -Path $parameter -Value '[{"set": "parameter:Region", "values": {"IsShownOnPanel": true}}]' -Encoding ASCII
	$code = Invoke-Rptkit @('edit', "$tmp\prompted.rpt", $parameter, "$tmp\parameter.rpt")
	if ($code -ne 1) { throw "FAIL: an edit RptKit cannot make gave exit $code, not 1" }
	if (Test-Path "$tmp\parameter.rpt") { throw 'FAIL: an edit RptKit cannot make wrote a file' }
	if (($script:out + $script:err) -notmatch 'use the Crystal Reports designer') { throw 'FAIL: an edit RptKit cannot make does not say to use the designer' }

	# A text that shows a formula that does not compile: Crystal Reports could not open the report, so nothing is written.
	$broken = Join-Path $tmp 'broken.json'
	Set-Content -Path $broken -Value '[{"set": "formula:greeting", "values": {"Text": "{Missing.Field}"}}]' -Encoding ASCII
	$code = Invoke-Rptkit @('edit', "$tmp\edited.rpt", $broken, "$tmp\broken.rpt")
	if ($code -ne 1 -or (Test-Path "$tmp\broken.rpt")) { throw 'FAIL: a text that shows a formula that does not compile was saved' }
	if (($script:out + $script:err) -notmatch 'text Printed shows formula greeting') { throw 'FAIL: the save does not name the text and formula' }

	# A session: open, inspect, edit, a failed edit, save, close.
	$edited = "$tmp\edited.rpt" -replace '\\', '\\'
	$session = "$tmp\session.rpt" -replace '\\', '\\'
	$requests = @(
		"{""id"": 1, ""open"": ""$edited""}",
		'{"id": 2, "inspect": "formula:greeting", "depth": 1}',
		'{"id": 3, "edit": [{"set": "formula:greeting", "values": {"Text": "\"Hi\""}}]}',
		'{"id": 4, "edit": [{"set": "object:Nope", "values": {"Left": 1}}]}',
		"{""id"": 5, ""save"": ""$session""}",
		'{"id": 6, "close": true}') -join "`n"
	if ((Invoke-Rptkit @('serve') $requests) -ne 0) { Write-Host $script:err; throw 'FAIL: serve' }
	$answers = $script:out -split "`n"
	if ($answers.Count -ne 6) { throw "FAIL: serve gave $($answers.Count) answers, not 6" }
	if ($answers[2] -notmatch '"id":3,"ok":true') { throw 'FAIL: serve: edit' }
	if ($answers[3] -notmatch '"id":4,"ok":false') { throw 'FAIL: serve: a failed edit' }
	if ($answers[4] -notmatch '"id":5,"written":true') { throw 'FAIL: serve: save' }
	if ((Run 'inspect' @('inspect', "$tmp\session.rpt", 'formula:greeting')) -notmatch '"Text": "\\"Hi\\""') { throw "FAIL: the session's edit was not saved" }
	Write-Host 'PASS'
} finally {
	Remove-Item -Recurse -Force $tmp -ErrorAction SilentlyContinue
}
