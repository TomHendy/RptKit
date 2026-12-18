package rptkit.core.edit;

import java.io.IOException;
import rptkit.core.Tslv;
import rptkit.core.model.Report;

/**
 * DataSource of a field object: the field it shows, set in place as the designer does when a field is dropped on a field
 * object. Only the 159's own reference changes; the object's name, place, font, border and every format record stay,
 * since all field objects carry the same format records whatever their type. The SDK refuses this ("Cannot change the
 * data source of field objects.").
 */
public final class FieldSourceHandlers {
	private FieldSourceHandlers() {}

	public static void register(Registry r) {
		r.objectProp(new Registry.ObjectProp() {
			@Override public boolean claims(Report.Obj o, Path p) { return p.is("DataSource") && p.key(0) == null; }

			@Override public void set(Edit e, Report.Obj o, Path p, Object v) throws EditError { show(e, o, v); }
		});
	}

	static void show(Edit e, Report.Obj o, Object v) throws EditError {
		if (o.tag != 159 || o.owner != null)
			throw new EditError(e.label() + ": DataSource is set on a field object" + (o.tag == 177 ? "; a BLOB field object's field is the designer's" : ""));
		if (!(v instanceof String) || ((String) v).trim().isEmpty())
			throw new EditError(e.label() + ": DataSource: the field to show, in formula form ({Table.Field}, {@Formula}, ...)");
		Report r = e.scope();
		NewObjects.FieldRef f;
		try {
			f = NewObjects.fieldOrNew(e, r, (String) v);
		} catch (EditError x) {
			throw new EditError(e.label() + ": " + x.getMessage());
		}
		if (f == null) throw new EditError(e.label() + ": no field " + v);
		if (f.valueType == 14) throw new EditError(e.label() + ": a BLOB field is shown by a BLOB field object: remove this one and add the field");
		if (f.kind == 2) ObjectAddHandlers.summaryPlace(e, r, f.index, o.section);
		if (f.kind == 4) NewObjects.groupNamePlace(e, r, o.section, f.group);
		String name = o.name;
		try {
			if (f.needsRecord) NewObjects.addSpecialRecord(e, f.specialCode);
			if (f.newDbField != null) {
				NewObjects.addDbField(e, e.scope(), f, false);
				NewDbFields.added(e, f.ref);
			}
			NewObjects.reload(e);
		} catch (IOException x) {
			throw new EditError(e.label() + ": " + x.getMessage());
		}
		Report.Obj now = Parts.object(e.scope(), name);
		Tslv.Record top = now.rec.src;
		Layered l = new Layered(top);
		if (java.util.Arrays.equals(l.own(0), f.own())) return;
		l.setOwn(0, f.own());
		l.commit();
		NewObjects.reload(e);
		if (f.kind == 1) ObjectAddHandlers.staleFormula(e, e.scope(), f.ref.substring(1));
	}
}
