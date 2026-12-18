package rptkit.core.edit;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import rptkit.core.Cfb;
import rptkit.core.Tslv;
import rptkit.core.model.Report;

/**
 * The runtime numbers a scope's "Embedding N" storages (the images of pictures and of Flash objects) again at every save:
 * 1, 2, ... in the order their OLE references (189 records) come in the scope's Contents (probe f4: a Flash object put in
 * a page header whose records come before the report header's picture takes 1, the picture 2; f15: removing it moves
 * them down again). Every scope of the 1,106 corpus files with two or more embeddings is numbered so. Called by the edits
 * that add, copy or remove such an object, or move a section.
 */
final class EmbeddingOrder {
	private EmbeddingOrder() {}

	static void changed(Edit e) {
		e.doc.saveHooks.put("embeddings", EmbeddingOrder::save);
	}

	static void save(Doc doc, List<String> changes, List<String> warnings, List<String> errors) {
		// the SDK keeps the numbers (oracle: exact/m rmpicture, Embedding 49 stays when 50 goes)
		if (SdkSave.applies(doc)) return;
		List<Report> all = new ArrayList<>();
		all.add(doc.model);
		all.addAll(doc.model.subreports);
		for (Report r : all) {
			try {
				renumber(doc, r);
			} catch (IOException | RuntimeException x) {
				errors.add("save: " + x.getMessage());
			}
		}
	}

	static final class Saved {
		byte[] clsid;
		final List<Object[]> streams = new ArrayList<>(); // name, data
	}

	static void renumber(Doc doc, Report r) throws IOException {
		Records rs = doc.contents(r);
		rptkit.core.Report codec = doc.src.codec;
		String st = r.storage, prefix = st.isEmpty() ? "" : st + "/";
		List<Tslv.Record> refs = new ArrayList<>();
		for (Tslv.Record x : rs.list()) if (x.tag() == 189 && x.length() >= 4) refs.add(x);
		boolean in = true;
		for (int i = 0; i < refs.size(); i++) if (Bytes.s32(refs.get(i).body(), 0) != i + 1) in = false;
		if (in) return;
		// every referenced storage, as it is
		Map<Integer, Saved> saved = new LinkedHashMap<>();
		for (Tslv.Record x : refs) {
			int n = Bytes.s32(x.body(), 0);
			if (saved.containsKey(n)) return; // two references to one image: not a layout the runtime writes; left alone
			Cfb.Entry s = codec.cfb.find(prefix + "Embedding " + n);
			if (s == null || !s.isStorage()) return;
			Saved v = new Saved();
			v.clsid = s.clsid.clone();
			for (Cfb.Entry c : codec.cfb.children(s)) if (c.isStream()) v.streams.add(new Object[] {c.name, c.data.clone()});
			saved.put(n, v);
		}
		for (Integer n : saved.keySet()) {
			String path = prefix + "Embedding " + n;
			codec.cfb.remove(path);
			codec.parts.removeIf(p -> p.path().startsWith(path + "/"));
		}
		for (int i = 0; i < refs.size(); i++) {
			Tslv.Record x = refs.get(i);
			int n = Bytes.s32(x.body(), 0);
			Saved v = saved.get(n);
			String name = "Embedding " + (i + 1);
			Cfb.Entry s = codec.cfb.find(prefix + name);
			if (s != null) throw new IOException("Embedding " + (i + 1) + " is there twice");
			s = codec.cfb.addStorage(st, name);
			s.clsid = v.clsid;
			for (Object[] c : v.streams) codec.addPart(codec.cfb.addStream(prefix + name, (String) c[0], (byte[]) c[1]));
			byte[] b = x.body();
			Bytes.put32(b, 0, i + 1);
			x.setBody(b);
		}
		rs.changed();
		doc.src.rescan();
	}
}
