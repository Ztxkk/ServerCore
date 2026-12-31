package dev.servercore.paper;

import dev.servercore.api.Registration;
import dev.servercore.api.scheduler.RegionScheduler;
import dev.servercore.platform.WorkerScheduler;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import java.time.Duration;
import java.util.function.Consumer;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.entity.Entity;
import org.bukkit.plugin.Plugin;

/**
 * Uses the region schedulers of Paper. Folia runs their tasks on the thread that owns the region or entity, Paper on
 * the main thread. The old Bukkit scheduler is never used, because Folia does not support it.
 */
public final class PaperScheduler extends WorkerScheduler implements RegionScheduler<Location, Entity> {

    private static final long MILLIS_PER_TICK = 50;

    private final Plugin plugin;

    public PaperScheduler(Plugin plugin) {
        this.plugin = plugin;
    }

    /** Rounds up. The schedulers need at least one tick. */
    private static long ticks(Duration duration) {
        return Math.max(1, Math.ceilDiv(duration.toMillis(), MILLIS_PER_TICK));
    }

    private static Consumer<ScheduledTask> once(Runnable task) {
        Runnable guarded = guarded(task);
        return ignored -> guarded.run();
    }

    @Override
    public Registration runGlobal(Runnable task) {
        return Bukkit.getGlobalRegionScheduler().run(plugin, once(task))::cancel;
    }

    @Override
    public Registration runGlobalLater(Runnable task, Duration delay) {
        return Bukkit.getGlobalRegionScheduler().runDelayed(plugin, once(task), ticks(delay))::cancel;
    }

    @Override
    public Registration runGlobalRepeating(Runnable task, Duration delay, Duration period) {
        return Bukkit.getGlobalRegionScheduler().runAtFixedRate(plugin, once(task), ticks(delay), ticks(period))::cancel;
    }

    @Override
    public Registration runAtLocation(Location location, Runnable task) {
        return Bukkit.getRegionScheduler().run(plugin, location, once(task))::cancel;
    }

    @Override
    public Registration runAtLocationLater(Location location, Runnable task, Duration delay) {
        return Bukkit.getRegionScheduler().runDelayed(plugin, location, once(task), ticks(delay))::cancel;
    }

    @Override
    public Registration runAtEntity(Entity entity, Runnable task, Runnable retired) {
        return entityTask(entity.getScheduler().run(plugin, once(task), guarded(retired)), retired);
    }

    @Override
    public Registration runAtEntityLater(Entity entity, Runnable task, Runnable retired, Duration delay) {
        return entityTask(entity.getScheduler().runDelayed(plugin, once(task), guarded(retired), ticks(delay)), retired);
    }

    /** The platform returns null, without calling anything, if the entity was already removed. */
    private static Registration entityTask(ScheduledTask scheduled, Runnable retired) {
        if (scheduled == null) {
            guarded(retired).run();
            return () -> { };
        }
        return scheduled::cancel;
    }

    @Override
    public boolean ownsLocation(Location location) {
        return Bukkit.isOwnedByCurrentRegion(location);
    }

    @Override
    public boolean ownsEntity(Entity entity) {
        return Bukkit.isOwnedByCurrentRegion(entity);
    }
}
