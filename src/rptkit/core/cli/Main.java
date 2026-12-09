package rptkit.core.cli;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import rptkit.core.CoreMain;
import rptkit.core.edit.EditCommand;
import rptkit.core.edit.JsonIn;
import rptkit.core.edit.NewReport;
import rptkit.core.model.ModelReader;
import rptkit.core.model.Report;

/**
 * The rptkit command line: inspect, edit, new and serve, and the commands that look inside the file (checkformula,
 * check, records, ...). Everything runs on RptKit's own code; nothing needs the Crystal Reports runtime or a database.
 */
public final class Main {
	private Main() {}

	static final String USAGE = "usage: rptkit inspect <report.rpt> [<target> [<depth>]]   the report, or one part of it, as JSON\n"
			+ "       rptkit edit <report.rpt> <edits.json|-> <out.rpt>   make a list of edits and save\n"
			+ "       rptkit serve                                       a session: JSON requests on stdin, one per line\n"
			+ "       rptkit new <out.rpt>                               save a new, blank report\n"
			+ "       rptkit checkformula <text|@file|-> [symbols.json]   check a formula before an edit sets it\n"
			+ "       rptkit checkformulas <report.rpt>... [--all]        check every formula of a report\n"
			+ "       rptkit version\n"
			+ "Targets, edits and the session protocol are described in API.md.";

	static final String MORE = "Commands that look inside the file: inspect-all, check, saveddata, streams, records, info, dump, decrypt,\n"
			+ "roundtrip, get, put (API.md, \"Looking inside the file\").";

	/** The commands CoreMain runs as they are. */
	static final Set<String> CORE_COMMANDS = new HashSet<>(Arrays.asList("inspect-all", "streams", "records", "check", "checkformula",
			"checkformulas", "saveddata", "info", "dump", "decrypt", "roundtrip", "get", "put"));

	public static void main(String[] args) {
		PrintStream out = new PrintStream(new FileOutputStream(FileDescriptor.out), true, StandardCharsets.UTF_8);
		int rc;
		try {
			rc = run(args, out);
		} catch (OutOfMemoryError e) {
			System.err.println("error: out of memory; give Java more with JAVA_TOOL_OPTIONS=-Xmx<size>");
			rc = 1;
		}
		out.flush();
		System.exit(rc);
	}

	static int run(String[] args, PrintStream out) {
		if (args.length == 0) {
			System.err.println(USAGE);
			return 2;
		}
		String cmd = args[0];
		if (CORE_COMMANDS.contains(cmd)) {
			CoreMain.main(args);
			return 0; // CoreMain exits with its own code
		}
		switch (cmd) {
		case "inspect":
			return inspect(args, out);
		case "edit":
			return edit(args, out);
		case "new":
			return newReport(args);
		case "serve":
			if (args.length != 1) return usage("wrong number of arguments");
			try {
				return new Serve(out).run();
			} catch (IOException e) {
				System.err.println("error: " + e.getMessage());
				return 1;
			}
		case "pdf":
			System.err.println("rptkit: there is no pdf command: RptKit never reads the database or draws a report. "
					+ "Check a change with inspect; see it in the Crystal Reports designer or on the server.");
			return 2;
		case "version":
			out.println("rptkit " + version());
			return 0;
		case "help":
		case "-h":
		case "--help":
			System.err.println(USAGE);
			System.err.println(MORE);
			return 0;
		default:
			System.err.println("rptkit: unknown command " + cmd);
			System.err.println(USAGE);
			return 2;
		}
	}

	static int usage(String why) {
		System.err.println("rptkit: " + why);
		System.err.println(USAGE);
		return 2;
	}

	static String version() {
		String v = Main.class.getPackage() == null ? null : Main.class.getPackage().getImplementationVersion();
		return v == null ? "dev" : v;
	}

	/** True for the start of a file that is an OLE compound file (every .rpt is one). */
	static boolean ole(Path p) {
		byte[] m = {(byte) 0xd0, (byte) 0xcf, 0x11, (byte) 0xe0, (byte) 0xa1, (byte) 0xb1, 0x1a, (byte) 0xe1};
		try (java.io.InputStream in = Files.newInputStream(p)) {
			byte[] b = in.readNBytes(8);
			return Arrays.equals(b, m);
		} catch (IOException e) {
			return false;
		}
	}

	// ---------------------------------------------------------------------------------------------- inspect

	static int inspect(String[] args, PrintStream out) {
		if (args.length < 2 || args.length > 4) return usage("wrong number of arguments");
		int depth = 3;
		if (args.length == 4) {
			try {
				depth = Integer.parseInt(args[3].trim());
			} catch (NumberFormatException e) {
				return usage("depth is a number, not " + args[3]);
			}
		}
		Path file = Paths.get(args[1]);
		if (!Files.isRegularFile(file)) {
			System.err.println("error: no such report: " + args[1]);
			return 1;
		}
		if (!ole(file)) {
			System.err.println("error: " + args[1] + " is not a report (not an OLE compound file, as every .rpt is)");
			return 1;
		}
		Report r;
		try {
			r = ModelReader.read(file);
		} catch (NoSuchFileException e) {
			System.err.println("error: no such report: " + args[1]);
			return 1;
		} catch (IOException | RuntimeException e) {
			System.err.println("error: RptKit cannot read " + args[1] + " (" + e.getMessage() + ")");
			return 1;
		}
		Targets.Result res = Targets.resolve(r, args.length > 2 ? args[2] : null);
		if (res.unreadable != null) {
			System.err.println("error: inspect " + args[2] + ": " + res.unreadable);
			return 1;
		}
		if (res.error != null) {
			System.err.println("error: " + res.error);
			return 1;
		}
		if (res.partial != null) {
			String t = args.length > 2 && !args[2].isEmpty() ? "inspect " + args[2] : "the outline";
			System.err.println("note: " + t + ": " + res.partial);
		}
		if (depth <= 0 && res.value instanceof rptkit.core.Json.Obj && ((rptkit.core.Json.Obj) res.value).label != null) {
			out.println(((rptkit.core.Json.Obj) res.value).label); // a label alone, bare
		} else {
			out.println(JsonOut.pretty(res.value, depth));
		}
		return 0;
	}

	// ---------------------------------------------------------------------------------------------- edit

	static int edit(String[] args, PrintStream out) {
		if (args.length != 4) return usage("wrong number of arguments");
		Path in = Paths.get(args[1]);
		byte[] editsText = null;
		if (args[2].equals("-")) {
			try {
				editsText = System.in.readAllBytes();
			} catch (IOException e) {
				System.err.println("error: cannot read the edits: " + e.getMessage());
				return 1;
			}
			System.setIn(new ByteArrayInputStream(editsText));
		} else if (Files.isRegularFile(Paths.get(args[2]))) {
			try {
				editsText = Files.readAllBytes(Paths.get(args[2]));
			} catch (IOException e) {
				editsText = null; // EditCommand says so
			}
		}
		// a missing report, or edits that are not JSON, are one error line on standard error
		if (!Files.isRegularFile(in)) {
			System.err.println("error: no such report: " + args[1]);
			return 1;
		}
		if (editsText != null) {
			try {
				JsonIn.parse(new String(editsText, StandardCharsets.UTF_8));
			} catch (IllegalArgumentException e) {
				System.err.println("error: " + e.getMessage());
				return 1;
			}
		}
		if (!ole(in)) {
			System.err.println("error: " + args[1] + " is not a report (not an OLE compound file, as every .rpt is)");
			return 1;
		}
		// EditCommand never writes over its input: to save over the report, it writes beside it and the file is moved
		boolean over = Serve.same(in, Paths.get(args[3]));
		Path tmp = null;
		String dst = args[3];
		if (over) {
			Path abs = in.toAbsolutePath();
			tmp = abs.resolveSibling(".rptkit-edit-" + Long.toHexString(System.nanoTime()) + ".rpt");
			dst = tmp.toString();
		}
		ByteArrayOutputStream buf = new ByteArrayOutputStream();
		PrintStream bp = new PrintStream(buf, true, StandardCharsets.UTF_8);
		int rc = EditCommand.run(new String[] {"edit", args[1], args[2], dst}, bp);
		bp.flush();
		String text = buf.toString(StandardCharsets.UTF_8);
		if (tmp != null) {
			try {
				if ((rc == 0 || rc == 3) && Files.exists(tmp)) Files.move(tmp, in.toAbsolutePath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
				Files.deleteIfExists(tmp);
				text = text.replace(dst, args[3]);
			} catch (IOException e) {
				out.print(text);
				System.err.println("error: cannot write " + args[3] + ": " + e.getMessage());
				return 1;
			}
		}
		out.print(text);
		return rc;
	}

	// ---------------------------------------------------------------------------------------------- new

	static int newReport(String[] args) {
		if (args.length != 2) return usage("wrong number of arguments");
		Path p = Paths.get(args[1]);
		if (Files.exists(p)) {
			System.err.println("error: " + args[1] + " already exists");
			return 1;
		}
		try {
			byte[] b = NewReport.build();
			rptkit.core.model.Source.read(b).verify();
			Path tmp = p.toAbsolutePath().resolveSibling("." + p.getFileName() + ".tmp");
			Files.write(tmp, b);
			Files.move(tmp, p.toAbsolutePath());
			return 0;
		} catch (IOException | RuntimeException e) {
			System.err.println("error: cannot write " + args[1] + ": " + e.getMessage());
			return 1;
		}
	}
}
