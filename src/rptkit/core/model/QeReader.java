package rptkit.core.model;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import rptkit.core.Tslv;

/**
 * Reads the tables, their fields, their connections and the links from a decoded QESession stream, through
 * {@link QeSession} (data sources 2 with properties 9 and tables 3 with fields 4; link records 10, grouped into one
 * table join per pair of tables).
 */
final class QeReader {
	private QeReader() {}

	static void read(byte[] qe, Report r) {
		Tslv.Stream st = Tslv.parseAll(qe);
		if (st.records.isEmpty() || st.records.get(0).tag() != 1) return;
		QeSession s = new QeSession(r, null, st.records.get(0));
		int dsn = 0;
		for (QeSession.Ds ds : s.sources) {
			for (QeSession.Table q : ds.tables) {
				Report.Table t = new Report.Table();
				t.id = q.id;
				t.name = q.name == null ? "" : q.name;
				t.qualifiedName = q.qualified == null ? "" : q.qualified;
				t.alias = q.alias;
				t.description = q.desc == null ? "" : q.desc;
				t.kind = q.kind();
				t.commandText = q.commandText();
				for (QeTree.Node pn : q.node.kids(7)) {
					QeTree.Cur pc = new QeTree.Cur(pn.body(), 0);
					pc.s32();
					String pname = pc.str();
					if (pname != null) t.commandParameters.add(pname);
				}
				t.driver = ds.dll;
				t.databaseType = ds.type;
				t.database = ds.server;
				t.connection = dsn;
				for (QeSession.Prop p : ds.logon) t.properties.add(new Object[] {p.name, p.value, true});
				for (QeSession.Prop p : ds.other) t.properties.add(new Object[] {p.name, p.value, false});
				for (QeTree.Node f : q.node.kids(4)) {
					QeTree.Cur d = new QeTree.Cur(f.head(), 0);
					Report.DbField df = new Report.DbField();
					df.id = d.s32();
					df.name = d.str();
					if (df.name == null) continue;
					d.skipStr();
					df.valueType = d.s32();
					df.length = d.s32();
					df.table = t.alias;
					t.fields.add(df);
				}
				r.tables.add(t);
			}
			dsn++;
		}
		r.tables.sort((a, b) -> Integer.compare(a.id, b.id));
		// A command's text names its parameters as {?Name}; the runtime takes their spelling from it.
		String text = new String(qe, java.nio.charset.StandardCharsets.ISO_8859_1);
		for (Report.Parameter p : r.parameters) {
			String want = "{?" + p.name.toLowerCase(java.util.Locale.ROOT) + "}";
			String low = text.toLowerCase(java.util.Locale.ROOT);
			int at = low.indexOf(want);
			if (at >= 0) {
				p.originalName = text.substring(at + 2, at + want.length() - 1);
				p.storedProcedure = true;
			}
		}
		// link records, by id, grouped by their pair of tables
		List<int[]> recs = new ArrayList<>();
		for (QeTree.Node l : s.links()) {
			byte[] b = l.head();
			if (b.length < 20) continue;
			int[] v = new int[6];
			for (int i = 0; i < 6; i++) v[i] = i * 4 + 4 <= b.length ? QeTree.B.s32(b, i * 4) : 1;
			recs.add(v);
		}
		recs.sort((a, b) -> Integer.compare(a[0], b[0]));
		Map<String, Report.Link> joins = new LinkedHashMap<>();
		for (int[] v : recs) {
			String from = fieldName(r, v[1]), to = fieldName(r, v[2]);
			String ft = from.contains(".") ? from.substring(0, from.indexOf('.')) : from, tt = to.contains(".") ? to.substring(0, to.indexOf('.')) : to;
			String key = ft.toLowerCase(java.util.Locale.ROOT) + "\0" + tt.toLowerCase(java.util.Locale.ROOT);
			Report.Link l = joins.get(key);
			if (l == null) {
				l = new Report.Link();
				l.id = v[0];
				l.from = from;
				l.to = to;
				l.fromTable = ft;
				l.toTable = tt;
				l.operator = v[3];
				l.joinType = v[4];
				l.enforce = v[5];
				joins.put(key, l);
			}
			l.fieldLinks.add(new String[] {from, to});
			l.operators.add(v[3]);
			l.ids.add(v[0]);
		}
		r.links.addAll(joins.values());
	}

	static String fieldName(Report r, int id) {
		for (Report.Table t : r.tables) for (Report.DbField f : t.fields) if (f.id == id) return t.alias + "." + f.name;
		return "?" + id;
	}
}
