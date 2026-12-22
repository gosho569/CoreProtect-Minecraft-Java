package net.coreprotect.database;

import java.util.List;
import java.util.UUID;
import net.coreprotect.model.entity.EntityContainerRollbackUpdate;
import net.coreprotect.model.entity.EntitySpawnData;
import net.coreprotect.model.entity.EntitySpawnIdentity;

public interface ConsumerEntitySpawnUpdates extends AutoCloseable {
    default void prefetch(List<EntitySpawnData> updates) throws Exception {
    }

    EntitySpawnIdentity apply(EntitySpawnData var1);

    void applyCombined(EntityContainerRollbackUpdate var1, Database.SavepointOperation var2);

    void identityFound(UUID var1);

    void afterCommit(boolean var1);

    void afterRetain();

    void afterDiscard();

    @Override
    void close() throws Exception;
}
