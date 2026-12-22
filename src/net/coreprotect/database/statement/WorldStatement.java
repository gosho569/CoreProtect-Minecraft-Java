package net.coreprotect.database.statement;

import net.coreprotect.database.ConsumerWriteBatch;
import net.coreprotect.database.Database;
import net.coreprotect.database.ConsumerWriteBatch.ReferenceKind;

public class WorldStatement {
    private WorldStatement() {
        throw new IllegalStateException("Database class");
    }

    public static void insert(ConsumerWriteBatch batch, int batchCount, int id, String world) {
        try {
            batch.addReference(ReferenceKind.WORLD, batchCount, id, world);
        } catch (Exception e) {
            Database.handleWriteFailure(e);
        }
    }
}
