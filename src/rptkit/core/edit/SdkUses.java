package rptkit.core.edit;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import rptkit.core.Tslv;
import rptkit.core.model.Rec;
import rptkit.core.model.Report;

/**
 * Formula and database field use as the SDK keeps it for a report in the designer's form (oracle: SDK saves of object
 * edits, exact/mv):
 * <ul>
 * <li>At the open the SDK compiles the formulas in use: one without dependencies gets them, and their database fields
 * join the field list (the last formula first).</li>
 * <li>A formula an edit leaves unused loses its dependencies, and a database field nothing reads then goes.</li>
 * <li>Changing an object takes its uses away and gives them back: its database fields that nothing else reads go to the
 * end of the list in the object's order, and its formulas are not compiled again, so they stay without dependencies.</li>
 * <li>A formula first used after the open is compiled then.</li>
 * </ul>
 */
final class SdkUses {
	private SdkUses() {}

	static final String COMPILED = "sdk.compiled";

	/** The formulas (lower case) the SDK has compiled in a scope (by storage). */
	@SuppressWarnings("unchecked")
	static Set<String> compiled(Doc doc, String storage) {
		Map<String, Set<String>> m = (Map<String, Set<String>>) doc.state.computeIfAbsent(COMPILED, k -> new HashMap<String, Set<String>>());
		return m.computeIfAbsent(storage, k -> new HashSet<>());
	}

	static void opened(Doc doc) throws IOException {
		SdkSave.formulaDeps(doc);
		for (Report r : scopes(doc)) compiled(doc, r.storage).addAll(FormulaHandlers.usedFormulas(doc, r, true));
	}

	static List<Report> scopes(Doc doc) {
		List<Report> out = new ArrayList<>();
		out.add(doc.model);
		out.addAll(doc.model.subreports);
		return out;
	}

	static final class Before {
		String storage, object;
		Set<String> used;
		Map<String, List<String>> deps = new HashMap<>();
		List<String> fields = new ArrayList<>();
	}

	static Before before(Edit e) {
		Report r = e.scope();
		if (r == null || r.fieldBlock == null) return null;
		Before b = new Before();
		b.storage = r.storage;
		b.used = FormulaHandlers.usedFormulas(e.doc, r, true);
		for (Report.Formula f : r.formulas) {
			String k = f.name == null ? null : f.name.toLowerCase(Locale.ROOT);
			if (f.kind != 0 || !b.used.contains(k)) continue;
			List<String> d = new ArrayList<>();
			for (int i = 0; i < f.dependencies.size(); i++) if (f.dependencyKinds.get(i) == 0) d.add(f.dependencies.get(i).toLowerCase(Locale.ROOT));
			b.deps.put(k, d);
		}
		if (e.kind.equals("object") && !e.verb.equals("add")) {
			Report.Obj x = object(r, e.name);
			if (x != null) {
				b.fields = dbRefs(refs(x));
				if (e.verb.equals("set") && ("Text".equals(x.kind) || "Field".equals(x.kind))) {
					Object n = e.json.get("values") instanceof Map ? ((Map<?, ?>) e.json.get("values")).get("Name") : null;
					b.object = n instanceof String ? (String) n : e.name;
				}
			}
		}
		return b;
	}

	static void after(Edit e, Before b) throws IOException {
		Doc doc = e.doc;
		Report r = SdkSave.scope(doc, b.storage);
		if (r == null || r.fieldBlock == null) return;
		Report.Obj x = b.object == null ? null : object(r, b.object);
		Set<String> now = FormulaHandlers.usedFormulas(doc, r, true, x);
		Set<String> candidates = new LinkedHashSet<>(b.fields);
		boolean cleared = false;
		for (Report.Formula f : r.formulas) {
			if (f.kind != 0 || f.rec == null) continue;
			String k = f.name.toLowerCase(Locale.ROOT);
			if (!b.used.contains(k) || now.contains(k)) continue;
			candidates.addAll(b.deps.getOrDefault(k, Collections.emptyList()));
			cleared |= clearDeps(f);
		}
		if (cleared) doc.reload();
		r = SdkSave.scope(doc, b.storage);
		x = b.object == null ? null : object(r, b.object);
		List<String> xRefs = x == null ? new ArrayList<>() : refs(x);
		Set<String> mine = new LinkedHashSet<>(dbRefs(xRefs));
		Set<Tslv.Record> skip = Collections.newSetFromMap(new IdentityHashMap<>());
		if (x != null && x.rec != null) skip.addAll(doc.contents(r).group(x.rec.src));
		// the object's fields nothing else reads go to the end; other fields nothing reads go
		List<String> names = names(r);
		Set<String> gone = new HashSet<>(), last = new HashSet<>();
		Records rs = doc.contents(r);
		for (int i = 0; i < names.size(); i++) {
			String ref = names.get(i).toLowerCase(Locale.ROOT);
			if (!mine.contains(ref) && !candidates.contains(ref)) continue;
			if (read(r, rs, ref, i, skip)) continue;
			if (mine.contains(ref)) last.add(ref);
			else gone.add(ref);
		}
		if (!gone.isEmpty()) {
			List<Integer> order = new ArrayList<>();
			for (int i = 0; i < names.size(); i++) if (!gone.contains(names.get(i).toLowerCase(Locale.ROOT))) order.add(i);
			reorder(doc, r, order);
			r = SdkSave.scope(doc, b.storage);
		}
		if (x == null) return;
		Set<String> compiled = compiled(doc, b.storage);
		for (String ref : xRefs) {
			if (ref.startsWith("@")) {
				String f = ref.substring(1);
				if (!compiled.contains(f)) {
					SdkSave.compile(doc, b.storage, f);
					r = SdkSave.scope(doc, b.storage);
				}
				continue;
			}
			if (!last.remove(ref)) continue;
			names = names(r);
			int at = -1;
			for (int i = 0; i < names.size(); i++) if (names.get(i).equalsIgnoreCase(ref)) at = i;
			if (at < 0 || at == names.size() - 1) continue;
			List<Integer> order = new ArrayList<>();
			for (int i = 0; i < names.size(); i++) if (i != at) order.add(i);
			order.add(at);
			reorder(doc, r, order);
			r = SdkSave.scope(doc, b.storage);
		}
	}

	static Report.Obj object(Report r, String name) {
		for (Report.Section s : r.sections()) for (Report.Obj o : s.objects) if (o.name != null && o.name.equalsIgnoreCase(name)) return o;
		return null;
	}

	/** The fields an object shows, in its order: "@formula" or "table.field" (lower case). */
	static List<String> refs(Report.Obj o) {
		List<String> out = new ArrayList<>();
		ref(o.dataSource, out);
		for (Report.Paragraph p : o.paragraphs) for (Report.Element el : p.elements) ref(el.field, out);
		for (Report.Obj k : o.children) out.addAll(refs(k));
		return out;
	}

	static void ref(String f, List<String> out) {
		if (f == null || !f.startsWith("{") || !f.endsWith("}")) return;
		String s = f.substring(1, f.length() - 1).toLowerCase(Locale.ROOT);
		if (s.isEmpty() || "?#%".indexOf(s.charAt(0)) >= 0) return;
		if (!s.startsWith("@") && s.indexOf('.') < 0) return;
		if (!out.contains(s)) out.add(s);
	}

	static List<String> dbRefs(List<String> refs) {
		List<String> out = new ArrayList<>();
		for (String s : refs) if (!s.startsWith("@")) out.add(s);
		return out;
	}

	/** "Table.Field" of each 115, in order. */
	static List<String> names(Report r) {
		List<String> out = new ArrayList<>();
		for (Report.DbField f : r.dbFields) out.add(TableHandlers.ownerOf(r, f) + "." + f.name);
		return out;
	}

	/** Whether something other than the skipped records reads the field: a formula's dependencies or another record. */
	static boolean read(Report scope, Records rs, String ref, int i, Set<Tslv.Record> skip) {
		Set<String> one = Collections.singleton(ref);
		List<Rec> f119 = new ArrayList<>(scope.body.kids);
		f119.addAll(scope.fieldBlock.kids);
		for (Rec k : f119) {
			if (k.tag != 119 || skip.contains(k.src)) continue;
			Rec b = k.self(118);
			if (b != null && TableHandlers.depsName(b, one)) return true;
		}
		for (Tslv.Record r : rs.list()) {
			if (r.tag() == 119 || r.tag() == 115 || r.length() == 0 || skip.contains(r)) continue;
			if (Refs.refers(r, ref, 0, i)) return true;
		}
		return false;
	}

	/** A formula's dependencies go (118: no entries; its text and options stay). */
	static boolean clearDeps(Report.Formula f) {
		Layered l = new Layered(f.rec.src);
		int l118 = l.level(118);
		if (l118 < 0) return false;
		byte[] own = l.own(l118);
		int n = Bytes.u16(own, 0);
		if (n == 0) return false;
		int p = 2;
		for (int i = 0; i < n; i++) p += Bytes.strSize(own, p) + 3;
		int end = p + Bytes.strSize(own, p);
		l.setOwn(l118, Fx.own118(new ArrayList<>(), Bytes.str(own, p), Arrays.copyOfRange(own, end, own.length)));
		l.commit();
		return true;
	}

	/** Puts the 115s in a new order (indexes of the current list; one left out goes), the references following. */
	static void reorder(Doc doc, Report r, List<Integer> order) throws IOException {
		Records rs = doc.contents(r);
		List<Rec> recs = new ArrayList<>();
		for (Rec k : r.fieldBlock.kids) if (k.tag == 115) recs.add(k);
		if (recs.isEmpty()) return;
		List<String> names = names(r);
		List<List<Tslv.Record>> groups = new ArrayList<>();
		for (Rec k : recs) groups.add(rs.group(k.src));
		int at = rs.indexOf(recs.get(0).src);
		for (Rec k : recs) rs.removeGroup(k.src);
		List<Tslv.Record> ins = new ArrayList<>();
		for (int i : order) ins.addAll(groups.get(i));
		rs.insert(at, ins);
		Map<String, int[]> moves = new HashMap<>();
		for (int j = 0; j < order.size(); j++) {
			int i = order.get(j);
			if (i != j) moves.put(names.get(i) + "\0" + i, new int[] {i, j});
		}
		if (!moves.isEmpty()) Refs.each(Refs.streams(doc, r), (tag, own) -> Refs.renumber(own, moves, 0, tag));
		int dropped = recs.size() - order.size();
		if (dropped > 0) {
			Layered fb = new Layered(r.fieldBlock.src);
			int lv = fb.level(110);
			byte[] b = Bytes.copy(fb.own(lv));
			Bytes.put32(b, 0, Bytes.s32(b, 0) - dropped);
			fb.setOwn(lv, b);
			fb.commit();
		}
		rs.changed();
		doc.reload();
	}
}
