package rptkit.core.edit;

import java.io.PrintStream;
import java.nio.file.Paths;
import rptkit.core.model.QeSession;
import rptkit.core.model.QeTree;
import rptkit.core.model.Report;

/** rptkit-core qecheck &lt;rpt&gt;...: reads each QESession as the edit model and writes it back; the bytes must not change. */
public final class QeCheck {
	private QeCheck() {}

	public static int run(String[] args, PrintStream out) {
		int bad = 0;
		for (int i = 1; i < args.length; i++) {
			try {
				Doc d = new Doc(Paths.get(args[i]));
				StringBuilder b = new StringBuilder();
				java.util.List<Report> scopes = new java.util.ArrayList<>();
				scopes.add(d.model);
				scopes.addAll(d.model.subreports);
				for (Report r : scopes) {
					QeSession q = QeSession.open(d.src.codec, r);
					if (q == null) { b.append(" [no qe]"); continue; }
					byte[] before = q.rec.body();
					int nok = 0, n = 0;
					for (QeSession.Ds ds : q.sources) {
						n++;
						if (!ds.ok) nok++;
						for (QeSession.Prop p : ds.logon) { n++; if (!p.ok) nok++; }
						for (QeSession.Prop p : ds.other) { n++; if (!p.ok) nok++; }
						for (QeSession.Table t : ds.tables) { n++; if (!t.ok) nok++; }
					}
					q.commit();
					byte[] after = q.rec.body();
					boolean same = java.util.Arrays.equals(before, after);
					if (!same && System.getenv("QE_DEBUG") != null) {
						int k = 0;
						while (k < before.length && k < after.length && before[k] == after[k]) k++;
						System.err.println("first difference at " + k + " of " + before.length + "/" + after.length + ": "
								+ QeTree.hex(java.util.Arrays.copyOfRange(before, Math.max(0, k - 16), Math.min(before.length, k + 16))) + " vs "
								+ QeTree.hex(java.util.Arrays.copyOfRange(after, Math.max(0, k - 16), Math.min(after.length, k + 16))));
					}
					b.append(" ").append(r.name == null ? "main" : r.name).append(":").append(same ? "same" : "DIFF").append(nok == 0 ? "" : " notok=" + nok + "/" + n)
							.append(" ds=").append(q.sources.size()).append(" links=").append(q.links().size());
					if (!same || nok > 0) bad++;
				}
				out.println(args[i] + b);
			} catch (Exception e) {
				out.println(args[i] + " ERROR " + e);
				bad++;
			}
		}
		return bad == 0 ? 0 : 1;
	}
}
