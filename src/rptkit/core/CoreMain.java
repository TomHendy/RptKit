package rptkit.core;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.List;

/**
 * rptkit-core: the runtime-free commands. Only the JDK is needed: no SAP runtime, no network.
 *
 * The report model (ModelCommands; inspect prints what RptKit's inspect prints):
 *   inspect     <rpt> [target [depth]]         the outline, or one target, as JSON
 *   inspect-all <rpt> [depth]                  the outline and every target (layout, formulas, parameters, logic, tables)
 *   streams     <rpt>                          each stream, its stored and decoded size
 *   records     <rpt> [stream [out.bin]]       a stream's record tree (Contents by default), or its plaintext to a file
 *   check       <rpt>...                       decode, frame and read each file and check its formulas; one line each
 *   saveddata   <rpt> [--values]               the saved data: batches of records and formula values, memo values, totals
 *
 * Formulas (rptkit.core.formula):
 *   checkformula  <text|@file|-> [symbols.json] [--basic] [--context ...]   one formula's syntax, names and types
 *   checkformula  --batch <cases.jsonl|->
 *   checkformulas <rpt>... [--all]             every formula of a report, checked against the report's own fields
 *
 * Editing (rptkit.core.edit):
 *   edit      <rpt> <edits.json|-> <out.rpt>   RptKit's edit, made on the records (see API.md)
 *
 * The codec (the file itself):
 *   info      <rpt>...                      container and per-stream summary (JSON; one line per file when several)
 *   dump      <rpt> [stream]                record trees as JSON, bodies in hex (unmasked)
 *   decrypt   <rpt> <outdir>                every stream's plaintext (or stored bytes) to files, plus index.txt
 *   roundtrip <in.rpt> <out.rpt> [options]  decode every stream to records and encode it back
 *       --fresh-iv       new random IVs for the salted streams and QESession (CHART follows Contents)
 *       --level N        deflate at level N (0-9) instead of the level that reproduces the stored bytes
 *       --keep-zlib      reuse the stored compressed bytes when the plaintext is unchanged
 *       --rebuild-tree   rebuild every storage's directory tree (exercises the writer's tree code)
 *       --sector N       write with N-byte sectors (512 = version 3, 4096 = version 4)
 *       --only PATH      apply --level (and --keep-zlib) to this stream only; repeatable
 *     It then reads out.rpt back and checks every stream against the input: decoded streams by plaintext,
 *     the rest byte for byte. Exit 0 when all match, 1 otherwise.
 *
 *   get       <rpt> <stream> <file>          a stream's stored bytes to a file
 *   put       <in.rpt> <stream> <file> <out.rpt>   replace (or add) a stream's stored bytes
 *
 * Exit codes: 0 done, 1 failed, 2 bad arguments, 3 done with warnings (roundtrip --sector 4096).
 */
public final class CoreMain {
	public static void main(String[] args) {
		PrintStream out = new PrintStream(System.out, true, StandardCharsets.UTF_8);
		if (args.length == 0) { usage(); System.exit(2); }
		if (ModelCommands.COMMANDS.contains(args[0])) System.exit(ModelCommands.run(args, out));
		if (args[0].equals("checkformula")) System.exit(rptkit.core.formula.CheckFormulaCommand.run(Arrays.copyOfRange(args, 1, args.length), System.out, System.err));
		if (args[0].equals("edit")) System.exit(rptkit.core.edit.EditCommand.run(args, out));
		if (args[0].equals("new")) System.exit(rptkit.core.edit.NewReport.run(args, out));
		if (args[0].equals("qecheck")) System.exit(rptkit.core.edit.QeCheck.run(args, out));
		if (args[0].equals("checkformulas")) System.exit(FormulaReport.run(Arrays.copyOfRange(args, 1, args.length), out));
		if (args[0].equals("saveddata")) System.exit(SavedDataCommand.run(args, out));
		try {
			int rc;
			switch (args[0]) {
				case "info":
					need(args, 2);
					rc = 0;
					for (int i = 1; i < args.length; i++) {
						try {
							rc = Math.max(rc, info(Paths.get(args[i]), out, args.length > 2));
						} catch (IOException | RuntimeException e) {
							System.err.println("error: " + args[i] + ": " + e.getMessage());
							rc = 1;
						}
					}
					break;
				case "dump": need(args, 2); rc = dump(Paths.get(args[1]), args.length > 2 ? args[2] : null, out); break;
				case "decrypt": need(args, 3); rc = decrypt(Paths.get(args[1]), Paths.get(args[2]), out); break;
				case "roundtrip": need(args, 3); rc = roundtrip(args, out); break;
				case "put": need(args, 5); rc = put(args); break;
				case "get": need(args, 4); rc = get(args); break;
				case "help": case "-h": case "--help": usage(); rc = 0; break;
				default: System.err.println("unknown command: " + args[0]); usage(); rc = 2;
			}
			System.exit(rc);
		} catch (BadArgs e) {
			System.err.println(e.getMessage());
			usage();
			System.exit(2);
		} catch (Exception e) {
			System.err.println("error: " + e);
			if (System.getenv("RPT_DEBUG") != null) e.printStackTrace();
			System.exit(1);
		} catch (OutOfMemoryError e) {
			System.err.println("error: out of memory; give Java more with JAVA_TOOL_OPTIONS=-Xmx<size> (dump of a large stream: name the stream)");
			System.exit(1);
		}
	}

	static final class BadArgs extends Exception { BadArgs(String m) { super(m); } }

	static void need(String[] a, int n) throws BadArgs { if (a.length < n) throw new BadArgs("missing arguments for " + a[0]); }

	static int number(String opt, String v) throws BadArgs {
		try { return Integer.parseInt(v); } catch (NumberFormatException e) { throw new BadArgs(opt + " needs a number, not '" + v + "'"); }
	}

	static void usage() {
		System.err.println("usage: rptkit inspect <rpt> [<target> [<depth>]]\n"
				+ "       rptkit inspect-all <rpt> [<depth>]\n"
				+ "       rptkit streams <rpt>\n"
				+ "       rptkit records <rpt> [<stream> [<out.bin>]]\n"
				+ "       rptkit check <rpt>...\n"
				+ "       rptkit saveddata <rpt> [--values]\n"
				+ "       rptkit checkformula <text | @file | -> [symbols.json] [--basic] [--context formula|condition|selection|customfunction]\n"
				+ "       rptkit checkformula --batch <cases.jsonl | ->\n"
				+ "       rptkit checkformulas <rpt>... [--all]\n"
				+ "       rptkit edit <rpt> <edits.json|-> <out.rpt>\n"
				+ "       rptkit new <out.rpt>\n"
				+ "       rptkit info <rpt>...\n"
				+ "       rptkit dump <rpt> [stream]\n"
				+ "       rptkit decrypt <rpt> <outdir>\n"
				+ "       rptkit get <rpt> <stream> <file>\n"
				+ "       rptkit put <in.rpt> <stream> <file> <out.rpt>\n"
				+ "       rptkit roundtrip <in.rpt> <out.rpt> [--fresh-iv] [--level N] [--keep-zlib] [--rebuild-tree] [--sector 512|4096] [--only <stream>]");
	}

	// ------------------------------------------------------------------------------------------------ info

	static int info(Path f, PrintStream out, boolean oneLine) throws IOException {
		Report r = Report.read(f);
		Json j = new Json(!oneLine).obj();
		j.put("file", f.toString());
		container(r.cfb, j);
		j.arr("streams");
		for (Report.Part p : r.parts) partSummary(p, j);
		j.endArr().endObj();
		out.println(j);
		return 0;
	}

	static void container(Cfb c, Json j) {
		j.obj("container")
				.put("majorVersion", c.majorVersion()).put("minorVersion", c.minorVersion())
				.put("sectorSize", 1 << c.sectorShift).put("miniSectorSize", 1 << c.miniShift).put("miniCutoff", c.miniCutoff)
				.put("clsid", Crypto.hex(c.header, 8, 16));
		j.arr("entries");
		for (Cfb.Entry e : c.entries) {
			if (e.type == Cfb.EMPTY) continue;
			j.obj().put("slot", e.index).put("path", e.type == Cfb.ROOT ? "" : e.path).put("type", e.type == Cfb.ROOT ? "root" : e.type == Cfb.STORAGE ? "storage" : "stream");
			if (e.type == Cfb.STREAM) j.put("size", e.size);
			if (!allZero(e.clsid)) j.put("clsid", Crypto.hex(e.clsid));
			if (!allZero(e.times)) j.put("times", Crypto.hex(e.times));
			j.endObj();
		}
		j.endArr().endObj();
	}

	static boolean allZero(byte[] b) { for (byte x : b) if (x != 0) return false; return true; }

	static void partSummary(Report.Part p, Json j) {
		j.obj().put("path", p.path()).put("kind", p.kind).put("size", p.raw.length);
		if (p.header != null) {
			byte[] b = p.headerBody();
			j.obj("header").put("flag", String.format("%02x", p.header.flag)).put("masked", p.header.masked())
					.put("schema", p.header.schema < 0 ? null : String.format("%04x", p.header.schema))
					.put("isEncrypted", (b[0] & 0xff) << 8 | (b[1] & 0xff)).put("version", String.format("%04x", (b[2] & 0xff) << 8 | (b[3] & 0xff)))
					.put("useFixedKey", (b[4] & 0xff) << 8 | (b[5] & 0xff)).put("last", Crypto.hex(b, 22, 2)).endObj();
		}
		if (p.qeHead != null) j.put("qengHeader", Crypto.hex(p.qeHead));
		if (!p.segments.isEmpty()) {
			j.arr("segments");
			for (Report.Segment s : p.segments) {
				j.obj();
				if (s.iv != null) j.put("iv", Crypto.hex(s.iv));
				j.put("zlib", s.zlib == null ? 0 : s.zlib.length).put("plain", s.plain.length);
				if (s.zlib != null && s.zlib.length > 1) j.put("flg", String.format("%02x", s.zlib[1] & 0xff));
				if (s.after.length > 0) j.put("after", s.after.length);
				if (s.records != null) j.put("records", s.records.records.size());
				j.endObj();
			}
			j.endArr();
		}
		if (p.rawTail.length > 0) j.put("storedTail", p.rawTail.length);
		if (p.note != null) j.put("note", p.note);
		j.endObj();
	}

	// ------------------------------------------------------------------------------------------------ dump

	static int dump(Path f, String stream, PrintStream out) throws IOException {
		Report r = Report.read(f);
		Json j = new Json(true).obj();
		if (stream == null) container(r.cfb, j);
		j.arr("streams");
		boolean found = false;
		for (Report.Part p : r.parts) {
			if (stream != null && !p.path().equals(stream)) continue;
			found = true;
			j.obj().put("path", p.path()).put("kind", p.kind).put("size", p.raw.length);
			if (p.note != null) j.put("note", p.note);
			if (p.header != null) { j.obj("header"); record(p.header, j, false); j.endObj(); }
			if (p.qeHead != null) j.put("qengHeader", Crypto.hex(p.qeHead));
			if (p.segments.isEmpty()) j.put("stored", Crypto.hex(p.raw));
			int k = 0;
			for (Report.Segment s : p.segments) {
				j.obj("segment" + (p.segments.size() > 1 ? String.valueOf(k) : ""));
				k++;
				if (s.iv != null) j.put("iv", Crypto.hex(s.iv));
				j.put("plainSize", s.plain.length);
				if (s.after.length > 0) j.put("after", Crypto.hex(s.after));
				if (s.records != null) {
					j.arr("records");
					for (Tslv.Node n : s.records.tree(p.base())) node(n, j);
					j.endArr();
				} else j.put("plain", Crypto.hex(s.plain));
				j.endObj();
			}
			if (p.rawTail.length > 0) j.put("storedTail", Crypto.hex(p.rawTail));
			j.endObj();
		}
		j.endArr().endObj();
		if (stream != null && !found) { System.err.println("no stream " + stream); return 1; }
		out.println(j);
		return 0;
	}

	static void node(Tslv.Node n, Json j) {
		j.obj();
		record(n.open, j, true);
		if (n.children != null) {
			j.arr("children");
			for (Tslv.Node c : n.children) node(c, j);
			j.endArr();
			j.obj("close");
			record(n.close, j, false);
			j.endObj();
		}
		j.endObj();
	}

	static void record(Tslv.Record r, Json j, boolean embed) {
		j.put("tag", r.tag()).put("flag", String.format("%02x", r.flag));
		if ((r.flag & 4) != 0 || ((r.flag & 3) << 8 | r.b1) != r.tag()) j.put("b1", String.format("%02x", r.b1));
		if (r.schema >= 0) j.put("schema", String.format("%04x", r.schema));
		j.put("len", r.length());
		if (r.length() == 0) return;
		byte[] body = r.body();
		List<Tslv.Record> emb = embed ? Tslv.embedded(body) : null;
		if (emb != null) {
			j.arr("records");
			for (Tslv.Record e : emb) { j.obj(); record(e, j, true); j.endObj(); }
			j.endArr();
		} else j.put("body", Crypto.hex(body));
	}

	// ------------------------------------------------------------------------------------------------ decrypt

	static int decrypt(Path f, Path dir, PrintStream out) throws IOException {
		Report r = Report.read(f);
		Files.createDirectories(dir);
		StringBuilder idx = new StringBuilder("# path\tkind\tfile\tsize\tnote\n");
		for (Report.Part p : r.parts) {
			String base = Report.safeName(p.path());
			if (p.segments.isEmpty()) {
				Files.write(dir.resolve(base + ".stored"), p.raw);
				idx.append(p.path()).append('\t').append(p.kind).append('\t').append(base).append(".stored\t").append(p.raw.length).append('\t').append(p.note == null ? "" : p.note).append('\n');
				continue;
			}
			for (int k = 0; k < p.segments.size(); k++) {
				Report.Segment s = p.segments.get(k);
				String name = base + (p.segments.size() > 1 ? "." + k : "") + ".plain";
				Files.write(dir.resolve(name), s.plain);
				idx.append(p.path()).append('\t').append(p.kind).append('\t').append(name).append('\t').append(s.plain.length).append('\t')
						.append(s.iv == null ? "" : "iv=" + Crypto.hex(s.iv)).append(s.records != null ? " tslv=" + s.records.records.size() : "").append('\n');
			}
			if (p.rawTail.length > 0) {
				Files.write(dir.resolve(base + ".tail.stored"), p.rawTail);
				idx.append(p.path()).append('\t').append(p.kind).append('\t').append(base).append(".tail.stored\t").append(p.rawTail.length).append("\tstored bytes after the last segment\n");
			}
		}
		Files.write(dir.resolve("index.txt"), idx.toString().getBytes(StandardCharsets.UTF_8));
		out.println(idx.toString().trim());
		return 0;
	}

	// ------------------------------------------------------------------------------------------------ get / put

	/** get <rpt> <stream> <file>: writes a stream's stored bytes to a file. */
	static int get(String[] a) throws IOException {
		Cfb c = Cfb.read(Paths.get(a[1]));
		Cfb.Entry e = c.find(a[2]);
		if (e == null || !e.isStream()) { System.err.println("no stream " + a[2]); return 1; }
		Files.write(Paths.get(a[3]), e.data);
		return 0;
	}

	/** put <in.rpt> <stream> <file> <out.rpt>: replaces (or adds) a stream's stored bytes, keeping everything else. */
	static int put(String[] a) throws IOException, BadArgs {
		Cfb c = Cfb.read(Paths.get(a[1]));
		byte[] data = Files.readAllBytes(Paths.get(a[3]));
		Cfb.Entry e = c.find(a[2]);
		if (e != null && !e.isStream()) throw new BadArgs(a[2] + " is a storage, not a stream");
		if (e != null) e.data = data;
		else {
			int k = a[2].lastIndexOf('/');
			String storage = k < 0 ? "" : a[2].substring(0, k), name = a[2].substring(k + 1);
			String bad = Cfb.badName(name);
			if (bad != null) throw new BadArgs("stream name '" + name + "': " + bad);
			Cfb.Entry parent = storage.isEmpty() ? c.entries.get(0) : c.find(storage);
			if (parent == null || !parent.isStorage()) throw new BadArgs("no storage " + storage);
			c.addStream(storage, name, data);
		}
		Files.write(Paths.get(a[4]), c.toBytes());
		return 0;
	}

	// ------------------------------------------------------------------------------------------------ roundtrip

	static int roundtrip(String[] a, PrintStream out) throws Exception {
		Path in = Paths.get(a[1]), dst = Paths.get(a[2]);
		Report.Options o = new Report.Options();
		boolean rebuild = false;
		int sector = 0;
		for (int i = 3; i < a.length; i++) {
			switch (a[i]) {
				case "--fresh-iv": o.freshIv = true; break;
				case "--keep-zlib": o.level = -3; break;
				case "--rebuild-tree": rebuild = true; break;
				case "--sector":
					if (i + 1 >= a.length) throw new BadArgs("--sector needs 512 or 4096");
					sector = number("--sector", a[++i]);
					if (sector != 512 && sector != 4096) throw new BadArgs("--sector is 512 or 4096");
					break;
				case "--only":
					if (i + 1 >= a.length) throw new BadArgs("--only needs a stream path");
					if (o.only == null) o.only = new java.util.HashSet<>();
					o.only.add(a[++i]);
					break;
				case "--level":
					if (i + 1 >= a.length) throw new BadArgs("--level needs a number");
					o.level = number("--level", a[++i]);
					if (o.level < 0 || o.level > 9) throw new BadArgs("--level is 0..9");
					break;
				default: throw new BadArgs("unknown option " + a[i]);
			}
		}
		byte[] orig = Files.readAllBytes(in);
		Report r = new Report(Cfb.read(orig));
		if (o.only != null) for (String path : o.only) if (r.part(path) == null) throw new BadArgs("--only: no stream " + path + " in " + in);
		Report ref = new Report(Cfb.read(orig));
		Report.Stats st = r.encode(o);
		if (rebuild) for (Cfb.Entry e : r.cfb.entries) if (e.isStorage()) r.cfb.rebuild(e, r.cfb.children(e));
		if (sector != 0) r.cfb.setSectorSize(sector);
		byte[] bytes = r.cfb.toBytes();
		Files.write(dst, bytes);
		// read back and compare
		Report back = new Report(Cfb.read(bytes));
		int same = 0, diff = 0;
		StringBuilder why = new StringBuilder();
		for (Report.Part p0 : ref.parts) {
			Report.Part p = r.part(p0.path()); // the encoded report: its records hold any intended fix-ups
			Report.Part q = back.part(p0.path());
			boolean ok;
			if (q == null) ok = false;
			else if (p0.segments.isEmpty()) ok = Arrays.equals(p0.raw, q.raw);
			else {
				ok = p0.kind.equals(q.kind) && p0.segments.size() == q.segments.size() && Arrays.equals(p0.rawTail, q.rawTail);
				for (int k = 0; ok && k < p0.segments.size(); k++) {
					Report.Segment x = p.segments.get(k), y = q.segments.get(k);
					byte[] expect = x.records != null ? x.records.toBytes() : x.plain;
					ok = Arrays.equals(expect, y.plain) && Arrays.equals(x.after, y.after);
				}
				if (ok && p0.header != null) {
					// the header record keeps its form: same flag, masking and schema
					ok = p0.header.flag == q.header.flag && p0.header.schema == q.header.schema;
				}
			}
			if (ok) same++; else { diff++; why.append(" ").append(p0.path()); }
		}
		if (back.parts.size() != ref.parts.size()) { diff++; why.append(" stream count ").append(back.parts.size()).append(" vs ").append(ref.parts.size()); }
		boolean identicalFile = Arrays.equals(orig, bytes);
		Json j = new Json(false).obj()
				.put("in", in.toString()).put("out", dst.toString())
				.put("streams", st.streams).put("decoded", st.decoded).put("sealed", st.sealed).put("plain", st.plain)
				.put("plaintextSame", st.plaintextSame).put("plaintextDiff", st.plaintextDiff).put("plaintextEdited", st.plaintextEdited).put("promptIndexFixed", st.promptIndexFixed).put("graphicIndexFixed", st.graphicIndexFixed)
				.put("zlibSame", st.zlibSame).put("zlibReused", st.zlibReused).put("streamBytesSame", st.streamSame)
				.put("readBackSame", same).put("readBackDiff", diff).put("fileIdentical", identicalFile);
		if (diff > 0) j.put("mismatch", why.toString().trim());
		if (!st.problems.isEmpty()) j.put("problems", String.join("; ", st.problems));
		j.endObj();
		out.println(j);
		if (diff != 0 || st.plaintextDiff != 0) return 1;
		if (sector == 4096) {
			System.err.println("warning: written with 4096-byte sectors (compound file version 4); Crystal Reports does not open such files");
			return 3;
		}
		return 0;
	}
}
