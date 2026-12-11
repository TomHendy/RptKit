package rptkit.core.edit;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.List;

/**
 * rptkit-core edit &lt;in.rpt&gt; &lt;edits.json|-&gt; &lt;out.rpt&gt;: RptKit's edit without the runtime. The same edit
 * format, targets, paths, values and messages; one line per change, then warning: and error: lines, then
 * "N change(s), W warning(s), E error(s): out.rpt" (or ": nothing written"). Exit 0 done, 3 done with warnings,
 * 1 errors (nothing written), 2 bad arguments. The output is written to a temporary file beside it and moved into
 * place, so a failed write leaves no partial file.
 */
public final class EditCommand {
	private EditCommand() {}

	public static int run(String[] args, PrintStream out) {
		if (args.length != 4) {
			System.err.println("usage: rptkit edit <report.rpt> <edits.json|-> <out.rpt>");
			return 2;
		}
		Path in = Paths.get(args[1]), outFile = Paths.get(args[3]);
		// the input is never written over: the output must be another file
		try {
			boolean same = Files.exists(outFile) && Files.exists(in) ? Files.isSameFile(in, outFile)
					: in.toAbsolutePath().normalize().equals(outFile.toAbsolutePath().normalize());
			if (same) {
				System.err.println("rptkit edit: the output must be another file than the input (" + args[3] + ")");
				return 2;
			}
		} catch (IOException e) {
			System.err.println("rptkit edit: " + e.getMessage());
			return 2;
		}
		String text;
		try {
			text = args[2].equals("-") ? new String(System.in.readAllBytes(), StandardCharsets.UTF_8)
					: new String(Files.readAllBytes(Paths.get(args[2])), StandardCharsets.UTF_8);
		} catch (IOException e) {
			System.err.println("error: cannot read the edits: " + args[2]);
			return 2;
		}
		List<Object> edits;
		try {
			edits = Engine.editList(JsonIn.parse(text));
		} catch (IllegalArgumentException | EditError e) {
			out.println("error: " + e.getMessage());
			out.println("0 change(s), 0 warning(s), 1 error(s): nothing written");
			return 1;
		}
		Doc doc;
		try {
			doc = new Doc(in);
		} catch (java.nio.file.NoSuchFileException e) {
			out.println("error: no such file: " + args[1]);
			out.println("0 change(s), 0 warning(s), 1 error(s): nothing written");
			return 1;
		} catch (IOException | RuntimeException e) {
			out.println("error: " + args[1] + ": " + e.getMessage());
			out.println("0 change(s), 0 warning(s), 1 error(s): nothing written");
			return 1;
		}
		Engine eng = new Engine();
		eng.run(doc, edits);
		byte[] bytes = eng.errors.isEmpty() ? save(doc, eng.changes, eng.warnings, eng.errors, outFile) : null;
		for (String c : eng.changes) out.println(c);
		for (String w : eng.warnings) out.println("warning: " + w);
		for (String e : eng.errors) out.println("error: " + e);
		String head = eng.changes.size() + " change(s), " + eng.warnings.size() + " warning(s), " + eng.errors.size() + " error(s): ";
		if (!eng.errors.isEmpty()) {
			out.println(head + "nothing written");
			return 1;
		}
		try {
			Path abs = outFile.toAbsolutePath();
			Path dir = abs.getParent();
			Path tmp = newFile(dir);
			try {
				Files.write(tmp, bytes);
				Files.move(tmp, abs, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
			} finally {
				Files.deleteIfExists(tmp);
			}
		} catch (IOException e) {
			out.println("error: cannot write " + args[3] + ": " + whyNot(outFile, e));
			out.println(head.replace(eng.errors.size() + " error(s)", (eng.errors.size() + 1) + " error(s)") + "nothing written");
			return 1;
		}
		out.println(head + args[3]);
		return eng.warnings.isEmpty() ? 0 : 3;
	}

	/**
	 * The save, after the edits: the save hooks, the save checks, the encoding and the read-back. Adds the save's change,
	 * warning and error lines; returns the file's bytes, or null when there is an error (nothing is to be written). Used by
	 * edit and by the session (rptkit.core.cli.Serve).
	 */
	public static byte[] save(Doc doc, List<String> changes, List<String> warnings, List<String> errors, Path name) {
		for (Doc.SaveHook h : new java.util.ArrayList<>(doc.saveHooks.values())) {
			try {
				h.run(doc, changes, warnings, errors);
			} catch (RuntimeException e) {
				errors.add("save: the report cannot be saved: " + e);
				if (System.getenv("RPT_DEBUG") != null) e.printStackTrace();
			}
		}
		if (!errors.isEmpty()) return null;
		try {
			MissingValues.atSave(doc);
			SaveChecks.run(doc);
			if (SdkSave.applies(doc)) SdkSave.run(doc);
			byte[] bytes = doc.encode();
			warnings.addAll(doc.saveWarnings);
			// the output must read back
			SaveChecks.textFormulas(doc.opened, check(bytes, name), errors);
			return errors.isEmpty() ? bytes : null;
		} catch (IOException | RuntimeException e) {
			errors.add("save: the report cannot be saved: " + e.getMessage());
			if (System.getenv("RPT_DEBUG") != null) e.printStackTrace();
			return null;
		}
	}

	/**
	 * A new, empty file in the folder, for the output to be written to and moved into place. It is made as any new file is
	 * (its permissions from the umask, as the runtime-based rptkit's output), not private as Files.createTempFile makes it.
	 */
	public static Path newFile(Path dir) throws IOException {
		if (dir == null) dir = Paths.get("").toAbsolutePath();
		if (!Files.isDirectory(dir)) throw new java.nio.file.NoSuchFileException(dir.toString(), null, "no such folder");
		return java.io.File.createTempFile(".rptkit-", ".tmp", dir.toFile()).toPath();
	}

	/** Why a file cannot be written, in a few words. */
	public static String whyNot(Path file, IOException e) {
		Path dir = file.toAbsolutePath().getParent();
		if (dir != null && !Files.isDirectory(dir)) return "no such folder: " + dir;
		if (e instanceof java.nio.file.AccessDeniedException) return "permission denied";
		return e.getMessage() == null ? e.toString() : e.getMessage();
	}

	/** The encoded file must decode and read as a model again. */
	static rptkit.core.model.Report check(byte[] bytes, Path name) throws IOException {
		rptkit.core.model.Source s = rptkit.core.model.Source.read(bytes);
		s.verify();
		return rptkit.core.model.ModelReader.read(s, name.getFileName().toString());
	}
}
