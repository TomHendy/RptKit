package rptkit.core.edit;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.text.SimpleDateFormat;
import java.util.Date;
import rptkit.core.Cfb;
import rptkit.core.Crypto;
import rptkit.core.Tslv;
import rptkit.core.Zlib;

/**
 * {@code rptkit-core new <out.rpt>}: a blank report, as {@code rptkit new} makes one (five areas with one section each,
 * no tables), written without the runtime.
 *
 * The streams are those of the runtime's blank report ({@link BlankParts}, decoded), encoded here: Contents,
 * DataSourceManager, ReportParametersStream and AnalysisGridsStream as salted streams (a 0xFFFF header record of 24
 * bytes: u16 encrypted 1, u16 0x0100, u16 1, the IV, u16 1; then zlib under the main key in CFB mode, codec-spec.txt),
 * QESession under its own key after its QENG header, ReportInfo and SummaryInformation as they are. New IVs are drawn;
 * the save date (Contents record 376 "Saved Date") and the summary's time stamps are now. The container is a version 3
 * compound file with the runtime's minor version 0x3B and no entry times, as the runtime writes it.
 */
public final class NewReport {
	private NewReport() {}

	public static int run(String[] args, PrintStream out) {
		if (args.length != 2) {
			System.err.println("usage: rptkit new <out.rpt>");
			return 2;
		}
		Path p = Paths.get(args[1]);
		if (Files.exists(p)) {
			System.err.println("error: " + p + " exists; new never overwrites a file");
			return 2;
		}
		try {
			byte[] b = build();
			// it must read back as a report before anything is written
			rptkit.core.model.Source.read(b).verify();
			Path tmp = p.toAbsolutePath().resolveSibling("." + p.getFileName() + ".tmp");
			Files.write(tmp, b);
			Files.move(tmp, p);
			out.println(p);
			return 0;
		} catch (IOException | RuntimeException e) {
			System.err.println("error: " + e);
			if (System.getenv("RPT_DEBUG") != null) e.printStackTrace();
			return 1;
		}
	}

	public static byte[] build() {
		Cfb c = new Cfb();
		le16(c.header, 24, 0x3B);
		le16(c.header, 26, 3);
		Cfb.Entry root = new Cfb.Entry();
		root.type = Cfb.ROOT;
		root.name = "Root Entry";
		root.index = 0;
		root.start = Cfb.ENDOFCHAIN;
		c.entries.add(root);
		c.linkPaths();
		c.addStream("", "\u0005SummaryInformation", summary());
		c.addStream("", "QESession", qeSession(NewObjects.hex(BlankParts.QESESSION)));
		c.addStream("", "DataSourceManager 2l", salted(true, NewObjects.hex(BlankParts.DSM)));
		c.addStream("", "ReportParametersStream 0l", salted(false, NewObjects.hex(BlankParts.RPS)));
		c.addStream("", "AnalysisGridsStream 3l", salted(false, NewObjects.hex(BlankParts.AGS)));
		c.addStream("", "Contents", salted(false, contents()));
		c.addStream("", "ReportInfo", NewObjects.hex(BlankParts.REPORT_INFO));
		return c.toBytes();
	}

	static final Crypto MAIN = new Crypto(Crypto.MAIN), QE = new Crypto(Crypto.QE);

	/** A salted stream: header record (DataSourceManager's with schema word 0x0700, as the runtime writes it), then the payload. */
	static byte[] salted(boolean schema, byte[] plain) {
		byte[] iv = Crypto.randomIv();
		byte[] head = Bytes.cat(NewObjects.hex(schema ? "f400ffff070000000018" : "d400ffff00000018"), NewObjects.hex("000101000001"), iv, NewObjects.hex("0001"));
		return Bytes.cat(head, MAIN.encrypt(iv, Zlib.deflate(plain, 6)));
	}

	/** QESession: "QENG", u32 LE 1, u16 payload offset 0x26, u32 3, u32 the inflated size, 01000100, the IV, the payload. */
	static byte[] qeSession(byte[] plain) {
		byte[] iv = Crypto.randomIv();
		byte[] head = NewObjects.hex("51454e4701000000002600000003000000000100" + "0100");
		Bytes.put32(head, 14, plain.length);
		return Bytes.cat(head, iv, QE.encrypt(iv, Zlib.deflate(plain, 6)));
	}

	/** The blank Contents with the save date and time now (record 322, and record 376 "Saved Date": str key, str value). */
	static byte[] contents() {
		Tslv.Stream s = Tslv.parseAll(NewObjects.hex(BlankParts.CONTENTS));
		String now = new SimpleDateFormat("yyyy.MM.dd HH:mm:ss z").format(new Date());
		java.time.LocalDateTime t = java.time.LocalDateTime.now();
		for (Tslv.Record r : s.records) {
			if (r.tag() == 322) {
				// s32 1, u8 0, s32 the day (the day count of the oracle's saves: proleptic ordinal + 1721424), s32 the second of the day, local time
				byte[] b = r.body();
				if (b.length >= 13) {
					Bytes.put32(b, 5, (int) (t.toLocalDate().toEpochDay() + 719163 + 1721424));
					Bytes.put32(b, 9, t.toLocalTime().toSecondOfDay());
					r.setBody(b);
				}
				continue;
			}
			if (r.tag() != 376) continue;
			byte[] b = r.body();
			if (!"Saved Date".equals(Bytes.str(b, 0))) continue;
			int at = Bytes.strSize(b, 0);
			r.setBody(Bytes.setStr(b, at, now));
		}
		return s.toBytes();
	}

	/** The summary property set with its created, saved and printed times now (FILETIME, properties 11, 12, 13). */
	static byte[] summary() {
		byte[] b = NewObjects.hex(BlankParts.SUMMARY);
		long ft = (System.currentTimeMillis() + 11644473600000L) * 10000L;
		int section = le32(b, 44);
		int n = le32(b, section + 4);
		for (int i = 0; i < n; i++) {
			int id = le32(b, section + 8 + 8 * i), off = le32(b, section + 12 + 8 * i);
			if (id < 11 || id > 13) continue;
			int at = section + off;
			if (le32(b, at) != 64) continue; // VT_FILETIME
			for (int k = 0; k < 8; k++) b[at + 4 + k] = (byte) (ft >>> (8 * k));
		}
		return b;
	}

	static int le32(byte[] b, int o) { return (b[o] & 0xff) | (b[o + 1] & 0xff) << 8 | (b[o + 2] & 0xff) << 16 | (b[o + 3] & 0xff) << 24; }

	static void le16(byte[] b, int o, int v) { b[o] = (byte) v; b[o + 1] = (byte) (v >>> 8); }
}
