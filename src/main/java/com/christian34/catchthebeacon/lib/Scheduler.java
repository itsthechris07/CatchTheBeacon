package com.christian34.catchthebeacon.lib;

import com.christian34.catchthebeacon.CatchTheBeacon;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Entity;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitTask;
import org.jetbrains.annotations.NotNull;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * Runs tasks on Paper and on Folia.
 * <p>
 * Paper has one main thread: everything runs there with the Bukkit scheduler, as before (also in the tests).
 * Folia ticks regions of the worlds on several threads: an entity (player) may only be changed on the thread of its
 * region ({@link #run(Entity, Runnable)}), a block on the thread of its region ({@link #run(Location, Runnable)}) and
 * the rest (games, countdowns) runs on the global region thread ({@link #global(Runnable)}).
 */
public final class Scheduler {
    /**
     * true on Folia (and its forks): regions are ticked on several threads
     */
    public static final boolean FOLIA = classExists("io.papermc.paper.threadedregions.RegionizedServer");
    private static final long MILLIS_PER_TICK = 50;

    private Scheduler() {
    }

    /**
     * a scheduled task, cancel it with {@link #cancel()}
     */
    public interface Task {
        void cancel();
    }

    private static boolean classExists(String name) {
        try {
            Class.forName(name);
            return true;
        } catch (ClassNotFoundException ex) {
            return false;
        }
    }

    private static Plugin plugin() {
        return CatchTheBeacon.getInstance();
    }

    private static Task of(BukkitTask task) {
        return task::cancel;
    }

    private static Task of(ScheduledTask task) {
        return task::cancel;
    }

    // ---- global (games, countdowns, everything that isn't bound to a player or block) ----

    /**
     * runs the task in the next tick
     */
    public static Task global(@NotNull Runnable task) {
        if (FOLIA) return of(Bukkit.getGlobalRegionScheduler().run(plugin(), t -> task.run()));
        return of(Bukkit.getScheduler().runTask(plugin(), task));
    }

    public static Task globalLater(@NotNull Runnable task, long delayTicks) {
        if (FOLIA) {
            return of(Bukkit.getGlobalRegionScheduler().runDelayed(plugin(), t -> task.run(), Math.max(1, delayTicks)));
        }
        return of(Bukkit.getScheduler().runTaskLater(plugin(), task, delayTicks));
    }

    public static Task globalTimer(@NotNull Runnable task, long delayTicks, long periodTicks) {
        if (FOLIA) {
            return of(Bukkit.getGlobalRegionScheduler().runAtFixedRate(plugin(), t -> task.run(),
                    Math.max(1, delayTicks), Math.max(1, periodTicks)));
        }
        return of(Bukkit.getScheduler().runTaskTimer(plugin(), task, delayTicks, periodTicks));
    }

    // ---- entities (players) ----

    /**
     * runs the task now if the entity may be changed on this thread, otherwise in the next tick of its region
     * (on Paper: now on the main thread, otherwise in the next tick). Nothing happens if the entity is removed
     * (player left) before.
     */
    public static void run(@NotNull Entity entity, @NotNull Runnable task) {
        if (FOLIA) {
            if (Bukkit.isOwnedByCurrentRegion(entity)) {
                task.run();
            } else {
                entity.getScheduler().run(plugin(), t -> task.run(), null);
            }
            return;
        }
        if (Bukkit.isPrimaryThread()) {
            task.run();
        } else {
            Bukkit.getScheduler().runTask(plugin(), task);
        }
    }

    /**
     * runs the task in the next tick of the entity's region (on Paper: in the next tick)
     */
    public static Task next(@NotNull Entity entity, @NotNull Runnable task) {
        if (FOLIA) return of(entity.getScheduler().run(plugin(), t -> task.run(), null));
        return of(Bukkit.getScheduler().runTask(plugin(), task));
    }

    public static Task later(@NotNull Entity entity, @NotNull Runnable task, long delayTicks) {
        if (FOLIA) {
            ScheduledTask scheduled = entity.getScheduler().runDelayed(plugin(), t -> task.run(), null,
                    Math.max(1, delayTicks));
            return scheduled == null ? () -> { } : of(scheduled);
        }
        return of(Bukkit.getScheduler().runTaskLater(plugin(), task, delayTicks));
    }

    public static Task timer(@NotNull Entity entity, @NotNull Runnable task, long delayTicks, long periodTicks) {
        if (FOLIA) {
            ScheduledTask scheduled = entity.getScheduler().runAtFixedRate(plugin(), t -> task.run(), null,
                    Math.max(1, delayTicks), Math.max(1, periodTicks));
            return scheduled == null ? () -> { } : of(scheduled);
        }
        return of(Bukkit.getScheduler().runTaskTimer(plugin(), task, delayTicks, periodTicks));
    }

    /**
     * runs the task in the next tick where the sender may be used: the region of a player, otherwise the global one
     * (e.g. to answer a command after data was loaded asynchronously)
     */
    public static Task forSender(@NotNull CommandSender sender, @NotNull Runnable task) {
        if (sender instanceof Entity entity) return next(entity, task);
        return global(task);
    }

    // ---- blocks ----

    /**
     * runs the task now if the location may be changed on this thread, otherwise in the next tick of its region
     */
    public static void run(@NotNull Location location, @NotNull Runnable task) {
        if (FOLIA) {
            if (Bukkit.isOwnedByCurrentRegion(location)) {
                task.run();
            } else {
                Bukkit.getRegionScheduler().run(plugin(), location, t -> task.run());
            }
            return;
        }
        if (Bukkit.isPrimaryThread()) {
            task.run();
        } else {
            Bukkit.getScheduler().runTask(plugin(), task);
        }
    }

    // ---- async ----

    public static Task asyncTimer(@NotNull Runnable task, long delayTicks, long periodTicks) {
        if (FOLIA) {
            return of(Bukkit.getAsyncScheduler().runAtFixedRate(plugin(), t -> task.run(),
                    Math.max(1, delayTicks) * MILLIS_PER_TICK, Math.max(1, periodTicks) * MILLIS_PER_TICK,
                    TimeUnit.MILLISECONDS));
        }
        return of(Bukkit.getScheduler().runTaskTimerAsynchronously(plugin(), task, delayTicks, periodTicks));
    }

    // ---- teleports ----

    /**
     * teleports the entity: right away on Paper (as before), on Folia with teleportAsync (a sync teleport isn't
     * possible there)
     */
    public static CompletableFuture<Boolean> teleport(@NotNull Entity entity, @NotNull Location location) {
        if (FOLIA) return entity.teleportAsync(location);
        return CompletableFuture.completedFuture(entity.teleport(location));
    }
}
