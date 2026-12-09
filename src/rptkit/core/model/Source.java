package rptkit.core.model;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import rptkit.core.Cfb;
import rptkit.core.Tslv;

/**
 * The model reader's view of a decoded file: the codec's {@link rptkit.core.Report} (container, keys, IVs, zlib and
 * the TSLV records of every stream), read strictly. A stream the model reads that does not decode is an error naming
 * the stream, never a partial read.
 */
public final class Source {
	public final rptkit.core.Report codec;
	private final List<String> paths = new ArrayList<>();
	private final List<String> storages = new ArrayList<>();

	private Source(rptkit.core.Report codec) {
		this.codec = codec;
		walk(codec.cfb, codec.cfb.entries.get(0));
	}

	/** Paths in the directory tree's order (each storage's children in name order, a storage's streams before what follows it). */
	private void walk(Cfb cfb, Cfb.Entry storage) {
		for (Cfb.Entry e : cfb.children(storage)) {
			if (e.isStream()) paths.add(e.path);
			else if (e.type == Cfb.STORAGE) {
				storages.add(e.path);
				walk(cfb, e);
			}
		}
	}

	/** Reads the directory tree again, after storages or streams were added to the container. */
	public void rescan() {
		paths.clear();
		storages.clear();
		walk(codec.cfb, codec.cfb.entries.get(0));
	}

	public static Source open(Path file) throws IOException {
		return read(Files.readAllBytes(file));
	}

	/** A file's bytes, opened. */
	public static Source read(byte[] f) throws IOException {
		try {
			return new Source(new rptkit.core.Report(Cfb.read(f)));
		} catch (IOException e) {
			throw new IOException("not a readable .rpt file: " + e.getMessage());
		} catch (RuntimeException e) {
			// sector numbers or sizes that point outside the file
			throw new IOException("not a readable .rpt file: its compound-file structure is damaged or truncated");
		}
	}

	/** Every stream's path ("Subdocument 1/Contents"), in directory order. */
	public List<String> paths() { return paths; }

	public boolean hasStorage(String path) { return storages.contains(path); }

	public boolean has(String path) { return codec.part(path) != null; }

	/** A stream's stored bytes, or null. */
	public byte[] raw(String path) {
		rptkit.core.Report.Part p = codec.part(path);
		return p == null ? null : p.raw;
	}

	/** The first stream in a storage whose name starts with prefix ("ReportParametersStream"), or null. */
	public String find(String storage, String prefix) {
		String pre = storage.isEmpty() ? prefix : storage + "/" + prefix;
		for (String p : paths) if (p.startsWith(pre) && p.indexOf('/', pre.length()) < 0) return p;
		return null;
	}

	/** The kind of stream the codec must decode for a name, by its last path part; null for the rest. */
	public static String expectedKind(String name) {
		if (name.equals("Contents") || name.startsWith("DataSourceManager") || name.startsWith("ReportParametersStream")
				|| name.startsWith("AnalysisGridsStream") || name.startsWith("ViewInformationStream")) return "salted";
		if (name.equals("QESession")) return "qesession";
		if (name.equals("PromptManager")) return "prompts";
		if (name.startsWith("CHART ")) return "chart";
		return null;
	}

	/** Why a stream did not decode as it must, or null when it did (or need not). */
	public String problem(String path) {
		rptkit.core.Report.Part p = codec.part(path);
		if (p == null) return null;
		String want = expectedKind(p.entry.name);
		if (want == null) return null;
		if (!p.kind.equals(want) || p.segments.isEmpty()) {
			String note = p.note != null ? p.note.replaceFirst("^not decoded: ", "") : "it is not a " + want + " stream";
			return "not decoded (" + note + ")";
		}
		if (p.rawTail.length > 0) return "damaged: " + p.rawTail.length + " bytes after its last zlib stream do not decode";
		return null;
	}

	/** Every stream the model may read decodes; the first that does not is an error. */
	public void verify() throws IOException {
		for (String path : paths) {
			String why = problem(path);
			if (why != null) throw new IOException(path + ": " + why);
		}
	}

	/** The plaintext of a decoded stream (its first zlib stream), null when there is no such stream or it is not encoded. */
	public byte[] plain(String path) throws IOException {
		rptkit.core.Report.Part p = codec.part(path);
		if (p == null) return null;
		String why = problem(path);
		if (why != null) throw new IOException(path + ": " + why);
		if (p.segments.isEmpty()) return null;
		return p.segments.get(0).plain;
	}

	/** The records of a decoded stream; an error when its plaintext does not frame as records to its end. */
	public Tslv.Stream records(String path) throws IOException {
		byte[] plain = plain(path);
		if (plain == null) return null;
		rptkit.core.Report.Part p = codec.part(path);
		Tslv.Stream s = p.segments.get(0).records;
		if (s != null) return s;
		Tslv.Stream st = Tslv.parseAll(plain);
		int end = plain.length - st.tail.length;
		throw new IOException(path + ": damaged, its records end at byte " + end + " of " + plain.length);
	}

	/** A storage's Contents ("" for the main report) as records, or null when the storage has none. */
	public Tslv.Stream contents(String storage) throws IOException {
		return records(storage.isEmpty() ? "Contents" : storage + "/Contents");
	}

	/** A storage's Contents as the model's record tree. */
	public List<Rec> contentsTree(String storage) throws IOException {
		Tslv.Stream s = contents(storage);
		if (s == null) throw new IOException((storage.isEmpty() ? "" : storage + "/") + "Contents: missing");
		return Rec.tree(s.tree("Contents"));
	}
}
