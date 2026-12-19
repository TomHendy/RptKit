package rptkit.core.model;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import rptkit.core.model.Report.Area;
import rptkit.core.model.Report.Element;
import rptkit.core.model.Report.Format;
import rptkit.core.model.Report.Formula;
import rptkit.core.model.Report.Obj;
import rptkit.core.model.Report.Paragraph;
import rptkit.core.model.Report.Section;

/**
 * Builds a {@link Report} from the records of a file. Record numbers and byte offsets are
 * the ones the record catalogue (FORMAT.txt, kept with the reverse-engineering notes outside
 * this tree) uses; offsets count from the start of a record's own fields (after its base).
 */
public final class ModelReader {
	private ModelReader() {}

	public static Report read(Path file) throws IOException {
		Source ole = Source.open(file);
		ole.verify();
		return read(ole, file.getFileName().toString());
	}

	/** The model of an opened file (the edit engine reads it again after each change to the codec's records). */
	public static Report read(Source ole, String fileName) throws IOException {
		try {
			Report main = readScope(ole, "", fileName);
			new Recurring(main).apply();
			for (Report sub : main.subreports) new Recurring(sub).apply();
			return main;
		} catch (IndexOutOfBoundsException | NegativeArraySizeException | IllegalArgumentException e) {
			// record bodies that do not hold what their tags promise
			throw new IOException("damaged report records (" + e.getClass().getSimpleName() + ")");
		}
	}

	/** Reads one scope: the main report ("") or a subreport storage ("Subdocument 1"). */
	static Report readScope(Source ole, String storage, String name) throws IOException {
		List<Rec> top = ole.contentsTree(storage);
		Report r = new Report();
		r.name = name;
		r.storage = storage;
		if (!storage.isEmpty()) {
			// 100 own: u16, s32, u8, then the subreport's name
			for (Rec t : top) {
				if (t.tag != 100) continue;
				Cur c = t.cur();
				c.u16();
				c.s32();
				c.u8();
				String n = c.str();
				if (n != null && !n.isEmpty()) r.name = n;
				Rec loc = t.kid(322);
				if (loc != null) r.importLocation = loc.cur().str();
			}
		}
		r.top = top;
		r.source = ole;
		new Builder(r, ole, storage).build(top);
		return r;
	}

	static final String[] SECTION_FORMULAS = {"EnableSuppress", null, "EnableNewPageBefore", "EnableNewPageAfter",
			"EnableKeepTogether", "EnableSuppressIfBlank", "EnableResetPageNumberAfter", "EnablePrintAtBottomOfPage",
			"EnableUnderlaySection", "BackgroundColor", null, null, null, null};
	/** An area's slots are a section's, with slot 1 its Hide (drill-down OK) formula. */
	static final String[] AREA_FORMULAS = {"EnableSuppress", "EnableHideForDrillDown", "EnableNewPageBefore", "EnableNewPageAfter",
			"EnableKeepTogether", "EnableSuppressIfBlank", "EnableResetPageNumberAfter", "EnablePrintAtBottomOfPage",
			"EnableUnderlaySection", "BackgroundColor", null, null, null, null};
	static final String[] OBJECT_FORMULAS = {"EnableSuppress", "HorizontalAlignment", null, "EnableKeepTogether",
			"EnableCloseAtPageBreak", "EnableCanGrow", "ToolTipText", "Hyperlink", null, "CssClass", "DisplayString", "DeltaX", "DeltaWidth", null};
	static final String[] BORDER_FORMULAS = {"LeftLineStyle", "RightLineStyle", "TopLineStyle", "BottomLineStyle",
			"TightHorizontal", null, "HasDropShadow", "BorderColor", "BackgroundColor", null, null};
	static final String[] COMMON_FORMULAS = {"SuppressIfDuplicated"}; // 241 slot 0 (oracle L2 cf_25)
	static final String[] FONT_FORMULAS = {"Color", "Size", "Strikeout", "Underline", "Style", "Name"};

	static final class Builder {
		final Report r;
		final Source ole;
		final String storage;
		final List<Formula> hooks = new ArrayList<>();
		int sectionCounter;

		Builder(Report r, Source ole, String storage) {
			this.r = r;
			this.ole = ole;
			this.storage = storage;
		}

		void build(List<Rec> top) throws IOException {
			Rec report = null;
			for (Rec t : top) if (t.tag == 100) report = t;
			if (report == null) return;
			r.designerForm = report.schema >= 0;
			Rec body = report.kid(102);
			if (body == null) return;
			r.body = body;
			Rec fieldBlock = body.kid(111);
			r.fieldBlock = fieldBlock;
			if (fieldBlock != null) readFields(fieldBlock);
			for (Rec k : body.kids) {
				switch (k.tag) {
				case 119: { // selection formulas sit outside the field block; kind 1 record, 2 group
					Formula f = formula(k);
					if (f.kind == 1) {
						r.recordSelection = f.text;
						r.recordSelectionBasic = f.basic;
					} else if (f.kind == 2) {
						r.groupSelection = f.text;
						r.groupSelectionBasic = f.basic;
					} else if (f.kind == 0x17) {
						r.savedDataSelection = f.text == null ? "" : f.text;
						r.savedDataSelectionBasic = f.basic;
					}
					break;
				}
				case 41:
					readSort(k);
					break;
				case 336:
					readAlert(k);
					break;
				case 102: // margins
					break;
				default:
					break;
				}
			}
			readPage(body);
			// Area pairs, in their print order: report header, page header, groups, detail, and footers.
			List<Rec> pairs = new ArrayList<>();
			for (Rec k : body.kids) if (k.tag == 130 || k.tag == 132 || k.tag == 134 || k.tag == 136) pairs.add(k);
			List<Area[]> groupAreas = new ArrayList<>();
			Area[] rep = null, page = null, det = null;
			for (Rec p : pairs) {
				Area[] two = readPair(p);
				if (p.tag == 130) rep = two;
				else if (p.tag == 132) page = two;
				else if (p.tag == 134) det = two;
				else groupAreas.add(two);
			}
			if (rep != null && rep[0] != null) r.areas.add(rep[0]);
			if (page != null && page[0] != null) r.areas.add(page[0]);
			for (int i = 0; i < groupAreas.size(); i++) {
				Area h = groupAreas.get(i)[0];
				if (h != null) {
					h.groupNumber = i + 1;
					r.areas.add(h);
				}
			}
			if (det != null && det[0] != null) r.areas.add(det[0]);
			for (int i = groupAreas.size() - 1; i >= 0; i--) {
				Area f = groupAreas.get(i)[1];
				if (f != null) {
					f.groupNumber = i + 1;
					r.areas.add(f);
				}
			}
			if (rep != null && rep[1] != null) r.areas.add(rep[1]);
			if (page != null && page[1] != null) r.areas.add(page[1]);
			int gi = 0;
			for (Area a : r.areas) for (Section s : a.sections) s.globalIndex = gi++;
			resolveEndSections();
			Rec layout = body.kid(108);
			if (layout != null) readColumns(layout);
			// 102 own [0] bit 1: the detail area is formatted in multiple columns (probe area_mc)
			boolean columns = (at(body.body, body.own) & 2) != 0;
			for (Area a : r.areas) {
				if (!a.kind.equals("Detail")) continue;
				a.multipleColumns = columns;
				if (columns && a.detailWidth > 0) for (Section sec : a.sections) sec.width = a.detailWidth;
			}
			markUsedSummaries();
			readQe();
			readPromptManager();
			readCurrentValues();
			if (!storage.isEmpty()) for (Report.Parameter p : r.parameters) p.reportName = r.name;
			readSubreports();
			fonts(top);
		}

		// ---- fields --------------------------------------------------------------------

		void readFields(Rec block) {
			for (Rec k : block.kids) {
				switch (k.tag) {
				case 115: readDbField(k); break;
				case 119: {
					Formula f = formula(k);
					f.index = r.formulas.size();
					r.formulas.add(f);
					break;
				}
				case 120: readSpecial(k); break;
				case 121: readGroupName(k); break;
				case 122: readParameter(k); break;
				case 127: readSummary(k); break;
				case 128: readRunningTotal(k); break;
				case 129: readSqlExpression(k); break;
				case 335: readCustomFunction(k); break;
				default: break;
				}
			}
			conditionFormulas();
		}

		/**
		 * A running total's condition formula: the hidden "Running_Total_Condition_Formula" 119 its 128 names by index;
		 * the runtime's save writes the index as -1, and then the conditions take those 119s in order (the running
		 * totals' order, reset before evaluate) (probes w3/logic rtm).
		 */
		void conditionFormulas() {
			List<Integer> hidden = new ArrayList<>();
			for (int i = 0; i < r.formulas.size(); i++) if ("Running_Total_Condition_Formula".equals(r.formulas.get(i).name)) hidden.add(i);
			int n = 0;
			for (Report.RunningTotal t : r.runningTotals) {
				if (t.resetType == 3) {
					if (t.resetFormula < 0 || t.resetFormula >= r.formulas.size()) t.resetFormula = n < hidden.size() ? hidden.get(n) : -1;
					n++;
				}
				if (t.evalType == 3) {
					if (t.evalFormula < 0 || t.evalFormula >= r.formulas.size()) t.evalFormula = n < hidden.size() ? hidden.get(n) : -1;
					n++;
				}
			}
		}

		/** 113 FieldDefinition: name, value type, length in characters, heading, length in bytes. */
		static final class Def {
			String name;
			int valueType, chars, bytes;
			String heading;
		}

		static Def def(Rec rec) {
			Rec b = rec.self(113);
			Def d = new Def();
			if (b == null) return d;
			Cur c = b.cur();
			d.name = c.s();
			d.valueType = c.u8();
			d.chars = c.u16();
			d.heading = c.s();
			d.bytes = c.s32();
			return d;
		}

		void readDbField(Rec k) {
			Def d = def(k);
			Report.DbField f = new Report.DbField();
			f.name = d.name;
			f.valueType = d.valueType;
			f.length = d.bytes;
			Cur c = k.cur();
			f.id = c.s32();
			r.dbFields.add(f);
		}

		/** 119 FormulaFieldDefinition over 118 over 113. */
		Formula formula(Rec k) {
			Def d = def(k);
			Formula f = new Formula();
			f.rec = k;
			f.name = d.name;
			f.valueType = d.valueType;
			f.length = d.bytes;
			Rec b = k.self(118);
			if (b != null) {
				Cur c = b.cur();
				int n = c.u16();
				for (int i = 0; i < n && c.more(); i++) {
					f.dependencies.add(c.s());
					f.dependencyKinds.add(c.u8());
					c.u16();
				}
				f.text = c.s();
				int at = c.p;
				for (int i = 0; i < 20 && at + i < b.body.length; i++) f.options[i] = b.body[at + i];
				f.kind = c.u8();
				f.subKind = c.u8();
				if (at + 17 < b.body.length) {
					f.basic = b.body[at + 16] != 0;
					f.defaultForNulls = b.body[at + 17] != 0;
				}
			}
			return f;
		}

		/**
		 * A custom function: 335 over 118 over 113, at the end of the main report's field block, laid out as a formula
		 * (118: dependencies, text, options; options [16] Basic syntax, [17] 2 when nulls take the default). 110 own
		 * [18..19] counts them. (Oracle probes w4/logic x/p4 cf_*.)
		 */
		void readCustomFunction(Rec k) {
			Formula f = formula(k);
			Report.CustomFunction cf = new Report.CustomFunction();
			cf.rec = k;
			cf.name = f.name;
			cf.text = f.text == null ? "" : f.text;
			cf.basic = f.basic;
			cf.defaultForNulls = f.defaultForNulls;
			// 335 own: str LinkedURI (s32 0 when none), then 33 bytes (probe w4/logic f/cfo)
			try {
				String u = k.cur().s();
				cf.linkedUri = u.isEmpty() ? null : u;
			} catch (RuntimeException e) {
				cf.linkedUri = null;
			}
			r.customFunctions.add(cf);
		}

		void readSpecial(Rec k) {
			Def d = def(k);
			Report.SpecialField s = new Report.SpecialField();
			s.valueType = d.valueType;
			s.length = d.bytes;
			s.code = k.cur().u8();
			r.specials.add(s);
		}

		void readGroupName(Rec k) {
			Def d = def(k);
			Report.GroupNameField g = new Report.GroupNameField();
			g.name = d.heading;
			Cur c = k.cur();
			c.u8();
			g.group = c.u16();
			r.groupNames.add(g);
		}

		void readParameter(Rec k) {
			Def d = def(k);
			Report.Parameter p = new Report.Parameter();
			p.name = d.name;
			p.valueType = d.valueType;
			p.length = d.bytes;
			Cur c = k.cur();
			p.id = c.u16();
			p.prompt = c.s();
			try {
				readParameterValues(k, c, p);
			} catch (RuntimeException e) {
				p.decoded = false; // Inspect then leaves out what was not read
			}
			if (!storage.isEmpty()) {
				// A subreport's parameters accept null (71 of 71 in the corpus and new files; the w4/logic sweep: 764 of
				// 769), and the ones the designer made for a link are named "Pm-..." (10 of 10). [D]
				p.allowNull = true;
				p.autoCreated = p.name != null && p.name.startsWith("Pm-");
			}
			r.parameters.add(p);
		}

		/**
		 * The rest of 122's own fields (probes p3, p4): 10 bytes, u8 value
		 * type, u16 count, the default values (s32 size, then a str for strings or size raw
		 * bytes), u8, u8 1 when limits are set, f64 maximum, f64 minimum (unscaled; for strings
		 * the lengths, 65534 and 0 when unset), str edit mask, 32 bytes
		 * 0xFF, 17 flag bytes ([0] parameter type, [2] allow null, [4] values only from the list,
		 * [6] multiple values, [8] discrete, [10] range), str stored name, 8 bytes ([4]
		 * description only), one str description per default value, str, str crobj id, s32,
		 * u8 optional prompt.
		 */
		void readParameterValues(Rec k, Cur c, Report.Parameter p) {
			c.skip(10);
			int vt = c.u8();
			int n = c.u16();
			List<Object> vals = new ArrayList<>();
			for (int i = 0; i < n; i++) {
				int size = c.s32();
				if (vt == 11) vals.add(str(c.str()));
				else {
					if (size < 0 || size > c.left()) throw new IllegalArgumentException("parameter value size");
					byte[] raw = c.bytes(size);
					vals.add(paramValue(vt, raw));
				}
			}
			c.u8();
			p.hasLimits = c.u8() != 0;
			double max = c.f64(), min = c.f64();
			if (p.hasLimits) {
				p.maximum = limitValue(vt, max);
				p.minimum = limitValue(vt, min);
			}
			String mask = c.str();
			p.editMask = mask == null || mask.isEmpty() ? null : mask;
			byte[] b = k.body;
			int t = -1;
			// the 32 bytes after the edit mask; a date parameter keeps its limits in the first 8 (s32 days, minimum then
			// maximum; w4/logic probe x/c15)
			boolean rest = false;
			for (int[] slot : new int[][] {{0, 8}, {8, 16}, {16, 32}}) {
				boolean ok = c.p + 32 <= b.length;
				for (int j = 0; j < 32 && ok; j++) if (j < slot[0] || j >= slot[1]) ok = b[c.p + j] == (byte) 0xff;
				rest |= ok;
			}
			if (rest) {
				t = c.p + 32;
				// a time's limits at [8..15] (seconds), a date-time's at [16..31] (days, seconds each; probe f/tb.json)
				if (p.hasLimits && (vt == 9 || vt == 10 || vt == 15)) {
					int at = vt == 9 ? 0 : vt == 10 ? 8 : 16;
					if (b[c.p + at] != (byte) 0xff || b[c.p + at + 1] != (byte) 0xff) {
						Cur l = new Cur(b, c.p + at);
						if (vt == 9) {
							p.minimum = date(l.s32());
							p.maximum = date(l.s32());
						} else if (vt == 10) {
							long t1 = l.s32(), t2 = l.s32();
							p.minimum = t1 == 0 ? "1970-01-01" : "1970-01-01T" + time(t1);
							p.maximum = t2 == 0 ? "1970-01-01" : "1970-01-01T" + time(t2);
						} else {
							long d1 = l.s32(), t1 = l.s32(), d2 = l.s32(), t2 = l.s32();
							p.minimum = t1 == 0 ? date(d1) : date(d1) + "T" + time(t1);
							p.maximum = t2 == 0 ? date(d2) : date(d2) + "T" + time(t2);
						}
					}
				}
			}
			for (int i = c.p; i + 32 <= b.length && t < 0; i++) {
				boolean all = true;
				for (int j = 0; j < 32 && all; j++) all = b[i + j] == (byte) 0xff;
				if (all) t = i + 32;
			}
			if (t < 0) return;
			p.parameterType = at(b, t);
			p.allowNull = at(b, t + 2) != 0;
			p.allowCustomValues = at(b, t + 4) == 0;
			p.multiValue = at(b, t + 6) != 0;
			p.discrete = at(b, t + 8) != 0;
			p.range = at(b, t + 10) != 0;
			Cur d = new Cur(b, t + 17);
			p.storedName = d.str();
			p.descriptionOnly = at(b, d.p + 4) != 0;
			d.skip(8);
			for (int i = 0; i < n; i++) p.defaults.add(new Object[] {vals.get(i), d.str()});
			// Later, in runtime-written files: str crobj id, s32 1 for an optional prompt (probe p4 opt).
			int cr = indexOf(b, CROBJ, d.p);
			if (cr >= 4) {
				Cur e = new Cur(b, cr - 4);
				if (e.str() != null && e.left() >= 4) p.optional = e.s32() != 0;
			}
			p.decoded = true;
		}

		static final byte[] CROBJ = "crobj:".getBytes(StandardCharsets.ISO_8859_1);

		static int indexOf(byte[] b, byte[] x, int from) {
			outer:
			for (int i = Math.max(0, from); i + x.length <= b.length; i++) {
				for (int j = 0; j < x.length; j++) if (b[i + j] != x[j]) continue outer;
				return i;
			}
			return -1;
		}

		/** Julian day number of 1970-01-01, less one, as 122 stores dates (2020-02-29 is 2458908). */
		static final long DAY0 = 2440587;

		static String date(long days) {
			return java.time.LocalDate.ofEpochDay(days - DAY0).toString();
		}

		static String time(long seconds) {
			long t = Math.floorMod(seconds, 86400L);
			return String.format("%02d:%02d:%02d", t / 3600, t / 60 % 60, t % 60);
		}

		/**
		 * A default value: numbers and currency are doubles scaled by 100; a boolean is u16; a
		 * date is s32 days (see DAY0); a time s32 seconds; a date-time both. Anything else is
		 * returned as hex, which marks it as not decoded.
		 */
		static Object paramValue(int vt, byte[] raw) {
			Cur c = new Cur(raw, 0);
			if (vt <= 7 && raw.length == 8) return c.f64() / 100;
			if (vt == 8 && raw.length >= 1) {
				for (byte x : raw) if (x != 0) return true;
				return false;
			}
			if (vt == 9 && raw.length == 4) return date(c.s32());
			if (vt == 10 && raw.length == 4) {
				// midnight shows as the date alone, as a date-time's does (probe f/lim2 32, fix1 0385)
				long t = c.s32();
				return t == 0 ? "1970-01-01" : "1970-01-01T" + time(t);
			}
			if (vt == 15 && raw.length == 8) {
				long d = c.s32();
				long t = c.s32();
				return t == 0 ? date(d) : date(d) + "T" + time(t); // midnight shows as the date alone (e1 pDT)
			}
			StringBuilder h = new StringBuilder("0x");
			for (byte x : raw) h.append(String.format("%02x", x & 0xff));
			return h.toString();
		}

		/** A limit: unscaled for numbers, a length for strings; dates as days (unverified). */
		static Object limitValue(int vt, double v) {
			if (vt == 9) return date((long) v);
			if (vt == 15) return date((long) v);
			return v;
		}

		/**
		 * The ReportParametersStream (one, at the top of the file): the parameters' current
		 * values. A record 48 starts each scope's list: with 16 bytes of own fields the main
		 * report's, with 20 a subreport's, its u16 at [4] the subdocument number. Then one
		 * record 49 per parameter with values: u16, u16 the parameter's id (122's), u8 value
		 * type, s32 count, each value as 122 keeps its defaults (s32 size, then a str for strings
		 * or size raw bytes); the designer adds the same values as CRMetaObjects XML after them.
		 * A count of 0 is one null value: the runtime writes it for a parameter it gave a null
		 * value, and reads it back as [null] with AllowNullValue true (oracle, round 4: fd1..fd8).
		 * Read only when the scope keeps saved data (a SavedRecordsStream or a TotallerStream):
		 * the values go with it. Picklist and Picklist_HANA (totals, no records) list theirs; the
		 * budget samples (B1Budget_M and _Q), whose saved data the runtime leaves out as it opens
		 * them, list none ({@link SavedDataRules#totalsLeftOut}). [D] (Activity, 4 invoice
		 * original, 7l, CustomerEquipmentCard, B1Budget_M.) Range values were not seen.
		 * <p>
		 * The DataSourceManager has the same list (records 48 and 49) for the values the saved
		 * data was made with: {@link Report.Parameter#savedValues}.
		 */
		void readCurrentValues() throws IOException {
			String pre = storage.isEmpty() ? "" : storage + "/";
			boolean saved = false, records = false;
			String dsm = null;
			for (String k : ole.paths()) {
				if (!k.startsWith(pre) || k.indexOf('/', pre.length()) >= 0) continue;
				String b = k.substring(pre.length());
				if (b.startsWith("SavedRecordsStream")) saved = records = true;
				if (b.startsWith("TotallerStream")) saved = true;
				if (b.startsWith("DataSourceManager")) dsm = k;
			}
			if (!saved) return;
			if (dsm != null) {
				rptkit.core.Tslv.Stream x = ole.records(dsm);
				if (x != null) {
					boolean in = false;
					for (Rec rec : Rec.flat(x)) {
						if (rec.tag == 48) {
							if (in) break; // the first list only
							in = true;
							continue;
						}
						if (!in || rec.tag != 49 || rec.body.length - rec.own < 9) continue;
						Cur c = rec.cur();
						c.u16();
						int id = c.u16();
						c.u8();
						int n = c.s32();
						for (Report.Parameter q : r.parameters) if (q.id == id) q.savedValues = Math.max(n, 0);
					}
				}
			}
			String path = null;
			for (String k : ole.paths()) if (k.startsWith("ReportParametersStream") && k.indexOf('/') < 0) path = k;
			if (path == null) return;
			rptkit.core.Tslv.Stream x = ole.records(path);
			if (x == null) return;
			String scope = null;
			Map<Report.Parameter, List<Object>> read = new LinkedHashMap<>();
			for (Rec rec : Rec.flat(x)) {
				int own = rec.body.length - rec.own;
				if (rec.tag == 48) {
					Cur c = rec.cur();
					if (own == 16) scope = "";
					else if (own >= 20) {
						c.s32();
						scope = "Subdocument " + c.u16();
					} else scope = null;
					continue;
				}
				if (rec.tag != 49 || own < 9 || !storage.equals(scope)) continue;
				Cur c = rec.cur();
				c.u16();
				int id = c.u16();
				Report.Parameter p = null;
				for (Report.Parameter q : r.parameters) if (q.id == id) p = q;
				if (p == null) continue;
				int vt = c.u8();
				int n = c.s32();
				List<Object> vals = new ArrayList<>();
				try {
					for (int i = 0; i < n; i++) {
						int size = c.s32();
						if (vt == 11) vals.add(str(c.str()));
						else {
							if (size < 0 || size > c.left()) throw new IllegalArgumentException("value size");
							vals.add(paramValue(vt, c.bytes(size)));
						}
					}
				} catch (RuntimeException e) {
					continue; // not a layout seen: leave the current values out
				}
				if (n == 0) vals.add(null);
				read.put(p, vals);
			}
			if (storage.isEmpty() && !records && SavedDataRules.totalsLeftOut(r)) return;
			for (Map.Entry<Report.Parameter, List<Object>> e : read.entrySet()) {
				Report.Parameter p = e.getKey();
				p.currentValues.addAll(e.getValue());
				if (e.getValue().contains(null)) p.allowNull = true;
			}
		}

		/** The PromptManager XML: each parameter's panel setting and its initial values. */
		void readPromptManager() throws IOException {
			String path = storage.isEmpty() ? "PromptManager" : storage + "/PromptManager";
			if (!ole.has(path)) return;
			byte[] x = ole.plain(path);
			if (x == null) return;
			String xml = new String(x, StandardCharsets.UTF_8);
			java.util.regex.Matcher m = java.util.regex.Pattern.compile("<MetaObject .*?</MetaObject>", java.util.regex.Pattern.DOTALL).matcher(xml);
			Map<Report.Parameter, String> groupOf = new java.util.LinkedHashMap<>();
			while (m.find()) {
				String mo = m.group();
				// the parameter's own name is its Object's <Name> (the Desc is the prompt's, AccountBalance: AgeBy for
				// $[BOY_AB_AGE_BY]); names compare without case (cardCode against the command's CardCode)
				String name = unxml(tagText(mo, "Desc"));
				java.util.regex.Matcher on = java.util.regex.Pattern.compile("<Object xsi:type=\"Parameter\"[^>]*><Name>([^<]*)</Name>").matcher(mo);
				if (on.find()) name = unxml(on.group(1));
				Report.Parameter p = null;
				for (Report.Parameter q : r.parameters) if (q.name.equals(name)) p = q;
				if (p == null) for (Report.Parameter q : r.parameters) if (q.name.equalsIgnoreCase(name)) p = q;
				if (p == null) continue;
				java.util.regex.Matcher sp = java.util.regex.Pattern.compile("<Name>Int_ShowOnViewerPanel</Name><Value[^>]*>(-?\\d+)</Value>").matcher(mo);
				if (sp.find()) p.showOnPanel = Integer.parseInt(sp.group(1));
				java.util.regex.Matcher gr = java.util.regex.Pattern.compile("<PromptGroupRef>([^<]*)</PromptGroupRef>").matcher(mo);
				if (gr.find()) groupOf.put(p, gr.group(1));
				int dv = mo.indexOf("<DefaultValues");
				if (dv < 0) continue;
				String vs = mo.substring(dv, Math.max(dv, mo.indexOf("</DefaultValues>", dv)));
				java.util.regex.Matcher v = java.util.regex.Pattern.compile("<Value>([^<]*)</Value>").matcher(vs);
				while (v.find()) p.initialValues.add(xmlValue(p.valueType, unxml(v.group(1))));
			}
			// a limit side not set is <Min xsi:nil="true"/> (or Max) in the parameter's prompt; 122 holds a placeholder for it
			// (a date's 1753-01-01 or 9999-12-30), and the runtime shows it as no value (probe f/lim2 l2_3, l2_4)
			rptkit.core.Report.Part pmPart = ole.codec.part(path);
			if (pmPart != null && pmPart.segments.size() > 1) xml = new String(pmPart.segments.get(1).plain, StandardCharsets.UTF_8);
			for (Report.Parameter p : r.parameters) {
				if (!p.hasLimits) continue;
				java.util.regex.Matcher pr = java.util.regex.Pattern.compile("<Prompt xsi:type=\"Prompt\" id=\"\\d+\"><Name>" + java.util.regex.Pattern.quote(xmlEsc(p.name))
						+ "</Name>(?:(?!</Prompt>).)*?<HasRangeLimit>true</HasRangeLimit><Min( xsi:nil=\"true\"/>|>)(?:(?!</Prompt>).)*?<Max( xsi:nil=\"true\"/>|>)", java.util.regex.Pattern.DOTALL).matcher(xml);
				if (!pr.find()) continue;
				if (pr.group(1).length() > 1) p.minimum = null;
				if (pr.group(2).length() > 1) p.maximum = null;
			}
			if (storage.isEmpty() && !groupOf.isEmpty()) dynamicPickLists(path, groupOf);
		}

		static String xmlEsc(String s) {
			return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
		}

		/**
		 * Dynamic and cascading pick lists: the parameter's prompt group (PromptManager segment 1) names a list of values
		 * (LOVDS, segment 2). The prompt's pick list columns are the value field and the description field, its
		 * SortingType the sort and SortingIndex the sort by (0 the value); RequiredCUID is the parent prompt's CUID. The
		 * fields' table is the LOVDS field's TableAlias (probe c1.rpt, inv5.rpt).
		 */
		void dynamicPickLists(String path, Map<Report.Parameter, String> groupOf) {
			rptkit.core.Report.Part part = ole.codec.part(path);
			if (part == null || part.segments.size() < 3) return;
			String groups = new String(part.segments.get(1).plain, StandardCharsets.UTF_8), lovs = new String(part.segments.get(2).plain, StandardCharsets.UTF_8);
			java.util.regex.Pattern MO = java.util.regex.Pattern.compile("<MetaObject .*?</MetaObject>", java.util.regex.Pattern.DOTALL);
			Map<String, String> group = new HashMap<>(), lov = new HashMap<>();
			for (java.util.regex.Matcher m = MO.matcher(groups); m.find();) group.put(tagText(m.group(), "ID"), m.group());
			for (java.util.regex.Matcher m = MO.matcher(lovs); m.find();) lov.put(tagText(m.group(), "ID"), m.group());
			Map<String, String> promptByCuid = new HashMap<>();
			java.util.regex.Pattern PR = java.util.regex.Pattern.compile("<Prompt xsi:type=\"Prompt\".*?</Prompt>", java.util.regex.Pattern.DOTALL);
			for (String g : group.values()) for (java.util.regex.Matcher m = PR.matcher(g); m.find();) {
				String cuid = tagText(m.group(), "CUID");
				if (!cuid.isEmpty()) promptByCuid.put(cuid, unxml(tagText(m.group(), "Name")));
			}
			for (Map.Entry<Report.Parameter, String> e : groupOf.entrySet()) {
				String g = group.get(e.getValue());
				if (g == null) continue;
				java.util.regex.Matcher ld = java.util.regex.Pattern.compile("<LOVDS>([^<]*)</LOVDS>").matcher(g);
				if (!ld.find()) continue;
				String l = lov.get(ld.group(1));
				if (l == null) continue;
				Report.Parameter p = e.getKey();
				String prompt = null;
				for (java.util.regex.Matcher m = PR.matcher(g); m.find();) {
					if (unxml(tagText(m.group(), "Name")).equalsIgnoreCase(p.name)) { prompt = m.group(); break; }
				}
				if (prompt == null) continue;
				List<String> cols = new ArrayList<>();
				for (java.util.regex.Matcher m = java.util.regex.Pattern.compile("<Column xsi:type=\"PromptPickListColumn\"[^>]*>\\s*<Name>([^<]*)</Name>").matcher(prompt); m.find();) cols.add(unxml(m.group(1)));
				if (cols.isEmpty()) continue;
				String sort = tagText(prompt, "SortingType"), index = tagText(prompt, "SortingIndex"), req = tagText(prompt, "RequiredCUID");
				p.dynamic = new String[] {lovField(l, cols.get(0)), cols.size() > 1 ? lovField(l, cols.get(1)) : null, sort.isEmpty() ? "Ascending" : sort,
						index.trim().isEmpty() || index.trim().equals("0") ? "Value" : "Description", req.isEmpty() ? null : promptByCuid.get(req)};
			}
		}

		/** "{table.field}" for a list of values' field, its table from the field's TableAlias. */
		static String lovField(String lov, String name) {
			java.util.regex.Matcher m = java.util.regex.Pattern.compile("<Field xsi:type=\"CrystalReports.DBField\"[^>]*>\\s*<Name>" + java.util.regex.Pattern.quote(xmlEscape(name)) + "</Name>.*?<TableAlias>([^<]*)</TableAlias>", java.util.regex.Pattern.DOTALL).matcher(lov);
			return m.find() ? "{" + unxml(m.group(1)) + "." + name + "}" : "{" + name + "}";
		}

		static String xmlEscape(String s) { return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;"); }

		static String tagText(String s, String tag) {
			int a = s.indexOf("<" + tag + ">");
			if (a < 0) return "";
			int b = s.indexOf("</" + tag + ">", a);
			return b < 0 ? "" : s.substring(a + tag.length() + 2, b);
		}

		static String unxml(String s) {
			return s.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'").replace("&amp;", "&");
		}

		/** A PromptManager value: numbers as numbers, Date(y,m,d) as y-m-d, the rest as text. */
		static Object xmlValue(int vt, String s) {
			if (vt <= 7) {
				try {
					return Double.parseDouble(s);
				} catch (NumberFormatException e) {
					return s;
				}
			}
			if (vt == 8 && (s.equalsIgnoreCase("true") || s.equalsIgnoreCase("false"))) return Boolean.parseBoolean(s);
			java.util.regex.Matcher d = java.util.regex.Pattern
					.compile("(?:Date|DateTime)\\((\\d+),\\s*(\\d+),\\s*(\\d+)(?:,\\s*(\\d+),\\s*(\\d+),\\s*(\\d+))?\\)").matcher(s);
			java.util.regex.Matcher t = java.util.regex.Pattern.compile("Time\\((\\d+),\\s*(\\d+),\\s*(\\d+)\\)").matcher(s);
			if (d.matches()) {
				String day = String.format("%04d-%02d-%02d", Integer.parseInt(d.group(1)), Integer.parseInt(d.group(2)), Integer.parseInt(d.group(3)));
				if (vt == 9) return day;
				if (vt == 15) {
					if (d.group(4) == null) return day + "T00:00:00";
					return day + String.format("T%02d:%02d:%02d", Integer.parseInt(d.group(4)), Integer.parseInt(d.group(5)), Integer.parseInt(d.group(6)));
				}
			}
			if (vt == 10 && t.matches()) {
				// midnight reads as the bare date, as the runtime shows it (probe f/rt.json)
				if (Integer.parseInt(t.group(1)) + Integer.parseInt(t.group(2)) + Integer.parseInt(t.group(3)) == 0) return "1970-01-01";
				return String.format("1970-01-01T%02d:%02d:%02d", Integer.parseInt(t.group(1)), Integer.parseInt(t.group(2)), Integer.parseInt(t.group(3)));
			}
			return s;
		}

		void readSummary(Rec k) {
			Report.Summary s = new Report.Summary();
			s.rec = k;
			Rec b = k.self(126);
			Cur c = b.cur();
			s.operation = c.u8();
			c.u8();
			s.nth = c.u16();
			s.field = c.s();
			s.fieldKind = c.u8();
			s.fieldIndex = c.s16();
			s.field2 = c.s();
			s.field2Kind = c.u8();
			s.field2Index = c.s16();
			Cur o = k.cur();
			// 127 own: u16 1 (a report's summary; 2 a chart's), u16 the group from 1 (0 a grand total) (probes w3/logic sa1..sa3)
			s.owner = o.u16();
			s.group = o.u16() - 1;
			Def d = def(k);
			// the runtime's 113 name is empty and its heading holds the summary's name ("Sum of @x")
			s.name = d.name == null || d.name.isEmpty() ? (d.heading == null ? "" : d.heading) : d.name;
			s.valueType = d.valueType;
			s.length = d.bytes;
			r.summaries.add(s);
		}

		void readRunningTotal(Rec k) {
			Report.RunningTotal t = new Report.RunningTotal();
			t.rec = k;
			Def d = def(k);
			t.name = d.name;
			t.valueType = d.valueType;
			t.length = d.bytes;
			Rec b = k.self(126);
			Cur c = b.cur();
			t.operation = c.u8();
			c.u8();
			t.nth = c.u16();
			t.field = c.s();
			t.fieldKind = c.u8();
			t.fieldIndex = c.s16();
			t.field2 = c.s();
			t.field2Kind = c.u8();
			t.field2Index = c.s16();
			try {
				Cur o = k.cur();
				t.resetType = o.u8();
				// a field or formula: str, u8 kind, s16 index ("@Prov" 1 -1; "T.F" 0 and its 115 index;
				// "@Running_Total_Condition_Formula" 1 and its 119 index, or -1) (oracle rtm 0015, 0029)
				if (t.resetType == 2) t.resetGroup = o.u16() - 1;
				else if (t.resetType == 1 || t.resetType == 3) {
					t.resetText = o.s();
					t.resetKind = o.u8();
					int i = o.s16();
					if (t.resetType == 3) t.resetFormula = i; else t.resetIndex = i;
				}
				t.evalType = o.u8();
				if (t.evalType == 2) t.evalGroup = o.u16() - 1;
				else if (t.evalType == 1 || t.evalType == 3) {
					t.evalText = o.s();
					t.evalKind = o.u8();
					int i = o.s16();
					if (t.evalType == 3) t.evalFormula = i; else t.evalIndex = i;
				}
			} catch (RuntimeException e) {
				// a shorter record: no conditions
			}
			r.runningTotals.add(t);
		}

		/** 129 (over 113): str the SQL, u8 0, u8 1, u16 count, the database fields it names (str "Table.Field", u8 0, u16 its 115). */
		void readSqlExpression(Rec k) {
			Report.SqlExpression e = new Report.SqlExpression();
			Def d = def(k);
			e.name = d.name;
			e.rec = k;
			e.valueType = d.valueType;
			e.length = d.bytes;
			try {
				Cur c = k.cur();
				e.text = c.s();
				c.u8();
				c.u8();
				int n = c.u16();
				for (int i = 0; i < n; i++) {
					e.fields.add(c.s());
					c.u8();
					c.u16();
				}
			} catch (RuntimeException x) {
				// a shorter record: no fields
			}
			r.sqlExpressions.add(e);
		}

		void readAlert(Rec k) {
			try {
				Report.Alert a = new Report.Alert();
				a.rec = k;
				Cur c = k.cur();
				a.name = c.s();
				a.message = c.s();
				c.s();
				byte[] b = k.body;
				int at = c.p;
				a.enabled = at + 1 < b.length && b[at + 1] != 0;
				if (b.length >= 14) {
					a.condition = ((b[b.length - 14] & 0xff) << 8) | (b[b.length - 13] & 0xff);
					a.messageFormula = ((b[b.length - 12] & 0xff) << 8) | (b[b.length - 11] & 0xff);
				}
				if (a.name != null) r.alerts.add(a);
			} catch (RuntimeException e) {
				// an alert that does not read is left out
			}
		}

		void readSort(Rec k) {
			Cur c = k.cur();
			String field = c.s();
			// str field, u8 kind (1 formula, 2 summary), u16 index, u8 direction
			int kind = c.u8(), idx = c.u16(), dir = c.u8();
			// a 41 on a summary (kind 2) sorts a group's groups (the Group Sort Expert), not the records (oracle: rt.rpt)
			if (kind == 2) {
				Report.GroupSort g = new Report.GroupSort();
				g.rec = k;
				g.summary = field;
				g.summaryIndex = idx;
				g.direction = dir;
				r.groupSorts.add(g);
				return;
			}
			Report.Sort s = new Report.Sort();
			s.rec = k;
			s.field = field;
			s.direction = dir;
			r.sorts.add(s);
		}

		// ---- page ------------------------------------------------------------------------

		void readPage(Rec body) {
			Rec m = body.kid(102);
			for (Rec k : body.kids) {
				if (k.tag == 398 && k.body.length >= 8) {
					Cur c = k.cur();
					r.page.width = c.s32();
					r.page.height = c.s32();
				}
				if (k.tag == 5) r.page.noPrinter = true;
			}
			int[] size = rptkit.core.ReportSettings.pageSize(body, r.page.width, r.page.height);
			r.page.width = size[0];
			r.page.height = size[1];
			// record 102 nested in the report body carries the margins
			Rec rep102 = body; // the report body itself is a 102 record: [1..] four margins
			Cur c = new Cur(rep102.body, rep102.own);
			c.u8();
			c.skip(2);
			int left = c.s32(), right = c.s32(), top = c.s32(), bottom = c.s32();
			if (left != Integer.MIN_VALUE) {
				r.page.marginLeft = left;
				r.page.marginRight = right;
				r.page.marginTop = top;
				r.page.marginBottom = bottom;
				r.page.defaultMargins = false;
			}
		}

		/** 108: str, str, s32 detail width, s32 height, s32 horizontal gap, s32 vertical gap,
		 *  u8 down-then-across, u8, u8 format groups with multiple columns (probes area_mc*). */
		void readColumns(Rec k) {
			Cur c = k.cur();
			c.s();
			c.s();
			int w = c.s32(), h = c.s32(), hg = c.s32(), vg = c.s32();
			boolean down = c.u8() != 0;
			c.u8();
			boolean groups = c.u8() != 0;
			for (Area a : r.areas) {
				if (a.kind.equals("Detail")) {
					a.detailWidth = w;
					a.horizontalGap = hg;
					a.verticalGap = vg;
					a.downThenAcross = down;
					a.formatGroupWithMultipleColumn = groups;
				}
			}
		}

		// ---- areas and sections --------------------------------------------------------------

		Area[] readPair(Rec pair) {
			Area[] two = new Area[2];
			int i = 0;
			// 136 own [1] repeat group header on each page, [3] keep group together (probes garea_*)
			boolean repeat = pair.tag == 136 && at(pair.body, pair.own + 1) != 0;
			boolean keepGroup = pair.tag == 136 && at(pair.body, pair.own + 3) != 0;
			for (Rec k : pair.kids) {
				if (k.tag == 229) {
					readGroup(k);
					// 136 own [4..7]: the hierarchical group's indent, twips (oracle: fchier 200, hierd 360)
					Report.Group g = r.groups.get(r.groups.size() - 1);
					g.pair = pair;
					if (pair.tag == 136 && pair.body.length >= pair.own + 8) g.indent = new Cur(pair.body, pair.own + 4).s32();
					continue;
				}
				if (k.tag != 138) continue;
				Area a = readArea(k, pair.tag);
				a.rec = k;
				a.pair = pair;
				Rec code = k.kid(156);
				boolean header = true;
				if (code != null) header = code.cur().u16() != 0;
				if (pair.tag == 134 && !header) continue; // the detail pair's second area is never shown
				a.format.repeatGroupHeader = repeat;
				a.format.keepGroupTogether = keepGroup;
				two[header ? 0 : 1] = a;
				i++;
			}
			return two;
		}

		void readGroup(Rec k) {
			Cur c = k.cur();
			Report.Group g = new Report.Group();
			g.field = c.s();
			int[] b = new int[6];
			for (int i = 0; i < 6; i++) b[i] = c.u8();
			g.formula = b[0] != 0;
			// [2] 6 when a date condition is set, [3] the condition (4 monthly; probe e1), [5] the order
			g.conditionKind = b[2];
			g.dateCondition = b[3];
			g.direction = b[5];
			g.rec = k;
			try {
				g.record = GroupRecord.parse(java.util.Arrays.copyOfRange(k.body, k.own, k.body.length));
				g.formula = g.record.kind == 1;
				g.conditionKind = g.record.dateCondition == 0 ? 0 : 6;
			} catch (RuntimeException e) {
				g.record = null;
			}
			r.groups.add(g);
		}

		Area readArea(Rec k, int pairTag) {
			Area a = new Area();
			Cur c = k.cur();
			c.u16();
			c.s32();
			a.name = c.s();
			Rec code = k.kid(156);
			boolean header = code == null || code.cur().u16() != 0;
			switch (pairTag) {
			case 130: a.kind = header ? "ReportHeader" : "ReportFooter"; break;
			case 132: a.kind = header ? "PageHeader" : "PageFooter"; break;
			case 134: a.kind = "Detail"; break;
			default: a.kind = header ? "GroupHeader" : "GroupFooter"; break;
			}
			Rec fmt = k.kid(255);
			if (fmt != null) readFormat(fmt, a.format, true);
			int idx = 0;
			for (Rec s : k.kids) {
				if (s.tag >= 141 && s.tag <= 153 && (s.tag & 1) == 1) {
					Section sec = readSection(s);
					sec.rec = s;
					sec.area = a;
					sec.index = idx++;
					a.sections.add(sec);
				}
			}
			return a;
		}

		static final String[] SECTION_KINDS = {"ReportHeader", "ReportFooter", "PageHeader", "PageFooter", "Detail",
				"GroupHeader", "GroupFooter"};

		Section readSection(Rec s) {
			Section sec = new Section();
			sec.kind = SECTION_KINDS[(s.tag - 141) / 2];
			Rec b = s.self(140);
			Cur c = b.cur();
			sec.height = c.s32();
			c.s32();
			sec.name = c.s();
			sec.width = r.page.width - r.page.marginLeft - r.page.marginRight;
			Rec fmt = s.kid(255);
			if (fmt != null) readFormat(fmt, sec.format, false);
			for (Rec o : s.kids) {
				Obj obj = readObject(o);
				if (obj != null) {
					obj.rec = o;
					obj.section = sec;
					obj.sectionName = sec.name;
					sec.objects.add(obj);
				}
			}
			return sec;
		}

		/** 255 over 254: the Section Expert. */
		void readFormat(Rec fmt, Format f, boolean area) {
			Rec b = fmt.self(254);
			byte[] x = b.body;
			int o = b.own;
			f.suppress = at(x, o + 6) == 0;
			f.keepTogether = at(x, o + 14) != 0;
			f.hideForDrillDown = at(x, o + 8) == 0;
			f.newPageBefore = at(x, o + 10) != 0;
			f.newPageAfter = at(x, o + 12) != 0;
			f.suppressIfBlank = at(x, o + 16) != 0;
			f.resetPageNumberAfter = at(x, o + 18) != 0;
			f.printAtBottomOfPage = at(x, o + 20) != 0;
			f.underlay = at(x, o + 22) != 0;
			f.backgroundColor = new Cur(x, o + 23).s32();
			Cur c = new Cur(x, o + 35);
			f.cssClass = c.s();
			f.relativePositions = at(x, c.p + 5) != 0; // [45] with no CSS class (probes c1 sec_EnableRelativePositions, e4)
			slots(fmt, area ? AREA_FORMULAS : SECTION_FORMULAS, f.conditionFormulas);
		}

		/** A condition formula as inspect shows it: its text, or {"Text", "Syntax": "Basic"} in Basic syntax. */
		static Object shown(Report.Formula f) {
			if (!f.basic) return f.text;
			Map<String, Object> m = new java.util.LinkedHashMap<>();
			m.put("Text", f.text);
			m.put("Syntax", "Basic");
			return m;
		}

		static int at(byte[] b, int i) { return i < b.length ? b[i] & 0xff : 0; }

		/** The condition formula slots that end a record's own fields: string, flag byte, formula index. */
		void slots(Rec rec, String[] names, Map<String, Object> out) {
			Cur c = rec.cur();
			for (int i = 0; c.more(); i++) {
				String ref = c.s();
				int flag = c.u8();
				int idx = c.s16();
				if (i < names.length && names[i] != null && idx >= 0 && idx < r.formulas.size()) {
					out.put(names[i], shown(r.formulas.get(idx)));
				}
			}
		}

		// ---- objects ---------------------------------------------------------------------

		/**
		 * A placement value of record 190: u16 below 0x8000, else u32 with its top bit set (oracle probes: Top 32768 is
		 * 80008000, 40000 80009c40, 70000 80011170).
		 */
		static int placement(Cur c) {
			int v = c.u16();
			return (v & 0x8000) == 0 ? v : ((v & 0x7fff) << 16) | c.u16();
		}

		Obj readObject(Rec o) {
			String kind;
			switch (o.tag) {
			case 159: case 161: kind = "Field"; break;
			case 163: kind = "Subreport"; break;
			case 165: kind = "Text"; break;
			case 167: kind = "FieldHeading"; break;
			case 170: kind = "Line"; break;
			case 172: kind = "Box"; break;
			case 175: kind = "Picture"; break;
			case 177: kind = "BlobField"; break;
			case 180: kind = "Chart"; break;
			case 185: kind = "Crosstab"; break;
			case 386: kind = "Flash"; break;
			default: return null;
			}
			Obj obj = new Obj();
			obj.kind = kind;
			obj.tag = o.tag;
			Rec b = o.self(158);
			if (b != null) {
				Cur c = b.cur();
				obj.width = c.s32();
				obj.height = c.s32();
				c.s32();
				c.s32();
				obj.name = c.s();
			}
			Rec place = o.kid(190);
			if (place != null) {
				Cur c = place.cur();
				obj.left = placement(c);
				obj.top = placement(c);
			}
			Rec fmt = o.kid(253);
			if (fmt != null) readObjectFormat(fmt, obj);
			Rec border = o.kid(237);
			if (border != null) readBorder(border, obj);
			Rec fc = o.kid(257);
			if (fc != null) {
				obj.fontColor = fc.self(256).cur().s32();
				Rec font = fc.kid(8);
				if (font != null) obj.font = font(font);
				slots(fc, FONT_FORMULAS, obj.fontFormulas);
			}
			// The object format's slot 10 is the Display String formula, which the runtime
			// shows in the field format's common part (4 invoice original). [D]
			Object display = obj.formatFormulas.remove("DisplayString");
			switch (o.tag) {
			case 159: case 161:
				readField(o, obj);
				if (display != null) {
					if (obj.fieldFormat == null) obj.fieldFormat = new Report.FieldFormat();
					obj.fieldFormat.commonFormulas.put("DisplayString", display);
				}
				break;
			case 165: case 167: {
				readText(o, obj);
				Rec t = o.self(165);
				if (t != null) {
					// 165 own (16 bytes): [3] suppress if duplicated, [5] suppress embedded field
					// blank lines, [6..7] u16 maximum number of lines, last byte 1 for a field heading
					obj.textSuppressIfDuplicated = at(t.body, t.own + 3) != 0;
					obj.suppressEmbeddedBlankLines = at(t.body, t.own + 5) != 0;
					obj.maxLines = new Cur(t.body, t.own + 6).u16();
				}
				if (o.tag == 165 && o.body.length > o.own && o.body[o.body.length - 1] != 0) obj.kind = "FieldHeading";
				// a field heading's kid 358 names the field object it heads (2_cities, 4 invoice)
				Rec fon = o.kid(358);
				if (fon != null) obj.fieldObjectName = fon.cur().str();
				break;
			}
			case 170: case 172: readLineBox(o, obj); break;
			case 163: readSubreportObject(o, obj); break;
			case 185: crossTabParts(o, obj); break;
			case 386: {
				// a Flash object (oracle probes f1..f19): 386 own (see Report.Obj), its fallback picture's 189 and 9 as a picture's
				Rec f = o.self(386);
				if (f != null) {
					Cur c = f.cur();
					c.u16();
					obj.swfStream = c.s32();
					c.s();
					obj.swfSize = c.s32();
					c.s32();
					obj.originalWidth = c.u16();
					obj.originalHeight = c.u16();
				}
				Rec pf = o.kid(9);
				if (pf != null) {
					Cur c = pf.cur();
					obj.cropLeft = placement(c);
					obj.cropTop = placement(c);
					obj.cropRight = placement(c);
					obj.cropBottom = placement(c);
				}
				Rec ref = o.kid(189);
				if (ref != null) {
					obj.embedding = ref.cur().s32();
					picture(obj);
				}
				break;
			}
			case 175: {
				// 9: crop left, top, right, bottom (probes crop_*; each as a placement value, 70000 is 80011170), s32 x and y scale in
				// thousandths, then the four crops again as s32
				Rec pf = o.kid(9);
				if (pf != null) {
					Cur c = pf.cur();
					obj.cropLeft = placement(c);
					obj.cropTop = placement(c);
					obj.cropRight = placement(c);
					obj.cropBottom = placement(c);
					obj.scaleX = c.s32();
					obj.scaleY = c.s32();
				}
				Rec ref = o.kid(189);
				if (ref != null) {
					obj.embedding = ref.cur().s32();
					picture(obj);
				}
				break;
			}
			default: break;
			}
			return obj;
		}

		/**
		 * 252 own: [1] visible [2] alignment [5] keep together [7] not close at page break
		 * [9] can grow; at [15] str hyperlink text, u16 rotation in degrees, str CSS class,
		 * s32, str tool tip, u8 hyperlink type, ..., last byte repeat on horizontal pages
		 * (probes obj_*).
		 */
		/** A cross-tab's cells and labels (161 fields, 167 texts), in file order, as objects of their own. */
		void crossTabParts(Rec o, Obj ct) {
			for (Rec k : o.kids) {
				if (k.tag == 161 || k.tag == 167) {
					Obj p = readObject(k);
					if (p == null) continue;
					if (k.tag == 167) p.kind = "Text";
					p.rec = k;
					p.owner = ct;
					ct.parts.add(p);
				} else {
					crossTabParts(k, ct);
				}
			}
		}

		void readObjectFormat(Rec fmt, Obj obj) {
			Rec b = fmt.self(252);
			byte[] x = b.body;
			int o = b.own;
			obj.suppress = at(x, o + 1) == 0;
			obj.alignment = at(x, o + 2);
			obj.keepTogether = at(x, o + 5) != 0;
			obj.closeAtPageBreak = at(x, o + 7) == 0;
			obj.canGrow = at(x, o + 9) != 0;
			Cur c = new Cur(x, o + 15);
			obj.hyperlinkText = c.s();
			obj.rotation = c.u16();
			obj.cssClass = c.s();
			c.s32();
			obj.toolTip = c.s();
			obj.hyperlinkType = c.u8();
			obj.repeatOnHorizontalPages = x.length > 0 && at(x, x.length - 1) != 0;
			slots(fmt, OBJECT_FORMULAS, obj.formatFormulas);
			// slot 13 of a picture's object format holds its Graphic Location formula (oracle probe pc4)
			int gl = slotIndex(fmt, 13);
			if (gl >= 0 && gl < r.formulas.size()) obj.graphicLocation = r.formulas.get(gl);
		}

		/** The formula index in slot n of a record's condition slots, or -1. */
		static int slotIndex(Rec rec, int n) {
			Cur c = rec.cur();
			for (int i = 0; c.more(); i++) {
				c.s();
				c.u8();
				int idx = c.s16();
				if (i == n) return idx;
			}
			return -1;
		}

		void readBorder(Rec border, Obj obj) {
			Rec b = border.self(236);
			Cur c = b.cur();
			obj.leftLine = c.u8();
			obj.rightLine = c.u8();
			obj.topLine = c.u8();
			obj.bottomLine = c.u8();
			c.u8();
			obj.tightHorizontal = c.u8() != 0;
			c.skip(3);
			obj.dropShadow = c.u8() != 0;
			obj.borderColor = c.s32();
			obj.backColor = c.s32();
			obj.lineThickness = c.s32();
			byte[] x = flat(b);
			obj.cornerWidth = new Cur(x, 26).u16();
			obj.cornerHeight = new Cur(x, 28).u16();
			slots(border, BORDER_FORMULAS, obj.borderFormulas);
		}

		static Report.Font font(Rec k) {
			Cur c = k.cur();
			Report.Font f = new Report.Font();
			f.name = c.s();
			f.family = c.u8();
			f.pitch = c.u8();
			f.charset = c.u8();
			int points = c.u16();
			c.u8();
			f.italic = c.u8() != 0;
			c.u8();
			f.underline = c.u8() != 0;
			c.u8();
			f.strikeout = c.u8() != 0;
			f.weight = c.u16();
			int twips = c.s32();
			f.size = twips > 0 ? twips / 20.0 : points;
			return f;
		}

		void readField(Rec o, Obj obj) {
			// 159 own: str reference, u8 kind, u16 index, s32, u16, u16 code, u8 kind. For a
			// special field the index points into the 120 list (see special())
			Cur c = o.self(159).cur(); // a cross-tab cell (161) keeps it in its base
			String ref = c.s();
			int kind = c.u8();
			int idx = c.u16();
			obj.refKind = kind;
			obj.refIndex = idx;
			if (kind == 3) {
				c.s32();
				c.u16();
				obj.specialCode = special(c.left() >= 3 ? c.u16() : -1, idx);
			}
			obj.dataSource = kind == 3 ? SpecialNames.name(obj.specialCode) : fieldForm(ref, kind, idx);
			Rec ff = o.kid(234);
			if (ff != null) obj.fieldFormat = readFieldFormat(ff);
		}

		/** A record's fields from its deepest base up, as one run of bytes. */
		static byte[] flat(Rec rec) {
			byte[] base = rec.base != null ? flat(rec.base) : new byte[0];
			byte[] out = new byte[base.length + rec.body.length - rec.own];
			System.arraycopy(base, 0, out, 0, base.length);
			System.arraycopy(rec.body, rec.own, out, base.length, rec.body.length - rec.own);
			return out;
		}

		static String str(String s) { return s == null ? "" : s; }

		Report.FieldFormat readFieldFormat(Rec ff) {
			Report.FieldFormat f = new Report.FieldFormat();
			Rec common = ff.kid(241);
			if (common != null) {
				byte[] x = flat(common.self(240));
				f.suppressIfDuplicated = at(x, 1) != 0; // probe com_sid
				f.systemDefault = at(x, 3) != 0;
				slots(common, COMMON_FORMULAS, f.commonFormulas);
			}
			// Two 249s: the first is the currency format, the second the number format.
			List<Rec> nums = ff.kids(249);
			Rec num = nums.isEmpty() ? null : nums.get(nums.size() - 1);
			if (num != null && num.self(248) != null) {
				byte[] x = flat(num.self(248));
				f.suppressIfZero = at(x, 1) != 0;
				f.negative = at(x, 2);
				f.thousands = at(x, 4) != 0;
				f.leadZero = at(x, 6) != 0;
				f.decimals = at(x, 8);
				f.rounding = at(x, 9);
				f.currencyFormat = at(x, 10);
				f.oneSymbolPerPage = at(x, 12) != 0;
				f.currencyPosition = at(x, 13);
				Cur c = new Cur(x, 14);
				f.thousandSymbol = str(c.str());
				f.decimalSymbol = str(c.str());
				f.currencySymbol = str(c.str());
				// after the symbols (at [32] when they are one character each): u8, u8 allow field
				// clipping, u8, u8 accounting format, u8, u8 reverse sign, str zero value string
				// ("<Default Format>" when none) (probes num_*)
				int q = c.p;
				f.allowClipping = at(x, q + 1) != 0;
				f.accounting = at(x, q + 3) != 0;
				f.reverseSign = at(x, q + 5) != 0;
				String z = new Cur(x, q + 6).str();
				f.zeroValue = z == null || z.equals("<Default Format>") ? null : z;
			}
			// 239 over 238: a boolean's output format, u8 (0 TrueOrFalse, 2 YesOrNo: e3, e5)
			Rec bool = ff.kid(239);
			if (bool != null && bool.self(238) != null) f.booleanFormat = at(flat(bool.self(238)), 0);
			Rec date = ff.kid(243);
			if (date != null && date.self(242) != null) {
				byte[] x = flat(date.self(242));
				f.dateOrder = at(x, 0);
				f.year = at(x, 1);
				f.month = at(x, 2);
				f.day = at(x, 3);
				f.dayOfWeekType = at(x, 4);
				f.dateSystemType = at(x, 5);
				f.era = at(x, 6);
				f.calendar = at(x, 7);
				// at [8]: str prefix, first, second and suffix separators, str day-of-week
				// separator, u8 day-of-week position, u8 day-of-week enclosure (probes date_*)
				Cur c = new Cur(x, 8);
				f.datePrefix = str(c.str());
				f.dateFirst = str(c.str());
				f.dateSecond = str(c.str());
				f.dateSuffix = str(c.str());
				f.dayOfWeekSeparator = str(c.str());
				f.dayOfWeekPosition = c.u8();
				f.dayOfWeekEnclosure = c.u8();
			}
			Rec time = ff.kid(247);
			if (time != null && time.self(246) != null) {
				byte[] x = flat(time.self(246));
				f.timeBase = at(x, 0);
				f.ampm = at(x, 1);
				f.hour = at(x, 2);
				f.minute = at(x, 3);
				f.second = at(x, 4);
				Cur c = new Cur(x, 5);
				f.am = str(c.str());
				f.pm = str(c.str());
				f.hourMinute = str(c.str());
				f.minuteSecond = str(c.str());
			}
			Rec dt = ff.kid(245);
			if (dt != null && dt.self(244) != null) {
				byte[] x = flat(dt.self(244));
				f.dateTimeOrder = at(x, 0);
				f.dateTimeSeparator = str(new Cur(x, 1).str());
			}
			Rec st = ff.kid(251);
			if (st != null && st.self(250) != null) {
				// 250: [13..14] u16 maximum lines, [15] text format, [21..24] s32 character
				// spacing, [25] reading order (probes str_*)
				byte[] x = flat(st.self(250));
				f.stringMaxLines = new Cur(x, 13).u16();
				f.textFormat = at(x, 15);
				f.stringCharSpacing = new Cur(x, 21).s32();
				f.stringReadingOrder = at(x, 25);
			}
			return f;
		}

		/** The value type of what a field object or a text element shows. */
		int refValueType(int kind, int i, int specialCode) {
			switch (kind) {
			case 0: return i >= 0 && i < r.dbFields.size() ? r.dbFields.get(i).valueType : -1;
			case 1: return i >= 0 && i < r.formulas.size() ? r.formulas.get(i).valueType : -1;
			case 2: return i >= 0 && i < r.summaries.size() ? r.summaries.get(i).valueType : -1;
			case 3: {
				int t = SpecialNames.type(specialCode);
				if (t >= 0) return t;
				return i >= 0 && i < r.specials.size() ? r.specials.get(i).valueType : -1;
			}
			case 4: return 11;
			case 5: return i >= 0 && i < r.parameters.size() ? r.parameters.get(i).valueType : -1;
			case 9: return i >= 0 && i < r.runningTotals.size() ? r.runningTotals.get(i).valueType : -1;
			default: return -1;
			}
		}

		/** A field reference in its formula form. */
		String fieldForm(String ref, int kind, int idx) {
			if (ref == null) return null;
			switch (kind) {
			case 0: return "{" + ref + "}";
			case 3: return specialName(idx);
			default:
				if (ref.startsWith("@") || ref.startsWith("?") || ref.startsWith("#") || ref.startsWith("%")) return "{" + ref + "}";
				return ref;
			}
		}

		/**
		 * A special field's code: the 120 list's, which holds codes 0..17; past those (the
		 * fields 159 and 196 keep a code of 18 or more, probe e6) the field's own. The own
		 * code is not the field's number for the listed ones in designer files (2_cities,
		 * SampleReport), so the list comes first.
		 */
		int special(int own, int idx) {
			if (own >= 18) return own;
			int listed = specialCode(idx);
			return listed >= 0 ? listed : own;
		}

		int specialCode(int idx) {
			return idx >= 0 && idx < r.specials.size() ? r.specials.get(idx).code : -1;
		}

		String specialName(int idx) {
			return SpecialNames.name(specialCode(idx));
		}

		void readText(Rec o, Obj obj) {
			for (Rec p : o.kids(192)) {
				// 192 own (23 bytes): s32 left, right and first-line indent, u8 alignment, s32,
				// u8 line spacing type, s32 line spacing, u8 reading order (probes txt_*)
				Paragraph para = new Paragraph();
				Cur pc = p.cur();
				para.leftIndent = pc.s32();
				para.rightIndent = pc.s32();
				para.firstLineIndent = pc.s32();
				para.alignment = pc.u8();
				pc.s32();
				para.spacingType = pc.u8();
				para.spacing = pc.s32();
				para.readingOrder = pc.u8();
				for (Rec e : p.kids) {
					if (e.tag == 194) {
						Element el = new Element();
						Cur ec = e.cur();
						el.text = ec.s();
						el.charSpacing = ec.left() >= 4 ? ec.s32() : 0;
						Rec fc = e.kid(257);
						if (fc != null) {
							el.color = fc.self(256).cur().s32();
							Rec f = fc.kid(8);
							if (f != null) el.font = font(f);
						}
						para.elements.add(el);
					} else if (e.tag == 196) {
						Element el = new Element();
						Cur c = e.cur();
						String ref = c.s();
						int kind = c.left() >= 3 ? c.u8() : -1;
						int idx = c.left() >= 2 ? c.u16() : -1;
						el.refKind = kind;
						el.refIndex = idx;
						int code = -1;
						if (kind == 3) {
							c.s32();
							c.u16();
							code = special(c.left() >= 2 ? c.u16() : -1, idx);
						}
						el.field = kind == 3 ? SpecialNames.name(code) : kind >= 0 ? fieldForm(ref, kind, idx) : "{" + ref + "}";
						Rec ff = e.kid(234);
						if (ff != null) el.fieldFormat = readFieldFormat(ff);
						Rec fc = e.kid(257);
						if (fc != null) {
							el.color = fc.self(256).cur().s32();
							Rec f = fc.kid(8);
							if (f != null) el.font = font(f);
						}
						para.elements.add(el);
					}
				}
				obj.paragraphs.add(para);
			}
			if (obj.font == null) {
				for (Paragraph p : obj.paragraphs) {
					for (Element e : p.elements) {
						if (e.font != null) {
							obj.font = e.font;
							obj.fontColor = e.color;
							break;
						}
					}
					if (obj.font != null) break;
				}
			}
		}

		void readLineBox(Rec o, Obj obj) {
			Rec b = o.self(169);
			Cur c = b.cur();
			obj.endSectionIndex = c.u16();
			obj.right = placement(c); // the same form as 190's (oracle: Right 40000 is 80009c40)
			obj.bottom = placement(c);
			c.u8();
			obj.extendToBottom = c.u8() != 0;
			if (o.tag == 172) obj.closeBorder = o.cur().u16() != 0;
			// The runtime reports the smaller of the two x positions as Left (a box drawn
			// right to left across sections: e1 boxX).
			if (obj.right < obj.left) {
				int t = obj.left;
				obj.left = obj.right;
				obj.right = t;
			}
			obj.lineStyle = Math.max(Math.max(obj.leftLine, obj.rightLine), Math.max(obj.topLine, obj.bottomLine));
		}

		/**
		 * 163 own: s32 Subdocument number, u16, u16 on demand, two condition slots (on-demand
		 * caption, preview tab caption), u16 suppress blank subreport, str on-demand caption,
		 * str preview tab caption (probes sub_*). The subreport's name is its subdocument's.
		 */
		void readSubreportObject(Rec o, Obj obj) {
			Cur c = o.cur();
			obj.subdocument = c.s32();
			c.u16();
			obj.onDemand = c.u16() != 0;
			String[] names = {"OnDemandCaption", "PreviewTabCaption"};
			for (int i = 0; i < 2 && c.more(); i++) {
				c.s();
				c.u8();
				int idx = c.s16();
				if (idx >= 0 && idx < r.formulas.size()) obj.subreportFormulas.put(names[i], shown(r.formulas.get(idx)));
			}
			obj.suppressBlank = c.u16() != 0;
			obj.onDemandCaption = c.s();
			obj.previewTabCaption = c.s();
			obj.subreportName = "";
			// 260 (over 259) holds the links: 262 = parameter id, main report field, its kind and index
			Rec links = o.kid(260);
			if (links != null) {
				for (Rec l : links.kids(262)) {
					Cur d = l.cur();
					int param = d.u16();
					String field = d.s();
					int kind = d.u8();
					d.u16();
					// a link that also selects on the subreport's field carries 5 more bytes
					// (s32, u8), one that does not 2 (u16): 21 of 21 links in the corpus and new files
					boolean selects = d.left() >= 5;
					String sk = "", si = "";
					if (selects) {
						d.u8();
						d.u8();
						sk = String.valueOf(d.u8());
						si = String.valueOf(d.u16());
					}
					obj.subreportLinks.add(new String[] {String.valueOf(param), field, selects ? "1" : "0", sk, si});
				}
			}
		}

		/**
		 * The picture's bytes, from its Embedding N storage (a BMP). The runtime rebuilds it as
		 * a 24-bit BMP: 54 header bytes plus the rows padded to 4 bytes, so a 32-bit picture
		 * shrinks by a quarter (39 of 39 corpus pictures). Below 24 bits, the stored palette
		 * offset and depth are kept (none seen).
		 */
		void picture(Obj obj) {
			String pre = storage.isEmpty() ? "" : storage + "/";
			byte[] d = ole.raw(pre + "Embedding " + obj.embedding + "/CONTENTS");
			if (d == null) return;
			if (d.length >= 30 && d[0] == 'B' && d[1] == 'M') {
				long off = u32le(d, 10);
				long w = s32le(d, 18), h = Math.abs((long) s32le(d, 22));
				int bpp = (d[28] & 0xff) | ((d[29] & 0xff) << 8);
				if (bpp >= 24) {
					bpp = 24;
					off = 54;
				}
				long stride = (w * bpp + 31) / 32 * 4;
				obj.pictureBytes = off + stride * h;
				obj.pictureType = "Bitmap";
			}
		}

		static int s32le(byte[] b, int o) {
			return (b[o] & 0xff) | ((b[o + 1] & 0xff) << 8) | ((b[o + 2] & 0xff) << 16) | ((b[o + 3] & 0xff) << 24);
		}

		static long u32le(byte[] b, int o) { return s32le(b, o) & 0xffffffffL; }

		void resolveEndSections() {
			List<Section> all = r.sections();
			for (Section s : all) {
				for (Obj o : s.objects) {
					if ((o.tag == 170 || o.tag == 172) && o.endSectionIndex >= 0 && o.endSectionIndex < all.size()) {
						o.endSectionName = all.get(o.endSectionIndex).name;
					}
				}
			}
		}

		// ---- data source (QESession) ----------------------------------------------------------

		void readQe() throws IOException {
			byte[] qe = ole.plain(storage.isEmpty() ? "QESession" : storage + "/QESession");
			if (qe == null) return;
			QeReader.read(qe, r);
		}

		// ---- subreports --------------------------------------------------------------------

		void readSubreports() throws IOException {
			if (!storage.isEmpty()) return;
			for (Section s : r.sections()) {
				for (Obj o : s.objects) {
					if (o.tag != 163 || o.subreportName == null) continue;
					String st = "Subdocument " + o.subdocument;
					if (!ole.hasStorage(st)) continue;
					Report seen = null;
					for (Report x : r.subreports) if (x.storage.equals(st)) seen = x;
					if (seen != null) {
						if (o.subreportName.isEmpty()) o.subreportName = seen.name;
						o.importLocation = seen.importLocation;
						continue;
					}
					Report sub = readScope(ole, st, o.onDemandCaption);
					if (o.subreportName.isEmpty()) o.subreportName = sub.name;
					o.importLocation = sub.importLocation;
					// A subreport's sections are as wide as the object that shows it.
					for (Section ss : sub.sections()) ss.width = o.width;
					for (String[] l : o.subreportLinks) {
						int id = Integer.parseInt(l[0]);
						String param = null;
						for (Report.Parameter p : sub.parameters) if (p.id == id) param = p.name;
						String main = l[1].startsWith("@") || l[1].startsWith("?") ? "{" + l[1] + "}" : "{" + l[1] + "}";
						String text = main + " -> {?" + param + "}";
						// the subreport's field: 0 a database field (its 115 index), 1 a formula (its index)
						String selected = l[2].equals("1") ? main : "";
						if (l[2].equals("1") && !l[3].isEmpty()) {
							int k = Integer.parseInt(l[3]), ix = Integer.parseInt(l[4]);
							if (k == 1 && ix < sub.formulas.size()) selected = "{@" + sub.formulas.get(ix).name + "}";
							else if (k == 5 && ix < sub.parameters.size()) selected = "{?" + sub.parameters.get(ix).name + "}";
							else if (k == 0 && ix < sub.dbFields.size()) {
								Report.DbField df = sub.dbFields.get(ix);
								String table = null;
								for (Report.Table tb : sub.tables) for (Report.DbField tf : tb.fields) if (table == null && tf.id == df.id && tf.name.equalsIgnoreCase(df.name)) table = tb.alias;
								if (table != null) selected = "{" + table + "." + df.name + "}";
							}
						}
						if (l[2].equals("1")) text += " (selects " + selected + ")";
						o.links.add(new String[] {param, main, selected});
						sub.subreportLinks.add(text);
					}
					r.subreports.add(sub);
				}
			}
		}

		/** The fonts, in the order their font records (8) come in the main report's records, then the subreports'. */
		void fonts(List<Rec> top) throws IOException {
			if (!storage.isEmpty()) return;
			Set<String> names = new LinkedHashSet<>();
			collect(top, names);
			for (Report s : r.subreports) collect(ole.contentsTree(s.storage), names);
			r.fonts.addAll(names);
		}

		void collect(List<Rec> recs, Set<String> names) {
			for (Rec k : recs) {
				if (k.tag == 8) {
					// 8 own: str face, u8 family, u8 pitch, then the size and style (the first record of a face gives them)
					Cur c = k.cur();
					String name = c.s();
					if (names.add(name)) {
						int fam = c.u8(), pitch = c.u8();
						r.fontFamilies.put(name, new int[] {fam, pitch});
					}
				}
				collect(k.kids, names);
			}
		}

		/** A summary is listed when a field object shows it (field reference kind 2). */
		void markUsedSummaries() {
			for (Report.Group g : r.groups) g.valueType = fieldValueType(g.field);
			for (Section s : r.sections()) {
				for (Obj o : s.objects) {
					if (o.refKind == 2 && o.refIndex >= 0 && o.refIndex < r.summaries.size()) r.summaries.get(o.refIndex).used = true;
					if (o.tag == 159) {
						o.valueType = refValueType(o.refKind, o.refIndex, o.specialCode);
						if (o.refKind == 4) groupName(o);
					}
					for (Obj p : o.parts) if (p.tag == 161 && p.refKind != 4) p.valueType = refValueType(p.refKind, p.refIndex, p.specialCode);
					for (Paragraph p : o.paragraphs) {
						for (Element e : p.elements) {
							if (e.field != null) e.valueType = refValueType(e.refKind, e.refIndex, -1);
							if (e.field != null && e.refKind == 4) e.shown = groupNameForm(e.refIndex);
						}
					}
				}
			}
		}

		/**
		 * A group name field (kind 4): the index points into the 121 list, whose [1..2] is the
		 * group, from 0. The runtime names it GroupName ({field}) and, for a date group,
		 * GroupName ({field}, "monthly"); its type is the group field's (probe e1). [P]
		 */
		void groupName(Obj o) {
			String n = groupNameForm(o.refIndex);
			if (n == null) return;
			o.valueType = fieldValueType(r.groups.get(r.groupNames.get(o.refIndex).group).field);
			o.dataSource = n;
		}

		String groupNameForm(int refIndex) {
			if (refIndex < 0 || refIndex >= r.groupNames.size()) return null;
			int g = r.groupNames.get(refIndex).group;
			if (g < 0 || g >= r.groups.size()) return null;
			Report.Group grp = r.groups.get(g);
			String f = grp.field.startsWith("{") ? grp.field : "{" + grp.field + "}";
			// a date, time or date-time group always names its condition: "daily" is condition 0 (oracle: gdR, gn1)
			int c = Report.Group.condition(fieldValueType(grp.field), grp.conditionKind, grp.dateCondition);
			return "GroupName (" + f + (c < 0 ? "" : ", \"" + Report.Group.CONDITIONS[c] + "\"") + ")";
		}

		/** The value type of a field named as records store it ("Table.Field", "@f", "?p"). */
		int fieldValueType(String ref) {
			if (ref == null) return -1;
			String n = ref.startsWith("{") && ref.endsWith("}") ? ref.substring(1, ref.length() - 1) : ref;
			if (n.startsWith("@")) {
				Formula f = r.formula(n.substring(1));
				return f == null ? -1 : f.valueType;
			}
			if (n.startsWith("?")) {
				for (Report.Parameter p : r.parameters) if (p.name.equalsIgnoreCase(n.substring(1))) return p.valueType;
				return -1;
			}
			int dot = n.lastIndexOf('.');
			String field = dot < 0 ? n : n.substring(dot + 1);
			String table = dot < 0 ? "" : n.substring(0, dot);
			for (Report.Table t : r.tables) {
				if (!table.equalsIgnoreCase(t.alias) && !table.equalsIgnoreCase(t.name)) continue;
				for (Report.DbField d : t.fields) if (field.equalsIgnoreCase(d.name)) return d.valueType;
			}
			for (Report.DbField d : r.dbFields) if (d.name != null && (d.name.equalsIgnoreCase(n) || d.name.equalsIgnoreCase(field))) return d.valueType;
			return -1;
		}
	}
}
