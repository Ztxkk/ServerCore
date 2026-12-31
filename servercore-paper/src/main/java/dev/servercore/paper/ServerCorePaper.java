package dev.servercore.paper;

import dev.servercore.api.ServerCore;
import dev.servercore.api.scheduler.RegionScheduler;
import org.bukkit.Location;
import org.bukkit.entity.Entity;

/** Entry point for what only exists on Paper and Folia. Public API like {@code dev.servercore.api}. */
public final class ServerCorePaper {

    private ServerCorePaper() {
    }

    /**
     * Returns the scheduler for regions and entities. The same code is correct on Paper and Folia.
     *
     * @return the scheduler
     */
    @SuppressWarnings("unchecked") // The Paper and Folia adapters always install a PaperScheduler.
    public static RegionScheduler<Location, Entity> scheduler() {
        return (RegionScheduler<Location, Entity>) ServerCore.api().scheduler();
    }
}
