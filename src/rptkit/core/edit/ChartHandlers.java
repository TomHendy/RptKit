package rptkit.core.edit;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import rptkit.core.chart.ChartView;
import rptkit.core.chart.Charts;
import rptkit.core.chart.Tf3;
import rptkit.core.model.Rec;

/**
 * "set chart:<name>" and "set designer:<name>" without the runtime.
 *
 * chart: takes template records ("Template:TAG[@DEST[#ELEMENT]][.Attribute]"), the titles' Visibility (the template's
 * LOOK_BSHOW* records) and the titles' label (the definition record 289's title strings). designer: takes the Chart
 * Expert's settings, kept in record 289 (ChartView: the settings block and its tail), and Aliases. What needs the chart
 * engine (a property that re-exports the template, Type, a whole Template, Fills, Highlights) is refused.
 *
 * Messages as the runtime-based RptKit gives them: the edit says "chart X: template" (or "designer X: set ..."); the
 * save lists each template record changed ("chart X: template TAG [DEST [ELEMENT]] Attr=value", in record order),
 * after each designer setting changed ("chart X: Key old -> new", in designer: order). An unknown designer value is a
 * save warning and leaves the setting as it was.
 */
public final class ChartHandlers {
	private ChartHandlers() {}

	public static void register(Registry r) {
		r.objectProp(new ObjectGuard());
		r.verb("set", "chart", ChartHandlers::setChart);
		r.verb("set", "designer", ChartHandlers::setDesigner);
	}

	/** What the save reports for one chart: its state when first edited and what was asked of it. */
	static final class Touched {
		String label; // "chart Graph1" or "subreport S: chart Graph1"
		String scope, name, storage;
		byte[] template0; // the template as it was
		byte[] def0; // record 289 as it was
		final Map<String, String> designer = new LinkedHashMap<>(); // asked: key -> value (valid or not)
		List<String[]> aliases;
		List<ChartView.Highlight> highlights;
		boolean regrouped;
	}

	@SuppressWarnings("unchecked")
	static Map<String, Touched> touched(Doc doc) {
		Object o = doc.state.get("charts");
		if (o == null) {
			o = new LinkedHashMap<String, Touched>();
			doc.state.put("charts", o);
			doc.saveHooks.put("charts", ChartHandlers::save);
		}
		return (Map<String, Touched>) o;
	}

	static Charts.Chart chart(Edit e) throws EditError {
		Charts.Chart c = Charts.find(e.scope(), e.name);
		if (c == null && Parts.object(e.scope(), e.name) != null) throw new EditError(e.label() + ": " + Parts.object(e.scope(), e.name).name + " is not a chart");
		if (c == null) throw new EditError(e.label() + ": no object " + e.name);
		return c;
	}

	static Touched touch(Edit e, Charts.Chart c) {
		Map<String, Touched> m = touched(e.doc);
		String key = e.scopePrefix + "\0" + c.obj.name;
		Touched t = m.get(key);
		if (t == null) {
			t = new Touched();
			t.label = e.label("chart", c.obj.name);
			t.scope = e.scopePrefix;
			t.name = c.obj.name;
			t.storage = c.scope.storage;
			byte[] tb = c.templateBytes();
			t.template0 = tb == null ? null : tb.clone();
			Rec d = c.rec.find(289);
			t.def0 = d == null ? null : d.body.clone();
			m.put(key, t);
		}
		return t;
	}

	static String text(Object v) {
		if (v == null) return "";
		if (v instanceof Number) {
			double d = ((Number) v).doubleValue();
			if (d == Math.rint(d) && Math.abs(d) < 1e15) return String.valueOf((long) d);
			return String.valueOf(d);
		}
		return String.valueOf(v);
	}

	// ------------------------------------------------------------------------------------------------ chart:

	static final String[][] TITLES = {{"root/title", "0", "LOOK_BSHOWTITLE"}, {"root/subtitle", "1", "LOOK_BSHOWSUBTITLE"},
		{"root/footnote", "2", "LOOK_BSHOWFOOTNOTE"}, {"root/xaxis/title", "5", "LOOK_BSHOWXAXISTITLE"},
		{"root/yaxis/title", "6", "LOOK_BSHOWY1AXISTITLE"}, {"root/yaxis2/title", null, "LOOK_BSHOWY2AXISTITLE"}};

	/** The longest title the chart engine takes. */
	static final int MAX_LABEL = 256;

	static void setChart(Edit e) throws EditError {
		Charts.Chart c = chart(e);
		Map<String, Object> values = e.values();
		List<String> keys = Edit.hashOrder(values.keySet());
		// check every key first: nothing changes when one is refused
		List<String> template = new ArrayList<>(), labels = new ArrayList<>();
		for (String k : keys) {
			if (k.startsWith("Template:")) {
				template.add(k);
				continue;
			}
			String[] t = title(k);
			if (t != null && k.endsWith("|Visibility")) {
				template.add(k);
				continue;
			}
			if (t != null && k.endsWith("|label") && t[1] != null) {
				labels.add(k);
				continue;
			}
			// a key that is none of these is refused, as rptkit refuses it (round 4b, case x 0064: "Title")
			if (k.equals("Type")) throw new EditError(e.label() + ": Type: a chart's type is set by ChartStyle.Type on object:" + c.obj.name);
			if (!k.contains("|") && !k.equals("Template"))
				throw new EditError(e.label() + ": " + k + ": a chart's look is set by \"region|property\", Type, Template or Template:RECORD");
			throw new EditError(e.label() + ": " + k + ": not possible in RptKit (use the Crystal Reports designer; the chart engine applies it)");
		}
		// a title that appears or goes in a report with saved records: the runtime's chart engine lays the chart out
		// again from the saved data and keeps that layout in the template (oracle cases, titles held-out)
		if (!labels.isEmpty() && e.doc.hasSavedRecords()) {
			Rec d0 = c.rec.find(289);
			ChartView.Def def0 = d0 == null ? null : ChartView.def(d0.body);
			for (String k : labels) {
				if (def0 == null) break;
				int i = Integer.parseInt(title(k)[1]);
				String cur = def0.titles[i] == null ? "" : def0.titles[i], v = text(values.get(k));
				if (v.length() > MAX_LABEL) continue; // not applied: see below
				if (autoText(def0, i)) continue; // the runtime keeps the automatic text: see below
				if (cur.isEmpty() != v.isEmpty())
					throw new EditError(e.label() + ": " + k + ": not possible in RptKit (use the Crystal Reports designer; the chart engine lays the chart out again from the saved data)");
			}
		}
		Touched tc = touch(e, c);
		boolean templateChanged = false;
		if (!template.isEmpty()) {
			Tf3 tf = c.template();
			if (tf == null) throw new EditError(e.label() + ": the chart has no template");
			byte[] before = tf.toBytes();
			for (String k : template) {
				if (k.startsWith("Template:Fill@")) {
					ChartFills.set(e, tf, k.substring(14), values.get(k));
					continue;
				}
				String v = text(values.get(k));
				if (k.startsWith("Template:")) setRecords(e, tf, k.substring(9), v);
				else {
					String[] t = title(k);
					if (!v.equals("0") && !v.equals("1")) throw new EditError(e.label() + ": " + k + " must be 1 (shown) or 0 (hidden), not " + v);
					setRecords(e, tf, t[2], v);
				}
			}
			byte[] after = tf.toBytes();
			if (!java.util.Arrays.equals(before, after)) {
				writeTemplate(c, after);
				templateChanged = true;
			}
		}
		if (templateChanged) e.change(e.label() + ": template");
		if (!labels.isEmpty()) {
			Rec d = c.rec.find(289);
			if (d == null) throw new EditError(e.label() + ": the chart has no definition record");
			byte[] b = d.body;
			for (String k : labels) {
				String v = text(values.get(k));
				int i = Integer.parseInt(title(k)[1]);
				ChartView.Def def = ChartView.def(b);
				String cur = def.titles[i] == null ? "" : def.titles[i];
				// the same text again: the runtime changes nothing and says nothing
				if (cur.equals(v)) continue;
				// the chart engine takes at most 256 characters: the runtime warns and keeps the title as it was
				// (oracle; a longer one written anyway makes the runtime read the chart's titles as empty)
				if (v.length() > MAX_LABEL) {
					e.warn(e.label() + ": " + k.replace('|', ' ') + ": not applied (a chart's text is at most "
							+ MAX_LABEL + " characters)");
					continue;
				}
				e.change(e.label() + ": " + k.replace('|', ' ') + " = " + v);
				if (autoText(def, i)) {
					// a subtitle or footnote with automatic text: with saved records the runtime keeps the automatic
					// text (the label stays empty); without, it takes the label and turns the automatic text off
					if (e.doc.hasSavedRecords()) continue;
					b = ChartView.withTitle(def, i, v);
					ChartView.Def nd = ChartView.def(b);
					if (nd.tail >= 0 && nd.tail + 77 < b.length) b[nd.tail + 77] = 0;
					continue;
				}
				b = ChartView.withTitle(def, i, v);
			}
			if (b != d.body) d.src.setBody(b);
		}
		if (tc.label == null) tc.label = e.label();
	}

	/** True when title i is a subtitle (1) or footnote (2) whose text the chart makes itself (the definition's tail[77]). */
	static boolean autoText(ChartView.Def d, int i) {
		return (i == 1 || i == 2) && d.tail >= 0 && d.tail(77) == 1;
	}

	static String[] title(String key) {
		int bar = key.indexOf('|');
		if (bar < 0) return null;
		String region = key.substring(0, bar);
		for (String[] t : TITLES) if (t[0].equals(region)) return t;
		return null;
	}

	/** Sets an attribute on every template record a spec names: TAG[@DEST[#ELEMENT]][.Attribute] (Value by default). */
	static void setRecords(Edit e, Tf3 tf, String spec, String value) throws EditError {
		String rec = spec, attr = "Value";
		int dot = spec.lastIndexOf('.');
		if (dot > 0) {
			rec = spec.substring(0, dot);
			attr = spec.substring(dot + 1);
		}
		String tag = rec, dest = null, el = null;
		int at = rec.indexOf('@');
		if (at >= 0) {
			tag = rec.substring(0, at);
			dest = rec.substring(at + 1);
			int hash = dest.indexOf('#');
			if (hash >= 0) {
				el = dest.substring(hash + 1);
				dest = dest.substring(0, hash);
			}
		}
		int id = Tf3.tagId(tag);
		int destId = dest == null ? -1 : Tf3.destId(dest);
		int elId = -2;
		if (el != null) {
			try {
				elId = Integer.parseInt(el.trim());
			} catch (NumberFormatException x) {
				elId = -3;
			}
		}
		int n = 0;
		for (int i = 0; i < tf.recs.size(); i++) {
			Tf3.Rec r = tf.recs.get(i);
			if (r.id != id) continue;
			if (dest == null ? r.dest() >= 0 && r.hasDest() && false : r.dest() != destId) continue;
			if (dest == null && r.hasDest()) continue;
			if (elId != -2 && r.element() != elId) continue;
			n++;
			String type = Tf3.attrType(r, attr);
			// numbered from 1, as the runtime numbers them in its messages (oracle cases 0216-0221)
			String where = "chart template record " + (i + 1) + " (" + r.name() + ")";
			if (type == null) throw new EditError(e.label() + ": " + where + ": unknown attribute " + attr);
			check(e, where, attr, type, value);
			try {
				if (!Tf3.set(r, attr, value)) throw new EditError(e.label() + ": " + where + ": " + attr + ": the record is too short for it");
			} catch (IllegalArgumentException x) {
				throw new EditError(e.label() + ": " + where + ": " + attr + ": " + x.getMessage());
			}
		}
		if (n == 0 || id < 0) throw new EditError(e.label() + ": the template has no record " + rec);
	}

	static void check(Edit e, String where, String attr, String type, String v) throws EditError {
		switch (type) {
		case "colhi": case "collo": case "rgb":
			if (!v.trim().matches("#[0-9A-Fa-f]{6}")) throw new EditError(e.label() + ": " + where + ": " + attr + " must be #RRGGBB: " + v);
			break;
		case "Text": case "Data": case "Name": break;
		default:
			if (!v.trim().matches("-?\\d+(\\.\\d+)?([eE][-+]?\\d+)?")) throw new EditError(e.label() + ": " + where + ": " + attr + " must be a number: " + v);
		}
	}

	static void writeTemplate(Charts.Chart c, byte[] bytes) {
		rptkit.core.Report.Part p = c.scope.source.codec.part(c.streamPath);
		p.segments.get(0).plain = bytes;
	}

	// ------------------------------------------------------------------------------------------------ designer:

	static void setDesigner(Edit e) throws EditError {
		Charts.Chart c = chart(e);
		Map<String, Object> values = e.values();
		List<String> keys = Edit.hashOrder(values.keySet());
		for (String k : keys) {
			boolean known = false;
			for (String d : ChartView.DESIGNER_KEYS) if (d.equals(k)) known = true;
			if (!known) throw new EditError(e.label() + ": no designer setting " + k + " (" + String.join(", ", ChartView.DESIGNER_KEYS) + ")");
		}
		List<ChartView.Highlight> highlights = values.containsKey("Highlights") ? highlights(e, c, values.get("Highlights")) : null;
		Rec d = c.rec.find(289);
		if (d == null) throw new EditError(e.label() + ": the chart has no designer record");
		Touched tc = touch(e, c);
		byte[] b = d.body.clone();
		Tf3 tf = c.template();
		byte[] tBefore = tf == null ? null : tf.toBytes();
		for (String k : keys) {
			Object v = values.get(k);
			if (k.equals("Aliases")) {
				if (!(v instanceof Map)) throw new EditError(e.label() + ": Aliases: an object of label -> text");
				List<String[]> pairs = new ArrayList<>();
				for (Map.Entry<?, ?> x : ((Map<?, ?>) v).entrySet()) pairs.add(new String[] {String.valueOf(x.getKey()), text(x.getValue())});
				byte[] nb = ChartView.withAliases(ChartView.def(b), pairs);
				if (nb == null) throw new EditError(e.label() + ": Aliases: the chart's designer record has no alias list");
				b = nb;
				tc.aliases = pairs;
				continue;
			}
			if (k.equals("Highlights")) {
				byte[] nb = ChartView.withHighlights(ChartView.def(b), highlights);
				if (nb == null) throw new EditError(e.label() + ": Highlights: the chart's highlight list is in a form RptKit does not read (use the Crystal Reports designer)");
				b = nb;
				tc.highlights = highlights;
				continue;
			}
			String s = text(v);
			tc.designer.put(k, s);
			ChartView.Def def = ChartView.def(b);
			if (ChartView.designerSet(def, k, s) && k.equals("LegendPosition") && tf != null) {
				try {
					setRecords(e, tf, "DEFAULT_LEGEND_POSITION", String.valueOf(ChartView.templateLegend(s)));
				} catch (EditError x) {
					// a template without the record: nothing to match
				}
			}
			b = def.b;
		}
		d.src.setBody(b);
		if (tf != null && !java.util.Arrays.equals(tBefore, tf.toBytes())) writeTemplate(c, tf.toBytes());
		e.change(e.label() + ": set " + String.join(", ", keys));
	}

	static final List<String> HIGHLIGHT_KEYS = java.util.Arrays.asList("Field", "Condition", "Value", "Color");

	/** The highlights asked for: each {"Field", "Value", "Color"}, on a text field the chart is on change of. */
	static List<ChartView.Highlight> highlights(Edit e, Charts.Chart c, Object v) throws EditError {
		String pre = e.label() + ": Highlights";
		if (!(v instanceof List)) throw new EditError(pre + ": a list of {\"Field\", \"Value\", \"Color\"}");
		List<String> on = rptkit.core.ChartInspect.conditionNames(c.scope, c);
		List<ChartView.Highlight> out = new ArrayList<>();
		for (Object o : (List<?>) v) {
			if (!(o instanceof Map)) throw new EditError(pre + ": each is {\"Field\", \"Value\", \"Color\"}");
			Map<?, ?> m = (Map<?, ?>) o;
			for (Object key : m.keySet())
				if (!HIGHLIGHT_KEYS.contains(String.valueOf(key))) throw new EditError(pre + ": no setting " + key + " (" + String.join(", ", HIGHLIGHT_KEYS) + ")");
			Object f = m.get("Field"), val = m.get("Value"), cond = m.get("Condition");
			if (f == null || val == null || m.get("Color") == null) throw new EditError(pre + ": each takes Field, Value and Color");
			if (cond != null && !"equalTo".equals(cond))
				throw new EditError(pre + ": Condition " + text(cond) + ": only equalTo is possible in RptKit (use the Crystal Reports designer)");
			NewObjects.FieldRef r = NewObjects.field(e, c.scope, text(f));
			if (r == null) throw new EditError(pre + ": no field " + text(f));
			boolean onChart = false;
			for (String n : on) if (n.equalsIgnoreCase(r.ref)) onChart = true;
			if (!onChart) {
				List<String> forms = new ArrayList<>();
				for (String n : on) forms.add("{" + n + "}");
				throw new EditError(pre + ": " + text(f) + " is not a field the chart is on change of (" + (forms.isEmpty() ? "it has none" : String.join(", ", forms)) + ")");
			}
			if (r.kind != 0 && r.kind != 1)
				throw new EditError(pre + ": " + text(f) + ": only a database field or formula is possible in RptKit (use the Crystal Reports designer)");
			if (r.valueType != 11)
				throw new EditError(pre + ": " + text(f) + ": only a text field is possible in RptKit (use the Crystal Reports designer)");
			ChartView.Highlight x = new ChartView.Highlight();
			x.value = text(val);
			int ref = Val.color(new Path("Color"), m.get("Color"));
			x.rgb = (ref & 0xff) << 16 | (ref & 0xff00) | (ref >> 16 & 0xff);
			x.field = r.ref;
			x.kind = r.kind;
			x.index = r.index;
			out.add(x);
		}
		return out;
	}

	// ------------------------------------------------------------------------------------------------ object:

	/**
	 * The object settings of a chart that the runtime's save follows with the chart engine are refused; the others go
	 * to the shared object handlers. Oracle cases (runs/chartobj, chartobj2; five reports without saved records, four
	 * with):
	 * - Name: the runtime exports the whole template again, and the designer record changes with it;
	 * - Border.HasDropShadow, Border.TopLineStyle and Border.BottomLineStyle: the runtime lays the section out again (the
	 *   chart's Top and the section's Height change);
	 * - Format.EnableSuppress in a report with saved records: on some charts the runtime exports the template again.
	 * The settings checked to give what the runtime gives are listed in OK; any other is refused.
	 */
	static final class ObjectGuard implements Registry.ObjectProp {
		static final String[] OK = {"Format.EnableKeepTogether", "Format.ToolTipText", "Format.CssClass", "Format.HyperlinkText",
			"Format.HyperlinkType", "Format.EnableCloseAtPageBreak", "Format.EnableRepeatOnHorizontalPages", "Format.EnableSuppress",
			"Border.BackgroundColor", "Border.BorderColor", "Border.LeftLineStyle", "Border.RightLineStyle", "Border.BottomLineStyle",
			"Border.HasDropShadow", "Border.TopLineStyle"};

		@Override public boolean claims(rptkit.core.model.Report.Obj o, Path p) {
			if (o.tag != 180) return false;
			return !(p.size() == 1 && p.key(0) == null && (p.is("Left") || p.is("Top") || p.is("Width") || p.is("Height") || p.is("Section")));
		}

		@Override public void set(Edit e, rptkit.core.model.Report.Obj o, Path p, Object v) throws EditError {
			String path = p.size() == 2 && p.key(0) == null && p.key(1) == null ? p.name(0) + "." + p.name(1) : null;
			if ("ChartDefinition.ConditionFields".equals(path) || "ChartDefinition.DataFields".equals(path)) {
				ChartRegroup.set(e, o, path.endsWith("ConditionFields"), v);
				return;
			}
			if (ChartRetype.KEYS.contains(path)) {
				ChartRetype.set(e, o);
				return;
			}
			boolean cond = p.isCondition() && (p.starts("Format", "ConditionFormulas") || p.starts("Border", "ConditionFormulas"));
			boolean ok = cond;
			if (path != null) for (String x : OK) if (x.equals(path)) ok = true;
			if (p.is("Name")) refuse(e, p, "Crystal Reports exports the chart's template again");
			if (ok && path != null) {
				Object cur = current(e, o, p);
				boolean same = cur != null && same(p, cur, v);
				// Border.HasDropShadow, TopLineStyle and BottomLineStyle: the runtime places the chart again so that its border
				// fits in its section, and grows the section; the shared handler does the same (ObjectHandlers.borderFit,
				// layout probes b1..b17)
				if (!same && path.equals("Format.EnableSuppress") && e.doc.hasSavedRecords())
					refuse(e, p, "the chart engine exports the chart's template again from the saved data");
			}
			Registry.ObjectProp next = null;
			for (Registry.ObjectProp h : Registry.get().objectProps) if (h != this && next == null && h.claims(o, p)) next = h;
			if (next == null) throw Parts.noProperty(e, "object:" + o.name, p);
			// a setting the shared handlers make but not checked on charts
			if (!ok) refuse(e, p, "not checked on a chart");
			next.set(e, o, p, v);
		}

		static void refuse(Edit e, Path p, String why) throws EditError {
			throw new EditError(e.label() + ": " + p.text + ": not possible on a chart in RptKit (use the Crystal Reports designer; " + why + ")");
		}

		static Object current(Edit e, rptkit.core.model.Report.Obj o, Path p) {
			rptkit.core.Json.Obj j = Parts.inspect(e, "object:" + o.name);
			Object x = j == null ? null : j.get(p.name(0));
			return x instanceof Map ? ((Map<?, ?>) x).get(p.name(1)) : null;
		}

		static boolean same(Path p, Object cur, Object v) {
			try {
				if (cur instanceof Boolean) return ((Boolean) cur) == Val.bool(p, v);
				if (p.last().endsWith("LineStyle")) return ObjectHandlers.LINE[ObjectHandlers.lineStyle(p, v)].equals(cur);
			} catch (EditError x) {
				return true; // the shared handler gives the error
			}
			return String.valueOf(cur).equals(String.valueOf(v));
		}
	}

	// ------------------------------------------------------------------------------------------------ save

	/** The template's records, each with the fill records that follow it (ChartFills). */
	static List<Tf3.Rec[]> units(Tf3 t) {
		List<Tf3.Rec[]> out = new ArrayList<>();
		List<Tf3.Rec> cur = null;
		for (Tf3.Rec r : t.recs) {
			if (cur != null && ChartFills.fillRecord(r.id)) {
				cur.add(r);
				continue;
			}
			if (cur != null) out.add(cur.toArray(new Tf3.Rec[0]));
			cur = new ArrayList<>();
			cur.add(r);
		}
		if (cur != null) out.add(cur.toArray(new Tf3.Rec[0]));
		return out;
	}

	static String where(String label, Tf3.Rec y) {
		StringBuilder sb = new StringBuilder(label + ": template " + y.name());
		if (y.destName() != null) sb.append(' ').append(y.destName());
		if (y.element() >= 0) sb.append(' ').append(y.element());
		return sb.toString();
	}

	/** "chart X: template TAG [DEST [ELEMENT]] Attr=value ... Attr removed", the attributes that changed in name order. */
	static String changed(String label, Tf3.Rec x, Tf3.Rec y) {
		Map<String, String> ax = Tf3.attributes(x), ay = Tf3.attributes(y);
		java.util.TreeSet<String> names = new java.util.TreeSet<>(ax.keySet());
		names.addAll(ay.keySet());
		StringBuilder sb = new StringBuilder(where(label, y));
		for (String k : names) {
			if (k.equals("Dest") || k.equals("Element")) continue;
			String o = ax.get(k), n = ay.get(k);
			if (n == null) sb.append(' ').append(k).append(" removed");
			else if (!n.equals(o)) sb.append(' ').append(k).append('=').append(n);
		}
		return sb.toString();
	}

	static void save(Doc doc, List<String> changes, List<String> warnings, List<String> errors) {
		Map<String, Touched> m = touched(doc);
		List<String> tlines = new ArrayList<>();
		for (Touched t : m.values()) {
			rptkit.core.model.Report scope = t.scope.isEmpty() ? doc.model : doc.scope(t.scope.substring(10, t.scope.length() - 1));
			Charts.Chart c = scope == null ? null : Charts.find(scope, t.name);
			if (c == null) continue;
			// designer settings
			if (t.def0 != null) {
				ChartView.Def d0 = ChartView.def(t.def0);
				for (String k : ChartView.DESIGNER_KEYS) {
					if (!t.designer.containsKey(k)) continue;
					String v = t.designer.get(k);
					ChartView.Def probe = ChartView.def(t.def0.clone());
					if (!ChartView.designerSet(probe, k, v)) {
						warnings.add(t.label + ": " + k + ": unknown value " + v + " (" + ChartView.choices(k) + ")");
						continue;
					}
					String old = String.valueOf(ChartView.designerValue(d0, k));
					if (!old.equals(v)) changes.add(t.label + ": " + k + " " + old + " -> " + v);
				}
				if (t.aliases != null) for (String[] p : t.aliases) changes.add(t.label + ": alias " + p[0] + " = " + p[1]);
				if (t.highlights != null) {
					if (t.highlights.isEmpty()) changes.add(t.label + ": no highlights");
					for (ChartView.Highlight x : t.highlights)
						changes.add(t.label + ": highlight " + x.fieldForm() + " = \"" + x.value + "\": " + x.color());
				}
			}
			if (t.regrouped) {
				Rec d = c.rec.find(289);
				List<ChartView.Highlight> hs = d == null ? null : ChartView.readHighlights(ChartView.def(d.body));
				List<String> on = rptkit.core.ChartInspect.conditionNames(scope, c);
				int off = 0;
				if (hs != null) for (ChartView.Highlight h : hs) {
					boolean found = false;
					for (String n : on) if (n.equalsIgnoreCase(h.field)) found = true;
					if (!found) off++;
				}
				if (off > 0) warnings.add(t.label + ": " + off + " highlight(s) are on a field the chart is no longer on change of, and color nothing: "
						+ "set Highlights again on designer:" + t.name);
			}
			// template records
			byte[] now = c.templateBytes();
			if (t.template0 != null && now != null && !java.util.Arrays.equals(t.template0, now)) {
				Tf3 a = Tf3.read(t.template0), b = Tf3.read(now);
				// a fill adds or takes away its records after the area's colour record: each record with the fill
				// records after it is one unit; units are paired in order
				List<Tf3.Rec[]> ua = units(a), ub = units(b);
				// as the oracle lists them (probes fix/fp): the fill records taken away first, then in record order
				// each record changed (its attributes in name order, one that went as "<name> removed") or added
				List<String> removed = new ArrayList<>(), rest = new ArrayList<>();
				for (int i = 0; i < Math.min(ua.size(), ub.size()); i++) {
					Tf3.Rec[] x = ua.get(i), y = ub.get(i);
					int n = Math.min(x.length, y.length), k = 0;
					for (; k < n && x[k].id == y[k].id; k++) {
						if (java.util.Arrays.equals(x[k].data, y[k].data)) continue;
						if (y[k].id == Tf3.tagId("DEFAULT_LEGEND_POSITION") && t.designer.containsKey("LegendPosition")) continue;
						rest.add(changed(t.label, x[k], y[k]));
					}
					for (int q = k; q < x.length; q++) removed.add(where(t.label, x[q]) + " removed");
					for (int q = k; q < y.length; q++) {
						StringBuilder sb = new StringBuilder(where(t.label, y[q]) + " added");
						for (Map.Entry<String, String> en : new java.util.TreeMap<>(Tf3.attributes(y[q])).entrySet()) {
							if (en.getKey().equals("Dest") || en.getKey().equals("Element")) continue;
							sb.append(' ').append(en.getKey()).append('=').append(en.getValue());
						}
						rest.add(sb.toString());
					}
				}
				tlines.addAll(removed);
				tlines.addAll(rest);
			}
		}
		changes.addAll(tlines);
	}
}
