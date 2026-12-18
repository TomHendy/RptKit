package rptkit.core.edit;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.Date;
import java.util.List;
import rptkit.core.ReportSettings;
import rptkit.core.Tslv;
import rptkit.core.chart.ChartDraw;
import rptkit.core.chart.ChartView;
import rptkit.core.chart.Charts;
import rptkit.core.chart.Tf3;
import rptkit.core.model.Rec;
import rptkit.core.model.Report;

/**
 * The save of the Crystal Reports .NET SDK (13.0.36.5040), done for a report in the designer's form (its records carry
 * schema words) so that an edit writes what the SDK writes for it (oracle: SDK saves of the same edits, exact/):
 * <ul>
 * <li>records RptKit wrote in the runtime's form take the designer's framing (masked, a schema word, 4-byte lengths)
 * and layouts;</li>
 * <li>every scope's report record (100) clears its first save stamp; the main report's second stamp is the save
 * time;</li>
 * <li>each chart takes the next number of its scope's counter (100) for its CHART stream, and its 289 names it;</li>
 * <li>every scope's version list (379) has the SDK's entry with the save time;</li>
 * <li>SummaryInformation: last author, revision number, total editing time and last saved time; the thumbnail goes.</li>
 * </ul>
 */
final class SdkSave {
	private SdkSave() {}

	static final String BUILD = "13.0.36.5040";
	static final int JULIAN_1970 = 2440587;

	static boolean applies(Doc doc) {
		return doc.model.designerForm;
	}

	static void run(Doc doc) throws java.io.IOException {
		long now = System.currentTimeMillis();
		discardData(doc);
		doc.reload();
		if (!doc.hasSavedRecords() && orphans(doc)) doc.reload();
		formulaDeps(doc);
		List<Report> scopes = new ArrayList<>();
		scopes.add(doc.model);
		scopes.addAll(doc.model.subreports);
		boolean anyChart = false;
		draw(doc, scopes);
		for (Report r : scopes) {
			charts(doc, r, opened(doc, r));
			if (!Charts.chartRecords(r).isEmpty()) anyChart = true;
		}
		reportInfo(doc, anyChart);
		sessions(doc, scopes);
		prompts(doc);
		exportOptions(doc);
		java.time.LocalDateTime clock = java.time.LocalDateTime.now();
		for (Report r : scopes) {
			numberDefaults(r);
			formulaLengths(doc, r, clock);
			groupNameLengths(doc, r);
		}
		for (rptkit.core.Report.Part p : doc.src.codec.parts) {
			if (!"salted".equals(p.kind)) continue;
			for (rptkit.core.Report.Segment s : p.segments) {
				if (s.records == null) continue;
				for (Tslv.Record r : s.records.records) frame(r, p.base());
				if (p.base().equals("Contents")) {
					stamps(s.records.records, p.storage().isEmpty(), keepsData(doc, p.storage()), now);
					versions(s.records.records, now);
					normalize(s.records.records, p.storage().isEmpty() ? page(doc.model) : null);
				}
				s.edited = true;
			}
		}
		summary(doc, now);
	}

	// ---- saved data turned off ------------------------------------------------------------------------------

	static final java.util.Set<String> DATA_STREAMS = new java.util.HashSet<>(Arrays.asList("TotallerStream", "SavedRecordsStream",
			"MemoValuesStream", "ViewInformationStream", "FormulaRecordsStream", "ConstantRecordsStream", "DataSourceManager",
			"ReportParametersStream", "AnalysisGridsStream"));

	/**
	 * EnableSaveDataWithReport turned off: every scope's saved data streams go with their Contents records (67, 97 and
	 * their ends), and the scope's counter passes the numbers those streams had.
	 */
	static void discardData(Doc doc) {
		if (!doc.discardData) return;
		rptkit.core.Report codec = doc.src.codec;
		java.util.Map<String, Integer> last = new java.util.HashMap<>();
		for (java.util.Iterator<rptkit.core.Report.Part> it = codec.parts.iterator(); it.hasNext();) {
			rptkit.core.Report.Part p = it.next();
			if (!DATA_STREAMS.contains(p.base())) continue;
			String n = p.entry.name;
			int id = 0;
			if (n.matches(".* [0-9]+l?")) id = Integer.parseInt(n.substring(n.lastIndexOf(' ') + 1).replace("l", ""));
			last.merge(p.storage(), id, Math::max);
			codec.cfb.remove(p.path());
			it.remove();
		}
		for (rptkit.core.Report.Part p : codec.parts) {
			if (!p.base().equals("Contents") || !last.containsKey(p.storage()) || p.segments.isEmpty() || p.segments.get(0).records == null) continue;
			rptkit.core.Report.Segment s = p.segments.get(0);
			List<Tslv.Record> recs = s.records.records;
			recs.removeIf(r -> r.schema == 0x701 && (r.tag() == 67 || r.tag() == 68 || r.tag() == 97 || r.tag() == 98));
			Tslv.Record head = recs.isEmpty() ? null : recs.get(0);
			if (head != null && head.tag() == 100 && last.get(p.storage()) > 0) {
				byte[] b = head.body();
				int at = counterAt(b);
				if (at >= 0) {
					Bytes.put32(b, at, Math.max(Bytes.s32(b, at), last.get(p.storage()) + 1));
					head.setBody(b);
				}
			}
			s.edited = true;
		}
		doc.markEdited();
	}

	// ---- condition formulas without a slot -------------------------------------------------------------------

	/** A condition formula no slot refers to goes: the SDK has a condition formula only through its slot. */
	static boolean orphans(Doc doc) throws java.io.IOException {
		List<Report> scopes = new ArrayList<>();
		scopes.add(doc.model);
		scopes.addAll(doc.model.subreports);
		boolean any = false;
		for (Report r : scopes) {
			if (r.fieldBlock == null) continue;
			List<Rec> fs = new ArrayList<>();
			for (Rec k : r.fieldBlock.kids) if (k.tag == 119) fs.add(k);
			if (fs.size() != r.formulas.size()) continue;
			List<Tslv.Stream> streams = Refs.streams(doc, r);
			java.util.Set<Integer> used = new java.util.HashSet<>();
			Refs.each(streams, (tag, own) -> {
				for (int[] at : Refs.names(own)) {
					int e = at[0] + 4 + at[1];
					if (e + 3 <= own.length && (own[e] & 0xff) == 1) used.add(Bytes.u16(own, e + 1));
					if (e + 4 <= own.length && own[e] == 0 && (own[e + 1] & 0xff) == 1) used.add(Bytes.u16(own, e + 2));
				}
				return null;
			});
			List<Integer> gone = new ArrayList<>();
			for (int i = 0; i < fs.size(); i++) if (r.formulas.get(i).kind == 6 && !used.contains(i)) gone.add(i);
			if (gone.isEmpty()) continue;
			java.util.Map<String, int[]> moves = new java.util.HashMap<>();
			for (int i = 0, n = 0; i < fs.size(); i++) {
				if (gone.contains(i)) {
					n++;
					continue;
				}
				if (n > 0) moves.put("@" + r.formulas.get(i).name + "\0" + i, new int[] {i, i - n});
			}
			Records rs = doc.contents(r);
			for (int i : gone) rs.removeGroup(fs.get(i).src);
			if (!moves.isEmpty()) Refs.each(streams, (tag, own) -> Refs.renumber(own, moves, 1, tag));
			FormulaHandlers.count(r.fieldBlock, -gone.size());
			any = true;
		}
		return any;
	}

	// ---- records the SDK writes in its own form ---------------------------------------------------------------

	/**
	 * A group name field (121) on a string database field or formula has the field's length, at least 16 characters (32
	 * bytes); a chart's group is numbered after the report's.
	 */
	static void groupNameLengths(Doc doc, Report r) throws java.io.IOException {
		if (r.fieldBlock == null) return;
		java.util.Map<String, int[]> qe = qeFields(doc, r);
		java.util.Map<Integer, String> fields = new java.util.HashMap<>();
		for (Tslv.Record x : doc.contents(r).list()) {
			if (x.tag() != 229) continue;
			byte[] b = x.body();
			int n = groupNumber(b);
			if (n > 0 && b.length >= 4) fields.put(n, Bytes.str(b, 0));
		}
		for (Rec k : r.fieldBlock.kids) {
			if (k.tag != 121 || k.src == null || k.body.length < k.own + 3) continue;
			String ref = fields.get(Bytes.u16(k.body, k.own + 1) + 1);
			if (ref == null || ref.isEmpty() || "?#{".indexOf(ref.charAt(0)) >= 0) continue;
			int[] field;
			if (ref.charAt(0) == '@') {
				Report.Formula f = r.formula(ref.substring(1));
				Layered y = f == null || f.rec == null || f.rec.src == null ? null : new Layered(f.rec.src);
				field = y == null || y.level(113) < 0 ? null : def(y.own(y.level(113)), 0);
			} else field = stringField(r, qe, ref);
			if (field == null || field[1] != 11) continue;
			int chars = field[2] < 16 ? 16 : field[2], bytes = field[2] < 16 ? 32 : field[4];
			Layered l = new Layered(k.src);
			int at = l.level(113);
			if (at < 0) continue;
			byte[] o = l.own(at);
			int[] me = def(o, 0);
			if (me == null || me[2] == chars && me[4] == bytes) continue;
			o = o.clone();
			Bytes.put16(o, me[0] + 1, chars);
			Bytes.put32(o, me[3], bytes);
			l.setOwn(at, o);
			l.commit();
		}
	}

	/**
	 * A formula the report uses that the SDK has not compiled yet and that has no dependencies (118) gets them: the last
	 * formula first, and a database field the field block lacks is added (115) as it is first named. At the open that is
	 * every formula in use; at the save, those an edit put in use (see {@link SdkUses}).
	 */
	static void formulaDeps(Doc doc) throws java.io.IOException {
		List<String> storages = new ArrayList<>();
		storages.add(doc.model.storage);
		for (Report s : doc.model.subreports) storages.add(s.storage);
		for (String storage : storages) {
			Report r = scope(doc, storage);
			if (r == null || r.fieldBlock == null) continue;
			java.util.Set<String> used = FormulaHandlers.usedFormulas(doc, r, true);
			java.util.Set<String> compiled = SdkUses.compiled(doc, storage);
			List<String> names = new ArrayList<>();
			for (Report.Formula f : r.formulas) {
				String k = f.name.toLowerCase(java.util.Locale.ROOT);
				if (f.kind == 0 && f.rec != null && f.text != null && used.contains(k) && !compiled.contains(k)) names.add(f.name);
			}
			java.util.Collections.reverse(names);
			for (String name : names) compile(doc, storage, name);
		}
	}

	/** Compiles one formula as the SDK does when it is first used: its dependencies, when it has none. */
	static void compile(Doc doc, String storage, String name) throws java.io.IOException {
		SdkUses.compiled(doc, storage).add(name.toLowerCase(java.util.Locale.ROOT));
		Report r = scope(doc, storage);
		Report.Formula f = r == null || r.fieldBlock == null ? null : r.formula(name);
		if (f == null || f.rec == null || f.kind != 0 || f.text == null || !f.dependencies.isEmpty()) return;
		Layered l = new Layered(f.rec.src);
		int l118 = l.level(118);
		if (l118 < 0 || Bytes.u16(l.own(l118), 0) != 0) return;
		rptkit.core.formula.FormulaChecker.Result res = Fx.check(r, f.text, f.basic, rptkit.core.formula.FormulaChecker.Context.FORMULA);
		if (!res.noErrors()) return;
		boolean added = false;
		for (String ref : inTextOrder(f.text, res.references().get("fields"))) {
			if (ConditionHandlers.dbIndex(r, ref) >= 0) continue;
			Report.DbField d = tableField(r, ref);
			if (d == null || !addField(doc, r, d)) continue;
			added = true;
			doc.reload();
			r = scope(doc, storage);
		}
		if (added) {
			f = r.formula(name);
			l = new Layered(f.rec.src);
			l118 = l.level(118);
		}
		Fx.Compiled c = Fx.compile(r, f.text, f.basic, rptkit.core.formula.FormulaChecker.Context.FORMULA);
		if (!c.ok) return;
		Fx.sdkDeps(r, f.text, c.deps);
		if (c.deps.isEmpty()) return;
		byte[] own = l.own(l118);
		int text = 2 + Bytes.strSize(own, 2);
		l.setOwn(l118, Fx.own118(c.deps, Bytes.str(own, 2), Arrays.copyOfRange(own, text, own.length)));
		l.commit();
		doc.reload();
	}

	static Report scope(Doc doc, String storage) {
		if (doc.model.storage.equals(storage)) return doc.model;
		for (Report s : doc.model.subreports) if (s.storage.equals(storage)) return s;
		return null;
	}

	/** The field references in the order the text first names them (comments left out). */
	static List<String> inTextOrder(String text, java.util.Collection<String> refs) {
		String plain = Fx.stripComments(text).toLowerCase(java.util.Locale.ROOT);
		List<String> out = new ArrayList<>(refs);
		out.sort((a, b) -> Integer.compare(at(plain, a), at(plain, b)));
		return out;
	}

	static int at(String plain, String ref) {
		int i = plain.indexOf("{" + ref.toLowerCase(java.util.Locale.ROOT) + "}");
		return i < 0 ? Integer.MAX_VALUE : i;
	}

	static Report.DbField tableField(Report r, String ref) {
		int dot = ref.lastIndexOf('.');
		if (dot < 0) return null;
		String table = ref.substring(0, dot), name = ref.substring(dot + 1);
		for (Report.Table t : r.tables) {
			if (!t.alias.equalsIgnoreCase(table)) continue;
			for (Report.DbField d : t.fields) if (d.name.equalsIgnoreCase(name)) return d;
		}
		return null;
	}

	/** A database field's 115 after the last one, as {@link NewObjects#addDbField} writes it. */
	static boolean addField(Doc doc, Report r, Report.DbField d) throws java.io.IOException {
		Records rs = doc.contents(r);
		Rec fb = r.fieldBlock;
		int vt = d.valueType == 16 ? 6 : d.valueType;
		int bytes = d.valueType == 16 ? 8 : vt == 9 || vt == 10 || vt == 15 ? SummaryHandlers.lengthOf(vt)[1] : d.length;
		int chars = vt == 11 || vt == 13 ? Math.min(255, bytes / 2) : bytes;
		byte[] own113 = Bytes.cat(Bytes.str(d.name), new byte[] {(byte) vt, (byte) (chars >> 8), (byte) chars}, Bytes.str(""), int32(bytes));
		byte[] own115 = int32(d.id);
		int at = -1;
		for (Rec k : fb.kids) {
			if (k.tag != 115) continue;
			at = rs.end(k.src);
			if (k.body.length - k.own > own115.length) own115 = Arrays.copyOf(own115, k.body.length - k.own);
		}
		if (at < 0) at = rs.indexOf(fb.src);
		Tslv.Record r115 = NewObjects.rec(115, NewObjects.rec(114, NewObjects.rec(113, own113), new byte[0]), own115);
		rs.insert(at + 1, java.util.Collections.singletonList(r115));
		Layered l = new Layered(fb.src);
		byte[] own = l.ownOf(110);
		Bytes.put16(own, 2, Bytes.u16(own, 2) + 1);
		l.setOwnOf(110, own);
		l.commit();
		return true;
	}

	/** Each string formula has the length the SDK works out for it ({@link rptkit.core.formula.StringLength}). */
	static void formulaLengths(Doc doc, Report r, java.time.LocalDateTime now) throws java.io.IOException {
		if (r.fieldBlock == null) return;
		java.util.Map<String, String> groups = new java.util.HashMap<>();
		for (Tslv.Record x : doc.contents(r).list()) {
			if (x.tag() != 229 || x.body().length < 4) continue;
			String f = Bytes.str(x.body(), 0);
			if (f != null && !f.isEmpty()) groups.put(norm(f), f);
		}
		java.util.Map<Report.Formula, Integer> done = new java.util.HashMap<>();
		java.util.Map<String, int[]> qe = qeFields(doc, r);
		for (Report.Formula f : r.formulas) {
			int l = formulaLength(r, f, groups, qe, done, new java.util.HashSet<>(), now);
			if (l <= 0 || f.rec == null || f.rec.src == null) continue;
			Layered y = new Layered(f.rec.src);
			int at = y.level(113);
			if (at < 0) continue;
			byte[] o = y.own(at);
			int[] me = def(o, 0);
			if (me == null || me[1] != 11) continue;
			int chars = Math.min(255, l), bytes = 2 * l;
			if (me[2] == chars && me[4] == bytes) continue;
			o = o.clone();
			Bytes.put16(o, me[0] + 1, chars);
			Bytes.put32(o, me[3], bytes);
			y.setOwn(at, o);
			y.commit();
		}
	}

	static String norm(String field) {
		String s = field.trim();
		if (s.startsWith("{") && s.endsWith("}")) s = s.substring(1, s.length() - 1).trim();
		return s.toLowerCase(java.util.Locale.ROOT);
	}

	/** A string formula's L, or -1 when it is not worked out (or the formula is not a string's). */
	static int formulaLength(Report r, Report.Formula f, java.util.Map<String, String> groups, java.util.Map<String, int[]> qe,
			java.util.Map<Report.Formula, Integer> done,
			java.util.Set<Report.Formula> open, java.time.LocalDateTime now) {
		Integer had = done.get(f);
		if (had != null) return had;
		int[] me = def(f.rec == null ? null : f.rec.self(113));
		if (me == null || me[1] != 11 || !open.add(f)) return -1;
		rptkit.core.formula.StringLength.Env env = new rptkit.core.formula.StringLength.Env() {
			@Override public int field(String form) {
				String n = norm(form);
				if (n.startsWith("@")) {
					Report.Formula g = r.formula(n.substring(1));
					if (g == null) return -1;
					if (open.contains(g)) return -1;
					int l = formulaLength(r, g, groups, qe, done, open, now);
					if (l >= 0) return l;
					int[] d = def(g.rec == null ? null : g.rec.self(113));
					return d == null || d[1] != 11 ? -1 : d[4] / 2;
				}
				if (n.startsWith("?")) {
					for (Report.Parameter p : r.parameters)
						if (p.name.equalsIgnoreCase(n.substring(1))) return p.valueType == 11 ? p.length / 2 : -1;
					return -1;
				}
				if ("#%".indexOf(n.isEmpty() ? '#' : n.charAt(0)) >= 0) return -1;
				int[] d = stringField(r, qe, n);
				if (d != null && (d[1] == 12 || d[1] == 13)) return rptkit.core.formula.StringLength.UNKNOWN;
				return d == null || d[1] != 11 ? -1 : d[4] / 2;
			}

			@Override public int groupName(String form) {
				if (!groups.containsKey(norm(form))) return -1;
				int[] d = stringField(r, qe, norm(form));
				if (d == null || d[1] != 11) return -2;
				return d[4] / 2 < 16 ? 16 : d[4] / 2;
			}
		};
		int l = rptkit.core.formula.StringLength.of(f.text, f.basic,
				Fx.symbols(r, f.text, f.basic, rptkit.core.formula.FormulaChecker.Context.FORMULA, qe), env, now);
		open.remove(f);
		done.put(f, l);
		return l;
	}

	/** A database field's {value type, bytes} by table.field in lower case, from the scope's data sources. */
	static java.util.Map<String, int[]> qeFields(Doc doc, Report r) {
		java.util.Map<String, int[]> m = new java.util.HashMap<>();
		try {
			rptkit.core.model.QeSession s = rptkit.core.model.QeSession.open(doc.src.codec, r);
			if (s == null) return m;
			for (rptkit.core.model.QeSession.Table t : s.tables())
				for (rptkit.core.model.QeTree.Node f : t.node.kids(4)) {
					rptkit.core.model.QeTree.Cur c = new rptkit.core.model.QeTree.Cur(f.head(), 0);
					c.s32();
					String n = c.str();
					c.str();
					int vt = c.s32(), bytes = c.s32();
					if (t.alias != null && n != null) m.put((t.alias + "." + n).toLowerCase(java.util.Locale.ROOT), new int[] {vt, bytes});
				}
		} catch (java.io.IOException | RuntimeException e) {
			return m;
		}
		return m;
	}

	/** A database field as {-, value type, characters, -, bytes}: the data source's, else the field block's. */
	static int[] stringField(Report r, java.util.Map<String, int[]> qe, String ref) {
		int[] q = qe.get(norm(ref));
		if (q != null) return new int[] {0, q[0], Math.min(255, q[1] / 2), 0, q[1]};
		return dbField(r, ref.substring(ref.lastIndexOf('.') + 1));
	}

	/** The definition of the one database field (115) of that name, or null. */
	static int[] dbField(Report r, String name) {
		int[] field = null;
		for (Rec f : r.fieldBlock.kids) {
			Rec d = f.tag == 115 ? f.self(113) : null;
			if (d == null || !name.equalsIgnoreCase(Bytes.str(d.body, d.own))) continue;
			if (field != null) return null;
			field = def(d);
		}
		return field;
	}

	/** A field definition (113): {where the name ends, value type, characters, where the byte length is, bytes}. */
	static int[] def(Rec d) {
		return d == null ? null : def(d.body, d.own);
	}

	static int[] def(byte[] b, int at) {
		if (at + 4 > b.length) return null;
		int p = at + Bytes.strSize(b, at);
		if (p + 7 > b.length) return null;
		int q = p + 3 + Bytes.strSize(b, p + 3);
		if (q + 4 > b.length) return null;
		return new int[] {p, b[p] & 0xff, Bytes.u16(b, p + 1), q, Bytes.s32(b, q)};
	}

	/** The group number a group's record (229) names its name field by ("Group #n", "Group #n Name"), or -1. */
	static int groupNumber(byte[] b) {
		for (int p = 0; p + 4 < b.length; p++) {
			int n = Bytes.s32(b, p);
			if (n < 9 || n > 16 || p + 5 + n > b.length || b[p + 4] != 'G' || b[p + 3 + n] != 0 || b[p + 4 + n] != 4) continue;
			java.util.regex.Matcher m = GROUP_NUMBER.matcher(new String(b, p + 4, n - 1, java.nio.charset.StandardCharsets.ISO_8859_1));
			if (m.matches()) return Integer.parseInt(m.group(1));
		}
		return -1;
	}

	static final java.util.regex.Pattern GROUP_NUMBER = java.util.regex.Pattern.compile("Group #([0-9]+)(?: Name)?");

	/** A number or currency field on the system default format has the default's 2 decimals, rounded to hundredths. */
	static void numberDefaults(Report r) {
		for (Report.Section s : r.sections()) {
			for (Report.Obj o : s.objects) {
				if (o.tag != 159 || (o.valueType != 6 && o.valueType != 7) || o.rec == null) continue;
				Rec ff = o.rec.kid(234), common = ff == null ? null : ff.kid(241);
				if (common == null || common.src == null) continue;
				byte[] c = new Layered(common.src).flat(240);
				if (c == null || c.length < 4 || c[3] != 1) continue;
				for (Rec n : ff.kids(249)) {
					if (n.src == null) continue;
					Layered l = new Layered(n.src);
					byte[] f = l.flat(248);
					if (f == null || f.length < 10 || f[8] != 0 || f[9] != 0x0b) continue;
					f[8] = 2;
					f[9] = 9;
					l.setFlat(248, f);
					l.commit();
				}
			}
		}
	}

	static void normalize(List<Tslv.Record> recs, int[] page) {
		for (int i = 0; i < recs.size(); i++) {
			Tslv.Record r = recs.get(i);
			if (r.length() > 0) {
				Layered f = new Layered(r);
				int at = f.level(252);
				if (at >= 0 && f.own(at).length == 43) {
					f.setOwn(at, Arrays.copyOf(f.own(at), 45));
					f.commit();
				}
				upgrade(r);
			}
			byte[] b = r.body();
			if (r.tag() == 119) groupDeps(r);
			if (r.tag() == 159 || r.tag() == 196) {
				Layered l = new Layered(r);
				int top = l.level(r.tag());
				if (top < 0) continue;
				byte[] o = l.own(top), g = groupName(o);
				if (g != o) {
					l.setOwn(top, g);
					l.commit();
				}
				continue;
			}
			if (Layered.base(b) != null) continue;
			byte[] n = b;
			switch (r.tag()) {
			case 7: n = printer(b, i > 0 && recs.get(i - 1).tag() == 1); break;
			case 229: n = groupName(b); break;
			case 351: n = linkValues(b, page != null); break;
			case 352:
				n = b.length < 45 ? Arrays.copyOf(b, 45) : b.clone();
				if (n.length > 8) n[6] = n[8] = 0;
				break;
			case 398:
				if (b.length == 46 && Bytes.s32(b, 42) == 0) n = Arrays.copyOf(b, 42);
				break;
			default:
			}
			if (!Arrays.equals(n, b)) r.setBody(n);
		}
		savedDataSelection(recs, page);
	}

	static final String SAVED_DATA_SELECTION = "Saved Data Selection";

	/**
	 * Crystal Reports XI had no saved data selection: after the options (352) the SDK writes it (119, a boolean formula
	 * of no text), the page (398: the main report's width and height, a subreport's -1, four empty formula slots, u16 0)
	 * and an empty list of three (393, 395, 396, 394), in place of the older 368.
	 */
	static void savedDataSelection(List<Tslv.Record> recs, int[] page) {
		int at = -1;
		for (int i = 0; i < recs.size(); i++) {
			if (recs.get(i).tag() == 398) return;
			if (recs.get(i).tag() == 352 && at < 0) at = i + 1;
		}
		if (at < 0) return;
		if (at + 1 < recs.size() && recs.get(at).tag() == 368 && recs.get(at + 1).tag() == 369) {
			recs.remove(at);
			recs.remove(at);
		}
		Tslv.Record def = designer(113, Bytes.cat(Bytes.str(SAVED_DATA_SELECTION), NewObjects.hex("080002000000010000000002")), true);
		Tslv.Record text = designer(118, Bytes.cat(def.toBytes(), NewObjects.hex("000000000001001700000000000000000000000000000000000000")), true);
		byte[] size = new byte[8];
		Bytes.put32(size, 0, page == null ? -1 : page[0]);
		Bytes.put32(size, 4, page == null ? -1 : page[1]);
		List<Tslv.Record> block = new ArrayList<>();
		block.add(designer(119, Bytes.cat(text.toBytes(), new byte[4]), true));
		block.add(designer(398, Bytes.cat(size, EMPTY_SLOT, EMPTY_SLOT, EMPTY_SLOT, EMPTY_SLOT, new byte[2]), true));
		block.add(designer(399, new byte[0], false));
		block.add(designer(393, new byte[0], true));
		for (int k = 0; k < 3; k++) {
			block.add(designer(395, new byte[4], true));
			block.add(designer(396, new byte[0], false));
		}
		block.add(designer(394, new byte[0], false));
		recs.addAll(at, block);
	}

	/** The main report's page, width then height in twips (Letter when not known). */
	static int[] page(Report main) {
		return main.page.width > 0 && main.page.height > 0 ? new int[] {main.page.width, main.page.height} : new int[] {12240, 15840};
	}

	/** A record in the designer's framing (masked, schema 0x700), with a four-byte length or none. */
	static Tslv.Record designer(int tag, byte[] body, boolean length) {
		Tslv.Record r = new Tslv.Record();
		r.flag = (length ? 0xc0 : 0) | 0x38 | (tag >> 8 & 3);
		r.b1 = tag & 0xff;
		r.schema = 0x700;
		r.stored = new byte[0];
		r.setBody(body);
		return r;
	}

	static final byte[] LINK_VALUE = {(byte) 0xf8, 0x31, 0x07, 0x02};

	/**
	 * 351: after the session ids, 36 bytes, a str (the property bag), u16 n tables, each a str name, u16 k and k
	 * values (nested 49s, masked with 0x31), then s32 0. A value loses its current value's XML and ends with the u16
	 * Crystal Reports XI did not write; the main report keeps no tables.
	 */
	static byte[] linkValues(byte[] b, boolean main) {
		int p = 0;
		for (int k = 0; k < 2; k++) {
			if (p + 2 > b.length) return b;
			p += 2 + 4 * Bytes.u16(b, p);
		}
		p += 36;
		if (p + 4 > b.length) return b;
		p += Bytes.strSize(b, p);
		if (b.length < p + 6) return b;
		int n = Bytes.u16(b, p);
		if (n == 0) return b;
		if (main) return Bytes.cat(Arrays.copyOf(b, p), new byte[2], Arrays.copyOfRange(b, b.length - 4, b.length));
		java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream();
		o.write(b, 0, p + 2);
		p += 2;
		for (int t = 0; t < n; t++) {
			if (p + 4 > b.length) return b;
			int q = p + Bytes.strSize(b, p);
			if (q + 2 > b.length) return b;
			int k = Bytes.u16(b, q);
			o.write(b, p, q + 2 - p);
			p = q + 2;
			for (int i = 0; i < k; i++) {
				if (p + 8 > b.length || b[p] != LINK_VALUE[0] || b[p + 1] != LINK_VALUE[1]) return b;
				int len = Bytes.s32(b, p + 4);
				if (len < 0 || p + 8 + len > b.length) return b;
				byte[] v = Arrays.copyOfRange(b, p + 8, p + 8 + len);
				for (int x = 0; x < v.length; x++) v[x] ^= 0x31;
				v = linkValue(v);
				if (v == null) return b;
				for (int x = 0; x < v.length; x++) v[x] ^= 0x31;
				o.write(b, p, 4);
				o.write(int32(v.length), 0, 4);
				o.write(v, 0, v.length);
				p += 8 + len;
			}
		}
		o.write(b, p, b.length - p);
		return o.toByteArray();
	}

	/**
	 * A link value (49): s32 index, u8 value type, s32, s32 size, the value (a str for a string, else size bytes), 6
	 * bytes, u16 1 with the current value's XML (str) or 0, u16 0 (not in Crystal Reports XI). Null when it is not so.
	 */
	static byte[] linkValue(byte[] v) {
		if (v.length < 13) return null;
		int p = 13 + ((v[4] & 0xff) == 11 ? Bytes.strSize(v, 13) : Bytes.s32(v, 9));
		if (p + 8 > v.length) return null;
		int flag = Bytes.u16(v, p + 6), end = p + 8;
		if (flag == 1) {
			if (end + 4 > v.length) return null;
			end += Bytes.strSize(v, end);
		} else if (flag != 0) return null;
		if (end != v.length && end + 2 != v.length) return null;
		return Bytes.cat(Arrays.copyOf(v, p + 6), new byte[2], end == v.length ? new byte[2] : Arrays.copyOfRange(v, end, end + 2));
	}

	static final java.util.regex.Pattern GROUP_NAME = java.util.regex.Pattern.compile("Group #[0-9]+");

	/** 196, 229: the group's name field "Group #n" is "Group #n Name". */
	static byte[] groupName(byte[] b) {
		for (int p = 0; p + 4 < b.length; p++) {
			int n = Bytes.s32(b, p);
			if (n < 9 || n > 16 || p + 5 + n > b.length || b[p + 4] != 'G' || b[p + 3 + n] != 0 || b[p + 4 + n] != 4) continue;
			String s = new String(b, p + 4, n - 1, java.nio.charset.StandardCharsets.ISO_8859_1);
			if (GROUP_NAME.matcher(s).matches()) return Bytes.setStr(b, p, s + " Name");
		}
		return b;
	}

	/** A formula's group name dependencies (kind 4) take the group name field's name. */
	static void groupDeps(Tslv.Record r119) {
		Layered l = new Layered(r119);
		int at = l.level(118);
		if (at < 0) return;
		byte[] o = l.own(at);
		if (o.length < 2) return;
		int n = Bytes.u16(o, 0), p = 2;
		byte[] out = o;
		for (int k = 0; k < n; k++) {
			if (p + 4 > out.length) return;
			int size = Bytes.strSize(out, p);
			if (p + size + 3 > out.length) return;
			if (out[p + size] == 4) {
				String s = Bytes.str(out, p);
				if (s != null && GROUP_NAME.matcher(s).matches()) {
					out = Bytes.setStr(out, p, s + " Name");
					size = Bytes.strSize(out, p);
				}
			}
			p += size + 3;
		}
		if (out != o) {
			l.setOwn(at, out);
			l.commit();
		}
	}

	static final String[] PAPER = new String[12];
	static {
		PAPER[1] = "Letter";
		PAPER[3] = "Tabloid";
		PAPER[4] = "Ledger";
		PAPER[5] = "Legal";
		PAPER[7] = "Executive";
		PAPER[8] = "A3";
		PAPER[9] = "A4";
		PAPER[11] = "A5";
	}

	/**
	 * 7 (the printer's DEVMODE fields): s32 field mask, an s16 per field in bit order, the form name (bit 16). The
	 * default printer's settings are what this machine's driver gives back for them (600 dpi, color); a named printer
	 * loses the paper length and width when it has a paper size.
	 */
	static byte[] printer(byte[] b, boolean defaultPrinter) {
		if (b.length < 4) return b;
		int mask = Bytes.s32(b, 0), p = 4;
		int[] v = new int[16];
		for (int bit = 0; bit < 16; bit++) {
			if ((mask & 1 << bit) == 0) continue;
			if (p + 2 > b.length) return b;
			v[bit] = (short) Bytes.u16(b, p);
			p += 2;
		}
		String form = null;
		if ((mask & 0x10000) != 0) {
			if (p + 4 > b.length || p + Bytes.strSize(b, p) > b.length) return b;
			form = Bytes.str(b, p);
			p += Bytes.strSize(b, p);
		}
		byte[] rest = Arrays.copyOfRange(b, p, b.length);
		java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream();
		if (defaultPrinter) {
			int paper = (mask & 2) != 0 ? v[1] : 1;
			if (form == null) form = paper > 0 && paper < PAPER.length ? PAPER[paper] : null;
			if (form == null) return b;
			int quality = (mask & 0x400) != 0 && v[10] > 0 && v[10] <= 600 ? v[10] : 600;
			int y = (mask & 0x2000) != 0 && v[13] > 0 && v[13] <= 600 ? v[13] : 600;
			int[] f = {(mask & 1) != 0 ? v[0] : 1, paper, (mask & 0x100) != 0 ? v[8] : 1, (mask & 0x200) != 0 ? v[9] : 15, quality, 2, y};
			byte[] m = new byte[4];
			Bytes.put32(m, 0, 0x12f03);
			o.write(m, 0, 4);
			for (int x : f) o.write(new byte[] {(byte) (x >>> 8), (byte) x}, 0, 2);
			byte[] s = Bytes.str(form);
			o.write(s, 0, s.length);
		} else {
			if ((mask & 2) == 0 || (mask & 12) == 0 || v[1] == 256) return b;
			mask &= ~12;
			byte[] m = new byte[4];
			Bytes.put32(m, 0, mask);
			o.write(m, 0, 4);
			for (int bit = 0; bit < 16; bit++) if ((mask & 1 << bit) != 0) o.write(new byte[] {(byte) (v[bit] >>> 8), (byte) v[bit]}, 0, 2);
			if (form != null) {
				byte[] s = Bytes.str(form);
				o.write(s, 0, s.length);
			}
		}
		o.write(rest, 0, rest.length);
		return o.toByteArray();
	}

	// ---- the database sessions -------------------------------------------------------------------------------

	static final List<String> ODBC_OTHER = Arrays.asList("Quote Prefix", "Quote Suffix", "Quote Prefix2", "Quote Suffix2", "Quote Prefix3",
			"Quote Suffix3", "Can Connect Async", "Can Open Data Files", "Can Attach To Rowsets", "Can Use Connection Strings",
			"Can Show Sql Query", "Links Are Read Only", "Tables Are Table Joined", "External Indexes Are Supported",
			"Can Support Customized Query Builder", "Add link PushDown to filter", "Use joined table cache", "Batch lookup size for cache join",
			"Can Push Down Sorting", "Can Push Down Grouping", "Can Push Down Selection", "Can Push Down Select Is Null",
			"Can Push Down Or Selections", "Can Push Down Aggregation", "Expressions Supported", "Can Do Select Distinct",
			"Can Execute Asynchronously", "Can Scroll Rowsets", "Can Use Bookmarks", "Supported Join Types", "Supported Link Types",
			"Fetch Values Sequentially", "Can Execute Command", "Apply Inner Joins First", "Sort Links By Join Type", "Sort Links By Level",
			"Avoid Cyclic Smart Links", "Avoid Many To One Smart Links", "Can Verify Lightly", "Can Handle Parameterized Command",
			"Can Support External Joins", "Push Down on Stored Procedures");
	static final List<String> ODBC_SHARED_LOGON = Arrays.asList("DSN", "Database", "UseDSNProperties", "Password", "User ID");

	/** The driver properties Crystal Reports XI did not have: name, description, variant type, value, kind. */
	static final Object[][] ODBC_ADDED = {
		{"Add link PushDown to filter", "Description for AddLinkPushDownToFilter property", 11, "ffff", 8},
		{"Use joined table cache", "Description for use joined table cache", 11, "0000", 8},
		{"Batch lookup size for cache join", "Description for batch lookup size for cache join", 19, "00000000", 5}};

	/**
	 * An ODBC connection's driver properties go in the driver's order with the driver's join values, and those
	 * Crystal Reports XI lacked are added (every later id in the session, and the Contents' references to them, moves
	 * on). A connection the main report shares with a subreport takes the SDK's logon order in both; a subreport's own
	 * connection loses its type name. The properties are numbered on from the first. A field of Crystal Reports XI's
	 * layout (schema 0x904) gets the s32 0 since added.
	 */
	static void sessions(Doc doc, List<Report> scopes) throws java.io.IOException {
		List<rptkit.core.model.QeSession> qs = new ArrayList<>();
		java.util.Set<String> main = new java.util.HashSet<>(), subs = new java.util.HashSet<>();
		for (Report r : scopes) {
			rptkit.core.model.QeSession q = rptkit.core.model.QeSession.open(doc.src.codec, r);
			if (q == null) continue;
			qs.add(q);
			for (rptkit.core.model.QeSession.Ds d : q.sources) if (d.ok) (r == doc.model ? main : subs).add(key(d));
		}
		for (rptkit.core.model.QeSession q : qs) {
			boolean changed = fields(q), isMain = q.scope == doc.model;
			java.util.Map<rptkit.core.model.QeSession.Ds, List<List<rptkit.core.model.QeSession.Prop>>> lists = new java.util.LinkedHashMap<>();
			List<int[]> grown = new ArrayList<>();
			for (rptkit.core.model.QeSession.Ds d : q.sources) {
				if (!d.ok || !"crdb_odbc.dll".equalsIgnoreCase(d.dll) || d.logon.isEmpty()) continue;
				boolean shared = (isMain ? subs : main).contains(key(d));
				if (!isMain && !shared && d.type != null && !d.type.isEmpty()) {
					d.type = "";
					changed = true;
				}
				List<rptkit.core.model.QeSession.Prop> logon = new ArrayList<>(d.logon), other = new ArrayList<>(d.other);
				int last = 0;
				for (rptkit.core.model.QeSession.Prop x : logon) last = Math.max(last, x.num);
				for (rptkit.core.model.QeSession.Prop x : other) last = Math.max(last, x.num);
				if (shared && names(logon).containsAll(ODBC_SHARED_LOGON) && logon.size() == ODBC_SHARED_LOGON.size())
					logon.sort(java.util.Comparator.comparingInt(x -> ODBC_SHARED_LOGON.indexOf(x.name)));
				if (!other.isEmpty() && ODBC_OTHER.containsAll(names(other))) {
					for (Object[] a : ODBC_ADDED) {
						if (names(other).contains((String) a[0])) continue;
						other.add(other.get(0).like(0, (String) a[0], (String) a[1], (Integer) a[2], NewObjects.hex((String) a[3]), (Integer) a[4], new int[] {0x13, 0}));
					}
					other.sort(java.util.Comparator.comparingInt(x -> ODBC_OTHER.indexOf(x.name)));
				}
				for (rptkit.core.model.QeSession.Prop x : other) {
					if ((x.name.equals("Apply Inner Joins First") || x.name.equals("Can Support External Joins")) && x.vt == 11 && Boolean.TRUE.equals(x.value)) {
						x.set(false);
						changed = true;
					}
					if (x.name.equals("Supported Join Types") && x.vt == 19 && x.setUInt(-1)) changed = true;
				}
				if (other.size() > d.other.size()) grown.add(new int[] {last, other.size() - d.other.size()});
				if (logon.equals(d.logon) && other.equals(d.other)) continue;
				lists.put(d, Arrays.asList(logon, other));
				changed = true;
			}
			if (!grown.isEmpty()) {
				java.util.function.IntUnaryOperator f = id -> {
					int n = id;
					for (int[] g : grown) if (id > g[0]) n += g[1];
					return n;
				};
				q.renumber(f);
				contentsIds(doc, q.scope, f);
			}
			for (java.util.Map.Entry<rptkit.core.model.QeSession.Ds, List<List<rptkit.core.model.QeSession.Prop>>> x : lists.entrySet()) {
				rptkit.core.model.QeSession.Ds d = x.getKey();
				int num = d.logon.get(0).num;
				d.logon.clear();
				d.logon.addAll(x.getValue().get(0));
				d.other.clear();
				d.other.addAll(x.getValue().get(1));
				for (rptkit.core.model.QeSession.Prop p : d.logon) p.num = num++;
				for (rptkit.core.model.QeSession.Prop p : d.other) p.num = num++;
			}
			if (changed) q.commit();
		}
	}

	/** A field of the old layout (schema 0x904) takes the new: schema 0x905 and s32 0 more. */
	static boolean fields(rptkit.core.model.QeSession q) {
		boolean any = false;
		for (rptkit.core.model.QeSession.Ds d : q.sources)
			for (rptkit.core.model.QeSession.Table t : d.tables)
				for (rptkit.core.model.QeTree.Node f : t.node.kids(4)) {
					if (f.schema != 0x904) continue;
					f.schema = 0x905;
					f.setHead(Bytes.cat(f.head(), new byte[4]));
					any = true;
				}
		return any;
	}

	/** The scope's references to session ids: a database field's (115) and the tables and links listed in 351. */
	static void contentsIds(Doc doc, Report scope, java.util.function.IntUnaryOperator f) throws java.io.IOException {
		Records rs = doc.contents(scope);
		for (Tslv.Record r : rs.list()) {
			if (r.tag() == 115) {
				Layered l = new Layered(r);
				byte[] o = l.own(0).clone();
				if (o.length < 4) continue;
				Bytes.put32(o, 0, f.applyAsInt(Bytes.s32(o, 0)));
				l.setOwn(0, o);
				l.commit();
			} else if (r.tag() == 351) {
				byte[] b = r.body();
				int p = 0;
				for (int k = 0; k < 2 && p + 2 <= b.length; k++) {
					int n = Bytes.u16(b, p);
					p += 2;
					for (int i = 0; i < n && p + 4 <= b.length; i++, p += 4) Bytes.put32(b, p, f.applyAsInt(Bytes.s32(b, p)));
				}
				r.setBody(b);
			}
		}
		rs.changed();
	}

	static String key(rptkit.core.model.QeSession.Ds d) {
		return d.dll + "\0" + d.type + "\0" + d.server;
	}

	static List<String> names(List<rptkit.core.model.QeSession.Prop> ps) {
		List<String> r = new ArrayList<>();
		for (rptkit.core.model.QeSession.Prop p : ps) r.add(p.name);
		return r;
	}

	// ---- framing ---------------------------------------------------------------------------------------------

	static void frame(Tslv.Record r, String stream) {
		byte[] body = r.body();
		Tslv.Record base = Layered.base(body);
		byte[] head = new byte[0], own = body;
		if (base != null) {
			int n = base.headerSize() + base.length();
			own = Arrays.copyOfRange(body, n, body.length);
			frame(base, stream);
			head = base.toBytes();
		}
		if ((r.flag & 0x20) == 0) {
			if (stream.equals("Contents")) own = layout(r.tag(), own);
			int ls = r.lengthSize();
			r.flag = (ls == 0 && body.length == 0 ? 0x38 : 0xf8) | (r.flag & 7);
			r.schema = schema(stream, r.tag());
		}
		r.setBody(Bytes.cat(head, own));
	}

	static int schema(String stream, int tag) {
		switch (stream) {
		case "Contents":
			return tag == 41 || tag == 67 || tag == 68 || tag == 97 || tag == 98 || tag == 122 ? 0x701 : 0x700;
		case "DataSourceManager":
			return tag == 5 || tag == 49 ? 0x702 : tag == 43 ? 0x900 : tag == 95 ? 0x801 : 0x701;
		case "ReportParametersStream":
			return tag == 49 ? 0x702 : 0x701;
		default:
			return 0x701;
		}
	}

	static final byte[] MARK = {0x11, 0x51}, DESIGNER_MARK = {0x39, 0x51, 0x07, 0x00};
	static final byte[] MARKS = {0x11, 0x51, (byte) 0xd1, 0x65}, DESIGNER_MARKS = {0x39, 0x51, 0x07, 0x00, (byte) 0xf9, 0x65, 0x07, 0x00};

	/**
	 * The designer's layout of a record the runtime writes shorter: the embedded marks after a name (11 51 for 39 51 07
	 * 00, d1 65 for f9 65 07 00) and the object format's two more zero bytes.
	 */
	static byte[] layout(int tag, byte[] own) {
		switch (tag) {
		case 130: return mark(own, 0, MARK, DESIGNER_MARK);
		case 134: return mark(own, 2, MARK, DESIGNER_MARK);
		case 138: return mark(own, afterName(own, 6), MARK, DESIGNER_MARK);
		case 140: return mark(own, afterName(own, 8), MARK, DESIGNER_MARK);
		case 158: return mark(own, afterName(own, 16), MARKS, DESIGNER_MARKS);
		case 252: return own.length == 43 ? Arrays.copyOf(own, 45) : own;
		default: return own;
		}
	}

	/** A record of Crystal Reports XI's layout in the SDK's: the fields added since, at their defaults. */
	static byte[] upgrade(int tag, byte[] own) {
		switch (tag) {
		case 102:
			if (own.length != 112) return own;
			own = Bytes.cat(own, NewObjects.hex("00010001000100000000"));
			own[109] = 0;
			return own;
		case 122: return parameterField(own);
		case 136: return own.length == 12 ? Bytes.cat(own, new byte[4], EMPTY_SLOT) : own;
		case 189: return own.length == 10 ? Arrays.copyOf(own, 12) : own;
		case 229: return group(own);
		case 254:
			if (own.length != 46) return own;
			own = Arrays.copyOf(own, 53);
			Bytes.put16(own, 27, 1);
			return own;
		case 255: return slots(own) == 12 ? Bytes.cat(own, EMPTY_SLOT, EMPTY_SLOT) : own;
		default: return own;
		}
	}

	static final java.util.Set<Integer> UPGRADED = new java.util.HashSet<>(Arrays.asList(102, 122, 136, 189, 229, 254, 255));

	/** Upgrades each level of a record. */
	static void upgrade(Tslv.Record r) {
		Layered l = new Layered(r);
		boolean changed = false;
		for (int i = 0; i < l.levels(); i++) {
			if (!UPGRADED.contains(l.tag(i))) continue;
			byte[] o = l.own(i), n = upgrade(l.tag(i), o);
			if (n == o) continue;
			l.setOwn(i, n);
			changed = true;
		}
		if (changed) l.commit();
	}

	/** A formula slot with no formula: s32 1, the empty name, u8 0, u16 0xffff. */
	static final byte[] EMPTY_SLOT = {0, 0, 0, 1, 0, 0, (byte) 0xff, (byte) 0xff};
	static final byte[] CROBJ = "crobj://".getBytes(java.nio.charset.StandardCharsets.ISO_8859_1);

	/** 255's formula slots (s32 length, the name, u8, u16), or -1 when they do not fill it. */
	static int slots(byte[] own) {
		int p = 0, n = 0;
		while (p + 4 <= own.length) {
			int len = Bytes.s32(own, p);
			if (len < 0) return -1;
			p += 4 + len + 3;
			n++;
		}
		return p == own.length ? n : -1;
	}

	/** 122 (a parameter field) ends with two u16 after its id; Crystal Reports XI wrote one. */
	static byte[] parameterField(byte[] own) {
		int p = indexOf(own, CROBJ, 0);
		if (p < 4) return own;
		int end = p + Bytes.s32(own, p - 4);
		return end + 2 == own.length ? Arrays.copyOf(own, own.length + 2) : own;
	}

	/** 229 (a group) ends with ten zero bytes and its order again after the u16 Crystal Reports XI ended it with. */
	static byte[] group(byte[] own) {
		int n = own.length;
		if (n < 16 || own[n - 7] != 1 || own[n - 6] != 0 || own[n - 5] != 0 || own[n - 4] != (byte) 0xff || own[n - 3] != (byte) 0xff) return own;
		int p = Bytes.strSize(own, 0);
		if (p + 6 > n) return own;
		byte[] out = Arrays.copyOf(own, n + 11);
		out[n + 10] = own[p + 5];
		return out;
	}

	static int afterName(byte[] own, int at) {
		return own.length < at + 4 ? -1 : at + Bytes.strSize(own, at) + 4;
	}

	static byte[] mark(byte[] own, int at, byte[] runtime, byte[] designer) {
		if (at < 0 || at + runtime.length > own.length) return own;
		if (at + designer.length <= own.length && Arrays.equals(Arrays.copyOfRange(own, at, at + designer.length), designer)) return own;
		if (!Arrays.equals(Arrays.copyOfRange(own, at, at + runtime.length), runtime)) return own;
		return Bytes.splice(own, at, runtime.length, designer);
	}

	// ---- the report record's stamps ---------------------------------------------------------------------------

	static final byte[] STAMP_HEAD = {(byte) 0xf8, 0x00, 0x07, 0x00};

	/**
	 * 100 own: u16 version, s32, u8, the name, u8, the first stamp (JDN, second of day), u16, u16 locale kind, u16
	 * snapshot flag, u16, record 0 (stamp, counter, u16 n, n s32, u16 designer flag, u16), [s32 counter snapshot], 47
	 * bytes, u8 designer flag, u16, the time zone, u16, the locale, u16.
	 */
	static void stamps(List<Tslv.Record> recs, boolean main, boolean data, long now) {
		Tslv.Record r = recs.isEmpty() ? null : recs.get(0);
		if (r == null || r.tag() != 100) return;
		byte[] b = r.body();
		int q = firstStamp(b);
		if (q < 0 || q + 16 > b.length) return;
		if (!data) Arrays.fill(b, q, q + 8, (byte) 0xff);
		int k = indexOf(b, STAMP_HEAD, q + 16);
		if (k != q + 16 || k + 8 > b.length) {
			r.setBody(b);
			return;
		}
		int e = k + 8 + Bytes.s32(b, k + 4);
		boolean snapshot = Bytes.u16(b, q + 12) != 0;
		int rest = e + (snapshot ? 4 : 0);
		int t = rest + 54 + Bytes.s32(b, rest + 50);
		if (e < k + 16 || t + 2 > b.length) {
			r.setBody(b);
			return;
		}
		if (t + 2 == b.length) b = Bytes.cat(b, Bytes.str(""), new byte[2]);
		else if (!data && Bytes.u16(b, q + 10) != 0) b = Bytes.setStr(Bytes.setStr(b, t + 2, ""), rest + 50, zone());
		if (main) {
			b[rest + 47] = 0;
			Bytes.put16(b, e - 4, 0);
		}
		if (!data) {
			if (snapshot) b = Bytes.splice(b, e, 4, new byte[0]);
			Bytes.put16(b, q + 10, 0);
			Bytes.put16(b, q + 12, 0);
		}
		Bytes.put16(b, 0, 14);
		if (main) {
			Calendar c = Calendar.getInstance();
			c.setTimeInMillis(now);
			long day = Math.floorDiv(now + c.get(Calendar.ZONE_OFFSET) + c.get(Calendar.DST_OFFSET), 86400000L);
			int sec = c.get(Calendar.HOUR_OF_DAY) * 3600 + c.get(Calendar.MINUTE) * 60 + c.get(Calendar.SECOND);
			Bytes.put32(b, k + 8, (int) (day + JULIAN_1970));
			Bytes.put32(b, k + 12, sec);
			if (data && Bytes.s32(b, q) != -1) {
				Bytes.put32(b, q, (int) (day + JULIAN_1970));
				Bytes.put32(b, q + 4, sec);
			}
			int name = Bytes.strSize(b, 7);
			if (name > 5) b = Bytes.setStr(b, 7, "");
		}
		r.setBody(b);
	}

	/** The machine's time zone as Windows words it: names, biases in minutes, and the daylight rules (month.week.day/hh:mm). */
	static String zone() {
		java.util.TimeZone tz = java.util.TimeZone.getDefault();
		java.time.zone.ZoneRules rules = tz.toZoneId().getRules();
		java.time.Instant now = java.time.Instant.now();
		int bias = -rules.getStandardOffset(now).getTotalSeconds() / 60;
		String s = tz.getDisplayName(false, java.util.TimeZone.LONG, java.util.Locale.US) + "," + bias + ","
				+ tz.getDisplayName(true, java.util.TimeZone.LONG, java.util.Locale.US);
		List<java.time.zone.ZoneOffsetTransitionRule> tr = new ArrayList<>(rules.getTransitionRules());
		if (tr.size() != 2) return s + ",0";
		tr.sort((x, y) -> Integer.compare(x.getOffsetBefore().getTotalSeconds() - x.getOffsetAfter().getTotalSeconds(), y.getOffsetBefore().getTotalSeconds() - y.getOffsetAfter().getTotalSeconds()));
		java.time.zone.ZoneOffsetTransitionRule on = tr.get(0);
		s += "," + (on.getOffsetBefore().getTotalSeconds() - on.getOffsetAfter().getTotalSeconds()) / 60 + ";";
		for (int i = 0; i < 2; i++) {
			java.time.zone.ZoneOffsetTransitionRule r = tr.get(i);
			int d = r.getDayOfMonthIndicator();
			java.time.LocalTime at = r.getTimeDefinition().createDateTime(java.time.LocalDateTime.of(java.time.LocalDate.of(2000, 1, 1), r.getLocalTime()),
					r.getStandardOffset(), r.getOffsetBefore()).toLocalTime();
			s += (i == 0 ? "" : ",") + r.getMonth().getValue() + "." + (d < 0 ? 5 : (d - 1) / 7 + 1) + "." + r.getDayOfWeek().getValue() % 7 + "/"
					+ String.format("%02d:%02d", at.getHour(), at.getMinute());
		}
		return s;
	}

	/** True when the scope keeps saved data (its records or totals): the SDK then keeps the data's stamp, now. */
	static boolean keepsData(Doc doc, String storage) {
		for (rptkit.core.Report.Part p : doc.src.codec.parts)
			if (p.storage().equals(storage) && (p.base().equals("SavedRecordsStream") || p.base().equals("TotallerStream"))) return true;
		return false;
	}

	static int indexOf(byte[] b, byte[] p, int from) {
		outer: for (int i = Math.max(0, from); i <= b.length - p.length; i++) {
			for (int j = 0; j < p.length; j++) if (b[i + j] != p[j]) continue outer;
			return i;
		}
		return -1;
	}

	static int firstStamp(byte[] b) {
		return b.length < 11 ? -1 : 7 + Bytes.strSize(b, 7) + 1;
	}

	/** Where the counter of a scope's report record is (after the second stamp), or -1. */
	static int counterAt(byte[] b) {
		int q = firstStamp(b);
		int k = q < 0 ? -1 : indexOf(b, STAMP_HEAD, q + 8);
		return k < 0 || k + 20 > b.length ? -1 : k + 16;
	}

	// ---- charts ----------------------------------------------------------------------------------------------

	/** The state key of a chart whose template an edit made new: the runtime has not drawn it. */
	static final String FRESH = "chart-fresh:";

	/** The state key of a chart an edit set a property of: the SDK's edit of it writes its settings into the template. */
	static final String MODIFIED = "chart-modified:";

	/**
	 * The runtime draws each chart as it opens the report, and saves the drawn template: without data, the chart
	 * engine's sample (see {@link ChartDraw}). A scope that keeps its saved data draws that data instead, left as it is.
	 */
	static void draw(Doc doc, List<Report> scopes) throws java.io.IOException {
		if (doc.opened == null) return;
		java.util.Map<String, Integer> ordinals = new java.util.HashMap<>();
		List<Report> was = new ArrayList<>(doc.opened.subreports);
		was.sort(java.util.Comparator.comparingInt(s -> subdocument(s.storage)));
		was.add(0, doc.opened);
		for (Report r : was)
			for (Rec x : Charts.chartRecords(r))
				for (Report.Section s : r.sections())
					for (Report.Obj o : s.objects) if (o.rec == x) ordinals.putIfAbsent(r.storage + "\n" + o.name, ordinals.size() + 1);
		java.util.Map<String, ChartHandlers.Touched> touched = new java.util.HashMap<>();
		Object state = doc.state.get("charts");
		if (state instanceof java.util.Map)
			for (Object v : ((java.util.Map<?, ?>) state).values()) {
				ChartHandlers.Touched t = (ChartHandlers.Touched) v;
				touched.put(t.storage + "\n" + t.name, t);
			}
		for (Report r : scopes) {
			boolean data = keepsData(doc, r.storage);
			for (Report.Section s : r.sections()) {
				for (Report.Obj o : s.objects) {
					String key = r.storage + "\n" + o.name;
					if (!"Chart".equals(o.kind) || !ordinals.containsKey(key)) continue;
					Charts.Chart c = Charts.find(r, o.name);
					if (c == null) continue;
					ChartHandlers.Touched t = touched.get(key);
					boolean fresh = doc.state.containsKey(FRESH + key);
					boolean modified = t != null || fresh || doc.state.containsKey(MODIFIED + key);
					if (modified) edited(doc, r, c, o);
					if (data) continue;
					byte[] now = c.templateBytes();
					ChartView.Def def = Charts.def(c);
					if (now == null || !Tf3.is(now) || def == null) continue;
					byte[] at0 = !fresh && t != null && t.template0 != null && Tf3.is(t.template0) ? t.template0 : now;
					ChartView.Def set = def;
					if (!fresh && t != null && t.def0 != null) def = ChartView.def(t.def0);
					ChartDraw.Chart how = new ChartDraw.Chart();
					how.family = ChartDraw.family(def);
					Rec k284 = c.rec.find(284);
					how.group = k284 != null && k284.body.length > k284.own + 2 && k284.body[k284.own + 2] == 1;
					how.ordinal = ordinals.get(key);
					how.palette = ChartDraw.palette(def);
					how.legend = def.set(1) != 0;
					Tf3 drawn = Tf3.read(at0), edited = Tf3.read(now);
					// a new type's template takes the settings and is saved as the SDK leaves it, not drawn
					if (fresh) {
						ChartDraw.sync(drawn, set, edited);
						byte[] b = drawn.toBytes();
						if (!Arrays.equals(b, now)) ChartHandlers.writeTemplate(c, b);
						continue;
					}
					ChartDraw.values(drawn, how);
					java.util.Map<Tf3.Rec, byte[]> asked = new java.util.IdentityHashMap<>();
					if (at0 != now) {
						Tf3 was0 = Tf3.read(at0);
						if (was0.recs.size() == edited.recs.size()) {
							for (int i = 0; i < edited.recs.size(); i++) {
								Tf3.Rec a = was0.recs.get(i), b = edited.recs.get(i);
								if (a.id == b.id && Arrays.equals(a.data, b.data)) continue;
								drawn.recs.set(i, b);
								asked.put(b, b.data.clone());
							}
						} else {
							drawn = edited;
							ChartDraw.values(drawn, how);
						}
					}
					if (modified) ChartDraw.sync(drawn, set, Tf3.read(at0));
					for (java.util.Map.Entry<Tf3.Rec, byte[]> x : asked.entrySet()) x.getKey().data = x.getValue();
					ChartDraw.structure(drawn, how);
					byte[] b = drawn.toBytes();
					if (!Arrays.equals(b, now)) ChartHandlers.writeTemplate(c, b);
				}
			}
		}
	}

	/**
	 * What the SDK's edit of a chart writes outside its template: the chart's size in thousandths of an inch (record 9),
	 * and flags of the definition's tail (+75, +77, +83, +85, +87) cleared.
	 */
	static void edited(Doc doc, Report r, Charts.Chart c, Report.Obj o) throws java.io.IOException {
		doc.contents(r);
		Rec d = c.rec.find(289);
		if (d != null) {
			byte[] b = d.body.clone();
			ChartView.Def def = ChartView.def(b);
			boolean cleared = false;
			for (int k : new int[] {75, 77, 83, 85, 87})
				if (def.tail >= 0 && def.tail + k < b.length && b[def.tail + k] != 0) {
					b[def.tail + k] = 0;
					cleared = true;
				}
			if (cleared) d.src.setBody(b);
		}
		Tslv.Record size = Parts.kid(o.rec, 9);
		if (size != null) {
			byte[] b = size.body();
			int at = PictureParts.scaleAt(b);
			if (at + 8 <= b.length) {
				Bytes.put32(b, at, (int) Math.round(o.width * 25 / 36.0));
				Bytes.put32(b, at + 4, (int) Math.round(o.height * 25 / 36.0));
				size.setBody(b);
			}
		}
	}

	static int subdocument(String storage) {
		java.util.regex.Matcher m = java.util.regex.Pattern.compile("([0-9]+)$").matcher(storage);
		return m.find() ? Integer.parseInt(m.group(1)) : Integer.MAX_VALUE;
	}

	/** The scope as the report was opened, or null for a new one. */
	static Report opened(Doc doc, Report r) {
		if (doc.opened == null) return null;
		if (r.storage.isEmpty()) return doc.opened;
		for (Report s : doc.opened.subreports) if (s.storage.equals(r.storage)) return s;
		return null;
	}

	/** Each chart's object name and section, in record order. */
	static List<String> chartKeys(Report r) {
		List<String> keys = new ArrayList<>();
		for (Rec x : Charts.chartRecords(r)) {
			String key = null;
			for (Report.Section s : r.sections())
				for (Report.Obj o : s.objects) if (o.rec == x) key = o.name + "\n" + s.name;
			keys.add(key);
		}
		return keys;
	}

	/**
	 * The SDK numbers the charts as it opens the report: each takes the counter's next number (100), in record order;
	 * a chart added (or moved, which is a remove and an add) takes the next one after those.
	 */
	static void charts(Doc doc, Report r, Report was) throws java.io.IOException {
		List<Rec> recs = Charts.chartRecords(r);
		List<String> before = was == null ? new ArrayList<>() : chartKeys(was), now = chartKeys(r);
		if (recs.isEmpty() && before.isEmpty()) return;
		Records contents = doc.contents(r);
		Tslv.Record head = contents.list().isEmpty() ? null : contents.list().get(0);
		if (head == null || head.tag() != 100) return;
		byte[] hb = head.body();
		int at = counterAt(hb);
		if (at < 0) return;
		int counter = Bytes.s32(hb, at);
		rptkit.core.Report codec = doc.src.codec;
		List<String> paths = new ArrayList<>();
		for (Rec x : recs) paths.add(Charts.streamOf(r, recs, x));
		List<rptkit.core.Report.Part> parts = new ArrayList<>();
		for (String p : paths) parts.add(p == null ? null : codec.part(p));
		for (rptkit.core.Report.Part p : parts) {
			if (p == null) continue;
			byte[] data = p.entry.data;
			codec.cfb.remove(p.path());
			p.entry = codec.cfb.addStream(r.storage, p.entry.name + " ~", data);
		}
		int added = 0;
		for (int i = 0; i < recs.size(); i++) {
			int kept = now.get(i) == null ? -1 : before.indexOf(now.get(i));
			int n = kept >= 0 ? counter + kept + 1 : counter + before.size() + ++added;
			rptkit.core.Report.Part p = parts.get(i);
			if (p != null) {
				byte[] data = p.entry.data;
				codec.cfb.remove(p.path());
				p.entry = codec.cfb.addStream(r.storage, "CHART " + n + "l", data);
			}
			Rec d = recs.get(i).find(289);
			if (d == null || d.src == null) continue;
			byte[] b = d.src.body();
			ChartView.Def def = ChartView.def(b);
			if (def == null) continue;
			int q = def.settings + 84 + Charts.shiftOf(def);
			if (q < 0 || q + 4 > b.length) continue;
			Bytes.put32(b, q, n);
			if (def.pie() && Bytes.s32(b, def.titleAt[6]) > 1) b = Bytes.setStr(b, def.titleAt[6], "");
			d.src.setBody(b);
		}
		Bytes.put32(hb, at, counter + before.size() + added);
		head.setBody(hb);
	}

	/** ReportInfo 7: 1 when the report (or a subreport) has a chart. A report without a ReportInfo gets one. */
	static void reportInfo(Doc doc, boolean anyChart) {
		boolean found = false;
		for (rptkit.core.Report.Part p : doc.src.codec.parts) {
			if (!p.base().equals("ReportInfo") || p.storage().length() > 0) continue;
			found = true;
			if (p.segments.isEmpty() || p.segments.get(0).records == null) continue;
			for (Tslv.Record x : p.segments.get(0).records.records) {
				if (x.tag() != 7 || x.length() != 2) continue;
				x.setBody(new byte[] {0, (byte) (anyChart ? 1 : 0)});
				p.segments.get(0).edited = true;
			}
		}
		if (found || doc.src.codec.cfb == null) return;
		byte[] info = NewObjects.hex(BlankParts.REPORT_INFO);
		int at = indexOf(info, new byte[] {(byte) 0xf0, 7, 8, 0, 0, 0, 0, 2}, 0);
		if (at >= 0 && anyChart) info[at + 9] = 1;
		doc.src.codec.cfb.addStream("", "ReportInfo", info);
	}

	static final java.util.regex.Pattern NO_DESCRIPTION = java.util.regex.Pattern.compile("(<Value xsi:type=\"DiscreteValue\" id=\"[0-9]+\"><IsNull>[^<]*</IsNull>)(?!<Description)");
	static final java.util.regex.Pattern SECOND_COLUMN = java.util.regex.Pattern.compile("(</Column><Column xsi:type=\"PromptPickListColumn\" id=\"[0-9]+\"><Name>)[^<]*(</Name>)");

	static final java.util.regex.Pattern META_OBJECT = java.util.regex.Pattern.compile("<MetaObject .*?</MetaObject>", java.util.regex.Pattern.DOTALL);
	static final java.util.regex.Pattern GROUP_REF = java.util.regex.Pattern.compile("<PromptGroupRef>([^<]*)</PromptGroupRef>");
	static final java.util.regex.Pattern OBJECT_ID = java.util.regex.Pattern.compile("<ID>([^<]*)</ID>");

	/**
	 * The prompts: a default value has a Description (empty when it has none); the pick list of a parameter with
	 * default values has Description for its second column.
	 */
	static void prompts(Doc doc) {
		for (rptkit.core.Report.Part p : doc.src.codec.parts) {
			if (!p.base().equals("PromptManager")) continue;
			java.util.Set<String> listed = new java.util.HashSet<>();
			for (rptkit.core.Report.Segment g : p.segments) {
				if (g.plain == null) continue;
				java.util.regex.Matcher m = META_OBJECT.matcher(new String(g.plain, java.nio.charset.StandardCharsets.UTF_8));
				while (m.find()) {
					java.util.regex.Matcher r = GROUP_REF.matcher(m.group());
					if (r.find() && m.group().contains("<DefaultValues")) listed.add(r.group(1));
				}
			}
			for (rptkit.core.Report.Segment g : p.segments) {
				if (g.plain == null) continue;
				String x = new String(g.plain, java.nio.charset.StandardCharsets.UTF_8);
				java.util.regex.Matcher m = META_OBJECT.matcher(NO_DESCRIPTION.matcher(x).replaceAll("$1<Description/>"));
				StringBuffer y = new StringBuffer();
				while (m.find()) {
					java.util.regex.Matcher id = OBJECT_ID.matcher(m.group());
					String o = id.find() && listed.contains(id.group(1)) ? SECOND_COLUMN.matcher(m.group()).replaceAll("$1Description$2") : m.group();
					m.appendReplacement(y, java.util.regex.Matcher.quoteReplacement(o));
				}
				m.appendTail(y);
				if (!y.toString().equals(x)) g.plain = y.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8);
			}
			if (p.segments.size() == 2 && p.segments.get(1).plain != null) promptGroups(doc, p);
		}
	}

	static final java.util.regex.Pattern PICK_LIST = java.util.regex.Pattern.compile("<PickList .*?</PickList>", java.util.regex.Pattern.DOTALL);
	static final java.util.regex.Pattern ID = java.util.regex.Pattern.compile("id=\"[0-9]+\"");

	/**
	 * Crystal Reports XI saved two segments: the SDK adds the third, the prompt groups of the second without their pick
	 * lists and numbered again, and its place in the index (365) beside it.
	 */
	static void promptGroups(Doc doc, rptkit.core.Report.Part p) {
		Tslv.Record index = null;
		for (rptkit.core.Report.Part c : doc.src.codec.parts) {
			if (!c.base().equals("Contents") || !c.storage().equals(p.storage()) || c.segments.isEmpty() || c.segments.get(0).records == null) continue;
			for (Tslv.Record r : c.segments.get(0).records.records) if (r.tag() == 365) index = r;
			c.segments.get(0).edited = true;
		}
		if (index == null || index.length() != 24) return;
		String x = new String(p.segments.get(1).plain, java.nio.charset.StandardCharsets.UTF_8);
		java.util.regex.Matcher m = ID.matcher(PICK_LIST.matcher(x).replaceAll(""));
		StringBuffer y = new StringBuffer();
		int n = 0;
		while (m.find()) m.appendReplacement(y, "id=\"" + ++n + "\"");
		m.appendTail(y);
		int end = 0;
		for (rptkit.core.Report.Segment s : p.segments) end += s.zlib.length;
		rptkit.core.Report.append(p, y.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
		byte[] pair = new byte[8];
		Bytes.put32(pair, 0, end);
		index.setBody(Bytes.cat(index.body(), pair));
	}

	/** An ExportFormatOptionsStream with no options (372 count 0) goes. */
	static void exportOptions(Doc doc) {
		rptkit.core.Report codec = doc.src.codec;
		for (java.util.Iterator<rptkit.core.Report.Part> it = codec.parts.iterator(); it.hasNext();) {
			rptkit.core.Report.Part p = it.next();
			if (!p.base().equals("ExportFormatOptionsStream") || p.segments.isEmpty() || p.segments.get(0).records == null) continue;
			List<Tslv.Record> rs = p.segments.get(0).records.records;
			if (rs.isEmpty() || rs.get(0).tag() != 372 || rs.get(0).length() != 2 || Bytes.u16(rs.get(0).body(), 0) != 0) continue;
			codec.cfb.remove(p.path());
			it.remove();
		}
	}

	// ---- the version list ------------------------------------------------------------------------------------

	static final String[] VERSION_NAMES = {"Saved Date", "Build Version", "Print Engine", "OS", "Architecture"};

	/**
	 * 379 (u32 count) holds 377 groups (u32 count) of 376 (str name, str value), each closed by 378, then 380.
	 * The SDK's entry (all but the date the same) takes the save time, or is added at the end.
	 */
	static void versions(List<Tslv.Record> recs, long now) {
		int list = -1;
		for (int i = 0; i < recs.size(); i++) if (recs.get(i).tag() == 379) { list = i; break; }
		if (list < 0) return;
		String date = new SimpleDateFormat("yyyy.MM.dd HH:mm:ss Z").format(new Date(now));
		String[] values = {date, BUILD, "CRPE", "Windows Vista", "x86"};
		int end = -1;
		Tslv.Record savedDate = null;
		java.util.Map<String, String> group = new java.util.HashMap<>();
		Tslv.Record groupDate = null;
		for (int i = list + 1; i < recs.size(); i++) {
			Tslv.Record x = recs.get(i);
			if (x.tag() == 380) { end = i; break; }
			if (x.tag() == 377) { groupDate = null; group.clear(); }
			if (x.tag() == 376) {
				byte[] b = x.body();
				String name = Bytes.str(b, 0), value = Bytes.str(b, Bytes.strSize(b, 0));
				if ("Saved Date".equals(name)) groupDate = x;
				else group.put(name, value);
			}
			if (x.tag() == 378 && groupDate != null) {
				boolean same = group.size() == VERSION_NAMES.length - 1;
				for (int k = 1; k < VERSION_NAMES.length; k++) same &= values[k].equals(group.get(VERSION_NAMES[k]));
				if (same) savedDate = groupDate;
			}
		}
		if (end < 0) return;
		if (savedDate != null) {
			savedDate.setBody(version("Saved Date", date));
			return;
		}
		List<Tslv.Record> g = new ArrayList<>();
		g.add(ParameterAddHandlers.designer(377, 0x700, int32(VERSION_NAMES.length)));
		for (int i = 0; i < VERSION_NAMES.length; i++) g.add(ParameterAddHandlers.designer(376, 0x700, version(VERSION_NAMES[i], values[i])));
		g.add(closer(378));
		recs.addAll(end, g);
		Tslv.Record l = recs.get(list);
		byte[] lb = l.body();
		if (lb.length >= 4) {
			Bytes.put32(lb, 0, Bytes.s32(lb, 0) + 1);
			l.setBody(lb);
		}
	}

	static byte[] version(String name, String value) {
		return Bytes.cat(Bytes.str(name), Bytes.str(value));
	}

	static byte[] int32(int v) {
		byte[] b = new byte[4];
		Bytes.put32(b, 0, v);
		return b;
	}

	static Tslv.Record closer(int tag) {
		Tslv.Record r = new Tslv.Record();
		r.flag = 0x38 | (tag >> 8 & 3);
		r.b1 = tag & 0xff;
		r.schema = 0x700;
		r.stored = new byte[0];
		return r;
	}

	// ---- summary information ---------------------------------------------------------------------------------

	static final long FILETIME_1970 = 116444736000000000L;

	/** The SummaryInformation the SDK gives a report that has none (revision 0, no author, no times). */
	static final String SUMMARY = "feff000006020200e0859ff2f94f6810ab9108002b27b3d901000000e0859ff2f94f6810ab9108002b27b3d930000000610100001200000001"
			+ "0000009800000002000000a000000003000000ac00000004000000b800000005000000c400000006000000d000000007000000dc00000008000000e80000"
			+ "0009000000f40000000a000000000100000b0000000c0100000d000000180100000c000000240100000e000000300100000f00000038010000100000004001"
			+ "00001200000048010000000000005401000002000000e40400001f00000001000000000000001f00000001000000000000001f0000000100000000000000"
			+ "1f00000001000000000000001f00000001000000000000001f00000001000000000000001f00000001000000000000001f0000000200000030000000400000"
			+ "0000000000000000004000000000000000000000004000000000000000000000004000000000000000000000000300000000000000030000000000000003"
			+ "000000000000001f000000010000000000000001000000000000000100000000";

	static void summary(Doc doc, long now) {
		String path = ReportSettings.summaryPath(doc.model);
		rptkit.core.Report.Part part = path == null ? null : doc.src.codec.part(path);
		boolean fresh = path == null && doc.src.codec.cfb != null;
		ReportSettings.PropertySet ps = part != null ? ReportSettings.PropertySet.read(part.raw) : fresh ? ReportSettings.PropertySet.read(NewObjects.hex(SUMMARY)) : null;
		if (ps == null) return;
		String user = System.getProperty("user.name", "");
		setString(ps, 8, user);
		String rev = ps.text(9);
		try {
			setString(ps, 9, String.valueOf(Long.parseLong(rev.trim()) + 1));
		} catch (NumberFormatException e) {
			// a revision that is not a number is kept
		}
		int i = ps.ids.indexOf(10);
		if (i >= 0 && ps.values.get(i).length >= 12 && le32(ps.values.get(i), 0) == 64) {
			byte[] v = ps.values.get(i).clone();
			putLe64(v, 4, le64(v, 4) + Math.max(0, now - doc.openedAt) * 10000L);
			ps.values.set(i, v);
		}
		i = ps.ids.indexOf(13);
		if (i >= 0 && ps.values.get(i).length >= 12 && le32(ps.values.get(i), 0) == 64) {
			byte[] v = ps.values.get(i).clone();
			putLe64(v, 4, FILETIME_1970 + now * 10000L);
			ps.values.set(i, v);
		}
		i = ps.ids.indexOf(17);
		if (i >= 0) {
			ps.ids.remove(i);
			ps.values.remove(i);
		}
		if (part == null) {
			doc.src.codec.cfb.addStream("", "\u0005SummaryInformation", ps.write());
			return;
		}
		part.raw = ps.write();
		if (part.entry != null) part.entry.data = part.raw;
	}

	/** A string property in the type it has (VT_LPSTR in the report's code page, or VT_LPWSTR). */
	static void setString(ReportSettings.PropertySet ps, int pid, String s) {
		int i = ps.ids.indexOf(pid);
		if (i < 0 || le32(ps.values.get(i), 0) != 0x1e) {
			ps.setText(pid, s);
			return;
		}
		byte[] t = (s + "\0").getBytes(java.nio.charset.Charset.forName("windows-1252"));
		int pad = (4 - t.length % 4) % 4;
		byte[] v = new byte[8 + t.length + pad];
		putLe32(v, 0, 0x1e);
		putLe32(v, 4, t.length);
		System.arraycopy(t, 0, v, 8, t.length);
		ps.values.set(i, v);
	}

	static int le32(byte[] b, int p) { return (b[p] & 0xff) | (b[p + 1] & 0xff) << 8 | (b[p + 2] & 0xff) << 16 | (b[p + 3] & 0xff) << 24; }

	static void putLe32(byte[] b, int p, int v) { for (int k = 0; k < 4; k++) b[p + k] = (byte) (v >>> (8 * k)); }

	static long le64(byte[] b, int p) { return (le32(b, p) & 0xffffffffL) | (long) le32(b, p + 4) << 32; }

	static void putLe64(byte[] b, int p, long v) { for (int k = 0; k < 8; k++) b[p + k] = (byte) (v >>> (8 * k)); }
}
