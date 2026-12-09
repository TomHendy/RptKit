package rptkit.core.edit;

import rptkit.core.FormulaReport;
import rptkit.core.formula.Diagnostic;
import rptkit.core.formula.FormulaChecker;
import rptkit.core.model.Rec;
import rptkit.core.model.Report;

/**
 * A picture's own settings (oracle probes pc1..pc5 in the layout work directory, notes.txt):
 * - PictureFormat.LeftCropping, TopCropping, RightCropping, BottomCropping: the picture format record 9 keeps each
 *   twice, first as a placement value (u16 below 0x8000, else u32 with its top bit set) and then as s32 after the
 *   scale (PictureParts.crop). The size and the scale stay as they are (the runtime reads the original size back as
 *   the size plus the cropping). A negative one is refused with rptkit's words; there is no upper limit (probe
 *   cr70000);
 * - GraphicLocationFormula: a string condition formula in the last slot (13) of the object format record 253, named
 *   "-graphicLocation-n" like the other hooks; null or "" takes it away.
 */
public final class PictureHandlers {
	private PictureHandlers() {}

	static final String[] CROPS = {"LeftCropping", "TopCropping", "RightCropping", "BottomCropping"};
	static final ConditionHandlers.Slot LOCATION = new ConditionHandlers.Slot(253, 13, "graphicLocation", ConditionHandlers.S);

	/** What rptkit lists a BLOB field object's settable properties as. */
	static final String BLOB_PROPS = "Border, BorderMargins, DataSourceName, Format, Height, Kind, Left, LinkedURI, Name, OriginalHeight, OriginalWidth, "
			+ "PictureFormat, ReplacementConditionFormulas, ReportPartBookmark, SectionCode, SectionName, Top, Version, Width, Xscaling, Yscaling";

	/** What rptkit lists a Flash object's settable properties as (oracle probe fv13). */
	static final String FLASH_PROPS = "Border, BorderMargins, CrossTab, EmbedFile, FallBackImage, FallBackImageLocation, FallBackImageType, "
			+ "FlashDataBindingList, Format, Height, InternalXTab, Kind, Left, LinkedURI, Name, OleItemId, OriginalHeight, OriginalWidth, PictFormat, "
			+ "ReplacementConditionFormulas, ReportPartBookmark, SectionCode, SectionName, SwfDataBlockLength, SwfFile, SwfFileLocation, SwfStreamID, "
			+ "SwfURL, Top, Version, Width, XCDataBindingCol, XCDataBindingData, XCDataBindingRow";

	public static void register(Registry r) {
		r.objectProp(new Registry.ObjectProp() {
			@Override public boolean claims(Report.Obj o, Path p) {
				if (o.rec.kid(9) == null) return false;
				if (p.size() == 1 && p.key(0) == null) return p.name(0).equals("GraphicLocationFormula");
				return p.size() == 2 && p.key(0) == null && p.key(1) == null && p.name(0).equals("PictureFormat") && crop(p.name(1)) >= 0;
			}

			@Override public void set(Edit e, Report.Obj o, Path p, Object v) throws EditError {
				// a BLOB field object (177) has a picture format too, but neither of these (layout verification, cases 0039, 0040)
				if (o.tag == 177) {
					if (p.size() == 1) throw new EditError(e.label() + ": BlobFieldObject has no property " + p.name(0) + " that can be set (it has " + BLOB_PROPS + ")");
					throw new EditError(e.label() + ": only a picture is cropped");
				}
				// a Flash object's picture neither (oracle probe fv13 and the flash cases)
				if (o.tag == 386) {
					if (p.size() == 1) throw new EditError(e.label() + ": FlashObject has no property " + p.name(0) + " that can be set (it has " + FLASH_PROPS + ")");
					throw new EditError(e.label() + ": only a picture is cropped");
				}
				if (p.size() == 1) {
					Rec holder = o.rec.kid(253);
					if (holder == null) throw new EditError(e.label() + ": " + p + ": the object has no record for it");
					ConditionHandlers.setSlot(e, holder, LOCATION, p, v);
					// one that names a field the report does not have is kept, with the runtime's parse error (case 0031:
					// {?nope}); one that compiles but does not give text, with rptkit's warning (setP: "1 + 2")
					String text = v instanceof java.util.Map ? (((java.util.Map<?, ?>) v).get("Text") == null ? null : String.valueOf(((java.util.Map<?, ?>) v).get("Text")))
							: v == null ? null : String.valueOf(v);
					boolean basic = v instanceof java.util.Map && "Basic".equals(((java.util.Map<?, ?>) v).get("Syntax"));
					if (text != null && !text.isEmpty()) {
						ConditionHandlers.Checked c = ConditionHandlers.check(e.scope(), text, basic, ConditionHandlers.S);
						if (c.syntax != null) return;
						Diagnostic unknown = unknownField(e.scope(), text, basic);
						if (unknown != null) e.warn(e.label() + ": " + p + ": the formula has an error: The formula could not be parsed properly. at '" + unknown.at
								+ "':\nThis field name is not known.");
						else if (!c.typeOk) e.warn(e.label() + ": " + p + ": the formula must give text, the picture's file or URL");
					}
					return;
				}
				int i = crop(p.name(1));
				int n = Val.integer(p, v);
				if (n < 0) throw new EditError(e.label() + ": " + p + " cannot be negative");
				Layered l = new Layered(o.rec.kid(9).src);
				byte[] b = l.own(0);
				if (b.length < 32) throw new EditError(e.label() + ": " + p + ": the picture's format record is too short");
				l.setOwn(0, PictureParts.crop(b, i, n));
				l.commit();
			}
		});
	}

	/** The first field the formula names that the report does not have, or null. */
	static Diagnostic unknownField(Report scope, String text, boolean basic) {
		FormulaChecker.Result r = FormulaChecker.check(text, basic ? FormulaChecker.Syntax.BASIC : FormulaChecker.Syntax.CRYSTAL, FormulaChecker.Context.CONDITION,
				FormulaReport.symbols(scope));
		for (Diagnostic d : r.errors()) if (d.code.equals("unknown-field")) return d;
		for (Diagnostic d : r.warnings()) if (d.code.equals("unknown-field")) return d;
		return null;
	}

	static int crop(String name) {
		for (int i = 0; i < CROPS.length; i++) if (CROPS[i].equals(name)) return i;
		return -1;
	}
}
