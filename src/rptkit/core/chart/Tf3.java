package rptkit.core.chart;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A chart's 3TF template (the plaintext of its storage's "CHART n" stream): a 256-byte header that starts "TIFFGRAPH",
 * then little-endian records (u16 id, u16 length, payload) up to TERMINATE_FILE. It reads and writes the records
 * unchanged, and shows them as the XML text inspect prints (one Record per record, in file order).
 *
 * The record layouts are in {@link Tf3Spec}. A record whose first two payload words are an element index (0xFFFF for
 * none) and a destination id has Dest and Element attributes; the named fields follow, each shown always or only when
 * not zero; records with no named fields show their bytes as Data (trailing zeros left out) and DataLength (when there
 * are trailing zeros).
 */
public final class Tf3 {
	public byte[] header; // 256 bytes
	public final List<Rec> recs = new ArrayList<>();
	public byte[] tail = new byte[0]; // bytes after the last whole record

	public static final class Rec {
		public int id;
		public byte[] data;

		public Rec(int id, byte[] data) {
			this.id = id;
			this.data = data;
		}

		public int u16(int o) { return o + 2 <= data.length ? (data[o] & 0xff) | (data[o + 1] & 0xff) << 8 : 0; }

		public void put16(int o, int v) {
			data[o] = (byte) v;
			data[o + 1] = (byte) (v >> 8);
		}

		public String name() { Tag t = TAGS.get(id); return t == null ? String.valueOf(id) : t.name; }

		public boolean hasDest() { Tag t = TAGS.get(id); return t != null && t.dest && data.length >= 4; }

		public int dest() { return hasDest() ? u16(2) : -1; }

		public int element() { return hasDest() ? (u16(0) == 0xffff ? -1 : u16(0)) : -1; }

		public String destName() { int d = dest(); return d < 0 ? null : DESTS.getOrDefault(d, String.valueOf(d)); }

		public Rec copy() { return new Rec(id, data.clone()); }
	}

	public static boolean is(byte[] b) {
		return b != null && b.length >= 0x100 && new String(b, 0, 9, StandardCharsets.ISO_8859_1).equals("TIFFGRAPH");
	}

	public static Tf3 read(byte[] b) {
		if (!is(b)) throw new IllegalArgumentException("not a chart template");
		Tf3 t = new Tf3();
		t.header = java.util.Arrays.copyOf(b, 0x100);
		int off = 0x100;
		while (off + 4 <= b.length) {
			int id = (b[off] & 0xff) | (b[off + 1] & 0xff) << 8;
			int n = (b[off + 2] & 0xff) | (b[off + 3] & 0xff) << 8;
			if (off + 4 + n > b.length) break;
			t.recs.add(new Rec(id, java.util.Arrays.copyOfRange(b, off + 4, off + 4 + n)));
			off += 4 + n;
		}
		t.tail = java.util.Arrays.copyOfRange(b, off, b.length);
		return t;
	}

	public byte[] toBytes() {
		ByteArrayOutputStream o = new ByteArrayOutputStream();
		o.write(header, 0, header.length);
		for (Rec r : recs) {
			o.write(r.id & 0xff);
			o.write(r.id >> 8 & 0xff);
			o.write(r.data.length & 0xff);
			o.write(r.data.length >> 8 & 0xff);
			o.write(r.data, 0, r.data.length);
		}
		o.write(tail, 0, tail.length);
		return o.toByteArray();
	}

	// ---------------------------------------------------------------------------------------------- the spec

	static final class Field {
		final String name, type;
		final int off;
		final boolean always;

		Field(String name, int off, String type, boolean always) {
			this.name = name;
			this.off = off;
			this.type = type;
			this.always = always;
		}

		int size() {
			switch (type) {
			case "u8": return 1;
			case "u16": case "s16": return 2;
			case "u32": case "s32": case "f32": return 4;
			case "f64": return 8;
			case "rgb": return 3;
			default: return 6; // colhi, collo
			}
		}
	}

	static final class Tag {
		int id;
		String name;
		boolean dest;
		String[] order;
		final Map<String, Field> fields = new HashMap<>();
	}

	static final Map<Integer, Tag> TAGS = new HashMap<>();
	static final Map<String, Tag> TAGS_BY_NAME = new HashMap<>();
	static final Map<Integer, String> DESTS = new HashMap<>();
	static final Map<String, Integer> DEST_IDS = new HashMap<>();
	static final Map<String, Map<Integer, String>> PARTS = new HashMap<>(); // dest -> element (-1 none) -> part name
	static final Map<Integer, String> GRAPH_TYPES = new HashMap<>();

	static {
		for (String s : Tf3Spec.TAGS) {
			String[] p = s.split("\\|", -1);
			Tag t = new Tag();
			t.id = Integer.parseInt(p[0]);
			t.name = p[1];
			t.dest = p[2].equals("1");
			t.order = p[3].isEmpty() ? new String[0] : p[3].split(",");
			if (!p[4].isEmpty()) {
				for (String f : p[4].split(";")) {
					String[] q = f.split(":");
					t.fields.put(q[0], new Field(q[0], Integer.parseInt(q[1]), q[2], q[3].equals("a")));
				}
			}
			// The picture's sizes are 32-bit (the corpus has only small values).
			if (t.id == 0x2aff) {
				t.fields.put("CompressedSize", new Field("CompressedSize", 256, "u32", true));
				t.fields.put("UncompressedSize", new Field("UncompressedSize", 262, "u32", true));
			}
			TAGS.put(t.id, t);
			TAGS_BY_NAME.put(t.name, t);
		}
		for (String s : Tf3Spec.DESTS) {
			String[] p = s.split("\\|", 2);
			DESTS.put(Integer.parseInt(p[0]), p[1]);
			DEST_IDS.put(p[1], Integer.parseInt(p[0]));
		}
		for (String s : Tf3Spec.PARTS) {
			String[] p = s.split("\\|", 3);
			PARTS.computeIfAbsent(p[0], k -> new HashMap<>()).put(p[1].equals("-") ? -1 : Integer.parseInt(p[1]), p[2]);
		}
		for (String s : Tf3Spec.GRAPH_TYPES) {
			String[] p = s.split("\\|", 2);
			GRAPH_TYPES.put(Integer.parseInt(p[0]), p[1]);
		}
	}

	// ---------------------------------------------------------------------------------------------- attributes

	static String hex(byte[] b, int from, int to) {
		StringBuilder sb = new StringBuilder();
		for (int i = from; i < to; i++) sb.append(String.format("%02x", b[i] & 0xff));
		return sb.toString();
	}

	static String trimHex(byte[] b, int from) {
		int end = b.length;
		while (end > from && b[end - 1] == 0) end--;
		return hex(b, from, end);
	}

	static long le(byte[] b, int o, int n) {
		long v = 0;
		for (int i = n - 1; i >= 0; i--) v = v << 8 | (o + i < b.length ? b[o + i] & 0xff : 0);
		return v;
	}

	static String fieldValue(byte[] b, Field f) {
		int o = f.off;
		switch (f.type) {
		case "u8": return String.valueOf(le(b, o, 1));
		case "u16": return String.valueOf(le(b, o, 2));
		case "s16": return String.valueOf((short) le(b, o, 2));
		case "u32": return String.valueOf(le(b, o, 4));
		case "s32": return String.valueOf((int) le(b, o, 4));
		case "f32": return javaDouble(Float.intBitsToFloat((int) le(b, o, 4)));
		case "f64": return javaDouble(Double.longBitsToDouble(le(b, o, 8)));
		case "colhi": return String.format("#%02X%02X%02X", at(b, o + 1), at(b, o + 3), at(b, o + 5));
		case "collo": return String.format("#%02x%02x%02x", at(b, o), at(b, o + 2), at(b, o + 4));
		case "rgb": return String.format("#%02X%02X%02X", at(b, o), at(b, o + 1), at(b, o + 2));
		default: return "";
		}
	}

	static int at(byte[] b, int i) { return i < b.length ? b[i] & 0xff : 0; }

	static boolean zero(byte[] b, Field f) {
		if (f.type.equals("colhi")) return at(b, f.off + 1) == 0 && at(b, f.off + 3) == 0 && at(b, f.off + 5) == 0;
		if (f.type.equals("collo")) return at(b, f.off) == 0 && at(b, f.off + 2) == 0 && at(b, f.off + 4) == 0;
		for (int i = 0; i < f.size(); i++) if (at(b, f.off + i) != 0) return false;
		return true;
	}

	static String javaDouble(double d) {
		if (d == Math.rint(d) && !Double.isInfinite(d) && Math.abs(d) < 1e15) return String.valueOf((long) d);
		return String.valueOf(d);
	}

	/** UTF-16LE text up to its first NUL character. */
	static String utf16(byte[] b, int from, int to) {
		int n = from;
		while (n + 1 < to && (b[n] != 0 || b[n + 1] != 0)) n += 2;
		return new String(b, from, n - from, StandardCharsets.UTF_16LE);
	}

	/** The record's attributes, in the order inspect shows them. */
	public static LinkedHashMap<String, String> attributes(Rec r) {
		LinkedHashMap<String, String> a = new LinkedHashMap<>();
		Tag t = TAGS.get(r.id);
		byte[] b = r.data;
		int start = 0;
		if (t != null && t.dest && b.length >= 4) {
			a.put("Dest", r.destName());
			if (r.u16(0) != 0xffff) a.put("Element", String.valueOf(r.u16(0)));
			start = 4;
		}
		String[] order = t == null ? new String[] {"Data", "DataLength"} : t.order;
		for (String n : order) {
			Field f = t == null ? null : t.fields.get(n);
			if (f != null) {
				if (f.always || !zero(b, f)) a.put(n, fieldValue(b, f));
				continue;
			}
			switch (n) {
			case "Dest": case "Element": break;
			case "Value": a.put(n, String.valueOf(le(b, 0, 2))); break;
			case "Int32": a.put(n, String.valueOf((int) le(b, 0, 4))); break;
			case "Double": a.put(n, javaDouble(Double.longBitsToDouble(le(b, 0, 8)))); break;
			case "Text": a.put(n, utf16(b, 0, b.length)); break;
			case "Colors": {
				StringBuilder sb = new StringBuilder();
				for (int k = 0; k + 6 <= b.length; k += 6) {
					if (k > 0) sb.append(' ');
					sb.append(String.format("#%02X%02X%02X", b[k + 1] & 0xff, b[k + 3] & 0xff, b[k + 5] & 0xff));
				}
				a.put(n, sb.toString());
				break;
			}
			case "Name": case "NameBytes": case "NamePad":
				name(r, n, a);
				break;
			case "Image":
				if (r.id == 0x2aff) a.put(n, hex(b, Math.min(272, b.length), b.length));
				break;
			case "Data":
				if (start < b.length && !trimHex(b, start).isEmpty()) a.put(n, trimHex(b, start));
				break;
			case "DataLength":
				if (start < b.length && b[b.length - 1] == 0) a.put(n, String.valueOf(b.length - start));
				break;
			default: break;
			}
		}
		return a;
	}

	private static void name(Rec r, String n, Map<String, String> a) {
		byte[] b = r.data;
		if (r.id == 0x2330) {
			// a font name: 64 bytes at 4; UTF-16 when every character is one byte wide, else the bytes (DBCS names)
			int end = Math.min(68, b.length);
			int k = 4;
			while (k + 1 < end && (b[k] != 0 || b[k + 1] != 0)) k += 2;
			boolean wide = true;
			for (int i = 4; i + 1 < k; i += 2) if (b[i + 1] != 0 || (b[i] & 0xff) < 32) wide = false;
			if (n.equals("Name") && wide) a.put(n, new String(b, 4, k - 4, StandardCharsets.UTF_16LE));
			if (n.equals("NameBytes") && !wide) {
				int z = 4;
				while (z < end && b[z] != 0) z++;
				a.put(n, hex(b, 4, z));
			}
			if (n.equals("NamePad")) {
				int from;
				if (wide) from = k + 2;
				else {
					from = 4;
					while (from < end && b[from] != 0) from++;
				}
				boolean any = false;
				for (int i = from; i < end; i++) if (b[i] != 0) any = true;
				if (any) {
					int e = end;
					while (e > 4 && b[e - 1] == 0) e--;
					a.put(n, hex(b, 4, e));
				}
			}
		} else if (n.equals("Name")) {
			if (r.id == 0x2713 || r.id == 0x2719) a.put(n, utf16(b, Math.min(14, b.length), b.length));
			else if (r.id == 0x2aff) a.put(n, utf16(b, 0, Math.min(256, b.length)));
		}
	}

	static final String AUTO = "automatic colour: Color is used only without SpectrumBin=\"9999\"";

	/** What a record is for, where that is known (the XML comment). */
	public static String comment(Rec r, Map<String, String> a) {
		if (r.id == 0x7d1) return GRAPH_TYPES.get((int) le(r.data, 0, 2));
		List<String> parts = new ArrayList<>();
		String dest = a.get("Dest");
		if (dest != null) {
			Map<Integer, String> m = PARTS.get(dest);
			if (m != null) {
				int el = r.element();
				String p = m.get(el);
				if (p == null && el >= 0) {
					// series parts follow one pattern: "series N ..."
					for (Map.Entry<Integer, String> e : m.entrySet()) {
						String num = String.valueOf(e.getKey() + 1);
						if (e.getKey() >= 0 && e.getValue().startsWith("series " + num)) {
							p = "series " + (el + 1) + e.getValue().substring(7 + num.length());
							break;
						}
					}
				}
				if (p != null) parts.add(p);
			}
		}
		if (r.id == 0x2329 && "9999".equals(a.get("SpectrumBin"))) parts.add(AUTO);
		if (r.id == 0x2711) {
			String e = a.get("EffectType");
			if ("14".equals(e)) parts.add("gradient fill");
			else if ("4".equals(e)) parts.add("picture fill");
			else if ("6".equals(e)) parts.add("texture fill");
		}
		return parts.isEmpty() ? null : String.join("; ", parts);
	}

	static String esc(String s) {
		return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
	}

	static String headerField(byte[] h, int from, int to) {
		int e = from;
		while (e < to && h[e] != 0) e++;
		return new String(h, from, e - from, StandardCharsets.ISO_8859_1);
	}

	/** The template as the XML text inspect prints. */
	public String toXml() {
		StringBuilder sb = new StringBuilder();
		sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n");
		sb.append("<!-- Chart template (3TF). One Record per record of the file, in file order; see API.md, \"Chart templates\". -->\n");
		sb.append("<Template Revision=\"").append(esc(headerField(header, 10, 14)))
				.append("\" SubRevision=\"").append(esc(headerField(header, 14, 18)))
				.append("\" ByteOrder=\"").append(esc(headerField(header, 18, 22)))
				.append("\" FileFormat=\"").append(esc(headerField(header, 22, 26)))
				.append("\" Terminators=\"").append(esc(headerField(header, 26, 30)))
				.append("\" RequestFlags=\"").append(esc(headerField(header, 30, 34)))
				.append("\" Reserved=\"").append(trimHex(header, 34)).append("\">\n");
		for (Rec r : recs) {
			Map<String, String> a = attributes(r);
			sb.append("  <Record Tag=\"").append(esc(r.name())).append('"');
			for (Map.Entry<String, String> e : a.entrySet()) sb.append(' ').append(e.getKey()).append("=\"").append(esc(e.getValue())).append('"');
			sb.append("/>");
			String c = comment(r, a);
			if (c != null) sb.append(" <!-- ").append(c).append(" -->");
			sb.append('\n');
		}
		sb.append("</Template>\n");
		return sb.toString();
	}

	// ---------------------------------------------------------------------------------------------- writing attributes

	/** Sets one attribute of a record; false when the record has no such attribute. */
	public static boolean set(Rec r, String attr, String value) {
		Tag t = TAGS.get(r.id);
		byte[] b = r.data;
		Field f = t == null ? null : t.fields.get(attr);
		if (f != null) {
			if (f.off + f.size() > b.length) return false;
			putField(b, f, value);
			return true;
		}
		switch (attr) {
		case "Value": put(b, 0, 2, parseLong(value)); return b.length >= 2;
		case "Int32": put(b, 0, 4, parseLong(value)); return b.length >= 4;
		case "Double": put(b, 0, 8, Double.doubleToLongBits(Double.parseDouble(value.trim()))); return b.length >= 8;
		case "Text": {
			java.util.Arrays.fill(b, (byte) 0);
			byte[] s = value.getBytes(StandardCharsets.UTF_16LE);
			System.arraycopy(s, 0, b, 0, Math.min(s.length, b.length - 2));
			return true;
		}
		case "Data": {
			int start = t != null && t.dest ? 4 : 0;
			byte[] d = unhex(value);
			if (start + d.length > b.length) return false;
			java.util.Arrays.fill(b, start, b.length, (byte) 0);
			System.arraycopy(d, 0, b, start, d.length);
			return true;
		}
		default: return false;
		}
	}

	static long parseLong(String v) {
		String s = v.trim();
		if (s.contains(".")) return Math.round(Double.parseDouble(s));
		return Long.parseLong(s);
	}

	static void put(byte[] b, int o, int n, long v) {
		for (int i = 0; i < n && o + i < b.length; i++) b[o + i] = (byte) (v >> (8 * i));
	}

	static void putField(byte[] b, Field f, String v) {
		switch (f.type) {
		case "u8": case "u16": case "s16": case "u32": case "s32": put(b, f.off, f.size(), parseLong(v)); break;
		case "f32": put(b, f.off, 4, Float.floatToIntBits(Float.parseFloat(v.trim()))); break;
		case "f64": put(b, f.off, 8, Double.doubleToLongBits(Double.parseDouble(v.trim()))); break;
		case "colhi": {
			int c = color(v);
			b[f.off + 1] = (byte) (c >> 16);
			b[f.off + 3] = (byte) (c >> 8);
			b[f.off + 5] = (byte) c;
			break;
		}
		case "collo": {
			int c = color(v);
			b[f.off] = (byte) (c >> 16);
			b[f.off + 2] = (byte) (c >> 8);
			b[f.off + 4] = (byte) c;
			break;
		}
		case "rgb": {
			int c = color(v);
			b[f.off] = (byte) (c >> 16);
			b[f.off + 1] = (byte) (c >> 8);
			b[f.off + 2] = (byte) c;
			break;
		}
		default: break;
		}
	}

	public static int color(String v) {
		String s = v.trim();
		if (!s.matches("#[0-9A-Fa-f]{6}")) throw new IllegalArgumentException("a colour is #RRGGBB, not " + v);
		return Integer.parseInt(s.substring(1), 16);
	}

	static byte[] unhex(String s) {
		String h = s.trim();
		if (h.length() % 2 != 0) throw new IllegalArgumentException("odd number of hex digits");
		byte[] o = new byte[h.length() / 2];
		for (int i = 0; i < o.length; i++) o[i] = (byte) Integer.parseInt(h.substring(2 * i, 2 * i + 2), 16);
		return o;
	}

	/**
	 * The kind of value an attribute of the record takes, as inspect shows the record: a field type ("u16", "colhi",
	 * ...) or the attribute's own name for the generic ones ("Value", "Text", "Data", ...); null when the record has no
	 * such attribute.
	 */
	public static String attrType(Rec r, String attr) {
		if (attr.equals("Dest") || attr.equals("Element") || attr.equals("DataLength")) return null;
		Tag t = TAGS.get(r.id);
		String[] order = t == null ? new String[] {"Data"} : t.order;
		boolean listed = false;
		for (String n : order) if (n.equals(attr)) listed = true;
		if (!listed) return null;
		Field f = t == null ? null : t.fields.get(attr);
		return f != null ? f.type : attr;
	}

	/** The id of a record name (or a number given as the name), or -1. */
	public static int tagId(String name) {
		Tag t = TAGS_BY_NAME.get(name);
		if (t != null) return t.id;
		try {
			return Integer.parseInt(name);
		} catch (NumberFormatException e) {
			return -1;
		}
	}

	public static int destId(String name) {
		Integer d = DEST_IDS.get(name);
		if (d != null) return d;
		try {
			return Integer.parseInt(name);
		} catch (NumberFormatException e) {
			return -1;
		}
	}

	public static String tagName(int id) {
		Tag t = TAGS.get(id);
		return t == null ? String.valueOf(id) : t.name;
	}

	// ---------------------------------------------------------------------------------------------- reading XML

	private static final Pattern RECORD = Pattern.compile("<Record\\s+([^>]*?)/>");
	private static final Pattern TEMPLATE = Pattern.compile("<Template\\s+([^>]*?)>");
	private static final Pattern ATTR = Pattern.compile("(\\w+)=\"([^\"]*)\"");

	static Map<String, String> attrs(String s) {
		Map<String, String> m = new LinkedHashMap<>();
		Matcher a = ATTR.matcher(s);
		while (a.find()) m.put(a.group(1), unesc(a.group(2)));
		return m;
	}

	static String unesc(String s) {
		return s.replace("&quot;", "\"").replace("&lt;", "<").replace("&gt;", ">").replace("&apos;", "'").replace("&amp;", "&");
	}

	/**
	 * A template read from its XML text. Each record is rebuilt from its attributes over a record of the same tag,
	 * destination and element in {@code like} (the chart's current template) when there is one, so bytes the XML does not
	 * show stay as they were; a record with no counterpart starts from zeros of its DataLength or known size.
	 */
	public static Tf3 fromXml(String xml, Tf3 like) {
		Matcher tm = TEMPLATE.matcher(xml);
		if (!tm.find()) throw new IllegalArgumentException("no <Template> element");
		Map<String, String> h = attrs(tm.group(1));
		Tf3 t = new Tf3();
		t.header = new byte[0x100];
		byte[] magic = "TIFFGRAPH".getBytes(StandardCharsets.ISO_8859_1);
		System.arraycopy(magic, 0, t.header, 0, magic.length);
		headerPut(t.header, 10, h.get("Revision"));
		headerPut(t.header, 14, h.get("SubRevision"));
		headerPut(t.header, 18, h.get("ByteOrder"));
		headerPut(t.header, 22, h.get("FileFormat"));
		headerPut(t.header, 26, h.get("Terminators"));
		headerPut(t.header, 30, h.get("RequestFlags"));
		if (h.get("Reserved") != null) {
			byte[] res = unhex(h.get("Reserved"));
			System.arraycopy(res, 0, t.header, 34, Math.min(res.length, 0x100 - 34));
		}
		Map<String, List<Rec>> pool = new HashMap<>();
		if (like != null) for (Rec r : like.recs) pool.computeIfAbsent(key(r.id, r.dest(), r.element()), k -> new ArrayList<>()).add(r);
		Matcher m = RECORD.matcher(xml);
		while (m.find()) {
			Map<String, String> a = attrs(m.group(1));
			String tagName = a.remove("Tag");
			int id = tagId(tagName);
			if (id < 0) throw new IllegalArgumentException("unknown record " + tagName);
			Tag tag = TAGS.get(id);
			int dest = -1, el = -1;
			if (a.containsKey("Dest")) dest = destId(a.remove("Dest"));
			if (a.containsKey("Element")) el = Integer.parseInt(a.remove("Element"));
			List<Rec> cands = pool.get(key(id, dest, el));
			Rec r;
			if (cands != null && !cands.isEmpty()) r = cands.remove(0).copy();
			else r = new Rec(id, new byte[size(tag, a)]);
			if (tag != null && tag.dest && r.data.length >= 4) {
				put(r.data, 0, 2, el < 0 ? 0xffff : el);
				put(r.data, 2, 2, dest);
			}
			// clear the shown fields so attributes left out (zero) read back as zero
			if (tag != null) for (Field f : tag.fields.values()) if (f.off + f.size() <= r.data.length) {
				if (f.type.equals("colhi")) { r.data[f.off + 1] = 0; r.data[f.off + 3] = 0; r.data[f.off + 5] = 0; }
				else if (f.type.equals("collo")) { r.data[f.off] = 0; r.data[f.off + 2] = 0; r.data[f.off + 4] = 0; }
				else java.util.Arrays.fill(r.data, f.off, f.off + f.size(), (byte) 0);
			}
			for (Map.Entry<String, String> e : a.entrySet()) {
				String k = e.getKey();
				if (k.equals("DataLength")) continue;
				if (k.equals("Data") && !a.containsKey("DataLength") && tag != null) {
					int start = tag.dest ? 4 : 0;
					byte[] d = unhex(e.getValue());
					if (r.data.length != start + d.length) r.data = java.util.Arrays.copyOf(r.data, start + d.length);
				}
				if (!set(r, k, e.getValue()) && !k.equals("Name") && !k.equals("NameBytes") && !k.equals("NamePad")
						&& !k.equals("Image") && !k.equals("Colors"))
					throw new IllegalArgumentException("record " + tagName + " has no attribute " + k);
			}
			t.recs.add(r);
		}
		return t;
	}

	static int size(Tag tag, Map<String, String> a) {
		int start = tag != null && tag.dest ? 4 : 0;
		if (a.containsKey("DataLength")) return start + Integer.parseInt(a.get("DataLength"));
		if (a.containsKey("Data")) return start + a.get("Data").length() / 2;
		int n = start;
		if (tag != null) for (Field f : tag.fields.values()) n = Math.max(n, f.off + f.size());
		if (a.containsKey("Value")) n = Math.max(n, 2);
		return n;
	}

	static String key(int id, int dest, int el) { return id + "/" + dest + "/" + el; }

	static void headerPut(byte[] h, int at, String v) {
		if (v == null) return;
		byte[] s = v.getBytes(StandardCharsets.ISO_8859_1);
		System.arraycopy(s, 0, h, at, Math.min(4, s.length));
	}

	public static String lower(String s) { return s.toLowerCase(Locale.ROOT); }
}
