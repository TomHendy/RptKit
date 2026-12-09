package rptkit.core;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;

/**
 * An OLE compound file (MS-CFB, versions 3 and 4) read into memory and written back.
 *
 * Reading keeps every directory entry in its original slot with all of its fields: name, type, colour, the
 * left/right/child links, CLSID, state bits and both timestamps. Writing lays the sectors out afresh (FAT,
 * DIFAT, directory, mini FAT, mini stream, then the large streams) and keeps the directory as it was, so the
 * stream order, names, CLSIDs and timestamps survive. A changed stream only needs its {@link Entry#data}
 * replaced. Adding or removing entries goes through {@link #addStream} / {@link #remove}, which rebuild the
 * sibling trees.
 */
public final class Cfb {
	public static final int FREESECT = 0xFFFFFFFF, ENDOFCHAIN = 0xFFFFFFFE, FATSECT = 0xFFFFFFFD, DIFSECT = 0xFFFFFFFC;
	public static final int NOSTREAM = 0xFFFFFFFF;
	public static final int EMPTY = 0, STORAGE = 1, STREAM = 2, ROOT = 5;
	static final byte[] SIGNATURE = {(byte) 0xD0, (byte) 0xCF, 0x11, (byte) 0xE0, (byte) 0xA1, (byte) 0xB1, 0x1A, (byte) 0xE1};

	/** One directory entry. */
	public static final class Entry {
		public int index;
		public String name = "";
		public int type, color = 1, left = NOSTREAM, right = NOSTREAM, child = NOSTREAM;
		public byte[] clsid = new byte[16];
		public int state;
		public byte[] times = new byte[16]; // creation then modification FILETIME, kept as stored
		public int start;
		public long size;
		/** The stream's bytes (streams only). */
		public byte[] data;
		/** The full path, '/'-separated, without the root ("Contents", "Subdocument 1/Contents"). */
		public String path = "";
		public Entry parent;

		public boolean isStream() { return type == STREAM; }
		public boolean isStorage() { return type == STORAGE || type == ROOT; }
	}

	/** The first 512 bytes of the file as read (header fields that are recomputed on write are overwritten). */
	public byte[] header = new byte[512];
	public int sectorShift = 9, miniShift = 6, miniCutoff = 4096;
	public final List<Entry> entries = new ArrayList<>();

	public int majorVersion() { return u16(header, 26); }
	public int minorVersion() { return u16(header, 24); }

	// ---------------------------------------------------------------------------------------------- reading

	public static Cfb read(Path p) throws IOException { return read(Files.readAllBytes(p)); }

	public static Cfb read(byte[] f) throws IOException {
		if (f.length < 512 || !Arrays.equals(Arrays.copyOf(f, 8), SIGNATURE)) throw new IOException("not an OLE compound file");
		Cfb c = new Cfb();
		System.arraycopy(f, 0, c.header, 0, 512);
		c.sectorShift = u16(f, 30);
		c.miniShift = u16(f, 32);
		if (c.sectorShift != 9 && c.sectorShift != 12) throw new IOException("unsupported sector size 2^" + c.sectorShift);
		int ss = 1 << c.sectorShift;
		int nFat = i32(f, 44), dirStart = i32(f, 48), miniFatStart = i32(f, 60), difStart = i32(f, 68), nDif = i32(f, 72);
		c.miniCutoff = i32(f, 56);
		int nSect = (int) Math.max(0, (f.length - (long) ss + ss - 1) / ss);
		// FAT sector list from the header DIFAT and the DIFAT chain
		List<Integer> fatSects = new ArrayList<>();
		for (int i = 0; i < 109 && fatSects.size() < nFat; i++) fatSects.add(i32(f, 76 + 4 * i));
		int d = difStart;
		for (int k = 0; k < nDif && d >= 0 && d < nSect && fatSects.size() < nFat; k++) {
			int off = ss + d * ss;
			for (int i = 0; i < ss / 4 - 1 && fatSects.size() < nFat; i++) fatSects.add(i32(f, off + 4 * i));
			d = i32(f, off + ss - 4);
		}
		int[] fat = new int[fatSects.size() * (ss / 4)];
		for (int k = 0; k < fatSects.size(); k++) {
			int off = ss + fatSects.get(k) * ss;
			for (int i = 0; i < ss / 4; i++) fat[k * (ss / 4) + i] = off + 4 * i + 4 <= f.length ? i32(f, off + 4 * i) : FREESECT;
		}
		byte[] dir = chain(f, fat, dirStart, -1, ss);
		for (int i = 0; i + 128 <= dir.length; i += 128) {
			Entry e = new Entry();
			e.index = i / 128;
			int nameLen = u16(dir, i + 64);
			int chars = Math.max(0, Math.min(32, nameLen / 2) - 1);
			e.name = new String(dir, i, chars * 2, StandardCharsets.UTF_16LE);
			e.type = dir[i + 66] & 0xff;
			e.color = dir[i + 67] & 0xff;
			e.left = i32(dir, i + 68);
			e.right = i32(dir, i + 72);
			e.child = i32(dir, i + 76);
			e.clsid = Arrays.copyOfRange(dir, i + 80, i + 96);
			e.state = i32(dir, i + 96);
			e.times = Arrays.copyOfRange(dir, i + 100, i + 116);
			e.start = i32(dir, i + 116);
			e.size = c.majorVersion() == 3 ? (i32(dir, i + 120) & 0xFFFFFFFFL) : ByteBuffer.wrap(dir, i + 120, 8).order(ByteOrder.LITTLE_ENDIAN).getLong();
			c.entries.add(e);
		}
		if (c.entries.isEmpty() || c.entries.get(0).type != ROOT) throw new IOException("no root entry");
		Entry root = c.entries.get(0);
		byte[] mini = root.start == ENDOFCHAIN ? new byte[0] : chain(f, fat, root.start, root.size, ss);
		byte[] miniFatBytes = chain(f, fat, miniFatStart, -1, ss);
		int[] miniFat = new int[miniFatBytes.length / 4];
		for (int i = 0; i < miniFat.length; i++) miniFat[i] = i32(miniFatBytes, 4 * i);
		for (Entry e : c.entries) {
			if (e.type != STREAM) continue;
			if (e.size < c.miniCutoff) e.data = chain(mini, miniFat, e.start, e.size, 1 << c.miniShift, 0);
			else e.data = chain(f, fat, e.start, e.size, ss);
		}
		c.linkPaths();
		return c;
	}

	private static byte[] chain(byte[] f, int[] fat, int start, long size, int ss) throws IOException {
		return chain(f, fat, start, size, ss, ss);
	}

	/** Follows a sector chain; base is the file offset of sector 0. size < 0 means the whole chain. */
	private static byte[] chain(byte[] f, int[] fat, int start, long size, int ss, int base) throws IOException {
		if (size == 0) return new byte[0];
		java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
		int s = start, guard = 0;
		while (s >= 0 && s != ENDOFCHAIN && (size < 0 || out.size() < size)) {
			long off = base + (long) s * ss;
			if (off + ss > f.length) {
				if (off < f.length) out.write(f, (int) off, (int) (f.length - off));
				break;
			}
			out.write(f, (int) off, ss);
			if (s >= fat.length) throw new IOException("sector " + s + " is outside the FAT");
			s = fat[s];
			if (++guard > fat.length + 1) throw new IOException("sector chain loops");
		}
		byte[] b = out.toByteArray();
		if (size >= 0 && b.length < size) throw new IOException("stream chain ends early (" + b.length + " of " + size + ")");
		return size >= 0 ? Arrays.copyOf(b, (int) size) : b;
	}

	/** Sets parent and path from the tree links. */
	public void linkPaths() {
		for (Entry e : entries) { e.parent = null; e.path = ""; }
		Entry root = entries.get(0);
		walk(root, "");
	}

	private void walk(Entry storage, String prefix) {
		for (Entry e : children(storage)) {
			e.parent = storage;
			e.path = prefix + e.name;
			if (e.type == STORAGE) walk(e, e.path + "/");
		}
	}

	/** A storage's children, in the tree's in-order (which is the CFB name order). */
	public List<Entry> children(Entry storage) {
		List<Entry> out = new ArrayList<>();
		inorder(storage.child, out, 0);
		return out;
	}

	private void inorder(int id, List<Entry> out, int depth) {
		if (id == NOSTREAM || id < 0 || id >= entries.size() || depth > entries.size()) return;
		Entry e = entries.get(id);
		inorder(e.left, out, depth + 1);
		out.add(e);
		inorder(e.right, out, depth + 1);
	}

	/** Every stream, in directory-slot order. */
	public List<Entry> streams() {
		List<Entry> out = new ArrayList<>();
		for (Entry e : entries) if (e.type == STREAM && !e.path.isEmpty()) out.add(e);
		return out;
	}

	/** The stream or storage at a path; names compare as CFB compares them (case-insensitively) when none matches exactly. */
	public Entry find(String path) {
		for (Entry e : entries) if ((e.type == STREAM || e.type == STORAGE) && e.path.equals(path)) return e;
		for (Entry e : entries) if ((e.type == STREAM || e.type == STORAGE) && e.path.length() == path.length() && e.path.equalsIgnoreCase(path)) return e;
		return null;
	}

	/** Why a name cannot be a CFB entry name, or null: it must have 1 to 31 UTF-16 units and none of / \ : ! (MS-CFB 2.6.1). */
	public static String badName(String name) {
		if (name.isEmpty()) return "is empty";
		if (name.length() > 31) return "is longer than 31 characters";
		for (char ch : name.toCharArray()) if (ch == '/' || ch == '\\' || ch == ':' || ch == '!') return "contains '" + ch + "'";
		return null;
	}

	// ---------------------------------------------------------------------------------------------- editing

	/** Adds a stream (or replaces the data of an existing one) under an existing storage path ("" = root). */
	public Entry addStream(String storagePath, String name, byte[] data) {
		Entry parent = storagePath.isEmpty() ? entries.get(0) : find(storagePath);
		if (parent == null || !parent.isStorage()) throw new IllegalArgumentException("no storage " + storagePath);
		String bad = badName(name);
		if (bad != null) throw new IllegalArgumentException("name '" + name + "' " + bad);
		for (Entry e : children(parent)) {
			if (compareNames(e.name, name) != 0) continue; // CFB names are equal when they differ only in case
			if (!e.isStream()) throw new IllegalArgumentException(e.path + " is a storage");
			e.data = data;
			e.size = data.length;
			return e;
		}
		Entry e = new Entry();
		e.type = STREAM;
		e.name = name;
		e.data = data;
		e.size = data.length;
		e.start = ENDOFCHAIN;
		Entry slot = null;
		for (Entry x : entries) if (x.type == EMPTY) { slot = x; break; }
		if (slot != null) { e.index = slot.index; entries.set(slot.index, e); }
		else { e.index = entries.size(); entries.add(e); }
		List<Entry> kids = children(parent);
		kids.add(e);
		rebuild(parent, kids);
		linkPaths();
		return e;
	}

	/** Adds an empty storage under an existing storage path ("" = root), or returns the one of that name. */
	public Entry addStorage(String storagePath, String name) {
		Entry parent = storagePath.isEmpty() ? entries.get(0) : find(storagePath);
		if (parent == null || !parent.isStorage()) throw new IllegalArgumentException("no storage " + storagePath);
		String bad = badName(name);
		if (bad != null) throw new IllegalArgumentException("name '" + name + "' " + bad);
		for (Entry e : children(parent)) {
			if (compareNames(e.name, name) != 0) continue;
			if (!e.isStorage()) throw new IllegalArgumentException(e.path + " is a stream");
			return e;
		}
		Entry e = new Entry();
		e.type = STORAGE;
		e.name = name;
		e.data = new byte[0];
		e.start = 0;
		Entry slot = null;
		for (Entry x : entries) if (x.type == EMPTY) { slot = x; break; }
		if (slot != null) { e.index = slot.index; entries.set(slot.index, e); }
		else { e.index = entries.size(); entries.add(e); }
		List<Entry> kids = children(parent);
		kids.add(e);
		rebuild(parent, kids);
		linkPaths();
		return e;
	}

	/** Removes a stream or a storage with everything in it. */
	public void remove(String path) {
		Entry e = find(path);
		if (e == null) throw new IllegalArgumentException("no entry " + path);
		Entry parent = e.parent;
		List<Entry> kids = children(parent);
		kids.remove(e);
		clear(e);
		rebuild(parent, kids);
		linkPaths();
	}

	private void clear(Entry e) {
		if (e.type == STORAGE) for (Entry k : children(e)) clear(k);
		Entry empty = new Entry();
		empty.index = e.index;
		empty.type = EMPTY;
		empty.color = 0;
		empty.start = 0;
		entries.set(e.index, empty);
	}

	/** CFB sibling order: shorter names first, then by upper-cased UTF-16 code units. */
	public static int compareNames(String a, String b) {
		if (a.length() != b.length()) return a.length() - b.length();
		return a.toUpperCase(java.util.Locale.ROOT).compareTo(b.toUpperCase(java.util.Locale.ROOT));
	}

	/** Rebuilds a storage's sibling tree as a balanced binary tree, all black. */
	public void rebuild(Entry storage, List<Entry> kids) {
		kids = new ArrayList<>(kids);
		kids.sort(Comparator.comparing((Entry x) -> x.name, Cfb::compareNames));
		storage.child = build(kids, 0, kids.size());
	}

	private int build(List<Entry> k, int lo, int hi) {
		if (lo >= hi) return NOSTREAM;
		int mid = (lo + hi) >>> 1;
		Entry e = k.get(mid);
		e.color = 1;
		e.left = build(k, lo, mid);
		e.right = build(k, mid + 1, hi);
		return e.index;
	}

	/** Switches the file to 512-byte sectors (version 3) or 4096-byte sectors (version 4). */
	public void setSectorSize(int bytes) {
		if (bytes != 512 && bytes != 4096) throw new IllegalArgumentException("sector size is 512 or 4096");
		sectorShift = bytes == 512 ? 9 : 12;
		put16(header, 26, bytes == 512 ? 3 : 4);
	}

	// ---------------------------------------------------------------------------------------------- writing

	public void write(Path p) throws IOException { Files.write(p, toBytes()); }

	public byte[] toBytes() {
		int ss = 1 << sectorShift, ms = 1 << miniShift, per = ss / 4;
		boolean v4 = sectorShift == 12;
		// mini stream and big streams
		java.io.ByteArrayOutputStream mini = new java.io.ByteArrayOutputStream();
		List<Integer> miniFat = new ArrayList<>();
		List<Entry> big = new ArrayList<>();
		for (Entry e : entries) {
			if (e.type != STREAM) continue;
			byte[] d = e.data == null ? new byte[0] : e.data;
			e.size = d.length;
			if (d.length == 0) { e.start = ENDOFCHAIN; continue; }
			if (d.length < miniCutoff) {
				int first = mini.size() / ms, n = (d.length + ms - 1) / ms;
				for (int i = 0; i < n; i++) miniFat.add(i == n - 1 ? ENDOFCHAIN : first + i + 1);
				mini.write(d, 0, d.length);
				int pad = n * ms - d.length;
				mini.write(new byte[pad], 0, pad);
				e.start = first;
			} else big.add(e);
		}
		byte[] miniBytes = mini.toByteArray();
		int miniSects = (miniBytes.length + ss - 1) / ss;
		int miniFatSects = (miniFat.size() * 4 + ss - 1) / ss;
		int dirSects = (entries.size() * 128 + ss - 1) / ss;
		int bigSects = 0;
		for (Entry e : big) bigSects += (int) ((e.size + ss - 1) / ss);
		int content = miniSects + miniFatSects + dirSects + bigSects;
		int nFat = 0, nDif = 0;
		while (true) {
			int total = content + nFat + nDif;
			int needFat = (total + per - 1) / per;
			int needDif = needFat <= 109 ? 0 : (needFat - 109 + per - 2) / (per - 1);
			if (needFat == nFat && needDif == nDif) break;
			nFat = needFat;
			nDif = needDif;
		}
		int total = content + nFat + nDif;
		int[] fat = new int[nFat * per];
		Arrays.fill(fat, FREESECT);
		int next = 0;
		int fatStart = next; for (int i = 0; i < nFat; i++) fat[next++] = FATSECT;
		int difStart = nDif > 0 ? next : ENDOFCHAIN; for (int i = 0; i < nDif; i++) fat[next++] = DIFSECT;
		int dirStart = next; next = chainFat(fat, next, dirSects);
		int miniFatStart = miniFatSects > 0 ? next : ENDOFCHAIN; next = chainFat(fat, next, miniFatSects);
		int miniStart = miniSects > 0 ? next : ENDOFCHAIN; next = chainFat(fat, next, miniSects);
		for (Entry e : big) {
			int n = (int) ((e.size + ss - 1) / ss);
			e.start = next;
			next = chainFat(fat, next, n);
		}
		if (next != total) throw new IllegalStateException("sector count mismatch");
		Entry root = entries.get(0);
		root.start = miniStart;
		root.size = miniSects > 0 ? (long) (miniBytes.length) : 0;

		byte[] out = new byte[ss + total * ss];
		// header
		byte[] h = Arrays.copyOf(header, 512);
		System.arraycopy(SIGNATURE, 0, h, 0, 8);
		put16(h, 28, 0xFFFE);
		put16(h, 30, sectorShift);
		put16(h, 32, miniShift);
		put32(h, 40, v4 ? dirSects : 0);
		put32(h, 44, nFat);
		put32(h, 48, dirStart);
		put32(h, 56, miniCutoff);
		put32(h, 60, miniFatStart);
		put32(h, 64, miniFatSects);
		put32(h, 68, difStart);
		put32(h, 72, nDif);
		for (int i = 0; i < 109; i++) put32(h, 76 + 4 * i, i < nFat ? fatStart + i : FREESECT);
		System.arraycopy(h, 0, out, 0, 512);
		// FAT
		for (int i = 0; i < fat.length; i++) put32(out, ss + fatStart * ss + 4 * i, fat[i]);
		// DIFAT
		for (int k = 0; k < nDif; k++) {
			int off = ss + (difStart + k) * ss;
			for (int i = 0; i < per - 1; i++) {
				int idx = 109 + k * (per - 1) + i;
				put32(out, off + 4 * i, idx < nFat ? fatStart + idx : FREESECT);
			}
			put32(out, off + ss - 4, k == nDif - 1 ? ENDOFCHAIN : difStart + k + 1);
		}
		// directory
		int doff = ss + dirStart * ss;
		for (int i = 0; i < dirSects * ss / 128; i++) {
			int o = doff + 128 * i;
			if (i >= entries.size()) {
				put32(out, o + 68, NOSTREAM); put32(out, o + 72, NOSTREAM); put32(out, o + 76, NOSTREAM);
				continue;
			}
			Entry e = entries.get(i);
			if (e.type == EMPTY && e.name.isEmpty()) {
				put32(out, o + 68, NOSTREAM); put32(out, o + 72, NOSTREAM); put32(out, o + 76, NOSTREAM);
				put32(out, o + 116, e.start);
				continue;
			}
			byte[] nm = e.name.getBytes(StandardCharsets.UTF_16LE);
			System.arraycopy(nm, 0, out, o, Math.min(62, nm.length));
			put16(out, o + 64, e.name.isEmpty() ? 0 : nm.length + 2);
			out[o + 66] = (byte) e.type;
			out[o + 67] = (byte) e.color;
			put32(out, o + 68, e.left);
			put32(out, o + 72, e.right);
			put32(out, o + 76, e.child);
			System.arraycopy(e.clsid, 0, out, o + 80, 16);
			put32(out, o + 96, e.state);
			System.arraycopy(e.times, 0, out, o + 100, 16);
			put32(out, o + 116, e.type == STORAGE ? 0 : e.start);
			if (e.type == STREAM || e.type == ROOT) {
				put32(out, o + 120, (int) e.size);
				if (v4) put32(out, o + 124, (int) (e.size >>> 32));
			}
		}
		// mini FAT
		for (int i = 0; i < miniFat.size(); i++) put32(out, ss + miniFatStart * ss + 4 * i, miniFat.get(i));
		for (int i = miniFat.size(); i < miniFatSects * per; i++) put32(out, ss + miniFatStart * ss + 4 * i, FREESECT);
		// mini stream
		if (miniSects > 0) System.arraycopy(miniBytes, 0, out, ss + miniStart * ss, miniBytes.length);
		// big streams
		for (Entry e : big) System.arraycopy(e.data, 0, out, ss + e.start * ss, e.data.length);
		return out;
	}

	private static int chainFat(int[] fat, int start, int n) {
		for (int i = 0; i < n; i++) fat[start + i] = i == n - 1 ? ENDOFCHAIN : start + i + 1;
		return start + n;
	}

	// ---------------------------------------------------------------------------------------------- bytes

	static int u16(byte[] b, int o) { return (b[o] & 0xff) | (b[o + 1] & 0xff) << 8; }
	static int i32(byte[] b, int o) { return (b[o] & 0xff) | (b[o + 1] & 0xff) << 8 | (b[o + 2] & 0xff) << 16 | (b[o + 3] & 0xff) << 24; }
	static void put16(byte[] b, int o, int v) { b[o] = (byte) v; b[o + 1] = (byte) (v >>> 8); }
	static void put32(byte[] b, int o, int v) { b[o] = (byte) v; b[o + 1] = (byte) (v >>> 8); b[o + 2] = (byte) (v >>> 16); b[o + 3] = (byte) (v >>> 24); }
}
