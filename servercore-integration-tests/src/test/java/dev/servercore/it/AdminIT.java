package dev.servercore.it;

import static dev.servercore.it.Eventually.eventually;
import static dev.servercore.it.Network.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.servercore.admin.AdminConfig;
import dev.servercore.admin.AdminServer;
import dev.servercore.admin.Passwords;
import dev.servercore.api.servers.PlatformType;
import dev.servercore.api.servers.ServerStatus;
import dev.servercore.common.Settings;
import dev.servercore.core.ServerCoreRuntime;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse.BodyHandlers;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class AdminIT {

    private static final String PASSWORD = "correct horse battery";
    private static final String METRICS_TOKEN = "metrics-token-metrics-token-1234567";
    /** Hashing is slow on purpose, so all tests share the hash. */
    private static final String HASH = Passwords.hash(PASSWORD);

    /** A running service with one client. */
    private static final class Admin implements AutoCloseable {

        final ServerCoreRuntime runtime;
        final AdminServer server;
        final HttpClient http = HttpClient.newHttpClient();
        String cookie = "";
        String csrf = "";

        Admin(Network network, String... settings) {
            runtime = network.startReady("admin", PlatformType.STANDALONE);
            Properties properties = new Properties();
            properties.putAll(Map.of("admin.port", "0", "admin.sample-interval", "1s", "admin.secure-cookies", "false",
                    "admin.metrics-token", METRICS_TOKEN, "admin.users.alice", "operator:" + HASH, "admin.users.bob", "viewer:" + HASH));
            for (int i = 0; i < settings.length; i += 2) {
                properties.setProperty(settings[i], settings[i + 1]);
            }
            server = AdminServer.start(AdminConfig.parse(new Settings(properties, Map.of())), runtime);
        }

        HttpRequest.Builder request(String path) {
            var builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.port() + path));
            return cookie.isEmpty() ? builder : builder.header("Cookie", cookie);
        }

        HttpResponse<String> send(HttpRequest.Builder request) {
            try {
                return http.send(request.build(), BodyHandlers.ofString());
            } catch (IOException e) {
                throw new AssertionError(e);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new AssertionError(e);
            }
        }

        HttpResponse<String> login(String user, String password) {
            JsonObject body = new JsonObject();
            body.addProperty("username", user);
            body.addProperty("password", password);
            var response = send(request("/api/v1/login").header("Content-Type", "application/json")
                    .POST(BodyPublishers.ofString(body.toString())));
            if (response.statusCode() == 200) {
                cookie = response.headers().firstValue("Set-Cookie").orElseThrow().split(";")[0];
                csrf = json(response).get("csrfToken").getAsString();
            }
            return response;
        }

        JsonObject get(String path) {
            var response = send(request("/api/v1/" + path));
            assertEquals(200, response.statusCode(), response.body());
            return json(response);
        }

        HttpResponse<String> setMaintenance(String serverId, String body) {
            return send(request("/api/v1/servers/" + serverId + "/maintenance").header("Content-Type", "application/json")
                    .header("X-CSRF-Token", csrf).PUT(BodyPublishers.ofString(body)));
        }

        static JsonObject json(HttpResponse<String> response) {
            return JsonParser.parseString(response.body()).getAsJsonObject();
        }

        @Override
        public void close() {
            http.close();
            server.close();
        }
    }

    @Test
    void nothingIsReadableWithoutLogin() {
        try (Network network = new Network("mariadb"); Admin admin = new Admin(network)) {
            for (String path : new String[] {"session", "overview", "health", "history", "events", "players/Steve", "nothing"}) {
                var response = admin.send(admin.request("/api/v1/" + path));
                assertEquals(401, response.statusCode(), path);
                assertFalse(response.body().contains("admin"), response.body());
            }
            assertEquals(401, admin.setMaintenance("admin", "{\"enabled\":true}").statusCode());
            assertEquals(401, admin.send(admin.request("/metrics")).statusCode());
            assertEquals(401, admin.send(admin.request("/metrics").header("Authorization", "Bearer wrong")).statusCode());
            assertEquals("OK\n", admin.send(admin.request("/healthz")).body());
            assertEquals(404, admin.send(admin.request("/../admin.properties")).statusCode());
            assertEquals(404, admin.send(admin.request("/dashboard/index.html")).statusCode());

            var page = admin.send(admin.request("/"));
            assertEquals(200, page.statusCode());
            assertTrue(page.headers().firstValue("Content-Security-Policy").orElseThrow().contains("frame-ancestors 'none'"));
            assertEquals("nosniff", page.headers().firstValue("X-Content-Type-Options").orElseThrow());
            assertEquals(304, admin.send(admin.request("/").header("If-None-Match", page.headers().firstValue("ETag").orElseThrow()))
                    .statusCode());
        }
    }

    @Test
    void loginSessionAndLogout() {
        try (Network network = new Network("postgresql"); Admin admin = new Admin(network)) {
            assertEquals(401, admin.login("alice", "wrong password").statusCode());
            assertEquals(401, admin.login("nobody", PASSWORD).statusCode());
            var form = admin.send(admin.request("/api/v1/login").header("Content-Type", "text/plain")
                    .POST(BodyPublishers.ofString("{\"username\":\"alice\",\"password\":\"" + PASSWORD + "\"}")));
            assertEquals(415, form.statusCode());
            assertEquals(400, admin.send(admin.request("/api/v1/login").header("Content-Type", "application/json")
                    .POST(BodyPublishers.ofString("[1]"))).statusCode());
            assertEquals(413, admin.send(admin.request("/api/v1/login").header("Content-Type", "application/json")
                    .POST(BodyPublishers.ofString(" ".repeat(20_000)))).statusCode());
            assertEquals(405, admin.send(admin.request("/api/v1/login")).statusCode());

            var response = admin.login("alice", PASSWORD);
            assertEquals(200, response.statusCode());
            String cookie = response.headers().firstValue("Set-Cookie").orElseThrow();
            assertTrue(cookie.contains("HttpOnly") && cookie.contains("SameSite=Strict"), cookie);
            assertEquals("OPERATOR", admin.get("session").get("role").getAsString());
            assertEquals(404, admin.send(admin.request("/api/v1/nothing")).statusCode());
            // A change without the token of the page is refused, even though the browser sends the cookie.
            assertEquals(403, admin.send(admin.request("/api/v1/logout").POST(BodyPublishers.noBody())).statusCode());
            assertEquals(204, admin.send(admin.request("/api/v1/logout").header("X-CSRF-Token", admin.csrf)
                    .POST(BodyPublishers.noBody())).statusCode());
            assertEquals(401, admin.send(admin.request("/api/v1/session")).statusCode());
        }
    }

    @Test
    void passwordsCannotBeGuessedQuickly() {
        try (Network network = new Network("mariadb"); Admin admin = new Admin(network, "admin.behind-proxy", "true")) {
            HttpResponse<String> last = null;
            for (int i = 0; i <= 10; i++) {
                // The client can add addresses in front, but not behind the one that the proxy adds.
                last = admin.send(admin.request("/api/v1/login").header("Content-Type", "application/json")
                        .header("X-Forwarded-For", "10.0.0." + i + ", 192.0.2.1")
                        .POST(BodyPublishers.ofString("{\"username\":\"alice\",\"password\":\"guess " + i + "\"}")));
            }
            assertEquals(429, last.statusCode());
            assertTrue(last.headers().firstValue("Retry-After").isPresent());
            assertEquals(200, admin.login("alice", PASSWORD).statusCode(), "Other clients are not affected");
        }
    }

    @Test
    void aSecondAccountDoesNotAllowMoreGuesses() {
        try (Network network = new Network("mariadb"); Admin admin = new Admin(network)) {
            int guesses = 0;
            while (guesses < 20 && admin.login("alice", "guess " + guesses).statusCode() == 401) {
                guesses++;
                if (guesses % 5 == 0) {
                    admin.login("bob", PASSWORD);
                }
            }
            assertEquals(10, guesses);
        }
    }

    /** Texts that change a statement if they become a part of it. */
    private static final List<String> INJECTIONS = List.of("' OR '1'='1", "alice' -- ", "alice'/*", "' UNION SELECT 1,2,3 -- ",
            "'; DROP TABLE players; -- ", "\\' OR 1=1 -- ", "\" OR \"\"=\"", "1 OR SLEEP(5)", "'||pg_sleep(5)||'", "%", "_____", "$1", "?",
            "alice\u0000", "alice\nINFO User 'alice' logged in", "\u02bc OR 1=1 -- ");

    @ParameterizedTest
    @ValueSource(strings = {"mariadb", "postgresql"})
    void injectedSqlIsOnlyText(String database) {
        try (Network network = new Network(database); Admin admin = new Admin(network, "admin.behind-proxy", "true")) {
            UUID steve = UUID.randomUUID();
            UUID mallory = UUID.randomUUID();
            String evilName = "x'); DROP TABLE a; -- ";
            for (var player : Map.of(steve, "Steve", mallory, evilName).entrySet()) {
                admin.runtime.players().connected(player.getKey(), player.getValue());
            }
            int client = 0;
            for (String text : INJECTIONS) {
                for (String[] login : new String[][] {{text, PASSWORD}, {"alice", text}}) {
                    JsonObject body = new JsonObject();
                    body.addProperty("username", login[0]);
                    body.addProperty("password", login[1]);
                    var response = admin.send(admin.request("/api/v1/login").header("Content-Type", "application/json")
                            .header("X-Forwarded-For", "192.0.2." + ++client).POST(BodyPublishers.ofString(body.toString())));
                    assertEquals(401, response.statusCode(), text);
                    assertTrue(response.headers().firstValue("Set-Cookie").isEmpty());
                }
            }
            admin.login("alice", PASSWORD);
            for (String text : INJECTIONS) {
                String encoded = URLEncoder.encode(text, StandardCharsets.UTF_8).replace("+", "%20");
                long start = System.nanoTime();
                int player = admin.send(admin.request("/api/v1/players/" + encoded)).statusCode();
                assertTrue(player == 404 || player == 400, text + ": " + player);
                var byServer = admin.send(admin.request("/api/v1/events?server=" + encoded));
                assertTrue(byServer.statusCode() == 400 || Admin.json(byServer).getAsJsonArray("events").isEmpty(), text);
                for (String filter : new String[] {"events?kind=", "events?player=", "events?limit=", "events?before=1_", "history?period="}) {
                    assertEquals(400, admin.send(admin.request("/api/v1/" + filter + encoded)).statusCode(), filter + text);
                }
                int maintenance = admin.setMaintenance(encoded, "{\"enabled\":true}").statusCode();
                assertTrue(List.of(400, 404, 405).contains(maintenance), text + ": " + maintenance);
                assertTrue(System.nanoTime() - start < 4_000_000_000L, "The database executed " + text);
            }
            // The name of a player is stored and shown as it is.
            eventually("both players are stored", () -> admin.get("players/" + mallory).getAsJsonObject("profile").get("name")
                    .getAsString().equals(evilName) && admin.get("players/steve").getAsJsonObject("profile").get("uuid").getAsString()
                    .equals(steve.toString()));
        }
    }

    @Test
    void brokenLoginsAreRefusedWithoutAFailure() {
        try (Network network = new Network("mariadb"); Admin admin = new Admin(network, "admin.behind-proxy", "true")) {
            int client = 0;
            for (String body : new String[] {"", "null", "true", "\"alice\"", "{", "{}", "{\"username\":\"alice\"}",
                    "{\"username\":null,\"password\":null}", "{\"username\":{\"$ne\":null},\"password\":{\"$ne\":null}}",
                    "{\"username\":[\"alice\"],\"password\":[]}", "{\"username\":\"alice\",\"password\":true}",
                    "{\"a\":" + "[".repeat(8000) + "]".repeat(8000) + "}", "[".repeat(16_000),
                    "{\"username\":\"alice\",\"password\":\"" + "a".repeat(15_000) + "\"}",
                    "{\"username\":\"alice\",\"password\":\"\",\"role\":\"OPERATOR\",\"passwordHash\":\"x\"}"}) {
                var response = admin.send(admin.request("/api/v1/login").header("Content-Type", "application/json")
                        .header("X-Forwarded-For", "192.0.2." + ++client).POST(BodyPublishers.ofString(body)));
                assertTrue(response.statusCode() == 400 || response.statusCode() == 401,
                        response.statusCode() + " for " + body.substring(0, Math.min(60, body.length())));
            }
            for (String cookie : new String[] {"servercore=", "servercore=x", "servercore=' OR 1=1 -- ", "servercore=" + "a".repeat(4000)}) {
                admin.cookie = cookie;
                assertEquals(401, admin.send(admin.request("/api/v1/overview")).statusCode());
            }
        }
    }

    @Test
    void secureCookiesAreTiedToTheHost() {
        try (Network network = new Network("mariadb"); Admin admin = new Admin(network, "admin.secure-cookies", "true")) {
            String cookie = admin.login("alice", PASSWORD).headers().firstValue("Set-Cookie").orElseThrow();
            assertTrue(cookie.startsWith("__Host-servercore=") && cookie.contains("; Secure"), cookie);
            admin.get("session");
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"mariadb", "postgresql"})
    void operatorsControlTheMaintenanceMode(String database) {
        try (Network network = new Network(database); Admin admin = new Admin(network)) {
            ServerCoreRuntime lobby = network.startReady("lobby-1", PlatformType.PAPER);
            admin.login("bob", PASSWORD);
            assertEquals(403, admin.setMaintenance("lobby-1", "{\"enabled\":true}").statusCode());
            admin.login("alice", PASSWORD);
            assertEquals(400, admin.setMaintenance("lobby-1", "{}").statusCode());
            assertEquals(404, admin.setMaintenance("nobody", "{\"enabled\":true}").statusCode());
            var response = admin.setMaintenance("lobby-1", "{\"enabled\":true}");
            assertEquals(200, response.statusCode(), response.body());
            assertTrue(Admin.json(response).get("maintenance").getAsBoolean());
            eventually("the server knows", () -> lobby.servers().self().status() == ServerStatus.MAINTENANCE);
            eventually("the change is in the history", () -> {
                var events = admin.get("events?kind=MAINTENANCE_ON").getAsJsonArray("events");
                return events.size() == 1 && events.get(0).getAsJsonObject().get("user").getAsString().equals("alice");
            });
            assertEquals(200, admin.setMaintenance("lobby-1", "{\"enabled\":false}").statusCode());
            eventually("the server is open", () -> lobby.servers().self().status() == ServerStatus.ONLINE);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"mariadb", "postgresql"})
    void theHistoryShowsWhatHappened(String database) {
        try (Network network = new Network(database); Admin admin = new Admin(network)) {
            admin.login("bob", PASSWORD);
            ServerCoreRuntime lobby = network.startReady("lobby-1", PlatformType.PAPER);
            ServerCoreRuntime game = network.startReady("game-1", PlatformType.FOLIA);
            UUID steve = UUID.randomUUID();
            lobby.players().connected(steve, "Steve");
            lobby.players().disconnected(steve);

            eventually("the player events are stored", () -> admin.get("events?player=" + steve).getAsJsonArray("events").size() == 2);
            var newest = admin.get("events?player=" + steve + "&limit=1");
            var disconnect = newest.getAsJsonArray("events").get(0).getAsJsonObject();
            assertEquals("PLAYER_DISCONNECTED", disconnect.get("kind").getAsString());
            assertEquals("Steve", disconnect.get("playerName").getAsString());
            var older = admin.get("events?player=" + steve + "&limit=1&before=" + newest.get("next").getAsString());
            assertEquals("PLAYER_CONNECTED", older.getAsJsonArray("events").get(0).getAsJsonObject().get("kind").getAsString());

            JsonObject player = admin.get("players/steve");
            assertEquals(steve.toString(), player.getAsJsonObject("profile").get("uuid").getAsString());
            assertTrue(player.get("session").isJsonNull());
            assertEquals(1, player.getAsJsonArray("history").size());
            assertEquals(player, admin.get("players/" + steve));
            assertEquals(404, admin.send(admin.request("/api/v1/players/nobody")).statusCode());

            eventually("samples of both servers are stored", () -> {
                JsonObject chart = admin.get("history?period=1h");
                return chart.getAsJsonObject("servers").has("lobby-1") && chart.getAsJsonObject("servers").has("game-1")
                        && !chart.getAsJsonArray("health").isEmpty();
            });
            JsonObject chart = admin.get("history?period=1h");
            var point = chart.getAsJsonObject("servers").getAsJsonArray("game-1").get(0).getAsJsonArray();
            assertEquals(3, point.get(1).getAsDouble());
            assertEquals(19.5, point.get(2).getAsDouble());
            assertTrue(point.get(0).getAsLong() >= chart.get("from").getAsLong());
            assertTrue(point.get(0).getAsLong() <= Instant.now().toEpochMilli());

            game.close();
            eventually("the end of the server is stored", () -> {
                var events = admin.get("events?kind=SERVER_STATUS&server=game-1").getAsJsonArray("events");
                return !events.isEmpty() && events.get(0).getAsJsonObject().get("to").getAsString().equals("OFFLINE");
            });
            for (String wrong : new String[] {"events?kind=X", "events?player=1", "events?limit=x", "events?before=1_2", "history?period=1y"}) {
                assertEquals(400, admin.send(admin.request("/api/v1/" + wrong)).statusCode(), wrong);
            }
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"mariadb", "postgresql"})
    void overviewHealthAndMetrics(String database) {
        try (Network network = new Network(database); Admin admin = new Admin(network)) {
            network.startReady("lobby-1", PlatformType.PAPER);
            eventually("the server is visible", () -> admin.runtime.servers().getServer("lobby-1").isPresent());
            admin.login("bob", PASSWORD);
            JsonObject overview = admin.get("overview");
            assertEquals(network.name, overview.get("network").getAsString());
            assertEquals(2, overview.getAsJsonArray("servers").size());

            JsonObject health = admin.get("health");
            assertTrue(health.get("healthy").getAsBoolean(), health.toString());
            for (var component : health.getAsJsonArray("components")) {
                JsonObject object = component.getAsJsonObject();
                if (!object.get("name").getAsString().equals("registry")) {
                    assertTrue(object.getAsJsonObject("facts").has("version"), object.toString());
                    assertNotEquals(0, object.get("latencyMs").getAsDouble());
                }
            }
            var metrics = admin.send(admin.request("/metrics").header("Authorization", "Bearer " + METRICS_TOKEN));
            assertEquals(200, metrics.statusCode());
            assertTrue(metrics.body().contains("servercore_server_players{server=\"lobby-1\"} 3.0"), metrics.body());
            assertEquals(Optional.of("no-store"), metrics.headers().firstValue("Cache-Control"));
        }
    }
}
