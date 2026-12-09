package rptkit.core.edit;

import java.io.File;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import rptkit.core.model.Report;

/**
 * Where edit handlers are found. Each feature registers its handlers from its own class: any top-level class of this
 * package whose name ends in "Handlers" and that has a {@code static void register(Registry r)} is called once, in
 * name order, so a new feature is a new file and no shared line changes.
 *
 * Handlers:
 * - by verb and target kind ("set"/"add"/"remove" x "object", "section", "formula", ...): {@link Verb};
 * - for "set object", by property path: {@link ObjectProp}, tried in registration order (the first that claims the
 *   path wins), so object kinds can add their own properties (pictures, subreports, charts ...).
 */
public final class Registry {
	/** One edit: set/add/remove on a target kind. */
	public interface Verb {
		void run(Edit e) throws EditError;
	}

	/** One property path of a report object. */
	public interface ObjectProp {
		/** True when this handler sets the path on this object (then {@link #set} is called). */
		boolean claims(Report.Obj o, Path p);

		void set(Edit e, Report.Obj o, Path p, Object value) throws EditError;
	}

	/** One property path of a section or area ("Format.EnableSuppress", "Height", ...). */
	public interface PartProp {
		boolean claims(String kind, Path p); // kind "section" or "area"

		void set(Edit e, Object part, Path p, Object value) throws EditError; // part: Report.Section or Report.Area
	}

	/** Work a feature does when a report is opened for editing, before the first edit (a snapshot, a save hook). */
	public interface OpenHook {
		void opened(Doc doc);
	}

	private final Map<String, Verb> verbs = new LinkedHashMap<>();
	final List<OpenHook> openHooks = new ArrayList<>();

	public void onOpen(OpenHook h) { openHooks.add(h); }

	/** Runs the open hooks on a report about to be edited. */
	public void opened(Doc doc) { for (OpenHook h : openHooks) h.opened(doc); }
	final List<ObjectProp> objectProps = new ArrayList<>();
	final List<PartProp> partProps = new ArrayList<>();

	/** Registers the one handler of a verb on a kind of target; a second one for the same pair is a programming error. */
	public void verb(String verb, String kind, Verb h) {
		if (verbs.putIfAbsent(verb + " " + kind, h) != null) throw new IllegalStateException("edit handler registered twice: " + verb + " " + kind);
	}

	public Verb verb(String verb, String kind) { return verbs.get(verb + " " + kind); }

	public void objectProp(ObjectProp p) { objectProps.add(p); }

	public void partProp(PartProp p) { partProps.add(p); }

	public ObjectProp objectProp(Report.Obj o, Path p) {
		for (ObjectProp h : objectProps) if (h.claims(o, p)) return h;
		return null;
	}

	public PartProp partProp(String kind, Path p) {
		for (PartProp h : partProps) if (h.claims(kind, p)) return h;
		return null;
	}

	private static Registry instance;

	public static synchronized Registry get() {
		if (instance == null) {
			Registry r = new Registry();
			for (String cls : handlerClasses()) {
				try {
					Class.forName("rptkit.core.edit." + cls).getMethod("register", Registry.class).invoke(null, r);
				} catch (ReflectiveOperationException e) {
					throw new IllegalStateException("handler class " + cls + ": " + e, e);
				}
			}
			instance = r;
		}
		return instance;
	}

	/** The handler classes of this package: from the class directory or the jar the package was loaded from. */
	static List<String> handlerClasses() {
		List<String> out = new ArrayList<>();
		try {
			URL u = Registry.class.getProtectionDomain().getCodeSource().getLocation();
			File f = new File(u.toURI());
			if (f.isDirectory()) {
				File[] fs = new File(f, "rptkit/core/edit").listFiles();
				if (fs != null) for (File x : fs) add(out, x.getName());
			} else {
				try (JarFile j = new JarFile(f)) {
					for (JarEntry e : Collections.list(j.entries())) {
						String n = e.getName();
						if (n.startsWith("rptkit/core/edit/") && n.indexOf('/', 17) < 0) add(out, n.substring(17));
					}
				}
			}
		} catch (Exception e) {
			throw new IllegalStateException("cannot list the edit handlers: " + e, e);
		}
		Collections.sort(out);
		return out;
	}

	private static void add(List<String> out, String file) {
		if (file.endsWith("Handlers.class") && file.indexOf('$') < 0) out.add(file.substring(0, file.length() - 6));
	}
}
