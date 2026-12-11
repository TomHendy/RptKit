package rptkit.core.model;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import rptkit.core.Tslv;
import rptkit.core.model.Report;

/**
 * A scope's QESession as an editable model: its data sources (connections) with their properties and tables, and the
 * table links. Layouts (learned from the oracle's saves, see notes.txt):
 *   session 1:     s32 1, s32 data source count, data sources (2), s32 0, s32 link count, links (10), s32 0
 *   data source 2: s32 2, str database DLL, str server type, str server name, s32 n, n logon properties (9),
 *                  s32 m, m other properties (9), s32 t, t tables (3), 12 bytes
 *   property 9:    s32 number, str name, str display name, str description, 2 bytes, value 11 > 12, s32 kind
 *                  (0x0b, 8 for a boolean), s32, s32; value 12: s32 0, u16 variant type (0 empty, 8 text, 11
 *                  boolean), then for text a str and for a boolean u16 0/1
 *   table 3:       s32 id, str name, str description, str qualified name, s32 n, n qualifiers (str), s32 kind
 *                  (1 table, 7 command), str alias, s32, s32 field count, fields (4), [command: s32 n,
 *                  n parameters (7)], the rest
 *   field 4:       s32 id, str name, s32 0 + u8 1, s32 value type, s32 length, s32, s32, [more]
 *   link 10:       s32 id, s32 from field id, s32 to field id, s32 link operator, s32 join type, s32 enforce
 * Ids (tables, fields, links) are drawn from one counter per session.
 */
public final class QeSession {
	public final Report scope;
	final rptkit.core.Report.Segment seg;
	public final Tslv.Record rec;
	public final QeTree.Node root;
	public final List<Ds> sources = new ArrayList<>();

	QeSession(Report scope, rptkit.core.Report.Segment seg, Tslv.Record rec) {
		this.scope = scope;
		this.seg = seg;
		this.rec = rec;
		this.root = QeTree.session(rec);
		for (QeTree.Node n : root.kids(2)) sources.add(new Ds(n));
	}

	/** The QESession of a scope, or null when it has none. */
	public static QeSession open(rptkit.core.Report codec, Report scope) throws IOException {
		String path = scope.storage == null || scope.storage.isEmpty() ? "QESession" : scope.storage + "/QESession";
		rptkit.core.Report.Part p = codec.part(path);
		if (p == null || p.segments.isEmpty()) return null;
		rptkit.core.Report.Segment s = p.segments.get(0);
		if (s.records == null || s.records.records.isEmpty() || s.records.records.get(0).tag() != 1) return null;
		return new QeSession(scope, s, s.records.records.get(0));
	}

	/** Writes the tree back into the stream (records and plaintext). */
	public void commit() {
		for (Ds d : sources) d.rebuild();
		rec.setBody(root.body());
		seg.plain = seg.records.toBytes();
		seg.edited = true;
	}

	// ---- links --------------------------------------------------------------------------------------------

	public List<QeTree.Node> links() { return root.kids(10); }

	/** The raw item after the last data source: s32 0, s32 link count (then the links, then s32 0). */
	private int linkCountItem() {
		int last = -1;
		for (int i = 0; i < root.items.size(); i++) if (root.items.get(i) instanceof QeTree.Node && ((QeTree.Node) root.items.get(i)).tag == 2) last = i;
		return last + 1;
	}

	/** Sets the link count field to the number of link records. */
	public void fixLinkCount() {
		int i = linkCountItem();
		byte[] b = (byte[]) root.items.get(i);
		b = b.clone();
		QeTree.B.put32(b, 4, links().size());
		root.items.set(i, b);
	}

	/** Adds a link record after the last one (or after the count). */
	public void addLink(QeTree.Node l) {
		int at = -1;
		for (int i = 0; i < root.items.size(); i++) if (root.items.get(i) instanceof QeTree.Node && ((QeTree.Node) root.items.get(i)).tag == 10) at = i;
		if (at >= 0) root.items.add(at + 1, l);
		else {
			int i = linkCountItem();
			byte[] b = (byte[]) root.items.get(i);
			// "s32 0, s32 0, s32 0" with no links: split after the count
			root.items.set(i, java.util.Arrays.copyOf(b, 8));
			root.items.add(i + 1, l);
			root.items.add(i + 2, java.util.Arrays.copyOfRange(b, 8, b.length));
		}
		fixLinkCount();
	}

	public void removeLink(QeTree.Node l) {
		int i = root.items.indexOf(l);
		root.items.remove(i);
		// merge the raw items around it again
		if (i > 0 && i < root.items.size() && root.items.get(i - 1) instanceof byte[] && root.items.get(i) instanceof byte[]) {
			root.items.set(i - 1, QeTree.B.cat((byte[]) root.items.get(i - 1), (byte[]) root.items.get(i)));
			root.items.remove(i);
		}
		fixLinkCount();
	}

	/**
	 * Replaces every link record with the given ones, in that order, numbered after the highest table or field id
	 * (the runtime numbers its records afresh on each save).
	 */
	public void setLinks(List<QeTree.Node> ls) {
		for (QeTree.Node n : new ArrayList<>(links())) removeLink(n);
		int id = 0;
		for (Ds d : sources) for (Table t : d.tables) {
			id = Math.max(id, t.id);
			for (QeTree.Node f : t.node.kids(4)) id = Math.max(id, QeTree.B.s32(f.head(), 0));
			for (QeTree.Node f : t.node.kids(7)) id = Math.max(id, QeTree.B.s32(f.head(), 0));
		}
		for (QeTree.Node n : ls) {
			byte[] b = n.head().clone();
			QeTree.B.put32(b, 0, ++id);
			n.setHead(b);
			addLink(n);
		}
		fixLinkCount();
	}

	/** The highest id in use (tables, fields, links). */
	public int maxId() {
		int m = 0;
		for (Ds d : sources) for (Table t : d.tables) {
			m = Math.max(m, t.id);
			for (QeTree.Node f : t.node.kids(4)) m = Math.max(m, QeTree.B.s32(f.head(), 0));
			for (QeTree.Node f : t.node.kids(7)) m = Math.max(m, QeTree.B.s32(f.head(), 0));
		}
		for (QeTree.Node l : links()) m = Math.max(m, QeTree.B.s32(l.head(), 0));
		return m;
	}

	/** Maps every id: data sources, properties, tables, fields, parameters, links and the fields a link joins. */
	public void renumber(java.util.function.IntUnaryOperator f) {
		for (Ds d : sources) {
			if (!d.ok) continue;
			d.ver = f.applyAsInt(d.ver);
			for (Prop p : d.logon) p.num = f.applyAsInt(p.num);
			for (Prop p : d.other) p.num = f.applyAsInt(p.num);
			for (Table t : d.tables) {
				t.id = f.applyAsInt(t.id);
				for (QeTree.Node n : t.node.kids(4)) mapIds(n, f, 1);
				for (QeTree.Node n : t.node.kids(7)) mapIds(n, f, 1);
				t.rebuild();
			}
		}
		for (QeTree.Node l : links()) mapIds(l, f, 3);
	}

	static void mapIds(QeTree.Node n, java.util.function.IntUnaryOperator f, int count) {
		byte[] b = n.head().clone();
		for (int i = 0; i < count; i++) QeTree.B.put32(b, 4 * i, f.applyAsInt(QeTree.B.s32(b, 4 * i)));
		n.setHead(b);
	}

	public Table table(String alias) {
		for (Ds d : sources) for (Table t : d.tables) if (t.alias.equalsIgnoreCase(alias)) return t;
		return null;
	}

	public List<Table> tables() {
		List<Table> out = new ArrayList<>();
		for (Ds d : sources) out.addAll(d.tables);
		out.sort((a, b) -> Integer.compare(a.id, b.id));
		return out;
	}

	/** The field id of Table.Field, or -1. */
	public int fieldId(String table, String field) {
		Table t = table(table);
		if (t == null) return -1;
		for (QeTree.Node f : t.node.kids(4)) {
			QeTree.Cur c = new QeTree.Cur(f.head(), 0);
			int id = c.s32();
			if (c.str().equalsIgnoreCase(field)) return id;
		}
		return -1;
	}

	/** Table and field names of a field id: {alias, name, value type}, or null. */
	public Object[] field(int id) {
		for (Ds d : sources) for (Table t : d.tables) for (QeTree.Node f : t.node.kids(4)) {
			QeTree.Cur c = new QeTree.Cur(f.head(), 0);
			if (c.s32() != id) continue;
			String n = c.str();
			c.s32();
			c.u8();
			return new Object[] {t.alias, n, c.s32()};
		}
		return null;
	}

	// ---- data sources ---------------------------------------------------------------------------------------

	/** A data source (connection): its strings, properties and tables. */
	public static final class Ds {
		public final QeTree.Node node;
		int ver;
		public String dll, type, server;
		public final List<Prop> logon = new ArrayList<>(), other = new ArrayList<>();
		public final List<Table> tables = new ArrayList<>();
		List<Object> tail = new ArrayList<>();
		public boolean ok = true;

		Ds(QeTree.Node n) {
			node = n;
			try {
				QeTree.Seq q = new QeTree.Seq(n.items);
				ver = q.s32();
				dll = q.str();
				type = q.str();
				server = q.str();
				int nl = q.s32();
				for (int k = 0; k < nl; k++) logon.add(new Prop(q.node(9)));
				int no = q.s32();
				for (int k = 0; k < no; k++) other.add(new Prop(q.node(9)));
				int nt = q.s32();
				for (int k = 0; k < nt; k++) tables.add(new Table(q.node(3)));
				tail = q.remaining();
			} catch (RuntimeException e) {
				if (System.getenv("QE_DEBUG") != null) e.printStackTrace();
				ok = false;
			}
		}

		/** Writes the fields and children back in their layout. */
		void rebuild() {
			if (!ok) return;
			QeTree.Out o = new QeTree.Out();
			o.s32(ver).str(dll).str(type).str(server).s32(logon.size());
			for (Prop p : logon) { p.rebuild(); o.node(p.node); }
			o.s32(other.size());
			for (Prop p : other) { p.rebuild(); o.node(p.node); }
			o.s32(tables.size());
			for (Table t : tables) { t.rebuild(); o.node(t.node); }
			o.all(tail);
			List<Object> it = o.done();
			byte[] was = System.getenv("QE_DEBUG") != null ? node.body() : null;
			node.items.clear();
			node.items.addAll(it);
			if (was != null && !java.util.Arrays.equals(was, node.body())) System.err.println("rebuild " + getClass().getSimpleName() + " differs: " + QeTree.hex(was).substring(0, Math.min(200, was.length * 2)) + "\n   now " + QeTree.hex(node.body()).substring(0, Math.min(200, node.body().length * 2)));
		}

		public Prop prop(String name) {
			for (Prop p : logon) if (p.name.equalsIgnoreCase(name)) return p;
			for (Prop p : other) if (p.name.equalsIgnoreCase(name)) return p;
			return null;
		}

		/** Adds a logon property after the last one; the properties after it are numbered on. */
		public Prop addLogon(String name, Object value) {
			int num = logon.isEmpty() ? 3 : logon.get(logon.size() - 1).num + 1;
			Prop p = Prop.make(num, name, value);
			logon.add(p);
			for (Prop o : other) o.num++;
			return p;
		}
	}

	/** A connection property. */
	public static final class Prop {
		public final QeTree.Node node;
		public int num;
		public String name, display, desc;
		byte[] flags;
		public int vt;
		public Object value; // String, Boolean, or null (empty or another type)
		byte[] valueRaw; // the value's bytes after the type
		byte[] v11Head;
		List<Object> v11Tail;
		int kind;
		List<Object> tail;
		public boolean ok = true, changed;

		Prop(QeTree.Node n) {
			node = n;
			try {
				QeTree.Seq q = new QeTree.Seq(n.items);
				num = q.s32();
				name = q.str();
				display = q.str();
				desc = q.str();
				flags = q.rest(); // none seen
				QeTree.Node v11 = q.node(11);
				kind = q.s32();
				tail = q.remaining();
				QeTree.Seq w = new QeTree.Seq(v11.items);
				v11Head = w.bytes(4);
				QeTree.Node v12 = w.node(12);
				v11Tail = w.remaining();
				QeTree.Seq d = new QeTree.Seq(v12.items);
				d.bytes(4);
				vt = d.u8() << 8 | d.u8();
				List<Object> r = d.remaining();
				valueRaw = r.isEmpty() ? new byte[0] : (byte[]) r.get(0);
				if (r.size() > 1) throw new IllegalStateException("value");
				if (vt == 8) value = new QeTree.Cur(valueRaw, 0).str(); // null when empty
				else if (vt == 11) value = QeTree.B.u16(valueRaw, 0) != 0;
				else if (vt == 3) value = String.valueOf(QeTree.B.s32(valueRaw, 0));
				else value = null;
			} catch (RuntimeException e) {
				if (System.getenv("QE_DEBUG") != null) e.printStackTrace();
				ok = false;
			}
		}

		/** A new property as the runtime writes one: text (kind 0x0b) or yes/no (VT_BOOL, kind 8). */
		static Prop make(int num, String name, Object value) {
			QeTree.Node n = new QeTree.Node(0xf0, 9, 0x0901);
			QeTree.Node v11 = new QeTree.Node(0xd0, 11, -1), v12 = new QeTree.Node(0xd0, 12, -1);
			v12.items.add(new byte[6]);
			v11.items.add(new byte[4]);
			v11.items.add(v12);
			n.items.add(QeTree.B.cat(QeTree.s32(num), QeTree.str(name), QeTree.str(name), QeTree.str("")));
			n.items.add(v11);
			n.items.add(QeTree.B.cat(QeTree.s32(value instanceof Boolean ? 8 : 0x0b), new byte[8]));
			Prop p = new Prop(n);
			p.set(value);
			p.rebuild();
			return p;
		}

		/**
		 * A property framed as this one, with its own number, name (its display name too), description, value (variant
		 * type and bytes), kind and the s32 pair after the kind.
		 */
		public Prop like(int num, String name, String desc, int vt, byte[] value, int kind, int[] after) {
			Prop p = new Prop(node.copy());
			p.num = num;
			p.name = name;
			p.display = name;
			p.desc = desc;
			p.vt = vt;
			p.value = null;
			p.valueRaw = value;
			p.kind = kind;
			p.tail = new ArrayList<>();
			p.tail.add(QeTree.B.cat(QeTree.s32(after[0]), QeTree.s32(after[1])));
			p.changed = true;
			p.rebuild();
			return p;
		}

		/** No value (VT_EMPTY), as the designer saves a password. */
		public void clear() {
			vt = 0;
			value = null;
			valueRaw = new byte[0];
			changed = true;
		}

		/** A VT_UI4 value; false when it already has it. */
		public boolean setUInt(int v) {
			byte[] raw = QeTree.s32(v);
			if (vt == 19 && java.util.Arrays.equals(raw, valueRaw)) return false;
			vt = 19;
			value = null;
			valueRaw = raw;
			changed = true;
			return true;
		}

		public void set(Object v) {
			if (v instanceof Boolean) { vt = 11; value = v; }
			else { vt = 8; value = v == null ? null : v.toString(); } // "" is written as count 1 and the NUL (as the runtime does)
			changed = true;
		}

		void rebuild() {
			if (!ok) return;
			QeTree.Node v11 = (QeTree.Node) node.items.stream().filter(x -> x instanceof QeTree.Node).findFirst().get();
			if (changed) {
				QeTree.Node v12 = v11.kid(12);
				byte[] val = vt == 8 ? QeTree.str((String) value) : vt == 11 && value instanceof Boolean ? new byte[] {0, (byte) (((Boolean) value) ? 1 : 0)} : valueRaw;
				v12.items.clear();
				v12.items.add(QeTree.B.cat(new byte[4], new byte[] {(byte) (vt >>> 8), (byte) vt}, val));
			}
			QeTree.Out o = new QeTree.Out();
			o.s32(num).str(name).str(display).str(desc).bytes(flags).node(v11).s32(kind).all(tail);
			List<Object> it = o.done();
			byte[] was = System.getenv("QE_DEBUG") != null ? node.body() : null;
			node.items.clear();
			node.items.addAll(it);
			if (was != null && !java.util.Arrays.equals(was, node.body())) System.err.println("rebuild " + getClass().getSimpleName() + " differs: " + QeTree.hex(was).substring(0, Math.min(200, was.length * 2)) + "\n   now " + QeTree.hex(node.body()).substring(0, Math.min(200, node.body().length * 2)));
		}
	}

	// ---- tables ---------------------------------------------------------------------------------------------

	public static final class Table {
		public final QeTree.Node node;
		public int id;
		public String name, qualified, alias;
		public final List<String> qualifiers = new ArrayList<>();
		public String desc;
		byte[] kind, afterAlias;
		public int fieldCount;
		public boolean ok = true;

		List<Object> rest;

		Table(QeTree.Node n) {
			node = n;
			try {
				QeTree.Seq q = new QeTree.Seq(n.items);
				id = q.s32();
				name = q.str();
				desc = q.str();
				qualified = q.str();
				int np = q.s32();
				for (int i = 0; i < np; i++) qualifiers.add(q.str());
				kind = q.bytes(4);
				alias = q.str();
				afterAlias = q.bytes(4);
				fieldCount = q.s32();
				rest = q.remaining();
				if (alias == null || alias.isEmpty()) alias = name;
			} catch (RuntimeException e) {
				if (System.getenv("QE_DEBUG") != null) { e.printStackTrace(); for (Object o : n.items) System.err.println("  item " + (o instanceof byte[] ? QeTree.hex((byte[]) o) : "node " + ((QeTree.Node) o).tag)); }
				ok = false;
				if (alias == null) alias = name == null ? "?" : name;
			}
		}

		/** Replaces the field records (the parameters and the end stay). */
		public void setFields(List<QeTree.Node> fs) {
			List<Object> r = new ArrayList<>();
			boolean placed = false;
			for (Object o : rest) {
				if (o instanceof QeTree.Node && ((QeTree.Node) o).tag == 4) {
					if (!placed) { r.addAll(fs); placed = true; }
					continue;
				}
				if (!placed && !(o instanceof QeTree.Node)) { r.addAll(fs); placed = true; }
				r.add(o);
			}
			if (!placed) r.addAll(fs);
			rest = r;
			fieldCount = fs.size();
			rebuild();
		}

		/** Replaces a stored procedure's parameter records: the fields, s32 count, the parameters, the end. */
		public void setParams(List<QeTree.Node> ps) {
			List<Object> r = new ArrayList<>();
			for (Object o : rest) if (o instanceof QeTree.Node && ((QeTree.Node) o).tag == 4) r.add(o);
			r.add(QeTree.s32(ps.size()));
			r.addAll(ps);
			r.add(PROC_END.clone());
			rest = r;
			rebuild();
		}

		/** A command's text: the str after its parameters (s32 0, str text, the end). */
		public void setCommandText(String text) {
			Object last = rest.get(rest.size() - 1);
			if (!(last instanceof byte[])) return;
			byte[] b = (byte[]) last;
			for (int p = 0; p + 4 <= b.length && p <= 8; p += 4) {
				int n = QeTree.B.s32(b, p);
				if (n > 0 && p + 4 + n <= b.length) {
					rest.set(rest.size() - 1, QeTree.B.cat(java.util.Arrays.copyOf(b, p), QeTree.str(text), java.util.Arrays.copyOfRange(b, p + 4 + n, b.length)));
					rebuild();
					return;
				}
			}
		}

		/** The table kind byte: 1 table, 7 command, ... */
		public int kind() { return kind == null ? 0 : kind[3] & 0xff; }

		void rebuild() {
			if (!ok) return;
			QeTree.Out o = new QeTree.Out();
			o.s32(id).str(name).str(desc).str(qualified).s32(qualifiers.size());
			for (String x : qualifiers) o.str(x);
			o.bytes(kind).str(alias).bytes(afterAlias).s32(fieldCount).all(rest);
			List<Object> it = o.done();
			byte[] was = System.getenv("QE_DEBUG") != null ? node.body() : null;
			node.items.clear();
			node.items.addAll(it);
			if (was != null && !java.util.Arrays.equals(was, node.body())) System.err.println("rebuild " + getClass().getSimpleName() + " differs: " + QeTree.hex(was).substring(0, Math.min(200, was.length * 2)) + "\n   now " + QeTree.hex(node.body()).substring(0, Math.min(200, node.body().length * 2)));
		}

		/** A command's text: the str after the parameters' block, or null. */
		public String commandText() {
			if (kind() != 7) return null;
			Object last = node.items.get(node.items.size() - 1);
			if (!(last instanceof byte[])) return null;
			byte[] b = (byte[]) last;
			// s32 0, s32 0? then str text
			for (int p = 0; p + 4 <= b.length && p <= 8; p += 4) {
				int n = QeTree.B.s32(b, p);
				if (n > 0 && p + 4 + n <= b.length) return new QeTree.Cur(b, p).str();
			}
			return null;
		}
	}

	// ---- building: new tables, fields and connections (as the runtime writes them, see notes.txt) -------------

	/** A new field record: s32 id, str name, str description ("" when none), s32 type, s32 length, s32 flags, s32 0. */
	public static QeTree.Node newField(int id, String name, String desc, int type, int length, int flags) {
		QeTree.Node n = new QeTree.Node(0xf0, 4, 0x0902);
		n.items.add(QeTree.B.cat(QeTree.s32(id), QeTree.str(name), QeTree.str(desc == null ? "" : desc), QeTree.s32(type), QeTree.s32(length), QeTree.s32(flags), QeTree.s32(0)));
		return n;
	}

	/**
	 * A new table record. A table (kind 1) ends with 20 zero bytes; a command (kind 7) with s32 0 parameters, s32 0,
	 * str text and 8 zero bytes.
	 */
	public static Table newTable(int id, String name, String qualified, List<String> qualifiers, boolean command, String alias, List<QeTree.Node> fields, String text) {
		QeTree.Node n = new QeTree.Node(0xf0, 3, 0x0902);
		QeTree.Out o = new QeTree.Out();
		o.s32(id).str(name).str("").str(qualified).s32(qualifiers.size());
		for (String q : qualifiers) o.str(q);
		o.s32(command ? 7 : 1).str(alias).s32(command ? 0 : 1).s32(fields.size());
		for (QeTree.Node f : fields) o.node(f);
		if (command) o.s32(0).s32(0).str(text).bytes(new byte[8]);
		else o.bytes(new byte[20]);
		n.items.addAll(o.done());
		return new Table(n);
	}

	/** A stored procedure's record ends so, after its parameters, in every file seen (designer and runtime). */
	static final byte[] PROC_END = hexBytes("00000000000000010000000001000000000100000000010000000000000000010000000000");

	/** After a parameter's type: u16 0 and its empty value record 15; then s32 2 for a Unicode string, else 0. */
	static final byte[] PARAM_VALUE = hexBytes("0000d80f000000100f0f0f0fd7030f0f0f09030303030303");
	public static final int PARAM_VALUE_LENGTH = 24;
	static final byte[] PARAM_END = hexBytes("000000000000000000000000000000000000000100d8210000001021212121f92d212121272d2d2d2d2d2d000000000000000000000001000001000000000000000000000001");

	/**
	 * A stored procedure's parameter record: s32 id, str name, str "", s32 direction (1 in, 4 the return value),
	 * s32 type, s32 length, s32 0x10000 (0 for the return value), then the empty values (oracle: the runtime's
	 * Procedure added on a live connection, string, number, date, bit and Unicode parameters).
	 */
	public static QeTree.Node newProcParam(int id, String name, boolean ret, int type, int length, boolean unicode) {
		QeTree.Node n = new QeTree.Node(0xf0, 7, 0x0902);
		n.items.add(QeTree.B.cat(QeTree.s32(id), QeTree.str(name), QeTree.str(""), QeTree.s32(ret ? 4 : 1), QeTree.s32(type), QeTree.s32(length),
				QeTree.s32(ret ? 0 : 0x10000), PARAM_VALUE, QeTree.s32(unicode ? 2 : 0), PARAM_END));
		return n;
	}

	/** A new stored procedure record (kind 5): its fields, s32 count, @RETURN_VALUE and the parameters, the end. */
	public static Table newProcedure(int id, String name, String qualified, List<String> qualifiers, String alias, List<QeTree.Node> fields, List<QeTree.Node> params) {
		QeTree.Node n = new QeTree.Node(0xf0, 3, 0x0902);
		QeTree.Out o = new QeTree.Out();
		o.s32(id).str(name).str("").str(qualified).s32(qualifiers.size());
		for (String q : qualifiers) o.str(q);
		o.s32(5).str(alias).s32(0).s32(fields.size());
		for (QeTree.Node f : fields) o.node(f);
		o.s32(params.size());
		for (QeTree.Node p : params) o.node(p);
		o.bytes(PROC_END.clone());
		n.items.addAll(o.done());
		return new Table(n);
	}

	/**
	 * A copy of a table record under another alias (ids set by renumber), in the form the runtime writes it: fields of
	 * seven values (a designer file's extra bytes go), and a table's 20 zero bytes or a command's s32 0, str text and 8
	 * zero bytes at the end. A command's or stored procedure's parameters are kept as they are.
	 */
	public static Table copyTable(Table t, String alias) {
		QeTree.Node n = t.node.copy();
		Table c = new Table(n);
		c.alias = alias;
		if (c.ok) {
			String text = c.commandText();
			List<Object> r = new ArrayList<>();
			for (QeTree.Node f : n.kids(4)) r.add(field7(f));
			if (c.kind() == 7) {
				List<QeTree.Node> ps = n.kids(7);
				r.add(QeTree.s32(ps.size()));
				for (QeTree.Node pn : ps) r.add(param7(pn));
				r.add(QeTree.B.cat(QeTree.s32(0), QeTree.str(text), new byte[8]));
			} else if (c.kind() == 5) {
				List<QeTree.Node> ps = n.kids(7);
				r.add(QeTree.s32(ps.size()));
				r.addAll(ps);
				r.add(PROC_END.clone());
			} else r.add(new byte[20]);
			c.rest = r;
			c.rebuild();
		}
		return new Table(n);
	}

	/**
	 * A command parameter as the runtime writes a copy: s32 id, str name, str prompt, s32, s32 type, s32 the value's
	 * length (a string 0x1fffe, a date 4), s32; u16 0, its value record 15 (s32 0, record 12) unmasked, and 8 zero
	 * bytes.
	 * Anything else is kept as it is.
	 */
	static QeTree.Node param7(QeTree.Node p) {
		try {
			byte[] b = p.body();
			QeTree.Cur c = new QeTree.Cur(b, 4);
			c.skipStr();
			c.skipStr();
			c.s32();
			int tAt = c.p;
			int type = c.s32();
			int at = c.p + 10;
			if ((b[at] & 0xff) != 0xd8 && (b[at] & 0xff) != 0xd0 || b[at + 1] != 0x0f) return p;
			byte[] head = java.util.Arrays.copyOf(b, at);
			// the value's length by type (a string 0x1fffe, a date 4, ...)
			int len = type == 0x0b ? 0x1fffe : type >= 0 && type < COPY_LENGTHS.length ? COPY_LENGTHS[type] : 0;
			if (QeTree.B.s32(head, tAt + 4) == 0) QeTree.B.put32(head, tAt + 4, len);
			byte[] v15 = unmask(b, at);
			byte[] in = java.util.Arrays.copyOfRange(v15, 6, v15.length);
			if (in.length < 10 || ((in[4] & 0xff) != 0xd8 && (in[4] & 0xff) != 0xd0) || in[5] != 0x0c) return p;
			byte[] v12 = unmask(in, 4);
			byte[] body15 = QeTree.B.cat(java.util.Arrays.copyOf(in, 4), v12);
			byte[] rec15 = QeTree.B.cat(new byte[] {(byte) 0xd0, 0x0f}, QeTree.s32(body15.length), body15);
			QeTree.Node n = new QeTree.Node(p.flag, p.tag, p.schema);
			n.items.add(QeTree.B.cat(head, rec15, new byte[8]));
			return n;
		} catch (RuntimeException x) {
			return p;
		}
	}

	/** The record at b[at] (flag, tag, s32 length, body; flag 8: the body XORed with the tag) unmasked, header and all. */
	static byte[] unmask(byte[] b, int at) {
		int tag = b[at + 1] & 0xff, len = QeTree.B.s32(b, at + 2);
		byte[] body = java.util.Arrays.copyOfRange(b, at + 6, at + 6 + len);
		if ((b[at] & 8) != 0) for (int i = 0; i < body.length; i++) body[i] ^= (byte) tag;
		return QeTree.B.cat(new byte[] {(byte) (b[at] & ~8), (byte) tag}, QeTree.s32(len), body);
	}

	/** The length the runtime gives a field of a type it copies (0: its own; a memo or blob 0x1fffe). */
	static final int[] COPY_LENGTHS = {1, 1, 2, 2, 4, 4, 8, 8, 1, 4, 8, 0, 0, 0x1fffe, 0x1fffe, 14};

	/**
	 * A field record as the runtime writes a copy: id, name, description, type, length, flags, precision; an old
	 * decimal (16) becomes a number (6), and a type of fixed length gets that length (oracle: copies in 1 chart,
	 * 2 cities, AccountBalance).
	 */
	public static QeTree.Node field7(QeTree.Node f) {
		QeTree.Cur c = new QeTree.Cur(f.head(), 0);
		int id = c.s32();
		String name = c.str(), desc = c.str();
		int type = c.s32(), len = c.s32(), flags = c.s32(), prec = c.more() ? c.s32() : 0;
		if (type == 16) type = 6;
		if (type >= 0 && type < COPY_LENGTHS.length && COPY_LENGTHS[type] != 0) len = COPY_LENGTHS[type];
		QeTree.Node n = newField(id, name, desc, type, len, flags);
		byte[] b = n.head();
		QeTree.B.put32(b, b.length - 4, prec);
		return n;
	}

	/** A logon property of a new connection: display name and description absent. */
	static Prop logonProp(int num, String name, Object value) {
		QeTree.Node n = new QeTree.Node(0xf0, 9, 0x0901);
		QeTree.Node v11 = new QeTree.Node(0xd0, 11, -1), v12 = new QeTree.Node(0xd0, 12, -1);
		byte[] val;
		int kind = 0x0b, x = 0;
		if (value instanceof Boolean) { val = new byte[] {0, 0x0b, 0, (byte) (((Boolean) value) ? 1 : 0)}; kind = 8; }
		else if (value == null) { val = new byte[2]; x = 8; } // VT_EMPTY (the password)
		else val = QeTree.B.cat(new byte[] {0, 8}, QeTree.str(value.toString()));
		v12.items.add(QeTree.B.cat(new byte[4], val));
		v11.items.add(new byte[4]);
		v11.items.add(v12);
		n.items.add(QeTree.B.cat(QeTree.s32(num), QeTree.str(name), new byte[4], new byte[4]));
		n.items.add(v11);
		n.items.add(QeTree.B.cat(QeTree.s32(kind), QeTree.s32(x), QeTree.s32(0)));
		return new Prop(n);
	}

	/**
	 * A new connection as the runtime builds one from given attributes (keys in the order given): its type is always
	 * "JDBC (JNDI)"; the logon properties are PreQEServerType "JDBC (JNDI)" when no Server Type is given,
	 * PreQEServerName when no Server Name is given, Database DLL, then the others in java.util.HashMap order (Server
	 * Name and Server Type each after their PreQE twin; PreQE keys given are left out), User ID and Password; then the
	 * driver's 32 properties, the last "Connection Name" = connection&lt;n&gt;.
	 */
	public static Ds newDs(Map<String, Object> attrs, String user, int connNo) {
		String dll = str(get(attrs, "Database DLL"));
		String server = serverOf(attrs);
		List<Object[]> logon = new ArrayList<>();
		if (get(attrs, "Server Type") == null && !has(attrs, "Server Type")) logon.add(new Object[] {"PreQEServerType", "JDBC (JNDI)"});
		if (!has(attrs, "Server Name")) logon.add(new Object[] {"PreQEServerName", server});
		logon.add(new Object[] {"Database DLL", dll});
		for (String k : hashOrder(attrs.keySet())) {
			Object v = attrs.get(k);
			if (k.equalsIgnoreCase("Database DLL") || k.equalsIgnoreCase("PreQEServerName") || k.equalsIgnoreCase("PreQEServerType")) continue;
			if (k.equalsIgnoreCase("Server Name")) logon.add(new Object[] {"PreQEServerName", v == null ? null : str(v)});
			if (k.equalsIgnoreCase("Server Type")) logon.add(new Object[] {"PreQEServerType", v == null ? null : str(v)});
			logon.add(new Object[] {k, v instanceof Boolean || v == null ? v : str(v)});
		}
		logon.add(new Object[] {"User ID", user == null ? "" : user});
		logon.add(new Object[] {"Password", null});
		QeTree.Node n = new QeTree.Node(0xf0, 2, 0x0902);
		QeTree.Out o = new QeTree.Out();
		o.s32(0).str(dll).str("JDBC (JNDI)").str(server).s32(logon.size());
		int num = 0;
		for (Object[] l : logon) o.node(logonProp(++num, (String) l[0], l[1]).node);
		List<Object> others = QeTree.parse(2, hexBytes(QeTemplates.OTHER_PROPS));
		o.s32(others.size());
		for (int k = 0; k < others.size(); k++) {
			QeTree.Node x = (QeTree.Node) others.get(k);
			byte[] h = x.head().clone();
			QeTree.B.put32(h, 0, ++num + (k >= 4 ? 1 : 0));
			x.setHead(h);
			o.node(x);
		}
		o.s32(0).bytes(new byte[12]);
		n.items.addAll(o.done());
		Ds d = new Ds(n);
		Prop cn = d.other.get(d.other.size() - 1);
		cn.set("connection" + connNo);
		return d;
	}

	static String str(Object v) { return v == null ? "" : v instanceof String ? (String) v : v.toString(); }

	static boolean has(Map<String, Object> m, String k) { for (String x : m.keySet()) if (x.equalsIgnoreCase(k)) return true; return false; }

	static Object get(Map<String, Object> m, String k) { for (Map.Entry<String, Object> x : m.entrySet()) if (x.getKey().equalsIgnoreCase(k)) return x.getValue(); return null; }

	/** The server a new connection names: Server Name, else DSN, Data Source or Connection URL. */
	public static String serverOf(Map<String, Object> attrs) {
		for (String k : new String[] {"Server Name", "DSN", "Data Source", "Connection URL"}) if (has(attrs, k)) return str(get(attrs, k));
		return "";
	}

	/**
	 * What makes two connections one (the runtime joins a new connection to an equal one of the same report): the
	 * driver, the server, the database and the DSN, data source or URL. The logon, the server type and the other
	 * properties do not count (oracle: 4 invoice, ODBC).
	 */
	public static String connKey(String dll, String server, Map<String, Object> props) {
		StringBuilder b = new StringBuilder().append(low(dll)).append('\0').append(low(server)).append('\0').append(low(databaseOf(props)));
		for (String k : new String[] {"DSN", "Data Source", "Connection URL"}) b.append('\0').append(low(has(props, k) ? str(get(props, k)) : ""));
		return b.toString();
	}

	static String low(String s) { return s == null ? "" : s.toLowerCase(java.util.Locale.ROOT); }

	/** A connection's key (see connKey). */
	public String key(Ds d) {
		Map<String, Object> m = new java.util.LinkedHashMap<>();
		for (Prop p : d.logon) if (p.name != null) m.put(p.name, p.value);
		return connKey(d.dll, d.server, m);
	}

	/** Sets a connection's User ID in place. */
	public static void setUser(Ds d, String user) {
		for (Prop p : d.logon) if ("User ID".equals(p.name)) { if (!user.equals(p.value)) p.set(user); return; }
	}

	/**
	 * Writes a connection's User ID and Password afresh, as the runtime does to every connection a new table joins
	 * when its Password comes before its User ID (4 invoice): User ID (the user given, or the one it has) then
	 * Password (empty), in the places and numbers the two had.
	 */
	public static void freshLogon(Ds d, String user) {
		int a = -1, b = -1;
		for (int i = 0; i < d.logon.size(); i++) {
			String n = d.logon.get(i).name;
			if ("User ID".equals(n) || "Password".equals(n)) { if (a < 0) a = i; else b = i; }
		}
		if (a < 0 || b < 0) return;
		Prop pa = d.logon.get(a), pb = d.logon.get(b);
		Prop u = "User ID".equals(pa.name) ? pa : pb;
		String was = u.value instanceof String ? (String) u.value : "";
		if (u == pa) {
			// already User ID then Password: kept as they are, the user set in place when given (oracle: 1 chart)
			if (user != null && !user.equals(was)) u.set(user);
			return;
		}
		d.logon.set(a, logonProp(Math.min(pa.num, pb.num), "User ID", user != null ? user : was));
		d.logon.set(b, logonProp(Math.max(pa.num, pb.num), "Password", null));
	}

	public static String databaseOf(Map<String, Object> attrs) {
		for (String k : new String[] {"Database", "Initial Catalog", "Database Name"}) if (has(attrs, k) && get(attrs, k) != null) return str(get(attrs, k));
		return "";
	}

	public String connKey() { return null; }

	static List<String> hashOrder(java.util.Collection<String> keys) {
		int cap = 16;
		while (keys.size() > cap * 3 / 4) cap *= 2;
		List<List<String>> buckets = new ArrayList<>();
		for (int i = 0; i < cap; i++) buckets.add(new ArrayList<>());
		for (String k : keys) {
			int h = k.hashCode();
			buckets.get((h ^ (h >>> 16)) & (cap - 1)).add(k);
		}
		List<String> out = new ArrayList<>();
		for (List<String> b : buckets) out.addAll(b);
		return out;
	}

	static byte[] hexBytes(String h) {
		byte[] b = new byte[h.length() / 2];
		for (int i = 0; i < b.length; i++) b[i] = (byte) Integer.parseInt(h.substring(2 * i, 2 * i + 2), 16);
		return b;
	}

	/** Adds a connection after the last one (a session with none gets its first). */
	public void addDs(Ds d) {
		int last = -1, first = -1;
		for (int i = 0; i < root.items.size(); i++) if (root.items.get(i) instanceof QeTree.Node && ((QeTree.Node) root.items.get(i)).tag == 2) { last = i; if (first < 0) first = i; }
		if (last < 0) {
			// s32 0, s32 0 data sources, s32 0, s32 0 links, s32 0: now s32 1, s32 1, the connection, then the rest
			byte[] b = (byte[]) root.items.get(0);
			root.items.set(0, QeTree.B.cat(QeTree.s32(1), QeTree.s32(1)));
			root.items.add(1, d.node);
			root.items.add(2, java.util.Arrays.copyOfRange(b, 8, b.length));
		} else {
			root.items.add(last + 1, d.node);
			byte[] h = ((byte[]) root.items.get(first - 1)).clone();
			QeTree.B.put32(h, h.length - 4, QeTree.B.s32(h, h.length - 4) + 1);
			root.items.set(first - 1, h);
		}
		sources.add(d);
	}

	/** Removes a connection that has no tables left. */
	public void removeDs(Ds d) {
		int first = -1;
		for (int i = 0; i < root.items.size(); i++) if (root.items.get(i) instanceof QeTree.Node && ((QeTree.Node) root.items.get(i)).tag == 2) { first = i; break; }
		byte[] h = ((byte[]) root.items.get(first - 1)).clone();
		QeTree.B.put32(h, h.length - 4, QeTree.B.s32(h, h.length - 4) - 1);
		root.items.set(first - 1, h);
		int i = root.items.indexOf(d.node);
		root.items.remove(i);
		sources.remove(d);
		if (sources.isEmpty()) {
			// back to the empty session's 20 bytes
			List<Object> rest = new ArrayList<>(root.items);
			ByteArrayOutputStream o = new ByteArrayOutputStream();
			for (Object x : rest) { byte[] b = x instanceof byte[] ? (byte[]) x : ((QeTree.Node) x).toBytes(); o.write(b, 0, b.length); }
			byte[] all = o.toByteArray();
			if (all.length >= 8 && rest.size() == 2 && rest.get(0) instanceof byte[] && rest.get(1) instanceof byte[]) {
				root.items.clear();
				root.items.add(QeTree.B.cat(new byte[8], (byte[]) rest.get(1)));
			}
		} else if (i > 0 && i < root.items.size() && root.items.get(i - 1) instanceof byte[] && root.items.get(i) instanceof byte[]) {
			root.items.set(i - 1, QeTree.B.cat((byte[]) root.items.get(i - 1), (byte[]) root.items.get(i)));
			root.items.remove(i);
		}
	}

	/** The connection a table is on. */
	public Ds dsOf(Table t) {
		for (Ds d : sources) if (d.tables.contains(t)) return d;
		return null;
	}

	/**
	 * Gives the new records their ids, after every id in use (connections, properties, tables, fields, parameters,
	 * links, and the index records a designer file keeps in its tables), in the runtime's order (each connection, its
	 * properties, its tables with their fields and parameters); then the links are numbered after them. Existing records
	 * keep their ids (a designer file's index records name its fields by id). A new record has id 0 (a new connection:
	 * 0, its properties numbered from 1).
	 */
	public Map<Integer, Integer> renumber() {
		Map<Integer, Integer> map = new java.util.HashMap<>();
		int max = 1;
		for (Ds d : sources) {
			max = Math.max(max, d.ver);
			if (d.ver > 0) { for (Prop p : d.logon) max = Math.max(max, p.num); for (Prop p : d.other) max = Math.max(max, p.num); }
			for (Table t : d.tables) {
				max = Math.max(max, t.id);
				for (QeTree.Node f : t.node.kids(4)) max = Math.max(max, QeTree.B.s32(f.head(), 0));
				for (QeTree.Node f : t.node.kids(7)) max = Math.max(max, QeTree.B.s32(f.head(), 0));
				for (Object o : t.node.items) if (o instanceof byte[]) max = Math.max(max, indexIds((byte[]) o));
			}
		}
		for (QeTree.Node l : links()) max = Math.max(max, QeTree.B.s32(l.head(), 0));
		boolean indexes = false;
		for (Ds d : sources) for (Table t : d.tables) for (Object o : t.node.items) if (o instanceof byte[] && indexIds((byte[]) o) > 0) indexes = true;
		if (!indexes) return renumberAll();
		for (Ds d : sources) {
			if (d.ver <= 0) {
				int base = d.ver, id = ++max;
				d.ver = id;
				for (Prop p : d.logon) { p.num = id + p.num - base; max = Math.max(max, p.num); }
				for (Prop p : d.other) { p.num = id + p.num - base; max = Math.max(max, p.num); }
			}
			for (Table t : d.tables) {
				if (t.id <= 0) t.id = ++max;
				for (QeTree.Node f : t.node.kids(4)) if (QeTree.B.s32(f.head(), 0) <= 0) max = renum(f, max + 1, map);
				for (QeTree.Node f : t.node.kids(7)) if (QeTree.B.s32(f.head(), 0) <= 0) max = renum(f, max + 1, map);
			}
		}
		for (QeTree.Node l : links()) {
			byte[] b = l.head().clone();
			map.put(QeTree.B.s32(b, 0), ++max);
			QeTree.B.put32(b, 0, max);
			l.setHead(b);
		}
		return map;
	}

	/**
	 * Numbers every record afresh, as the runtime's save does: from the first connection's number, each connection,
	 * its properties (kept at their places relative to it), its tables with their fields and parameters, then the
	 * links. Used when no table holds index records. Returns old -> new ids of tables, fields, parameters and links.
	 */
	Map<Integer, Integer> renumberAll() {
		Map<Integer, Integer> map = new java.util.HashMap<>();
		int c = 1;
		for (Ds d : sources) if (d.ver > 0) { c = d.ver - 1; break; }
		for (Ds d : sources) {
			int base = d.ver, id = ++c;
			d.ver = id;
			for (Prop p : d.logon) { p.num = id + p.num - base; c = Math.max(c, p.num); }
			for (Prop p : d.other) { p.num = id + p.num - base; c = Math.max(c, p.num); }
			for (Table t : d.tables) {
				if (t.id > 0) map.put(t.id, c + 1);
				t.id = ++c;
				for (QeTree.Node f : t.node.kids(4)) c = renum(f, c + 1, map);
				for (QeTree.Node f : t.node.kids(7)) c = renum(f, c + 1, map);
			}
		}
		for (QeTree.Node l : links()) {
			byte[] b = l.head().clone();
			int id = QeTree.B.s32(b, 0), from = QeTree.B.s32(b, 4), to = QeTree.B.s32(b, 8);
			map.put(id, ++c);
			QeTree.B.put32(b, 0, c);
			if (map.containsKey(from)) QeTree.B.put32(b, 4, map.get(from));
			if (map.containsKey(to)) QeTree.B.put32(b, 8, map.get(to));
			l.setHead(b);
		}
		return map;
	}

	/** The highest id of the index records (8, plain or masked: s32 id first) among a table's bytes, or 0. */
	static int indexIds(byte[] b) {
		int m = 0;
		for (int i = 0; i + 10 <= b.length; i++) {
			int f = b[i] & 0xff;
			if ((f != 0xd0 && f != 0xd8) || b[i + 1] != 8) continue;
			int len = QeTree.B.s32(b, i + 2);
			if (len < 4 || i + 6 + len > b.length) continue;
			int v = QeTree.B.s32(b, i + 6);
			if (f == 0xd8) v ^= 0x08080808;
			if (v > 0 && v < 1 << 20) m = Math.max(m, v);
		}
		return m;
	}

	private static int renum(QeTree.Node f, int id, Map<Integer, Integer> map) {
		byte[] b = f.head().clone();
		int old = QeTree.B.s32(b, 0);
		if (old > 0) map.put(old, id);
		QeTree.B.put32(b, 0, id);
		f.setHead(b);
		return id;
	}
}
