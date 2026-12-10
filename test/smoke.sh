#!/usr/bin/env bash
# Smoke test: makes a blank report, edits it, reads the edits back, checks a formula, runs a session, and checks that an
# edit RptKit cannot make, or a report Crystal Reports could not open, fails, writes nothing and says why.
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

# An edit RptKit cannot make: exit 1, nothing written, and the error says to use the designer.
echo '[{"add": "group", "values": {"ConditionField": "{@greeting}"}}]' > "$tmp/group.json"
rc=0
"$rptkit" edit "$tmp/edited.rpt" "$tmp/group.json" "$tmp/grouped.rpt" > "$tmp/group.txt" 2>&1 || rc=$?
[ "$rc" -eq 1 ] || fail "an edit RptKit cannot make gave exit $rc, not 1"
[ ! -e "$tmp/grouped.rpt" ] || fail "an edit RptKit cannot make wrote a file"
grep -q 'use the Crystal Reports designer' "$tmp/group.txt" || fail "an edit RptKit cannot make does not say to use the designer: $(cat "$tmp/group.txt")"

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
