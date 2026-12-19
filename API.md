# RptKit API reference

RptKit reads and edits Crystal Reports `.rpt` files. Every part of a report is named by a **target** such as `object:Text1` or `formula:total`. Its settings are named by **property paths** such as `FontColor.Font.Size`. Edits are JSON. This file covers all of it. It is written so a program or an LLM can work from it alone.

RptKit is one Java program with no other parts: no Crystal Reports runtime, no jars, no network. It reads and writes the file itself. It never connects to a database and never draws a report: a change is checked by reading it back with `inspect`, and seen in the Crystal Reports designer or on the report server. What it cannot do is listed under [Limits](#limits); such an edit is an error that ends `(use the Crystal Reports designer)`, and nothing is written.

Contents: [Conventions](#conventions) · [Commands](#commands) · [Targets](#targets) · [Property paths and values](#property-paths-and-values) · [set](#set) · [add](#add) · [remove](#remove) · [Condition formulas](#condition-formulas) · [Parameters](#parameters) · [Text objects](#text-objects) · [Running totals](#running-totals) · [Renaming](#renaming) · [Group sort and Top N](#group-sort-and-top-n) · [Date groups](#date-groups) · [Specified order and hierarchical groups](#specified-order-and-hierarchical-groups) · [Alerts](#alerts) · [Cross-tabs](#cross-tabs) · [Pictures and subreports](#pictures-and-subreports) · [Charts](#charts) · [Chart templates](#chart-templates) · [Tables and connections](#tables-and-connections) · [SQL Expressions](#sql-expressions) · [Fonts](#fonts) · [Sessions (serve)](#sessions-serve) · [Saving](#saving) · [Saved data](#saved-data) · [Checking formulas](#checking-formulas) · [Limits](#limits) · [Recipes](#recipes) · [Edit details](#edit-details) · [Looking inside the file](#looking-inside-the-file) · [Working method for agents](#working-method-for-agents)

## Conventions

- **Positions and sizes** are in twips: 1440 to the inch, 567 to the centimetre. An object's `Left` and `Top` are measured from the top left of its section.
- **Colours** are `"#RRGGBB"`.
- **Enumerations** are given by name, as `inspect` shows them (`"DescendingOrder"`, `"Landscape"`, `"NoLine"`). Case is ignored. The number is accepted too. A wrong name is an error that lists the valid ones.
- **Fields** are given in their formula form: `"{Table.Field}"`, `"{@Formula}"`, `"{?Parameter}"`, `"{#RunningTotal}"`. A summary is `"Sum ({Orders.Amount}, {Customer.Country})"`, as the outline lists it. A special field is its bare name, without braces: `PageNumber`, `PageNofM`, `TotalPageCount`, `PrintDate`, `PrintTime`, `DataDate`, `DataTime`, `ModificationDate`, `ModificationTime`, `RecordNumber`, `GroupNumber`, `ReportTitle`, `ReportComments`, `FileAuthor`, `FileCreationDate`, `RecordSelection`, `GroupSelection`.
- **Dates** are `"yyyy-MM-dd"`, or `"yyyy-MM-ddTHH:mm:ss"` with a time of day.
- **Groups** are given by number, from 1, in the order the report groups.
- **Names** of formulas, parameters, running totals, tables, alerts, custom functions and fonts are matched case-insensitively. Object, section and area names must match exactly.
- **Subreports**: put `subreport:<Name>/` in front of a target to reach a subreport's part, as in `subreport:Usage/chart:Graph1`.

## Commands

```
rptkit inspect <report.rpt> [<target> [<depth>]]   the report, or one part of it, as JSON
rptkit edit <report.rpt> <edits.json|-> <out.rpt>   make a list of edits and save
rptkit serve                                       a session: JSON requests on stdin, one per line
rptkit new <out.rpt>                               save a new, blank report
rptkit checkformula <text|@file|-> [symbols.json]   check a formula before an edit sets it
rptkit checkformulas <report.rpt>... [--all]        check every formula of a report
rptkit version
rptkit help
```

On Windows the command is `rptkit.cmd`. Commands that look inside the file itself (`inspect-all`, `check`, `saveddata`, `streams`, `records`, `info`, `dump`, `decrypt`, `roundtrip`, `get`, `put`) are described under [Looking inside the file](#looking-inside-the-file).

A command starts in well under a second. For many steps on one report, `serve` keeps it open between requests.

Exit codes:

| Code | Meaning |
|---|---|
| 0 | Done, no warnings. |
| 3 | Done, with warnings (`edit` only). |
| 1 | Errors. For `edit`, nothing was written. |
| 2 | Wrong command or arguments. |

Set `RPT_DEBUG=1` to get Java stack traces for errors.

### inspect

With no target, `inspect` prints the report's **outline**:

```json
{
  "Report": "inv.rpt",
  "Subreports": ["Usage"],
  "Scopes": [
    {
      "Scope": "(main report)",
      "Areas": [
        {"Area": "ReportHeaderArea1", "Sections": [
          {"Section": "ReportHeaderSection1", "Height": 2445, "Objects": ["Text1 (Text)", "Box1 (Box)", "invAmount1 (Field)"]}
        ]}
      ],
      "Formulas": ["clientName", "invAmount"],
      "Parameters": ["clientID", "invDate"],
      "RunningTotals": [],
      "Groups": ["{@region} AscendingOrder"],
      "Sorts": ["{Electric_Invoicing.MeterDate} DescendingOrder"],
      "Summaries": ["Sum ({ORDERS.ORDER_AMOUNT}, {CUSTOMER.CUSTOMER_NAME})"],
      "Tables": ["Electric_Customers = HorizontalDemo.dbo.Electric_Customers"],
      "Links": ["Electric_Customers.CustomerID = Electric_Invoicing.CustomerID (LeftOuter)"],
      "Alerts": ["Overdue"],
      "Selection record": "{Electric_Customers.CustomerID} = {?clientID}"
    },
    {"Scope": "subreport:Usage", "Areas": []}
  ],
  "CustomFunctions": [],
  "Fonts": ["Verdana", "Wingdings"]
}
```

- `Groups`, `Sorts`, `Summaries` and `Links` are in order, so the first is `group:1`, `sort:1`, `summary:1` or `link:1`.
- Each group is shown with how its groups are sorted: a direction, `SpecifiedOrder`, or `TopNOrder by Sum (...)` and the like (see [Group sort and Top N](#group-sort-and-top-n)). A hierarchical group adds `, hierarchical by {Table.ParentID}` (see [Specified order and hierarchical groups](#specified-order-and-hierarchical-groups)).
- `Links` are the joins between tables. `Alerts` is there only when the report has some.
- Each object is listed as `Name (Kind)`. The kinds are Text, Field, FieldHeading, Box, Line, Picture, Chart, CrossTab, Subreport, BlobField and others.
- `subreport:<Name>` as the target outlines just that subreport.
- A map or OLAP grid is not read: the outline leaves it out, with a `note:` line on standard error naming it.

With a target, `inspect` prints that part's properties as JSON. Each key is a property name. Joined with dots, the keys give the path that [set](#set) uses. `depth` (3 by default) is how many levels of nested objects are expanded. Deeper levels show as a summary such as `"(SectionFormat)"`. Ask with a larger depth to see inside them.

```sh
rptkit inspect r.rpt object:Text1          # its Format, Border, FontColor, Left, Top, Width, Height, Text, ...
rptkit inspect r.rpt object:Text1 5        # down to each paragraph's elements
rptkit inspect r.rpt section:DetailSection1 2
rptkit inspect r.rpt subreport:Usage/chart:Graph1
rptkit inspect r.rpt subreport:Usage/template:Graph1   # the chart template, as XML text
rptkit inspect r.rpt font:                 # every face of the font table
```

`inspect` shows some properties that cannot be set, such as `Kind`, `FormulaForm` and `SectionCode`. A `set` on one is an error that names what can be set.

A few targets are read only in part: some parameter values, some connection details of a table, the values a chart's engine works out from the data (axis number formats), a BLOB field object, a cross-tab's cells, and a section that holds a chart or BLOB field. Their answer comes with a `note:` line on standard error.

### edit

`edit` reads a JSON file of edits, or standard input when given `-`. It makes the edits in order and saves the result to `out.rpt`, which may be the input file. The JSON is a list of edits, `{"edits": [...]}`, or a single edit.

```json
[
  {"set": "object:Text1", "values": {"Left": 500, "FontColor.Font.Size": 10}},
  {"add": "formula:total", "values": {"Text": "{Orders.Amount} * 1.06"}},
  {"remove": "object:Text22"}
]
```

It prints one line per change, then `warning:` lines, then `error:` lines, then a summary:

```
object Text1: set Left, FontColor.Font.Size
formula total: added
object Text22: removed
3 change(s), 0 warning(s), 0 error(s): out.rpt
```

An error looks like `error: edit 2: object Nope: no object Nope`. It gives the edit's number, the target and the reason. **If there is any error, nothing is written** (`... : nothing written`). Fix the edit and run the whole list again.

Some changes are reported again at the save, with their before and after values: `font Verdana: family 0 pitch 0 -> family 32 pitch 0`, chart changes, and table changes.

A warning means the change was made but something deserves a look:
- a formula, condition formula or alert formula that does not compile is kept, as the designer keeps one, with `the formula has an error: ...`;
- a removal that took other parts with it says which: `formula total: removing it also removed object total1, summary Sum ({@total})`;
- a removal that left formulas broken names them: `table Orders: formula tax no longer compiles: ...`.

If the edited report cannot be saved, nothing is written and the last error is `save: ...`, saying why. One such error is a text object that shows a formula that does not compile: Crystal Reports cannot open that report (a field object that shows the formula, or a formula that uses it, opens), so the save refuses it: `save: text Text6 shows formula total, which does not compile (...)`. A formula that did not compile when the report was opened is left as it is.

An edit RptKit cannot make (see [Limits](#limits)) is an error that names it and ends `(use the Crystal Reports designer)`; nothing is written. Make the other edits without it, and tell the user which change needs the designer.

### serve

`serve` keeps the report open between requests, so a series of edits skips the start-up of a command each time. See [Sessions](#sessions-serve).

### new

`new` saves a new, blank report. It has five areas with one section each, `ReportHeaderSection1`, `PageHeaderSection1`, `DetailSection1`, `ReportFooterSection1` and `PageFooterSection1`, and no tables. It never overwrites a file. Build on it with `edit`: formulas, parameters, text, lines and boxes need no database. To report on data, add its tables with their connection and fields (see [Adding a table](#adding-a-table)) and group on them (see [add](#add)), or start from an existing report that already has them. Parameters are added with `add parameter` (see [Parameters](#parameters)).

### version

`version` prints the release's version, or `dev` when RptKit runs from a source checkout.

## Targets

A target is `[subreport:<Name>/]<kind>[:<name>]`.

| Kind | Name | inspect | set | add | remove |
|---|---|---|---|---|---|
| `object` | the object's name | ✓ | ✓ | ✓ | ✓ |
| `section` | the section's name | ✓ | `Height`, `Name`, `Index`, `Format.*` | ✓ | ✓ |
| `area` | the area's name | ✓ | `Name`, `Format.*` | | |
| `formula` | its name, without `@` | ✓ | ✓ | ✓ | ✓ |
| `parameter` | its name, without `?` | ✓ | ✓ (see [Parameters](#parameters)) | ✓ | ✓ |
| `runningtotal` | its name, without `#` | ✓ | ✓ | ✓ | ✓ |
| `groupsort` | the group's number, from 1 | ✓ | ✓ (see [Group sort and Top N](#group-sort-and-top-n)) | | |
| `alert` | its name | ✓ | ✓ | ✓ | ✓ |
| `link` | its number, from 1 (joins between tables) | ✓ | ✓ | ✓ | ✓ |
| `subreportlink` | `<subreport>/<number>`, from 1 (main report only; see [Subreport links](#subreport-links)) | ✓ | ✓ | ✓ | ✓ |
| `group` | its number, from 1 | ✓ | `ConditionField`, `Sort.Direction`, named groups, hierarchy (see [Specified order and hierarchical groups](#specified-order-and-hierarchical-groups)) | ✓ (see [add](#add)) | ✓ (see [remove](#remove)) |
| `sort` | its number, from 1 (record sorts); `add` takes the place the new one goes, or none for last | ✓ | `Direction` | ✓ | ✓ |
| `summary` | its number, from 1 | ✓ | ✓ | ✓ | ✓ |
| `selection` | `record` or `group` (`saveddata` can be read and set, but see [Saved data](#saved-data)) | ✓ (`Text`) | `Text` | | |
| `table` | its alias; `*` is every table | ✓ | ✓ (see [Tables](#tables-and-connections)) | ✓ | ✓ |
| `sqlexpression` | its name, without `%` | ✓ | `Text`, `Type`, `Length`, `Name` (see [SQL Expressions](#sql-expressions)) | ✓ | ✓ |
| `customfunction` | its name (main report only) | ✓ | ✓ | ✓ | ✓ |
| `options` | none (main report only) | ✓ | ✓ | | |
| `summaryinfo` | none (main report only) | ✓ | ✓ | | |
| `printoptions` | none (main report only) | ✓ | ✓ | | |
| `chart` | the chart object's name | ✓ | titles and template records (see [Charts](#charts)) | | |
| `template` | the chart object's name | ✓ (XML text) | through `chart` | | |
| `designer` | the chart object's name | ✓ | ✓ (see [Charts](#charts)) | | |
| `font` | the face's name; `font:` lists all | ✓ | `Family`, `Pitch` | | |

`–`: not possible in RptKit; use the Crystal Reports designer (see [Limits](#limits)).

A chart is also an `object`, so `object:Graph1` moves or resizes it, and `chart:Graph1` changes how it looks.

An object inside a cross-tab (a cell, a row or column label) is `object:<cross-tab>/<object>` (see [Cross-tabs](#cross-tabs)).

## Property paths and values

A path is property names joined by dots, as `inspect` shows them: `Left`, `Format.EnableSuppress`, `FontColor.Font.Size`, `Border.BottomLineStyle`, `PageMargins.Left`.

- `Name[n]` is item `n` of a list, from 0: `Paragraphs[0].ParagraphElements[0].Text`.
- `Name[key]` is an entry of a property bag: `ConnectionInfo.Attributes[Server Name]`. Keys may contain spaces and dots.
- `ConditionFormulas[name]` is the formula behind one of the designer's x+2 buttons: `Format.ConditionFormulas[EnableSuppress]` (see [Condition formulas](#condition-formulas)).

A value is JSON:

| Property type | Give |
|---|---|
| number | a JSON number. A numeric string works too. |
| true/false | `true` or `false` |
| text | a JSON string. Use `\n` for a line break in formula text. |
| enumeration | its name, as `inspect` shows it: `"Landscape"`, `"DescendingOrder"`, `"Single"` |
| colour | `"#RRGGBB"` |
| font (`...FontColor.Font`) | set its parts: `.Name`, `.Size`, `.Bold`, `.Italic`, `.Underline`, `.Strikethrough` |
| a field (`ConditionField`, `SortField`, `SummarizedField`, ...) | its formula form: `"{Orders.Amount}"`, `"{@total}"` |
| a group (`Group` of a summary) | the group's number, from 1 |
| a date | `"yyyy-MM-dd"` or `"yyyy-MM-ddTHH:mm:ss"` |
| a parameter's list of values (`DefaultValues`) | a JSON list (see [Parameters](#parameters)) |
| a text object's `Paragraphs` | a JSON list (see [Text objects](#text-objects)) |
| a join's `FieldLinks` | a JSON list of `{"FromField": "{A.x}", "ToField": "{B.y}"}` |
| a group's named groups (`Options.SpecifiedValueFilters`) | a JSON list of `{"Name": ..., "Text": ...}` (see [Specified order and hierarchical groups](#specified-order-and-hierarchical-groups)) |
| nothing | `null` (where the property allows it) |

Any other kind of object cannot be given as a value. Set its properties one by one instead: not `"PageMargins": {...}` but `"PageMargins.Left": 720`.

A list can be changed item by item, but not made longer that way. The lists named in the table above are given whole instead.

Paths seen most often:

| Part | Common paths |
|---|---|
| any object | `Left`, `Top`, `Width`, `Height`, `Name` (renames it), `Section` (moves it, see below), `Format.EnableSuppress`, `Format.EnableCanGrow`, `Format.EnableKeepTogether`, `Format.HorizontalAlignment` (`Left`, `HorizontalCenter`, `Right`, `Justified`), `Format.ToolTipText`, `Format.HyperlinkType`, `Format.HyperlinkText`, `Border.TopLineStyle` (and `Bottom`, `Left`, `Right`: `NoLine`, `Single`, `Double`, `Dashed`, `Dotted`), `Border.BorderColor`, `Border.BackgroundColor`, `Border.HasDropShadow`, `Format.TextRotationAngle` (`Rotate0`, `Rotate90`, `Rotate270`), and the condition formulas `Format.ConditionFormulas[...]`, `Border.ConditionFormulas[...]` |
| text and field objects | `FontColor.Color`, `FontColor.Font.Name`, `FontColor.Font.Size`, `FontColor.Font.Bold`, `FontColor.Font.Italic`, `FontColor.Font.Underline`. On a text object they change every paragraph and element; `inspect` shows the first element's |
| text object | `Text` (all of it, as plain lines), `Paragraphs` (all of it, with formatting: see [Text objects](#text-objects)), `Paragraphs[i].ParagraphElements[j].Text`, `Paragraphs[i].FontColor.Font.*`, `Paragraphs[i].Alignment`, `Paragraphs[i].IndentAndSpacingFormat.*` |
| picture | `PictureFormat.LeftCropping`, `.TopCropping`, `.RightCropping`, `.BottomCropping`, `GraphicLocationFormula` (see [Pictures and subreports](#pictures-and-subreports)) |
| subreport object | `EnableOnDemand`, `OnDemandCaption`, `SuppressBlankSubreport`. Its links are `subreportlink:<subreport>/<n>`. |
| field object | `DataSource` (the field it shows, in formula form), `FieldFormat.CommonFormat.EnableSystemDefault` (the designer's Use System Default Format: set it to `false`, or the number settings are not saved), `FieldFormat.NumericFormat.NDecimalPlaces`, `.RoundingFormat` (`Unit`, `Tenth`, `Hundredth`, `Thousandth`, ..., `Ten`, `Hundred`, `Thousand`, ...), `.NegativeFormat` (`NotNegative`, `LeadingMinus`, `TrailingMinus`, `Bracketed`), `.CurrencySymbol`, `.CurrencySymbolFormat` (`NoSymbol`, `FixedSymbol`, `FloatingSymbol`), `.CurrencyPosition`, `.ThousandsSeparator`, `.ThousandSymbol`, `.DecimalSymbol`, `.EnableUseLeadZero`, `.EnableSuppressIfZero`, `.ZeroValueString`, `.UseAccountingFormat`, `FieldFormat.CommonFormat.EnableSuppressIfDuplicated`. Date, time, text and boolean fields have `FieldFormat.DateFormat`, `.TimeFormat`, `.DateTimeFormat`, `.StringFormat` and `.BooleanFormat` instead; `inspect` shows the one a field has. |
| line and box | `LineColor`, `LineStyle`, `LineThickness`, `Right` and `Bottom` (where it ends, in its end section), `EndSectionName`, `EnableExtendToBottomOfSection`; a box also has `FillColor`, `CornerEllipseWidth`, `CornerEllipseHeight` (rounded corners) and `AlwaysCloseBorder`. A line must stay horizontal or vertical: change `Top` and `Bottom` together for a horizontal line, `Left` and `Right` for a vertical one. |
| section | `Height`, `Name`, `Index` (its place in its area, from 0) |
| section `Format.` | `ConditionFormulas[...]`, `EnableSuppress`, `EnableSuppressIfBlank`, `EnableKeepTogether`, `EnableNewPageBefore`, `EnableNewPageAfter`, `EnableResetPageNumberAfter`, `EnablePrintAtBottomOfPage`, `EnableUnderlaySection`, `EnableRelativePositions`, `BackgroundColor`, `CssClass` |
| area `Format.` | `ConditionFormulas[...]`, `EnableSuppress`, `EnableKeepTogether`, `EnableNewPageBefore`, `EnableNewPageAfter`, `EnableResetPageNumberAfter`, `EnablePrintAtBottomOfPage`, `EnableHideForDrillDown`, `EnableMultipleColumnFormatting`, `DetailWidth`, `HorizontalGap`, `VerticalGap`, `DetailPrintDirection` |
| formula | `Name` (renames it), `Text`, `Syntax` (`Crystal`, `Basic`), `FormulaNullTreatment` (`Exception`, `Default`) |
| custom function | `Text`, `Syntax`, `FormulaNullTreatment` (`Exception`, `Default`), `LinkedURI`. `inspect` shows the setting the file holds. |
| parameter | `Name` (renames it), `Type`, `Description` (the prompt text), `DefaultValues`, `MinimumValue`, `MaximumValue`, `InitialValues`, `AllowCustomCurrentValues`, `AllowMultiValue`, `AllowNullValue`, `ValueRangeKind` (`Discrete`, `Range`, `DiscreteAndRange`), `EditMask` (see [Parameters](#parameters)) |
| running total | `Name` (renames it), `SummarizedField`, `Operation`, `EvaluateCondition`, `ResetCondition` (see [Running totals](#running-totals)) |
| group | `ConditionField`, `Sort.Direction` (`AscendingOrder`, `DescendingOrder`, `NoSort`, `SpecifiedOrder`), `Options.SpecifiedValueFilters`, `Options.UnspecifiedValuesType`, `Options.UnspecifiedValuesName`, `Options.HierarchicalOptions.ParentIDField`, `Options.HierarchicalOptions.GroupIndent`, `Options.DateCondition` (see [Date groups](#date-groups)). `inspect` also shows its condition formulas, which only the designer changes. |
| link | `SourceTableAlias`, `TargetTableAlias`, `JoinOperator` (`Inner`, `LeftOuter`, `RightOuter`, `FullOuter`), `EnforceJoin`, `FieldLinks` |
| sort | `SortField` (on `add` only), `Direction` (`AscendingOrder`, `DescendingOrder`) |
| summary | `SummarizedField`, `Operation` (`Sum`, `Average`, `Maximum`, `Minimum`, `Count`, `DistinctCount`, `Median`, `StandardDeviation`, `Variance`, ...), `OperationParameter`, `Group` |
| `options` | `EnableSelectDistinctRecords`, `ConvertDBNullToDefault`, `ConvertOtherNullToDefault`, `SuppressPrintingIfNoRecords`, `EnableUseIndexForSpeed`, ... (see [Edit details](#edit-details)) |
| `summaryinfo` | `Title`, `Subject`, `Author`, `Keywords`, `Comments` |
| `printoptions` | `PaperOrientation` (`Portrait`, `Landscape`), `PaperSize` (`PaperLetter`, `PaperLegal`, `PaperA4`, ...), `PageMargins.Left` (and `Right`, `Top`, `Bottom`), `PrinterDuplex`, `DissociatePageSizeAndPrinterPaperSize` |

The table is a guide. `inspect` on the part is the authority, and an unknown name is an error that lists the names the part has.

## set

`{"set": <target>, "values": {<path>: <value>, ...}}` changes properties. Each path is set in turn; what the edit does not change stays in the file byte for byte.

By kind:

- **object**
  - `Name` renames the object.
  - `Section` moves an object other than a cross-tab to another section of its report: it goes last there, keeps `Left` and `Top`, and the section grows to hold it.
    - A line or box moves with both ends. One that ends in its own section ends in the new one; one that runs into another section keeps its end section, or takes the `EndSectionName` given in the same set. An end before the new section is refused.
    - A chart goes to a report or group header or footer only. In a group's header or footer it draws that group's records; a Group-layout chart goes only above the group it is on. In a report with saved data, a chart that now draws other records is saved without the data, with a warning.
    - A cross-tab is moved in the designer.
  - A chart object keeps its look; change the look with `chart:`.
- **section:** only `Height`, `Name`, `Index` and `Format.<property>`. `Index` moves the section within its area: 0 is first. `Height` cannot go below what its objects reach.
- **area:** only `Name` and `Format.<property>`.
- **formula:** set `Text` to the whole formula. A formula that does not compile is kept, with a warning.
- **formula, parameter, running total:** `Name` renames it, as the designer does (see [Renaming](#renaming)).
- **selection:** only `Text`, the whole formula. `""` or `null` clears it.
- **group:** `ConditionField` (the field it groups on), `Sort.Direction`, its specified order and hierarchy (see [Specified order and hierarchical groups](#specified-order-and-hierarchical-groups)), and on a date, time or date-time field `Options.DateCondition` (see [Date groups](#date-groups)).
- **sort:** `add` with `SortField` and `Direction`, `remove`, and `set` `Direction`. A sort's field is set when it is added.
- **summary:** fields by formula form (`{"SummarizedField": "{Orders.Amount}"}`), `Operation`, and `Group` by number.
- **table:** see [Tables and connections](#tables-and-connections). `Alias` renames the table, and every formula, field, link and selection that names it follows.
- **link:** a join between two tables: `{"set": "link:1", "values": {"JoinOperator": "Inner"}}`.
- **font, chart, designer, groupsort, alert:** see their own sections below.

## add

`{"add": <target>, "values": {...}, ...options}` adds a part. The name in the target is the new part's name. For a group, sort or summary, a number in the target is where the new one goes; with no number it goes last.

| Kind | How | Options and defaults |
|---|---|---|
| `formula` | new, or `"copy": "formula:<other>"` | New formulas are Crystal syntax. Give `values.Text`. |
| `runningtotal` | new or a copy | New: `values.SummarizedField` and `values.Operation`, and when it evaluates and resets (see [Running totals](#running-totals)). |
| `alert` | new or a copy | `values.Condition` (a formula), `values.Message`, `values.MessageFormula`, `values.Enabled` (see [Alerts](#alerts)). A copy can come from a subreport: `"copy": "subreport:Usage/alert:Late"`. |
| `link` | new or a copy | `values.SourceTableAlias`, `values.TargetTableAlias`, `values.JoinOperator`, `values.FieldLinks`. Both tables must already be in the report. |
| `parameter` | new | `values.Type` (`xsd:string` by default) and the settings `set` takes but `Name` (see [Parameters](#parameters)), and `IsOptionalPrompt`. It goes last. |
| `subreportlink` | new, `subreportlink:<subreport>` | `values.MainReportFieldName`, and `SubreportFieldName` or `LinkedParameterName` (see [Subreport links](#subreport-links)). It goes last. |
| `customfunction` | new or a copy | Give `Text`, the whole function, and `Syntax` (`Crystal`, `Basic`). Main report only. |
| `summary` | new | `values.SummarizedField`, `values.Operation`, and `values.Group` (a number; leave it out for a grand total). |
| `sort` | new, `sort` (last) or `sort:<n>` (that place among the record sorts) | `values.SortField` (required) and `values.Direction` (`AscendingOrder` by default). |
| `group` | new, `group` (last, the innermost) or `group:<n>` (that place; the groups from there on move down a number) | `values.ConditionField` (required), `values.Sort.Direction` (`AscendingOrder`, the default, or `DescendingOrder`) and, on a date, time or date-time field, `values.Options.DateCondition` (see [Date groups](#date-groups)). Its other settings are set on `group:<n>` once it is added. |
| `table` | new, or `"copy": "table:<other>"` | `"kind"`: `table` (a table or view, the default), `command` or `procedure`. `values.DataFields` (the fields), `Name`, `QualifiedName`, a command's `CommandText`, a stored procedure's `Parameters`, and the connection: `"connection": "table:<other>"` or `values.ConnectionInfo` (see [Adding a table](#adding-a-table)). |
| `sqlexpression` | new or a copy | `values.Text` (the SQL), `values.Type` and `values.Length` (see [SQL Expressions](#sql-expressions)). |
| `section` | new | `"area": "<area name>"` (required) and `"index"` (its place in the area, last by default). `Height` defaults to 288. Other `values` are `Format.*`. |
| `object` | `"copy": "object:<other>"`, or `"kind"`: `field`, `text`, `fieldheading`, `box`, `line`, `chart`, `picture`, `flash` or `subreport` | `"section"` (required for a new object; a copy goes where the original is unless given). `values`: `Left`, `Top`, `Width`, `Height`, and anything `set` takes. `field`: `"Field": "{@total}"` (any field, summary, special field or group name field; a BLOB field becomes a picture, see [Pictures and subreports](#pictures-and-subreports)). `text`: `"Text": "line 1\nline 2"`, or `"Paragraphs"` for formatting inside the text (see [Text objects](#text-objects)). `fieldheading`: a field's heading, tied to the field object (or BLOB field object) named by `"FieldObjectName"`; its `Text` is the field's name unless given. New lines and boxes get a single line style. A line or box can end in another section with `EndSectionName`. `picture`, `flash`: `"file"` (see [Pictures and subreports](#pictures-and-subreports)). A copy of a subreport object is a subreport of its own: `"subreport"` names it. `chart`: see [New charts](#new-charts). `subreport`: a report file (`"file"`) as a new subreport, or an empty one without it, named by `"subreport"` (see [Pictures and subreports](#pictures-and-subreports)). New cross-tabs are the designer's. |

A new object's name starts with a letter and holds only letters, digits and underscores (`Chart_2`, not `Chart 2` or `2Chart`); others are refused.

A copy comes from the same report or subreport as the target. Only an alert can be copied from another one, by naming it in full (`"copy": "subreport:Usage/alert:Late"`).

## remove

`{"remove": <target>}` removes an object, section, formula, parameter, running total, summary, record sort, group, alert, link, subreport link, custom function, table or SQL Expression.
- Removing a formula, running total or table also removes the field objects and summaries that show it. A warning lists what went with it, and names the formulas that no longer compile.
- A formula that a condition formula, selection, sort, group, chart or text element uses cannot be removed: change what uses it first.
- A section can only be removed while its area has another section. Its objects go with it.
- Removing a group takes its header and footer with their objects, its summaries, its group name field, and the field objects and headings elsewhere that show them; the later groups move up a number. A running total that reset or was evaluated on the group no longer does, with a warning. A formula or condition formula that used one of its summaries or its name keeps its text but no longer compiles, as in the designer, and a warning names it. Formulas, summaries and database fields that only the group used are no longer read. The saved data goes, with a warning.
- A group cannot be removed while a text shows one of its summaries or its name, while a chart or cross-tab outside it uses them, or while a later group has a Top N, group name or sort formula of its own, or is sorted by a summary.

Adding a group gives it a header and a footer, named after its field as the designer names them (`{Orders.Country}` gets `CountryHeader` and `CountryFooter`, `CountryHeader1` when that is taken), with one empty section of 250 twips each (`CountryHeaderSection1`). Nothing is placed in them: add a field object of the group's name (`"Field": "GroupName ({Orders.Country})"`) or its summaries there. The groups from its place on move down a number, with their summaries, running totals and names. A record sort on the same field goes, as in the designer. A database field the report does not read yet is read from then on, and a formula grouped on is worked out with what it reads. The saved data goes, with a warning.

## Condition formulas

A condition formula is the formula behind one of the designer's x+2 buttons: it sets a property record by record. `inspect` shows the ones a part has, by name, under each `ConditionFormulas`:

```json
"Format": {"ConditionFormulas": {"EnableSuppress": "{Orders.Amount} = 0"}, "EnableSuppress": false, ...}
```

Set one with `<path>.ConditionFormulas[<name>]`. The value is the formula's text, in Crystal syntax; `{"Text": "...", "Syntax": "Basic"}` for Basic syntax; `null` or `""` removes the formula.

```json
[{"set": "object:Amount1", "values": {
   "Format.ConditionFormulas[EnableSuppress]": "{Orders.Amount} = 0",
   "FontColor.ConditionFormulas[Color]": "if {Orders.Amount} < 0 then crRed else crBlack",
   "Border.ConditionFormulas[BackgroundColor]": "if RecordNumber mod 2 = 0 then crSilver else crNoColor"}},
 {"set": "section:DetailSection2", "values": {"Format.ConditionFormulas[EnableSuppress]": "{Orders.Type} <> 'I'"}},
 {"set": "object:Old1", "values": {"Format.ConditionFormulas[EnableSuppress]": null}}]
```

| Where | Names |
|---|---|
| any object, `Format.ConditionFormulas` | `EnableSuppress`, `EnableKeepTogether`, `EnableCloseAtPageBreak`, `HorizontalAlignment`, `EnableCanGrow`, `ToolTipText`, `Rotation`, `Hyperlink`, `CssClass`, `DeltaX`, `DeltaWidth` |
| any object, `Border.ConditionFormulas` | `BackgroundColor`, `BorderColor`, `LeftLineStyle`, `RightLineStyle`, `TopLineStyle`, `BottomLineStyle`, `HasDropShadow`, `TightHorizontal` |
| text and field objects, `FontColor.ConditionFormulas` | `Color`, `Name`, `Size`, `Style`, `Strikeout`, `Underline` |
| field object, `FieldFormat.CommonFormat.ConditionFormulas` | `DisplayString`, `SuppressIfDuplicated`, `UseSystemDefault` |
| field object, `FieldFormat.NumericFormat.ConditionFormulas` (and `DateFormat`, `TimeFormat`, `DateTimeFormat`, `BooleanFormat`, `StringFormat`) | `NDecimalPlaces`, `RoundingFormat`, `CurrencySymbol`, ... |
| subreport object, `SubreportObjectConditionFormulas` | `OnDemandCaption`, `PreviewTabCaption` |
| section and area, `Format.ConditionFormulas` | `EnableSuppress`, `EnableNewPageBefore`, `EnableNewPageAfter`, `EnableKeepTogether`, `EnablePrintAtBottomOfPage`, `EnableResetPageNumberAfter`, `EnableUnderlaySection`, `EnableSuppressIfBlank`, `EnableHideForDrillDown`, `BackgroundColor`, `CssClass` |
| group sort, `ConditionFormulas` | `Count` |

`DeltaX` and `DeltaWidth` are the formulas behind the x+2 buttons of the designer's Size and Position: a number of twips added to the object's `Left` and to its `Width` when it is drawn, so `0` leaves it where it is. They are the .NET SDK's `DeltaX` and `DeltaWidth`.

A wrong name is an error that lists the names that place has. A formula that does not compile is kept, with a warning. (A formula that uses a formatting-only function, such as `CurrentFieldValue` or `DefaultAttribute`, is not checked.)

## Parameters

A parameter is added with `add`, changed with `set` and removed with `remove`. Its values are given as JSON lists and values:

```json
{"set": "parameter:Region", "values": {
  "Description": "Which region?",
  "DefaultValues": ["North", {"Value": "S", "Description": "South"}],
  "AllowCustomCurrentValues": false}}
```

- `Type` is set first, whatever the order of the keys, and each value is then read as that type: a number for `xsd:decimal` and `currency`, `"yyyy-MM-dd"` for `xsd:date` and `xsd:dateTime`, `"HH:mm:ss"` for `xsd:time`, `true`/`false` for `xsd:boolean`. A new `Type` converts the default values, limits and initial values the new type can hold; one it cannot hold is refused with Crystal's message. The `Type` of a command's or stored procedure's parameter cannot change.
- `DefaultValues` is the pick list, given whole: each item a value, or `{"Value": ..., "Description": ...}`. Its items are single values, also for a range parameter (`ValueRangeKind`: `Range`).
- `MinimumValue` and `MaximumValue` are the limits, on number, currency, string and date parameters: values of the parameter's type, or for a text parameter its shortest and longest length. A date limit lies after 1753-01-01 and at most on 9999-12-30. The minimum cannot be above the maximum, and the default values and the current values must lie within the limits; the error says which rule a value breaks. A side not given shows as no value.
- `InitialValues`, the values the prompt starts with, takes the same list, on number, currency, date, time and date-time parameters, one value unless `AllowMultiValue`.
- `Name` renames it (see [Renaming](#renaming)).
- `inspect` shows a time as a date-time on 1970-01-01.
- **A new parameter**, `{"add": "parameter:Since", "values": {"Type": "xsd:date", "Description": "Orders since", "IsOptionalPrompt": true}}`, takes `Type` (`xsd:string` when left out), `Description`, `AllowCustomCurrentValues` (`true` by default), `AllowMultiValue`, `AllowNullValue`, `ValueRangeKind`, `EditMask`, `IsOptionalPrompt` (taken only when it is added), `DefaultValues`, `MinimumValue`, `MaximumValue` and `InitialValues`. It goes last in its report's parameters and prompts, with a prompt group of its own (`Since Prompt Group`), as Crystal's runtime adds one. A name is refused when the report has a parameter of that name in any case ("The parameter field already exists."), when it is empty or has `{` or `}`; `ValueRangeKind` `DiscreteAndRange` needs `AllowMultiValue`. A new parameter has no value yet: see [Saved data](#saved-data) before a selection or object uses it.
- **Removing a parameter** takes it and its prompt away; the prompt ids that follow are numbered again, and a report left without parameters loses its prompts. A parameter that a formula, condition formula, selection, field or text object, sort, group, summary or subreport link uses cannot be removed ("Field is in use", with what uses it), nor can a command's or stored procedure's parameter (a procedure's goes when it leaves its `Parameters`, see [Stored procedures](#stored-procedures)). Its saved value goes with the saved data.
- Not possible in RptKit: limits on time and date-time parameters, a date limit set back to `null`, limits on a command's or stored procedure's parameter, initial values of string and Boolean parameters, `IsOptionalPrompt` once it is added, `DefaultValueSortOrder`, `DefaultValueDisplayType`, and dynamic or cascading pick lists. `inspect` shows them all, including `DynamicPickList`.

## Text objects

`Text` sets all of a text object's words as plain lines; a text that showed fields loses them. `Paragraphs` sets all of it with formatting:

```json
{"set": "object:Text5", "values": {"Paragraphs": [
  "A plain first line",
  {"Alignment": "Right", "Elements": ["Total: ", {"Text": "see below", "FontColor.Font.Bold": true}]}
]}}
```

- Each paragraph is a line of text, or an object with `Elements` and any paragraph property (`Alignment`, `IndentAndSpacingFormat.LeftIndent`, ...).
- Each element is text, `{"Text": "..."}` with any element property (`FontColor.Color`, `FontColor.Font.Bold`, `CharacterSpacing`, ...), or a field inside the text, `{"Field": "{@Salutation}"}`, with any font property. A field is given in formula form, as for a field object: a database field (one the report does not read yet joins it), a formula, parameter, running total, SQL expression, summary or group name field, or a special field such as `PrintDate` or `PageNumber`. A BLOB field is not shown inside a text.
- A new paragraph and element take the font and settings of the object's first paragraph. A new field takes its type's default format; a field the text already shows keeps its font and format, so a text read with `inspect` and given back whole is unchanged.
- To change one piece of text and keep everything else, fields included, set `Paragraphs[i].ParagraphElements[j].Text` instead.
- To add text at the end of a paragraph and keep its fields, set `Paragraphs[i].ParagraphElements[n].Text`, where `n` is the number of elements. The new text takes the font of the element before it, such as a period after a field.
- `Paragraphs[i].ParagraphElements[j].Field` makes element `j` that field, in the element's font; `j` the number of elements adds the field at the end of the paragraph, in the font of the element before it. A formula that only the fields taken out used is left as a formula nothing uses.

```json
{"set": "object:Text9", "values": {"Paragraphs": [
  {"Elements": ["Dear ", {"Field": "{Command.FIRST_NAME}"}, ","]},
  {"Elements": ["On ", {"Field": "{@DateReceived}"}, " we received ", {"Field": "{Command.AMOUNT}", "FontColor.Font.Bold": true}, "."]}
]}}
```

## Running totals

```json
{"add": "runningtotal:GroupCount", "values": {"SummarizedField": "{Orders.OrderID}", "Operation": "Count", "ResetCondition": 1, "EvaluateCondition": "{Orders.Amount} > 100"}}
```

`EvaluateCondition` and `ResetCondition` take:

| Value | Meaning |
|---|---|
| `null` | evaluate for each record; never reset |
| a number | on change of that group |
| a field, `"{Table.Field}"` | on change of that field |
| any other text | a formula |

`inspect` shows them as `EvaluateConditionType` and `ResetConditionType` (`NoCondition`, `OnChangeOfField`, `OnChangeOfGroup`, `OnFormula`) with the field, group or formula.

## Renaming

`Name` renames a formula, parameter or running total, in the main report or a subreport:

```json
[{"set": "formula:invAmount", "values": {"Name": "invoiceTotal"}},
 {"set": "parameter:clientID", "values": {"Name": "customer", "Description": "Which customer?"}},
 {"set": "subreport:Usage/formula:dateGroup", "values": {"Name": "usageGroup"}}]
```

A running total is renamed the same way: `{"set": "runningtotal:RTotal0", "values": {"Name": "balance"}}`.

- Everything that uses it follows, as in the designer: other formulas' text (`{@old}` becomes `{@new}`, also in comments and strings), the record, group and saved data selection, condition formulas, field objects and fields inside text objects, summaries, groups, sorts, group sorts and Top N, running totals' fields and conditions, alerts, cross-tabs, charts (with their colour highlighting) and subreport links.
- Only that report or subreport's references change. A subreport's own field of the same name is another field.
- A parameter's prompt takes the new name. Its prompt text (`Description`) is kept: change it in the same edit if it names the parameter. It keeps its place in the order parameters prompt in.
- A subreport's link parameter (`Pm-...`) can be renamed; the link follows. Its prompt keeps its old name (`Pm-@dateUsageEnd Prompt`), as the designer's rename leaves it. Renaming the main report's field a link uses leaves the subreport's `Pm-...` parameter's name as it was, as the designer does.
- The report's saved data is kept, with the parameters' current values in it. One case loses it: swapping the names of two constant formulas (ones with no fields in them) when one uses the other. The save then says so in a warning.
- Objects keep their names (a field object `invAmount1` stays `invAmount1`).
- `Name` is text. The new name must be free: a formula, parameter or running total of the same kind already named so is an error, as is a name with `{` or `}`. Case is ignored, so a change of case alone is allowed. A name removed earlier in the same edits or session is free.
- A parameter of a command or stored procedure cannot be renamed: its command names it. Nor can a parameter with a dynamic pick list.
- `Name` is set first, so the edit's other values are set on the renamed part. Later edits name it by its new name.
- A formula whose text still names the old field after the save gets a warning that names it.

## Group sort and Top N

`groupsort:<n>` is how the groups of group `n` are ordered: the designer's Group Sort Expert.

```json
[{"add": "summary", "values": {"SummarizedField": "{Orders.Amount}", "Operation": "Sum", "Group": 1}},
 {"set": "groupsort:1", "values": {"Direction": "TopNOrder", "SortField": "Sum ({Orders.Amount}, {Customer.Country})", "NIndividualGroups": 5, "DiscardOthers": true}}]
```

| Setting | Values |
|---|---|
| `Direction` | `AscendingOrder`, `DescendingOrder`, `TopNOrder`, `BottomNOrder`, `TopNPercentage`, `BottomNPercentage` |
| `SortField` | The group's own field, or a summary of the group to sort the groups by (the Group Sort Expert's "All"). A top or bottom N sort needs a summary of this group, which must already exist. |
| `NIndividualGroups` | N, for `TopNOrder` and `BottomNOrder` |
| `PercentageValue` | the percentage, for `TopNPercentage` and `BottomNPercentage` |
| `DiscardOthers` | `true` leaves the other groups out; `false` gathers them under `NotInTopBottomName` |
| `NotInTopBottomName` | the name of that group, `Others` by default |
| `WithTies` | `true` includes groups that tie with the last one |
| `ConditionFormulas[Count]` | a formula for N |

## Date groups

A group on a date, time or date-time field prints a section for each day, week, month and so on: its `Options.DateCondition`, which `inspect` shows on such a group.

```json
{"set": "group:2", "values": {"Options.DateCondition": "Monthly"}}
{"add": "group", "values": {"ConditionField": "{Orders.OrderDate}", "Options.DateCondition": "Quarterly"}}
{"set": "group:1", "values": {"ConditionField": "{Orders.ShipDate}", "Options.DateCondition": "Weekly"}}
```

- The conditions: `Daily`, `Weekly`, `Biweekly`, `Semimonthly`, `Monthly`, `Quarterly`, `Semiannually`, `Annually` on date and date-time fields; `by Second`, `by Minute`, `by Hour`, `by AmPm` on time and date-time fields. Case and spaces do not matter, and a formula's spelling (`"by AMPM"`) is taken too. A new group starts at `Daily`, or `by Second` on a time field.
- A group in specified order has no date condition (its named groups say what goes in each), nor does one on a field of another type.
- With a new `ConditionField`, `Options.DateCondition` sets the new field's condition. Left out, the group keeps its condition when the new field takes it, and otherwise starts at the new field's first.
- Summaries and group name fields on the group follow: the outline names them with the condition, `Sum ({Orders.Amount}, {Orders.OrderDate}, "monthly")`, `GroupName ({Orders.OrderDate}, "monthly")`, and a field given without it names the summary or name field of the group on that field. Formulas keep their text, as in the designer: one that names the old condition (`Sum ({x}, {Orders.OrderDate}, "daily")`) no longer compiles, with a warning; change it in the same edits.
- The saved data goes, with a warning.

## Specified order and hierarchical groups

The designer's Change Group Options: a group in specified order (named groups), and hierarchical grouping. Both are set on an existing `group:<n>`.

**Specified order.** `Sort.Direction` `SpecifiedOrder` and the named groups, in their order, as a whole list:

```json
{"set": "group:1", "values": {"Sort.Direction": "SpecifiedOrder",
  "Options.SpecifiedValueFilters": [
    {"Name": "North America", "Text": "{Customer.Country} in [\"Canada\", \"USA\", \"Mexico\"]"},
    {"Name": "A to M", "Text": "{Customer.Country} in \"A\" to \"M\""}],
  "Options.UnspecifiedValuesType": "MergeValues", "Options.UnspecifiedValuesName": "Others"}}
```

| Setting | Values |
|---|---|
| `Options.SpecifiedValueFilters` | The named groups, at least one: each a `Name`, unique (spaces at its ends are dropped), and a `Text`, the condition its records meet. The condition is a Boolean Crystal formula on the group's field, and must compile, as the Select Expert writes one: `{T.F} = "x"`, `{T.F} in ["x", "y"]`, `{T.F} in "a" to "m"`, `{T.F} startswith "S"`, `{T.F} like "S*"`, `{T.F} < 100`, joined with `or`. Change one with `Options.SpecifiedValueFilters[i].Name` or `.Text`. |
| `Options.UnspecifiedValuesType` | the other records: `MergeValues` (in one group named `UnspecifiedValuesName`), `DiscardValues` (left out), `SeparateValues` (each value in its own group; `inspect` shows Crystal's spelling, `SeperateValues`). `MergeValues` by default. |
| `Options.UnspecifiedValuesName` | the name of that group, `Others` by default |

Giving the named groups alone also turns the group to specified order. Crystal holds such a group's sort as `NoSort`; the outline shows `SpecifiedOrder`. Any other `Sort.Direction` (`AscendingOrder`, `DescendingOrder`, `NoSort`) turns it back into an ordinary group and drops the named groups. A group on a date field keeps its `Options.DateCondition`.

The named groups set the order of the groups, so a group in specified order has no [group sort](#group-sort-and-top-n): `groupsort:<n>` is refused on it. A group sorted by a summary (Top N and the like) is first set back with `{"set": "groupsort:<n>", "values": {"Direction": "AscendingOrder", "SortField": "<the group's field>"}}`.

**Hierarchical grouping.** The group's field is the instance ID; the parent ID is another field of the same type; the indent is in twips, from 0 to 5760:

```json
{"set": "group:1", "values": {
  "Options.HierarchicalOptions.ParentIDField": "{Employee.SupervisorID}", "Options.HierarchicalOptions.GroupIndent": 360}}
```

`inspect` then shows `SortedHierarchically` `true`. `{"Options.HierarchicalOptions": null}` turns it off, and is given without the other `Options.HierarchicalOptions.` paths. A group in specified order cannot also be hierarchical.

Crystal builds a hierarchical group from the database only, so the save drops the report's saved data, with a warning (see [Saved data](#saved-data)).

## Alerts

```json
[{"add": "alert:BigOrder", "values": {"Condition": "Sum ({Orders.Amount}) > 100000", "Message": "Orders passed 100,000"}},
 {"set": "alert:BigOrder", "values": {"Enabled": false}},
 {"remove": "alert:BigOrder"}]
```

An alert has `Name`, `Enabled`, `Message`, `Condition` (the formula that triggers it) and `MessageFormula` (a formula for the message, used in place of `Message` when given). A copy (`"copy": "alert:<other>"`, or `"subreport:<Name>/alert:<other>"` from a subreport) takes the original's message, formulas and `Enabled`, then the values given.

## Cross-tabs

`inspect object:<cross-tab> 4` shows what a cross-tab holds:
- `CrossTabDefinition`: its `RowGroups`, `ColumnGroups` and `SummaryFields`;
- `CrossTabFormat.CrossTabStyle`: the options of the Cross-Tab Expert's Customize Style tab;
- `Rows` and `Columns`: each row's and column's format, the last being the grand total's, with the label objects it holds;
- `Cells`: the object in each cell, by row, column and summary.

Its position, border and name are set as any object's (`Left`, `Top`, `Name`, `Border.*`). The rest is set through these paths:

| Path | What it sets |
|---|---|
| `CrossTabFormat.CrossTabStyle.<property>` | `ShowGridlines`, `KeepColumnsTogetherEnabled`, `RepeatRowLabelsEnabled`, `SuppressEmptyRowsEnabled`, `SuppressEmptyColumnsEnabled`, `SuppressRowGrandTotalsEnabled`, `SuppressColumnGrandTotalsEnabled`, `RowLabelIndentWidth` (while the row labels are not indented) |
| `CrossTabDefinition.RowGroups[i].<property>`, `.ColumnGroups[i].<property>` | `Sort.Direction` (`AscendingOrder`, `DescendingOrder`) and `Options.DateCondition` (a group on a date, date-time or time field), in a report without saved data |
| `Rows[i].<property>`, `Columns[i].<property>` | `BackgroundColor`, `SuppressSubtotalEnabled`, `SuppressLabelEnabled`, `AliasForFormulas`. A new subtotal or label setting makes the level's labels again in Verdana 10 pt. |

```json
[{"set": "object:CrossTab1", "values": {"CrossTabFormat.CrossTabStyle.SuppressRowGrandTotalsEnabled": true, "Rows[0].BackgroundColor": "#EEEEEE"}},
 {"set": "object:CrossTab1/CrossTab1_Row1_Column1_Summary0", "values": {"FontColor.Color": "#C00000", "FieldFormat.CommonFormat.EnableSystemDefault": false, "FieldFormat.NumericFormat.NDecimalPlaces": 0}}]
```

- **Objects inside it** are `object:<cross-tab>/<name>`, with the names `Cells`, `Rows` and `Columns` show. They take what any field or text object takes (`FontColor`, `Format`, `Border`, `FieldFormat`, condition formulas), but cannot be moved, resized, added or removed.
- **The designer's:** a new cross-tab; adding or removing its rows, columns and summaries; a row's or column's field; its summaries' fields and operations; the style settings that make Crystal lay the cross-tab out again (`ShowCellMarginsEnabled`, `ShowSummaryLabels`, `SummarizedFieldDirection`, `ColumnTotalsOnTopEnabled`, `RowTotalsOnLeftEnabled`, the label indents, `GridLineFormattingInfo`); a cell's size; and moving or renaming a cross-tab with a suppressed subtotal.
- A whole cross-tab can be removed, as any object.

## Pictures and subreports

```json
[{"add": "object:Logo", "kind": "picture", "file": "logo.png", "section": "ReportHeaderSection1", "values": {"Left": 0, "Top": 0, "Width": 2000, "Height": 800}},
 {"add": "object:Movie", "kind": "flash", "file": "dashboard.swf", "picture": "dashboard.png", "section": "ReportFooterSection1", "values": {"Left": 0, "Top": 0, "Width": 5760, "Height": 4320}}]
```

- **A picture** is read from an image file (PNG, JPEG, BMP, GIF, TIFF, or a WMF file with a placeable header; not EMF) and kept inside the report. Its size is the image's at its own resolution unless `Width` and `Height` are given. Its cropping is `PictureFormat.LeftCropping`, `TopCropping`, `RightCropping` and `BottomCropping`, in twips. Only image files can be inserted: other OLE objects (a Word document, a spreadsheet, a package) are not (see [Limits](#limits)).
- **A picture from a file or web address named per record** (the designer's Graphic Location): set the picture's `GraphicLocationFormula` to a formula that gives the path or URL, such as `"'C:\\Photos\\' & {Employee.ID} & '.jpg'"`, or `{"Text": ..., "Syntax": "Basic"}`. `null` or `""` removes it. The formula is checked as condition formulas are: one with an error, or one that does not give text, is kept with a warning. The picture inserted from `"file"` shows until the report is run. `Format.EnableCanGrow` keeps its value: set it to `true` to let the picture grow to each record's picture.
- **A BLOB field** (a database image field) is added as a field: `{"add": "object:Photo1", "kind": "field", "values": {"Field": "{Employee.Photo}", ...}}` makes a BLOB field object, which shows each record's picture. It is an inch square unless `Width` and `Height` are given. The database is not opened: the object shows a placeholder until the report is refreshed. If the report's saved data does not hold the field, the save drops all the saved data, with a warning (see [Saved data](#saved-data)).
- **A Flash object** is read from a Flash movie (`"file"`, a whole .swf file) and kept inside the report, with `"picture"`, an image file (PNG, JPEG, GIF, BMP or TIFF) shown where Flash cannot play. It is two inches square unless `Width` and `Height` are given. It can be copied, moved and removed, and its section grows to hold it. Its data bindings to report fields cannot be set.
- **A new subreport** is a report file imported as the designer's Insert Subreport imports it: `{"add": "object:Usage", "kind": "subreport", "file": "usage.rpt", "section": "ReportFooterSection1"}`. Without `"file"` it is an empty subreport, as `new` makes a report. `"subreport"` names it (the object's name when left out). It has the file's tables, formulas, parameters, layout, charts and pictures, not its saved data. The file's page header and footer sections go last in the subreport's report header and footer, and its own subreports are left out, with a warning. The object is at the top left of its section, as wide as the section and as high as it, which grows to 760 twips (about half an inch) if it is lower, unless `values` say otherwise. Only the main report takes one. Its parts are then `subreport:<name>/...`, as any subreport's: its charts, for one, can be retyped or drawn on other fields. Subreport names are told apart without regard to case.
- **A copy of a subreport object**, `{"add": "object:Usage2", "copy": "object:Subreport2", "subreport": "Usage2"}`, is a subreport of its own, named by `"subreport"` (the object's name when left out). It has the original's tables, formulas, layout, charts, parameters and links, and the original object's format. It goes where the original is unless `"section"` or `values` say otherwise. Editing the copy leaves the original as it was.
- **Saved data:** a copy or a new subreport has no saved data of its own. When a report keeps its data and the subreport is in a section that is not suppressed and does not show on demand, its data would have to be read from the database, so the report is saved without its data, with a warning (see [Saved data](#saved-data)).
- A subreport object can be removed (its subreport goes with it). Copies go only within the main report.

### Subreport links

The designer's Change Subreport Links: `subreportlink:<subreport>/<n>`, from 1, in the main report. The subreport's outline lists them under `SubreportLinks`, as `{main field} -> {?parameter} (selects {subreport field})`.

```json
[{"add": "subreportlink:Usage", "values": {"MainReportFieldName": "{@dateDue}", "SubreportFieldName": "{@dateUsageStart}"}},
 {"add": "subreportlink:Usage", "values": {"MainReportFieldName": "{?invDate}", "LinkedParameterName": "InvoiceDate"}},
 {"set": "subreportlink:Usage/3", "values": {"SubreportFieldName": "{Electric_Invoicing.MeterDate}"}},
 {"remove": "subreportlink:Usage/4"}]
```

- **A new link** passes `MainReportFieldName` (a field, formula or parameter of the main report) to a parameter of the subreport, and goes last. Fields are given in braces, as a formula names them (`{Table.Field}`, `{@Formula}`, `{?Parameter}`); they are kept as the report spells them.
  - With `SubreportFieldName`, the link makes its parameter, `Pm-` and the main field (`{?Pm-@dateDue}`), and adds `{@dateUsageStart} = {?Pm-@dateDue}` to the subreport's record selection.
  - With neither, it makes the same `Pm-` parameter and leaves the selection alone.
  - With `LinkedParameterName` (`Name` or `{?Name}`), the subreport parameter of that name, made as above when the subreport has none. A parameter the subreport already has is only linked: its selection is left alone, so it takes no `SubreportFieldName`.
  - The fields and the parameter must be of the same type. Each parameter takes one link, and each main report field links to a subreport once, as in the designer.
- **Removing a link** removes the parameter it made, and the clause it added to the selection. A parameter the subreport had before stays, and its `AllowNullValue` becomes `false` (linking it sets it to `true`). A warning names any formula or selection that still uses a parameter that went. A parameter that an object of the subreport shows cannot go: the removal fails until that object is removed.
- **Changing a link's `SubreportFieldName`** keeps its parameter and changes the selection to match; `""` takes the selection away. `MainReportFieldName` and `LinkedParameterName` cannot be changed: remove the link and add a new one.
- The selection is written again in Crystal's own layout, without comments (a warning says when it had some). The changes list the parameters added and removed and the selection as it now is. A subreport selection in Basic syntax, or in a layout RptKit does not know, cannot be changed this way.
- **Refused:** a link from a database field the main report does not read yet; a link on a memo field; a new link from a formula or database field to a subreport whose saved parameter values the report keeps, unless it selects; and a change that would leave a subreport with saved data no longer reading a field.
- **Saved data:** a link change can leave the subreport's saved data out of date: a new link with `SubreportFieldName`, on some reports any new link, or removing a link whose parameter the subreport still uses. The report is then saved without its data, with a warning (see [Saved data](#saved-data)).

## Charts

A chart's look is in three places.

1. **Properties**, through `chart:<name>`. `inspect` lists them by region (`root`, `root/title`, `root/subtitle`, `root/footnote`, `root/legend`, `root/xaxis/title`, `root/yaxis/title`, ...), each with its type and its value as text. RptKit sets the titles' text and whether they show:
   - `"<region>|label"` is a title's text, on `root/title`, `root/subtitle`, `root/footnote`, `root/xaxis/title` and `root/yaxis/title`. It is at most 256 characters: a longer one is not applied, with a warning. A subtitle or footnote whose text the chart makes itself keeps that text in a report with saved records, and takes the label otherwise. In a report with saved records, a label that makes a title appear or go (empty to text, or text to empty) is refused, because the chart engine lays the chart out again.
   - `"<region>|Visibility"`: `"0"` hides a title and `"1"` shows it, on the same titles and on `root/yaxis2/title`. It sets the title's `LOOK_BSHOW*` template record, which the designer reads.
   - Every other property (fonts, the legend, gridlines, axis scales and number formats, automatic titles, stacking) is set in the designer, because the chart engine applies it.
2. **Type**: `inspect` shows it, and `object:<chart>` changes it (see [Changing a chart's type](#changing-a-charts-type)).
3. **Template**: the chart engine's binary template, holding colours and lines. RptKit changes single records of it, `"Template:<record>"` (see [Chart templates](#chart-templates)), and fills (see [Fills](#fills)).

```json
{"set": "chart:Graph1", "values": {
  "root/title|label": "Sales by Region",
  "root/footnote|Visibility": "0",
  "Template:STDDRAW_COLORINSTREC@LOOK_VARISERCOLORS#0.Color": "#1F6FB4"}}
```

The **designer settings** are the Chart Expert's settings that only the designer's chart record holds. They are read and set through `designer:<name>`:

```json
{"set": "designer:Graph1", "values": {"DataLabels": "showValue", "LegendPosition": "placeBottom", "Aliases": {"2011": "FY 2011"}}}
```

| Setting | Values |
|---|---|
| `LegendPosition` | `placeRight`, `placeLeft`, `placeBottom`, `customPlacement`. The template's legend position is set to match. |
| `DataLabels` | `none`, `showLabel`, `showValue`, `customLabel`, `showLabelAndValue` |
| `ColorMode` | `color`, `blackAndWhite` |
| `ViewingAngle` (3D) | `standardView`, `tallView`, `topView`, `distortedView`, `shortView`, `groupEyeView`, `groupEmphasisView`, `fewSeriesView`, `fewGroupsView`, `distortedStdView`, `thickGroupsView`, `shorterView`, `thickSeriesView`, `thickStdView`, `birdsEyeView`, `maxView`, `customView` |
| `BarSize` | `minimumBarSize`, `smallBarSize`, `averageBarSize`, `largeBarSize`, `maximumBarSize` |
| `PieSize` | `maximumPieSize`, `largePieSize`, `averagePieSize`, `smallPieSize`, `minimumPieSize` |
| `SliceDetachment` | `noDetachment`, `smallestSlice`, `largestSlice` |
| `PieLegendLayout` | `percentLayout`, `amountLayout`, `bothLayout`, `noneLayout` |
| `MarkerSize` | `smallMarkers`, `mediumSmallMarkers`, `mediumMarkers`, `mediumLargeMarkers`, `largeMarkers`, or a number |
| `MarkerShape` | `noMarker`, `rectangleShape`, `circleShape`, `diamondShape`, `triangleShape`, `customMarkerShape` |
| `TransparentBackground` | `true`, `false` |
| `Aliases` | An object mapping each label, as the chart shows it, to the text to show instead. It replaces all aliases. |

`Highlights` is the Chart Expert's color highlighting, given whole as a list (`[]` takes it out):

```json
{"set": "designer:Graph1", "values": {"Highlights": [
  {"Field": "{@Asset Class}", "Value": "Fixed Income", "Color": "#1F4E79"},
  {"Field": "{@Asset Class}", "Value": "Cash", "Color": "#A5A5A5"}]}}
```

- Each highlight colors the chart's part where `Field` has `Value`. `Condition` may be given as `equalTo`, the only one RptKit writes.
- `Field` is a text field the chart is on change of (`ChartDefinition.ConditionFields`), a database field or formula. The chart draws no color for another field, and the designer lists only those.
- A chart whose fields change after its highlights were set keeps them, with a warning at the save naming the highlights the chart no longer draws.

A designer setting is checked when the report is saved: an unknown value gives a warning, and that setting stays as it was. Check the `warning:` lines.

The **chart object**, `object:<chart>`, takes `Left`, `Top`, `Width`, `Height` and `Section` (see [set](#set)), the condition formulas `Format.ConditionFormulas[...]` and `Border.ConditionFormulas[...]`, and these settings: `Format.EnableKeepTogether`, `EnableCloseAtPageBreak`, `EnableRepeatOnHorizontalPages`, `ToolTipText`, `CssClass`, `HyperlinkType`, `HyperlinkText`, `EnableSuppress`; `Border.BackgroundColor`, `BorderColor`, `LeftLineStyle`, `RightLineStyle`, `TopLineStyle`, `BottomLineStyle`, `HasDropShadow`. `Border.HasDropShadow`, `TopLineStyle` and `BottomLineStyle` place the chart again so that its border fits in its section, and grow the section. Its `Name`, and in a report with saved records a new `Width`, `Height` or `Format.EnableSuppress`, are set in the designer (the chart engine draws the chart again).

What a chart plots is in the chart object's `ChartDefinition`: values (`DataFields`), the fields it groups on (`Groups`) and `ChartType`. Inspect `object:<chart>` with depth 3 or more to see it. A value must be a number, or a `Count` or `DistinctCount` summary.

An existing chart in the Advanced layout ("Detail"), in the report or a subreport, can be drawn on other fields and values:

```json
{"set": "subreport:Allocation/object:Graph1", "values": {
  "ChartDefinition.ConditionFields": ["{@Asset Class}"],
  "ChartDefinition.DataFields": [{"SummarizedField": "{sp_Holdings;1.MARKET_VALUE}", "Operation": "Sum"}]}}
```

- Each list takes as many items as the chart has now; a number in `ConditionFields` names a group. A value is a field (`Sum`, or `Count` for a field that is not a number) or `{"SummarizedField", "Operation"}`. A chart for each record keeps its values' operation.
- Each field keeps its place: its group order, its group name and the order formula follow the new field. The group and value titles follow when they were the automatic ones.
- Not possible in RptKit: a chart in the Group layout, a field whose groups are in an order set in the Chart Expert, adding or taking away a field or value, and a special field. The saved data goes, with a warning.

### New charts

A new chart is added as the Chart Expert's Advanced layout makes one: its type, the fields it is drawn on and the values it shows.

```json
{"add": "object:SalesChart", "kind": "chart", "section": "ReportHeaderSection1", "values": {
  "Left": 0, "Top": 0, "Width": 6000, "Height": 4000,
  "ChartStyle.Type": "Bar", "ChartStyle.TextOptions.Title": "Sales by year",
  "ChartDefinition.ConditionFields": ["{@Year}"],
  "ChartDefinition.DataFields": ["{Orders.Amount}", {"SummarizedField": "{Orders.Amount}", "Operation": "Average"}]}}
```

| Value | What it is |
|---|---|
| `ChartDefinition.ChartType` | `Detail`, the Chart Expert's Advanced layout, and the only one RptKit makes. A `Group` layout chart is made in the designer. |
| `ChartDefinition.ConditionFields` | The fields the chart is drawn on (the Chart Expert's "On change of"), as a list of none, one or two fields; a number names one of the report's groups. Each field is one the report already reads. |
| `ChartDefinition.GroupType` | `OnChangeOfGroup` with fields (the default), or, without fields, `ForAllRecords` (the default) or `ForEachRecord`. |
| `ChartDefinition.DataFields` | Required. The values shown, as a list. A field is summed if it is a number and counted otherwise, as the Chart Expert does, except with `ForEachRecord`. A summary is an object with `SummarizedField` and `Operation`, and takes no `Group`. |
| `ChartStyle.Type` | `Bar` (the default), `Line`, `Area`, `Pie`, `Doughnut`, `3DRiser`, `3DSurface`, `XYScatter`, `Radar`, `Bubble`, `Stock`, `Numeric`, `Gauge`, `Gantt`, `Funnel`, `Histogram`. `Stock` (high and low), `Bubble` (a value and its size) and `Gantt` (start and end dates) need two values or more, and draw nothing with one: the edit warns. |
| `ChartStyle.Subtype` | The Chart Expert's subtype: `Bar`, `BarStacked`, `BarPercent`, `Line`, `LineStacked`, `LinePercent`, `AreaStacked`, `AreaPercent`, `Pie`, `PieMultiple`, `Doughnut`, `ThreeDBar`, `ThreeDPyramid` and so on. The default is the type's first subtype. A subtype of another type than `ChartStyle.Type` is refused, as are the `Stock` subtypes. |
| `ChartStyle.IsVertical` | `false` for a horizontal chart. A horizontal numeric-axis chart other than `NumericBar` is made in the designer. |
| `ChartStyle.TextOptions.Title`, `.Subtitle`, `.Footnote`, `.GroupTitle`, `.DataTitle` | The titles. |
| `ChartStyle.EnableShowLegend` | `false` hides the legend. |
| `Left`, `Top`, `Width`, `Height` | Position and size. The default size is 5760 by 3600. |

- **Where it goes:** a report or group header or footer; anywhere else is refused. In a group's header or footer, it draws that group's records only.
- **Pie and doughnut:** with one field, each of its values is a slice.
- **What it starts with:** the legend on the right, large bars, Arial titles and labels (title 16 pt, axis titles 9 pt, labels and legend 8 pt; subtitle and footnote grey), and the type's default template. Titles are empty unless given: the designer's automatic titles are not made. The designer record's marker size and pie legend layout are `smallMarkers` and `amountLayout`. Set the rest afterwards, in the same edit list, through `chart:<name>` and `designer:<name>`.
- **Saved data:** in a report with saved data, the saved data is left out, with a warning: the chart engine would draw the new chart from it (see [Saved data](#saved-data)).
- **Reading it back:** `inspect` reads a new doughnut's `Subtype` back as `DoughnutMultiple`, while the file holds a regular doughnut.

### Changing a chart's type

An existing chart, in the report or a subreport, takes a new type through its object, as the Chart Expert's Type tab gives it:

```json
{"set": "subreport:Allocation/object:Graph1", "values": {"ChartStyle.Type": "Doughnut"}}
```

- `ChartStyle.Type`, `ChartStyle.Subtype` and `ChartStyle.IsVertical` take the values a new chart takes (see [New charts](#new-charts)). Without `Subtype`, the chart takes the type's first subtype, or keeps its own when the type stays. `IsVertical` alone turns a bar, line, area, numeric-axis or histogram chart; a pie or 3D chart is drawn one way only and stays as it is.
- **A new type or subtype** is made as the Crystal Reports .NET SDK makes it. The chart takes the type's own template and keeps its fonts (faces, sizes and colors) and the Chart Expert's settings: titles, legend, axes, grid lines, colors and sizes. Template records set through `chart:` are not carried over. The saved data goes (see [Saved data](#saved-data)).
- **`Numeric`, `Gauge`, `Gantt` and `Funnel`** keep the old chart's subtype when none is given, as the SDK does.
- **`IsVertical` alone** keeps the chart's template and its look. Only the type's own records change.
- **`Histogram`** is not made by the SDK. A bar, line, area or numeric-axis chart keeps its template. Any other chart takes a new histogram's template and keeps its series' colors and patterns, a hidden legend and which titles show, with a warning.
- `chart:<name>` does not take `Type`: the edit fails and names `object:<name>`.
- Not possible in RptKit: a chart in the Group layout made a `Histogram` from a type outside the bar family, `UserDefined`, the `Stock` subtypes, a horizontal type the Chart Expert draws only upright, and a `Gantt` chart drawn on two fields. `Stock`, `Bubble` and `Gantt` draw nothing with one value: the edit warns.

## Chart templates

`rptkit inspect r.rpt template:<chart>` prints the chart's 3TF template as XML. There is one `Record` per record of the file, in file order.
- `Tag` names what the record holds.
- `Dest` names the part of the chart the record is for, and `Element` its index when the part has several.
- Decoded fields are attributes: colours as `#RRGGBB`, numbers as decimal. Anything not decoded stays as hex in `Data`.
- A comment after a record says which part it is, where that is known.

```xml
<Record Tag="STDDRAW_COLORINSTREC" Dest="LOOK_VARISERCOLORS" Element="0" Color="#848284" Bin="1"/> <!-- series 1 -->
```

Change records through `chart:<name>` with a key of the form `Template:TAG[@DEST[#ELEMENT]][.Attribute]`:

- `"Template:STDDRAW_COLORINSTREC@LOOK_VARISERCOLORS#0.Color": "#1F6FB4"` sets series 1's colour.
- `"Template:LOOK_BSHOWTITLE": "0"` sets the `Value` of the record with that tag and no `Dest`.
- Every record that matches is set. If none matches, it is an error.

Records worth knowing:

| What | Record |
|---|---|
| Series N colour (bars; lines and their markers) | `STDDRAW_COLORINSTREC@LOOK_VARISERCOLORS#<N-1>.Color` |
| Series N border | `...@LOOK_VARISERBORDERS#<N-1>` |
| Series N line width (line charts) | `STDDRAW_LINEINSTREC@LOOK_VASERDEPLOOK_LINE#<N-1>.Thick` |
| Chart background | `STDDRAW_COLORINSTREC@LOOK_AREACOLORS#1.Color` |
| Plot area fill / border | `LOOK_AREACOLORS` element 3 / `LOOK_LINECOLORS` element 21 |
| Legend fill / border | `LOOK_AREACOLORS` element 2 / `LOOK_LINECOLORS` element 35 |
| Gridlines: Y1 major, Y1 minor, X major, X minor | `LOOK_LINECOLORS` elements 5, 6, 9, 10 |
| Axis lines: X, Y1, Y2 | `LOOK_LINECOLORS` elements 30, 31, 32 |
| 3D floor and walls | `LOOK_AREACOLORS` element 28 |
| Titles shown (1) or hidden (0) | `LOOK_BSHOWTITLE`, `LOOK_BSHOWSUBTITLE`, `LOOK_BSHOWFOOTNOTE`, `LOOK_BSHOWXAXISTITLE`, `LOOK_BSHOWY1AXISTITLE`, `LOOK_BSHOWY2AXISTITLE`, `LOOK_BSHOWSERIESTITLE`, `LOOK_BSHOWGROUPSTITLE` |
| Legend shown | `LOOK_BLEGENDWANTED` |
| Series N trendlines | `SERDEPDATACLASS@DLOOK_VASERDEP#<N-1>`: `LinRLine` (linear), `LinRLog`, `LinRNaturalLog`, `LinRExp`, `LinRNPoly` with `LinRNPolyFactor`, `MovA`, `Mean`, `StdD`, `ShowCorr`, `ShowFormula` (1 on, 0 off) |
| Series N error bars | `SERDEPLOOKCLASS_002@LOOK_VASERDEPLOOK#<N-1>`: `ShowYErrorBar`, `ShowXErrorBar` and their sizes |
| Pie slice N | `PIESERDEPDATACLASS@DLOOK_VASERDEP#<N-1>`: `Move` (how far the slice is pulled out), `ShowPieLabel`, `ShowFeeler` |
| Legend's hand-placed rectangle | `STDDRAW_BOXINSTREC@LOOK_LEGEND`: `Left`, `Top`, `Right`, `Bottom`, from -16000 to 16000 across the chart, `Top` above `Bottom`. Used when `designer:<chart>` `LegendPosition` is `customPlacement`. |
| Legend's frame | `FANCYBOX@LEGEND_FANCYBOX`: `Shape` (0 rectangle, 1 rounded, 2 octagon), `Style` (0 none, 1 single line, 2 double line, 3 extrude, 4 bevel, 5 reverse bevel, 6 small bevel) |

The series colours, line width, plot area fill, legend fill and border, the Y1 major gridline colour, the chart background, linear trendlines, gradient fills and the legend's hand-placed rectangle and frame were checked in charts drawn by Crystal Reports' chart engine. The other rows follow the chart engine's code.

A colour with `SpectrumBin="9999"` is automatic: the engine picks it and ignores `Color`, so such a colour is changed in the designer.

A report keeps two copies of each template: the chart engine's, and the designer's own in its chart record. A record edit is made in both.

### Fills

An area can be filled with a gradient instead of its colour. Set `"Template:Fill@<DEST>[#<ELEMENT>]"` on `chart:<name>`, naming the area's colour record:

```json
{"set": "chart:Graph1", "values": {
  "Template:Fill@LOOK_AREACOLORS#3": {"Type": "gradient", "StartColor": "#FFFFFF", "EndColor": "#1F6FB4", "Angle": 90},
  "Template:Fill@LOOK_VARISERCOLORS#0": {"Type": "gradient", "Style": "radial", "StartColor": "#FFFFFF", "EndColor": "#C00000"}
}}
```

| `Type` | Settings |
|---|---|
| `gradient` | `StartColor`, `EndColor` (`#RRGGBB`, both needed). `Style`: `linear` (the default), `radial` or `rectangular`. A linear one's `Angle` is the direction from `StartColor` to `EndColor`, counter-clockwise in degrees: 0 (the default) left to right, 90 bottom to top, 45 bottom left to top right, and so on in steps of 45. A radial one has `StartColor` at its centre, placed by `OffsetX` and `OffsetY`: both 50 (the default) for the middle, or each 0 or 100 for a corner (`OffsetX` 0 left, 100 right; `OffsetY` 0 top, 100 bottom). A rectangular one has `StartColor` in the middle. |
| `none` | Takes the fill off; the area's colour shows again. Give it as `"none"` or `{"Type": "none"}`. |

Picture and texture fills are set in the designer. A fill goes on an area, `LOOK_AREACOLORS` (element 1 the chart background, 2 the legend, 3 the plot area, 28 the 3D floor and walls), or a series, `LOOK_VARISERCOLORS` element N-1 for series N; Crystal Reports keeps a fill on these only.

The fill is written as the chart engine's own export writes one: the colour record gets `Maytag="1"`, and is followed by `SFX_SFXRECORD`, `SFX_LAYERSTRUCT` (its `EffectType` 14) and `SFX_ADVWASHRECORD`. A linear gradient's record is in the engine's form: its `Angle` is 0, 225, 270 or 315, the side `StartColor` is on, so `inspect` may show the two colours the other way round from how they were given. `inspect` shows them all decoded, and they can be changed one attribute at a time like any record. A new fill replaces the area's old one, and changes only that area's records.

Crystal Reports reads gradient fills back, and its chart engine's own export of the saved chart writes the same records. Its Java engine drew gradients in every direction but the diagonals 135 and 315, which it drew in one colour; no fill has been checked in the designer.

## Tables and connections

`table:<alias>` sets where a table is and how it connects. `table:*` sets every table of the report, or of the subreport when given one. The changes are written into the file directly, without opening the database.

| Path | What it does |
|---|---|
| `Name` | The table's name in the database, as the designer's Set Datasource Location sets it. |
| `QualifiedName` | Its full name, in the same form the report already uses: qualifiers then name, joined by dots (`Sales.dbo.Customers`). |
| `Description` | The table's description. |
| `ConnectionInfo.UserName` | The logon user. |
| `ConnectionInfo.Password` | Listed as a change, never stored: a report keeps no password. |
| `ConnectionInfo.Attributes[<name>]` | A connection property: `Server Name` (and `PreQEServerName`), `Server Type`, `Database DLL`, and the logon properties: `DSN`, `Database`, `UseDSNProperties` for ODBC; `Data Source`, `Initial Catalog`, `Provider` for OLE DB; and so on. `inspect table:<alias> 2` lists them. |
| `Alias` | Renames the table in the report and in the formulas, fields, links and selections that use it. |
| `DataFields` | The table's fields, given as a whole list, as the designer's Verify Database sets them (see [Fields](#fields-verify-database)). |
| `CommandText` | A command's SQL, as the designer's Edit Command sets it. |
| `Parameters` | A stored procedure's parameters, given as a whole list, as the procedure has them (see [Stored procedures](#stored-procedures)). |

Rules:
- Change `Alias` in an edit of its own, before any other change to that table, and `DataFields` in an edit of its own.
- A stored procedure's `Name` and `QualifiedName` take its number, `;1`, when they are given without one.
- `CommandText` is set on one command at a time, not on `table:*`. The parameters it names (`{?name}`) must be the command's own: a new command parameter is made in the designer. The command keeps its fields, so SQL that returns other columns needs a `DataFields` edit too. The saved data is left out.
- Setting a connection property the connection does not have adds it, with a `(added)` note in the change line. `true` and `false` are stored as yes/no values, anything else as text.
- A table keeps its fields unless `DataFields` is set.
- One connection serves all the tables on it, in the main report and the subreports alike. A connection change must be the same for every table on it, or it is an error that names them. `table:*`, plus `subreport:<Name>/table:*` for each subreport, is the simple way to move them all.
- `inspect` shows connections that differ only in their logon, server and database as one: the database and server of the first table on it, the logon of the last.

```json
[
  {"set": "table:*", "values": {"ConnectionInfo.Attributes[Server Name]": "NEWDSN", "ConnectionInfo.Attributes[DSN]": "NEWDSN"}},
  {"set": "subreport:Usage/table:*", "values": {"ConnectionInfo.Attributes[Server Name]": "NEWDSN", "ConnectionInfo.Attributes[DSN]": "NEWDSN"}}
]
```

### Adding a table

`{"add": "table:<alias>", ...}` adds a table, view, command or stored procedure (the designer's Database Expert). The database is not opened, so its fields are given:

```json
[
  {"add": "table:Payments", "values": {"QualifiedName": "Sales.dbo.Payments",
    "DataFields": [{"Name": "PaymentID", "Type": "xsd:long"}, {"Name": "CustomerID", "Type": "xsd:long"},
                   {"Name": "Amount", "Type": "currency"}, {"Name": "Note", "Type": "xsd:string", "Length": 102, "Unicode": true}]}},
  {"add": "table:Recent", "kind": "command", "connection": "table:Customers", "values": {
    "CommandText": "SELECT CustomerID, MAX(OrderDate) AS LastDate FROM Orders GROUP BY CustomerID",
    "DataFields": [{"Name": "CustomerID", "Type": "xsd:long"}, {"Name": "LastDate", "Type": "xsd:dateTime"}]}},
  {"add": "link", "values": {"SourceTableAlias": "Customers", "TargetTableAlias": "Payments", "JoinOperator": "LeftOuter",
    "FieldLinks": [{"FromField": "{Customers.CustomerID}", "ToField": "{Payments.CustomerID}"}]}},
  {"add": "table:Sales", "kind": "procedure", "connection": "table:Customers", "values": {"Name": "sp_Sales", "QualifiedName": "Sales.dbo.sp_Sales",
    "DataFields": [{"Name": "City", "Type": "xsd:string", "Length": 102}, {"Name": "Amount", "Type": "currency"}],
    "Parameters": [{"Name": "@Country", "Type": "xsd:string", "Length": 102}, {"Name": "@Since", "Type": "xsd:dateTime"}]}}
]
```

- The alias is the target's name. A table's `Name` defaults to the alias, and its `QualifiedName` to its `Name`. Give the `QualifiedName` in the form the report's other tables use (`Sales.dbo.Payments`): its qualifiers are taken from it.
- A command is named `Command` in the database, as the designer names it, and needs `CommandText`.
- A stored procedure's `Name` (the alias by default) and `QualifiedName` get its number, `;1`, when they lack one: `sp_Sales;1`. Its `Parameters` are listed under [Stored procedures](#stored-procedures); one it lacks has none.
- `DataFields` is required for a new table (see [Fields](#fields-verify-database)).
- The connection is, in order: the one of the table that `"connection": "table:<alias>"` names (`subreport:<Name>/table:<alias>` for one in a subreport); `values.ConnectionInfo`; the copied table's; or the report's first table's. A new table joins a connection of the report that has the same driver, server and database (main report and subreports alike), so a later connection change must name every table on it. It goes last on its connection.
- `values.ConnectionInfo` makes a new connection: `{"UserName": "sa", "Attributes": {"Database DLL": "crdb_odbc.dll", "Server Type": "ODBC (RDO)", "Server Name": "ShopDSN", "DSN": "ShopDSN", "Database": "Shop", "UseDSNProperties": false}}`. Copy the attributes from `inspect table:<alias> 2` on a report that uses that kind of connection. This is how a table goes into a report made with `new`.
- `"copy": "table:<other>"` copies a table with its fields and connection. `values` change the copy, so `DataFields` there keeps the copied fields' types and lengths for the names it lists. A command with parameters is copied only within its own report. A stored procedure's copy keeps its parameters (set `Parameters` on it in a later edit); in another report, they are added to that report's parameters.
- Removing a table takes its fields, its joins and what shows its fields (field objects and their headings, with warnings); the formulas that used it stop compiling, with a warning for each. A subreport link from one of its fields goes with the `Pm-` parameter it made and its selection clause; a link to a parameter the subreport had stops the removal. A stored procedure's or command's parameters go with it, unless another table of the report has a parameter of the same name; the formulas that used them stop compiling, with warnings.

### Stored procedures

A stored procedure's parameters are given by hand, as its fields are: `Parameters` on `add table` (with `"kind": "procedure"`) or `set table:<alias>`, as a whole list in the procedure's order. A parameter is `{"Name", "Type", "Length", "Unicode", "AllowNullValue"}`, or just its name when the procedure already has it:

```json
{"set": "table:Sales", "values": {"Name": "sp_Sales2", "QualifiedName": "Sales.dbo.sp_Sales2", "Parameters": [
  "@Country",
  {"Name": "@Since", "Type": "xsd:dateTime"},
  {"Name": "@Region", "Type": "xsd:string", "Length": 42, "Unicode": true}
]}}
```

- This is what the designer reads from the database when a procedure is moved to another (Set Datasource Location) or verified: a parameter not in the list is removed, a new one is added, one the procedure has keeps its settings unless they are given. The fields stay, so a procedure that returns other columns needs a `DataFields` edit of its own.
- `Type` is a database type, as in `DataFields`: `xsd:long`, `xsd:short`, `xsd:decimal`, `currency`, `xsd:boolean`, `xsd:date`, `xsd:dateTime` or `xsd:string`. A string needs `Length`: in bytes, two for each character and two for the end (102 for a `varchar(50)`); `Unicode` is `true` for an `nvarchar`. Other types have a fixed length. A time parameter is refused: Crystal Reports does not add a procedure that has one.
- Each parameter is also a report parameter of the same name, a `StoredProcedureParameter` (`inspect parameter:@Country`): every number type is a Number, and nulls are allowed unless `AllowNullValue` is `false`. Its prompt, default values and other settings are then set on `parameter:<name>`, as [Parameters](#parameters) says for a procedure's parameter.
- Procedures and commands of a report or subreport that have a parameter of the same name share one report parameter, so its type must be the same. A name the report already uses for a parameter of its own is refused.
- A removed parameter's report parameter goes when no other table has it; the formulas that used it stop compiling, with a warning for each. One that a subreport link sets is refused.
- A `Type` that would make the report parameter another type (a Number made a String) is refused; a change between number types, or of `Length` or `Unicode`, is made.
- `@RETURN_VALUE`, the procedure's return value, is not listed: every procedure has it.
- One procedure at a time: `Parameters` cannot be set on `table:*`. `Alias` and `DataFields` cannot be set with it.
- When the report reads the procedure, the saved data is left out.

### Fields (Verify Database)

`DataFields` on `set table:<alias>` makes the table's fields the list given, as Verify Database does when the database has changed. It is given whole:

```json
{"set": "table:Invoices", "values": {"DataFields": [
  "InvoiceID", "CustomerID",
  {"Name": "Amount", "Type": "currency"},
  {"Name": "Region", "Type": "xsd:string", "Length": 42, "Unicode": true}
]}}
```

- A field is `{"Name", "Type", "Length", "Description", "Unicode"}`, or just its name when the table already has it. A field the table has keeps its type, length and other settings unless they are given.
- A field not in the list is removed. As with removing a table, the field objects and summaries that show it go with it: a warning lists them and names the formulas that no longer compile.
- A field whose `Type` or `Length` is given is changed to it; what uses it stays.
- `Type` is as `inspect` shows it (`xsd:string`, `xsd:long`, `xsd:decimal`, `currency`, `xsd:boolean`, `xsd:date`, `xsd:dateTime`, `xsd:time`, `persistentMemo`, `blob`, ...). Types a database field cannot have (`transientMemo`, `bitmap`, `unknown`, ...) are refused. `Length` is required for a string: in bytes with room for the end, as `inspect` shows it on a like field. Other types have a fixed length, and a memo's or blob's is set for it. A name has no braces.
- A field's precision is not set: the designer reads it from the database, and a changed type leaves it at 0.
- The list is also the fields' order. The change line lists the fields added, removed and changed, and `order changed`.
- One table at a time: `DataFields` cannot be set on `table:*`.
- **Refused** (use the designer): removing a field a table join is on; removing a field that a running total, group, shown summary, chart, cross-tab, text element, subreport link or subreport selection uses; removing a field when a chart or cross-tab uses a formula that would stop compiling; removing a field the report reads while its saved data would be kept.

Adding or changing a table, field or SQL Expression can leave the saved data out (see [Saved data](#saved-data)).

## SQL Expressions

`sqlexpression:<name>` is a SQL Expression field, `{%name}` in formulas and field objects. The database is not opened, so the type of its value is given:

```json
[
  {"add": "sqlexpression:cityUpper", "values": {"Text": "UPPER(\"Customers\".\"City\")", "Type": "xsd:string", "Length": 102}},
  {"add": "sqlexpression:daysSince", "values": {"Text": "DATEDIFF(day, \"Orders\".\"OrderDate\", GETDATE())", "Type": "xsd:long"}},
  {"add": "object:cityUpper1", "kind": "field", "section": "DetailSection1", "values": {"Field": "{%cityUpper}", "Left": 100, "Top": 0}},
  {"set": "sqlexpression:daysSince", "values": {"Name": "ageDays"}}
]
```

- `Text` is the SQL, in the database's dialect, and cannot be empty. It is not checked. The fields it names (`"Table"."Field"`, `Table.Field`, `[Table].[Field]`) are the fields it uses, and `inspect sqlexpression:<name>` lists them as `DatabaseFields`.
- A new one needs `Type`, and `Length` for a string, in the same form as [DataFields](#fields-verify-database). A copy (`"copy": "sqlexpression:<other>"`) takes them from the original.
- `Name` renames it, and the formulas that use it follow.
- One that a formula uses or an object shows cannot be removed: change what uses it first.
- A formula cannot be added with `Syntax` SQL: that is a SQL Expression.
- The outline lists them under `SQLExpressions`.

## Fonts

The report's font table lists each face its objects use, with a Windows family and pitch. Windows uses them to pick a stand-in where the face is not installed.

- `Family`: 0 any, 16 Roman, 32 Swiss, 48 Modern, 64 Script, 80 Decorative.
- `Pitch`: 0 default, 1 fixed, 2 variable.

`inspect font:` reads the table. `{"set": "font:Verdana", "values": {"Family": 32}}` changes a face. Only a face some object uses can be set.

Which font an object uses is set on the object: `FontColor.Font.Name`.

## Saved data

A report can keep the data it was last run with (the designer's Save Data with Report). RptKit never reads the database, so it cannot make that data again. When an edit leaves the saved data out of date, the save leaves it out, with a warning that says why. The report keeps Save Data with Report and its connections as they were, and shows data again once it is refreshed in the designer or run on the server. Turning `EnableSaveDataWithReport` off (in a report the designer saved) leaves the saved data out with no warning.

The saved data is kept through changes to layout and formatting, most formula, text and parameter changes, connection changes, adding fields, removing fields nothing uses, and a table, field or SQL Expression that nothing shows or uses yet. It is left out for:
- what makes the report read a new table, field or SQL Expression (a field object, a formula that is shown, a link, a sort or group on it), and a new type for a field the report reads;
- a formula the report uses that no longer compiles, or that uses itself, and a new type for a formula a subreport link is on;
- `AllowMultiValue` on a parameter with current values, and a parameter without current values that an edit puts to use: in a selection, a field or text object (itself or through formulas), a formula a group, sort, summary or running total reads, or a condition formula ("Some parameters are missing values"). A name in a comment or a string does not count, nor does a formula nothing shows;
- page header and footer sections taller than the page's printable height ("Page size overflow.");
- joins that differ, at the save, from the report's joins as it was opened, a command's new SQL, and new `Parameters` on a stored procedure the report reads;
- a group added or removed, or put on another field; a hierarchical group; named groups added or taken away, or another `UnspecifiedValuesType`; a group sort's change; a sort's or group's direction in a report with a chart;
- a new chart, removing a chart or cross-tab, a change to a formula a chart or cross-tab uses, removing a formula the report shows, and removing a summary the saved totals hold (Crystal Reports works the saved totals out again for these, which RptKit cannot do);
- a copied or new subreport in a section that shows, a new subreport link with `SubreportFieldName` (on some reports any new link), and removing a link whose parameter the subreport still uses;
- a change of `EnableAsyncQuery`, `EnableUseCaseInsensitiveSQLData` or `EnableUseIndexForSpeed`, and of `EnableSelectDistinctRecords` where it is saved (an edit turned back before the save keeps the data);
- an enabled alert whose formula has an error other than a syntax error (on most reports), or that uses a parameter without values.

Crystal Reports itself leaves the saved data out of some reports on every save, even without edits: a parameter the data was made with a value for has none now, a parameter without values is shown through a formula or used in a condition formula, or a report saved with totals and no records has a record selection that uses a string parameter. RptKit does the same, and its warning says "even without edits".

A parameter without values that the record or group selection already uses gets a null value, as Crystal Reports gives it when it opens a report with saved records (`inspect` shows `CurrentValues` `[null]` and `AllowNullValue` `true`). Such a parameter is not missing.

## Sessions (serve)

`rptkit serve` reads one JSON request per line on standard input, and answers each with one line of JSON on standard output.

| Request | Answer |
|---|---|
| `{"open": "<path>"}` | `ok`, `subreports`. Opening closes any report already open. |
| `{"inspect": "<target>" or null, "depth": n}` | `ok`, `result`. `null` gives the outline. It shows the report as edited so far. |
| `{"edit": [<edits>]}` | `ok`, `changes`, `warnings`, `errors` |
| `{"save": "<path>"}` | `ok`, `written`, `changes`, `warnings`, `errors` |
| `{"close": true}` | `ok` |

- Every request may carry an `id`, which the answer repeats.
- A request that cannot be read gets `{"ok": false, "error": "..."}`.
- An `edit` request is all or nothing. If any of its edits fails, the answer has `ok: false` and the errors. The session then goes back to the report as it was before that request, with the earlier accepted edits made again.
- `save` can be repeated. Saving over the opened file starts the session again from the saved file.
- The session keeps the report with its accepted edits made, so a request costs about the same however long the session is.
- An `inspect` of a target RptKit does not read gets `ok: false` and an `error`; one it reads in part gets the answer with a `note`.
- An inspect after an edit shows the report as it would be saved, so changes made at the save (connections, saved data) show already.

```
{"id": 1, "open": "report.rpt"}
{"id": 2, "inspect": "formula:coName", "depth": 1}
{"id": 3, "edit": [{"set": "formula:coName", "values": {"Text": "\"Example Co.\""}}]}
{"id": 4, "save": "out.rpt"}
{"id": 5, "close": true}
```

```
{"id":1,"ok":true,"subreports":["Usage"]}
{"id":2,"result":{"FormulaForm":"{@coName}","Text":"\"STS Electric\"", ...},"ok":true}
{"id":3,"ok":true,"changes":["formula coName: set Text"],"warnings":[],"errors":[]}
{"id":4,"written":true,"ok":true,"changes":[],"warnings":[],"errors":[]}
{"id":5,"ok":true}
```

## Saving

RptKit writes the report file itself.

- An edit changes only the records it touches. Every stream it does not change stays byte for byte as it was (its form, its encryption IVs, its compression). Streams that index others (the prompts, the pictures, the saved data's batches) are kept in step.
- Nothing is written when an edit fails. An output that is the input file is written beside it first, then moved into place; `new` never overwrites a file.
- Before writing, the save checks the page: page header and footer sections taller than the page's printable height leave the saved data out ("Page size overflow."), as Crystal Reports does. See [Saved data](#saved-data) for the rest.
- New records take the form Crystal Reports gives them.

**Reports the designer saved.** A report whose records are in the designer's form (one last saved by the Crystal Reports designer or the .NET SDK) is saved as the Crystal Reports .NET SDK 13.0.36.5040 saves it after the same edits, so the file matches the SDK's stream for stream:
- the SDK's version entry, save stamps and summary information;
- each formula's dependencies, string length and option bytes as the SDK works them out;
- the database field list as the SDK keeps it. A formula the report uses when it is opened gets its dependencies and their fields. A formula an edit leaves unused loses its dependencies, and a field nothing reads then goes. Changing a text or field object puts the database fields only it shows at the end of the list, and its formulas keep no dependencies. A formula first used by an edit gets its dependencies;
- picture storages keep their numbers, and objects stay on their guidelines;
- a report last saved by Crystal Reports XI or earlier takes the SDK's form of its records, database session and prompts;
- each chart's template as the SDK draws it on opening a report without saved data: the chart engine's sample values, the chart's series colors and its font sizes. A chart an edit changes also takes what the SDK writes into it: its size in its object's records and, from the Chart Expert's settings, the legend's place, a pie's legend layout and size, a transparent background and a 3D chart's view;
- with `EnableSaveDataWithReport` turned off, the saved data is left out as the SDK leaves it out.

What still differs from the SDK's file: values that change on every save (times, GUIDs, the editing time, bytes the SDK leaves uninitialized), printer settings that come from the printer driver, a chart's template where the SDK draws it from saved data (a report that keeps its saved data) or makes it again (a chart moved to another section or given another type), the fonts, axes and colors the SDK writes into the template of a chart an edit changes where they differ from the chart's settings (a chart RptKit added, say), a command's new SQL (the SDK moves the command to a connection of its own), and saved data a report keeps (the SDK writes it out again).

**Guidelines** are kept as they are, with the objects attached to them. An object an edit moves or resizes so that its attached edge, centre or baseline is no longer where it was is detached from that guideline, as the designer does when an object is dragged off one. Each detachment is listed as a change (`object Text1: detached from the guideline at x 8399, ...`). A report the designer saved keeps the object attached, as the SDK does. Guidelines cannot be inspected, added or removed through RptKit.

## Checking formulas

`rptkit checkformula` checks a formula without Crystal Reports, in well under a second. It follows the rules Crystal's own check applies, as far as they were measured, so a formula can be checked before an `edit` sets it; `edit` checks every formula it sets the same way. It agreed with Crystal Reports on every formula of the 68 sample reports and on about 99.9% of some 34,000 probe formulas, but probes written to find its gaps found more: see "Not checked" below.

```sh
./rptkit checkformula '<text>' [symbols.json] [--basic] [--context formula|condition|selection|customfunction]
./rptkit checkformula @formula.txt symbols.json
./rptkit checkformula --batch cases.jsonl     # one JSON object per line: text, syntax, context, symbols, id
./rptkit checkformulas <rpt>... [--all]        # every formula of the reports
```

It prints JSON:
- `ok`: no errors and no warnings, so Crystal Reports would accept the formula as far as the symbols tell; and the formula's value `type`;
- `errors` and `warnings`, each with `code`, `message` (Crystal's words), `offset`, `length`, `line`, `column` and `at` (the text it points at). A warning is a name the symbols do not know (a field, formula, parameter, function or variable): Crystal rejects that too, but the symbols file may be incomplete;
- `references`: the `fields`, `formulas`, `parameters`, `runningtotals`, `sqlexpressions`, `specialfields`, `functions`, `customfunctions` and `variables` the formula uses, spelled as the symbols file spells them.

Exit codes: 0 ok, 3 warnings only, 1 errors, 2 bad arguments. In batch mode, a line that is not a JSON case, or whose symbols file cannot be read, gives `{"id" (or "line"), "ok": false, "failed": "<reason>"}` and the batch goes on.

`checkformulas` needs no symbols file: it checks every formula of each report against that report's own fields, formulas, parameters, running totals and groups. It prints one JSON line for each formula with an error or a warning (every formula with `--all`): `file`, `scope`, `kind` (`formula`, `condition`, `selection:record`, `selection:group`), `name`, `syntax`, `ok`, `type`, `errors`, `warnings`, `text`; then one line per file with the counts. Exit codes: 0 all ok, 3 warnings only, 1 errors or a file that does not read, 2 bad arguments.

It checks the syntax (Crystal or Basic, custom functions in both), the built-in functions and their arguments, the types, variables, loops, and constant values Crystal rejects: a division by zero, a date out of range, a string that is not a number, a subscript out of range, and constant arguments out of a function's range (`DateAdd("x", ...)`, `MonthName(13)`, `Chr(-1)`, `Sqr(-1)`, `Roman(4000)`, `NthLargest(0, ...)` and the like). It stops at the first error, as Crystal does. In Basic syntax it also checks that the formula assigns `formula`, and that a variable declared without a type is assigned before it is used. A custom function may not use report fields, formulas, parameters, running totals, global or shared variables, or what belongs to a report while it prints (`PageNumber`, `RecordNumber`, `Previous`, `GroupName`, `WhilePrintingRecords`, ...).

The symbols file says what the formula may refer to. Every part is optional, and a part left out is not checked:

```json
{"fields": {"Orders.Amount": "xsd:decimal", "Customer.Name": "xsd:string", "Customer.Notes": "persistentMemo"},
 "formulas": [{"name": "total", "type": "xsd:decimal", "text": "Sum({Orders.Amount})", "syntax": "Crystal"}],
 "parameters": {"from": "xsd:date"}, "runningtotals": ["rt"], "sqlexpressions": [], "groups": ["{Customer.Name}", "{Orders.Date}, \"monthly\""],
 "alerts": ["Overdue"], "customfunctions": [{"name": "Tax", "text": "Function (NumberVar x) x * 0.2"},
   {"name": "Twice", "syntax": "Basic", "text": "Function Twice(x As Number) As Number\n  Twice = x * 2\nEnd Function"}]}
```

Types are as `inspect` shows them; a multi-value parameter is `"array:xsd:string"`. `formulas` (like the other parts) may also be a list of names or an object from name to type. With `groups`, a summary's group and `GroupName`'s field are checked, and the condition after a date group's field (`Sum ({Orders.Amount}, {Orders.Date}, "monthly")`) when the group gives one; with `alerts`, the names given to `IsAlertEnabled`, `IsAlertTriggered` and `AlertMessage`. A memo field cannot be summarized. With a formula's `text`, a summary of it or `Previous` of it is checked: a formula that uses no database field cannot be summarized, and one worked out while printing (it uses a summary, a running total, `PageNumber`, `Previous`, `WhilePrintingRecords`, a shared variable, ...) can be neither summarized nor asked for its previous value. A custom function's `text` is checked when a formula calls it ("There is an error in this custom function.").

Not checked, or not measured:
- the formatting functions (`CurrentFieldValue`, `DefaultAttribute`) and the cross-tab functions are only allowed in a condition formula; their use there is not checked further, and a condition formula's value type is not checked (Crystal's check does not either);
- a custom function's constant errors that show only with the arguments of a call (`x / 0` called as `f(1)`);
- how deeply Crystal Reports can nest a formula: it fails on some deeply nested formulas (about 2,000 additions in a row) that this check accepts;
- a number format given to `ToText` is checked only against the few formats measured;
- in Basic syntax, `If` and `Select` give no value, so their branches are not compared for type as Crystal's are.

## Limits

RptKit never reads the database and never draws a report: see a change in the Crystal Reports designer, or run it on the server. These are made in the designer; an edit that asks for one fails with an error ending `(use the Crystal Reports designer)`, and nothing is written.

- **Report logic:**
  - adding a group before, or removing a group before, one that has a Top N, group name or sort formula of its own or is sorted by a summary; removing a group that a text, chart or cross-tab elsewhere depends on;
  - a group's condition formulas; a group's field in specified order or hierarchical grouping; a sort's field once it is added;
  - a parameter's `DynamicPickList` (dynamic and cascading pick lists), `IsOptionalPrompt` once it is added, `DefaultValueSortOrder` and `DefaultValueDisplayType`; limits on time and date-time parameters and on a command's or stored procedure's parameter; a date limit set back to `null`; initial values of string and Boolean parameters, or more than one on a parameter that takes one; renaming a command's, stored procedure's or dynamic parameter;
  - a group sort on a summary the report does not have yet, or on another group's summary;
  - removing a running total that another running total's condition, a condition formula or a text object uses;
  - removing a formula that a condition formula, selection, sort, group, chart or text element uses; a new text that no longer reads the database for a formula a chart or cross-tab groups on.
- **Objects:**
  - a copy into another report or subreport, and a copy of a chart, a cross-tab or a cross-tab's cell;
  - pictures from EMF files and from WMF files without a placeable header; OLE objects other than pictures (a Word document, a spreadsheet, a package);
  - maps and OLAP grids: RptKit does not read them either, and the outline leaves them out with a `note:`;
  - moving a cross-tab to another section; removing a per-record picture, or a section that holds one;
  - a BLOB field inside a text; a group name field for a group with no group name record;
  - a Flash object's data bindings.
- **Charts:**
  - a new chart in the Group, Cross-Tab or OLAP layout, on a database field the report does not read yet, or a horizontal numeric-axis chart other than `NumericBar`;
  - `Type` through `chart:` (it is `ChartStyle.Type` on `object:`); a Group-layout chart made a `Histogram` from a type outside the bar family, `UserDefined`, the `Stock` subtypes and a `Gantt` chart on two fields; the template as a whole;
  - `chart:` properties other than the titles' `label` and `Visibility`, and in a report with saved records a title made to appear or go;
  - picture and texture fills, and highlights with a condition other than "is equal to";
  - the chart object's `Name` and the settings not listed under [Charts](#charts), and in a report with saved records its `Width`, `Height` and `Format.EnableSuppress`.
- **Cross-tabs:** see [Cross-tabs](#cross-tabs). Rows and columns cannot be in specified order or hierarchical.
- **Tables:** a new parameter in a command's SQL; a stored procedure's parameter made another report type (a Number made a String) and time parameters; indexes; the field removals refused under [Fields](#fields-verify-database) and the link changes refused under [Subreport links](#subreport-links).
- **Report settings:** `EnableSaveDataWithReport` turned on, or turned off in a report the designer did not save; `EnableSelectDistinctRecords` over a connection other than ODBC, JDBC or an OLE DB provider; `InitialReportPartName` in a report the designer saved; `DissociatePageSizeAndPrinterPaperSize` on a report with no page record; and, on a few reports, a settings record in a layout RptKit does not know (the error says so).
- **Guidelines** cannot be inspected, added, moved or removed. An object an edit moves off its guideline is detached from it, except in a report the designer saved (see [Saving](#saving)).
- **Lists:** a list is changed item by item or, for the lists named under [Property paths and values](#property-paths-and-values), given whole. Other lists cannot be made longer.
- **Database:** nothing is read from the database, so a new table's fields, a field's type and a SQL Expression's type are given by hand and not checked against it, and a field's precision is not set.
- **Saved data** that an edit leaves out of date is left out of the saved report (see [Saved data](#saved-data)). Swapping the names of two constant formulas when one uses the other does this too.

## Recipes

Change a label (find the paragraph and element with `inspect object:Text2 5`):
```json
{"set": "object:Text2", "values": {"Paragraphs[0].ParagraphElements[0].Text": "Invoice No.:"}}
```

Move, resize, restyle:
```json
{"set": "object:Total1", "values": {"Left": 7200, "Top": 0, "Width": 1440, "FontColor.Font.Bold": true, "FontColor.Color": "#C00000"}}
```

Hide an object or a section:
```json
[{"set": "object:Logo", "values": {"Format.EnableSuppress": true}},
 {"set": "section:PageHeaderSection2", "values": {"Format.EnableSuppress": true}}]
```

Number format:
```json
{"set": "object:Amount1", "values": {"FieldFormat.CommonFormat.EnableSystemDefault": false, "FieldFormat.NumericFormat.NDecimalPlaces": 0,
  "FieldFormat.NumericFormat.RoundingFormat": "Unit", "FieldFormat.NumericFormat.NegativeFormat": "Bracketed"}}
```

A new formula shown in the details:
```json
[{"add": "formula:taxed", "values": {"Text": "{Orders.Amount} * 1.06"}},
 {"add": "object:taxed1", "kind": "field", "section": "DetailSection1", "values": {"Field": "{@taxed}", "Left": 8000, "Top": 0, "Width": 1300, "Height": 220}}]
```

Suppress a field when it is zero, and shade every other detail row:
```json
[{"set": "object:Amount1", "values": {"Format.ConditionFormulas[EnableSuppress]": "{Orders.Amount} = 0"}},
 {"set": "section:DetailSection1", "values": {"Format.ConditionFormulas[BackgroundColor]": "if RecordNumber mod 2 = 0 then crSilver else crNoColor"}}]
```

A page number in the page footer:
```json
{"add": "object:PageNo", "kind": "field", "section": "PageFooterSection1", "values": {"Field": "PageNofM", "Left": 0, "Top": 0, "Width": 3000, "Height": 240}}
```

A pick list on an existing parameter:
```json
{"set": "parameter:Status", "values": {"Description": "Order status", "DefaultValues": [{"Value": "O", "Description": "Open"}, {"Value": "C", "Description": "Closed"}], "AllowCustomCurrentValues": false}}
```

A total for each group of group 1:
```json
{"add": "summary", "values": {"SummarizedField": "{Orders.Amount}", "Operation": "Sum", "Group": 1}}
```

A new section with a line:
```json
[{"add": "section:DetailSection2", "area": "DetailArea1", "values": {"Height": 120}},
 {"add": "object:Rule1", "kind": "line", "section": "DetailSection2", "values": {"Left": 0, "Top": 60, "Right": 10800, "Bottom": 60}}]
```

Record selection:
```json
{"set": "selection:record", "values": {"Text": "{Orders.Date} >= {?Start} and {Orders.Date} < {?End}"}}
```

Sort the records by amount, largest first, after the sorts they have; then group 1 on the customer instead:
```json
[{"add": "sort", "values": {"SortField": "{Orders.Amount}", "Direction": "DescendingOrder"}},
 {"set": "group:1", "values": {"ConditionField": "{Customer.Name}"}}]
```

Landscape A4 with half-inch margins:
```json
{"set": "printoptions", "values": {"PaperSize": "PaperA4", "PaperOrientation": "Landscape", "PageMargins.Left": 720, "PageMargins.Right": 720, "PageMargins.Top": 720, "PageMargins.Bottom": 720}}
```

A barcode (the designer's Change to Barcode: a formula with the barcode functions, shown in a barcode font that must be installed where the report prints):
```json
[{"add": "formula:Barcode", "values": {"Text": "BarcodeC39ASCII({Orders.Order ID})"}},
 {"add": "object:Barcode1", "kind": "field", "section": "DetailSection1", "values": {"Field": "{@Barcode}", "Left": 6000, "Top": 0, "Width": 3000, "Height": 400,
   "FontColor.Font.Name": "BC C39 3 to 1 Medium", "FontColor.Font.Size": 20}}]
```

A field with its heading, a rounded box, a link and a tooltip:
```json
[{"add": "object:Amount1", "kind": "field", "section": "DetailSection1", "values": {"Field": "{Orders.Amount}", "Left": 6000, "Top": 0, "Width": 1440, "Height": 220}},
 {"add": "object:AmountHeading", "kind": "fieldheading", "section": "PageHeaderSection1", "values": {"FieldObjectName": "Amount1", "Left": 6000, "Top": 0, "Width": 1440, "Height": 220}},
 {"add": "object:Frame", "kind": "box", "section": "ReportHeaderSection1", "values": {"Left": 0, "Top": 0, "Right": 4000, "Bottom": 500, "CornerEllipseWidth": 200, "CornerEllipseHeight": 200}},
 {"set": "object:Customer1", "values": {"Format.HyperlinkType": "Website", "Format.HyperlinkText": "https://example.com", "Format.ToolTipText": "Open the site"}}]
```

Chart title, series colour, value labels:
```json
[{"set": "chart:Graph1", "values": {"root/title|label": "Monthly usage", "Template:STDDRAW_COLORINSTREC@LOOK_VARISERCOLORS#0.Color": "#1F6FB4"}},
 {"set": "designer:Graph1", "values": {"DataLabels": "showValue"}}]
```

## Edit details

What each kind of edit takes, in full. Everything here works in the main report and in subreports unless it says otherwise.

#### Objects, sections and areas (`set`)

- **object:** `Name`, `Left`, `Top`, `Width`, `Height`; `Format.*` (suppress, alignment, keep together, close at page break, can grow, hyperlink, rotation, CSS class, tool tip, repeat on horizontal pages); `Border.*`; `FontColor.Color` and `FontColor.Font.*`; field formats (`FieldFormat.CommonFormat`, `NumericFormat`, `BooleanFormat`, `DateFormat`, `TimeFormat`, `DateTimeFormat`, `StringFormat`); lines and boxes (`Right`, `Bottom`, `EndSectionName`, `LineThickness`, `LineColor`, `LineStyle`, `FillColor`, corners, `EnableExtendToBottomOfSection`, `AlwaysCloseBorder`); text objects (`Text`, which also takes out the fields a text holds, leaving the formulas only they used as formulas nothing uses; `Paragraphs` as a whole, of text with paragraph and element settings, where neighbouring runs that read the same become one; `Paragraphs[i]` alignment, indents and spacing, reading order, font colour, `ParagraphElements[j].Text`, `.CharacterSpacing`, `.FontColor`), `EnableSuppressIfDuplicated`, `SuppressEmbeddedFieldBlankLines`, `MaxNumberOfLines`. `Left`, `Top`, `Right` and `Bottom` take any size up to 2147483647 twips.
- **DataSource** changes the field a field object shows, as dropping a field on it does in the designer: the object keeps its name, place, font, border and formats (each type's formats are kept apart, so a number's settings come back if it shows a number again). Any field a new field object takes can be given; a database field the report does not read yet is read from then on. A summary field goes only where the summary can be (its group's header or footer, or the report header or footer), a group name field only to its group's sections, and a BLOB field needs a BLOB field object (remove the object and add one). The SDK refuses this change ("Cannot change the data source of field objects.").
- **Section** moves an object other than a cross-tab to another section of its report: it goes last there, keeps `Left` and `Top`, leaves any guideline it was attached to, and the section grows to hold it. A line or box takes its end section with it (or `EndSectionName`); a chart goes to a report or group header or footer, and draws the records of its new section's group. A group name field goes only to its group's header or footer, and a summary field not to a page header, page footer or detail section. A picture or Flash object of width or height 0 is refused.
- **section:** `Height` (not below what its objects reach), `Name`, `Format.*` (the Section Expert), and `Index` (see below).
- **area:** `Name`, `Format.*`, a group's `EnableKeepGroupTogether` and `EnableRepeatGroupHeader`, the detail area's multiple columns.
- **Condition formulas** on all of these: `<path>.ConditionFormulas[<name>]`, text or `{"Text", "Syntax": "Basic"}`; `null` or `""` removes one. A new one is named `-<hook>-<n>` and goes after the report's last formula.

#### Adding, copying and removing objects and sections

- **add object:** `text` (with its words as `Text`), `field`, `fieldheading` (`FieldObjectName`), `box` and `line` (`EndSectionName` makes one that runs into a later section, which grows to hold its bottom). The object goes last in its section at 0, 0, 1440 x 200 unless the values say otherwise, the other values are set as `set` sets them, and the section grows to hold it (a border's room included). A summary must sit in its group's header or footer, or in the report's.
- **A field object's `Field`:** a formula `{@x}`, parameter `{?x}`, running total `{#x}`, summary as `inspect` names it (`Sum of @x`), special field as a bare name (`PageNumber`, `PageNofM`; not `FileName`), a database field `{Table.Field}` (one the report does not use yet joins its field list, and the saved data is left out), or a group name field as the outline names it (`GroupName ({Table.Field})`, `GroupName ({@f}, "monthly")`), which goes only in its group's header or footer. A date group's condition is part of the name, `daily` and `by AMPM` included, and `GroupName ({field})` alone names the first group on the field.
- **add object `picture`** from an image file (`"file"`: PNG, JPEG, BMP, GIF, TIFF, or a WMF file with a placeable header), kept in the report as Crystal Reports keeps it (a BMP or WMF file as it is, any other image as a 24-bit bitmap). Its size is the image's at its own resolution (96 dots per inch when the file gives none; a WMF file's bounding box) unless `Width` and `Height` say otherwise. A BLOB field is added as a `field` (`{Table.Field}` of a blob field): a BLOB field object, an inch square, with a placeholder picture; a blob field the report does not use yet is added to its fields, and the saved data is left out.
- **pictures:** `PictureFormat.LeftCropping`, `TopCropping`, `RightCropping`, `BottomCropping` (twips, not negative; the size stays), `GraphicLocationFormula` (a text formula, checked as condition formulas are; `null` or `""` removes it). A BLOB field object has neither.
- **add object `flash`** from a Flash movie (`"file"`, a whole .swf file) with `"picture"` (a PNG, JPEG, GIF, BMP or TIFF file, kept as a 24-bit bitmap), two inches square unless `Width` and `Height` say otherwise. A movie of a header alone is refused. Removing and copying a Flash object take and give the movie and its picture too. It takes the settings of any object (`Left`, `Top`, `Width`, `Height`, `Format.*`, `Border.*`); it has no cropping or `GraphicLocationFormula`. Its `inspect` gives `SwfURL` as `null`.
- **add object with `copy`:** a text, field, field heading, line, box, picture with an embedded image (the copy has an image of its own), Flash object or BLOB field object of the same report or subreport, into its own section or the one given; and a subreport object of the main report, which becomes a subreport of its own (`"subreport"` names it; its tables, formulas, layout, charts, pictures, Flash movies, parameters and prompts are the original's). A copy of a picture is not cropped. The copy gets condition formulas of its own (copies of the source's); a copied line or box lies in the one section it is put in.
- **add object `subreport`:** the file's main report becomes `Subdocument <n>` (one more than the highest there is): its Contents, QESession, PromptManager, chart and BLOB streams and its pictures' embeddings, without its saved data, printer settings or subreports. Its page header and footer sections go last in its report header and footer areas, as `ReportHeaderSection<k>` and `ReportFooterSection<k>` (the first free k), and the page area pair goes. Its font records take the family and pitch the report already has for the face, the pictures in the moved sections have their scales worked out again, it is stamped as imported now, and its commands keep their GUIDs. Checked against the runtime's import of blank and grouped reports, a stored procedure with a parameter, page header and footer sections of their own names, pictures, a report with a subreport, and one file imported twice, into sections 220 to 1100 twips high; and run against a database, with charts in the subreport retyped and added.
- **remove object:** text, field (its field headings go with it), field heading, line, box, a picture with an embedded image (the image goes with it), a BLOB field object, a Flash object, a chart, a cross-tab, and a subreport object of the main report (the subreport goes with it: its storage, its entry in the report's list and its parameters). The condition formulas that only the removed objects used go too, and the later ones are renumbered. A chart or cross-tab goes with the hidden order formulas and group name records of its fields, the summaries only it uses (a cross-tab's cells), the cross-tab's "No Summarized Fields" formula with the last cross-tab, and a chart's template. Removing a subreport whose link made a parameter that its formulas still use, and that has a link selecting on a formula, is refused.
- **add object `chart`:** see [New charts](#new-charts). The chart gets the records Crystal Reports gives a new chart: the hidden order formula and group name record of each field, and the type's default template in a new `CHART` stream, whose number its designer record holds.
- **add section** (`area`, optional `index`, `Height` and `Format.*` values; a section added without a name is named after its area, `<area>Section<n>`), **move section** (`set section:<name>` `Index`, from 0, within its area; one past the end or below 0 puts it last; charts and cross-tabs move with it) and **remove section** (with the objects it holds, the subreports, charts and cross-tabs among them, and the headings elsewhere of its fields; not the last of its area). A line or box that ended in it ends at the bottom of the section before it. When an area is left with one section, that section's new page before and after, reset page number after and print at bottom of page move to the area.

#### Formulas, selections, sorts, groups and parameters

- **formula:** `set` `Text`, `Syntax`, `FormulaNullTreatment` and `Name` (a rename: every formula text, dependency, field object, text element, summary, sort, group and link that refers to it follows; words that only look like a reference, such as a text object's `@name`, stay, and a reference in another case is not followed, with a warning); `add` (default text `" "`); `remove`, which also removes the field objects that show it (one warning names them) and takes them off their guidelines; the formulas that used it stop compiling, with a warning for each. A formula's type, length and dependencies, and those of the formulas that use it, come from the formula checker. A formula that no longer compiles is set, with a warning.
- A new text of another type for a formula a Sum, Average (and the like) summary or running total is on turns it into a Count. Removing a formula also removes the summaries of it and the objects that show them (one warning lists them); a running total on it refuses the removal.
- **selection:** `set selection:record`, `selection:group`, `selection:saveddata` `Text`. A database field the report does not read yet is read from then on.
- **sort:<n>:** `Direction` (`AscendingOrder`, `DescendingOrder`). `add sort` (last) or `add sort:<n>` (in that place) takes `SortField` and `Direction` (ascending when left out); `remove sort:<n>`. A field already sorted on or grouped on gives "The sorting already exists"; a parameter, memo, BLOB, summary, running total, special field or a formula that is not worked out record by record gives "Cannot sort on the field." A database field the report does not read yet is read from then on.
- **add group[:<n>]:** `ConditionField` and `Sort.Direction` (`AscendingOrder` or `DescendingOrder`), as the Group Expert adds one. It is refused on a parameter, memo, BLOB or a formula that is not worked out record by record ("Cannot group on the given group condition field."), on a field already grouped on ("The grouping already exists."), and before a group that has a Top N, group name or sort formula of its own, or is sorted by a summary.
- **group:<n>:** `ConditionField` changes the field the group is on, keeping its sort, options and sections. A record sort on that field goes, as in the designer. It is refused on a parameter, memo, BLOB or a formula that is not worked out record by record ("Cannot group on the given group condition field."), and on a group in specified order or hierarchical. The group's order formula and name record are written again for the new field, a formula it no longer uses loses its dependencies, and a database field it no longer reads goes, as in the designer. Formulas that summarize or name the old group (`Sum ({x}, {old})`, `GroupName ({old})`) stop compiling, with a warning for each; change them to the new field first when a text object shows one (see the save below). The saved data goes. It also takes `Sort.Direction` (the same two, `NoSort` and `SpecifiedOrder`), the named groups (`Options.SpecifiedValueFilters`, whole or one by one, `Options.UnspecifiedValuesType`, `Options.UnspecifiedValuesName`) and hierarchical grouping (`Options.HierarchicalOptions.ParentIDField`, `.GroupIndent`, or `null`). The group's order formula is written again from its named groups.
- **group:<n> `Options.DateCondition`:** the byte after the field's index in the group's 229: 0 (daily) to 11 (by AM/PM) on a date-time field, 0 to 7 on a date field, and from by second (0 to 3) on a time field. Nothing else changes: the summaries, name field and text elements name the group by number. Byte for byte what the runtime's GroupController.Modify writes.
- **parameter:**
  - `Description`, `EditMask` and `AllowNullValue` (string parameters; on the others they are taken and change nothing), `AllowCustomCurrentValues`, `AllowMultiValue`, `ValueRangeKind`, `Name` (formula texts, dependencies, field objects and text elements follow).
  - `Type` (`xsd:decimal`, `currency`, `xsd:boolean`, `xsd:date`, `xsd:string`, `xsd:dateTime`, `xsd:time`). A date's initial values become the date at midnight, or midnight; a number's become text (`3.0`). Default values and limits the new type keeps are converted: a number's become text (`1.5`), a date, time or date-time keeps its date, its time or both (a time's date is 1970-01-01, a date's time midnight), the pick list keeps its order, and a limit not set stays unset. A type the default values, limits or current values cannot take is refused. The formulas that no longer compile lose their dependencies.
  - `DefaultValues` (number, currency, string, Boolean, date, time and date-time parameters; a date, time or date-time list is sorted by value), `MinimumValue` and `MaximumValue` (number, currency, string and date parameters, checked against each other, the default values and the current values), `InitialValues` (number, currency, date, time and date-time parameters; a `Description` is not kept).
  - Each changes both the parameter and its prompt. A command's or stored procedure's parameter takes no `MinimumValue` or `MaximumValue`, nor `DefaultValues` when its prompt spells its name otherwise than the command does.
  - `add` writes the parameter record (over its field record), counts it in the field block, takes the id after every parameter id of the report and its subreports, and adds its Parameter MetaObject and prompt group to the PromptManager's three segments, making the PromptManager and its Contents index when the report has none; then sets the values as `set` does. `remove` refuses a parameter the save would find in use, takes the records and MetaObjects away, numbers the segments' ids again and drops an empty PromptManager. Both are byte for byte what the runtime's ParameterFieldController writes, but for the new GUIDs.
- **summary:** `add` (with the field object that shows it, placed in the group's footer; a database field the report does not use yet joins its field list), `set` (`Operation`, `OperationParameter`, the fields, `Group`), `remove` (with the field objects and the group sort on it; the group goes back to ascending order).
- **runningtotal:** `add` (also with `copy`), `set` (every property, conditions on a field, a group or a formula), `Name` (every formula, field object and summary that uses it follows), `remove` (with the field objects that show it and its condition formulas; the formulas that used it stop compiling, with a warning).
- **groupsort:<n>:** `Direction`, `SortField` (the group's field, or a summary of this group), `NIndividualGroups`, `DiscardOthers`, `NotInTopBottomName`, `WithTies`, `PercentageValue` and `ConditionFormulas[Count]`, with range checks.
- **sqlexpression:** `add` (also with `copy`), `set` (`Name`, `Text`, `Type`, `Length`), `remove` (refused while a formula or object uses it). The fields its SQL names are listed in the file; a field object can show one (`{%name}`).
- **alert:** `add` (also with `copy` from another alert: its message, formulas and `Enabled`, then the values given; `alert:<name>` is one of the same report, `subreport:<Name>/alert:<name>` one of a subreport), `set` (`Name`, `Enabled`, `Message`, `Condition`, `MessageFormula`), `remove`. At the save, a database field an enabled alert's formulas read that the report does not use yet joins its field list. A formula that has an error is warned about where it is given (not again in a copy).

#### Report settings and custom functions (main report)

- **options:** every property `inspect options` lists. The file keeps the report options flags, `ZoomMode`, `SuppressPrintingIfNoRecords`, `ShowAllHeadersOnDrillDown`, `EnableSaveSummariesWithReport` and `InitialReportPartName`; the rest are taken and not saved, as Crystal Reports takes them. In a report the designer saved, `EnableSaveDataWithReport` can be turned off: the save leaves the saved data out. `EnableSelectDistinctRecords` is taken and not saved in a report that reads a command; in one that reads no table or only tables over ODBC, JDBC or an OLE DB provider, it is saved.
- **printoptions:** `PageMargins.Left`, `.Right`, `.Top`, `.Bottom`, `PaperSize`, `PaperOrientation`, `PrinterDuplex`, `DissociatePageSizeAndPrinterPaperSize`; `PaperSource`, `ContentWidth`, `ContentHeight`, `DriverName` and `PortName` are taken and not saved. A value equal to the current one changes nothing; any other one also writes the margins left to the printer as 360, the paper's length and width, and a named printer as no printer. Printer settings a designer saved with no printer stay where they are, and only the orientation, paper size and duplex set change in them. With no page record, `ContentWidth` and `ContentHeight` follow the paper size and orientation.
- **summaryinfo:** `Title`, `Subject`, `Author`, `Keywords`, `Comments` (a number or `true` as its text, a list or object as its JSON text); `IsSavingWithPreview` is taken and not saved.
- **customfunction:** `add` (`Text`, `Syntax`, `FormulaNullTreatment`, `LinkedURI`, `Version`; also with `copy` from another custom function), `set` (the same), `remove` (the formulas that call it stay as they are). `Version` is taken and not saved; `Connected` cannot be set, and `SQL` syntax is refused. A name uses letters, digits and the underscore, does not start with a digit, and is not a keyword, function or special field of the formula languages. A formula that calls one is checked against its text and parameters.

#### Connections, locations, joins and subreport links

- **table:** `set table:<alias>`, `table:*` and `subreport:<Name>/table:*`: `ConnectionInfo.Attributes[<name>]` (existing and new properties; `Server Name`, `PreQEServerName`, `Database DLL`, `Server Type` set the connection's own strings), `ConnectionInfo.UserName`, `ConnectionInfo.Password`, `Description`, the location (`Name`, `QualifiedName`), a command's `CommandText` (only its text changes in the file, so a service that logs on table by table still connects), and a stored procedure's `Parameters` (its parameter records, then the report parameters and prompts, as the runtime writes them when it adds the procedure; checked against the runtime's own adds and location changes, and run against a database). A connection is changed at the save, only when every table on it gets the same change. A password is listed as a change and never stored: a connection without a `Password` property gets one with no value.
- **link:** `set link:<n>` (`JoinOperator`, `EnforceJoin`, `FieldLinks` as a list, `FieldLinks[i].LinkOperator`, `.FromField`, `.ToField`), `add link`, `remove link:<n>`. The joins are numbered lowest record id first. A field is taken by its name in the join's own table, and a `FieldLinks` list given keeps the join's other field links.
- **subreportlink:** `add subreportlink:<subreport>` with `MainReportFieldName` (a formula, parameter or database field the main report reads), and `SubreportFieldName` (a formula, parameter or database field of the subreport; a field it does not read yet is read from then on) or `LinkedParameterName`; `remove subreportlink:<subreport>/<n>`; `set` `SubreportFieldName`. The `Pm-` parameter, its prompt, the link and the record selection are written as Crystal Reports writes them (a formula evaluated while printing is selected on in the group selection). Removing a link takes its clause out of the selection's top `And` chain; a clause inside an `Or` or `If` stays, and a selection that no longer compiles is left as it is, with a "still uses" warning.

#### How it was tested

Each kind of edit was made on about 980 report files (designer-saved and Crystal-written, with charts, cross-tabs, subreports, pictures, Flash objects and saved data, plus reports held out from the tuning) both by RptKit and by SAP's Crystal Reports for Eclipse 12.2 runtime, and the two outputs were compared: the messages, every value read back, the records written, and the rendered pages. Of 11,090 edit cases, the 9,531 RptKit makes matched in every check in 95.5%; most of the rest differ in ways that read the same (the order or numbering of records Crystal writes afresh on each save). The edits RptKit refuses are those Crystal reworks in ways that were not matched, and are listed under [Limits](#limits). Open an important report in the designer, or run it on the server, before relying on it.

## Looking inside the file

Reading a report:

```
rptkit inspect-all <rpt> [<depth>]          the outline and every target
rptkit check <rpt>...                       decode, read and check the formulas of each file, one line each
rptkit streams <rpt>                        each stream, its stored and decoded size
rptkit records <rpt> [<stream> [<out.bin>]] a stream's records as a tree (Contents by default), or its plaintext to a file
rptkit saveddata <rpt> [--values]           the saved data: its batches of records and formula values, the memo values, the totals
```

- A file RptKit cannot read fully, such as a damaged one, gives one `error:` line naming the stream, and no output.
- `saveddata` prints JSON: for the main report and each subreport, each saved-data stream with its batches (`offset`, `length`, `plainSize`, `batchKind`, `rows`, `rowSize`, `capacity`, `number`), the number of memo values (their text with `--values`), and `rows`, the saved records. `TotallerStream` shows as `sealed`. It exits 3 when a stream has bytes after its last batch that do not decode.
- `check` exits 1 when a file does not read. A formula with an error is counted in its line but does not fail it: a report can hold a broken formula.

The file itself:

```
rptkit info <rpt>...                 container and stream summary (JSON; one line per file when several)
rptkit dump <rpt> [<stream>]         the record trees as JSON, bodies in hex
rptkit decrypt <rpt> <outdir>        every stream's plaintext (or stored bytes) to files, with index.txt
rptkit roundtrip <in.rpt> <out.rpt> [--fresh-iv] [--level N] [--keep-zlib] [--rebuild-tree] [--sector 512|4096] [--only <stream>]
rptkit get <rpt> <stream> <file>     a stream's stored bytes
rptkit put <in.rpt> <stream> <file> <out.rpt>   replace or add a stream's stored bytes
```

- Stream paths are as `info` lists them, such as `Contents` or `Subdocument 1/Contents`. Names compare without regard to case, as in any compound file.
- `roundtrip` decodes every stream to records and encodes it back. It then reads the output and checks it stream by stream; it exits 1 on any difference.
  - By default it keeps each stream's IVs and compresses at the zlib level that reproduces the stored bytes, so every stream comes out byte for byte as it was.
  - `--fresh-iv` draws new IVs. `--level N` compresses at level N.
  - `--sector 4096` writes a version 4 file. Crystal Reports' Java runtime does not open those, so it warns and exits 3.
- What it decodes: `Contents`, `DataSourceManager`, `ReportParametersStream`, `AnalysisGridsStream`, `ViewInformationStream`, `DynamicGraphicIndexStream`, `QESession`, `CHART`, `PromptManager`, `ReportInfo`, the picture and Flash streams `FlashObject`, `zlibBLOB` and `DynamicGraphicValueStream`, and the saved data's `SavedRecordsStream`, `FormulaRecordsStream` and `MemoValuesStream`.
  - The saved data is in batches of at most 1,000 rows, each compressed and encrypted on its own. The IV is not stored: it is the batch's own shape, four 32-bit words (rows the batch can hold, rows in it, row size, its number), and the memo values' is (values, 12 x values, 12, 0). `DataSourceManager` indexes the batches; a batch that changes size is indexed again.
- What it keeps as stored bytes:
  - `TotallerStream`, the saved totals. It is encrypted with the main key like the other saved-data streams, but from one fixed IV that is not known yet: its first 16 bytes cannot be read, so it cannot be inflated. This is why RptKit cannot work saved totals out again.
  - `SummaryInformation`, `ConstantRecordsStream` and the OLE `Embedding` streams. Crystal does not encrypt these.
- `put` refuses an empty name, a name over 31 characters or with `/ \ : !`, a missing storage, and a storage as the target (exit 2).
- Exit codes: 0 done, 1 failed, 2 bad arguments, 3 done with warnings.

## Working method for agents

1. Run `inspect <report>` and read the outline. Every target comes from it.
2. Run `inspect <target>` on each part you will change, to see its exact property names and current values. Increase the depth to see nested settings.
3. Check each formula with `checkformula` before an edit sets it.
4. Write all the edits as one JSON list and run `edit <report> edits.json <new file>`. Write to a new file, not over the original, until the result is checked.
5. Read every output line. On `nothing written`, fix the edits the errors name and run the whole list again. Read the warnings too: a saved-data warning means the report shows data again only once it is refreshed.
6. Check the result: `inspect` the new file to read back what changed, and `checkformulas` it to see that every formula still compiles.
7. For many small steps, use `serve`: it skips the startup time, and each `edit` request is all or nothing.
8. Tell the user what changed and what to look at in the Crystal Reports designer or on the server, and which edits were refused as designer-only.
