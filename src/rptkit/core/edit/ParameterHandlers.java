package rptkit.core.edit;

import java.util.List;
import java.util.Map;
import rptkit.core.model.Report;

/**
 * "set parameter:<name>": the prompt settings record 122 holds (over 113): Description (the prompt text), EditMask,
 * AllowCustomCurrentValues, AllowNullValue, AllowMultiValue and ValueRangeKind.
 *
 * 122 own (FORMAT.txt, probes p3 p4 of round 1): u16 id, str prompt, 10 bytes, u8 value type, u16 count, the default
 * values, u8, u8 limits set, f64 maximum, f64 minimum, str edit mask, 32 bytes 0xFF, 17 flag bytes ([2] allow null,
 * [4] values only from the list, [6] multiple values, [8] discrete, [10] range), str stored name, ...
 * The scope's PromptManager keeps a copy of the prompt in its XML segments (every segment that has a Prompt of the
 * parameter's name: Desc, Nullable, AllowMultiValues, AllowDiscreteValue, AllowRangeValue, AllowCustomValue,
 * EditMask); the oracle reads those, so both are changed. EditMask and AllowNullValue change only a string
 * parameter (on others the runtime takes the edit and changes nothing). A parameter whose prompt group has a list of
 * values data source (LOVDS) is dynamic and takes only the prompt settings. A stored procedure's parameter refuses
 * AllowMultiValue and ValueRangeKind. Other settings (Type, DefaultValues, limits, Name, DynamicPickList, ...) are not
 * done without the runtime yet.
 */
public final class ParameterHandlers {
	private ParameterHandlers() {}

	public static void register(Registry r) {
		r.verb("set", "parameter", ParameterHandlers::set);
	}

	static final String KEYS = "AllowCustomCurrentValues, AllowMultiValue, AllowNullValue, Attributes, BrowseField, CurrentValues, "
			+ "DefaultValueDisplayType, DefaultValueSortMethod, DefaultValueSortOrder, DefaultValues, Description, EditMask, FormulaForm, "
			+ "HeadingText, Id, InitialValues, IsAutoCreated, IsEditableOnPanel, IsMemberField, IsOptionalPrompt, IsPrintTime, IsRecurring, "
			+ "IsShownOnPanel, Kind, LOVInfo, Length, MaximumValue, MinimumValue, Name, ParameterType, PromptWithDescriptionOnlyEnabled, "
			+ "RangeInfo, ReportName, Type, Usage, ValueRangeKind, Values";
	static final String DYNAMIC_KEYS = "Description, AllowCustomCurrentValues, AllowMultiValue, AllowNullValue, ValueRangeKind, EditMask, IsOptionalPrompt, DynamicPickList";
	static final String[] RANGE = Val.type(new String[] {"Discrete", "Range", "DiscreteAndRange"}, "ParameterValueRangeKind");

	/** Offsets in 122's own fields: the edit mask's str and the flag bytes. */
	static int[] layout(byte[] b) {
		int q = 2;
		q += Bytes.strSize(b, q);
		q += 10;
		int vt = Bytes.u8(b, q);
		q += 1;
		int n = Bytes.u16(b, q);
		q += 2;
		for (int i = 0; i < n; i++) {
			int size = Bytes.s32(b, q);
			q += 4;
			q += vt == 11 ? Bytes.strSize(b, q) : size;
		}
		q += 2 + 16;
		int mask = q;
		q += Bytes.strSize(b, q);
		// the 32 bytes after the edit mask: a date parameter's limits in the first 8 when it has them (oracle x/c15)
		if (limitBlock(b, q)) return new int[] {mask, q + 32};
		for (int i = q; i + 32 <= b.length; i++) {
			boolean all = true;
			for (int j = 0; j < 32 && all; j++) all = b[i + j] == (byte) 0xff;
			if (all) return new int[] {mask, i + 32};
		}
		throw new IllegalStateException("parameter record: no flags");
	}

	/**
	 * Whether the 32 bytes at q are the limits block: 0xFF outside the slot of one type (a date's [0..7], a time's
	 * [8..15], a date-time's [16..31]; probe f/tb.json).
	 */
	static boolean limitBlock(byte[] b, int q) {
		if (q + 32 > b.length) return false;
		for (int[] slot : new int[][] {{0, 8}, {8, 16}, {16, 32}}) {
			boolean ok = true;
			for (int j = 0; j < 32 && ok; j++) if (j < slot[0] || j >= slot[1]) ok = b[q + j] == (byte) 0xff;
			if (ok) return true;
		}
		return false;
	}

	static void set(Edit e) throws EditError {
		Report scope = e.scope();
		Report.Parameter p = null;
		for (Report.Parameter x : scope.parameters) if (x.name.equalsIgnoreCase(e.name)) p = x;
		if (p == null) throw new EditError(e.label() + ": no parameter " + e.name);
		Map<String, Object> values = e.values();
		List<String> keys = Edit.hashOrder(values.keySet());
		rptkit.core.model.Rec rec = null;
		for (rptkit.core.model.Rec k : scope.fieldBlock.kids) {
			if (k.tag != 122) continue;
			rptkit.core.model.Rec d = k.self(113);
			if (d != null && new rptkit.core.model.Cur(d.body, d.own).s().equals(p.name)) rec = k;
		}
		if (rec == null) throw new EditError(e.label() + ": the parameter's record was not found");
		List<rptkit.core.Report.Segment> pm = promptSegments(e.doc, scope);
		boolean dyn = dynamic(pm, p.name);
		for (String k : keys) {
			// rptkit renames a dynamic pick list's parameter (its prompt group's names follow); the core does not yet
			// (round 4 verification: s3 dt)
			if (dyn && k.equals("Name"))
				throw new EditError(e.label() + ": set Name is not possible on a parameter with a dynamic pick list in RptKit (use the Crystal Reports designer)");
			if (dyn && !(", " + DYNAMIC_KEYS + ",").contains(", " + k + ","))
				throw new EditError(e.label() + ": the parameter has a dynamic pick list, so " + k + " cannot be set (these can: " + DYNAMIC_KEYS + ")");
			if (!dyn && !k.equals("DynamicPickList") && !(", " + KEYS + ",").contains(", " + k + ","))
				throw new EditError(e.label() + ": ParameterField has no property " + k + " that can be set (it has " + KEYS + ")");
			// the value is checked first ("AllowMultiValue: true or false is needed, not maybe")
			if (p.storedProcedure && (k.equals("AllowMultiValue") || k.equals("AllowNullValue"))) Val.bool(new Path(k), values.get(k));
			if (p.storedProcedure && k.equals("ValueRangeKind")) Val.enumeration(new Path(k), values.get(k), RANGE);
		}
		String deferred = null;
		if (p.storedProcedure || p.parameterType == 2) {
			// the name and type come from the command or stored procedure (oracle: AccountBalance CardCode, Activity
			// DocKey@)
			if (values.containsKey("Name")) {
				String nu = Val.text(new Path("Name"), values.get("Name"));
				if (nu == null || !nu.trim().equalsIgnoreCase(p.name))
					throw new EditError(e.label() + ": a parameter of a command or stored procedure takes its name from it, and cannot be renamed");
			}
			if (values.containsKey("Type") && type(e, values.get("Type")) != p.valueType)
				throw new EditError(e.label() + ": The Type property of a stored procedure or Query parameter field cannot be modified.");
			// the runtime keeps their limits with the command too, and writes the prompts again when the prompt's name is
			// spelled otherwise than the parameter's, which the core does not do yet (oracle: Activity DocKey@ limits,
			// AccountBalance: command {?CardCode}, prompt cardCode, default values)
			// limits are checked first all the same, so a limit the runtime refuses gets its message (probe vall
			// updatesql sql); the refusal comes after the checks, before anything is kept
			for (String k : new String[] {"MinimumValue", "MaximumValue", "DefaultValues"})
				if (values.containsKey(k) && (!k.equals("DefaultValues") || !promptNamed(pm, p.name) || (p.originalName != null && !promptNamed(pm, p.originalName)))) {
					String why = e.label() + ": set " + k + " on a parameter of a command or stored procedure is not possible in RptKit (use the Crystal Reports designer)";
					if (k.equals("DefaultValues")) throw new EditError(why);
					if (deferred == null) deferred = why;
				}
			// the runtime refuses a change, not a set to the value it has, and names ValueRangeKind first (oracle:
			// iPaymentCreditCardStatement CardCode)
			int kindNow = p.discrete && p.range ? 2 : p.range ? 1 : 0;
			if (values.containsKey("ValueRangeKind") && Val.enumeration(new Path("ValueRangeKind"), values.get("ValueRangeKind"), RANGE) != kindNow)
				throw new EditError(e.label() + ": The ValueRangeKind property of a stored procedure or Query parameter field cannot be modified.");
			if (values.containsKey("AllowMultiValue") && Val.bool(new Path("AllowMultiValue"), values.get("AllowMultiValue")) != p.multiValue)
				throw new EditError(e.label() + ": The AllowMultiValue property of a stored procedure parameter field cannot be modified.");
			if (values.containsKey("AllowNullValue") && Val.bool(new Path("AllowNullValue"), values.get("AllowNullValue")) != p.allowNull)
				throw new EditError(e.label() + ": The AllowNullValue property of a stored procedure parameter field cannot be modified.");
		}
		// the prompts as they were, put back when the edit is refused after the checks
		byte[][] keep = null;
		if (deferred != null || values.containsKey("MinimumValue") || values.containsKey("MaximumValue") || values.containsKey("DefaultValues")) {
			keep = new byte[pm.size()][];
			for (int i = 0; i < pm.size(); i++) keep[i] = pm.get(i).plain;
		}
		Layered l = new Layered(rec.src);
		byte[] own = Bytes.copy(l.own(0));
		boolean typed = false;
		if (values.containsKey("Type")) {
			// Type is set first, whatever the order of the keys
			int vt = type(e, values.get("Type"));
			if (vt != p.valueType) {
				try {
					typeCheck(e, p, own, vt);
				} catch (EditError x) {
					// before leaving it to the runtime, the values given are read as the new type: a bad one is the
					// user's error, as the runtime gives it (probe vall "p time dv bad")
					if (x.getMessage().contains("use the Crystal Reports designer") && values.get("DefaultValues") instanceof List)
						for (Object o : (List<?>) values.get("DefaultValues")) {
							Object val = o instanceof Map ? ((Map<?, ?>) o).get("Value") : o;
							if (val != null && when(vt)) when(e, vt, val);
						}
					throw x;
				}
				own = retype(e, scope, p, l, own, vt, pm);
				typed = true;
			}
			p.valueType = vt;
		}
		boolean string = p.valueType == 11;
		boolean multi = p.multiValue, nul = p.allowNull;
		for (String k : keys) {
			Object v = values.get(k);
			Path path = new Path(k);
			int[] at = layout(own);
			switch (k) {
			case "Description": {
				String s = Val.text(path, v);
				own = Bytes.setStr(own, 2, s == null ? "" : s);
				xml(pm, p.name, "Desc", s);
				break;
			}
			case "EditMask": {
				String s = Val.text(path, v);
				if (!string) break;
				own = Bytes.setStr(own, at[0], s == null ? "" : s);
				xml(pm, p.name, "EditMask", s == null ? "" : s);
				break;
			}
			case "AllowCustomCurrentValues":
				// (the runtime leaves 122 as it is for a dynamic pick list's parameter; it is set here all the same, as
				// the engine's model reads it from 122)
				own[at[1] + 4] = (byte) (Val.bool(path, v) ? 0 : 1);
				if (!Val.bool(path, v) && p.allowCustomValues) {
					// the current values must now come from the list: the saved data goes when one does not (7l invoice
					// invDate), and a stored procedure's parameter would be asked of the database again
					if (p.storedProcedure) e.doc.dropSavedData("Database connectivity is unsupported.");
					else {
						boolean all = true;
						for (Object cv : p.currentValues) {
							boolean in = false;
							for (Object[] d : p.defaults) if (String.valueOf(d[0]).equals(String.valueOf(cv))) in = true;
							all &= in;
						}
						if (!all) e.doc.dropSavedData("Some parameters are missing values");
					}
				}
				xml(pm, p.name, "AllowCustomValue", Val.bool(path, v) ? "true" : "false");
				break;
			case "AllowNullValue":
				nul = Val.bool(path, v);
				if (!string) break;
				// a null current value (one the runtime gave the parameter as it opened the report, or one the file
				// keeps) is no value once nulls are not allowed: the saved data goes (oracle, round 4b: fd1 Prov)
				if (!nul && (p.currentValues.contains(null) || e.doc.atOpen.nulls.contains(p.name.toLowerCase(java.util.Locale.ROOT))))
					e.doc.dropSavedData("Some parameters are missing values");
				own[at[1] + 2] = (byte) (nul ? 1 : 0);
				xml(pm, p.name, "Nullable", nul ? "true" : "false");
				break;
			case "AllowMultiValue": {
				boolean m = Val.bool(path, v);
				if (m != multi && !p.currentValues.isEmpty()) e.doc.dropSavedData("Some parameters are missing values");
				multi = m;
				own[at[1] + 6] = (byte) (m ? 1 : 0);
				xml(pm, p.name, "AllowMultiValues", m ? "true" : "false");
				break;
			}
			case "ValueRangeKind": {
				int r = Val.enumeration(path, v, RANGE);
				if (r == 2 && !multi) throw new EditError(e.label() + ": Cannot have discreteAndRange when AllowMultiValue is set to false.");
				own[at[1] + 8] = (byte) (r != 1 ? 1 : 0);
				own[at[1] + 10] = (byte) (r != 0 ? 1 : 0);
				xml(pm, p.name, "AllowDiscreteValue", r != 1 ? "true" : "false");
				xml(pm, p.name, "AllowRangeValue", r != 0 ? "true" : "false");
				break;
			}
			case "DefaultValues":
				own = defaults(e, p, own, v, pm);
				break;
			case "MinimumValue":
			case "MaximumValue":
				own = limit(e, p, own, k.equals("MaximumValue"), v, pm);
				break;
			case "InitialValues":
				initialValues(e, p, own, v, pm);
				break;
			case "Name":
			case "Type":
				break;
			default:
				throw new EditError(e.label() + ": set " + k + " is not possible on parameter in RptKit (use the Crystal Reports designer)");
			}
		}
		if (values.containsKey("MinimumValue") || values.containsKey("MaximumValue") || values.containsKey("DefaultValues")) {
			try {
				checkLimits(e, p, own, values.get("MinimumValue") != null, values.get("MaximumValue") != null);
			} catch (EditError x) {
				if (keep != null) for (int i = 0; i < pm.size(); i++) pm.get(i).plain = keep[i];
				throw x;
			}
		}
		if (deferred != null) {
			for (int i = 0; i < pm.size(); i++) pm.get(i).plain = keep[i];
			throw new EditError(deferred);
		}
		if (values.containsKey("Name")) {
			String nu = Val.text(new Path("Name"), values.get("Name"));
			nu = nu == null ? "" : nu.trim();
			if (nu.isEmpty()) throw new EditError(e.label() + ": Name cannot be empty");
			if (nu.contains("{") || nu.contains("}")) throw new EditError(e.label() + ": The name of a formula, parameter or running total field cannot include { and }");
			for (Report.Parameter x : scope.parameters) if (x != p && x.name.equalsIgnoreCase(nu)) throw new EditError(e.label() + ": A field with the same name already exists.");
			for (Report.Formula x : scope.userFormulas()) if (x.name.equalsIgnoreCase(nu)) throw new EditError(e.label() + ": A field with the same name already exists.");
			l.setOwn(0, own);
			if (!nu.equals(p.name)) {
				int lv = l.level(113);
				l.setOwn(lv, Bytes.setStr(l.own(lv), 0, nu));
				l.commit();
				rename(e, scope, p, nu, pm);
			} else l.commit();
		} else {
			l.setOwn(0, own);
			l.commit();
		}
		FormulaHandlers.reload(e);
		if (typed) recompileUsers(e, p.name);
		e.change(e.label() + ": set " + String.join(", ", keys));
	}

	static final int DAY_MIN = (int) (java.time.LocalDate.of(1753, 1, 1).toEpochDay() + 2440587), DAY_MAX = (int) (java.time.LocalDate.of(9999, 12, 30).toEpochDay() + 2440587);

	/**
	 * The limits against each other, the default values and the current values, once the edit's values are all in
	 * (probes f/lim1, f/lim2 on inv_base2.rpt): in this order, the maximum's range, minimum <= maximum, the minimum's
	 * range, the default values, then the current values. A date limit is after 1753-01-01 and at most 9999-12-30 (a side
	 * not set holds 1753-01-01 or 9999-12-30); a number's within +-FLT_MAX (a side not set holds them); a string's are
	 * lengths.
	 */
	static void checkLimits(Edit e, Report.Parameter p, byte[] own, boolean minGiven, boolean maxGiven) throws EditError {
		int q = valuesEnd(own);
		int vt = Bytes.u8(own, valuesAt(own));
		if (own[q + 1] == 0) return;
		double min, max;
		boolean minSet, maxSet;
		if (vt == 9) {
			int at = q + 18 + Bytes.strSize(own, q + 18);
			if (at + 8 > own.length) return;
			min = Bytes.s32(own, at);
			max = Bytes.s32(own, at + 4);
			minSet = minGiven || min != DAY_MIN && min != -1;
			maxSet = maxGiven || max != -1;
			if (min == -1) min = DAY_MIN;
			if (max == -1) max = DAY_MAX;
			String range = " value must be greater than January 1, 1753 and less than December 30, 9999.";
			if (maxSet && (max <= DAY_MIN || max > DAY_MAX)) throw new EditError(e.label() + ": The maximum" + range);
			if (min > max) throw new EditError(e.label() + ": The minimum value must be less than or equal to the maximum value.");
			if (minSet && (min <= DAY_MIN || min > DAY_MAX)) throw new EditError(e.label() + ": The minimum" + range);
		} else if (vt == 6 || vt == 7 || vt == 11) {
			max = f64(own, q + 2);
			min = f64(own, q + 10);
			if (vt != 11) {
				String range = " value must be greater than -340,282,346,638,528,860,000,000,000,000,000,000,000 and less than 340,282,346,638,528,860,000,000,000,000,000,000,000.";
				double f = Float.MAX_VALUE;
				if (max != f && (max <= -f || max > f)) throw new EditError(e.label() + ": The maximum" + range);
				// a side not set is not compared (probe f/lim2 12: a minimum of 1e300 is out of range, not above the maximum)
				if (min != -f && max != f && min > max) throw new EditError(e.label() + ": The minimum value must be less than or equal to the maximum value.");
				if (min != -f && (min < -f || min >= f)) throw new EditError(e.label() + ": The minimum" + range);
			} else if (min > max) throw new EditError(e.label() + ": The minimum value must be less than or equal to the maximum value.");
		} else return;
		String len = vt == 11 ? "The length of the parameter field " : "The parameter field ";
		// the default values, as 122 now holds them
		List<Double> dv = new java.util.ArrayList<>();
		int a = valuesAt(own) + 1, n = Bytes.u16(own, a);
		a += 2;
		for (int i = 0; i < n; i++) {
			int size = Bytes.s32(own, a);
			a += 4;
			if (vt == 11) {
				String t = Bytes.str(own, a);
				dv.add((double) (t == null ? 0 : t.length()));
				a += Bytes.strSize(own, a);
			} else {
				dv.add(vt == 9 ? (double) Bytes.s32(own, a) : f64(own, a) / 100);
				a += size;
			}
		}
		for (Double d : dv) if (d < min) throw new EditError(e.label() + ": " + len + "default values must be greater than or equal to the minimum value.");
		for (Double d : dv) if (d > max) throw new EditError(e.label() + ": " + len + "default values must be less than or equal to the maximum value.");
		List<Double> cv = new java.util.ArrayList<>();
		for (Object o : p.currentValues) {
			Double d = comparable(vt, o);
			if (d != null) cv.add(d);
		}
		for (Double d : cv) if (d < min) throw new EditError(e.label() + ": " + len + "current values must be greater than or equal to the minimum value.");
		for (Double d : cv) if (d > max) throw new EditError(e.label() + ": " + len + "current values must be less than or equal to the maximum value.");
	}

	static double f64(byte[] b, int at) {
		long x = 0;
		for (int i = 0; i < 8; i++) x = x << 8 | (b[at + i] & 0xff);
		return Double.longBitsToDouble(x);
	}

	static boolean num(int vt) { return vt == 6 || vt == 7; }

	static boolean when(int vt) { return vt == 9 || vt == 10 || vt == 15; }

	/**
	 * A Type change against the values the parameter holds (probe f/tm.json, every pair of types with default values,
	 * a minimum or a maximum): a number's values go to currency or string, a string's limits to a number, dates, times
	 * and date-times to each other; anything else is refused, the limits first, then the default values, then the current
	 * values. The runtime converts the values it keeps, which the core does not do yet.
	 */
	static void typeCheck(Edit e, Report.Parameter p, byte[] own, int to) throws EditError {
		int from = Bytes.u8(own, valuesAt(own));
		int q = valuesEnd(own);
		boolean limits = own[q + 1] != 0;
		int n = Bytes.u16(own, valuesAt(own) + 1);
		boolean dvOk = num(from) && (num(to) || to == 11) || when(from) && when(to);
		// a Boolean parameter always has its two values: the runtime refuses any other type (probe f/tb.json, plain)
		if (from == 8) n = Math.max(n, 2);
		boolean limOk = dvOk || from == 11 && num(to);
		if (limits && !limOk) {
			if (when(from) && (num(to) || to == 11)) {
				// the side named is the minimum when it is set (the PromptManager's Min is not nil), else the maximum
				boolean minSide = p.minimum != null || p.maximum == null;
				throw new EditError(e.label() + ": The " + (minSide ? "minimum" : "maximum") + " value type is incompatible with the FieldValueType of the parameter field.");
			}
			throw new EditError(e.label() + ": EROM parameter field value and type mismatch");
		}
		if (n > 0 && !dvOk) throw new EditError(e.label() + ": The types of the parameter field and parameter field default values are not compatible.");
		if (!p.currentValues.isEmpty() && !dvOk) throw new EditError(e.label() + ": The types of the parameter field and parameter field current values are not compatible.");
	}

	/** A date, time or date-time value of 122 as {days, seconds}. */
	static long[] whenOf(int vt, byte[] b, int at) {
		if (vt == 9) return new long[] {Bytes.s32(b, at), 0};
		if (vt == 10) return new long[] {DAY0, Bytes.s32(b, at)};
		return new long[] {Bytes.s32(b, at), Bytes.s32(b, at + 4)};
	}

	/** {days, seconds} as a value of a date (the date), a time (the time: a date's is midnight) or a date-time. */
	static byte[] whenBytes(int vt, long[] dt) {
		byte[] b = new byte[vt == 15 ? 8 : 4];
		if (vt == 9) Bytes.put32(b, 0, (int) dt[0]);
		else if (vt == 10) Bytes.put32(b, 0, (int) dt[1]);
		else { Bytes.put32(b, 0, (int) dt[0]); Bytes.put32(b, 4, (int) dt[1]); }
		return b;
	}

	/**
	 * The default values in the new type (probe f/tb.json): a number and a currency keep their value; a number becomes
	 * text as a Java double writes it (1.0, 1.5); a date, time or date-time takes its date, time, or both (a time's date
	 * is 1970-01-01, a date's time midnight). The pick list rows follow, with their descriptions; the order stays.
	 */
	static byte[] convertDefaults(Report.Parameter p, byte[] own, int from, int to, List<rptkit.core.Report.Segment> pm) {
		int va = valuesAt(own), n = Bytes.u16(own, va + 1);
		if (n == 0 || from == to) return Bytes.copy(own);
		java.io.ByteArrayOutputStream vals = new java.io.ByteArrayOutputStream();
		List<String[]> rows = new java.util.ArrayList<>();
		int q = va + 3;
		for (int i = 0; i < n; i++) {
			int size = Bytes.s32(own, q);
			int at = q + 4;
			q = at + (from == 11 ? Bytes.strSize(own, at) : size);
			String desc = i < p.defaults.size() && p.defaults.get(i)[1] != null ? String.valueOf(p.defaults.get(i)[1]) : "";
			byte[] b;
			String shown;
			if (num(from)) {
				double x = f64(own, at) / 100;
				if (to == 11) {
					String t = Double.toString(x);
					byte[] st = Bytes.str(t);
					b = Bytes.cat(java.util.Arrays.copyOf(st, 4), st);
					shown = t;
				} else {
					b = Bytes.cat(new byte[] {0, 0, 0, 8}, java.util.Arrays.copyOfRange(own, at, at + 8));
					shown = number(java.math.BigDecimal.valueOf(x));
				}
			} else {
				long[] dt = whenOf(from, own, at);
				if (to == 9) dt[1] = 0;
				byte[] w = whenBytes(to, dt);
				b = Bytes.cat(new byte[] {0, 0, 0, (byte) w.length}, w);
				shown = whenXml(to, dt);
			}
			vals.write(b, 0, b.length);
			rows.add(new String[] {shown, desc});
		}
		byte[] out = Bytes.splice(own, va + 3, q - va - 3, vals.toByteArray());
		pickList(pm, p.name, rows);
		return out;
	}

	/**
	 * A date, time or date-time parameter's limits in the new type (probe f/tb.json): the 32 bytes after the edit mask
	 * hold a date's at [0..7], a time's at [8..15], a date-time's at [16..31], 0xFF elsewhere; a side not set is the new
	 * type's placeholder (1753-01-01 or 9999-12-30, 00:00:00 or 23:59:59). The prompt's Min and Max follow.
	 */
	static byte[] convertDateLimits(Report.Parameter p, byte[] own, int q, int from, int to, List<rptkit.core.Report.Segment> pm) {
		int at = q + 18 + Bytes.strSize(own, q + 18);
		if (at + 32 > own.length) return own;
		int slot = from == 9 ? 0 : from == 10 ? 8 : 16, w = from == 15 ? 8 : 4;
		long[] mn = whenOf(from, own, at + slot), mx = whenOf(from, own, at + slot + w);
		boolean minSet = p.minimum != null, maxSet = p.maximum != null;
		byte[] block = new byte[32];
		java.util.Arrays.fill(block, (byte) 0xff);
		long[] pmn = {DAY_MIN, 0}, pmx = {DAY_MAX, 86399};
		long[] nmn = minSet ? mn : pmn, nmx = maxSet ? mx : pmx;
		if (to == 9) { nmn = new long[] {nmn[0], 0}; nmx = new long[] {nmx[0], 0}; }
		int ns = to == 9 ? 0 : to == 10 ? 8 : 16, nw = to == 15 ? 8 : 4;
		System.arraycopy(whenBytes(to, nmn), 0, block, ns, nw);
		System.arraycopy(whenBytes(to, nmx), 0, block, ns + nw, nw);
		byte[] out = Bytes.copy(own);
		System.arraycopy(block, 0, out, at, 32);
		if (minSet) xml(pm, p.name, "Min", whenXml(to, mn));
		if (maxSet) xml(pm, p.name, "Max", whenXml(to, mx));
		return out;
	}

	/** A current value as checkLimits compares it: a date's days, a number, a string's length; null for others. */
	static Double comparable(int vt, Object o) {
		if (vt == 11) return o instanceof String ? (double) ((String) o).length() : null;
		if (o instanceof Number) return ((Number) o).doubleValue();
		if (vt == 9 && o instanceof String) {
			java.util.regex.Matcher m = java.util.regex.Pattern.compile("(\\d{4})-(\\d{2})-(\\d{2}).*").matcher((String) o);
			if (m.matches()) return (double) (java.time.LocalDate.of(Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)), Integer.parseInt(m.group(3))).toEpochDay() + DAY0);
		}
		return null;
	}

	/** The parameter types RptKit sets: their 113 (type, length, bytes) and PromptManager names. */
	static final String[] TYPE_NAMES = {"xsd:decimal", "currency", "xsd:boolean", "xsd:date", "xsd:string", "xsd:dateTime", "xsd:time"};
	static final int[][] TYPE_113 = {{6, 8, 8}, {7, 8, 8}, {8, 2, 2}, {9, 4, 4}, {11, 255, 131070}, {15, 8, 8}, {10, 4, 4}};
	static final String[] TYPE_XML = {"Number", "Currency", "Boolean", "Date", "String", "DateTime", "Time"};

	static int type(Edit e, Object v) throws EditError {
		String t = Val.text(new Path("Type"), v);
		for (int i = 0; i < TYPE_NAMES.length; i++) if (TYPE_NAMES[i].equalsIgnoreCase(t == null ? "" : t.trim())) return TYPE_113[i][0];
		throw new EditError(e.label() + ": set Type " + t + " is not possible on parameter in RptKit (use the Crystal Reports designer; these can: " + String.join(", ", TYPE_NAMES) + ")");
	}

	static int typeIndex(int vt) {
		for (int i = 0; i < TYPE_113.length; i++) if (TYPE_113[i][0] == vt) return i;
		return -1;
	}

	/**
	 * Type (oracle pp06, pp07, pp10, pp16): 113's type, length and bytes; 122's value type, its default values gone and
	 * its limits back to the type's unset ones (a number's +-FLT_MAX, a string's 65534 and 0, others 0); the
	 * PromptManager's ValueType of the parameter and its prompts, and its limits. A parameter with values saved with the
	 * report loses them, and with them the saved data.
	 */
	static byte[] retype(Edit e, Report scope, Report.Parameter p, Layered l, byte[] own, int vt, List<rptkit.core.Report.Segment> pm) throws EditError {
		int ti = typeIndex(vt);
		int lv = l.level(113);
		l.setOwn(lv, Fx.type113(l.own(lv), vt, TYPE_113[ti][1], TYPE_113[ti][2]));
		int was = Bytes.u8(own, valuesAt(own));
		own = convertDefaults(p, own, was, vt, pm);
		own[valuesAt(own)] = (byte) vt;
		int q = valuesEnd(own);
		boolean lim = own[q + 1] != 0;
		double max = vt == 6 || vt == 7 ? Float.MAX_VALUE : vt == 11 ? 65534 : 0, min = vt == 6 || vt == 7 ? -Float.MAX_VALUE : 0;
		boolean setMax = true, setMin = true;
		if (lim) {
			// the limits the new type keeps (probe f/tb.json): a set side stays (its number, a string's length), a side
			// not set takes the new type's placeholder; dates, times and date-times move to the new type's slots
			setMax = p.maximum == null;
			setMin = p.minimum == null;
			if (when(was) && when(vt)) {
				own = convertDateLimits(p, own, q, was, vt, pm);
				setMax = setMin = false;
			} else if (num(was) && num(vt)) setMax = setMin = false;
		}
		long a = Double.doubleToRawLongBits(max), b = Double.doubleToRawLongBits(min);
		for (int i = 0; i < 8; i++) {
			if (setMax) own[q + 2 + i] = (byte) (a >>> (56 - 8 * i));
			if (setMin) own[q + 10 + i] = (byte) (b >>> (56 - 8 * i));
		}
		xml(pm, p.name, "ValueType", TYPE_XML[ti]);
		// a date's initial values become the date at midnight, or midnight (oracle x/c14 dt_def, t_type)
		// a number's become its text as a Java double writes it: 3.0, 2.5, 1.0E7 (probe f/m3 iv1-iv4)
		boolean numText = num(p.valueType) && vt == 11;
		// a date-time's become its date, or its time (probe f/rt2: date -> date-time -> date keeps 2007-09-01)
		boolean fromDateTime = p.valueType == 15 && (vt == 9 || vt == 10);
		if (p.valueType == 9 && (vt == 15 || vt == 10) || numText || fromDateTime) {
			for (rptkit.core.Report.Segment g : pm) {
				String x = new String(g.plain, java.nio.charset.StandardCharsets.UTF_8);
				java.util.regex.Matcher ob = java.util.regex.Pattern.compile("(<Object xsi:type=\"Parameter\" id=\"\\d+\"><Name>|<Prompt xsi:type=\"Prompt\" id=\"\\d+\"><Name>)"
						+ java.util.regex.Pattern.quote(esc(p.name)) + "</Name>").matcher(x);
				StringBuilder sb = new StringBuilder();
				int from = 0;
				while (ob.find()) {
					int end = x.indexOf(ob.group(1).startsWith("<Object") ? "</Object>" : "</Prompt>", ob.end());
					int dv = x.indexOf("<DefaultValues", ob.end());
					if (end < 0 || dv < 0 || dv > end) continue;
					int dve = x.indexOf("</DefaultValues>", dv);
					if (dve < 0 || dve > end) continue;
					String part = x.substring(dv, dve);
					if (numText) {
						java.util.regex.Matcher nv = java.util.regex.Pattern.compile("<Value>(-?[0-9.Ee+-]+)</Value>").matcher(part);
						StringBuilder pb = new StringBuilder();
						while (nv.find()) {
							String t;
							try {
								t = Double.toString(Double.parseDouble(nv.group(1)));
							} catch (NumberFormatException z) {
								t = nv.group(1);
							}
							nv.appendReplacement(pb, java.util.regex.Matcher.quoteReplacement("<Value>" + t + "</Value>"));
						}
						nv.appendTail(pb);
						part = pb.toString();
					} else if (fromDateTime) part = part.replaceAll("<Value>DateTime\\((\\d+,\\s*\\d+,\\s*\\d+),\\s*(\\d+,\\s*\\d+,\\s*\\d+)\\)</Value>", vt == 9 ? "<Value>Date($1)</Value>" : "<Value>Time($2)</Value>");
					else part = part.replaceAll("<Value>Date\\((\\d+,\\d+,\\d+)\\)</Value>", vt == 15 ? "<Value>DateTime($1,00,00,00)</Value>" : "<Value>Time(00,00,00)</Value>");
					sb.append(x, from, dv).append(part);
					from = dve;
				}
				sb.append(x.substring(from));
				g.plain = sb.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8);
			}
		}
		for (rptkit.core.Report.Segment g : pm) {
			String x = new String(g.plain, java.nio.charset.StandardCharsets.UTF_8);
			java.util.regex.Matcher m = java.util.regex.Pattern.compile("(<Object xsi:type=\"Parameter\" id=\"\\d+\"><Name>" + java.util.regex.Pattern.quote(esc(p.name))
					+ "</Name>(?:(?!</Object>).)*?<ValueType>)[^<]*(</ValueType>)", java.util.regex.Pattern.DOTALL).matcher(x);
			if (!m.find()) continue;
			x = x.substring(0, m.start()) + m.group(1) + TYPE_XML[ti] + m.group(2) + x.substring(m.end());
			g.plain = x.getBytes(java.nio.charset.StandardCharsets.UTF_8);
		}
		if (!p.currentValues.isEmpty()) e.doc.dropSavedData("Some parameters are missing values");
		return own;
	}

	/**
	 * After a type change, the formula records that name the parameter are compiled again: one that no longer compiles
	 * (or a hidden one whose type would change) keeps its text and type and loses its dependencies and the flags [3],
	 * [5], [7], [9]; a selection formula keeps its flags (oracle pp06, pp16).
	 */
	static void recompileUsers(Edit e, String name) throws EditError {
		Report scope = e.scope();
		java.util.regex.Pattern ref = java.util.regex.Pattern.compile("\\{\\?" + java.util.regex.Pattern.quote(name) + "\\}", java.util.regex.Pattern.CASE_INSENSITIVE);
		boolean any = false;
		try {
			for (rptkit.core.Tslv.Record r : e.doc.contents(scope).list()) {
				if (r.tag() != 119 || r.length() == 0) continue;
				Layered l = new Layered(r);
				int l118 = l.level(118), l113 = l.level(113);
				if (l118 < 0 || l113 < 0) continue;
				byte[] own = l.own(l118);
				int n = Bytes.u16(own, 0), q = 2;
				for (int i = 0; i < n; i++) q += Bytes.strSize(own, q) + 3;
				String text = Bytes.str(own, q);
				if (text == null || !ref.matcher(text).find()) continue;
				int o = q + Bytes.strSize(own, q);
				int kind = o < own.length ? own[o] & 0xff : 0;
				boolean basic = o + 16 < own.length && own[o + 16] != 0;
				boolean selection = kind == 1 || kind == 2;
				byte[] t113 = l.own(l113);
				int vt = Bytes.u8(t113, Bytes.strSize(t113, 0));
				Fx.Compiled c = Fx.compile(scope, text, basic, selection ? rptkit.core.formula.FormulaChecker.Context.SELECTION : rptkit.core.formula.FormulaChecker.Context.FORMULA);
				boolean fails = !c.ok || (kind != 0 && !selection && c.valueType != vt);
				if (!fails) continue;
				byte[] nu = Bytes.cat(new byte[2], java.util.Arrays.copyOfRange(own, q, own.length));
				if (!selection) {
					int p2 = 2 + Bytes.strSize(nu, 2);
					for (int i : new int[] {3, 5, 7, 9}) if (p2 + i < nu.length) nu[p2 + i] = 0;
				}
				l.setOwn(l118, nu);
				l.commit();
				any = true;
			}
		} catch (java.io.IOException x) {
			throw new EditError(e.label() + ": " + x.getMessage());
		}
		if (any) FormulaHandlers.reload(e);
	}

	/** Where the default values start in 122's own fields: the value type byte, then u16 count, then the values. */
	static int valuesAt(byte[] own) {
		return 2 + Bytes.strSize(own, 2) + 10;
	}

	/** The end of the default values (the u8 after them). */
	static int valuesEnd(byte[] own) {
		int q = valuesAt(own);
		int vt = Bytes.u8(own, q);
		int n = Bytes.u16(own, q + 1);
		q += 3;
		for (int i = 0; i < n; i++) {
			int size = Bytes.s32(own, q);
			q += 4;
			q += vt == 11 ? Bytes.strSize(own, q) : size;
		}
		return q;
	}

	/** Where the default values' descriptions start: after the stored name and 8 bytes, one str each. */
	static int descriptionsAt(byte[] own) {
		int t = layout(own)[1];
		int q = t + 17;
		q += Bytes.strSize(own, q);
		return q + 8;
	}

	/**
	 * DefaultValues, the pick list, given whole (oracle pp02-pp05): in 122 the values (s32 size, then a number or
	 * currency as f64 x 100, a string as str (size its length field), a boolean u16) and one str description each after
	 * the stored name; in the PromptManager the prompt's PickList rows ({@code <Row><Values><Value>v</Value><Value>d
	 * </Value></Values></Row>}), the ids after them moving on.
	 */
	static byte[] defaults(Edit e, Report.Parameter p, byte[] own, Object v, List<rptkit.core.Report.Segment> pm) throws EditError {
		int vt = Bytes.u8(own, valuesAt(own));
		if (vt != 6 && vt != 7 && vt != 11 && vt != 8 && vt != 9 && vt != 10 && vt != 15)
			throw new EditError(e.label() + ": set DefaultValues is not possible on a parameter of this type in RptKit (use the Crystal Reports designer)");
		if (v != null && !(v instanceof List)) throw new EditError(e.label() + ": DefaultValues is a list of values, each a value or {\"Value\": ..., \"Description\": ...}");
		List<String[]> rows = new java.util.ArrayList<>();
		java.io.ByteArrayOutputStream vals = new java.io.ByteArrayOutputStream(), descs = new java.io.ByteArrayOutputStream();
		Path path = new Path("DefaultValues");
		int n = 0;
		List<Object[]> entries = new java.util.ArrayList<>();
		if (v != null) for (Object o : (List<?>) v) {
			Object val = o, desc = null;
			if (o instanceof Map) {
				Map<?, ?> m = (Map<?, ?>) o;
				for (Object kk : m.keySet())
					if (!"Value".equals(kk) && !"Description".equals(kk)) throw new EditError(e.label() + ": a default value has Value and Description, not " + kk);
				val = m.get("Value");
				desc = m.get("Description");
			}
			if (val == null) throw new EditError(e.label() + ": a default value needs Value");
			String d = desc == null ? "" : String.valueOf(desc);
			String shown;
			byte[] b;
			if (vt == 11) {
				String t = Val.text(path, val);
				b = Bytes.cat(Bytes.str(t), new byte[0]);
				byte[] size = Bytes.cat(new byte[] {b[0], b[1], b[2], b[3]});
				b = Bytes.cat(size, b);
				shown = t;
			} else if (vt == 9 || vt == 10 || vt == 15) {
				long[] dt = when(e, vt, val);
				b = vt == 15 ? new byte[12] : new byte[8];
				b[3] = (byte) (b.length - 4);
				Bytes.put32(b, 4, (int) (vt == 10 ? dt[1] : dt[0]));
				if (vt == 15) Bytes.put32(b, 8, (int) dt[1]);
				shown = whenXml(vt, dt);
			} else if (vt == 8) {
				boolean x = Val.bool(path, val);
				b = new byte[] {0, 0, 0, 2, 0, (byte) (x ? 1 : 0)};
				shown = x ? "true" : "false";
			} else {
				java.math.BigDecimal x = Val.decimal(path, val);
				long bits = Double.doubleToRawLongBits(x.doubleValue() * 100);
				b = new byte[12];
				b[3] = 8;
				for (int i = 0; i < 8; i++) b[4 + i] = (byte) (bits >>> (56 - 8 * i));
				shown = number(x);
			}
			entries.add(new Object[] {b, d, shown, vt == 9 || vt == 10 || vt == 15 ? when(e, vt, val) : null});
			n++;
		}
		// the runtime sorts a date, time or date-time pick list by its values (DateTimeAscending; oracle: params cases
		// on oc.rpt)
		if (vt == 9 || vt == 10 || vt == 15)
			entries.sort((a, b2) -> {
				long[] x = (long[]) a[3], y = (long[]) b2[3];
				return x[0] != y[0] ? Long.compare(x[0], y[0]) : Long.compare(x[1], y[1]);
			});
		for (Object[] en : entries) {
			byte[] b = (byte[]) en[0];
			vals.write(b, 0, b.length);
			byte[] ds = Bytes.str((String) en[1]);
			descs.write(ds, 0, ds.length);
			rows.add(new String[] {(String) en[2], (String) en[1]});
		}
		// the descriptions first (they are later in the record)
		int da = descriptionsAt(own);
		int old = Bytes.u16(own, valuesAt(own) + 1);
		int de = da;
		for (int i = 0; i < old; i++) de += Bytes.strSize(own, de);
		own = Bytes.splice(own, da, de - da, descs.toByteArray());
		int va = valuesAt(own), ve = valuesEnd(own);
		own = Bytes.splice(own, va + 1, ve - va - 1, Bytes.cat(new byte[] {(byte) (n >> 8), (byte) n}, vals.toByteArray()));
		pickList(pm, p.name, rows);
		return own;
	}

	/** A number as the PromptManager writes it: 101, 2.5. */
	static String number(java.math.BigDecimal x) {
		java.math.BigDecimal s = x.stripTrailingZeros();
		return s.scale() <= 0 ? s.toBigInteger().toString() : s.toPlainString();
	}

	static final java.util.regex.Pattern ID = java.util.regex.Pattern.compile(" id=\"(\\d+)\"");

	static String value(String v) { return v == null || v.isEmpty() ? "<Value/>" : "<Value>" + esc(v) + "</Value>"; }

	/** Replaces the rows of the parameter's PickList in every segment that has one (not {@code <PickList/>}). */
	static void pickList(List<rptkit.core.Report.Segment> pm, String name, List<String[]> rows) {
		for (rptkit.core.Report.Segment g : pm) {
			String x = new String(g.plain, java.nio.charset.StandardCharsets.UTF_8);
			List<int[]> spans = prompts(pm, x, name);
			for (int si = spans.size() - 1; si >= 0; si--) {
				int[] at = spans.get(si);
				int pl = x.indexOf("<PickList xsi:type=\"PromptPickList\"", at[0]);
				if (pl < 0 || pl > at[1]) continue;
				int ro = x.indexOf("<Rows>", pl), rc = x.indexOf("</Rows>", pl);
				int rowsEmpty = x.indexOf("<Rows/>", pl);
				if (ro < 0 || rc < 0 || rc > at[1]) {
					if (rowsEmpty < 0 || rowsEmpty > at[1]) continue;
					x = x.substring(0, rowsEmpty) + "<Rows></Rows>" + x.substring(rowsEmpty + 7);
					ro = rowsEmpty;
					rc = rowsEmpty + 6;
				}
				// the last id before the rows
				int base = 0;
				java.util.regex.Matcher m = ID.matcher(x).region(0, ro);
				while (m.find()) base = Integer.parseInt(m.group(1));
				int oldCount = 0;
				java.util.regex.Matcher r = ID.matcher(x).region(ro, rc);
				while (r.find()) oldCount++;
				StringBuilder b = new StringBuilder();
				int id = base;
				for (String[] row : rows)
					b.append("<Row xsi:type=\"PromptPickListRow\" id=\"").append(++id).append("\"><Values>").append(value(row[0])).append(value(row[1])).append("</Values></Row>");
				int delta = rows.size() - oldCount;
				String tail = x.substring(rc);
				if (delta != 0) {
					StringBuilder t = new StringBuilder();
					java.util.regex.Matcher q = ID.matcher(tail);
					int from = 0;
					while (q.find()) {
						t.append(tail, from, q.start()).append(" id=\"").append(Integer.parseInt(q.group(1)) + delta).append('"');
						from = q.end();
					}
					t.append(tail.substring(from));
					tail = t.toString();
				}
				x = x.substring(0, ro + 6) + b + tail;
			}
			g.plain = x.getBytes(java.nio.charset.StandardCharsets.UTF_8);
		}
	}

	/**
	 * MinimumValue and MaximumValue (oracle pp08-pp10): 122's u8 1 when limits are set, f64 maximum, f64 minimum (a
	 * number unscaled, a string's lengths); unset, a number's are +-FLT_MAX and a string's 65534 and 0. The
	 * PromptManager's HasRangeLimit, Min and Max follow.
	 */
	static byte[] limit(Edit e, Report.Parameter p, byte[] own, boolean max, Object v, List<rptkit.core.Report.Segment> pm) throws EditError {
		int q = valuesEnd(own);
		int vt = Bytes.u8(own, valuesAt(own));
		if (vt == 9) return dateLimit(e, p, own, max, v, pm);
		if (vt != 6 && vt != 7 && vt != 11)
			throw new EditError(e.label() + ": set " + (max ? "MaximumValue" : "MinimumValue") + " is not possible on a parameter of this type in RptKit (use the Crystal Reports designer)");
		java.math.BigDecimal x = Val.decimal(new Path(max ? "MaximumValue" : "MinimumValue"), v);
		own = Bytes.copy(own);
		own[q + 1] = 1;
		long bits = Double.doubleToRawLongBits(x.doubleValue());
		int at = q + 2 + (max ? 0 : 8);
		for (int i = 0; i < 8; i++) own[at + i] = (byte) (bits >>> (56 - 8 * i));
		xml(pm, p.name, "HasRangeLimit", "true");
		xml(pm, p.name, max ? "Max" : "Min", number(x));
		return own;
	}

	/** Julian day number of 1970-01-01, less one: 122 keeps a date as days from it (2020-02-29 is 2458908). */
	static final long DAY0 = 2440587;

	/**
	 * A date, time or date-time value as RptKit takes it (yyyy-MM-dd, yyyy-MM-ddTHH:mm:ss, a time as HH:mm:ss or a
	 * date-time whose time is taken): {days, seconds}. A date parameter takes the date of a date-time (oracle x/c14).
	 */
	static long[] when(Edit e, int vt, Object v) throws EditError {
		String t = v instanceof String ? ((String) v).trim() : String.valueOf(v);
		java.util.regex.Matcher m = java.util.regex.Pattern.compile("(\\d{4})-(\\d{2})-(\\d{2})(?:T(\\d{2}):(\\d{2}):(\\d{2}))?").matcher(t);
		java.util.regex.Matcher h = java.util.regex.Pattern.compile("(\\d{2}):(\\d{2}):(\\d{2})").matcher(t);
		try {
			if (vt == 10 && h.matches()) {
				// an hour past 23, a minute or second past 59: the runtime reads it as a date-time on 1970-01-01 and refuses
				// it (probe f/lim1 32-35)
				if (Integer.parseInt(h.group(1)) > 23 || Integer.parseInt(h.group(2)) > 59 || Integer.parseInt(h.group(3)) > 59)
					throw new EditError(e.label() + ": a date is yyyy-MM-dd or yyyy-MM-ddTHH:mm:ss, not 1970-01-01T" + t);
				return new long[] {0, Integer.parseInt(h.group(1)) * 3600L + Integer.parseInt(h.group(2)) * 60 + Integer.parseInt(h.group(3))};
			}
			if (m.matches()) {
				long days = java.time.LocalDate.of(Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)), Integer.parseInt(m.group(3))).toEpochDay() + DAY0;
				long secs = m.group(4) == null ? 0 : Integer.parseInt(m.group(4)) * 3600L + Integer.parseInt(m.group(5)) * 60 + Integer.parseInt(m.group(6));
				if (m.group(4) != null && (Integer.parseInt(m.group(4)) > 23 || Integer.parseInt(m.group(5)) > 59 || Integer.parseInt(m.group(6)) > 59)) throw new java.time.DateTimeException(t);
				return new long[] {days, vt == 9 ? 0 : secs};
			}
		} catch (java.time.DateTimeException x) {
			// as a value that does not parse
		}
		if (vt == 10) throw new EditError(e.label() + ": a time is HH:mm:ss or yyyy-MM-ddTHH:mm:ss, not " + t + " (use the Crystal Reports designer)");
		throw new EditError(e.label() + ": a date is yyyy-MM-dd or yyyy-MM-ddTHH:mm:ss, not " + t);
	}

	/** As the PromptManager writes a value: Date(2020,02,29), Time(10,30,00), DateTime(2020,02,29,10,30,00). */
	static String whenXml(int vt, long[] dt) {
		java.time.LocalDate d = java.time.LocalDate.ofEpochDay(dt[0] - DAY0);
		String day = String.format("%d,%02d,%02d", d.getYear(), d.getMonthValue(), d.getDayOfMonth());
		String time = String.format("%02d,%02d,%02d", dt[1] / 3600, dt[1] / 60 % 60, dt[1] % 60);
		return vt == 9 ? "Date(" + day + ")" : vt == 10 ? "Time(" + time + ")" : "DateTime(" + day + "," + time + ")";
	}

	/**
	 * A date parameter's limits (oracle x/c15, x/c16): 122's limits flag, and in the 32 bytes after the edit mask s32
	 * days of the minimum then of the maximum (the f64 limits stay 0); a side not set is 1753-01-01 or 9999-12-30. The
	 * PromptManager's HasRangeLimit, Min and Max as Date(y,mm,dd).
	 */
	static byte[] dateLimit(Edit e, Report.Parameter p, byte[] own, boolean max, Object v, List<rptkit.core.Report.Segment> pm) throws EditError {
		if (v == null) throw new EditError(e.label() + ": set " + (max ? "MaximumValue" : "MinimumValue") + " to nothing is not possible on a date parameter in RptKit (use the Crystal Reports designer)");
		long[] dt = when(e, 9, v);
		int q = valuesEnd(own);
		int at = q + 18 + Bytes.strSize(own, q + 18);
		if (at + 8 > own.length) throw new EditError(e.label() + ": this parameter has a layout RptKit does not know (use the Crystal Reports designer)");
		own = Bytes.copy(own);
		boolean was = own[q + 1] != 0;
		int min = Bytes.s32(own, at), mx = Bytes.s32(own, at + 4);
		if (!was || min == -1) min = (int) (java.time.LocalDate.of(1753, 1, 1).toEpochDay() + DAY0);
		if (!was || mx == -1) mx = (int) (java.time.LocalDate.of(9999, 12, 30).toEpochDay() + DAY0);
		if (max) mx = (int) dt[0];
		else min = (int) dt[0];
		own[q + 1] = 1;
		Bytes.put32(own, at, min);
		Bytes.put32(own, at + 4, mx);
		xml(pm, p.name, "HasRangeLimit", "true");
		xml(pm, p.name, max ? "Max" : "Min", whenXml(9, dt));
		return own;
	}

	/**
	 * InitialValues (oracle x/c14, x/c15): the prompt's DefaultValues in the PromptManager, one DiscreteValue each (its
	 * Value as the pick list writes it; a Description is not kept), {@code <DefaultValues/>} when none; the ids after
	 * them move on. 122 stays as it is.
	 */
	static void initialValues(Edit e, Report.Parameter p, byte[] own, Object v, List<rptkit.core.Report.Segment> pm) throws EditError {
		int vt = Bytes.u8(own, valuesAt(own));
		if (vt != 6 && vt != 7 && vt != 9 && vt != 10 && vt != 15)
			throw new EditError(e.label() + ": set InitialValues is not possible on a parameter of this type in RptKit (use the Crystal Reports designer)");
		if (v != null && !(v instanceof List)) throw new EditError(e.label() + ": InitialValues is a list of values, each a value or {\"Value\": ...}");
		List<String> vals = new java.util.ArrayList<>();
		Path path = new Path("InitialValues");
		if (v != null) for (Object o : (List<?>) v) {
			Object val = o instanceof Map ? ((Map<?, ?>) o).get("Value") : o;
			if (val == null) throw new EditError(e.label() + ": an initial value needs Value");
			if (vt == 9 || vt == 10 || vt == 15) vals.add(whenXml(vt, when(e, vt, val)));
			else {
				if (val instanceof String) {
					try {
						new java.math.BigDecimal(((String) val).trim());
					} catch (NumberFormatException x) {
						throw new EditError(e.label() + ": For input string: \"" + val + "\"");
					}
				}
				vals.add(number(Val.decimal(path, val)));
			}
		}
		if (vals.size() > 1 && !p.multiValue) throw new EditError(e.label() + ": set InitialValues with more than one value on a parameter that takes one is not possible in RptKit (use the Crystal Reports designer)");
		boolean done = false;
		java.util.regex.Pattern el = java.util.regex.Pattern.compile("<DefaultValues/>|<DefaultValues xsi:type=\"Values\" id=\"(\\d+)\">.*?</DefaultValues>", java.util.regex.Pattern.DOTALL);
		for (rptkit.core.Report.Segment g : pm) {
			String x = new String(g.plain, java.nio.charset.StandardCharsets.UTF_8);
			List<int[]> spans = new java.util.ArrayList<>(prompts(pm, x, p.name));
			// the parameter's own Object (segment 0) keeps them too, and the runtime reads them there
			java.util.regex.Matcher ob = java.util.regex.Pattern.compile("<Object xsi:type=\"Parameter\" id=\"\\d+\"><Name>" + java.util.regex.Pattern.quote(esc(p.name)) + "</Name>").matcher(x);
			while (ob.find()) {
				int end = x.indexOf("</Object>", ob.end());
				if (end > 0) spans.add(new int[] {ob.start(), end});
			}
			spans.sort((a, b2) -> Integer.compare(a[0], b2[0]));
			for (int si = spans.size() - 1; si >= 0; si--) {
				int[] at = spans.get(si);
				java.util.regex.Matcher m = el.matcher(x).region(at[0], at[1]);
				if (!m.find()) continue;
				int base = 0;
				java.util.regex.Matcher q = ID.matcher(x).region(0, m.start());
				while (q.find()) base = Integer.parseInt(q.group(1));
				int oldCount = 0;
				java.util.regex.Matcher r = ID.matcher(x).region(m.start(), m.end());
				while (r.find()) oldCount++;
				StringBuilder b = new StringBuilder();
				int id = base;
				if (vals.isEmpty()) b.append("<DefaultValues/>");
				else {
					b.append("<DefaultValues xsi:type=\"Values\" id=\"").append(++id).append("\">");
					for (String val : vals)
						b.append("<Value xsi:type=\"DiscreteValue\" id=\"").append(++id).append("\"><IsNull>false</IsNull><IsAll>false</IsAll><Value>")
								.append(esc(val)).append("</Value></Value>");
					b.append("</DefaultValues>");
				}
				int delta = (id - base) - oldCount;
				String tail = x.substring(m.end());
				if (delta != 0) {
					StringBuilder t = new StringBuilder();
					java.util.regex.Matcher w = ID.matcher(tail);
					int from = 0;
					while (w.find()) {
						t.append(tail, from, w.start()).append(" id=\"").append(Integer.parseInt(w.group(1)) + delta).append('"');
						from = w.end();
					}
					t.append(tail.substring(from));
					tail = t.toString();
				}
				x = x.substring(0, m.start()) + b + tail;
				done = true;
			}
			g.plain = x.getBytes(java.nio.charset.StandardCharsets.UTF_8);
		}
		if (!done) throw new EditError(e.label() + ": this parameter's prompt keeps no initial values RptKit can write (use the Crystal Reports designer)");
	}

	/**
	 * Name (oracle pp00, pp01): 122's 113 name (its stored name stays), "?old" references (formula dependencies, field
	 * objects, text elements, the saved data) and {?old} in formula texts; in the PromptManager the parameter's Name and
	 * its MetaObject's Desc, and its prompts' Name.
	 */
	static void rename(Edit e, Report scope, Report.Parameter p, String nu, List<rptkit.core.Report.Segment> pm) throws EditError {
		String old = p.name;
		int index = scope.parameters.indexOf(p);
		xml(pm, old, "Name", nu);
		for (rptkit.core.Report.Segment g : pm) {
			String x = new String(g.plain, java.nio.charset.StandardCharsets.UTF_8);
			java.util.regex.Matcher m = java.util.regex.Pattern.compile("<Desc>" + java.util.regex.Pattern.quote(esc(old)) + "</Desc>(<Type>Parameter</Type>.*?<Object xsi:type=\"Parameter\" id=\"\\d+\"><Name>)"
					+ java.util.regex.Pattern.quote(esc(old)) + "</Name>").matcher(x);
			if (!m.find()) continue;
			x = x.substring(0, m.start()) + "<Desc>" + esc(nu) + "</Desc>" + m.group(1) + esc(nu) + "</Name>" + x.substring(m.end());
			g.plain = x.getBytes(java.nio.charset.StandardCharsets.UTF_8);
		}
		try {
			java.util.regex.Pattern t = java.util.regex.Pattern.compile("\\{\\?" + java.util.regex.Pattern.quote(old) + "\\}");
			String rep = java.util.regex.Matcher.quoteReplacement("{?" + nu + "}");
			for (rptkit.core.Tslv.Record r : e.doc.contents(scope).list()) {
				if (r.tag() != 119) continue;
				Layered l = new Layered(r);
				int l118 = l.level(118);
				if (l118 < 0) continue;
				byte[] own = l.own(l118);
				int n = Bytes.u16(own, 0), q = 2;
				for (int i = 0; i < n; i++) q += Bytes.strSize(own, q) + 3;
				String text = Bytes.str(own, q);
				if (text == null) continue;
				String t2 = t.matcher(text).replaceAll(rep);
				if (t2.equals(text)) continue;
				l.setOwn(l118, Bytes.setStr(own, q, t2));
				l.commit();
			}
			Refs.each(Refs.streams(e.doc, scope), (tag, own) -> {
				byte[] b = own;
				List<int[]> at = Refs.names(b);
				for (int i = at.size() - 1; i >= 0; i--) {
					int q = at.get(i)[0], n = at.get(i)[1];
					if (q + 4 + n > b.length) continue;
					if (!Refs.text(b, q, n).equals("?" + old) || !Refs.isRef(b, q, n, 5, -1)) continue;
					b = Bytes.splice(b, q, 4 + n, Bytes.str("?" + nu));
				}
				return b == own ? null : b;
			});
		} catch (java.io.IOException x) {
			throw new EditError(e.label() + ": " + x.getMessage());
		}
	}

	/** The XML segments of the scope's PromptManager (every one that holds prompts). */
	static List<rptkit.core.Report.Segment> promptSegments(Doc doc, Report scope) {
		List<rptkit.core.Report.Segment> out = new java.util.ArrayList<>();
		for (rptkit.core.Report.Part part : doc.src.codec.parts) {
			if (!part.base().equals("PromptManager") || !part.storage().equals(scope.storage)) continue;
			for (rptkit.core.Report.Segment g : part.segments) if (g.plain != null) out.add(g);
		}
		return out;
	}

	static String esc(String s) { return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;"); }

	/**
	 * The spans of the parameter's Prompt elements in a segment: start of the Prompt, end of its close tag, and the end
	 * of the prompt group (MetaObject) holding it. Segment 0 lists the parameters (a MetaObject per parameter whose
	 * Object has its Name and a PromptGroupRef); the other segments hold the prompt groups by that crobj id, each with
	 * its prompts (named after their parameter in a group of several; older files leave a lone prompt unnamed or name
	 * it "<name> Prompt"). Without a reference, a Prompt named after the parameter is taken.
	 */
	static List<int[]> prompts(List<rptkit.core.Report.Segment> pm, String x, String name) {
		List<int[]> out = new java.util.ArrayList<>();
		String ref = groupRef(pm, name);
		if (ref != null) {
			int i = x.indexOf("<ID>" + ref + "</ID>");
			if (i < 0) return out;
			int end = x.indexOf("</MetaObject>", i);
			if (end < 0) return out;
			List<int[]> all = new java.util.ArrayList<>();
			for (int q = x.indexOf("<Prompt xsi:type=\"Prompt\"", i); q >= 0 && q < end; q = x.indexOf("<Prompt xsi:type=\"Prompt\"", q + 1)) {
				int e = x.indexOf("</Prompt>", q);
				if (e < 0 || e > end) break;
				all.add(new int[] {q, e + 9, end});
			}
			if (all.size() == 1) return all;
			for (int[] at : all) {
				int g = x.indexOf('>', at[0]) + 1;
				if (x.startsWith("<Name>" + esc(name) + "</Name>", g)) out.add(at);
			}
			return out;
		}
		java.util.regex.Matcher m = java.util.regex.Pattern.compile("<Prompt xsi:type=\"Prompt\" id=\"\\d+\">\\s*<Name>" + java.util.regex.Pattern.quote(esc(name)) + "</Name>").matcher(x);
		while (m.find()) {
			int e = x.indexOf("</Prompt>", m.end());
			int end = x.indexOf("</MetaObject>", m.end());
			if (e > 0) out.add(new int[] {m.start(), e + 9, end < 0 ? x.length() : end});
		}
		return out;
	}

	/** Whether the PromptManager lists a parameter of exactly this name (not only in another case). */
	static boolean promptNamed(List<rptkit.core.Report.Segment> pm, String name) {
		String want = "<Name>" + esc(name) + "</Name>";
		for (rptkit.core.Report.Segment g : pm) {
			String x = new String(g.plain, java.nio.charset.StandardCharsets.UTF_8);
			java.util.regex.Matcher m = java.util.regex.Pattern.compile("<Object xsi:type=\"Parameter\" id=\"\\d+\">").matcher(x);
			while (m.find()) if (x.startsWith(want, m.end())) return true;
		}
		return false;
	}

	/** The crobj id of the parameter's prompt group, from the PromptManager's parameter list, or null. */
	static String groupRef(List<rptkit.core.Report.Segment> pm, String name) {
		for (rptkit.core.Report.Segment g : pm) {
			String x = new String(g.plain, java.nio.charset.StandardCharsets.UTF_8);
			for (boolean exact : new boolean[] {true, false}) {
				java.util.regex.Matcher m = java.util.regex.Pattern.compile("<Object xsi:type=\"Parameter\" id=\"\\d+\"><Name>([^<]*)</Name>").matcher(x);
				while (m.find()) {
					String n = m.group(1).replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'").replace("&amp;", "&");
					if (exact ? !n.equals(name) : !n.equalsIgnoreCase(name)) continue;
					int end = x.indexOf("</Object>", m.end());
					int r = x.indexOf("<PromptGroupRef>", m.end());
					if (r < 0 || (end >= 0 && r > end)) continue;
					int re = x.indexOf("</PromptGroupRef>", r);
					if (re > r) return x.substring(r + 16, re);
				}
			}
		}
		return null;
	}

	/** True when the prompt group holding the parameter's prompt has a list of values data source (a dynamic pick list). */
	static boolean dynamic(List<rptkit.core.Report.Segment> pm, String name) {
		for (rptkit.core.Report.Segment g : pm) {
			String x = new String(g.plain, java.nio.charset.StandardCharsets.UTF_8);
			for (int[] at : prompts(pm, x, name)) {
				int close = x.indexOf("</Prompts>", at[1]);
				int lov = close < 0 ? -1 : x.indexOf("<LOVDS", close);
				if (lov > 0 && lov < at[2] && !x.startsWith("<LOVDS xsi:nil=\"true\"/>", lov) && !x.startsWith("<LOVDS/>", lov)) return true;
			}
		}
		return false;
	}

	/** Sets an element of the parameter's Prompt in every segment (value null: xsi:nil). */
	static void xml(List<rptkit.core.Report.Segment> pm, String name, String tag, String value) {
		String nu = value == null ? "<" + tag + " xsi:nil=\"true\"/>" : "<" + tag + ">" + esc(value) + "</" + tag + ">";
		java.util.regex.Pattern el = java.util.regex.Pattern.compile("<" + tag + "(?: xsi:nil=\"true\")?\\s*/>|<" + tag + ">[^<]*</" + tag + ">");
		for (rptkit.core.Report.Segment g : pm) {
			String x = new String(g.plain, java.nio.charset.StandardCharsets.UTF_8);
			List<int[]> spans = prompts(pm, x, name);
			if (spans.isEmpty()) continue;
			StringBuilder b = new StringBuilder();
			int from = 0;
			for (int[] at : spans) {
				java.util.regex.Matcher m = el.matcher(x).region(at[0], at[1]);
				if (!m.find()) continue;
				b.append(x, from, m.start()).append(nu);
				from = m.end();
			}
			b.append(x.substring(from));
			g.plain = b.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8);
		}
	}
}
