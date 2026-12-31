package dev.servercore.admin;

import dev.servercore.admin.AdminEvent.Kind;
import dev.servercore.api.HealthReport;
import dev.servercore.api.Registration;
import dev.servercore.api.ServerCoreApi;
import dev.servercore.api.ServerCoreException;
import dev.servercore.api.events.EventContext;
import dev.servercore.api.players.PlayerSessionEvent;
import dev.servercore.api.servers.ServerInfo;
import dev.servercore.api.servers.ServerStatus;
import dev.servercore.api.servers.ServerStatusChangedEvent;
import dev.servercore.common.Futures;
import dev.servercore.common.RateLimitedLogger;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Stores what happens in the network while the administration service is running. */
final class Recorder implements AutoCloseable {

    private static final Logger LOGGER = LoggerFactory.getLogger(Recorder.class);
    private static final Duration WRITE_LIMIT = Duration.ofSeconds(30);
    private static final int MAX_WAITING_EVENTS = 10_000;
    private static final int BATCH = 200;

    /** Message counters of a server at its last sample. */
    private record Counters(Instant startedAt, long sampledNanos, double sent, double handled) {
    }

    private final ServerCoreApi api;
    private final History history;
    private final AdminConfig config;
    private final BlockingQueue<AdminEvent> waiting = new ArrayBlockingQueue<>(MAX_WAITING_EVENTS);
    private final RateLimitedLogger problems = new RateLimitedLogger(LOGGER);
    private final Map<String, Counters> counters = new HashMap<>();
    private final List<Registration> registrations;
    private final Thread writer = Thread.ofVirtual().name("servercore-admin-events").unstarted(this::writeEvents);
    private final Thread sampler = Thread.ofVirtual().name("servercore-admin-samples").unstarted(this::sampleRegularly);

    Recorder(ServerCoreApi api, History history, AdminConfig config) {
        this.api = api;
        this.history = history;
        this.config = config;
        this.registrations = List.of(
                api.events().subscribe(ServerStatusChangedEvent.class, this::onServerStatus),
                api.events().subscribe(PlayerSessionEvent.class, this::onPlayerSession));
    }

    void start() {
        writer.start();
        sampler.start();
    }

    private void onServerStatus(ServerStatusChangedEvent event, EventContext context) {
        ServerInfo server = event.server();
        // Without a previous status this is either a new server or the first look at the network after a restart.
        if (event.previous().isPresent() || server.status() == ServerStatus.STARTING) {
            record(AdminEvent.serverStatus(server.id(), event.previous().map(Enum::name).orElse(null), server.status().name()));
        }
    }

    private void onPlayerSession(PlayerSessionEvent event, EventContext context) {
        Kind kind = switch (event.change()) {
            case CONNECTED -> Kind.PLAYER_CONNECTED;
            case SWITCHED_SERVER -> Kind.PLAYER_SWITCHED;
            case DISCONNECTED -> Kind.PLAYER_DISCONNECTED;
        };
        var session = event.session();
        String server = session.server().or(session::proxy).orElse(null);
        record(AdminEvent.player(kind, server, session.uuid(), session.name(), event.previousServer().orElse(null),
                kind == Kind.PLAYER_SWITCHED ? server : null));
    }

    void record(AdminEvent event) {
        if (!waiting.offer(event)) {
            problems.warn("The event history is incomplete, because the database does not keep up");
        }
    }

    private void writeEvents() {
        List<AdminEvent> batch = new ArrayList<>();
        try {
            while (true) {
                batch.add(waiting.take());
                waiting.drainTo(batch, BATCH);
                while (!write(batch)) {
                    Thread.sleep(2000);
                }
                batch.clear();
            }
        } catch (InterruptedException e) {
            // Closing. One last attempt without further retries.
            waiting.drainTo(batch);
            if (!batch.isEmpty()) {
                write(batch);
            }
        }
    }

    private boolean write(List<AdminEvent> batch) {
        try {
            Futures.await(history.addEvents(History.OWN, List.copyOf(batch)), WRITE_LIMIT);
            return true;
        } catch (ServerCoreException e) {
            problems.warn("Events cannot be stored right now: " + e.getMessage());
            return false;
        }
    }

    private void sampleRegularly() {
        long interval = config.sampleInterval().toMillis();
        long nextCleanup = 0;
        try {
            while (true) {
                long now = System.currentTimeMillis();
                Thread.sleep(interval - now % interval);
                try {
                    sample(Instant.ofEpochMilli(Math.floorDiv(System.currentTimeMillis(), interval) * interval));
                    if (now >= nextCleanup) {
                        Futures.await(history.deleteBefore(Instant.ofEpochMilli(now).minus(config.retention())), Duration.ofMinutes(5));
                        nextCleanup = now + Duration.ofHours(1).toMillis();
                    }
                } catch (ServerCoreException e) {
                    problems.warn("The load of the servers cannot be stored right now: " + e.getMessage());
                }
            }
        } catch (InterruptedException e) {
            LOGGER.debug("Sampling ended");
        }
    }

    private void sample(Instant at) {
        HealthReport health = Futures.await(api.health(), WRITE_LIMIT);
        List<History.Sample> samples = new ArrayList<>();
        for (ServerInfo server : api.servers().getServers()) {
            if (server.status().isAlive()) {
                samples.add(sample(server));
            } else {
                counters.remove(server.id());
            }
        }
        Futures.await(history.addSamples(History.OWN, at, samples, millis(health, "redis"), millis(health, "database")), WRITE_LIMIT);
    }

    private History.Sample sample(ServerInfo server) {
        Map<String, Double> metrics = server.metrics();
        Counters now = new Counters(server.startedAt(), System.nanoTime(), metrics.getOrDefault("messaging.published", 0.0),
                metrics.getOrDefault("messaging.handled", 0.0));
        Counters before = counters.put(server.id(), now);
        // The counters of a restarted server begin at zero again.
        boolean comparable = before != null && before.startedAt().equals(now.startedAt());
        double seconds = comparable ? (now.sampledNanos() - before.sampledNanos()) / 1e9 : 0;
        return new History.Sample(server.id(), server.platform().isBackend() || server.platform().isProxy()
                ? (double) server.playerCount() : null, metrics.get("tps"), metrics.get("cpu.load"), metrics.get("memory.used"),
                comparable ? (now.sent() - before.sent()) / seconds : null,
                comparable ? (now.handled() - before.handled()) / seconds : null);
    }

    private static Double millis(HealthReport health, String component) {
        HealthReport.Component state = health.components().get(component);
        return state != null && state.healthy() ? state.latency().toNanos() / 1e6 : null;
    }

    @Override
    public void close() {
        registrations.forEach(Registration::close);
        writer.interrupt();
        sampler.interrupt();
        try {
            writer.join(Duration.ofSeconds(5));
            sampler.join(Duration.ofSeconds(5));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
