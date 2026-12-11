# RptKit

Reads and edits Crystal Reports `.rpt` files directly. The edits are JSON. RptKit was built so that an LLM agent, or any program, can change a report without the Crystal Reports designer: it opens a report, makes the edits, and saves a file for the designer or the report server to open.

It is one Java program on its own code. It reads and writes the file itself, and needs no Crystal Reports installation, no SAP jars, no database and no network. It never draws a report: a change is checked by reading it back, and seen in the designer or on the server.

```sh
./rptkit inspect report.rpt                  # the report's outline, as JSON
./rptkit inspect report.rpt object:Text1     # one part's properties
./rptkit edit report.rpt edits.json out.rpt  # make a list of edits and save
./rptkit checkformula '{Orders.Amount} * 2'  # check a formula before an edit sets it
./rptkit serve                               # a session: one JSON request per line on stdin
./rptkit new blank.rpt                       # start a new, blank report
```

On Windows the command is `rptkit.cmd`.

`edits.json`:

```json
[
  {"set": "object:Text1", "values": {"Left": 500, "FontColor.Font.Bold": true, "FontColor.Color": "#003399"}},
  {"set": "formula:coName", "values": {"Text": "\"Example Co.\""}},
  {"add": "object:Total", "kind": "field", "section": "DetailSection1", "values": {"Field": "{@total}", "Left": 6000, "Width": 1500, "Height": 220}},
  {"remove": "object:Text22"}
]
```

`edit` writes nothing if any edit fails, so a file is never half-edited. An edit RptKit cannot make is an error that ends `(use the Crystal Reports designer)`.

## Documentation

- [API.md](API.md) is the full reference: targets, property paths and values, every edit, charts, tables, saved data, the session protocol and the limits.
- [CLAUDE.md](CLAUDE.md) is a short guide for an agent working with or on RptKit.

## Setup

### From a release (Windows or Linux)

1. From the Releases page, download `rptkit-<version>-windows-x64.zip` or `rptkit-<version>-linux-x64.tar.gz`.
2. Unpack it anywhere.
3. Run `rptkit.cmd help` (Windows) or `./rptkit help` (Linux).

A Java runtime is included, so nothing else needs installing.

To check it works on your machine, run the smoke test. It prints `PASS`.
- Windows: `powershell -ExecutionPolicy Bypass -File test\smoke.ps1`
- Linux: `test/smoke.sh`

### From source

You need a **JDK 11 or later.** The scripts use, in order: a JDK in `./jdk`, then `JAVA_HOME`, then `java` and `javac` on the PATH.

```sh
./rptkit help       # Windows: rptkit.cmd help
test/smoke.sh       # Windows: powershell -ExecutionPolicy Bypass -File test\smoke.ps1
```

On Linux, `rptkit` compiles itself on its first run and again whenever a source file changes. On Windows, `rptkit.cmd` compiles on its first run only: run `compile.cmd` after updating the sources. `compile` (Windows: `compile.cmd`) does the step on its own, into `build/classes`.

## What it can change

- **Objects:** text (with fields inside it), fields, field headings, lines, boxes, pictures, BLOB fields and Flash objects: their position, size, fonts, colors, borders, formats and suppression. They can be added, copied, moved to another section (charts too), renamed and removed; subreports can be imported from a report file or made empty, and subreport objects copied and removed.
- **Sections and areas:** height, name, order and their Section Expert settings. Sections can be added and removed.
- **Formulas and selection:** formulas, custom functions, and the record, group and saved data selection formulas. Formulas, parameters and running totals can be renamed, and what uses them follows.
- **Formatting formulas:** the designer's x+2 buttons, on objects, sections and areas.
- **Report logic:** parameters (added, removed, their settings and pick list), running totals, summaries, alerts, record sorts (added, removed, their direction), group sorts and Top N, a group's field, direction and date condition, groups in specified order with named groups, hierarchical groups, and adding and removing groups.
- **Cross-tabs:** their style flags, rows' and columns' formats, and the objects in their cells.
- **Charts:** new ones in the Chart Expert's Advanced layout; an existing chart's type, subtype and direction; an existing Advanced-layout chart's fields and values, in a report or a subreport; color highlighting; titles and which show; single template records, such as one series' color; gradient fills; the Chart Expert settings that only the designer's chart record holds (data labels, legend position, label aliases and the like).
- **Tables:** where a table is and its connection, new connection properties, new tables, views, commands and stored procedures with their fields and parameters given by hand, a command's SQL, a stored procedure's parameters, a table's fields as Verify Database sets them, joins, SQL Expressions and subreport links.
- **Report settings:** report options, summary info, page setup and printer; the font table's families.

Made in the designer, not by RptKit (API.md lists them all under "Limits"):
- dynamic and cascading pick lists;
- new cross-tabs, and their rows, columns and summaries;
- a chart's fonts, legend, axes and other properties, Group-layout charts (other than a type of the same family), and picture fills;
- EMF pictures, OLE objects other than pictures, maps and OLAP grids;
- new command parameters, and anything read from the database;
- the designer's guidelines (an object an edit moves off one is detached from it, except in a report the designer saved).

## Saved data

RptKit never reads the database, so it cannot make a report's saved data again. When an edit leaves that data out of date (a new table or field the report shows, a new chart, a parameter without values put to use, and others), the report is saved without it, with a warning. It shows data again once it is refreshed in the designer or run on the server. API.md, "Saved data", has the list.

## How saving works

RptKit changes only the records an edit touches and writes every other part of the file back byte for byte: its form, its encryption and its compression. New records take the form Crystal Reports gives them.

A report last saved by the Crystal Reports designer or the .NET SDK is saved as the .NET SDK saves it after the same edits. API.md, "Saving", lists what still differs.

## Status

Early. What has been tested:
- **Platform:** Linux, on Java 17 and 21. The code is compiled for Java 11.
- **Edits:** each kind of edit was made on about 980 report files both by RptKit and by SAP's Crystal Reports for Eclipse 12.2 runtime, and the results compared (messages, every value read back, the records written, the rendered pages). Of 9,531 edits RptKit makes, 95.5% matched in every check.
- **Reading:** every sample report and over 1,000 reports RptKit wrote decode and read; every stream of the sample reports encodes back byte for byte.
- **Formulas:** the checker agreed with Crystal Reports on all 3,656 formulas of the sample reports, and on 99.99% of some 34,000 probe formulas.

Not yet checked:
- edited files opened in the Crystal Reports designer or run on a report server;
- the Windows release on Windows (the release workflow runs the smoke test on GitHub's Windows runner);
- macOS.

The only automated test is the smoke test in `test/`. It makes a blank report, edits it, reads the edits back, checks a formula, checks that a designer-only edit is refused, and runs a session. The sample reports used for the other tests belong to others, so they can't be shipped with RptKit.

Treat edited reports as drafts. Open the important ones in the designer before you rely on them.

## Repository layout

| Path | What it is |
|---|---|
| `rptkit`, `rptkit.cmd` | Run RptKit. In a source checkout they compile it first when needed. |
| `compile`, `compile.cmd` | Compile `src/` into `build/classes`, with the JDK only. |
| `package` | Builds the release archives into `dist/`. |
| `test/` | The smoke test, for a source checkout or an unpacked release. |
| `.github/workflows/release.yml` | Builds, tests and publishes a release when a version tag is pushed. |
| `src/rptkit/core/` | All of RptKit's code. CLAUDE.md says what each part does. |
| `API.md` | The reference. |
| `CLAUDE.md` | Notes for agents. |

`jdk/`, `build/` and `dist/` are made locally and are not in the repository.

## Making a release

Push a version tag:

```sh
git tag v0.1.0 && git push origin v0.1.0
```

The Release workflow then builds both archives on Linux, runs each archive's smoke test (on Windows with Windows PowerShell, and on Linux), and, if both pass, publishes the archives and a `SHA256SUMS` file as a GitHub release. Started by hand from the Actions tab, the workflow builds and tests without publishing.

`./package 0.1.0` builds the same archives locally into `dist/`:
- It needs an x64 Linux host with curl, tar, unzip and zip.
- The first time, it downloads the two pinned Eclipse Temurin JDKs into `build/jdks/` (about 400 MB) and checks their SHA-256. Later builds take seconds.
- Each archive holds `rptkit.jar`, the launcher, the docs, the smoke test and a Java runtime.

## Origin and credits

RptKit grew out of [RptToXml](https://github.com/TomHendy/RptToXml), a fork of [Aidan Ryan's RptToXml](https://github.com/ajryan/RptToXml), which was ported to C# from the [original VB project](http://code.google.com/p/rpttoxml/). Its first versions edited reports through SAP's Crystal Reports for Eclipse runtime. It now reads and writes the file with its own code. [majorsilence.crystal](https://github.com/majorsilence/majorsilence.crystal), a C# `.rpt` reader, was a guide to the file's container and cipher.

## License

MIT, as RptToXml is: see [LICENSE](LICENSE).

The release archives include a Java runtime built from Eclipse Temurin (OpenJDK). It is licensed under the GNU GPL v2 with the Classpath Exception, and its license files are in `jre/legal/`.
