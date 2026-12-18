package rptkit.core.edit;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import rptkit.core.Tslv;
import rptkit.core.model.ModelReader;
import rptkit.core.model.Report;
import rptkit.core.model.Source;

/**
 * An opened report being edited: the codec's decoded streams (what is written), and the model read from them (what
 * targets resolve against). Handlers change the codec's records; {@link #reload} reads the model again.
 */
public final class Doc {
	public final Source src;
	public final String fileName;
	public Report model;
	private final Map<String, Records> contents = new HashMap<>();
	/** Saved data dropped by an edit (the warning is given once). */
	public boolean savedDataDropped;
	/** EnableSaveDataWithReport was turned off: the save leaves the saved data out. */
	public boolean discardData;
	public final List<String> saveWarnings = new ArrayList<>();
	/** The report as it was opened, for the rules on parameters without values (see {@link MissingValues}). */
	MissingValues.AtOpen atOpen = new MissingValues.AtOpen();
	/** The model as the report was opened. */
	Report opened;
	final long openedAt = System.currentTimeMillis();
	/** The condition formulas this session added (designer files: the SDK places them on save). */
	final java.util.Set<rptkit.core.Tslv.Record> newConditions = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());

	/** Work a feature does when the report is saved, after all the edits (as the runtime's save does). */
	public interface SaveHook {
		/** Adds its change, warning and error lines; an error means nothing is written. */
		void run(Doc doc, List<String> changes, List<String> warnings, List<String> errors);
	}

	/** Save hooks by name: a feature registers its hook once per report. */
	public final Map<String, SaveHook> saveHooks = new java.util.LinkedHashMap<>();
	/** A feature's own state for this report, by name. */
	public final Map<String, Object> state = new HashMap<>();

	public Doc(Path file) throws IOException {
		src = Source.open(file);
		src.verify();
		fileName = file.getFileName().toString();
		reload();
		opened = model;
		atOpen = MissingValues.open(this);
	}

	/** A report given as the file's bytes (a session keeps them in memory); fileName names it as a file would. */
	public Doc(byte[] file, String fileName) throws IOException {
		src = Source.read(file);
		src.verify();
		this.fileName = fileName;
		reload();
		opened = model;
		atOpen = MissingValues.open(this);
	}

	public void reload() throws IOException {
		model = ModelReader.read(src, fileName);
	}

	/** A scope: the main report (null or "") or a subreport by name (case ignored). */
	public Report scope(String sub) {
		if (sub == null || sub.isEmpty()) return model;
		for (Report r : model.subreports) if (r.name.equalsIgnoreCase(sub)) return r;
		return null;
	}

	/** The Contents records of a scope's storage. */
	public Records contents(Report scope) throws IOException {
		String st = scope.storage;
		Records r = contents.get(st);
		if (r == null) {
			Tslv.Stream s = src.contents(st);
			r = new Records(s, "Contents");
			contents.put(st, r);
		}
		return r;
	}

	/** Marks every TSLV segment whose records re-emit differently as edited (so the codec encodes them). */
	public void markEdited() {
		for (rptkit.core.Report.Part p : src.codec.parts) {
			for (rptkit.core.Report.Segment s : p.segments) {
				if (s.records != null) s.edited = true;
			}
		}
		for (Records r : contents.values()) r.changed();
	}

	/**
	 * The streams that hold the report's saved data, removed when it is dropped (the runtime's save also leaves out the
	 * saved formula values and constants: FormulaRecordsStream, ConstantRecordsStream; oracle, round 2).
	 */
	static final String[] SAVED_DATA = {"TotallerStream", "SavedRecordsStream", "MemoValuesStream", "ViewInformationStream", "FormulaRecordsStream",
			"ConstantRecordsStream"};

	/** True when the report has saved data (a SavedRecordsStream or a TotallerStream). */
	public boolean hasSavedData() {
		// a report saved without records can still keep its totals (Picklist.rpt: a TotallerStream and no
		// SavedRecordsStream); the runtime drops them as saved data too
		for (rptkit.core.Report.Part p : src.codec.parts) if (p.base().equals("SavedRecordsStream") || p.base().equals("TotallerStream")) return true;
		return false;
	}

	/**
	 * True when the report has saved records (a SavedRecordsStream): the values of the formulas it prints, by place. A
	 * report saved with totals only (Picklist.rpt) has none, and the runtime keeps its totals when a formula it prints is
	 * removed (integration: defs case 'D Picklist remove PageXofY').
	 */
	public boolean hasSavedRecords() {
		for (rptkit.core.Report.Part p : src.codec.parts) if (p.base().equals("SavedRecordsStream")) return true;
		return false;
	}

	/**
	 * Drops the report's saved data, as the runtime's save does when the report no longer reads what was saved: the
	 * saved records, totals, memo values and view information go; DataSourceManager keeps only its top record 1
	 * (body 00000000), AnalysisGridsStream its 106 (0000), ReportParametersStream its 303 (00000000), and ReportInfo's
	 * record 7 (saved data present) becomes 0000. (Learned from the oracle: cf1 case 4, a condition formula that does
	 * not compile.) The warning is given once, with the reason in brackets.
	 */
	public void dropSavedData(String reason) {
		dropSavedDataAs("save: the report's saved data was not kept: the report now reads what it lacks (a new table, field or "
				+ "SQL Expression, a field's new type, ...) or has a formula that no longer compiles, and the database is never read ("
				+ reason + "). The report shows data again once it is refreshed in the designer or on the server");
	}

	/** As {@link #dropSavedData}, with the whole warning given (the runtime-based RptKit words some causes otherwise). */
	public void dropSavedDataAs(String warning) {
		if (savedDataDropped || !hasSavedData()) return;
		// a report whose saved data the runtime leaves out as it opens it: the runtime-based RptKit says so, whatever
		// else the edits do (oracle, round 4: B1Budget_M with a formula that no longer compiles)
		if (atOpen.leftOut) warning = MissingValues.EVEN_WITHOUT_EDITS;
		savedDataDropped = true;
		rptkit.core.Report codec = src.codec;
		for (java.util.Iterator<rptkit.core.Report.Part> it = codec.parts.iterator(); it.hasNext();) {
			rptkit.core.Report.Part p = it.next();
			for (String n : SAVED_DATA) {
				if (p.base().equals(n)) {
					codec.cfb.remove(p.path());
					it.remove();
					break;
				}
			}
		}
		keepTop("DataSourceManager", 1, new byte[4]);
		keepTop("AnalysisGridsStream", 106, new byte[2]);
		keepTop("ReportParametersStream", 303, new byte[4]);
		for (rptkit.core.Report.Part p : codec.parts) {
			if (!p.base().equals("ReportInfo") || p.segments.isEmpty() || p.segments.get(0).records == null) continue;
			for (Tslv.Record r : p.segments.get(0).records.records) {
				if (r.tag() == 7 && r.body().length == 2) { r.setBody(new byte[2]); p.segments.get(0).edited = true; }
			}
		}
		saveWarnings.add(warning);
	}

	/** Leaves a stream (every one of that name) with one top record of that tag and body, in its first record's form. */
	private void keepTop(String base, int tag, byte[] body) {
		for (rptkit.core.Report.Part p : src.codec.parts) {
			if (!p.base().equals(base) || p.segments.isEmpty() || p.segments.get(0).records == null) continue;
			rptkit.core.Report.Segment s = p.segments.get(0);
			List<Tslv.Record> recs = s.records.records;
			Tslv.Record r = null, close = null;
			if (!recs.isEmpty() && recs.get(0).tag() == tag) {
				r = Records.copy(recs.get(0));
				List<Tslv.Node> tree = s.records.tree();
				if (!tree.isEmpty() && tree.get(0).close != null) close = Records.copy(tree.get(0).close);
			} else r = ConditionHandlers.make(tag, new byte[0]);
			r.setBody(body);
			recs.clear();
			recs.add(r);
			if (close != null) recs.add(close);
			s.records.tail = new byte[0];
			s.edited = true;
			for (int i = 1; i < p.segments.size(); i++) p.segments.get(i).edited = true;
		}
	}

	/** The file as it is now. */
	public byte[] encode() {
		markEdited();
		rptkit.core.Report.Options o = new rptkit.core.Report.Options();
		rptkit.core.Report.Stats[] st = new rptkit.core.Report.Stats[1];
		return src.codec.toBytes(o, st);
	}
}
