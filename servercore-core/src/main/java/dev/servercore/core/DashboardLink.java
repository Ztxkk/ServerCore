package dev.servercore.core;

import dev.servercore.api.ErrorCode;
import dev.servercore.api.ServerCoreApi;
import dev.servercore.api.ServerCoreException;
import dev.servercore.api.servers.ServerInfo;
import dev.servercore.common.Futures;
import dev.servercore.common.Json;
import dev.servercore.core.NetworkReport.Answer;
import dev.servercore.core.NetworkReport.Component;
import dev.servercore.core.NetworkReport.LinkOffer;
import dev.servercore.core.NetworkReport.LinkRequest;
import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Reports the state of the network to a dashboard that somebody else hosts. Does nothing until an administrator links
 * the network. The dashboard cannot control the network, it only receives.
 */
// shortcut: only the linked server reports. While it is down, the dashboard shows the whole network as unavailable.
// Share the link in the database and elect a reporter when that matters.
public final class DashboardLink implements AutoCloseable {

    static final String FILE_NAME = "dashboard.properties";

    private static final Logger LOGGER = LoggerFactory.getLogger(DashboardLink.class);
    private static final Duration TIMEOUT = Duration.ofSeconds(10);
    private static final Duration RETRY = Duration.ofSeconds(30);
    private static final Set<String> LOCAL = Set.of("localhost", "127.0.0.1", "[::1]");

    private record Link(URI address, String token) {
    }

    private final ServerCoreApi api;
    private final String network;
    private final Path file;
    private Thread reporter;

    DashboardLink(ServerCoreApi api, String network, Path directory) {
        this.api = api;
        this.network = network;
        this.file = directory.resolve(FILE_NAME);
    }

    /** Continues a link of an earlier run. */
    synchronized void start() {
        if (Files.notExists(file)) {
            return;
        }
        Properties values = new Properties();
        try (Reader in = Files.newBufferedReader(file)) {
            values.load(in);
            report(new Link(address(values.getProperty("address", "")), values.getProperty("token", "")));
        } catch (IOException | ServerCoreException e) {
            LOGGER.error("The dashboard gets no reports, because {} cannot be read: {}", FILE_NAME, e.getMessage());
        }
    }

    /**
     * Asks a dashboard for a link and starts to report. Blocks for a few seconds at most.
     *
     * @param dashboard address of the dashboard
     * @return text for the administrator with the address that connects the network to an account
     */
    public List<String> link(String dashboard) {
        URI address = address(dashboard);
        LinkOffer offer;
        try (Client client = new Client()) {
            HttpResponse<String> response = client.post(address.resolve("/api/v1/links"), null, new LinkRequest(network));
            if (response.statusCode() != 200) {
                throw new ServerCoreException(ErrorCode.UNAVAILABLE, List.of(401, 404).contains(response.statusCode())
                        ? address + " does not accept networks of others"
                        : address + " refused the link with status " + response.statusCode() + ". Try again later");
            }
            offer = Json.read(response.body(), LinkOffer.class);
        } catch (IOException e) {
            throw new ServerCoreException(ErrorCode.UNAVAILABLE, address + " cannot be reached", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ServerCoreException(ErrorCode.CLOSED, "The link was interrupted", e);
        }
        if (offer.code() == null || !offer.code().matches("[A-Z0-9-]{8,32}") || offer.token() == null
                || !offer.token().matches("[A-Za-z0-9_-]{32,128}")) {
            throw new ServerCoreException(ErrorCode.INVALID, address + " is not a ServerCore dashboard");
        }
        Link link = new Link(address, offer.token());
        synchronized (this) {
            save(link);
            report(link);
        }
        return List.of("Open this address within " + offer.expiresInSeconds() / 60 + " minutes to connect the network '" + network
                        + "' to your account:",
                "  " + address + "/#/link/" + offer.code(),
                "The dashboard receives the names, state, load and player counts of all servers. It receives no player names,"
                        + " addresses or passwords. Details: " + address + "/privacy");
    }

    /** Stops the reports. */
    public synchronized List<String> unlink() {
        boolean linked = Files.exists(file);
        stop();
        forget();
        return List.of(linked ? "The dashboard gets no more reports. Remove the network there as well to delete its history."
                : "This server is not linked to a dashboard.");
    }

    /** Only HTTPS, because the token would be readable on the way otherwise. */
    static URI address(String text) {
        try {
            URI uri = URI.create(text.contains("://") ? text : "https://" + text);
            boolean secure = "https".equalsIgnoreCase(uri.getScheme())
                    || "http".equalsIgnoreCase(uri.getScheme()) && uri.getHost() != null && LOCAL.contains(uri.getHost());
            if (secure && uri.getHost() != null && uri.getRawUserInfo() == null) {
                return URI.create(uri.getScheme() + "://" + uri.getRawAuthority());
            }
        } catch (IllegalArgumentException e) {
            LOGGER.debug("Not an address", e);
        }
        throw new ServerCoreException(ErrorCode.INVALID, "The address of the dashboard must look like https://panel.example.com");
    }

    private void save(Link link) {
        Properties values = new Properties();
        values.setProperty("address", link.address().toString());
        values.setProperty("token", link.token());
        try {
            Files.createDirectories(file.getParent());
            // A temporary file is only readable for its owner.
            Path temporary = Files.createTempFile(file.getParent(), "dashboard", ".tmp");
            try (Writer out = Files.newBufferedWriter(temporary)) {
                values.store(out, "Created by the command 'servercore link'. Keep the token secret.");
            }
            Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            throw new ServerCoreException(ErrorCode.INTERNAL, "Cannot write " + FILE_NAME, e);
        }
    }

    private void forget() {
        try {
            Files.deleteIfExists(file);
        } catch (IOException e) {
            LOGGER.warn("Cannot delete {}. Delete it, otherwise the reports start again with the server.", FILE_NAME, e);
        }
    }

    // ---- reports

    private void report(Link link) {
        stop();
        reporter = Thread.ofVirtual().name("servercore-dashboard").start(() -> reportRegularly(link));
    }

    private void stop() {
        if (reporter != null) {
            reporter.interrupt();
            reporter = null;
        }
    }

    private void reportRegularly(Link link) {
        boolean linked = false;
        boolean failing = false;
        try (Client client = new Client()) {
            while (true) {
                Duration pause = RETRY;
                String problem;
                try {
                    HttpResponse<String> response = client.post(link.address().resolve(NetworkReport.PATH), link.token(), create());
                    if (response.statusCode() == 401) {
                        LOGGER.warn("{} does not know this network any more, the reports end. Use 'servercore link' to connect it "
                                + "again.", link.address());
                        endedBy(link);
                        return;
                    }
                    problem = response.statusCode() == 200 ? null : "status " + response.statusCode();
                    if (problem == null) {
                        Answer answer = Json.read(response.body(), Answer.class);
                        if (answer.linked() && !linked) {
                            LOGGER.info("The network reports its state to {}", link.address());
                        }
                        linked = answer.linked();
                        pause = Duration.ofSeconds(Math.clamp(answer.nextReportSeconds(), 1, 300));
                    }
                } catch (IOException | ServerCoreException e) {
                    problem = e.getClass().getSimpleName() + ": " + e.getMessage();
                }
                if (problem != null && !failing) {
                    LOGGER.warn("{} gets no reports right now, trying again: {}", link.address(), problem);
                }
                failing = problem != null;
                Thread.sleep(pause);
            }
        } catch (InterruptedException e) {
            LOGGER.debug("Reports ended");
        }
    }

    private synchronized void endedBy(Link link) {
        // A new link may have replaced this one in the meantime.
        if (Thread.currentThread() == reporter) {
            LOGGER.debug("Forgetting the link to {}", link.address());
            reporter = null;
            forget();
        }
    }

    private NetworkReport create() {
        List<Component> components = Futures.await(api.health(), TIMEOUT).components().entrySet().stream()
                .map(entry -> new Component(entry.getKey(), entry.getValue().healthy(),
                        entry.getValue().latency().toNanos() / 1e6, entry.getValue().detail())).toList();
        return new NetworkReport(api.servers().getServers().stream().map(DashboardLink::withoutPrivateData).toList(), components);
    }

    private static ServerInfo withoutPrivateData(ServerInfo server) {
        Map<String, Double> metrics = new HashMap<>(server.metrics());
        metrics.values().removeIf(value -> !Double.isFinite(value));
        return new ServerInfo(server.id(), server.name(), server.platform(), server.status(), server.maintenance(),
                server.playerCount(), server.maxPlayers(), Optional.empty(), server.startedAt(), server.lastHeartbeat(), Map.of(),
                metrics);
    }

    @Override
    public synchronized void close() {
        stop();
    }

    /** Follows no redirects, so that the token only goes to the address that the administrator has entered. */
    private static final class Client implements AutoCloseable {

        private final HttpClient http = HttpClient.newBuilder().connectTimeout(TIMEOUT)
                .followRedirects(HttpClient.Redirect.NEVER).build();

        HttpResponse<String> post(URI address, String token, Object body) throws IOException, InterruptedException {
            HttpRequest.Builder request = HttpRequest.newBuilder(address).timeout(TIMEOUT)
                    .header("Content-Type", "application/json").POST(BodyPublishers.ofString(Json.write(body)));
            if (token != null) {
                request.header("Authorization", "Bearer " + token);
            }
            return http.send(request.build(), BodyHandlers.ofString());
        }

        @Override
        public void close() {
            http.shutdownNow();
        }
    }
}
