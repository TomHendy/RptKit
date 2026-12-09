package rptkit.core.edit;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import rptkit.core.Tslv;

/**
 * The flat record list of one decoded stream (a Contents), with group extents: an opening record and the zero-length
 * record that closes it, found with the codec's own pair table. Records are inserted and removed as whole groups.
 */
public final class Records {
	public final Tslv.Stream stream;
	private final String base;
	private Map<Tslv.Record, Integer> closeOf; // opening record -> index of its closing record

	public Records(Tslv.Stream stream, String base) {
		this.stream = stream;
		this.base = base;
	}

	public List<Tslv.Record> list() { return stream.records; }

	private void index() {
		if (closeOf != null) return;
		closeOf = new IdentityHashMap<>();
		Map<Tslv.Record, Integer> pos = new IdentityHashMap<>();
		for (int i = 0; i < stream.records.size(); i++) pos.put(stream.records.get(i), i);
		walk(stream.tree(base), pos);
	}

	private void walk(List<Tslv.Node> nodes, Map<Tslv.Record, Integer> pos) {
		for (Tslv.Node n : nodes) {
			if (n.close != null) closeOf.put(n.open, pos.get(n.close));
			if (n.children != null) walk(n.children, pos);
		}
	}

	/** Must be called after the list changed. */
	public void changed() { closeOf = null; }

	public int indexOf(Tslv.Record r) {
		List<Tslv.Record> l = stream.records;
		for (int i = 0; i < l.size(); i++) if (l.get(i) == r) return i;
		return -1;
	}

	/** The index of the last record of r's group (its closing record), or r's own index for a leaf. */
	public int end(Tslv.Record r) {
		index();
		Integer c = closeOf.get(r);
		return c != null ? c : indexOf(r);
	}

	/** r's group, its opening record to its closing record. */
	public List<Tslv.Record> group(Tslv.Record r) {
		int a = indexOf(r), b = end(r);
		return new ArrayList<>(stream.records.subList(a, b + 1));
	}

	public void insert(int at, List<Tslv.Record> recs) {
		stream.records.addAll(at, recs);
		changed();
	}

	/** Removes r's whole group. */
	public void removeGroup(Tslv.Record r) {
		int a = indexOf(r), b = end(r);
		stream.records.subList(a, b + 1).clear();
		changed();
	}

	/** A copy of a record (same header form and body). */
	public static Tslv.Record copy(Tslv.Record r) {
		byte[] b = r.toBytes();
		return Tslv.parse(b, 0, b.length);
	}

	public static List<Tslv.Record> copy(List<Tslv.Record> rs) {
		List<Tslv.Record> out = new ArrayList<>();
		for (Tslv.Record r : rs) out.add(copy(r));
		return out;
	}
}
