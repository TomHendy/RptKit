package rptkit.core.model;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

/**
 * A report group's 229 record (in its area pair 136), read and written whole (learned from the oracle: w3/logic gsp
 * probes and 82 runtime-written groups, each read to its last byte; notes in w3/logic/NOTES.txt):
 *
 *   str field, u8 kind (0 database field, 1 formula), s16 index, u8 date condition, u8 direction, u8 direction
 *   (0 ascending, 1 descending, 2 original order, 3 specified order),
 *   str the other records' group name (specified order), u16 N, u16 discard others, str the others' name (top N),
 *   slot the group name field (str "Group #n Name", u8 4, u16 group), slot the order formula ("@Group #m Order"),
 *   s16 -1, u16 0, s32 1 in specified order, s32 0,
 *   slot the GroupName condition formula ("@Group #{m} Name"), u16 1 when hierarchical,
 *   slot the parent ID field, slot the instance ID field,
 *   u8 2 for a top or bottom N, f64 the percentage, s32 with ties,
 *   slot the N formula ("@Group #{m} TopN Value", or "... TopN Percentage Value"), u16 1 for a percentage,
 *   slot the sort direction formula, s32 N, f64 the percentage, u8 the direction again.
 * A slot is str name, u8 kind, s16 index ("" 0 -1 when empty).
 */
public final class GroupRecord {
	public String field;
	public int kind, index, dateCondition, direction, direction2;
	public String unspecifiedName, othersName;
	public int n, discard;
	public final Slot groupNameField = new Slot(), order = new Slot(), nameFormula = new Slot(), parent = new Slot(), instance = new Slot(),
			count = new Slot(), sortFormula = new Slot();
	public int w1 = 0xffff, w2, specified, z, hierarchical;
	public int topN; // 2 a top or bottom N
	public double percentage, percentage2;
	public int ties, percentFlag, n2, direction3;

	public static final class Slot {
		public String name = "";
		public int kind, index = -1;

		public boolean empty() { return name.isEmpty(); }

		public void clear() { name = ""; kind = 0; index = -1; }
	}

	public static GroupRecord parse(byte[] b) {
		GroupRecord g = new GroupRecord();
		int[] q = {0};
		g.field = str(b, q);
		g.kind = u8(b, q);
		g.index = (short) u16(b, q);
		g.dateCondition = u8(b, q);
		g.direction = u8(b, q);
		g.direction2 = u8(b, q);
		g.unspecifiedName = str(b, q);
		g.n = u16(b, q);
		g.discard = u16(b, q);
		g.othersName = str(b, q);
		slot(b, q, g.groupNameField);
		slot(b, q, g.order);
		g.w1 = u16(b, q);
		g.w2 = u16(b, q);
		g.specified = s32(b, q);
		g.z = s32(b, q);
		slot(b, q, g.nameFormula);
		g.hierarchical = u16(b, q);
		slot(b, q, g.parent);
		slot(b, q, g.instance);
		g.topN = u8(b, q);
		g.percentage = f64(b, q);
		g.ties = s32(b, q);
		slot(b, q, g.count);
		g.percentFlag = u16(b, q);
		slot(b, q, g.sortFormula);
		g.n2 = s32(b, q);
		g.percentage2 = f64(b, q);
		g.direction3 = u8(b, q);
		if (q[0] != b.length) throw new IllegalArgumentException("229: " + (b.length - q[0]) + " bytes left");
		return g;
	}

	public byte[] encode() {
		ByteArrayOutputStream o = new ByteArrayOutputStream();
		str(o, field);
		o.write(kind);
		u16(o, index);
		o.write(dateCondition);
		o.write(direction);
		o.write(direction2);
		str(o, unspecifiedName);
		u16(o, n);
		u16(o, discard);
		str(o, othersName);
		slot(o, groupNameField);
		slot(o, order);
		u16(o, w1);
		u16(o, w2);
		s32(o, specified);
		s32(o, z);
		slot(o, nameFormula);
		u16(o, hierarchical);
		slot(o, parent);
		slot(o, instance);
		o.write(topN);
		f64(o, percentage);
		s32(o, ties);
		slot(o, count);
		u16(o, percentFlag);
		slot(o, sortFormula);
		s32(o, n2);
		f64(o, percentage2);
		o.write(direction3);
		return o.toByteArray();
	}

	// ---- bytes

	static int u8(byte[] b, int[] q) { return b[q[0]++] & 0xff; }

	static int u16(byte[] b, int[] q) { return (u8(b, q) << 8) | u8(b, q); }

	static int s32(byte[] b, int[] q) { return (u16(b, q) << 16) | u16(b, q); }

	static double f64(byte[] b, int[] q) {
		long v = 0;
		for (int i = 0; i < 8; i++) v = (v << 8) | u8(b, q);
		return Double.longBitsToDouble(v);
	}

	static String str(byte[] b, int[] q) {
		int n = s32(b, q);
		if (n < 0 || q[0] + n > b.length) throw new IllegalArgumentException("229: string length " + n);
		String s = n == 0 ? null : new String(b, q[0], Math.max(0, n - 1), StandardCharsets.UTF_8);
		q[0] += n;
		return s;
	}

	static void slot(byte[] b, int[] q, Slot s) {
		String n = str(b, q);
		s.name = n == null ? "" : n;
		s.kind = u8(b, q);
		s.index = (short) u16(b, q);
	}

	static void u16(ByteArrayOutputStream o, int v) { o.write(v >> 8); o.write(v); }

	static void s32(ByteArrayOutputStream o, int v) { u16(o, v >>> 16); u16(o, v & 0xffff); }

	static void f64(ByteArrayOutputStream o, double d) {
		long v = Double.doubleToRawLongBits(d);
		for (int i = 7; i >= 0; i--) o.write((int) (v >>> (8 * i)));
	}

	static void str(ByteArrayOutputStream o, String s) {
		if (s == null) { s32(o, 0); return; }
		byte[] t = s.getBytes(StandardCharsets.UTF_8);
		s32(o, t.length + 1);
		o.write(t, 0, t.length);
		o.write(0);
	}

	static void slot(ByteArrayOutputStream o, Slot s) {
		str(o, s.name);
		o.write(s.kind);
		u16(o, s.index);
	}
}
