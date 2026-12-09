package rptkit.core.edit;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import rptkit.core.chart.ChartView;
import rptkit.core.chart.Charts;
import rptkit.core.model.Rec;
import rptkit.core.model.Report;

/**
 * An existing chart's "On change of" fields and values, changed in place. The group and order numbers stay, so nothing
 * that names them moves.
 */
final class ChartRegroup {
	private ChartRegroup() {}

	static final String[] OP_TITLES = {"Sum", "Average", "Sample Variance", "Sample Standard Deviation", "Maximum", "Minimum", "Count",
		"Population Variance", "Population Standard Deviation", "Distinct Count"};

	static final String DROPPED = "save: the report's saved data was not kept: a chart now draws other fields, which the saved data does not "
			+ "hold. The report shows data again once it is refreshed in the designer or on the server";

	static void set(Edit e, Report.Obj o, boolean conditions, Object v) throws EditError {
		Report r = e.scope();
		Charts.Chart c = Charts.find(r, o.name);
		String pre = e.label() + ": ChartDefinition." + (conditions ? "ConditionFields" : "DataFields");
		if (c == null) throw new EditError(e.label() + ": no chart " + o.name);
		if (!(v instanceof List)) throw new EditError(pre + ": a list");
		List<?> want = (List<?>) v;
		Rec k284 = c.rec.find(284), k294 = c.rec.find(294);
		boolean group = k284 != null && k284.body.length > k284.own + 2 && k284.body[k284.own + 2] == 1;
		if (group || k294 == null)
			throw new EditError(pre + ": a chart in the Group layout is not possible in RptKit (use the Crystal Reports designer)");
		byte[] b294 = k294.body;
		int n294 = b294.length;
		boolean all = n294 - k294.own >= 12 && Bytes.u16(b294, n294 - 10) == 1;
		boolean each = n294 - k294.own >= 12 && Bytes.u16(b294, n294 - 12) == 1;
		List<Rec> fields = k294.kids(229), values = k294.kids(127);
		if (conditions) ChartHandlers.touch(e, c).regrouped = true;
		if (conditions) conditions(e, r, c, pre, want, fields);
		else values(e, r, c, pre, want, values, fields.isEmpty(), each, all);
		if (e.doc.hasSavedData()) e.doc.dropSavedDataAs(DROPPED);
		NewObjects.reload(e);
	}

	static void conditions(Edit e, Report r, Charts.Chart c, String pre, List<?> want, List<Rec> fields) throws EditError {
		if (want.size() != fields.size())
			throw new EditError(pre + ": the chart is on change of " + fields.size() + " field(s), and a list of as many is possible in RptKit "
					+ "(use the Crystal Reports designer to add or take away one)");
		List<ChartNew.Field> conds = new ArrayList<>();
		for (Object x : want) {
			String ref;
			if (x instanceof Number) {
				int g = ((Number) x).intValue();
				if (g < 1 || g > r.groups.size()) throw new EditError(pre + ": no group " + x);
				String gf = r.groups.get(g - 1).field;
				ref = gf.startsWith("{") ? gf : "{" + gf + "}";
			} else ref = String.valueOf(x);
			ChartNew.Field f = ChartNew.field(e, r, ref);
			if (f.f.specialCode >= 0) throw new EditError(e.label() + ": Sorting field not found");
			conds.add(f);
		}
		List<String> before = rptkit.core.ChartInspect.conditionNames(r, c);
		rptkit.core.formula.Symbols sy = null;
		for (int i = 0; i < conds.size(); i++) {
			NewObjects.FieldRef f = conds.get(i).f;
			if (f.kind != 1 || before.get(i).equalsIgnoreCase(f.ref)) continue;
			if (sy == null) sy = rptkit.core.FormulaReport.symbols(r);
			if (!sy.recurs(f.ref.replaceFirst("^@", ""))) throw new EditError(e.label() + ": Cannot sort on the field");
		}
		List<Rec> names = new ArrayList<>();
		for (Rec k : r.fieldBlock.kids) if (k.tag == 121) names.add(k);
		Report.Formula[] orders = new Report.Formula[fields.size()];
		int[] nameIdx = new int[fields.size()];
		for (int i = 0; i < fields.size(); i++) {
			byte[] b = fields.get(i).body;
			int fs = Bytes.strSize(b, 0);
			String old = before.get(i), orderName = null;
			nameIdx[i] = -1;
			for (int[] at : Refs.names(b)) {
				String s = Refs.text(b, at[0], at[1]);
				int q = at[0] + 4 + at[1];
				if (q + 3 > b.length) continue;
				if (s.startsWith("@") && ChartParts.ORDER.matcher(s).find() && (b[q] & 0xff) == 1) orderName = s.substring(1);
				if (ChartParts.GROUP_NAME.matcher(s).find() && (b[q] & 0xff) == 4) nameIdx[i] = Bytes.u16(b, q + 1);
			}
			for (Report.Formula x : r.formulas) if (orderName != null && x.kind != 0 && orderName.equals(x.name)) orders[i] = x;
			if (old.equalsIgnoreCase(conds.get(i).f.ref)) continue;
			// a specified order names the old field's values in the order formula and the group record
			String plain = "if IsNull ({" + old + "})\r\nthen 2\r\nelse 2";
			boolean specified = fs + 6 <= b.length && (b[fs + 5] & 0xff) == 3;
			if (specified || orders[i] == null || !plain.equals(orders[i].text))
				throw new EditError(pre + ": the chart's groups on {" + old + "} are in an order set in the Chart Expert, which RptKit does not "
						+ "carry to another field (use the Crystal Reports designer)");
		}
		for (int i = 0; i < fields.size(); i++) {
			NewObjects.FieldRef f = conds.get(i).f;
			if (before.get(i).equalsIgnoreCase(f.ref)) continue;
			Rec g = fields.get(i);
			byte[] b = g.body;
			int fs = Bytes.strSize(b, 0);
			g.src.setBody(Bytes.cat(Bytes.str(f.ref), new byte[] {(byte) f.kind, (byte) (f.index >> 8), (byte) f.index}, Arrays.copyOfRange(b, fs + 3, b.length)));
			if (orders[i].rec != null && orders[i].rec.src != null) order(orders[i].rec.src, f, ChartNew.clockFlag(r, f));
			if (nameIdx[i] >= 0 && nameIdx[i] < names.size() && names.get(nameIdx[i]).src != null) groupName(names.get(nameIdx[i]).src, r, f);
		}
		Rec d = c.rec.find(289);
		if (d != null && !before.isEmpty()) {
			ChartView.Def def = ChartView.def(d.body);
			String old = def.titles[5];
			if (old != null && old.equals(title(r, before.get(0)))) d.src.setBody(ChartView.withTitle(def, 5, title(r, conds.get(0).f.ref)));
		}
	}

	static void values(Edit e, Report r, Charts.Chart c, String pre, List<?> want, List<Rec> values, boolean noFields, boolean each, boolean all)
			throws EditError {
		if (want.size() != values.size())
			throw new EditError(pre + ": the chart shows " + values.size() + " value(s), and a list of as many is possible in RptKit "
					+ "(use the Crystal Reports designer to add or take away one)");
		List<SummaryHandlers.Spec> specs = new ArrayList<>();
		for (Object x : want) {
			SummaryHandlers.Spec sp = new SummaryHandlers.Spec();
			if (x instanceof Map) {
				Map<?, ?> m = (Map<?, ?>) x;
				for (Object k : m.keySet())
					if (!"SummarizedField".equals(k) && !"Operation".equals(k)) throw new EditError(pre + ": a value takes SummarizedField and Operation, not " + k);
				if (each) throw new EditError(e.label() + ": Chart is expecting a non-summarized field");
				Object sf = m.get("SummarizedField"), op = m.get("Operation");
				if (sf == null) throw new EditError(pre + ": a value without SummarizedField");
				sp.f = ChartNew.field(e, r, String.valueOf(sf)).f;
				int oi = op == null ? 0 : Arrays.asList(SummaryHandlers.OPS).indexOf(String.valueOf(op));
				if (oi < 0 || oi > 9) throw new EditError(pre + ": the operation " + op + " is not possible in RptKit (use the Crystal Reports designer)");
				if (oi != 6 && oi != 9 && !SummaryHandlers.numeric(sp.f.valueType))
					throw new EditError(e.label() + ": The data fields in chart definition must be numeric fields.");
				sp.op = oi;
			} else {
				sp.f = ChartNew.field(e, r, String.valueOf(x)).f;
				sp.op = each || !SummaryHandlers.numeric(sp.f.valueType) ? 6 : 0;
			}
			specs.add(sp);
		}
		List<String> oldTitles = new ArrayList<>();
		for (int i = 0; i < values.size(); i++) {
			Rec v = values.get(i);
			Layered l = new Layered(v.src);
			int l126 = l.level(126), l113 = l.level(113);
			if (l126 < 0 || l113 < 0) throw new EditError(pre + ": the chart's value " + (i + 1) + " is in a form RptKit does not read (use the Crystal Reports designer)");
			SummaryHandlers.Spec sp = specs.get(i);
			byte[] o126 = l.own(l126);
			int fs = Bytes.strSize(o126, 4);
			String oldRef = Refs.text(o126, 4, fs - 4);
			oldTitles.add(valueTitle(r, o126[0] & 0xff, oldRef));
			// for each record the operation is not used: the designer writes Sum, the runtime Count, and either stays
			if (each) {
				int was = o126[0] & 0xff;
				sp.op = was == 6 || was == 9 || (was <= 9 && SummaryHandlers.numeric(sp.f.valueType)) ? was : 6;
			}
			if ((o126[0] & 0xff) == sp.op && oldRef.equalsIgnoreCase(sp.f.ref)) continue;
			l.setOwn(l126, Bytes.cat(new byte[] {(byte) sp.op}, Arrays.copyOfRange(o126, 1, 4), Bytes.str(sp.f.ref),
					new byte[] {(byte) sp.f.kind, (byte) (sp.f.index >> 8), (byte) sp.f.index}, Arrays.copyOfRange(o126, 4 + fs + 3, o126.length)));
			byte[] o113 = l.own(l113);
			int s1 = Bytes.strSize(o113, 0);
			int s2 = Bytes.strSize(o113, s1 + 3);
			int[] t = RunningTotalHandlers.type(r, sp);
			l.setOwn(l113, Bytes.cat(Arrays.copyOf(o113, s1), new byte[] {(byte) t[0], (byte) (t[1] >> 8), (byte) t[1]},
					Arrays.copyOfRange(o113, s1 + 3, s1 + 3 + s2), SummaryHandlers.int32(t[2]), Arrays.copyOfRange(o113, s1 + 3 + s2 + 4, o113.length)));
			l.commit();
		}
		Rec d = c.rec.find(289);
		if (d != null && !specs.isEmpty()) {
			ChartView.Def def = ChartView.def(d.body);
			String old = def.titles[6];
			SummaryHandlers.Spec sp = specs.get(0);
			if (old != null && !old.isEmpty() && old.equals(oldTitles.get(0))) d.src.setBody(ChartView.withTitle(def, 6, valueTitle(r, sp.op, sp.f.ref)));
		}
	}

	static void order(rptkit.core.Tslv.Record rec, NewObjects.FieldRef f, byte clock) {
		Layered l = new Layered(rec);
		int l118 = l.level(118);
		byte[] o118 = l.own(l118);
		int q = 2;
		int deps = Bytes.u16(o118, 0);
		for (int i = 0; i < deps; i++) q += Bytes.strSize(o118, q) + 3;
		q += Bytes.strSize(o118, q);
		String dep = f.kind == 1 ? "@" + f.ref.replaceFirst("^@", "") : f.ref;
		byte[] opts = Arrays.copyOfRange(o118, q, o118.length);
		if (opts.length > 9) opts[9] = clock;
		l.setOwn(l118, Bytes.cat(new byte[] {0, 1}, Bytes.str(dep), new byte[] {(byte) f.kind, (byte) (f.index >> 8), (byte) f.index},
				Bytes.str("if IsNull ({" + dep + "})\r\nthen 2\r\nelse 2"), opts));
		l.commit();
	}

	// the designer writes a database string field's own length here, and 131070 for anything else
	static void groupName(rptkit.core.Tslv.Record rec, Report r, NewObjects.FieldRef f) {
		Layered l = new Layered(rec);
		int l113 = l.level(113);
		if (l113 < 0) return;
		byte[] o = l.own(l113);
		int s1 = Bytes.strSize(o, 0);
		int s2 = Bytes.strSize(o, s1 + 3);
		int at = s1 + 3 + s2;
		if (at + 4 > o.length) return;
		int len = 131070;
		if (f.kind == 0 && f.valueType == 11 && f.index >= 0 && f.index < r.dbFields.size() && r.dbFields.get(f.index).length > 0) len = r.dbFields.get(f.index).length;
		byte[] nb = o.clone();
		System.arraycopy(SummaryHandlers.int32(len), 0, nb, at, 4);
		l.setOwn(l113, nb);
		l.commit();
	}

	// the designer's automatic title: "@name" for a formula, the field's own name for a database field
	static String title(Report r, String ref) {
		if (ref.startsWith("@")) return ref;
		int dot = ref.lastIndexOf('.');
		return dot < 0 ? ref : ref.substring(dot + 1);
	}

	static String valueTitle(Report r, int op, String ref) {
		return (op >= 0 && op < OP_TITLES.length ? OP_TITLES[op] : "Sum") + " of " + title(r, ref);
	}
}
