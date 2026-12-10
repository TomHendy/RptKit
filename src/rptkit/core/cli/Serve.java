package rptkit.core.cli;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import rptkit.core.edit.Doc;
import rptkit.core.edit.EditCommand;
import rptkit.core.edit.EditError;
import rptkit.core.edit.Engine;
import rptkit.core.edit.JsonIn;
import rptkit.core.model.ModelReader;
import rptkit.core.model.Report;
import rptkit.core.model.Source;

/**
 * rptkit serve on the core: API.md's session protocol (open, inspect, edit, save, close; one JSON request per line, one
 * answer per line). The opened file's bytes and the accepted edit requests are kept, and the report with those edits made
 * (the live copy) is kept too, so an edit or inspect request costs about the same however long the session is. A failed
 * edit request throws the live copy away; it is made again from the opened bytes and the accepted requests when next
 * needed, so the session is as it was. A save does the save's work (save hooks, saved data, checks) on the live copy, as
 * rptkit edit does once at its end, and the copy is made again before the next edit, so later saves are still exactly
 * rptkit edit's.
 *
 * An inspect target RptKit reads only in part is answered with a note.
 */
final class Serve {
	private final PrintStream out;

	// the session
	private Path opened;
	private byte[] base;
	private final List<List<Object>> accepted = new ArrayList<>();
	/** The opened report with the accepted edit requests made (null: to be made again). */
	private Doc live;
	/** Counts changes to the session's report (open, an accepted edit, a save over the opened file). */
	private int generation;
	/** The report as edited so far, as inspect shows it (worked out on demand). */
	private Report view;
	Serve(PrintStream out) {
		this.out = out;
	}

	int run() throws IOException {
		BufferedReader in = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
		String line;
		boolean first = true;
		while ((line = in.readLine()) != null) {
			// Windows PowerShell can start what it pipes to a native command with a byte order mark, sometimes two.
			while (first && line.startsWith("\uFEFF")) line = line.substring(1);
			first = false;
			if (line.trim().isEmpty()) continue;
			String answer;
			try {
				answer = handle(line);
			} catch (RuntimeException | StackOverflowError | OutOfMemoryError e) {
				answer = "{\"ok\":false,\"error\":" + q(String.valueOf(e)) + "}";
				if (System.getenv("RPT_DEBUG") != null) e.printStackTrace();
			}
			out.println(answer);
			out.flush();
		}
		return 0;
	}

	/** The id of a request that has none (an answer then has none either; "id": null is echoed as null). */
	static final Object NO_ID = new Object();

	@SuppressWarnings("unchecked")
	String handle(String line) {
		int k = 0;
		while (k < line.length() && Character.isWhitespace(line.charAt(k))) k++;
		if (k >= line.length() || line.charAt(k) != '{') return fail(NO_ID, NOT_OBJECT);
		Object parsed;
		try {
			parsed = JsonIn.parse(line);
		} catch (IllegalArgumentException e) {
			return fail(NO_ID, "the request is not JSON: " + e.getMessage());
		}
		if (!(parsed instanceof Map)) return fail(NO_ID, NOT_OBJECT);
		Map<String, Object> m = (Map<String, Object>) parsed;
		Object id = m.containsKey("id") ? m.get("id") : NO_ID;
		if (m.containsKey("open")) {
			if (!(m.get("open") instanceof String)) return fail(id, notString("open", m.get("open")));
			return open(id, m.get("open"));
		}
		if (m.containsKey("inspect")) return inspect(id, m.get("inspect"), m.get("depth"));
		if (m.containsKey("edit")) return edit(id, m.get("edit"));
		if (m.containsKey("save")) {
			if (opened != null && !(m.get("save") instanceof String)) return fail(id, notString("save", m.get("save")));
			return save(id, m.get("save"));
		}
		if (m.containsKey("close")) {
			close();
			return answer(id).put2("ok", true).json();
		}
		if (opened == null) return fail(id, OPEN_FIRST);
		return fail(id, "a request is open, inspect, edit, save or close");
	}

	static final String OPEN_FIRST = "open a report first ({\"open\": path})";

	static final String NOT_OBJECT = "a request is a JSON object on one line, such as {\"id\": 1, \"open\": \"report.rpt\"}";

	/** The answer to a value that should be a string (a path) and is not. */
	static String notString(String key, Object v) {
		return "\"" + key + "\" takes a path (a string), not " + shown(v);
	}

	static String shown(Object v) {
		if (v == null) return "null";
		if (v instanceof String || v instanceof Boolean || v instanceof JsonIn.Num) return String.valueOf(v);
		return JsonOut.write(v);
	}

	// ---------------------------------------------------------------------------------------------- requests

	private String open(Object id, Object path) {
		close();
		if (!(path instanceof String)) return fail(id, "open takes a path: {\"open\": \"report.rpt\"}");
		Path p = Paths.get((String) path);
		try {
			byte[] b = Files.readAllBytes(p);
			Source s = Source.read(b);
			s.verify();
			Report r = ModelReader.read(s, p.getFileName().toString());
			opened = p;
			base = b;
			view = r;
			List<Object> subs = new ArrayList<>();
			for (Report x : r.subreports) subs.add(x.name);
			return answer(id).put2("ok", true).put2("subreports", subs).json();
		} catch (NoSuchFileException e) {
			return fail(id, "no such report: " + path);
		} catch (IOException | RuntimeException e) {
			return fail(id, "RptKit cannot read " + path + " (" + e.getMessage() + ")");
		}
	}

	private void close() {
		opened = null;
		base = null;
		view = null;
		live = null;
		accepted.clear();
		generation++;
	}

	private String inspect(Object id, Object target, Object depthValue) {
		if (opened == null) return fail(id, OPEN_FIRST);
		// a target that is not a string is read as its text
		String t = target == null ? null : target instanceof String ? (String) target : shown(target);
		int depth = 3;
		if (depthValue instanceof Number) depth = (int) Math.floor(((Number) depthValue).doubleValue());
		Report r;
		try {
			r = view();
		} catch (IOException | RuntimeException e) {
			return fail(id, "the report as edited cannot be read: " + e.getMessage());
		}
		Targets.Result res = Targets.resolve(r, t);
		if (res.unreadable != null) return fail(id, "inspect " + t + ": " + res.unreadable);
		if (res.error != null) return fail(id, res.error);
		Json a = answer(id);
		if (depth <= 0 && res.value instanceof rptkit.core.Json.Obj && ((rptkit.core.Json.Obj) res.value).label != null) a.put("result", ((rptkit.core.Json.Obj) res.value).label);
		else a.raw("result", JsonOut.write(res.value, depth));
		a.put2("ok", true);
		if (res.partial != null) a.put2("note", res.partial);
		return a.json();
	}

	private String edit(Object id, Object edits) {
		if (opened == null) return fail(id, OPEN_FIRST);
		List<Object> list;
		if (!(edits instanceof List) && !(edits instanceof Map)) {
			return messages(id, false, new ArrayList<>(), new ArrayList<>(), List.of("edit: \"edit\" takes a list of edits, or one edit, not " + shown(edits)));
		}
		try {
			list = Engine.editList(edits);
		} catch (EditError e) {
			return messages(id, false, new ArrayList<>(), new ArrayList<>(), List.of("edit: " + e.getMessage()));
		}
		Doc doc;
		try {
			doc = live();
		} catch (IOException | RuntimeException e) {
			live = null;
			return fail(id, "the report cannot be read again: " + e.getMessage());
		}
		Engine eng = new Engine();
		eng.run(doc, list);
		if (!eng.errors.isEmpty()) {
			live = null; // the failed request may have made some of its edits: the session goes back
			return messages(id, false, new ArrayList<>(), new ArrayList<>(), eng.errors);
		}
		accepted.add(list);
		view = null;
		generation++;
		return messages(id, true, eng.changes, eng.warnings, eng.errors);
	}

	private String save(Object id, Object path) {
		if (opened == null) return fail(id, OPEN_FIRST);
		Path p = Paths.get((String) path);
		List<String> changes = new ArrayList<>(), warnings = new ArrayList<>(), errors = new ArrayList<>();
		byte[] bytes = null;
		bytes = saveNow(changes, warnings, errors, p);
		if (bytes != null) {
			try {
				Path abs = p.toAbsolutePath();
				Path tmp = EditCommand.newFile(abs.getParent());
				try {
					Files.write(tmp, bytes);
					Files.move(tmp, abs, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
				} finally {
					Files.deleteIfExists(tmp);
				}
			} catch (IOException | RuntimeException e) {
				errors.add("cannot write " + path + ": " + (e instanceof IOException ? EditCommand.whyNot(p, (IOException) e) : e.getMessage()));
				bytes = null;
			}
		}
		boolean ok = bytes != null && errors.isEmpty();
		if (ok && same(p, opened)) {
			// saving over the opened file starts the session again from it
			base = bytes;
			accepted.clear();
			view = null;
			live = null;
			generation++;
		}
		Json a = answer(id).put2("written", ok).put2("ok", ok);
		a.put2("changes", changes).put2("warnings", warnings).put2("errors", errors);
		return a.json();
	}

	// ---------------------------------------------------------------------------------------------- the report

	/** The opened report with the accepted edit requests made again (their messages are not wanted again). */
	private Doc replay() throws IOException {
		Doc doc = new Doc(base, opened.getFileName().toString());
		for (List<Object> edits : accepted) new Engine().run(doc, edits);
		return doc;
	}

	/** The live copy: the opened report with the accepted edit requests made. */
	private Doc live() throws IOException {
		if (live == null) live = replay();
		return live;
	}

	/**
	 * The save of the report as edited so far, in memory: the bytes rptkit edit would write, with the save's change,
	 * warning and error lines added; null on an error. The save's work and the encoding change the live copy (a later
	 * edit on it would not be encoded again whole), so the copy is made again before the next edit.
	 */
	private byte[] saveNow(List<String> changes, List<String> warnings, List<String> errors, Path name) {
		Doc d;
		try {
			d = live();
		} catch (IOException | RuntimeException e) {
			live = null;
			errors.add("save: the report cannot be saved: " + e.getMessage());
			return null;
		}
		live = null;
		return EditCommand.save(d, changes, warnings, errors, name);
	}

	/**
	 * The report as edited so far. With no save hooks waiting, it is the live copy's model, which every edit reads again
	 * from the edited records. A save hook (a connection or link change) does work at the save that inspect shows, so then
	 * a copy is made and saved in memory, and read.
	 */
	/**
	 * Save hooks whose work inspect does not show: a session's view need not be saved for them. The guideline hook (every
	 * report has it) only detaches objects from guidelines, which inspect does not list; saving the whole session again
	 * for every inspect made a long session slower with each request.
	 */
	static final java.util.Set<String> INSPECT_SAME = java.util.Set.of("guidelines");

	private Report view() throws IOException {
		if (view != null) return view;
		if (accepted.isEmpty()) {
			view = ModelReader.read(Source.read(base), opened.getFileName().toString());
			return view;
		}
		Doc d = live();
		if (INSPECT_SAME.containsAll(d.saveHooks.keySet())) {
			view = d.model;
			return view;
		}
		List<String> c = new ArrayList<>(), w = new ArrayList<>(), e = new ArrayList<>();
		byte[] b = EditCommand.save(replay(), c, w, e, opened);
		view = b != null ? ModelReader.read(Source.read(b), opened.getFileName().toString()) : d.model;
		return view;
	}

	static boolean same(Path a, Path b) {
		try {
			if (Files.exists(a) && Files.exists(b)) return Files.isSameFile(a, b);
		} catch (IOException e) {
			// below
		}
		return a.toAbsolutePath().normalize().equals(b.toAbsolutePath().normalize());
	}

	// ---------------------------------------------------------------------------------------------- answers

	static final class Json extends LinkedHashMap<String, Object> {
		private static final long serialVersionUID = 1L;
		private final Map<String, String> raw = new LinkedHashMap<>();

		Json put2(String k, Object v) {
			put(k, v);
			return this;
		}

		void raw(String k, String json) {
			put(k, null);
			raw.put(k, json);
		}

		String json() {
			StringBuilder sb = new StringBuilder("{");
			boolean first = true;
			for (Map.Entry<String, Object> e : entrySet()) {
				if (!first) sb.append(',');
				first = false;
				JsonOut.str(sb, e.getKey());
				sb.append(':');
				sb.append(raw.containsKey(e.getKey()) ? raw.get(e.getKey()) : JsonOut.write(e.getValue()));
			}
			return sb.append('}').toString();
		}
	}

	static Json answer(Object id) {
		Json a = new Json();
		if (id != NO_ID) a.put("id", id);
		return a;
	}

	static String fail(Object id, String error) {
		return answer(id).put2("ok", false).put2("error", error).json();
	}

	static String messages(Object id, boolean ok, List<String> changes, List<String> warnings, List<String> errors) {
		return answer(id).put2("ok", ok).put2("changes", changes).put2("warnings", warnings).put2("errors", errors).json();
	}

	static String q(String s) {
		StringBuilder sb = new StringBuilder();
		JsonOut.str(sb, s);
		return sb.toString();
	}
}
