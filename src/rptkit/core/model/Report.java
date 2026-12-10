package rptkit.core.model;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A typed model of one report or subreport, read from its records by {@link ModelReader}.
 * Positions are twips; colours are Windows COLORREF values (0x00BBGGRR), -1 for none.
 */
public final class Report {
	public String name; // the file name, or the subreport's name
	public String storage = ""; // "" or "Subdocument N"
	public boolean designerForm; // records carry schema words (saved by the designer)
	public final List<Area> areas = new ArrayList<>();
	public final List<Formula> formulas = new ArrayList<>(); // every 119 in the field block, in order
	public final List<DbField> dbFields = new ArrayList<>();
	public final List<SpecialField> specials = new ArrayList<>();
	public final List<GroupNameField> groupNames = new ArrayList<>();
	public final List<Parameter> parameters = new ArrayList<>();
	public final List<Summary> summaries = new ArrayList<>();
	public final List<RunningTotal> runningTotals = new ArrayList<>();
	public final List<SqlExpression> sqlExpressions = new ArrayList<>();
	public final List<Group> groups = new ArrayList<>();
	public final List<Sort> sorts = new ArrayList<>();
	public final List<GroupSort> groupSorts = new ArrayList<>(); // 41s on a summary, in record order
	public final List<Table> tables = new ArrayList<>();
	public final List<Link> links = new ArrayList<>();
	public final List<CustomFunction> customFunctions = new ArrayList<>();
	public final List<Alert> alerts = new ArrayList<>(); // 336s in the report body
	public String recordSelection = "", groupSelection = "";
	public boolean recordSelectionBasic, groupSelectionBasic; // the selection formulas' syntax
	public String savedDataSelection = ""; // the saved data selection (a body 119 of kind 0x17)
	public boolean savedDataSelectionBasic;
	public final List<Report> subreports = new ArrayList<>();
	public final List<String> subreportLinks = new ArrayList<>(); // for a subreport: its links, as the outline shows them
	public final List<String> fonts = new ArrayList<>();
	/** Each face of {@link #fonts}: {family, pitch}, from its first font record (8). */
	public final Map<String, int[]> fontFamilies = new LinkedHashMap<>();
	public String importLocation; // a subreport's source file (record 322 in its 100 pair)
	public Page page = new Page();
	/** The records this scope was read from (Contents tree), and its field block (111). */
	public List<Rec> top;
	/** The decoded file this scope was read from. */
	public Source source;
	public Rec fieldBlock, body;

	/** User formulas, the ones the designer's Field Explorer lists. */
	public List<Formula> userFormulas() {
		List<Formula> r = new ArrayList<>();
		for (Formula f : formulas) if (f.kind == 0) r.add(f);
		return r;
	}

	public Formula formula(String name) {
		for (Formula f : formulas) if (f.kind == 0 && f.name.equalsIgnoreCase(name)) return f;
		return null;
	}

	public List<Section> sections() {
		List<Section> r = new ArrayList<>();
		for (Area a : areas) r.addAll(a.sections);
		return r;
	}

	public static final class Page {
		public int width = 12240, height = 15840; // record 398
		public int marginLeft = 360, marginRight = 360, marginTop = 360, marginBottom = 360; // record 102
		public boolean defaultMargins = true;
		public boolean noPrinter;
		public String printerName = "";
	}

	/** Section Expert flags shared by areas and sections (record 254). */
	public static final class Format {
		public boolean suppress, keepTogether, newPageBefore, newPageAfter, resetPageNumberAfter, printAtBottomOfPage;
		public boolean underlay, suppressIfBlank, hideForDrillDown, relativePositions, keepGroupTogether, repeatGroupHeader;
		public int backgroundColor = -1;
		public String cssClass = ""; // sections only (254, str at [35])
		public final Map<String, Object> conditionFormulas = new LinkedHashMap<>(); // text, or {"Text", "Syntax": "Basic"}
	}

	public static final class Area {
		public Rec rec, pair; // 138, and its 130..136 pair
		public String name, kind; // ReportHeader, PageHeader, GroupHeader, Detail, GroupFooter, ReportFooter, PageFooter
		public int groupNumber; // for group areas, from 1
		public final Format format = new Format();
		public final List<Section> sections = new ArrayList<>();
		// multiple-column layout (record 108; detail area only)
		public boolean multipleColumns, formatGroupWithMultipleColumn;
		public int detailWidth, horizontalGap, verticalGap;
		public boolean downThenAcross = true;
	}

	public static final class Section {
		public Rec rec; // 141..153
		public Area area;
		public String name, kind;
		public int height, width;
		public int index; // within its area
		public int globalIndex; // in print order over the report
		public final Format format = new Format();
		public final List<Obj> objects = new ArrayList<>();
	}

	public static final class Font {
		public String name = "Arial";
		public double size = 10; // points
		public int weight = 400;
		public boolean italic, underline, strikeout;
		public int family, pitch, charset;
	}

	public static final class Paragraph {
		public int alignment; // 0 default, 1 left, 2 centre, 3 right, 4 justified
		public int leftIndent, rightIndent, firstLineIndent; // twips
		public int spacingType; // 0 multiple, 1 exact
		public int spacing = 0x10000; // multiple: 1/65536 of a line; exact: twips
		public int readingOrder; // 0 left to right, 1 right to left
		public final List<Element> elements = new ArrayList<>();
	}

	public static final class Element {
		public String text; // a text run
		public String field; // or an embedded field, in formula form
		public String shown; // a group name field as the outline names it, GroupName ({field})
		public Font font;
		public int color;
		public int charSpacing; // text runs: the last s32 of 194
		public int refKind = -1, refIndex = -1, valueType = -1;
		public FieldFormat fieldFormat; // field elements: the 234 kid of 196
	}

	public static final class Obj {
		public Rec rec; // 159, 165, ...
		public Section section;
		/** A cross-tab's cells and labels (161, 167), and for one of them its cross-tab. */
		public final List<Obj> parts = new ArrayList<>();
		public Obj owner;
		public String name, kind; // Text, Field, FieldHeading, Box, Line, Picture, Chart, Crosstab, Subreport, BlobField
		public int tag;
		public int left, top, width, height;
		public String sectionName;
		// ObjectFormat (record 252)
		public boolean suppress, keepTogether = true, closeAtPageBreak = true, canGrow, repeatOnHorizontalPages;
		public int alignment, rotation;
		public String toolTip = "", cssClass = "", hyperlinkText = "";
		public int hyperlinkType = 6; // 0 Website, 1 Email, ... 6 Undefined (252, after the tool tip)
		public final Map<String, Object> formatFormulas = new LinkedHashMap<>(); // text, or {"Text", "Syntax": "Basic"}
		public Formula graphicLocation; // a picture's Graphic Location formula: object format slot 13
		// Border (record 236)
		public int leftLine, rightLine, topLine, bottomLine;
		public boolean tightHorizontal, dropShadow;
		public int borderColor = 0, backColor = -1;
		public int lineThickness = 20;
		public final Map<String, Object> borderFormulas = new LinkedHashMap<>(); // text, or {"Text", "Syntax": "Basic"}
		// Font and colour (records 256, 8)
		public Font font;
		public int fontColor;
		public final Map<String, Object> fontFormulas = new LinkedHashMap<>(); // text, or {"Text", "Syntax": "Basic"}
		// Text
		public final List<Paragraph> paragraphs = new ArrayList<>();
		public String fieldObjectName; // field heading
		public boolean textSuppressIfDuplicated, suppressEmbeddedBlankLines; // 165 [3], [5]
		public int maxLines; // 165 [6..7]
		// Field
		public String dataSource; // formula form
		public int valueType = -1;
		public int refKind = -1, refIndex = -1, specialCode = -1;
		public boolean suppressIfDuplicated;
		// Line and box
		public int right, bottom, endSectionIndex;
		public String endSectionName;
		public boolean extendToBottom, closeBorder = true;
		public int lineStyle, cornerWidth, cornerHeight, fillColor = -1;
		// Subreport
		public String subreportName;
		public int subdocument;
		public final List<String[]> subreportLinks = new ArrayList<>();
		public final List<String[]> links = new ArrayList<>(); // parameter, main field, subreport field
		public String importLocation;
		public boolean onDemand, suppressBlank;
		public String onDemandCaption = "", previewTabCaption = "";
		public final Map<String, Object> subreportFormulas = new LinkedHashMap<>(); // text, or {"Text", "Syntax": "Basic"}
		// Picture (record 9: cropping, then scale in thousandths)
		public int embedding = -1; // 189: the Embedding N storage
		public long pictureBytes = -1;
		public String pictureType;
		public int cropLeft, cropRight, cropTop, cropBottom, scaleX = 1000, scaleY = 1000;
		// Flash (record 386 own: u16 1, s32 its "FlashObject kl" stream k, str "FlashObject", s32 the movie's size, s32 the
		// stream's stored size, u16 original width, u16 original height, u16 1, u16 1, s32 1)
		public int swfStream = -1, swfSize, originalWidth, originalHeight;
		public final List<Obj> children = new ArrayList<>(); // cross-tab cells
		public FieldFormat fieldFormat; // a field object's format (record 234)
	}

	/** A field object's format: record 234 and its kids 241, 249, 243, 247, 245, 251. */
	public static final class FieldFormat {
		// 241 over 240: common
		public boolean systemDefault = true, suppressIfDuplicated;
		public final Map<String, Object> commonFormulas = new LinkedHashMap<>(); // text, or {"Text", "Syntax": "Basic"}
		// 249 over 248: number
		public boolean suppressIfZero, thousands = true, leadZero = true;
		public boolean oneSymbolPerPage, allowClipping, accounting, reverseSign;
		public int negative = 1, decimals = 2, rounding = 9, currencyFormat, currencyPosition = 1;
		public String zeroValue; // null: the default format
		public String thousandSymbol = ",", decimalSymbol = ".", currencySymbol = "";
		// 243 over 242: date
		public int dateOrder = 2, year, month, day, dateSystemType = 1;
		public int dayOfWeekType = 2, era = 2, calendar = 1, dayOfWeekPosition, dayOfWeekEnclosure;
		public String datePrefix = "", dateFirst = "/", dateSecond = "/", dateSuffix = "", dayOfWeekSeparator = "";
		// 239 over 238: boolean
		public int booleanFormat;
		// 247 over 246: time
		public int timeBase, ampm = 1, hour = 1, minute, second = 2;
		public String am = "AM", pm = "PM", hourMinute = ":", minuteSecond = ":";
		// 245 over 244: date-time
		public int dateTimeOrder = 2;
		public String dateTimeSeparator = "  ";
		// 251 over 250: string
		public int textFormat, stringMaxLines, stringCharSpacing, stringReadingOrder;
	}

	public static final class Formula {
		public Rec rec; // 119
		public String name, text = "";
		public int kind; // 0 user formula; others are hidden (condition formulas, group orders, selection)
		public int subKind;
		public int valueType;
		public int length;
		public boolean basic, defaultForNulls;
		public int index;
		public final byte[] options = new byte[20]; // the 20 option bytes after the text
		public final List<String> dependencies = new ArrayList<>();
		public final List<Integer> dependencyKinds = new ArrayList<>();
		public Boolean recurring; // worked out by ModelReader.recurring
	}

	public static final class DbField {
		public String name, table = "";
		public int valueType, length, id;
	}

	public static final class SpecialField {
		public int code, valueType, length;
	}

	public static final class GroupNameField {
		public String name;
		public int group; // from 0
	}

	/**
	 * An alert (336 in the report body): str name, str message, str "", u16 enabled, u16 0, u16 1, u16 1, u16 the
	 * condition formula's index, u16 the message formula's index (hidden 119s "<name>_cf", "<name>_mf"), u16 3, 8 zero
	 * bytes (oracle round 3, x/alert_probe.txt).
	 */
	public static final class Alert {
		public Rec rec;
		public String name, message;
		public boolean enabled;
		public int condition = -1, messageFormula = -1; // indexes in the 119 list
	}

	public static final class Parameter {
		public String name, prompt = "";
		public String originalName; // the spelling a command's text uses, for a command parameter
		public int id;
		public int valueType, length;
		public boolean allowCustomValues, allowNull, multiValue, range, storedProcedure;
		public String reportName = "";
		public final List<Object[]> defaults = new ArrayList<>(); // value, description (record 122)
		public final List<Object> initialValues = new ArrayList<>(); // from the PromptManager XML
		public final List<Object> currentValues = new ArrayList<>(); // from the ReportParametersStream; null for a null value
		public int savedValues = -1; // how many values the saved data was made with (DataSourceManager 49); -1 when not listed
		public boolean descriptionOnly;
		public int parameterType; // 0 report, 2 stored procedure (record 122, after the 0xff run)
		public int showOnPanel = -1; // PromptManager Int_ShowOnViewerPanel; -1 when absent
		public String storedName; // the name record 122 keeps after the 0xff run
		public boolean discrete = true, optional, autoCreated, hasLimits;
		public Object minimum, maximum;
		public String editMask;
		public boolean decoded; // the whole of 122's own fields was read
		/** A dynamic pick list (PromptManager): value field, description field or null, sort, sort by, parent or null. */
		public String[] dynamic;
	}

	public static final class Summary {
		public Rec rec; // 127
		public int operation, nth;
		public String field, field2;
		public int fieldKind = -1, fieldIndex = -1, field2Kind = -1, field2Index = -1; // 126: each field's u8 kind, s16 index
		public int owner = 1; // 127 own [0..1]: 1 a report's summary, 2 a chart's
		public int group = -1; // 127 own [2..3] less one: the group, from 0; -1 a grand total
		public String name;
		public boolean used; // shown by a field object; only these are listed
		public int valueType, length;
	}

	public static final class RunningTotal {
		public Rec rec; // 128
		public String name, field, field2;
		public int fieldKind = -1, fieldIndex = -1, field2Kind = -1, field2Index = -1;
		public int operation, nth;
		// 128 own: the reset condition, then the evaluate condition: u8 type (0 none, 1 a field changes, 2 a group
		// changes, 3 a formula), then u16 the group from 1, or str field + u8 kind + s16 index (a formula's: the hidden
		// "Running_Total_Condition_Formula" 119 by its index)
		public int resetType, resetGroup = -1, evalType, evalGroup = -1; // groups from 0
		public String resetText, evalText; // the field ("@x", "T.F"), or the formula's text
		public int resetFormula = -1, evalFormula = -1; // the condition formula's index in the 119 list
		public int resetKind, resetIndex = -1, evalKind, evalIndex = -1; // a field condition's kind and index
		public boolean resetBasic, evalBasic;
		public int valueType, length;
	}

	public static final class SqlExpression {
		public Rec rec; // 129
		public String name, text;
		public int valueType, length;
		public final List<String> fields = new ArrayList<>(); // "Table.Field"
	}

	public static final class Group {
		public Rec rec; // 229
		public Rec pair; // 136
		public int indent; // 136 own [4..7], twips
		public GroupRecord record; // its fields, or null when it does not read
		public String field;
		public int direction; // 0 ascending, 1 descending, 2 original, 3 specified
		public int dateCondition, conditionKind; // 229 after the field: [3], [2] (0 none)
		public boolean formula;
		public int valueType = -1; // the group field's, once its formulas are typed

		/** The date conditions as formulas name them ("monthly", "by AMPM"). */
		public static final String[] CONDITIONS = {"daily", "weekly", "biweekly", "semimonthly", "monthly", "quarterly", "semiannually", "annually",
				"by second", "by minute", "by hour", "by AMPM"};

		/** Its date condition, from 0 (daily) to 11 (by AM/PM), or -1 when its field is not a date, time or date-time. */
		public int condition() { return condition(valueType, conditionKind, dateCondition); }

		/** A time group stores its condition counted from by second. */
		public static int condition(int valueType, int conditionKind, int code) {
			int c = valueType == 10 ? code + 8 : valueType == 9 || valueType == 15 || conditionKind != 0 ? code : -1;
			return c >= 0 && c < CONDITIONS.length ? c : -1;
		}
	}

	public static final class Sort {
		public Rec rec; // 41
		public String field;
		public int direction;
	}

	/** A group sorted by a summary (a 41 on a summary: str its name, u8 0, u8 kind 2, u16 summary index, u8 direction). */
	public static final class GroupSort {
		public Rec rec;
		public String summary;
		public int summaryIndex, direction;
	}

	public static final class Table {
		public int id;
		public String name, alias, qualifiedName = "";
		public final List<DbField> fields = new ArrayList<>();
		public String driver, databaseType, database;
		public String description = "";
		public int kind; // 1 table, 7 command (QESession), ...
		public String commandText; // a command's SQL
		public final List<String> commandParameters = new ArrayList<>(); // a command's parameter names (QESession 7)
		public int connection; // which data source of the scope's QESession (from 0)
		/** The connection's properties in file order: name, value (String or Boolean, null when empty), logon (Boolean). */
		public final List<Object[]> properties = new ArrayList<>();
	}

	/** A table join: the field links between two tables (the QESession's link records of that pair, by id). */
	public static final class Link {
		public int id; // its first link record's
		public String from, to; // Table.Field of the first field link
		public String fromTable, toTable;
		public int joinType, operator, enforce;
		/** Each field link: from Table.Field, to Table.Field, operator code; and its record's id. */
		public final List<String[]> fieldLinks = new ArrayList<>();
		public final List<Integer> operators = new ArrayList<>();
		public final List<Integer> ids = new ArrayList<>();
	}

	public static final class CustomFunction {
		public Rec rec; // 335
		public String name, text;
		public boolean basic, defaultForNulls;
		public String linkedUri; // 335's leading str, null when empty
	}
}
