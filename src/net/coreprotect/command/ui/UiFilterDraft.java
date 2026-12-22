package net.coreprotect.command.ui;

public final class UiFilterDraft {
    public static final UiFilterDraft EMPTY = builder().build();
    private final String users;
    private final String time;
    private final String radius;
    private final String coordinates;
    private final String rollbackState;
    private final String action;
    private final String include;
    private final String exclude;
    private final String filter;
    private final String viewMode;
    private final int rows;
    private final boolean preview;
    private final boolean verbose;
    private final boolean nearMode;

    private UiFilterDraft(UiFilterDraft.Builder builder) {
        this.users = nonNull(builder.users);
        this.time = nonNull(builder.time);
        this.radius = nonNull(builder.radius);
        this.coordinates = nonNull(builder.coordinates);
        this.rollbackState = nonNull(builder.rollbackState);
        this.action = nonNull(builder.action);
        this.include = nonNull(builder.include);
        this.exclude = nonNull(builder.exclude);
        this.filter = nonNull(builder.filter);
        this.viewMode = nonNull(builder.viewMode);
        this.rows = Math.max(0, builder.rows);
        this.preview = builder.preview;
        this.verbose = builder.verbose;
        this.nearMode = builder.nearMode;
    }

    private static String nonNull(String value) {
        return value == null ? "" : value;
    }

    public static UiFilterDraft.Builder builder() {
        return new UiFilterDraft.Builder();
    }

    public UiFilterDraft.Builder toBuilder() {
        return new UiFilterDraft.Builder()
            .users(this.users)
            .time(this.time)
            .radius(this.radius)
            .coordinates(this.coordinates)
            .rollbackState(this.rollbackState)
            .action(this.action)
            .include(this.include)
            .exclude(this.exclude)
            .filter(this.filter)
            .viewMode(this.viewMode)
            .rows(this.rows)
            .preview(this.preview)
            .verbose(this.verbose)
            .nearMode(this.nearMode);
    }

    public String users() {
        return this.users;
    }

    public String time() {
        return this.time;
    }

    public String radius() {
        return this.radius;
    }

    public String coordinates() {
        return this.coordinates;
    }

    public String rollbackState() {
        return this.rollbackState;
    }

    public String action() {
        return this.action;
    }

    public String include() {
        return this.include;
    }

    public String exclude() {
        return this.exclude;
    }

    public String filter() {
        return this.filter;
    }

    public String viewMode() {
        return this.viewMode;
    }

    public int rows() {
        return this.rows;
    }

    public boolean preview() {
        return this.preview;
    }

    public boolean verbose() {
        return this.verbose;
    }

    public boolean nearMode() {
        return this.nearMode;
    }

    public static final class Builder {
        private String users = "";
        private String time = "";
        private String radius = "";
        private String coordinates = "";
        private String rollbackState = "";
        private String action = "";
        private String include = "";
        private String exclude = "";
        private String filter = "";
        private String viewMode = "";
        private int rows;
        private boolean preview = true;
        private boolean verbose;
        private boolean nearMode;

        private Builder() {
        }

        public UiFilterDraft.Builder users(String users) {
            this.users = UiFilterDraft.nonNull(users);
            return this;
        }

        public UiFilterDraft.Builder time(String time) {
            this.time = UiFilterDraft.nonNull(time);
            return this;
        }

        public UiFilterDraft.Builder radius(String radius) {
            this.radius = UiFilterDraft.nonNull(radius);
            return this;
        }

        public UiFilterDraft.Builder coordinates(String coordinates) {
            this.coordinates = UiFilterDraft.nonNull(coordinates);
            return this;
        }

        public UiFilterDraft.Builder rollbackState(String rollbackState) {
            this.rollbackState = UiFilterDraft.nonNull(rollbackState);
            return this;
        }

        public UiFilterDraft.Builder action(String action) {
            this.action = UiFilterDraft.nonNull(action);
            return this;
        }

        public UiFilterDraft.Builder include(String include) {
            this.include = UiFilterDraft.nonNull(include);
            return this;
        }

        public UiFilterDraft.Builder exclude(String exclude) {
            this.exclude = UiFilterDraft.nonNull(exclude);
            return this;
        }

        public UiFilterDraft.Builder filter(String filter) {
            this.filter = UiFilterDraft.nonNull(filter);
            return this;
        }

        public UiFilterDraft.Builder viewMode(String viewMode) {
            this.viewMode = UiFilterDraft.nonNull(viewMode);
            return this;
        }

        public UiFilterDraft.Builder rows(int rows) {
            this.rows = Math.max(0, rows);
            return this;
        }

        public UiFilterDraft.Builder preview(boolean preview) {
            this.preview = preview;
            return this;
        }

        public UiFilterDraft.Builder verbose(boolean verbose) {
            this.verbose = verbose;
            return this;
        }

        public UiFilterDraft.Builder nearMode(boolean nearMode) {
            this.nearMode = nearMode;
            return this;
        }

        public UiFilterDraft build() {
            return new UiFilterDraft(this);
        }
    }
}
