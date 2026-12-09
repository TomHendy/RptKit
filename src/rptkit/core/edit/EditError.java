package rptkit.core.edit;

/** An edit that cannot be made: the message names what is wrong (the engine adds "edit N: <target>: "). */
public final class EditError extends Exception {
	private static final long serialVersionUID = 1L;
	public EditError(String message) { super(message); }
}
