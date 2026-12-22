package net.coreprotect.model.action;

public final class SignActions {
    public static final int BREAK = 0;
    public static final int PLACE = 1;
    public static final int EDIT = 2;
    public static final int BEFORE = 3;

    private SignActions() {
        throw new IllegalStateException("Model class");
    }

    public static String getActionString(int action) {
        switch (action) {
            case 0:
                return "break";
            case 1:
                return "place";
            case 2:
                return "edit";
            default:
                return "unknown";
        }
    }
}
