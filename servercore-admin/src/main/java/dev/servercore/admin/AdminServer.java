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
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** HTTP server with the JSON API, the metrics and the files of the dashboard. */
public final class AdminServer implements AutoCloseable {

    private static final Logger LOGGER = LoggerFactory.getLogger(AdminServer.class);
    private static final String API = "/api/v1/";
    static final Duration ANSWER_LIMIT = Duration.ofSeconds(10);
    private static final Pattern MAINTENANCE_PATH = Pattern.compile("servers/([^/]+)/maintenance");
    private static final Pattern HOSTED_PATH = Pattern.compile("hosted/([0-9a-f-]{36})");
    private static final Pattern ACCOUNT_PATH = Pattern.compile("hosted/accounts/([a-z0-9_-]{3,32})");
    private static final Pattern PLAYER_PATH = Pattern.compile("players/([^/]+)");
    private static final Map<String, String> FILES = Map.of("index.html", "text/html; charset=utf-8",
            "app.js", "text/javascript; charset=utf-8", "charts.js", "text/javascript; charset=utf-8",
            "style.css", "text/css; charset=utf-8", "favicon.svg", "image/svg+xml");
    private static final int HISTORY_ENTRIES = 25;
    /** Lower case, so that no two accounts look alike in the database. */
    private static final String ACCOUNT_PATTERN = "[a-z0-9_-]{3,32}";

    private record LoginRequest(String username, String password) {
    }

    private record RegisterRequest(String username, String password, String code) {
    }

    private record PasswordRequest(String password, String newPassword) {
    }

    private record RegistrationView(boolean open) {
    }

    private record MaintenanceRequest(Boolean enabled) {
    }

    private record SessionView(String username, Role role, String csrfToken) {
    }

    record Overview(String network, String version, Instant now, List<ServerInfo> servers) {
    }

    record ComponentView(String name, boolean healthy, double latencyMs, String detail, Map<String, Object> facts) {
    }

    record HealthView(boolean healthy, List<ComponentView> components) {
    }

    private record PlayerView(PlayerProfile profile, Optional<PlayerSession> session, List<PlayerHistoryEntry> history) {
    }

    private record ErrorView(String code, String message) {
    }

    private final AdminConfig config;
    private final ServerCoreRuntime runtime;
    private final Sessions sessions;
    private final LoginLimiter limiter = new LoginLimiter(System::nanoTime);
    /** Hashing a password keeps a processor busy, so strangers must not start any number of them. */
    private final Semaphore passwordChecks = new Semaphore(2);
    private final HistoryApi history;
    private final Hosted hosted;
    private final Recorder recorder;
    private final Map<String, Response> files = new HashMap<>();
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
    private final HttpServer server;

    private AdminServer(AdminConfig config, ServerCoreRuntime runtime) {
        this.config = config;
        this.runtime = runtime;
        this.sessions = new Sessions(config.sessionTimeout(), System::nanoTime);
        String prefix = runtime.config().storage().tablePrefix();
        History stored = new History(runtime.storage(), prefix);
        this.history = new HistoryApi(stored);
        this.hosted = new Hosted(config, runtime.storage(), prefix, runtime.version().toString(), stored, history);
        FILES.forEach((name, type) -> files.put("/" + name, file(read(name), type)));
        files.put("/", files.get("/index.html"));
        if (config.hostedNetworks() > 0) {
            files.put("/privacy", legal("privacy.html"));
            files.put("/terms", legal("terms.html"));
        }
        Futures.await(stored.migrate(), Duration.ofMinutes(5));
        Futures.await(hosted.accounts().migrate(), Duration.ofMinutes(5));
        try {
            this.server = HttpServer.create(new InetSocketAddress(config.listen(), config.port()), 0);
        } catch (IOException e) {
            throw new ServerCoreException(ErrorCode.UNAVAILABLE, "Cannot listen on " + config.listen() + ":" + config.port()
                    + ": " + e.getMessage(), e);
        }
        this.recorder = new Recorder(runtime, stored, config);
        server.setExecutor(executor);
        server.createContext("/", this::handle);
    }

    /** Starts the service. It uses the runtime but does not close it. */
    public static AdminServer start(AdminConfig config, ServerCoreRuntime runtime) {
        AdminServer admin = new AdminServer(config, runtime);
        admin.recorder.start();
        admin.server.start();
        LOGGER.info("The dashboard is available at http://{}:{}", config.listen(), admin.port());
        if (config.users().isEmpty() && config.hostedNetworks() == 0) {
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

    private static String read(String name) {
        try (InputStream in = AdminServer.class.getResourceAsStream("/dashboard/" + name)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    private static Response file(String content, String type) {
        String tag = "\"" + Passwords.encode(Passwords.sha256(content)) + "\"";
        return new Response(200, type, content.getBytes(StandardCharsets.UTF_8), Map.of("Cache-Control", "no-cache", "ETag", tag));
    }

    /** A page about accounts, with the values of this installation. */
    private Response legal(String name) {
        String hosting = config.hosting() == null ? "The server may be rented from a hosting company, which then processes the data on behalf of the operator."
                : "The server is hosted by " + config.hosting() + ", which processes the data on behalf of the operator.";
        String page = read(name).replace("{{operator}}", escape(config.operator())).replace("{{contact}}", escape(config.contact()))
                .replace("{{hosting}}", escape(hosting)).replace("{{retention}}", words(config.retention()))
                .replace("{{session}}", words(config.sessionTimeout()));
        return file(page, "text/html; charset=utf-8");
    }

    private static String escape(String text) {
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }

    private static String words(Duration duration) {
        long minutes = duration.toMinutes();
        return minutes % 1440 == 0 ? minutes / 1440 + " days" : minutes % 60 == 0 ? minutes / 60 + " hours" : minutes + " minutes";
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

    static HttpFailure notFound() {
        return new HttpFailure(404, "NOT_FOUND", "There is nothing at this address");
    }

    static void allow(Request request, String... methods) {
        if (!List.of(methods).contains(request.method())) {
            throw new HttpFailure(405, "INVALID", "Use " + String.join(" or ", methods), Map.of("Allow", String.join(", ", methods)));
        }
    }

    private Response metrics(Request request) {
        if (config.metricsToken() == null) {
            throw notFound();
        }
        if (!Passwords.sameSecret(request.bearerToken(), config.metricsToken())) {
            throw new HttpFailure(401, "UNAUTHORIZED", "The bearer token is missing or wrong", Map.of("WWW-Authenticate", "Bearer"));
        }
        return Response.text(Prometheus.CONTENT_TYPE,
                Prometheus.write(runtime.servers().getServers(), await(runtime.health())));
    }

    private Response api(Request request, String path) throws IOException, InterruptedException {
        Response open = withoutLogin(request, path);
        if (open != null) {
            return open;
        }
        String token = request.cookie(cookieName()).orElse("");
        Session session = sessions.find(token)
                .orElseThrow(() -> new HttpFailure(401, "UNAUTHORIZED", "Log in to continue"));
        if (!request.method().equals("GET")
                && !Passwords.sameSecret(request.header("X-CSRF-Token").orElse(""), session.csrfToken())) {
            throw new HttpFailure(403, "UNAUTHORIZED", "The X-CSRF-Token header is missing or wrong");
        }
        if (path.equals("logout")) {
            allow(request, "POST");
            sessions.end(token);
            return new Response(204, "application/json", new byte[0], Map.of("Set-Cookie", cookie("", 0)));
        }
        if (path.equals("session")) {
            allow(request, "GET");
            return Response.json(view(session));
        }
        // Everything below this line is about this installation and not for owners of hosted networks.
        if (session.role() == Role.OWNER) {
            return path.equals("account") ? account(request, session, token) : hosted.owner(request, session, path);
        }
        return installation(request, session, path);
    }

    /** What everybody can reach. Returns null for all other addresses. */
    private Response withoutLogin(Request request, String path) throws IOException, InterruptedException {
        if (path.equals("login")) {
            allow(request, "POST");
            return login(request);
        }
        if (path.equals("registration")) {
            allow(request, "GET");
            return Response.json(new RegistrationView(config.hostedNetworks() > 0));
        }
        if (config.hostedNetworks() > 0 && List.of("register", "links", "report").contains(path)) {
            allow(request, "POST");
            return switch (path) {
                case "register" -> register(request);
                case "links" -> hosted.offer(request);
                default -> hosted.report(request);
            };
        }
        return null;
    }

    /** What the users of this installation can reach. */
    private Response installation(Request request, Session session, String path) throws IOException {
        Matcher maintenance = MAINTENANCE_PATH.matcher(path);
        if (maintenance.matches()) {
            allow(request, "PUT");
            return setMaintenance(request, session, maintenance.group(1));
        }
        Matcher hostedNetwork = HOSTED_PATH.matcher(path);
        if (hostedNetwork.matches()) {
            allow(request, "DELETE");
            requireOperator(session, "remove networks");
            LOGGER.info("User '{}' removed the hosted network {}", session.user(), hostedNetwork.group(1));
            return hosted.remove(UUID.fromString(hostedNetwork.group(1)), null);
        }
        Matcher account = ACCOUNT_PATH.matcher(path);
        if (account.matches()) {
            allow(request, "DELETE");
            requireOperator(session, "delete accounts");
            LOGGER.info("User '{}' deletes the account '{}'", session.user(), account.group(1));
            hosted.deleteAccount(account.group(1));
            sessions.endOthers(account.group(1), "");
            return new Response(204, "application/json", new byte[0], Map.of());
        }
        allow(request, "GET");
        Matcher player = PLAYER_PATH.matcher(path);
        if (player.matches()) {
            return player(player.group(1));
        }
        return switch (path) {
            case "overview" -> Response.json(new Overview(runtime.config().redis().network(), runtime.version().toString(),
                    Instant.now(), runtime.servers().getServers()));
            case "health" -> health();
            case "history" -> history.chart(History.OWN, request.query(), config.sampleInterval());
            case "events" -> history.events(History.OWN, request.query());
            case "hosted" -> hosted.all();
            default -> throw notFound();
        };
    }

    static <T> T await(CompletableFuture<T> future) {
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
        limit(limiter, client);
        // Users of this installation come first, so an account can never take the place of one of them.
        User user = config.users().get(login.username());
        String account = login.username().toLowerCase(Locale.ROOT);
        String hash = user != null ? user.passwordHash()
                : config.hostedNetworks() > 0 && account.matches(ACCOUNT_PATTERN) ? await(hosted.accounts().passwordHash(account)).orElse(null)
                : null;
        if (!withPasswordCheck(() -> Passwords.matches(login.password(), hash))) {
            // The name is not logged, because people sometimes type their password there.
            LOGGER.warn("Failed login from {}", client.getHostAddress());
            throw new HttpFailure(401, "UNAUTHORIZED", "The user name or the password is wrong");
        }
        limiter.succeeded(client);
        if (user == null) {
            return startSession(account, Role.OWNER, client);
        }
        recorder.record(AdminEvent.user(AdminEvent.Kind.LOGIN, login.username(), null));
        return startSession(login.username(), user.role(), client);
    }

    private Response startSession(String name, Role role, InetAddress client) {
        String token = sessions.create(name, role);
        LOGGER.info("User '{}' logged in from {}", name, client.getHostAddress());
        return Response.json(200, view(sessions.find(token).orElseThrow()),
                Map.of("Set-Cookie", cookie(token, config.sessionTimeout().toSeconds())));
    }

    private static SessionView view(Session session) {
        return new SessionView(session.user(), session.role(), session.csrfToken());
    }

    /** Counts an attempt of a client and refuses it if there were too many. */
    static void limit(LoginLimiter limiter, InetAddress client) {
        Duration wait = limiter.tryAttempt(client);
        if (!wait.isZero()) {
            LOGGER.warn("Too many attempts from {}", client.getHostAddress());
            throw new HttpFailure(429, "OVERLOADED", "Too many attempts. Try again in " + (wait.toMinutes() + 1) + " minutes.",
                    Map.of("Retry-After", String.valueOf(wait.toSeconds() + 1)));
        }
    }

    private <T> T withPasswordCheck(Supplier<T> work) throws InterruptedException {
        if (!passwordChecks.tryAcquire(5, TimeUnit.SECONDS)) {
            throw new HttpFailure(503, "OVERLOADED", "Too many people are logging in. Try again in a moment.");
        }
        try {
            return work.get();
        } finally {
            passwordChecks.release();
        }
    }

    // ---- accounts of owners

    private Response register(Request request) throws IOException, InterruptedException {
        RegisterRequest wanted = request.body(RegisterRequest.class);
        String name = wanted.username() == null ? "" : wanted.username().toLowerCase(Locale.ROOT);
        if (!name.matches(ACCOUNT_PATTERN)) {
            throw new HttpFailure(400, "INVALID", "User names have 3 to 32 letters, digits, dashes and underscores");
        }
        checkNewPassword(wanted.password());
        String code = Hosted.code(wanted.code());
        InetAddress client = request.client(config.behindProxy());
        limit(limiter, client);
        if (config.users().keySet().stream().anyMatch(name::equalsIgnoreCase)) {
            throw new HttpFailure(409, "CONFLICT", "This user name is taken");
        }
        String hash = withPasswordCheck(() -> Passwords.hash(wanted.password()));
        await(hosted.accounts().register(name, hash, code));
        LOGGER.info("User '{}' created an account from {}", name, client.getHostAddress());
        return startSession(name, Role.OWNER, client);
    }

    private static void checkNewPassword(String password) {
        if (password == null || password.length() < Passwords.MIN_LENGTH || password.length() > Passwords.MAX_LENGTH) {
            throw new HttpFailure(400, "INVALID", "Passwords have at least " + Passwords.MIN_LENGTH + " characters");
        }
    }

    /** Changes the password or deletes the account. Both need the current password, so a stolen session is not enough. */
    private Response account(Request request, Session session, String token) throws IOException, InterruptedException {
        allow(request, "PUT", "DELETE");
        PasswordRequest change = request.body(PasswordRequest.class);
        boolean delete = request.method().equals("DELETE");
        if (!delete) {
            checkNewPassword(change.newPassword());
        }
        InetAddress client = request.client(config.behindProxy());
        limit(limiter, client);
        String hash = await(hosted.accounts().passwordHash(session.user())).orElse(null);
        if (change.password() == null || !withPasswordCheck(() -> Passwords.matches(change.password(), hash))) {
            throw new HttpFailure(403, "UNAUTHORIZED", "The current password is wrong");
        }
        limiter.succeeded(client);
        if (delete) {
            hosted.deleteAccount(session.user());
            sessions.end(token);
        } else {
            await(hosted.accounts().setPassword(session.user(), withPasswordCheck(() -> Passwords.hash(change.newPassword()))));
        }
        sessions.endOthers(session.user(), token);
        return new Response(204, "application/json", new byte[0], delete ? Map.of("Set-Cookie", cookie("", 0)) : Map.of());
    }

    // ---- network

    private static void requireOperator(Session session, String what) {
        if (session.role() != Role.OPERATOR) {
            throw new HttpFailure(403, "UNAUTHORIZED", "Your role 'viewer' cannot " + what);
        }
    }

    private Response setMaintenance(Request request, Session session, String serverId) throws IOException {
        requireOperator(session, "change the maintenance mode");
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
