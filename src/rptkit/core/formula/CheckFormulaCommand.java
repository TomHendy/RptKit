package rptkit.core.formula;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The checkformula command.
 *
 * <pre>
 * checkformula &lt;text | @file | -&gt; [symbols.json] [--basic] [--context formula|condition|selection|customfunction]
 * checkformula --batch &lt;cases.jsonl | -&gt;
 * </pre>
 *
 * Prints the result as JSON: ok (no errors and no warnings), type, errors, warnings (each with
 * code, message, offset, length, line, column, at) and references. Exit code 0 when ok, 3 with
 * warnings only (names the symbols do not know, which the runtime rejects too), 1 with errors, 2
 * for wrong arguments.
 *
 * In batch mode each input line is a JSON object with "text" and optionally "syntax" (Crystal,
 * Basic), "context", "symbols" (an object, or a path to a symbols file) and "id"; each output
 * line is the result with the id. A line that cannot be read, or whose symbols cannot be, gives
 * {"id", "ok": false, "failed": reason} and the batch goes on. Exit code 0, or 2 when the input
 * cannot be opened.
 *
 * The check runs on a thread with a large stack, so deeply nested formulas are checked rather
 * than overflowing it; past that, the runtime's stack overflow message is the error.
 */
public final class CheckFormulaCommand {

    private CheckFormulaCommand() {
    }

    public static int run(String[] args, PrintStream out, PrintStream err) {
        int[] code = {2};
        Thread t = new Thread(null, () -> code[0] = runHere(args, out, err), "checkformula", 1L << 29);
        t.start();
        try {
            t.join();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return code[0];
    }

    private static int runHere(String[] args, PrintStream out, PrintStream err) {
        try {
            if (args.length >= 1 && args[0].equals("--batch")) {
                if (args.length != 2) return usage(err);
                return batch(args[1], out);
            }
            String text = null, symbolsPath = null;
            FormulaChecker.Syntax syntax = FormulaChecker.Syntax.CRYSTAL;
            FormulaChecker.Context ctx = FormulaChecker.Context.FORMULA;
            for (int i = 0; i < args.length; i++) {
                String a = args[i];
                if (a.equals("--basic")) syntax = FormulaChecker.Syntax.BASIC;
                else if (a.equals("--crystal")) syntax = FormulaChecker.Syntax.CRYSTAL;
                else if (a.equals("--context") && i + 1 < args.length) {
                    ctx = context(args[++i]);
                    if (ctx == null) return usage(err);
                } else if (text == null) text = a;
                else if (symbolsPath == null) symbolsPath = a;
                else return usage(err);
            }
            if (text == null) return usage(err);
            if (text.equals("-")) text = read(System.in);
            else if (text.startsWith("@")) text = new String(Files.readAllBytes(Paths.get(text.substring(1))), StandardCharsets.UTF_8);
            Symbols sym = symbolsPath == null ? null
                    : Symbols.fromJson(new String(Files.readAllBytes(Paths.get(symbolsPath)), StandardCharsets.UTF_8));
            FormulaChecker.Result r = FormulaChecker.check(text, syntax, ctx, sym);
            out.println(r.toJson());
            return !r.errors().isEmpty() ? 1 : r.warnings().isEmpty() ? 0 : 3;
        } catch (IOException | IllegalArgumentException e) {
            err.println("checkformula: " + e.getMessage());
            return 2;
        }
    }

    static FormulaChecker.Context context(String s) {
        switch (s.toLowerCase(java.util.Locale.ROOT).replace("_", "").replace("-", "")) {
            case "formula": return FormulaChecker.Context.FORMULA;
            case "condition": return FormulaChecker.Context.CONDITION;
            case "selection": return FormulaChecker.Context.SELECTION;
            case "customfunction": return FormulaChecker.Context.CUSTOM_FUNCTION;
            default: return null;
        }
    }

    private static int batch(String path, PrintStream out) throws IOException {
        BufferedReader in = path.equals("-")
                ? new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8))
                : Files.newBufferedReader(Paths.get(path), StandardCharsets.UTF_8);
        Path base = path.equals("-") ? Paths.get(".") : Paths.get(path).toAbsolutePath().getParent();
        Map<String, Symbols> cache = new HashMap<>();
        String line;
        int number = 0;
        while ((line = in.readLine()) != null) {
            number++;
            if (line.trim().isEmpty()) continue;
            Map<String, Object> m = new LinkedHashMap<>();
            try {
                one(line, base, cache, m);
            } catch (IOException | RuntimeException e) {
                if (!m.containsKey("id")) m.put("line", number);
                m.put("ok", false);
                m.put("failed", e instanceof java.nio.file.NoSuchFileException ? "no such file: " + e.getMessage()
                        : String.valueOf(e.getMessage()));
            }
            out.println(Json.write(m));
        }
        return 0;
    }

    /** One case of a batch: its result into m. */
    private static void one(String line, Path base, Map<String, Symbols> cache, Map<String, Object> m) throws IOException {
        {
            Object parsed = Json.parse(line);
            if (!(parsed instanceof Map)) throw new IllegalArgumentException("a case must be a JSON object");
            Map<?, ?> c = (Map<?, ?>) parsed;
            if (c.containsKey("id")) m.put("id", c.get("id"));
            if (!(c.get("text") instanceof String)) throw new IllegalArgumentException("a case needs a \"text\"");
            String text = String.valueOf(c.get("text"));
            FormulaChecker.Syntax syntax = "basic".equalsIgnoreCase(String.valueOf(c.get("syntax")))
                    ? FormulaChecker.Syntax.BASIC : FormulaChecker.Syntax.CRYSTAL;
            FormulaChecker.Context ctx = c.get("context") == null ? FormulaChecker.Context.FORMULA
                    : context(String.valueOf(c.get("context")));
            if (ctx == null) ctx = FormulaChecker.Context.FORMULA;
            Object s = c.get("symbols");
            Symbols sym = null;
            if (s instanceof Map) sym = Symbols.fromJson(Json.write(s));
            else if (s instanceof String) {
                Path p = base.resolve((String) s);
                String k = p.toString();
                sym = cache.get(k);
                if (sym == null) {
                    sym = Symbols.fromJson(new String(Files.readAllBytes(p), StandardCharsets.UTF_8));
                    cache.put(k, sym);
                }
            }
            try {
                m.putAll(FormulaChecker.check(text, syntax, ctx, sym).toMap());
            } catch (RuntimeException e) {
                m.put("ok", false);
                m.put("crash", String.valueOf(e));
            }
        }
    }

    private static String read(InputStream in) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) b.write(buf, 0, n);
        return new String(b.toByteArray(), StandardCharsets.UTF_8);
    }

    private static int usage(PrintStream err) {
        err.println("usage: checkformula <text | @file | -> [symbols.json] [--basic] "
                + "[--context formula|condition|selection|customfunction]");
        err.println("       checkformula --batch <cases.jsonl | ->");
        return 2;
    }
}
