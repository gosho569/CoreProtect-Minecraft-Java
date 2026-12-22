package net.coreprotect.model.lookup;

import java.util.List;
import java.util.Map;
import net.coreprotect.model.action.EntityActionFilter;
import org.bukkit.Location;

public final class StandardLookupRequest {
    public final StandardLookupRequest.Filters filters;
    public final StandardLookupRequest.Scope scope;
    public final int page;
    public final int pageSize;
    public final LookupOutputMode outputMode;
    public final LookupRollbackState rollbackState;
    public final StandardLookupRequest.Origin origin;
    public final boolean requiresLookupPermission;

    public StandardLookupRequest(
        StandardLookupRequest.Filters filters,
        StandardLookupRequest.Scope scope,
        int page,
        int pageSize,
        LookupOutputMode outputMode,
        LookupRollbackState rollbackState
    ) {
        this(filters, scope, page, pageSize, outputMode, rollbackState, StandardLookupRequest.Origin.LOOKUP);
    }

    public StandardLookupRequest(
        StandardLookupRequest.Filters filters,
        StandardLookupRequest.Scope scope,
        int page,
        int pageSize,
        LookupOutputMode outputMode,
        LookupRollbackState rollbackState,
        StandardLookupRequest.Origin origin
    ) {
        this(filters, scope, page, pageSize, outputMode, rollbackState, origin, origin == StandardLookupRequest.Origin.LOOKUP);
    }

    public StandardLookupRequest(
        StandardLookupRequest.Filters filters,
        StandardLookupRequest.Scope scope,
        int page,
        int pageSize,
        LookupOutputMode outputMode,
        LookupRollbackState rollbackState,
        StandardLookupRequest.Origin origin,
        boolean requiresLookupPermission
    ) {
        this.filters = filters;
        this.scope = scope;
        this.page = page;
        this.pageSize = pageSize;
        this.outputMode = outputMode;
        this.rollbackState = rollbackState;
        this.origin = origin;
        this.requiresLookupPermission = requiresLookupPermission;
    }

    public StandardLookupRequest forPage(int page, int pageSize) {
        return new StandardLookupRequest(
            this.filters, this.scope, page, pageSize, this.outputMode, this.rollbackState, this.origin, this.requiresLookupPermission
        );
    }

    public StandardLookupRequest forSession(int resolvedWorldId) {
        StandardLookupRequest.Scope resolvedScope = new StandardLookupRequest.Scope(
            this.scope.location,
            this.scope.x,
            this.scope.y,
            this.scope.z,
            this.scope.worldId,
            resolvedWorldId,
            null,
            this.scope.startTime,
            this.scope.endTime,
            this.scope.radius
        );
        LookupOutputMode savedMode = this.outputMode == LookupOutputMode.COUNT ? LookupOutputMode.DETAIL : this.outputMode;
        return new StandardLookupRequest(
            this.filters, resolvedScope, this.page, this.pageSize, savedMode, this.rollbackState, this.origin, this.requiresLookupPermission
        );
    }

    public static final class Filters {
        public final List<String> users;
        public final List<Object> includedBlocks;
        public final Map<Object, Boolean> excludedBlocks;
        public final List<String> excludedUsers;
        public final List<Integer> actions;
        public final EntityActionFilter entityActions;
        public final List<String> messages;

        public Filters(
            List<String> users,
            List<Object> includedBlocks,
            Map<Object, Boolean> excludedBlocks,
            List<String> excludedUsers,
            List<Integer> actions,
            EntityActionFilter entityActions,
            List<String> messages
        ) {
            this.users = List.copyOf(users);
            this.includedBlocks = List.copyOf(includedBlocks);
            this.excludedBlocks = Map.copyOf(excludedBlocks);
            this.excludedUsers = List.copyOf(excludedUsers);
            this.actions = List.copyOf(actions);
            this.entityActions = entityActions;
            this.messages = List.copyOf(messages);
        }
    }

    public enum Origin {
        LOOKUP,
        NEAR,
        INSPECT;
    }

    public static final class Scope {
        private final Location location;
        public final int x;
        public final int y;
        public final int z;
        public final int worldId;
        public final int explicitWorldId;
        public final String pendingWorldName;
        public final long startTime;
        public final long endTime;
        private final Integer[] radius;

        public Scope(
            Location location, int x, int y, int z, int worldId, int explicitWorldId, String pendingWorldName, long startTime, long endTime, Integer[] radius
        ) {
            this.location = location == null ? null : location.clone();
            this.x = x;
            this.y = y;
            this.z = z;
            this.worldId = worldId;
            this.explicitWorldId = explicitWorldId;
            this.pendingWorldName = pendingWorldName;
            this.startTime = startTime;
            this.endTime = endTime;
            this.radius = radius == null ? null : (Integer[])radius.clone();
        }

        public Location location() {
            return this.location == null ? null : this.location.clone();
        }

        public Integer[] radius() {
            return this.radius == null ? null : (Integer[])this.radius.clone();
        }
    }
}
