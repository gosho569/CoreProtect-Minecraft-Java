package net.coreprotect.model.action;

import java.util.Collection;

public enum EntityActionFilter {
    DEFAULT(false, false, false),
    NONE(true, false, false),
    ALIASED(true, true, false),
    SPAWNED(true, false, true),
    ALL(true, true, true);

    private final boolean explicit;
    private final boolean aliased;
    private final boolean spawned;

    EntityActionFilter(boolean explicit, boolean aliased, boolean spawned) {
        this.explicit = explicit;
        this.aliased = aliased;
        this.spawned = spawned;
    }

    public boolean includesPlacedSpawn(Collection<Integer> actions, boolean includeByDefault) {
        return !this.explicit ? includesExactAction(actions, 13, includeByDefault) : this.aliased && actions.contains(1);
    }

    public boolean includesSpawnedEntity(Collection<Integer> actions, boolean includeByDefault) {
        return !this.explicit ? includesExactAction(actions, 13, includeByDefault) : this.spawned && actions.contains(13);
    }

    public boolean includesVehicleKill(Collection<Integer> actions, boolean includeByDefault) {
        return !this.explicit ? includesExactAction(actions, 3, includeByDefault) : this.aliased && actions.contains(0);
    }

    public boolean includesKilledEntity(Collection<Integer> actions, boolean includeByDefault) {
        return !this.explicit ? includesExactAction(actions, 3, includeByDefault) : actions.contains(3);
    }

    public boolean includesAnySpawn(Collection<Integer> actions, boolean includeByDefault) {
        return this.includesPlacedSpawn(actions, includeByDefault) || this.includesSpawnedEntity(actions, includeByDefault);
    }

    public boolean includesAnyKill(Collection<Integer> actions, boolean includeByDefault) {
        return this.includesVehicleKill(actions, includeByDefault) || this.includesKilledEntity(actions, includeByDefault);
    }

    public boolean includesAnyEntity(Collection<Integer> actions, boolean includeByDefault) {
        return this.includesAnySpawn(actions, includeByDefault) || this.includesAnyKill(actions, includeByDefault);
    }

    public EntityActionFilter merge(EntityActionFilter other) {
        if (this == DEFAULT) {
            return other;
        } else {
            return other != DEFAULT && this != other ? from(this.aliased || other.aliased, this.spawned || other.spawned) : this;
        }
    }

    private static EntityActionFilter from(boolean aliased, boolean spawned) {
        if (aliased && spawned) {
            return ALL;
        } else if (aliased) {
            return ALIASED;
        } else {
            return spawned ? SPAWNED : NONE;
        }
    }

    private static boolean includesExactAction(Collection<Integer> actions, int action, boolean includeByDefault) {
        return actions.contains(action) || actions.isEmpty() && includeByDefault;
    }
}
