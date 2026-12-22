package net.coreprotect.utility;

import java.util.Objects;
import net.coreprotect.command.CommandThrottle;
import net.coreprotect.config.ConfigHandler;
import org.bukkit.command.CommandSender;

public final class LookupThrottle {
    private static final ThreadLocal<LookupThrottle.Claim> CURRENT_LOOKUP = new ThreadLocal<>();

    private LookupThrottle() {
    }

    public static LookupThrottle.Claim acquire(CommandSender sender, long cooldownMillis) {
        if (sender == null) {
            return null;
        }

        CommandThrottle.Claim claim = CommandThrottle.tryAcquire(sender, cooldownMillis);
        return claim == null ? null : new LookupThrottle.Claim(sender.getName(), claim);
    }

    public static LookupThrottle.Claim acquire(String name, long cooldownMillis) {
        CommandThrottle.Claim claim = CommandThrottle.tryAcquire(name, cooldownMillis);
        return claim == null ? null : new LookupThrottle.Claim(name, claim);
    }

    public static void publish(String name, Runnable update) {
        synchronized (ConfigHandler.lookupThrottle != null ? ConfigHandler.lookupThrottle : LookupThrottle.class) {
            LookupThrottle.Claim claim = CURRENT_LOOKUP.get();
            if (claim == null || Objects.equals(claim.name, name) && claim.isCurrent()) {
                update.run();
            }
        }
    }

    public static final class Claim implements AutoCloseable {
        private final String name;
        private final CommandThrottle.Claim delegate;

        private Claim(String name, CommandThrottle.Claim delegate) {
            this.name = name;
            this.delegate = delegate;
        }

        public boolean isCurrent() {
            return this.delegate.isCurrent();
        }

        public void runLookup(Runnable action) {
            if (this.isCurrent()) {
                LookupThrottle.CURRENT_LOOKUP.set(this);

                try {
                    action.run();
                } finally {
                    LookupThrottle.CURRENT_LOOKUP.remove();
                    this.close();
                }
            }
        }

        @Override
        public void close() {
            this.delegate.close();
        }
    }
}
