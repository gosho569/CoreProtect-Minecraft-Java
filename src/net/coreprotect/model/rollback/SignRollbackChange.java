package net.coreprotect.model.rollback;

import java.util.Collection;
import java.util.Collections;
import java.util.List;
import net.coreprotect.model.SignState;
import org.bukkit.Material;

public final class SignRollbackChange {
    private final SignState after;
    private final boolean front;
    private final List<?> included;
    private final List<?> excluded;
    private SignState before;

    public SignRollbackChange(SignState after, boolean front) {
        this(after, front, Collections.emptyList(), Collections.emptyList());
    }

    public SignRollbackChange(SignState after, boolean front, Collection<?> included, Collection<?> excluded) {
        this.after = after;
        this.front = front;
        this.included = List.copyOf(included);
        this.excluded = List.copyOf(excluded);
    }

    public SignState getAfter() {
        return this.after;
    }

    public SignState getBefore() {
        return this.before;
    }

    public void setBefore(SignState before) {
        this.before = before;
    }

    public boolean isFront() {
        return this.front;
    }

    public boolean allows(Material type) {
        return (this.included.isEmpty() || contains(this.included, type)) && !contains(this.excluded, type);
    }

    private static boolean contains(List<?> types, Material type) {
        return types.contains(type) || types.contains(type.getKey().toString()) || types.contains(type.name());
    }
}
