#!/usr/bin/env bash
# Smoke test: makes a blank report, edits it, adds a table and groups (one by month, then by quarter) and removes one,
# adds parameters and removes one, adds a bar chart, makes it a horizontal line chart and moves it to a group header,
# adds a command and changes its SQL, adds a stored procedure and moves it to another with a new parameter, imports the
# charted report as a subreport and changes its chart's type, adds an empty subreport, reads the edits back, checks a
# formula, runs a session, and checks that an edit RptKit cannot make, or a report Crystal Reports could not open, fails,
# writes nothing and says why.
#   test/smoke.sh                     the source checkout's ./rptkit
#   test/smoke.sh <unpacked release>  a release's rptkit
# Works in a temporary folder and prints PASS or what failed.
set -euo pipefail
here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
dir="$(cd "${1:-$here/..}" && pwd)"
rptkit="$dir/rptkit"
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
fail() { echo "FAIL: $*" >&2; exit 1; }

"$rptkit" version || fail "version"
"$rptkit" new "$tmp/blank.rpt" || fail "new"
"$rptkit" edit "$tmp/blank.rpt" "$here/smoke.json" "$tmp/edited.rpt" > "$tmp/edit.txt" 2>&1 || { cat "$tmp/edit.txt" >&2; fail "edit"; }
"$rptkit" inspect "$tmp/edited.rpt" object:Title 5 | grep -q '"RptKit smoke test"' || fail "the title was not read back"
"$rptkit" inspect "$tmp/edited.rpt" object:Greeting | grep -q '"EnableSuppress": "PageNumber > 1"' || fail "the condition formula was not read back"
"$rptkit" inspect "$tmp/edited.rpt" object:PageNo 5 | grep -q '"DataSource": "PageNumber"' || fail "the special field was not read back"
"$rptkit" inspect "$tmp/edited.rpt" object:Printed 5 | grep -q '"DataSource": "{@greeting}"' || fail "the field inside the text was not read back"
"$rptkit" inspect "$tmp/edited.rpt" object:Shown 1 | grep -q '"DataSource": "{@greeting}"' || fail "the field object does not show its new field"
"$rptkit" inspect "$tmp/edited.rpt" printoptions 1 | grep -q '"Landscape"' || fail "the orientation was not read back"
"$rptkit" inspect "$tmp/edited.rpt" summaryinfo 1 | grep -q '"Smoke test"' || fail "the summary information was not read back"
"$rptkit" checkformula '"a" & "b"' | grep -q '"ok": *true' || fail "checkformula"

# A table, a group on each of two of its fields (the second added before the first), and one of them removed.
"$rptkit" edit "$tmp/edited.rpt" "$here/groups.json" "$tmp/grouped.rpt" > "$tmp/groups.txt" 2>&1 || { cat "$tmp/groups.txt" >&2; fail "edit: groups"; }
"$rptkit" inspect "$tmp/grouped.rpt" group:1 2 | grep -q '"FormulaForm": "{Orders.Country}"' || fail "the group added first was not read back"
"$rptkit" inspect "$tmp/grouped.rpt" group:3 2 | grep -q '"DateCondition": "Quarterly"' || fail "the date group's condition was not read back"
"$rptkit" inspect "$tmp/grouped.rpt" group:2 2 > "$tmp/city.txt" || fail "inspect group:2"
grep -q '"FormulaForm": "{Orders.City}"' "$tmp/city.txt" && grep -q '"DescendingOrder"' "$tmp/city.txt" || fail "the group added last was not read back"
"$rptkit" inspect "$tmp/grouped.rpt" area:CityHeader 1 | grep -q '"GroupHeader"' || fail "the group's header was not read back"
echo '[{"remove": "group:1"}]' > "$tmp/ungroup.json"
"$rptkit" edit "$tmp/grouped.rpt" "$tmp/ungroup.json" "$tmp/ungrouped.rpt" > "$tmp/ungroup.txt" 2>&1 || { cat "$tmp/ungroup.txt" >&2; fail "edit: remove group"; }
"$rptkit" inspect "$tmp/ungrouped.rpt" group:1 2 | grep -q '"FormulaForm": "{Orders.City}"' || fail "the group left was not read back"

# Two parameters, one used by the record selection and the other removed.
"$rptkit" edit "$tmp/grouped.rpt" "$here/parameters.json" "$tmp/prompted.rpt" > "$tmp/parameters.txt" 2>&1 || { cat "$tmp/parameters.txt" >&2; fail "edit: parameters"; }
"$rptkit" inspect "$tmp/prompted.rpt" parameter:Region 1 | grep -q '"Description": "Which country?"' || fail "the parameter added was not read back"
! "$rptkit" inspect "$tmp/prompted.rpt" | grep -q '"Since"' || fail "the parameter removed is still there"

# A bar chart made a horizontal line chart, and moved to a group header.
"$rptkit" edit "$tmp/grouped.rpt" "$here/charts.json" "$tmp/charted.rpt" > "$tmp/charts.txt" 2>&1 || { cat "$tmp/charts.txt" >&2; fail "edit: charts"; }
"$rptkit" inspect "$tmp/charted.rpt" object:Sales 2 > "$tmp/chart.txt"
grep -q '"Type": "Line"' "$tmp/chart.txt" && grep -q '"IsVertical": false' "$tmp/chart.txt" || fail "the chart's new type was not read back"
grep -q '"SectionName": "CountryHeaderSection1"' "$tmp/chart.txt" || fail "the chart's new section was not read back"

# A command, and its SQL changed.
"$rptkit" edit "$tmp/grouped.rpt" "$here/commands.json" "$tmp/command.rpt" > "$tmp/commands.txt" 2>&1 || { cat "$tmp/commands.txt" >&2; fail "edit: commands"; }
"$rptkit" inspect "$tmp/command.rpt" table:Recent 1 | grep -q '"CommandText": "SELECT Country, MAX(OrderDate) AS OrderDate FROM Orders GROUP BY Country"' || fail "the command's new SQL was not read back"

# A stored procedure, moved to another that takes a new parameter.
"$rptkit" edit "$tmp/grouped.rpt" "$here/procedures.json" "$tmp/procedure.rpt" > "$tmp/procedures.txt" 2>&1 || { cat "$tmp/procedures.txt" >&2; fail "edit: procedures"; }
"$rptkit" inspect "$tmp/procedure.rpt" table:Sales 2 | grep -q '"(ParameterField @Since)"' || fail "the procedure's new parameter was not read back"
"$rptkit" inspect "$tmp/procedure.rpt" parameter:@Since 1 | grep -q '"ParameterType": "StoredProcedureParameter"' || fail "the procedure's report parameter was not read back"

# The charted report imported as a subreport, its chart made an area chart, and an empty subreport.
printf '%s\n' "[{\"add\": \"object:Charted\", \"kind\": \"subreport\", \"file\": \"$tmp/charted.rpt\", \"section\": \"ReportFooterSection1\"}," \
	'{"set": "subreport:Charted/object:Sales", "values": {"ChartStyle.Type": "Area"}},' \
	'{"add": "object:Notes", "kind": "subreport", "section": "ReportHeaderSection1"}]' > "$tmp/subreports.json"
"$rptkit" edit "$tmp/grouped.rpt" "$tmp/subreports.json" "$tmp/imported.rpt" > "$tmp/subreports.txt" 2>&1 || { cat "$tmp/subreports.txt" >&2; fail "edit: subreports"; }
"$rptkit" inspect "$tmp/imported.rpt" > "$tmp/outline.txt" || fail "inspect the new subreports"
grep -q '"Scope": "subreport:Charted"' "$tmp/outline.txt" && grep -q '"Scope": "subreport:Notes"' "$tmp/outline.txt" || fail "the new subreports were not read back"
"$rptkit" inspect "$tmp/imported.rpt" subreport:Charted/object:Sales 2 | grep -q '"Type": "Area"' || fail "the imported subreport's chart's new type was not read back"
! "$rptkit" inspect "$tmp/imported.rpt" subreport:Charted 1 | grep -q '"PageHeader' || fail "the imported subreport still has a page header"

# An edit RptKit cannot make: exit 1, nothing written, and the error says to use the designer.
echo '[{"set": "parameter:Region", "values": {"IsShownOnPanel": true}}]' > "$tmp/parameter.json"
rc=0
"$rptkit" edit "$tmp/prompted.rpt" "$tmp/parameter.json" "$tmp/parameter.rpt" > "$tmp/parameter.txt" 2>&1 || rc=$?
[ "$rc" -eq 1 ] || fail "an edit RptKit cannot make gave exit $rc, not 1"
[ ! -e "$tmp/parameter.rpt" ] || fail "an edit RptKit cannot make wrote a file"
grep -q 'use the Crystal Reports designer' "$tmp/parameter.txt" || fail "an edit RptKit cannot make does not say to use the designer: $(cat "$tmp/parameter.txt")"

# A text that shows a formula that does not compile: Crystal Reports could not open the report, so nothing is written.
echo '[{"set": "formula:greeting", "values": {"Text": "{Missing.Field}"}}]' > "$tmp/broken.json"
rc=0
"$rptkit" edit "$tmp/edited.rpt" "$tmp/broken.json" "$tmp/broken.rpt" > "$tmp/broken.txt" 2>&1 || rc=$?
[ "$rc" -eq 1 ] && [ ! -e "$tmp/broken.rpt" ] || fail "a text that shows a formula that does not compile was saved"
grep -q 'text Printed shows formula greeting' "$tmp/broken.txt" || fail "the save does not name the text and formula: $(cat "$tmp/broken.txt")"

# A session: open, inspect, edit, a failed edit, save, close.
printf '%s\n' "{\"id\": 1, \"open\": \"$tmp/edited.rpt\"}" '{"id": 2, "inspect": "formula:greeting", "depth": 1}' \
	'{"id": 3, "edit": [{"set": "formula:greeting", "values": {"Text": "\"Hi\""}}]}' '{"id": 4, "edit": [{"set": "object:Nope", "values": {"Left": 1}}]}' \
	"{\"id\": 5, \"save\": \"$tmp/session.rpt\"}" '{"id": 6, "close": true}' | "$rptkit" serve > "$tmp/serve.txt" || fail "serve"
[ "$(wc -l < "$tmp/serve.txt")" -eq 6 ] || fail "serve gave $(wc -l < "$tmp/serve.txt") answers, not 6"
grep -q '"id":2,.*RptKit' "$tmp/serve.txt" || fail "serve: inspect"
grep -q '"id":3,"ok":true' "$tmp/serve.txt" || fail "serve: edit"
grep -q '"id":4,"ok":false' "$tmp/serve.txt" || fail "serve: a failed edit"
grep -q '"id":5,"written":true' "$tmp/serve.txt" || fail "serve: save"
"$rptkit" inspect "$tmp/session.rpt" formula:greeting | grep -q '"Text": "\\"Hi\\""' || fail "the session's edit was not saved"
echo PASS
