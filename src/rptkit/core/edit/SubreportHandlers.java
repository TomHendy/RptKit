package rptkit.core.edit;

import java.util.LinkedHashMap;
import java.util.Map;
import rptkit.core.model.Report;

/**
 * A subreport object's own settings: EnableOnDemand, OnDemandCaption, PreviewTabCaption, SuppressBlankSubreport and its
 * condition formulas SubreportObjectConditionFormulas[OnDemandCaption] and [PreviewTabCaption].
 *
 * 163 own (oracle probes o1..o7 on CustomerEquipmentCard's Subreport1): s32 subdocument number, u16 1, u16 on demand,
 * two condition formula slots (on-demand caption: "-onDemandSubreportCaption-N", preview tab caption:
 * "-subreportTabText-N", both strings), u16 suppress blank subreport, str on-demand caption, str preview tab caption.
 * Each set changes only its own field.
 */
public final class SubreportHandlers {
	private SubreportHandlers() {}

	static final Map<String, ConditionHandlers.Slot> SLOTS = new LinkedHashMap<>();

	static {
		SLOTS.put("OnDemandCaption", new ConditionHandlers.Slot(163, 0, "onDemandSubreportCaption", ConditionHandlers.S));
		SLOTS.put("PreviewTabCaption", new ConditionHandlers.Slot(163, 1, "subreportTabText", ConditionHandlers.S));
	}

	public static void register(Registry r) {
		r.objectProp(new Registry.ObjectProp() {
			@Override public boolean claims(Report.Obj o, Path p) {
				if (o.tag != 163 || p.size() != 1) return false;
				if (p.key(0) != null) return p.name(0).equalsIgnoreCase("SubreportObjectConditionFormulas");
				switch (p.name(0)) {
				case "EnableOnDemand": case "OnDemandCaption": case "PreviewTabCaption": case "SuppressBlankSubreport": return true;
				default: return false;
				}
			}

			@Override public void set(Edit e, Report.Obj o, Path p, Object v) throws EditError {
				if (p.key(0) != null) {
					ConditionHandlers.Slot s = ConditionHandlers.find(e, SLOTS, p);
					ConditionHandlers.setSlot(e, o.rec, s, p, v, 8, 2);
					return;
				}
				Layered l = new Layered(o.rec.src);
				byte[] b = Bytes.copy(l.own(0));
				int q = 8;
				for (int i = 0; i < 2; i++) q += Bytes.strSize(b, q) + 3;
				// the designer's record ends after the suppress flag; the runtime writes the two captions (empty) after it
				if (b.length < q + 2 + 10) b = Bytes.cat(java.util.Arrays.copyOf(b, q + 2), Bytes.str(""), Bytes.str(""));
				switch (p.name(0)) {
				case "EnableOnDemand": Bytes.put16(b, 6, Val.bool(p, v) ? 1 : 0); break;
				case "SuppressBlankSubreport": Bytes.put16(b, q, Val.bool(p, v) ? 1 : 0); break;
				case "OnDemandCaption": b = Bytes.setStr(b, q + 2, text(p, v)); break;
				case "PreviewTabCaption": b = Bytes.setStr(b, q + 2 + Bytes.strSize(b, q + 2), text(p, v)); break;
				default: throw new EditError(e.label() + ": " + p + " cannot be set");
				}
				l.setOwn(0, b);
				l.commit();
			}
		});
	}

	static String text(Path p, Object v) throws EditError {
		String t = v == null ? "" : Val.text(p, v);
		return t == null ? "" : t;
	}
}
