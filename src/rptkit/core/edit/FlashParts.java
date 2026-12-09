package rptkit.core.edit;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import rptkit.core.Cfb;
import rptkit.core.Tslv;
import rptkit.core.model.Report;

/**
 * Flash objects ("kind": "flash", "file" a Flash movie, "picture" the image shown where Flash cannot play). Learned from
 * the oracle (probes f1..f19, fs*, fv* in the work directory):
 * - the object group is 386 over 158, 190 placement, 253 object format, 237 border, an empty 388 group, 189 OLE reference
 *   to its picture (as a picture's), 9 picture format (all zero), closed by 387;
 * - 386 own: u16 1, s32 k, str "FlashObject", s32 the movie's size, s32 the size of its stream as stored, u16 and u16 the
 *   object's width and height when it was added (its original size), u16 1, u16 1, s32 1;
 * - the movie is the stream "FlashObject kl" beside the scope's Contents (k one more than the highest there; the runtime
 *   does not number them again), zlib at level 6 under the main key and IV 0, as zlibBLOB streams;
 * - the picture is an "Embedding N" storage made as a new picture's (PictureParts.embed);
 * - a new Flash object is 2880 x 2880 twips (two inches) unless Width and Height are given;
 * - the movie must be whole: "FWS" with its length field equal to the file's size, "CWS" whose zlib body inflates to the
 *   length field less 8, or "ZWS" (LZMA, not checked further), else "a Flash object's "file" must be a whole Flash movie
 *   (.swf)"; the picture is read as a picture's image, but a WMF or EMF picture is refused.
 * Removing one takes its stream and its picture's storage; a copy gets a stream and a picture of its own.
 */
final class FlashParts {
	private FlashParts() {}

	static final String TEMPLATE = ""
			+ "d18200000070d09e0000004000000b4000000b400000000000000000000000064d6f76696500ffffffff1151d16500000000"
			+ "000000010000000000000000000000000100ffffffffffffffff0001000000000000000c466c6173684f626a656374000000"
			+ "001e000000250b400b400001000100000001d0be0000000400000000d0fd000000a1d0fc0000002b00010006000100000000"
			+ "000000010000000001000000000000010000000000000000010006000000000000000000010000ffff000000010000ffff00"
			+ "0000010000ffff000000010000ffff000000010000ffff000000010000ffff000000010000ffff000000010000ffff000000"
			+ "010000ffff000000010000ffff000000010000ffff000000010000ffff000000010000ffff000000010000ffffd0ed000000"
			+ "80d0ec000000220000000000000000000000000000ffffffff00000014010001000000000000000000000000010000ffff00"
			+ "0000010000ffff000000010000ffff000000010000ffff000000010000ffff000000010000ffff000000010000ffff000000"
			+ "010000ffff000000010000ffff000000010000ffff000000010000ffffd1840000000400000000d18500000000d0bd000000"
			+ "0a00000002000000000001d009000000200000000000000000000000000000000000000000000000000000000000000000d1"
			+ "8300000000";

	static final String NEEDS_PICTURE = "a Flash object needs \"picture\", an image file to show where Flash cannot play";

	/** The new Flash object's records: the movie and the picture are written into the scope's storage. */
	static List<Tslv.Record> group(Edit e) throws EditError {
		Object fileO = e.json.get("file");
		if (!(fileO instanceof String) || ((String) fileO).isEmpty()) throw new EditError(e.label() + ": give the file to bring in (\"file\": <path>)");
		Path f = Paths.get((String) fileO);
		byte[] swf;
		try {
			if (!Files.isRegularFile(f)) throw new IOException();
			swf = Files.readAllBytes(f);
		} catch (IOException | RuntimeException x) {
			throw new EditError(e.label() + ": no such file: " + fileO);
		}
		if (!whole(swf)) throw new EditError(e.label() + ": a Flash object's \"file\" must be a whole Flash movie (.swf)");
		Object picO = e.json.get("picture");
		if (picO == null) throw new EditError(e.label() + ": " + NEEDS_PICTURE);
		String pic = String.valueOf(picO);
		byte[] raw;
		try {
			Path p = Paths.get(pic);
			if (pic.isEmpty() || !Files.isRegularFile(p)) throw new IOException();
			raw = Files.readAllBytes(p);
		} catch (IOException | RuntimeException x) {
			throw new EditError(e.label() + ": " + NEEDS_PICTURE + " (no such file: " + pic + ")");
		}
		if (PictureParts.metafile(raw)) throw new EditError(e.label() + ": not an image Crystal Reports reads (PNG, JPEG, GIF or BMP): " + pic);
		// the picture is kept as a 24-bit BMP with no resolution, whatever the file was (probes fs12..fs16: TIFF, GIF, BMP,
		// JPEG; f1: PNG)
		java.awt.image.BufferedImage bi;
		try {
			bi = javax.imageio.ImageIO.read(new java.io.ByteArrayInputStream(raw));
		} catch (IOException | RuntimeException x) {
			bi = null;
		}
		if (bi == null) throw new EditError(e.label() + ": not an image Crystal Reports reads (PNG, JPEG, GIF or BMP): " + pic);
		// a picture with an alpha channel is drawn over white first (verification cases v1 0070, 0080, 0087: alpha.png
		// and rgba.tif, a half-transparent (200, 90, 30) reads (225, 164, 131))
		if (bi.getColorModel().hasAlpha()) {
			java.awt.image.BufferedImage w = new java.awt.image.BufferedImage(bi.getWidth(), bi.getHeight(), java.awt.image.BufferedImage.TYPE_INT_RGB);
			java.awt.Graphics2D gr = w.createGraphics();
			try {
				gr.setColor(java.awt.Color.WHITE);
				gr.fillRect(0, 0, bi.getWidth(), bi.getHeight());
				gr.drawImage(bi, 0, 0, null);
			} finally {
				gr.dispose();
			}
			bi = w;
		}
		byte[] bmp = PictureParts.bmp(bi, PictureParts.tiff(raw), new int[] {96, 96});
		for (int at = 38; at < 46; at++) bmp[at] = 0;
		int n = PictureParts.embed(e, bmp, null);
		int k = addMovie(e, swf, null);
		List<Tslv.Record> g = NewObjects.group(TEMPLATE);
		PictureParts.setEmbedding(g, n);
		setOwn(g.get(0), k, swf.length, storedSize(e, k), null, null);
		return g;
	}

	/** True for a movie the runtime takes (probes fs1..fs11, fv1..fv7). */
	static boolean whole(byte[] b) {
		if (b.length < 8 || b[1] != 'W' || b[2] != 'S') return false;
		long len = (b[4] & 0xffL) | (b[5] & 0xffL) << 8 | (b[6] & 0xffL) << 16 | (b[7] & 0xffL) << 24;
		switch (b[0]) {
		case 'F':
			// a header alone (8 bytes): rptkit takes it but writes a report that does not open again (flash cases with
			// s_hdr8.swf: the oracle cannot open its own output, "ArrayIndexOutOfBoundsException"); refused here
			return len == b.length && b.length > 8;
		case 'C': {
			java.util.zip.Inflater inf = new java.util.zip.Inflater();
			try {
				inf.setInput(b, 8, b.length - 8);
				byte[] buf = new byte[8192];
				long n = 0;
				while (!inf.finished()) {
					int got = inf.inflate(buf);
					if (got == 0 && (inf.needsInput() || inf.needsDictionary())) return false;
					n += got;
				}
				return n + 8 == len && n > 0;
			} catch (java.util.zip.DataFormatException x) {
				return false;
			} finally {
				inf.end();
			}
		}
		case 'Z':
			return b.length > 8;
		default:
			return false;
		}
	}

	/** 386 own: k, the movie's size, its stored size, the original width and height (null keeps them). */
	static void setOwn(Tslv.Record top, Integer k, Integer size, Integer stored, Integer w, Integer h) {
		Layered l = new Layered(top);
		byte[] b = Bytes.copy(l.ownOf(386));
		if (k != null) Bytes.put32(b, 2, k);
		int at = 6 + Bytes.strSize(b, 6);
		if (size != null) Bytes.put32(b, at, size);
		if (stored != null) Bytes.put32(b, at + 4, stored);
		if (w != null) Bytes.put16(b, at + 8, w);
		if (h != null) Bytes.put16(b, at + 10, h);
		l.setOwnOf(386, b);
		l.commit();
	}

	static int ownK(Tslv.Record top) {
		return Bytes.s32(new Layered(top).ownOf(386), 2);
	}

	/** After the add's values: the original size is the object's size then (probes f2, f12). */
	static void original(Edit e, String name) throws EditError {
		NewObjects.reload(e);
		Report.Obj o = Parts.object(e.scope(), name);
		if (o == null || o.tag != 386) return;
		setOwn(o.rec.src, null, null, null, o.width & 0xffff, o.height & 0xffff);
		NewObjects.reload(e);
	}

	static String prefix(Report scope) { return scope.storage.isEmpty() ? "" : scope.storage + "/"; }

	/** Writes "FlashObject kl" (k one more than the highest in the scope's storage): the movie, or stored bytes as given. */
	static int addMovie(Edit e, byte[] swf, byte[] stored) throws EditError {
		Report scope = e.scope();
		String st = scope.storage;
		rptkit.core.Report codec = e.doc.src.codec;
		Cfb.Entry parent = st.isEmpty() ? codec.cfb.entries.get(0) : codec.cfb.find(st);
		int k = -1;
		for (Cfb.Entry x : codec.cfb.children(parent)) {
			if (!x.isStream() || !x.name.startsWith("FlashObject ") || !x.name.endsWith("l")) continue;
			try { k = Math.max(k, Integer.parseInt(x.name.substring(12, x.name.length() - 1).trim())); } catch (NumberFormatException ignore) {}
		}
		k++;
		byte[] data = stored != null ? stored
				: new rptkit.core.Crypto(rptkit.core.Crypto.MAIN).encrypt(new byte[16], rptkit.core.Zlib.deflate(swf, 6));
		try {
			codec.addPart(codec.cfb.addStream(st, "FlashObject " + k + "l", data));
			e.doc.src.rescan();
		} catch (RuntimeException x) {
			throw new EditError(e.label() + ": " + x.getMessage());
		}
		return k;
	}

	static int storedSize(Edit e, int k) {
		Cfb.Entry x = e.doc.src.codec.cfb.find(prefix(e.scope()) + "FlashObject " + k + "l");
		return x == null ? 0 : x.data.length;
	}

	/** A copy of a Flash object (probes f6, f16): a stream and a picture of its own; the record as the source's. */
	static void copy(Edit e, Report.Obj o, List<Tslv.Record> g) throws EditError {
		Cfb.Entry src = e.doc.src.codec.cfb.find(prefix(e.scope()) + "FlashObject " + ownK(o.rec.src) + "l");
		if (src == null) throw new EditError(e.label() + ": a copy of a Flash object whose movie is not in the report is not possible in RptKit (use the Crystal Reports designer)");
		int k = addMovie(e, null, src.data.clone());
		// the copy's original size is the source's size now (verification v1 0097, v2 0016: a Flash resized to 1000 x 700
		// gives its copy 1000 x 700, not the source's own original size)
		setOwn(g.get(0), k, null, null, o.width & 0xffff, o.height & 0xffff);
		if (o.embedding >= 0) {
			int n = PictureParts.copyEmbedding(e, o.embedding);
			if (n < 0) throw new EditError(e.label() + ": a copy of a Flash object whose picture is not embedded in the report is not possible in RptKit (use the Crystal Reports designer)");
			PictureParts.setEmbedding(g, n);
			// the copy's picture has its resolution through whole dots per inch, 96 where the source has none (probes f6,
			// f16: 0 pixels a metre become 3779)
			// (a copy of one this edit list made keeps its picture as it is: flash chain cases 0045, 0049, 0053)
			boolean fresh = PictureParts.made(e.doc).contains(prefix(e.scope()) + "Embedding " + o.embedding);
			Cfb.Entry c = e.doc.src.codec.cfb.find(prefix(e.scope()) + "Embedding " + n + "/CONTENTS");
			if (c != null && !fresh && PictureParts.plainBmp(c.data)) {
				byte[] d = c.data.clone();
				for (int at : new int[] {38, 42}) if (PictureParts.le32(d, at) == 0) PictureParts.le32(d, at, (int) Math.floor(96 / 0.0254));
				c.data = d;
				rptkit.core.Report.Part part = e.doc.src.codec.part(c.path);
				if (part != null) part.raw = d;
			}
		}
	}

	/** Removing one: its movie's stream goes (its picture's storage goes as a picture's; probe f5). */
	static void drop(Edit e, Report scope, Report.Obj o) {
		if (o.tag != 386) return;
		rptkit.core.Report codec = e.doc.src.codec;
		String path = prefix(scope) + "FlashObject " + ownK(o.rec.src) + "l";
		if (codec.cfb.find(path) != null) {
			codec.cfb.remove(path);
			codec.parts.removeIf(p -> p.path().equals(path));
		}
		if (o.embedding >= 0) {
			String emb = prefix(scope) + "Embedding " + o.embedding;
			if (codec.cfb.find(emb) != null) {
				codec.cfb.remove(emb);
				codec.parts.removeIf(p -> p.path().startsWith(emb + "/"));
			}
		}
	}
}
