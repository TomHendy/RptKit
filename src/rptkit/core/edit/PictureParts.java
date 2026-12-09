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
 * New pictures from an image file ("kind": "picture", "file"). Learned from the oracle (probes p1..p8, layout work
 * directory notes):
 * - the object group is 175 over 174 over 158 (own 0, 0), 190 placement, 253 object format, 237 border (pictures' own
 *   defaults), 9 picture format (no cropping, scale 1000 by 1000), 189 OLE reference (s32 the number N of its
 *   "Embedding N" storage, s32 0, u16 1), closed by 176;
 * - its size is the image's at its own resolution, rounded down (96 dots per inch, 15 twips a pixel, when the file
 *   gives none; see dpi);
 * - the storage "Embedding N" (N one more than the highest beside the scope's Contents; in a subreport, inside its
 *   storage) has the class id of a static device-independent bitmap (00030016-0000-0000-C000-000000000046) and three
 *   streams: \u0001Ole10Native (01 00 00 02 and 16 zero bytes), \u0001CompObj (the OLE type "Picture (Device
 *   Independent Bitmap)", "StaticDib") and CONTENTS: a BMP file as it is, any other image as a 24-bit BMP file (see
 *   bmp); an alpha channel is left out (the colours are kept as they are).
 * The image is read with the JDK's own image readers (PNG, JPEG, BMP, GIF, TIFF). A placeable WMF file (probe w1) is kept
 * as it is in CONTENTS, in a storage with the class id of a static metafile (00000315-0000-0000-C000-000000000046) and the
 * OLE type "Picture (Enhanced Metafile)", "StaticEnhancedMetafile"; its size is its bounding box at its units an inch.
 * An EMF file (the runtime writes it again, probe w2) and a WMF file without the placeable header are not possible
 * without the runtime yet.
 */
final class PictureParts {
	private PictureParts() {}

	/** The runtime's new picture group, size 555 x 345 (a 37 x 23 image), name "Logo", Embedding 1. */
	static final String PICTURE = ""
			+ "d0af00000053d0ae00000049d09e0000003f0000022b000001590000000000000000000000054c6f676f00ffffffff1151d1"
			+ "6500000000000000010000000000000000000000000100ffffffffffffffff0000000000000000d0be0000000400000000d0"
			+ "fd000000a1d0fc0000002b000100060001000000000000000100000000010000000000000100000000000000000100060000"
			+ "00000000000000010000ffff000000010000ffff000000010000ffff000000010000ffff000000010000ffff000000010000"
			+ "ffff000000010000ffff000000010000ffff000000010000ffff000000010000ffff000000010000ffff000000010000ffff"
			+ "000000010000ffff000000010000ffffd0ed00000080d0ec000000220000000000000000000000000000ffffffff00000014"
			+ "010000000000000000000000000000010000ffff000000010000ffff000000010000ffff000000010000ffff000000010000"
			+ "ffff000000010000ffff000000010000ffff000000010000ffff000000010000ffff000000010000ffff000000010000ffff"
			+ "d009000000200000000000000000000003e8000003e800000000000000000000000000000000d0bd0000000a000000010000"
			+ "0000000110b0";

	static final String COMPOBJ = "0100feff030a0000ffffffff1603000000000000c0000000000000462400000050696374757265202844657669636520"
			+ "496e646570656e64656e74204269746d61702900ffffffff080000000a00000053746174696344696200f439b271000000000000000000000000";

	static final byte[] CLSID = NewObjects.hex("1603000000000000c000000000000046");

	/** A WMF picture's OLE type and storage class id (probe w1). */
	static final String COMPOBJ_WMF = "0100feff030a0000ffffffff1503000000000000c0000000000000461c000000506963747572652028456e68616e636564"
			+ "204d65746166696c652900ffffffff0e00000017000000537461746963456e68616e6365644d65746166696c6500f439b271000000000000000000000000";

	static final byte[] CLSID_WMF = NewObjects.hex("1503000000000000c000000000000046");

	/** The image of a file as the runtime keeps it (a BMP file), its size in pixels and in twips. */
	static final class Image {
		byte[] bmp;
		int width, height, twipsW, twipsH;
		byte[] compObj, clsid; // a metafile's (null: a bitmap's)
	}

	/**
	 * A placeable WMF file (magic 9AC6CDD7, then u16 handle, s16 left, top, right, bottom, u16 units an inch): kept as it
	 * is; its size in twips is its bounding box at its units an inch, rounded down (probe w1: 1200 x 600 at 1440). Null
	 * for another metafile.
	 */
	static Image wmf(byte[] raw) {
		if (raw.length < 22 || (raw[0] & 0xff) != 0xd7 || (raw[1] & 0xff) != 0xcd || (raw[2] & 0xff) != 0xc6 || (raw[3] & 0xff) != 0x9a) return null;
		int left = (short) le16(raw, 6), top = (short) le16(raw, 8), right = (short) le16(raw, 10), bottom = (short) le16(raw, 12);
		int inch = le16(raw, 14);
		if (inch <= 0 || right <= left || bottom <= top) return null;
		Image out = new Image();
		out.bmp = raw;
		out.width = right - left;
		out.height = bottom - top;
		out.twipsW = (int) (out.width * 1440L / inch);
		out.twipsH = (int) (out.height * 1440L / inch);
		out.compObj = NewObjects.hex(COMPOBJ_WMF);
		out.clsid = CLSID_WMF.clone();
		return out;
	}

	static Image read(Edit e, Object fileO) throws EditError {
		if (!(fileO instanceof String) || ((String) fileO).isEmpty()) throw new EditError(e.label() + ": give the file to bring in (\"file\": <path>)");
		Path f = Paths.get((String) fileO);
		if (!Files.isRegularFile(f)) throw new EditError(e.label() + ": no such file: " + fileO);
		byte[] raw;
		try {
			raw = Files.readAllBytes(f);
		} catch (IOException x) {
			throw new EditError(e.label() + ": no such file: " + fileO);
		}
		if (metafile(raw)) {
			Image w = wmf(raw);
			if (w != null) return w;
			throw new EditError(e.label() + ": a picture from an EMF file, or a WMF file without a placeable header, is not possible in RptKit (use the Crystal Reports designer)");
		}
		java.awt.image.BufferedImage img;
		try {
			img = javax.imageio.ImageIO.read(new java.io.ByteArrayInputStream(raw));
		} catch (IOException | RuntimeException x) {
			img = null;
		}
		if (img == null) throw new EditError(e.label() + ": Image type is not supported.");
		Image out = new Image();
		out.width = img.getWidth();
		out.height = img.getHeight();
		int[] dpi = dpi(raw);
		// a BMP file is kept byte for byte, whatever its depth, header or trailing bytes (probes dq_b4, dq_b16, dq_z34,
		// mono.bmp, rgba32.bmp, trail.bmp); any other image becomes a 24-bit BMP with its resolution in pixels a metre
		out.bmp = isBmp(raw) ? raw : bmp(img, tiff(raw), dpi);
		out.twipsW = twips(out.width, dpi[0]);
		out.twipsH = twips(out.height, dpi[1]);
		return out;
	}

	/** A size in twips: pixels at the image's dots per inch, rounded down (probes dp_q100: 37 px at 100 dpi, 532). */
	static int twips(int px, int dpi) { return (int) (px * 1440L / dpi); }

	/** Dots per inch from pixels a metre, rounded (a BMP's 2835 is 72, 3780 is 96); 96 when there is none. */
	static int dpiOf(double ppm) {
		long d = Math.round(ppm * 0.0254);
		return d <= 0 ? 96 : (int) d;
	}

	static boolean isBmp(byte[] b) { return b.length >= 54 && b[0] == 'B' && b[1] == 'M'; }

	static boolean tiff(byte[] b) {
		return b.length >= 8 && ((b[0] == 'I' && b[1] == 'I' && b[2] == 42 && b[3] == 0) || (b[0] == 'M' && b[1] == 'M' && b[2] == 0 && b[3] == 42));
	}

	/**
	 * The image's x and y resolution in dots per inch, as the runtime takes it (probes dp_*, dq_*): a BMP's pixels a
	 * metre (0: none); a PNG's pHYs in pixels a metre; a JPEG's JFIF density in dots an inch (dots a cm and an aspect
	 * ratio are not used); a TIFF's X and YResolution in its ResolutionUnit, inch (the default) or cm (none is not used).
	 * 96 when the file gives none.
	 */
	static int[] dpi(byte[] b) {
		int[] d = {96, 96};
		try {
			if (isBmp(b)) {
				d[0] = dpiOf(le32(b, 38));
				d[1] = dpiOf(le32(b, 42));
			} else if (b.length > 8 && (b[0] & 0xff) == 0x89 && b[1] == 'P' && b[2] == 'N' && b[3] == 'G') {
				for (int at = 8; at + 8 <= b.length;) {
					int len = be32(b, at);
					String type = new String(b, at + 4, 4, java.nio.charset.StandardCharsets.ISO_8859_1);
					if (type.equals("IDAT") || len < 0) break;
					if (type.equals("pHYs") && len >= 9 && at + 17 <= b.length && b[at + 16] == 1) {
						d[0] = dpiOf(be32(b, at + 8) & 0xffffffffL);
						d[1] = dpiOf(be32(b, at + 12) & 0xffffffffL);
					}
					at += 12 + len;
				}
			} else if (b.length > 4 && (b[0] & 0xff) == 0xff && (b[1] & 0xff) == 0xd8) {
				for (int at = 2; at + 4 <= b.length && (b[at] & 0xff) == 0xff;) {
					int m = b[at + 1] & 0xff;
					if (m == 0xda || m == 0xd9) break;
					int len = be16(b, at + 2);
					if (m == 0xe0 && len >= 14 && at + 16 <= b.length && b[at + 4] == 'J' && b[at + 5] == 'F' && b[at + 6] == 'I' && b[at + 7] == 'F' && b[at + 8] == 0) {
						if (b[at + 11] == 1) {
							d[0] = be16(b, at + 12) > 0 ? be16(b, at + 12) : 96;
							d[1] = be16(b, at + 14) > 0 ? be16(b, at + 14) : 96;
						}
						break;
					}
					at += 2 + len;
				}
			} else if (tiff(b)) {
				boolean le = b[0] == 'I';
				int ifd = rd32(b, 4, le);
				int n = rd16(b, ifd, le);
				double xr = -1, yr = -1;
				int unit = 2;
				for (int i = 0; i < n; i++) {
					int q = ifd + 2 + 12 * i;
					int tag = rd16(b, q, le), type = rd16(b, q + 2, le);
					if ((tag == 282 || tag == 283) && type == 5) {
						int v = rd32(b, q + 8, le);
						long num = rd32(b, v, le) & 0xffffffffL, den = rd32(b, v + 4, le) & 0xffffffffL;
						double r = den == 0 ? -1 : (double) num / den;
						if (tag == 282) xr = r; else yr = r;
					}
					if (tag == 296) unit = rd16(b, q + 8, le);
				}
				double k = unit == 2 ? 1 : unit == 3 ? 2.54 : 0;
				if (k > 0 && xr > 0) d[0] = dpiOf(xr * k / 0.0254);
				if (k > 0 && yr > 0) d[1] = dpiOf(yr * k / 0.0254);
			}
		} catch (RuntimeException x) {
			return new int[] {96, 96};
		}
		return d;
	}

	static int be16(byte[] b, int o) { return (b[o] & 0xff) << 8 | (b[o + 1] & 0xff); }

	static int be32(byte[] b, int o) { return be16(b, o) << 16 | be16(b, o + 2); }

	static int rd16(byte[] b, int o, boolean le) { return le ? le16(b, o) : be16(b, o); }

	static int rd32(byte[] b, int o, boolean le) { return le ? le32(b, o) : be32(b, o); }

	/** A placeable WMF (D7 CD C6 9A), a plain WMF (01 00 09 00 or 02 00 09 00) or an EMF (01 00 00 00 ... " EMF" at 40). */
	static boolean metafile(byte[] b) {
		if (b.length >= 4 && (b[0] & 0xff) == 0xd7 && (b[1] & 0xff) == 0xcd && (b[2] & 0xff) == 0xc6 && (b[3] & 0xff) == 0x9a) return true;
		if (b.length >= 4 && (b[0] == 1 || b[0] == 2) && b[1] == 0 && b[2] == 9 && b[3] == 0) return true;
		return b.length >= 44 && b[0] == 1 && b[1] == 0 && b[2] == 0 && b[3] == 0 && b[40] == ' ' && b[41] == 'E' && b[42] == 'M' && b[43] == 'F';
	}

	/** A BMP file with the 40-byte header, one plane, 24 bits a pixel, no compression. */
	static boolean plainBmp(byte[] b) {
		if (b.length < 54 || b[0] != 'B' || b[1] != 'M') return false;
		return le32(b, 14) == 40 && le16(b, 26) == 1 && le16(b, 28) == 24 && le32(b, 30) == 0 && le32(b, 10) == 54;
	}

	/**
	 * The runtime writes a 24-bit BMP as its header says it is: the file size [2] is the header and the pixel rows, the
	 * image size [34] the rows (filled when the file has 0 there, probe pc8), and bytes after the rows go (setP: a
	 * designer picture's CONTENTS with 14 bytes after its rows comes back without them); the rest of the header stays as
	 * it is (p8: pixels a metre 0 stay 0).
	 */
	static byte[] sizeImage(byte[] b) {
		if (!plainBmp(b)) return b;
		int w = le32(b, 18), h = Math.abs(le32(b, 22));
		long rows = (long) (w * 3 + 3) / 4 * 4 * h;
		if (54 + rows > b.length) return b;
		byte[] out = java.util.Arrays.copyOf(b, (int) (54 + rows));
		le32(out, 2, out.length);
		le32(out, 34, (int) rows);
		// its resolution goes through whole dots per inch (setV 0103: a copy of a picture at 3780 pixels a metre has 3779;
		// 0 stays 0)
		for (int at : new int[] {38, 42}) {
			int ppm = le32(out, at);
			if (ppm > 0) le32(out, at, (int) Math.floor(dpiOf(ppm) / 0.0254));
		}
		return out;
	}

	static int le16(byte[] b, int o) { return (b[o] & 0xff) | (b[o + 1] & 0xff) << 8; }

	static int le32(byte[] b, int o) { return le16(b, o) | le16(b, o + 2) << 16; }

	/**
	 * An image as a 24-bit BMP file: bottom-up rows of blue, green, red padded to 4 bytes, the resolution in pixels a
	 * metre (dots per inch / 0.0254, rounded down: 96 is 3779). The runtime takes a grey or 16-bit PNG's and a JPEG's
	 * samples as they are (a grey 100 stays 100, 16 bits keep the high byte; probes gray.png, g16.png, dq_rgb16, dp_qg_jpg,
	 * dp_qla), but a TIFF's grey through the sRGB curve (dp_qg_tif, dq_g16_tif), as the JDK's colour conversion does.
	 */
	static byte[] bmp(java.awt.image.BufferedImage img, boolean tiff, int[] dpi) {
		int w = img.getWidth(), h = img.getHeight();
		int stride = (w * 3 + 3) / 4 * 4;
		int size = 54 + stride * h;
		byte[] b = new byte[size];
		b[0] = 'B';
		b[1] = 'M';
		le32(b, 2, size);
		le32(b, 10, 54);
		le32(b, 14, 40);
		le32(b, 18, w);
		le32(b, 22, h);
		b[26] = 1;
		b[28] = 24;
		le32(b, 34, stride * h);
		le32(b, 38, (int) Math.floor(dpi[0] / 0.0254));
		le32(b, 42, (int) Math.floor(dpi[1] / 0.0254));
		java.awt.image.ColorModel cm = img.getColorModel();
		java.awt.image.Raster ras = img.getRaster();
		boolean gray = !tiff && !(cm instanceof java.awt.image.IndexColorModel) && cm.getColorSpace().getType() == java.awt.color.ColorSpace.TYPE_GRAY;
		boolean wide = !tiff && !gray && !(cm instanceof java.awt.image.IndexColorModel) && cm.getColorSpace().isCS_sRGB() && cm.getNumColorComponents() == 3
				&& cm.getComponentSize(0) == 16 && ras.getNumBands() >= 3;
		int bits = cm.getComponentSize(0);
		for (int y = 0; y < h; y++) {
			int row = 54 + (h - 1 - y) * stride;
			for (int x = 0; x < w; x++) {
				int rgb;
				if (gray) {
					int v = ras.getSample(x, y, 0);
					v = bits > 8 ? v >> (bits - 8) : bits < 8 ? v * 255 / ((1 << bits) - 1) : v;
					rgb = v << 16 | v << 8 | v;
				} else if (wide) {
					rgb = (ras.getSample(x, y, 0) >> 8) << 16 | (ras.getSample(x, y, 1) >> 8) << 8 | ras.getSample(x, y, 2) >> 8;
				} else rgb = img.getRGB(x, y);
				b[row + 3 * x] = (byte) rgb;
				b[row + 3 * x + 1] = (byte) (rgb >> 8);
				b[row + 3 * x + 2] = (byte) (rgb >> 16);
			}
		}
		return b;
	}

	static void le32(byte[] b, int o, int v) {
		b[o] = (byte) v;
		b[o + 1] = (byte) (v >>> 8);
		b[o + 2] = (byte) (v >>> 16);
		b[o + 3] = (byte) (v >>> 24);
	}

	/** The new picture's record group, its embedding written into the scope's storage. */
	static List<Tslv.Record> group(Edit e, Image img) throws EditError {
		int n = embed(e, img.bmp, img.compObj, img.clsid);
		List<Tslv.Record> g = NewObjects.group(PICTURE);
		NewObjects.base158(g.get(0), img.twipsW, img.twipsH, null);
		setEmbedding(g, n);
		return g;
	}

	/** Points a picture group's OLE reference (189) at "Embedding n". */
	static void setEmbedding(List<Tslv.Record> g, int n) {
		for (Tslv.Record x : g) {
			if (x.tag() != 189) continue;
			byte[] b = x.body();
			Bytes.put32(b, 0, n);
			x.setBody(b);
		}
	}

	/**
	 * A copy of an embedded picture (probe pc8): the copy gets an embedding of its own, "Embedding n" with the next
	 * number, holding the source's CONTENTS and \u0001CompObj; its \u0001Ole10Native is the runtime's (a designer
	 * file may name that stream \u0001Ole). Returns the new number, or -1 when the source has no such storage.
	 */
	static int copyEmbedding(Edit e, int from) throws EditError {
		rptkit.core.Report codec = e.doc.src.codec;
		String st = e.scope().storage;
		Cfb.Entry src = codec.cfb.find((st.isEmpty() ? "" : st + "/") + "Embedding " + from);
		if (src == null || !src.isStorage()) return -1;
		byte[] contents = null, compObj = null;
		for (Cfb.Entry x : codec.cfb.children(src)) {
			if (!x.isStream()) continue;
			if (x.name.equals("CONTENTS")) contents = x.data.clone();
			else if (x.name.equals("\u0001CompObj")) compObj = x.data.clone();
		}
		if (contents == null) return -1;
		// a metafile's storage keeps its class id (a bitmap's is the static DIB's, as a new picture's)
		return embed(e, sizeImage(contents), compObj, isBmp(contents) ? null : src.clsid.clone());
	}

	/**
	 * The scale the runtime gives a copy of a picture (setP, tree_4_invoice_original Picture1, 1680 x 1008 of a 485 x 368
	 * bitmap at 96 dots per inch: 230 and 182 where the file had 231 and 183): the object's size in thousandths of the
	 * image's own size, rounded down. Only for an uncropped picture whose image is a BMP; null otherwise.
	 */
	static int[] copyScale(byte[] contents, byte[] format, int width, int height) {
		if (contents == null || contents.length < 54 || contents[0] != 'B' || contents[1] != 'M' || format.length < 16) return null;
		for (int i = 0; i < 8; i++) if (format[i] != 0) return null;
		int px = le32(contents, 18), py = Math.abs(le32(contents, 22));
		int nx = twips(px, dpiOf(le32(contents, 38))), ny = twips(py, dpiOf(le32(contents, 42)));
		if (nx <= 0 || ny <= 0) return null;
		return new int[] {(int) (width * 1000L / nx), (int) (height * 1000L / ny)};
	}

	/**
	 * Record 9, a picture's format: the left, top, right and bottom cropping, each a u16 below 0x8000 and otherwise a u32
	 * with its top bit set (as a placement, record 190: 70000 is 80011170, probe cr70000), the x and y scale (s32
	 * thousandths), then the four croppings again as s32. Returns the offset of the x scale.
	 */
	static int scaleAt(byte[] b) {
		int at = 0;
		for (int i = 0; i < 4 && at + 2 <= b.length; i++) at += (b[at] & 0x80) != 0 ? 4 : 2;
		return at;
	}

	static boolean cropped(byte[] b) {
		int at = scaleAt(b);
		for (int i = 0; i < at; i++) if (b[i] != 0) return true;
		return false;
	}

	/** Record 9 with no cropping, its scale and the rest as they are. */
	static byte[] uncropped(byte[] b) {
		int at = scaleAt(b);
		byte[] out = Bytes.cat(new byte[8], java.util.Arrays.copyOfRange(b, at, b.length));
		for (int i = 0; i < 4 && 16 + 4 * i + 4 <= out.length; i++) Bytes.put32(out, 16 + 4 * i, 0);
		return out;
	}

	/** Record 9 with crop i (0 left, 1 top, 2 right, 3 bottom) set to n. */
	static byte[] crop(byte[] b, int i, int n) {
		int[] c = new int[4];
		int at = 0;
		for (int k = 0; k < 4; k++) {
			int v = Bytes.u16(b, at);
			at += 2;
			if ((v & 0x8000) != 0) { v = (v & 0x7fff) << 16 | Bytes.u16(b, at); at += 2; }
			c[k] = v;
		}
		c[i] = n;
		byte[] head = new byte[0];
		for (int k = 0; k < 4; k++) head = Bytes.cat(head, c[k] < 0x8000 ? new byte[] {(byte) (c[k] >> 8), (byte) c[k]}
				: new byte[] {(byte) ((c[k] >>> 24) | 0x80), (byte) (c[k] >> 16), (byte) (c[k] >> 8), (byte) c[k]});
		byte[] out = Bytes.cat(head, java.util.Arrays.copyOfRange(b, at, b.length));
		Bytes.put32(out, head.length + 8 + 4 * i, n);
		return out;
	}

	/** The embeddings this edit list wrote (paths). */
	@SuppressWarnings("unchecked")
	static java.util.Set<String> made(Doc doc) {
		return (java.util.Set<String>) doc.state.computeIfAbsent("pictures.made", k -> new java.util.HashSet<String>());
	}

	/** Writes "Embedding n" (n one more than the highest in the scope's storage) and returns n. */
	static int embed(Edit e, byte[] contents, byte[] compObj) throws EditError {
		return embed(e, contents, compObj, null);
	}

	/** As above, with the storage's class id (null: the static DIB's). */
	static int embed(Edit e, byte[] contents, byte[] compObj, byte[] clsid) throws EditError {
		String st = e.scope().storage;
		rptkit.core.Report codec = e.doc.src.codec;
		int n = 0;
		Cfb.Entry parent = st.isEmpty() ? codec.cfb.entries.get(0) : codec.cfb.find(st);
		for (Cfb.Entry x : codec.cfb.children(parent))
			if (x.isStorage() && x.name.startsWith("Embedding ")) {
				try { n = Math.max(n, Integer.parseInt(x.name.substring(10).trim())); } catch (NumberFormatException ignore) {}
			}
		n++;
		String path = (st.isEmpty() ? "" : st + "/") + "Embedding " + n;
		made(e.doc).add(path);
		EmbeddingOrder.changed(e);
		try {
			Cfb.Entry s = codec.cfb.addStorage(st, "Embedding " + n);
			s.clsid = clsid != null ? clsid : CLSID.clone();
			byte[] ole = new byte[20];
			ole[0] = 1;
			ole[3] = 2;
			codec.addPart(codec.cfb.addStream(path, "\u0001Ole10Native", ole));
			codec.addPart(codec.cfb.addStream(path, "\u0001CompObj", compObj != null ? compObj : NewObjects.hex(COMPOBJ)));
			codec.addPart(codec.cfb.addStream(path, "CONTENTS", contents));
			e.doc.src.rescan();
		} catch (RuntimeException x) {
			throw new EditError(e.label() + ": " + x.getMessage());
		}
		return n;
	}
}
