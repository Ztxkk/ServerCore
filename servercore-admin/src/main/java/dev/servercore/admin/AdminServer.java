package dev.servercore.admin;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import dev.servercore.admin.AdminConfig.User;
import dev.servercore.admin.Http.Request;
import dev.servercore.admin.Http.Response;
import dev.servercore.admin.Sessions.Session;
import dev.servercore.api.ErrorCode;
import dev.servercore.api.HealthReport;
import dev.servercore.api.ServerCoreException;
import dev.servercore.api.players.PlayerHistoryEntry;
import dev.servercore.api.players.PlayerProfile;
import dev.servercore.api.players.PlayerSession;
import dev.servercore.api.servers.ServerInfo;
import dev.servercore.common.Futures;
import dev.servercore.core.ServerCoreRuntime;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** HTTP server with the JSON API, the metrics and the files of the dashboard. */
public final class AdminServer implements AutoCloseable {

    private static final Logger LOGGER = LoggerFactory.getLogger(AdminServer.class);
    private static final String API = "/api/v1/";
    private static final Duration ANSWER_LIMIT = Duration.ofSeconds(10);
    private static final Pattern MAINTENANCE_PATH = Pattern.compile("servers/([^/]+)/maintenance");
    private static final Pattern PLAYER_PATH = Pattern.compile("players/([^/]+)");
    private static final Map<String, Duration> PERIODS = Map.of("1h", Duration.ofHours(1), "8h", Duration.ofHours(8),
            "24h", Duration.ofHours(24), "7d", Duration.ofDays(7), "30d", Duration.ofDays(30));
    private static final Map<String, String> FILES = Map.of("index.html", "text/html; charset=utf-8",
            "app.js", "text/javascript; charset=utf-8", "charts.js", "text/javascript; charset=utf-8",
            "style.css", "text/css; charset=utf-8", "favicon.svg", "image/svg+xml");
    private static final int HISTORY_ENTRIES = 25;

    private record LoginRequest(String username, String password) {
    }

    private record MaintenanceRequest(Boolean enabled) {
    }

    private record SessionView(String username, Role role, String csrfToken) {
    }

    private record Overview(String network, String version, Instant now, List<ServerInfo> servers) {
    }

    private record ComponentView(String name, boolean healthy, double latencyMs, String detail, Map<String, Object> facts) {
    }

    private record HealthView(boolean healthy, List<ComponentView> components) {
    }

    private record PlayerView(PlayerProfile profile, Optional<PlayerSession> session, List<PlayerHistoryEntry> history) {
    }

    private record EventsView(List<AdminEvent> events, String next) {
    }

    private record ErrorView(String code, String message) {
    }

    private final AdminConfig config;
    private final ServerCoreRuntime runtime;
    private final Sessions sessions;
    private final LoginLimiter limiter = new LoginLimiter(System::nanoTime);
    /** Hashing a password keeps a processor busy, so strangers must not start any number of them. */
    private final Semaphore passwordChecks = new Semaphore(2);
    private final History history;
    private final Recorder recorder;
    private final Map<String, Response> files = new HashMap<>();
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
    private final HttpServer server;

    private AdminServer(AdminConfig config, ServerCoreRuntime runtime) {
        this.config = config;
        this.runtime = runtime;
        this.sessions = new Sessions(config.sessionTimeout(), System::nanoTime);
        this.history = new History(runtime.storage(), runtime.config().storage().tablePrefix());
        FILES.forEach((name, type) -> files.put("/" + name, load(name, type)));
        files.put("/", files.get("/index.html"));
        Futures.await(history.migrate(), Duration.ofMinutes(5));
        try {
            this.server = HttpServer.create(new InetSocketAddress(config.listen(), config.port()), 0);
        } catch (IOException e) {
            throw new ServerCoreException(ErrorCode.UNAVAILABLE, "Cannot listen on " + config.listen() + ":" + config.port()
                    + ": " + e.getMessage(), e);
        }
        this.recorder = new Recorder(runtime, history, config);
        server.setExecutor(executor);
        server.createContext("/", this::handle);
    }

    /** Starts the service. It uses the runtime but does not close it. */
    public static AdminServer start(AdminConfig config, ServerCoreRuntime runtime) {
        AdminServer admin = new AdminServer(config, runtime);
        admin.recorder.start();
        admin.server.start();
        LOGGER.info("The dashboard is available at http://{}:{}", config.listen(), admin.port());
        if (config.users().isEmpty()) {
            LOGGER.warn("Nobody can log in yet. Create a user with the command 'user' and add it to {}", AdminConfig.FILE_NAME);
        }
        if (!config.secureCookies()) {
            LOGGER.warn("admin.secure-cookies is off. Anyone on the way to the browser can read the session of a user.");
        }
        return admin;
    }

    public int port() {
        return server.getAddress().getPort();
    }

    private static Response load(String name, String type) {
        try (InputStream in = AdminServer.class.getResourceAsStream("/dashboard/" + name)) {
            byte[] content = in.readAllBytes();
            String tag = "\"" + Passwords.encode(Passwords.sha256(new String(content, java.nio.charset.StandardCharsets.UTF_8))) + "\"";
            return new Response(200, type, content, Map.of("Cache-Control", "no-cache", "ETag", tag));
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    // ---- requests

    private void handle(HttpExchange exchange) throws IOException {
        try (exchange) {
            Request request = new Request(exchange);
            Response response;
            try {
                response = route(request);
            } catch (HttpFailure e) {
                response = Response.json(e.status, new ErrorView(e.code, e.getMessage()), e.headers);
            } catch (ServerCoreException e) {
                LOGGER.debug("Request failed", e);
                // These messages never contain host names or credentials.
                response = Response.json(status(e.code()), new ErrorView(e.code().name(), e.getMessage()), Map.of());
            } catch (IOException e) {
                throw e;
            } catch (Exception e) {
                LOGGER.error("Unexpected failure of {} {}", request.method(), request.path(), e);
                response = Response.json(500, new ErrorView("INTERNAL", "The service failed. Its log has the details."), Map.of());
            }
            request.send(response);
        } catch (IOException e) {
            LOGGER.debug("The client closed the connection", e);
        }
    }

    private static int status(ErrorCode code) {
        return switch (code) {
            case INVALID -> 400;
            case UNAUTHORIZED -> 403;
            case NOT_FOUND -> 404;
            case CONFLICT -> 409;
            case UNAVAILABLE, OVERLOADED, CLOSED -> 503;
            case TIMEOUT -> 504;
            default -> 500;
        };
    }

    private Response route(Request request) throws IOException, InterruptedException {
        String path = request.path();
        if (path.startsWith(API)) {
            return api(request, path.substring(API.length()));
        }
        allow(request, "GET", "HEAD");
        if (path.equals("/healthz")) {
            return Response.text("text/plain", "OK\n");
        }
        if (path.equals("/metrics")) {
            return metrics(request);
        }
        Response file = files.get(path);
        if (file == null) {
            throw notFound();
        }
        boolean known = request.header("If-None-Match").filter(file.headers().get("ETag")::equals).isPresent();
        return known ? new Response(304, file.contentType(), new byte[0], file.headers()) : file;
    }

    private static HttpFailure notFound() {
        return new HttpFailure(404, "NOT_FOUND", "There is nothing at this address");
    }

    private static void allow(Request request, String... methods) {
        if (!List.of(methods).contains(request.method())) {
            throw new HttpFailure(405, "INVALID", "Use " + String.join(" or ", methods), Map.of("Allow", String.join(", ", methods)));
        }
    }

    private Response metrics(Request request) {
        if (config.metricsToken() == null) {
            throw notFound();
        }
        String token = request.header("Authorization").filter(value -> value.startsWith("Bearer ")).map(value -> value.substring(7))
                .orElse("");
        if (!Passwords.sameSecret(token, config.metricsToken())) {
            throw new HttpFailure(401, "UNAUTHORIZED", "The bearer token is missing or wrong", Map.of("WWW-Authenticate", "Bearer"));
        }
        return Response.text(Prometheus.CONTENT_TYPE,
                Prometheus.write(runtime.servers().getServers(), await(runtime.health())));
    }

    private Response api(Request request, String path) throws IOException, InterruptedException {
        if (path.equals("login")) {
            allow(request, "POST");
            return login(request);
        }
        String token = request.cookie(cookieName()).orElse("");
        Session session = sessions.find(token)
                .orElseThrow(() -> new HttpFailure(401, "UNAUTHORIZED", "Log in to continue"));
        if (!request.method().equals("GET")
                && !Passwords.sameSecret(request.header("X-CSRF-Token").orElse(""), session.csrfToken())) {
            throw new HttpFailure(403, "UNAUTHORIZED", "The X-CSRF-Token header is missing or wrong");
        }
        Matcher maintenance = MAINTENANCE_PATH.matcher(path);
        if (maintenance.matches()) {
            allow(request, "PUT");
            return setMaintenance(request, session, maintenance.group(1));
        }
        if (path.equals("logout")) {
            allow(request, "POST");
            sessions.end(token);
            return new Response(204, "application/json", new byte[0], Map.of("Set-Cookie", cookie("", 0)));
        }
        allow(request, "GET");
        Matcher player = PLAYER_PATH.matcher(path);
        if (player.matches()) {
            return player(player.group(1));
        }
        return switch (path) {
            case "session" -> Response.json(new SessionView(session.user(), session.role(), session.csrfToken()));
            case "overview" -> Response.json(new Overview(runtime.config().redis().network(), runtime.version().toString(),
                    Instant.now(), runtime.servers().getServers()));
            case "health" -> health();
            case "history" -> history(request.query());
            case "events" -> events(request.query());
            default -> throw notFound();
        };
    }

    private static <T> T await(CompletableFuture<T> future) {
        return Futures.await(future, ANSWER_LIMIT);
    }

    // ---- login

    private String cookieName() {
        // Browsers accept the prefix only from this exact host and over HTTPS.
        return config.secureCookies() ? "__Host-servercore" : "servercore";
    }

    private String cookie(String token, long seconds) {
        return cookieName() + "=" + token + "; Path=/; HttpOnly; SameSite=Strict; Max-Age=" + seconds
                + (config.secureCookies() ? "; Secure" : "");
    }

    private Response login(Request request) throws IOException, InterruptedException {
        LoginRequest login = request.body(LoginRequest.class);
        if (login.username() == null || login.password() == null) {
            throw new HttpFailure(400, "INVALID", "Enter a user name and a password");
        }
        InetAddress client = request.client(config.behindProxy());
        Duration wait = limiter.tryAttempt(client);
        if (!wait.isZero()) {
            LOGGER.warn("Too many failed logins from {}", client.getHostAddress());
            throw new HttpFailure(429, "OVERLOADED", "Too many attempts. Try again in " + (wait.toMinutes() + 1) + " minutes.",
                    Map.of("Retry-After", String.valueOf(wait.toSeconds() + 1)));
        }
        if (!passwordChecks.tryAcquire(5, TimeUnit.SECONDS)) {
            throw new HttpFailure(503, "OVERLOADED", "Too many people are logging in. Try again in a moment.");
        }
        User user = config.users().get(login.username());
        boolean correct;
        try {
            correct = Passwords.matches(login.password(), user == null ? null : user.passwordHash());
        } finally {
            passwordChecks.release();
        }
        if (!correct) {
            // The name is not logged, because people sometimes type their password there.
            LOGGER.warn("Failed login from {}", client.getHostAddress());
            throw new HttpFailure(401, "UNAUTHORIZED", "The user name or the password is wrong");
        }
        limiter.succeeded(client);
        String token = sessions.create(login.username(), user.role());
        LOGGER.info("User '{}' logged in from {}", login.username(), client.getHostAddress());
        recorder.record(AdminEvent.user(AdminEvent.Kind.LOGIN, login.username(), null));
        Session session = sessions.find(token).orElseThrow();
        return Response.json(200, new SessionView(session.user(), session.role(), session.csrfToken()),
                Map.of("Set-Cookie", cookie(token, config.sessionTimeout().toSeconds())));
    }

    // ---- network

    private Response setMaintenance(Request request, Session session, String serverId) throws IOException {
        if (session.role() != Role.OPERATOR) {
            throw new HttpFailure(403, "UNAUTHORIZED", "Your role 'viewer' cannot change the maintenance mode");
        }
        MaintenanceRequest change = request.body(MaintenanceRequest.class);
        if (change.enabled() == null) {
            throw new HttpFailure(400, "INVALID", "The value 'enabled' is missing");
        }
        await(runtime.servers().setMaintenance(serverId, change.enabled()));
        LOGGER.info("User '{}' turned the maintenance mode of '{}' {}", session.user(), serverId, change.enabled() ? "on" : "off");
        recorder.record(AdminEvent.user(change.enabled() ? AdminEvent.Kind.MAINTENANCE_ON : AdminEvent.Kind.MAINTENANCE_OFF,
                session.user(), serverId));
        return Response.json(runtime.servers().getServer(serverId).orElseThrow(AdminServer::notFound));
    }

    private Response player(String nameOrId) {
        UUID uuid = uuid(nameOrId);
        PlayerProfile profile = await(uuid != null ? runtime.players().getPlayer(uuid) : runtime.players().findByName(nameOrId))
                .orElseThrow(() -> new HttpFailure(404, "NOT_FOUND", "No player with this name or ID has joined the network"));
        return Response.json(new PlayerView(profile, await(runtime.players().getSession(profile.uuid())),
                await(runtime.players().getHistory(profile.uuid(), HISTORY_ENTRIES))));
    }

    private static UUID uuid(String text) {
        try {
            return text.length() == 36 ? UUID.fromString(text) : null;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    // ---- history

    private Response history(Map<String, String> query) {
        Duration period = PERIODS.get(query.getOrDefault("period", "8h"));
        if (period == null) {
            throw new HttpFailure(400, "INVALID", "The period must be one of 1h, 8h, 24h, 7d and 30d");
        }
        return Response.json(await(history.chart(period, config.sampleInterval())));
    }

    private Response events(Map<String, String> query) {
        try {
            String[] before = query.getOrDefault("before", "").split("_", 2);
            String player = query.get("player");
            int limit = Math.clamp(Integer.parseInt(query.getOrDefault("limit", "50")), 1, 200);
            List<AdminEvent> events = await(history.events(new History.EventQuery(
                    query.containsKey("kind") ? AdminEvent.Kind.valueOf(query.get("kind")) : null, query.get("server"),
                    player == null ? null : UUID.fromString(player),
                    before.length == 2 ? Instant.ofEpochMilli(Long.parseLong(before[0])) : null,
                    before.length == 2 ? UUID.fromString(before[1]) : null, limit)));
            String next = events.size() < limit ? null
                    : events.getLast().at().toEpochMilli() + "_" + events.getLast().id();
            return Response.json(new EventsView(events, next));
        } catch (IllegalArgumentException e) {
            throw new HttpFailure(400, "INVALID", "A filter has an unknown value");
        }
    }

    // ---- health

    private Response health() {
        var redisFacts = runtime.redis().async(client -> redisFacts(client.info())).exceptionally(AdminServer::noFacts);
        var databaseFacts = runtime.storage().query(connection -> {
            var metadata = connection.getMetaData();
            return Map.<String, Object>of("product", metadata.getDatabaseProductName(), "version", metadata.getDatabaseProductVersion());
        }).exceptionally(AdminServer::noFacts);
        HealthReport report = await(runtime.health());
        Map<String, Map<String, Object>> facts = Map.of("redis", await(redisFacts), "database", await(databaseFacts));
        return Response.json(new HealthView(report.healthy(), new TreeMap<>(report.components()).entrySet().stream()
                .map(entry -> new ComponentView(entry.getKey(), entry.getValue().healthy(),
                        entry.getValue().latency().toNanos() / 1e6, entry.getValue().detail(),
                        facts.getOrDefault(entry.getKey(), Map.of())))
                .toList()));
    }

    /** The backend is down, or its user may not read these values. The health report tells which. */
    private static Map<String, Object> noFacts(Throwable failure) {
        LOGGER.debug("Details of a backend are not available", failure);
        return Map.of();
    }

    private static Map<String, Object> redisFacts(String info) {
        Map<String, String> values = new HashMap<>();
        info.lines().map(line -> line.split(":", 2)).filter(pair -> pair.length == 2).forEach(pair -> values.put(pair[0], pair[1].strip()));
        Map<String, Object> facts = new LinkedHashMap<>();
        Map.of("version", "redis_version", "uptimeSeconds", "uptime_in_seconds", "memoryBytes", "used_memory",
                "memoryLimitBytes", "maxmemory", "clients", "connected_clients", "commandsPerSecond", "instantaneous_ops_per_sec",
                "persistence", "aof_enabled").forEach((name, key) -> {
            if (values.containsKey(key)) {
                facts.put(name, values.get(key));
            }
        });
        return facts;
    }

    @Override
    public void close() {
        server.stop(1);
        recorder.close();
        executor.close();
    }
}
