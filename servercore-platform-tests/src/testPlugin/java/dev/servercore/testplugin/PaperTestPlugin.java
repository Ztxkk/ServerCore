package dev.servercore.testplugin;

import static dev.servercore.testplugin.Checks.await;
import static dev.servercore.testplugin.Checks.expect;

import dev.servercore.api.Registration;
import dev.servercore.api.ServerCore;
import dev.servercore.api.scheduler.RegionScheduler;
import dev.servercore.api.servers.PlatformType;
import dev.servercore.paper.ServerCorePaper;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Entity;
import org.bukkit.plugin.java.JavaPlugin;

/** Runs the checks inside Paper and Folia. */
public final class PaperTestPlugin extends JavaPlugin {

    private final Checks checks = new Checks();
    private boolean folia;

    @Override
    public void onEnable() {
        checks.check("API is ready when dependent plugins start", ServerCore::api);
        folia = ServerCore.api().servers().self().platform() == PlatformType.FOLIA;
        ServerCorePaper.scheduler().runGlobalLater(() -> Thread.ofPlatform().name("servercore-checks").start(() -> {
            CommonChecks.run(checks, Bukkit::isPrimaryThread);
            schedulerChecks(ServerCorePaper.scheduler(), Bukkit.getWorlds().getFirst());
            checks.check("tick rate is reported", () -> {
                double tps = 0;
                for (int i = 0; i < 50 && tps == 0; i++) {
                    Thread.sleep(100);
                    tps = ServerCore.api().servers().self().metrics().getOrDefault("tps", 0.0);
                }
                expect(tps > 0 && tps <= 20, "tps is " + tps);
            });
            checks.check("results are written", checks::write);
            ServerCorePaper.scheduler().runGlobal(Bukkit::shutdown);
        }), Duration.ofSeconds(1));
    }

    private static CompletableFuture<Boolean> ask(java.util.function.Consumer<Runnable> start, BooleanSupplier question) {
        CompletableFuture<Boolean> answer = new CompletableFuture<>();
        start.accept(() -> {
            try {
                answer.complete(question.getAsBoolean());
                // codeforge:ignore CF-R0302 -- part of the test result
            } catch (Throwable e) {
                answer.completeExceptionally(e);
            }
        });
        return answer;
    }

    private void schedulerChecks(RegionScheduler<Location, Entity> scheduler, World world) {
        // Far enough apart to belong to different regions on Folia.
        Location here = new Location(world, 0.5, 100, 0.5);
        Location far = new Location(world, 20_000.5, 100, 20_000.5);
        for (Location location : new Location[] {here, far}) {
            try {
                await(world.getChunkAtAsync(location));
                scheduler.runAtLocation(location, () -> location.getChunk().addPluginChunkTicket(this));
            } catch (Exception e) {
                getSLF4JLogger().error("Cannot load a chunk", e);
            }
        }

        checks.check("global tasks run on the global thread", () -> expect(await(ask(scheduler::runGlobal,
                Bukkit::isGlobalTickThread)), "wrong thread"));
        checks.check("global thread owns blocks only on Paper", () -> expect(await(ask(scheduler::runGlobal,
                () -> scheduler.ownsLocation(far))) == !folia, "unexpected ownership"));
        checks.check("location tasks own their location", () -> {
            for (Location location : new Location[] {here, far}) {
                expect(await(ask(task -> scheduler.runAtLocation(location, task), () -> {
                    // Fails on Folia unless this thread owns the region.
                    location.getBlock().setType(Material.STONE);
                    return scheduler.ownsLocation(location) && location.getBlock().getType() == Material.STONE;
                })), "not owned: " + location);
            }
        });
        checks.check("a region does not own a distant one on Folia", () -> expect(await(ask(
                task -> scheduler.runAtLocation(here, task), () -> scheduler.ownsLocation(far))) == !folia, "unexpected ownership"));
        checks.check("async tasks own nothing", () -> expect(!await(ask(scheduler::runAsync,
                () -> scheduler.ownsLocation(here))), "owned"));
        checks.check("delays are kept", () -> {
            // Counted in ticks, because a server that lags behind runs the next ticks faster.
            CompletableFuture<Integer> elapsed = new CompletableFuture<>();
            scheduler.runAtLocation(far, () -> {
                int start = Bukkit.getCurrentTick();
                scheduler.runAtLocationLater(far, () -> elapsed.complete(Bukkit.getCurrentTick() - start), Duration.ofMillis(480));
            });
            int ticks = await(elapsed);
            expect(ticks >= 10 && ticks <= 12, "took " + ticks + " ticks");
        });

        checks.check("entity tasks follow the entity into another region", () -> {
            CompletableFuture<Entity> spawned = new CompletableFuture<>();
            scheduler.runAtLocation(here, () -> spawned.complete(world.spawn(here, ArmorStand.class,
                    stand -> stand.setGravity(false))));
            Entity entity = await(spawned);
            BooleanSupplier owned = () -> scheduler.ownsEntity(entity) && entity.isValid();
            expect(await(ask(task -> scheduler.runAtEntity(entity, task, () -> { }), owned)), "not owned before");
            CompletableFuture<CompletableFuture<Boolean>> teleport = new CompletableFuture<>();
            scheduler.runAtEntity(entity, () -> teleport.complete(entity.teleportAsync(far)), () -> { });
            expect(await(await(teleport)), "teleport failed");
            expect(await(ask(task -> scheduler.runAtEntity(entity, task, () -> { }), () -> owned.getAsBoolean()
                    && scheduler.ownsLocation(far) && entity.getLocation().distance(far) < 5)), "not owned after");

            CompletableFuture<String> pending = new CompletableFuture<>();
            scheduler.runAtEntityLater(entity, () -> pending.complete("task"), () -> pending.complete("retired"),
                    Duration.ofSeconds(2));
            scheduler.runAtEntity(entity, entity::remove, () -> { });
            expect(await(pending).equals("retired"), "the waiting task was not retired");
            CompletableFuture<String> late = new CompletableFuture<>();
            scheduler.runAtEntity(entity, () -> late.complete("task"), () -> late.complete("retired"));
            expect(await(late).equals("retired"), "a task for a removed entity was not retired");
        });
        checks.check("cancelled tasks do not run", () -> {
            AtomicBoolean ran = new AtomicBoolean();
            Registration[] tasks = {
                scheduler.runGlobalLater(() -> ran.set(true), Duration.ofMillis(300)),
                scheduler.runAtLocationLater(here, () -> ran.set(true), Duration.ofMillis(300)),
                scheduler.runAsyncLater(() -> ran.set(true), Duration.ofMillis(300))};
            for (Registration task : tasks) {
                task.close();
            }
            Thread.sleep(600);
            expect(!ran.get(), "a cancelled task ran");
        });
        checks.check("a failing repeating task goes on", () -> {
            AtomicInteger runs = new AtomicInteger();
            Registration task = scheduler.runGlobalRepeating(() -> {
                if (runs.incrementAndGet() == 1) {
                    throw new IllegalStateException("expected in this test");
                }
            }, Duration.ofMillis(50), Duration.ofMillis(50));
            for (int i = 0; i < 100 && runs.get() < 3; i++) {
                Thread.sleep(50);
            }
            task.close();
            expect(runs.get() >= 3, "it ran " + runs.get() + " times");
        });
        checks.check("Folia really refuses access from the wrong thread", () -> {
            CompletableFuture<Boolean> refused = ask(scheduler::runGlobal, () -> {
                try {
                    far.getBlock().setType(Material.DIRT);
                    return false;
                    // codeforge:ignore CF-R0302 -- part of the test result
                } catch (Throwable e) {
                    return true;
                }
            });
            expect(await(refused) == folia, "refused: " + refused.join());
        });
    }
}
