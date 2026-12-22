package net.coreprotect.model.rollback;

import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import org.bukkit.command.BlockCommandSender;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

public final class SavedRollbackStore {
    private final Map<Object, SavedRollbackEntry> entries = new HashMap<>();
    private final Map<List<Object>, SavedRollbackEntry> byCompatList = new IdentityHashMap<>();
    private long generation;

    public synchronized long generation() {
        return this.generation;
    }

    public synchronized boolean rememberIfCurrent(CommandSender sender, SavedRollbackEntry entry, Map<String, List<Object>> legacyMirror) {
        if (sender != null && entry != null && entry.origin() != null && entry.origin().isCurrent(sender, this)) {
            this.pruneClearedConnectionsLocked(legacyMirror);
            Object key = entry.origin().senderKey();
            SavedRollbackEntry previous = this.entries.put(key, entry);
            if (previous != null) {
                this.byCompatList.remove(previous.compatList());
            }

            this.byCompatList.put(entry.compatList(), entry);
            if (legacyMirror != null && sender.getName() != null) {
                synchronized (legacyMirror) {
                    legacyMirror.put(sender.getName(), entry.compatList());
                }
            }

            return true;
        } else {
            return false;
        }
    }

    public synchronized List<Object> resolveForCommand(CommandSender sender, Map<String, List<Object>> legacyMirror) {
        if (sender == null) {
            return null;
        }

        this.pruneClearedConnectionsLocked(legacyMirror);
        Object key = SavedOrigin.senderKey(sender);
        SavedRollbackEntry entry = key != null ? this.entries.get(key) : null;
        if (entry != null) {
            if (!entry.origin().isCurrent(sender, this)) {
                this.removeEntryLocked(key, entry, sender.getName(), legacyMirror);
                return null;
            }

            if (!(sender instanceof BlockCommandSender) && legacyMirror != null && sender.getName() != null) {
                List<Object> mirrored = legacyMirror.get(sender.getName());
                if (mirrored != null && mirrored != entry.compatList() && !this.byCompatList.containsKey(mirrored)) {
                    return SavedOrigin.isRuntimeFenceBroken() ? null : mirrored;
                }
            }

            return entry.compatList();
        } else {
            if (legacyMirror != null && sender.getName() != null) {
                List<Object> mirrored = legacyMirror.get(sender.getName());
                if (mirrored != null && !this.byCompatList.containsKey(mirrored)) {
                    return SavedOrigin.isRuntimeFenceBroken() ? null : mirrored;
                }
            }

            return null;
        }
    }

    public synchronized SavedRollbackEntry entryFor(CommandSender sender, List<Object> savedRollback) {
        if (savedRollback == null) {
            return null;
        }

        SavedRollbackEntry entry = this.byCompatList.get(savedRollback);
        if (entry == null) {
            return null;
        }

        Object key = SavedOrigin.senderKey(sender);
        return key != null && this.entries.get(key) == entry && entry.origin().isCurrent(sender, this) ? entry : null;
    }

    public synchronized RollbackRowSnapshot snapshotFor(CommandSender sender, List<Object> savedRollback) {
        SavedRollbackEntry entry = this.entryFor(sender, savedRollback);
        return entry != null ? entry.snapshot() : null;
    }

    public synchronized boolean isOriginCurrent(CommandSender sender, List<Object> savedRollback) {
        if (sender == null) {
            return false;
        }

        if (savedRollback == null) {
            return !SavedOrigin.isRuntimeFenceBroken();
        }

        SavedRollbackEntry entry = this.byCompatList.get(savedRollback);
        return entry == null
            ? !SavedOrigin.isRuntimeFenceBroken()
            : this.entries.get(entry.origin().senderKey()) == entry && entry.origin().isCurrent(sender, this);
    }

    public synchronized boolean consumeIfCurrent(CommandSender sender, List<Object> savedRollback, Map<String, List<Object>> legacyMirror) {
        if (sender != null && savedRollback != null) {
            this.pruneClearedConnectionsLocked(legacyMirror);
            SavedRollbackEntry registered = this.byCompatList.get(savedRollback);
            if (registered != null) {
                Object key = SavedOrigin.senderKey(sender);
                if (key != null && this.entries.get(key) == registered && registered.origin().isCurrent(sender, this)) {
                    if (!(sender instanceof BlockCommandSender) && legacyMirror != null && sender.getName() != null) {
                        synchronized (legacyMirror) {
                            if (legacyMirror.get(sender.getName()) != savedRollback) {
                                return false;
                            }

                            legacyMirror.remove(sender.getName());
                        }
                    } else if (legacyMirror != null && sender.getName() != null) {
                        synchronized (legacyMirror) {
                            if (legacyMirror.get(sender.getName()) == savedRollback) {
                                legacyMirror.remove(sender.getName());
                            }
                        }
                    }

                    this.entries.remove(key);
                    this.byCompatList.remove(savedRollback);
                    return true;
                } else {
                    return false;
                }
            } else if (!SavedOrigin.isRuntimeFenceBroken() && legacyMirror != null && sender.getName() != null) {
                synchronized (legacyMirror) {
                    if (legacyMirror.get(sender.getName()) != savedRollback) {
                        return false;
                    }

                    legacyMirror.remove(sender.getName());
                    return true;
                }
            } else {
                return false;
            }
        } else {
            return false;
        }
    }

    public synchronized void clearConnection(Player player, Map<String, List<Object>> legacyMirror) {
        if (player != null) {
            this.pruneClearedConnectionsLocked(legacyMirror);
            SavedOrigin.PlayerConnectionKey key = new SavedOrigin.PlayerConnectionKey(player);
            SavedRollbackEntry removed = this.entries.remove(key);
            if (removed != null) {
                this.byCompatList.remove(removed.compatList());
                if (legacyMirror != null && player.getName() != null) {
                    synchronized (legacyMirror) {
                        if (legacyMirror.get(player.getName()) == removed.compatList()) {
                            legacyMirror.remove(player.getName());
                        }
                    }
                }
            }
        }
    }

    public synchronized void clearAll(Map<String, List<Object>> legacyMirror) {
        this.generation++;
        this.entries.clear();
        this.byCompatList.clear();
        if (legacyMirror != null) {
            synchronized (legacyMirror) {
                legacyMirror.clear();
            }
        }
    }

    private void removeEntryLocked(Object key, SavedRollbackEntry entry, String senderName, Map<String, List<Object>> legacyMirror) {
        this.entries.remove(key);
        this.byCompatList.remove(entry.compatList());
        if (legacyMirror != null && senderName != null) {
            synchronized (legacyMirror) {
                if (legacyMirror.get(senderName) == entry.compatList()) {
                    legacyMirror.remove(senderName);
                }
            }
        }
    }

    private void pruneClearedConnectionsLocked(Map<String, List<Object>> legacyMirror) {
        Iterator<Entry<Object, SavedRollbackEntry>> iterator = this.entries.entrySet().iterator();

        while (iterator.hasNext()) {
            Entry<Object, SavedRollbackEntry> mapEntry = iterator.next();
            Object key = mapEntry.getKey();
            if (key instanceof SavedOrigin.PlayerConnectionKey && ((SavedOrigin.PlayerConnectionKey)key).isCleared()) {
                SavedRollbackEntry pruned = mapEntry.getValue();
                this.byCompatList.remove(pruned.compatList());
                iterator.remove();
                if (legacyMirror != null) {
                    String senderName = pruned.origin() != null ? pruned.origin().senderName() : null;
                    synchronized (legacyMirror) {
                        if (senderName != null) {
                            if (legacyMirror.get(senderName) == pruned.compatList()) {
                                legacyMirror.remove(senderName);
                            }
                        } else {
                            legacyMirror.values().removeIf(value -> value == pruned.compatList());
                        }
                    }
                }
            }
        }
    }
}
