package net.coreprotect.database;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

public interface ConsumerWriteBatch extends AutoCloseable {
    void begin() throws Exception;

    boolean commit() throws Exception;

    default boolean wasCommitAttempted() {
        return true;
    }

    default boolean wasCommitDefinitelyRejected() {
        return false;
    }

    default Throwable getCommitFailure() {
        return null;
    }

    default Throwable getDeferredFlushFailure() {
        return null;
    }

    default boolean shouldCommit() {
        return false;
    }

    void rollback();

    void executeAtomically(String var1, Database.SavepointOperation var2) throws Exception;

    int resolveUserId(String var1, String var2) throws Exception;

    void recordUsername(String var1, String var2, int var3, int var4) throws Exception;

    void updateDatabaseLock(int var1, int var2) throws Exception;

    void addReference(ConsumerWriteBatch.ReferenceKind var1, int var2, int var3, String var4) throws Exception;

    void addBlock(int var1, int var2, int var3, int var4, int var5, int var6, int var7, int var8, int var9, byte[] var10, byte[] var11, int var12, int var13) throws Exception;

    long addBlockReturningId(int var1, int var2, int var3, int var4, int var5, int var6, int var7, int var8, byte[] var9, byte[] var10, int var11, int var12) throws Exception;

    int addSkull(int var1, String var2, String var3) throws Exception;

    void addContainer(int var1, int var2, int var3, int var4, int var5, int var6, int var7, int var8, int var9, int var10, byte[] var11, int var12, int var13) throws Exception;

    void addEntityContainer(
        int var1, int var2, int var3, int var4, int var5, int var6, int var7, int var8, int var9, int var10, int var11, byte[] var12, int var13, int var14
    ) throws Exception;

    void addItem(int var1, int var2, int var3, int var4, int var5, int var6, int var7, int var8, byte[] var9, int var10, int var11, int var12) throws Exception;

    void addChat(int var1, long var2, int var4, int var5, int var6, int var7, int var8, String var9) throws Exception;

    void addCommand(int var1, long var2, int var4, int var5, int var6, int var7, int var8, String var9) throws Exception;

    void addSession(int var1, int var2, int var3, int var4, int var5, int var6, int var7, int var8) throws Exception;

    void addSign(
        int var1, int var2, int var3, int var4, int var5, int var6, int var7, int var8, int var9, int var10, int var11, int var12, int var13, String[] var14
    ) throws Exception;

    int addEntity(int var1, byte[] var2) throws Exception;

    int addEntitySpawn(
        int var1,
        Long var2,
        Integer var3,
        UUID var4,
        int var5,
        int var6,
        double var7,
        double var9,
        double var11,
        double var13,
        double var15,
        double var17,
        float var19,
        float var20,
        byte[] var21,
        int var22
    ) throws Exception;

    void linkEntitySpawnBlock(int var1, long var2) throws Exception;

    void linkEntitySpawnKill(UUID var1, int var2) throws Exception;

    boolean checkpointEntitySpawn(int var1, int var2, double var3, double var5, double var7, float var9, float var10) throws Exception;

    void addEntityInteraction(int var1, int var2, int var3, int var4, int var5, int var6, int var7, int var8, int var9, byte[] var10, int var11) throws Exception;

    void updateRolledBack(int var1, int var2, List<Long> var3) throws Exception;

    default void updateRolledBackRows(int target, int rolledBack, List<Object[]> rows) throws Exception {
        List<Long> rowIds = new ArrayList<>(rows.size());

        for (Object[] row : rows) {
            rowIds.add((Long)row[0]);
        }

        this.updateRolledBack(target, rolledBack, rowIds);
    }

    ConsumerEntitySpawnUpdates entitySpawnUpdates() throws Exception;

    @Override
    void close() throws Exception;

    enum ReferenceKind {
        ART,
        BLOCK_DATA,
        ENTITY,
        MATERIAL,
        WORLD;
    }
}
