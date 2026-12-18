# RptKit: notes for agents

RptKit edits Crystal Reports `.rpt` files through JSON edits. [API.md](API.md) is the full reference: targets, property paths, values, every edit, charts, tables, saved data, the session protocol and the limits. Read it before you write edits.

## Running it

- Run `./rptkit`, or `rptkit.cmd` on Windows.
  - In a release, it uses the bundled Java runtime in `jre/`.
  - In a source checkout, it needs a JDK 11+ in `./jdk`, `$JAVA_HOME` or the PATH. `./rptkit` compiles on first use and whenever a source changes; `rptkit.cmd` compiles on first use only, so run `compile.cmd` after updating the sources on Windows.
- It is one program on its own code (`src/rptkit/core`): no SAP jars, no Crystal runtime, no database, no network. It never draws a report, so there is no `pdf`.
- An edit RptKit cannot make is an error ending `(use the Crystal Reports designer)`, and nothing is written. Tell the user which edits those were: they are made in the designer.
- A command starts in well under a second. For many steps, use `rptkit serve`.
- `./rptkit checkformula '<text>' [symbols.json]` checks a formula: syntax, functions, types, and the names in the symbols file. Use it on a formula before an `edit` sets it. `./rptkit checkformulas <report.rpt>` checks every formula of a report against its own names. See "Checking formulas" in API.md.
- `rptkit new <out.rpt>` makes a blank report. It has no tables: add them with their connection and fields (`add table:<alias>`).
- `test/smoke.sh`, or `test\smoke.ps1` on Windows, checks that RptKit works on this machine.
- `RPT_DEBUG=1` prints stack traces.

## Changing a report

1. `./rptkit inspect report.rpt` gives the outline. Take every target from it, never from guesses.
2. `./rptkit inspect report.rpt <target> [depth]` shows the exact property names and values to set.
3. Check each formula you will set with `checkformula`.
4. Write all the edits as one JSON list and run `./rptkit edit report.rpt edits.json out.rpt`. Write to a new file; never overwrite the user's original unless they ask.
5. Read every line it prints.
   - On errors nothing is written: fix the edits named and run the whole list again.
   - Warnings mean the change was made but needs a look. A saved-data warning means the report shows data again only once it is refreshed in the designer or run on the server.
   - Exit codes: 0 done, 3 done with warnings, 1 errors, 2 bad arguments.
6. Check the result: `inspect` the new file to read the changed values back, and `checkformulas` it.
7. Tell the user what changed, which checks you ran, and what needs the Crystal Reports designer (the refused edits, and anything to look at there or on the server).

## Things that catch people out

- Positions and sizes are twips (1440 per inch). Colours are `"#RRGGBB"`. Enumerations are names as `inspect` shows them.
- A text object's words live in `Paragraphs[i].ParagraphElements[j].Text`. Inspect it at depth 5 to find them. `Text` replaces all of it and drops the fields it held; `Paragraphs` replaces all of it, with a field inside the text given as an element `{"Field": "{@x}"}`.
- A special field is a bare name (`PageNumber`, `PrintDate`), not `{PageNumber}`.
- A condition formula (an x+2 button) is `<path>.ConditionFormulas[<name>]`, such as `Format.ConditionFormulas[EnableSuppress]`. `inspect` lists the ones a part has.
- Groups are added (`add group` or `add group:<n>`, `ConditionField`), changed and removed (`remove group:<n>`; read the warnings); parameters are added (`add parameter`, `Type`), changed and removed (only when nothing uses them); record sorts are added (`add sort`, `SortField`), removed and changed. A group's field is its `ConditionField`, and a date group's day, month and the like its `Options.DateCondition`. A parameter's `DefaultValues` is given as a whole list. A top N sort is `groupsort:<group number>` and needs its summary to exist first.
- A group in specified order is `Sort.Direction` `SpecifiedOrder` with `Options.SpecifiedValueFilters`, a whole list of `{"Name", "Text"}` where `Text` is a Boolean condition on the group's field; a hierarchical group is `Options.HierarchicalOptions.ParentIDField` (and `.GroupIndent`), and its save drops the saved data.
- A cross-tab's own settings go through `CrossTabFormat...`, `CrossTabDefinition...`, `Rows[i]`, `Columns[i]`, and its cells are `object:<cross-tab>/<cell name>`.
- Removing a formula or table also removes what shows it: read the warnings.
- A field's number format is only saved with `FieldFormat.CommonFormat.EnableSystemDefault` set to `false`.
- A line must stay horizontal or vertical: change `Top` with `Bottom`, or `Left` with `Right`.
- A database image (BLOB) field is added with `"kind": "field"` and becomes a picture; a picture named per record is a picture's `GraphicLocationFormula`.
- A chart object's position and type (`ChartStyle.Type`, `.Subtype`, `.IsVertical`) are set through `object:<name>`, its titles and template through `chart:<name>`, and its Chart Expert settings through `designer:<name>`. A chart's fonts, legend and axes are the designer's; a type of another family takes a new chart's look, with a warning.
- A new chart is `"kind": "chart"` with `ChartDefinition.ConditionFields` and `ChartDefinition.DataFields` given as lists, in the Advanced layout, in a report or group header or footer.
- A chart title is hidden with `"<title region>|Visibility": "0"`, and an area filled with `"Template:Fill@LOOK_AREACOLORS#<n>": {"Type": "gradient", ...}` (see "Fills" in API.md).
- A connection is shared by every table on it, in the main report and subreports alike: set them all (`table:*` and `subreport:<Name>/table:*`).
- `Name` renames a formula, parameter or running total, and every formula, field, summary, group, link and chart that uses it follows. A command's, stored procedure's or dynamic parameter cannot be renamed.
- Moving or resizing an object that sits on a guideline detaches it from that guideline on save; the change list says so. A report the designer saved keeps it attached. Guidelines themselves cannot be edited.
- The database is never opened: a new table's `DataFields`, a field's type and a SQL Expression's `Type` are given by hand. `DataFields` on `set table:<alias>` is the whole list (Verify Database): fields left out are removed, with what used them.
- Adding or changing a table, field or SQL Expression, a new chart, and other edits can drop the report's saved data (a warning says so). See "Saved data" in API.md.
- RptKit keeps SQL Expressions apart from formulas, as `sqlexpression:<name>` (`{%name}`).
- A subreport's links are `subreportlink:<subreport>/<n>`, in the main report. A new link with `SubreportFieldName` makes a `Pm-` parameter and a record selection clause, and removing it takes both away: read the changes it lists.
- A copy of a subreport object (`"copy"`, with `"subreport"` naming the new subreport) is a subreport of its own. A new one (`"kind": "subreport"`) is a report file (`"file"`) imported, or an empty report; main report only.

## The code

All of it is the package `rptkit.core` and its subpackages, in `src/rptkit/core/`, compiled by `./compile` with the JDK and no classpath. It must use only the JDK (`java.base`, and `java.desktop` for pictures).

| Path | What it does |
|---|---|
| `Cfb.java`, `Crypto.java`, `Zlib.java`, `Tslv.java`, `Report.java`, `SavedCodec.java` | The codec. `Cfb` is the OLE compound file; `Crypto` the cipher and its keys; `Zlib` zlib; `Tslv` the record format and its tree; `Report` the codec for each kind of stream; `SavedCodec` the saved data's batches (records, formula values, memo values): the IV of each is its own shape, and `DataSourceManager` indexes them. `TotallerStream` stays as stored: it starts from one fixed IV that is not known. |
| `CoreMain.java`, `ModelCommands.java`, `SavedDataCommand.java` | The commands that look inside the file (`inspect-all`, `check`, `streams`, `records`, `saveddata`, `info`, `dump`, `decrypt`, `roundtrip`, `get`, `put`, `checkformula`, `checkformulas`). `Json.java` is the JSON value and printer they share. |
| `Inspect.java`, `LogicInspect.java`, `ChartInspect.java`, `CrossTabInspect.java`, `ReportSettings.java`, `Compact.java` | `inspect`'s views: the model as JSON; summaries, running totals, groups and group sorts; charts; cross-tabs; options, print options, summary info and fonts; a cross-tab's packed sizes. |
| `cli/` | `rptkit`'s command line: `Main` (the commands), `Targets` (which `inspect` targets RptKit reads), `Serve` (the session), `JsonOut` (inspect's JSON layout). |
| `model/` | The report model read from the records: `Source` (the codec's decoded streams and record trees; a stream that does not decode is an error), `ModelReader` and `Report`, `GroupRecord` (a group's record 229, read and written whole), `QeReader`, `QeTree` and `QeSession` (the data source: connections, tables, fields, links), `SavedDataRules` (where parameters are used). |
| `chart/` | Charts: `Charts` (a chart's records and template), `ChartView` (the `chart:` and `designer:` views), `ChartProps`, `Tf3` and `Tf3Spec` (the 3TF template), `ChartDraw` (the template as the runtime draws it without data, and the settings an edit of the chart writes into it). |
| `formula/` | The formula checker: `Lexer`, `CrystalParser`, `BasicParser`, `Checker`, `Fold` (constant values), `Builtins` and `BuiltinData`, `Symbols`, `Recurrence` (whether a formula can be summarized), `ReservedNames`, `SelectionText` (a record selection in Crystal's own layout), `FieldRefs`. `FormulaReport.java` checks every formula of a report. |
| `edit/` | The editor (`edit`, `new`): `EditCommand`, `Engine`, `Registry`, `Doc`, `Edit`, `Path`, `Val`, `JsonIn`, `Parts`, `Records`, `Bytes`, `Layered`, `QeCheck`, and the handlers below. |

Some streams are indexed by another. `Report.encode` keeps both in step when a segment changes its compressed size:
- in each storage, `Contents` holds the layout of the `PromptManager` beside it: record 365, four (offset, length) pairs;
- `DynamicGraphicIndexStream` holds the layout of `DynamicGraphicValueStream`: one record 125 per picture, ending in its inflated size, offset and length;
- `DataSourceManager`'s record 45 holds the layout of the saved data's batches: records 109 inside its body (masked with 0x6d when their flag is f8), one run per stream.

Editing:
- `edit/EditCommand.java` opens the report as a `Doc` (the codec's streams plus the model), runs the edits through `Engine`, then the save hooks and `SaveChecks` (page overflow), and encodes. Untouched streams stay byte for byte.
- Handlers register themselves: every class in `edit/` whose name ends in `Handlers` has `static void register(Registry)`, adding verbs (`set`/`add`/`remove` x target kind) and object or section property handlers, so a feature is a new file.
- `Doc.dropSavedData` drops the saved data with its warning; `Doc.saveHooks` and `Doc.state` hold work a feature does once at the save.
- A report in the designer's form is saved as the .NET SDK saves it: `SdkSave` (stamps, versions, summary information, formula dependencies and lengths, the database session and prompts of a report from Crystal Reports XI or earlier, the saved data left out when `EnableSaveDataWithReport` is turned off, and each chart drawn as the SDK draws it without data), `SdkUses` (formula and database field use, from the open through each edit) and `SdkDefaults` (what the SDK writes for new objects).
- To change a stream that is not records (`PromptManager` XML, a picture), replace `Segment.plain`. To change records, change them and set `Segment.edited`.
- An edit that cannot be made says so with an `EditError` whose message ends `(use the Crystal Reports designer)`, or `(use the Crystal Reports designer; <why>)`. Keep that wording: users and agents look for it.
- The handlers: `ObjectHandlers`, `TextHandlers`, `SectionHandlers`, `ConditionHandlers` (set), `ObjectMoveHandlers` (an object's `Section`), `ObjectAddHandlers`, `SectionAddHandlers`, `NewObjects`, `Templates`, `Placement` (add, copy, remove), `PictureParts`, `PictureHandlers`, `BlobParts`, `FlashParts`, `EmbeddingOrder` (the numbering of `Embedding N` storages), `NewDbFields`, `SubreportParts`, `SubreportImport` (a report file as a new subreport), `SectionMoveHandlers`, `GuidelineHandlers`, `FormulaHandlers`, `SortHandlers`, `GroupOptions`, `GroupDates` (a group's date condition), `GroupAddHandlers` and `GroupRemoveHandlers`, `ParameterHandlers`, `ParameterAddHandlers` (adding and removing parameters), `SummaryHandlers`, `RunningTotalHandlers`, `GroupSortHandlers`, `SqlExpressionHandlers`, `AlertHandlers`, `SettingsHandlers`, `CustomFunctionHandlers`, `Refs`, `Fx`, `DataHandlers` (connections, locations, joins, a command's SQL), `TableHandlers`, `ProcedureParts` (stored procedures' parameters), `LinkHandlers` (subreport links), `SubreportHandlers` (a subreport object's on-demand and caption settings), `ChartHandlers`, `ChartRegroup` (an existing chart's fields and values), `ChartFills`, `ChartNew` and `ChartTemplates` (new charts), `ChartParts` (removing a chart or cross-tab), `CrossTabHandlers`; `NewReport` and `BlankParts` (`new`); `SaveChecks`; `MissingValues` (the saved data a save leaves out for want of parameter values).

After a code change, run `./compile`, `test/smoke.sh`, then an `edit` and an `inspect` on a real report, before trusting it. `./package <version>` builds the release archives (see README.md, "Making a release").
