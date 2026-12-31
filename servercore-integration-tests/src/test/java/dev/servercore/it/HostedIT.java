package dev.servercore.it;

import static dev.servercore.it.Eventually.eventually;
import static dev.servercore.it.Network.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.servercore.admin.AdminConfig;
import dev.servercore.admin.AdminServer;
import dev.servercore.admin.Passwords;
import dev.servercore.api.servers.PlatformType;
import dev.servercore.common.Settings;
import dev.servercore.core.ServerCoreCommand;
import dev.servercore.core.ServerCoreRuntime;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.file.Files;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Networks of other people on one dashboard. */
class HostedIT {

    private static final String PASSWORD = "correct horse battery";
    private static final String HASH = Passwords.hash(PASSWORD);

    /** A dashboard with accounts. The address of each client is made up, so that the limits do not disturb. */
    private static final class Dashboard implements AutoCloseable {

        final Network network;
        final AdminServer server;
        final HttpClient http = HttpClient.newHttpClient();

        Dashboard(String database, int hostedNetworks) {
            network = new Network(database);
            ServerCoreRuntime runtime = network.startReady("admin", PlatformType.STANDALONE);
            network.startReady("private-server", PlatformType.PAPER);
            Properties properties = new Properties();
            properties.putAll(Map.of("admin.port", "0", "admin.sample-interval", "1s", "admin.secure-cookies", "false",
                    "admin.behind-proxy", "true", "admin.operator", "Jane <Doe> & Co, Street 1",
                    "admin.contact", "jane@example.com", "admin.report-interval", "1s", "admin.hosted-networks", "" + hostedNetworks,
                    "admin.users.alice", "operator:" + HASH, "admin.users.bob", "viewer:" + HASH));
            server = AdminServer.start(AdminConfig.parse(new Settings(properties, Map.of())), runtime);
        }

        String address() {
            return "http://127.0.0.1:" + server.port();
        }

        /** Runs the command like an administrator and returns the code from the address it prints. */
        String link(ServerCoreRuntime runtime) {
            List<String> lines = await(ServerCoreCommand.run(runtime, true, "link", address()));
            String prefix = address() + "/#/link/";
            assertTrue(lines.size() == 3 && lines.get(1).strip().startsWith(prefix), lines.toString());
            return lines.get(1).strip().substring(prefix.length());
        }

        @Override
        public void close() {
            http.close();
            server.close();
            network.close();
        }
    }

    private static final class Client {

        private static int clients;
        final Dashboard dashboard;
        final String ip = "192.0.2." + ++clients;
        String cookie = "";
        String csrf = "";

        Client(Dashboard dashboard) {
            this.dashboard = dashboard;
        }

        HttpResponse<String> send(String method, String path, String body, String... headers) {
            var request = HttpRequest.newBuilder(URI.create(dashboard.address() + "/api/v1/" + path).normalize()).header("Content-Type", "application/json")
                    .header("X-Forwarded-For", ip).header("X-CSRF-Token", csrf.isEmpty() ? "none" : csrf)
                    .method(method, body == null ? BodyPublishers.noBody() : BodyPublishers.ofString(body));
            if (!cookie.isEmpty()) {
                request.header("Cookie", cookie);
            }
            if (headers.length > 0) {
                request.headers(headers);
            }
            try {
                var response = dashboard.http.send(request.build(), BodyHandlers.ofString());
                if (response.statusCode() == 200 && (path.equals("login") || path.equals("register"))) {
                    cookie = response.headers().firstValue("Set-Cookie").orElseThrow().split(";")[0];
                    csrf = json(response).get("csrfToken").getAsString();
                }
                return response;
            } catch (IOException e) {
                throw new AssertionError(e);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new AssertionError(e);
            }
        }

        int status(String method, String path, String body) {
            return send(method, path, body).statusCode();
        }

        int register(String name, String password, String code) {
            return status("POST", "register", object("username", name, "password", password, "code", code));
        }

        int login(String name, String password) {
            return status("POST", "login", object("username", name, "password", password));
        }

        JsonObject get(String path) {
            var response = send("GET", path, null);
            assertEquals(200, response.statusCode(), response.body());
            return json(response);
        }

        List<String> servers(String query) {
            return get("overview" + query).getAsJsonArray("servers").asList().stream()
                    .map(server -> server.getAsJsonObject().get("id").getAsString()).sorted().toList();
        }
    }

    private static JsonObject json(HttpResponse<String> response) {
        return JsonParser.parseString(response.body()).getAsJsonObject();
    }

    private static String object(String... values) {
        JsonObject object = new JsonObject();
        for (int i = 0; i < values.length; i += 2) {
            object.addProperty(values[i], values[i + 1]);
        }
        return object.toString();
    }

    @ParameterizedTest
    @ValueSource(strings = {"mariadb", "postgresql"})
    void ownersSeeTheirOwnNetworkAndNothingElse(String database) {
        try (Dashboard dashboard = new Dashboard(database, 10); Network first = new Network("mariadb"); Network second = new Network("postgresql")) {
            ServerCoreRuntime proxy = first.startReady("proxy", PlatformType.VELOCITY);
            first.startReady("survival", PlatformType.PAPER);
            ServerCoreRuntime games = second.startReady("games", PlatformType.FOLIA);
            Client carol = new Client(dashboard);
            Client dave = new Client(dashboard);
            assertEquals(200, carol.register("Carol", PASSWORD, dashboard.link(proxy)));
            assertEquals(200, dave.register("dave", PASSWORD, dashboard.link(games)));
            assertEquals("OWNER", carol.get("session").get("role").getAsString());

            eventually("carol sees her servers", () -> carol.servers("").equals(List.of("proxy", "survival")));
            eventually("dave sees his server", () -> dave.servers("").equals(List.of("games")));
            eventually("both have a history of their own", () -> carol.get("history?period=1h").getAsJsonObject("servers").keySet()
                    .containsAll(List.of("proxy", "survival")) && dave.get("history?period=1h").getAsJsonObject("servers").has("games"));
            assertEquals(1, dave.get("history?period=1h").getAsJsonObject("servers").size());
            assertTrue(carol.get("health").get("healthy").getAsBoolean());

            // Neither addresses nor metadata leave the network.
            String overview = carol.send("GET", "overview", null).body();
            assertFalse(overview.contains("25565") || overview.contains("private-server"), overview);

            // The network of somebody else looks like one that does not exist.
            String networkOfDave = dave.get("networks").getAsJsonArray("networks").get(0).getAsJsonObject().get("id").getAsString();
            for (String path : new String[] {"overview", "health", "history", "events"}) {
                assertEquals(404, carol.status("GET", path + "?network=" + networkOfDave, null), path);
                assertEquals(404, carol.status("GET", path + "?network=" + new UUID(0, 0), null), path);
                assertEquals(404, carol.status("GET", path + "?network=x'%20OR%201=1", null), path);
            }
            assertEquals(404, carol.status("DELETE", "networks/" + networkOfDave, null));
            // Nor is there a way to what belongs to the installation.
            for (String path : new String[] {"players/Steve", "hosted", "nothing"}) {
                assertEquals(404, carol.status("GET", path, null), path);
            }
            assertEquals(405, carol.status("PUT", "servers/private-server/maintenance", "{\"enabled\":true}"));
            assertEquals(405, carol.status("DELETE", "hosted/" + networkOfDave, null));
            assertEquals(List.of("games"), dave.servers(""));

            // The operator sees the own network, and the list of the others.
            Client alice = new Client(dashboard);
            assertEquals(200, alice.login("alice", PASSWORD));
            assertEquals(List.of("admin", "private-server"), alice.servers(""));
            assertFalse(alice.get("history?period=1h").getAsJsonObject("servers").has("games"));
            assertEquals(2, alice.get("hosted").getAsJsonArray("networks").size());
            assertEquals(404, alice.status("GET", "networks", null));

            // A change of the state is an event, and the end of the reports is visible.
            games.close();
            eventually("dave notices", () -> dave.get("overview").getAsJsonArray("servers").get(0).getAsJsonObject().get("status")
                    .getAsString().matches("OFFLINE|UNAVAILABLE") && !dave.get("health").get("healthy").getAsBoolean());

            Client bob = new Client(dashboard);
            bob.login("bob", PASSWORD);
            assertEquals(403, bob.status("DELETE", "hosted/" + networkOfDave, null));
            assertEquals(204, alice.status("DELETE", "hosted/" + networkOfDave, null));
            assertEquals(List.of(), dave.servers(""));
            assertEquals(0, dave.get("events").getAsJsonArray("events").size());

            // The operator can delete an account on request, for example if the password is lost.
            assertEquals(2, alice.get("hosted").getAsJsonArray("accounts").size());
            assertEquals(405, dave.status("DELETE", "hosted/accounts/carol", null));
            assertEquals(403, bob.status("DELETE", "hosted/accounts/dave", null));
            assertEquals(204, alice.status("DELETE", "hosted/accounts/carol", null));
            assertEquals(404, alice.status("DELETE", "hosted/accounts/carol", null));
            assertEquals(401, carol.status("GET", "session", null));
            assertEquals(401, carol.login("carol", PASSWORD));
            assertEquals(0, alice.get("hosted").getAsJsonArray("networks").size());
            assertEquals(200, dave.status("GET", "session", null));
        }
    }

    @Test
    void codesWorkOnceAndAccountsNeedOne() throws IOException {
        try (Dashboard dashboard = new Dashboard("mariadb", 2); Network network = new Network("mariadb")) {
            ServerCoreRuntime server = network.startReady("lobby", PlatformType.PAPER);
            assertEquals(List.of("Use this command in the console of the server."),
                    await(ServerCoreCommand.run(server, false, "link", dashboard.address())));
            Client carol = new Client(dashboard);
            assertEquals(404, carol.register("carol", PASSWORD, "AAAA-AAAA-AAAA"));
            String code = dashboard.link(server);
            assertEquals(400, carol.register("carol", "too short", code));
            assertEquals(400, carol.register("c'; --", PASSWORD, code));
            assertEquals(400, carol.register("carol", PASSWORD, "' OR 1=1 -- "));
            assertEquals(409, new Client(dashboard).register("ALICE", PASSWORD, code), "Users of the installation keep their name");
            assertEquals(200, carol.register("carol", PASSWORD, code.toLowerCase(java.util.Locale.ROOT)));
            Client mallory = new Client(dashboard);
            assertEquals(404, mallory.register("mallory", PASSWORD, code), "The code was used");
            assertEquals(401, mallory.login("mallory", PASSWORD), "Nothing is left of the failed registration");
            assertEquals(409, mallory.register("carol", PASSWORD, code));

            // A second network for the same account.
            try (Network other = new Network("mariadb")) {
                String second = dashboard.link(other.startReady("other", PlatformType.PAPER));
                assertEquals(400, carol.status("POST", "networks/claim", "{}"));
                assertEquals(200, carol.status("POST", "networks/claim", object("code", second)));
                assertEquals(2, carol.get("networks").getAsJsonArray("networks").size());
                String third = dashboard.link(other.startReady("third", PlatformType.PAPER));
                assertEquals(503, mallory.register("mallory", PASSWORD, third), "The dashboard is full");
            }

            var file = network.directory("lobby").resolve("dashboard.properties");
            eventually("the lobby reports", () -> carol.get("networks").toString().contains("\"servers\":1"));
            assertTrue(Files.readString(file).contains("token="));

            // Password and account
            Client phone = new Client(dashboard);
            assertEquals(200, phone.login("Carol", PASSWORD));
            assertEquals(403, carol.status("PUT", "account", object("password", "wrong password", "newPassword", "another good one")));
            assertEquals(204, carol.status("PUT", "account", object("password", PASSWORD, "newPassword", "another good one")));
            assertEquals(401, phone.status("GET", "session", null), "Other devices are logged out");
            assertEquals(200, carol.status("GET", "session", null));
            assertEquals(401, phone.login("carol", PASSWORD));
            assertEquals(403, carol.status("DELETE", "account", object("password", PASSWORD)));
            assertEquals(204, carol.status("DELETE", "account", object("password", "another good one")));
            assertEquals(401, carol.status("GET", "session", null));
            assertEquals(401, carol.login("carol", "another good one"));
            eventually("the server stops to report", () -> Files.notExists(file));
        }
    }

    @Test
    void reportsOfStrangersAreChecked() {
        try (Dashboard dashboard = new Dashboard("postgresql", 10)) {
            Client client = new Client(dashboard);
            JsonObject offer = json(client.send("POST", "links", object("network", "main")));
            String[] token = {"Authorization", "Bearer " + offer.get("token").getAsString()};
            String good = "{\"id\":\"a\",\"name\":\"<img src=x onerror=alert(1)>\",\"platform\":\"PAPER\",\"status\":\"ONLINE\",\"playerCount\":5,"
                    + "\"maxPlayers\":-1,\"address\":\"10.0.0.1:1\",\"startedAt\":\"2026-01-01T00:00:00Z\",\"lastHeartbeat\":\"2999-01-01T00:00:00Z\","
                    + "\"metadata\":{\"secret\":\"x\"},\"metrics\":{\"tps\":20,\"evil\":1,\"cpu.load\":-5}}";
            String report = "{\"servers\":[%s],\"components\":[]}";
            assertEquals(400, client.status("POST", "links", object("network", "a b")));
            assertEquals(401, client.send("POST", "report", String.format(report, good)).statusCode());
            assertEquals(401, client.send("POST", "report", String.format(report, good), "Authorization", "Bearer ' OR 1=1 -- ").statusCode());
            var pending = client.send("POST", "report", String.format(report, good), token);
            assertFalse(json(pending).get("linked").getAsBoolean(), "Nothing is stored before the owner agrees");
            assertEquals(200, client.register("erin", PASSWORD, offer.get("code").getAsString()));
            assertEquals(List.of(), client.servers(""));

            Map<String, String> wrong = new HashMap<>();
            wrong.put("two servers with one ID", good + "," + good);
            wrong.put("an ID that is a path", good.replace("\"a\"", "\"../a\""));
            wrong.put("no platform", good.replace("PAPER", "TOASTER"));
            wrong.put("negative players", good.replace("5,", "-5,"));
            wrong.put("a line break in the name", good.replace("<img", "\\n"));
            wrong.put("no metrics", good.replace("\"metrics\"", "\"x\""));
            wrong.put("null", "null");
            wrong.put("too many", String.join(",", java.util.stream.IntStream.range(0, 51).mapToObj(i -> good.replace("\"a\"", "\"a" + i + "\"")
                    .replaceAll("\"metadata.*", "\"metadata\":{},\"metrics\":{}}")).toList()));
            wrong.forEach((name, servers) -> assertEquals(400, client.send("POST", "report", String.format(report, servers), token).statusCode(), name));
            assertEquals(413, client.send("POST", "report", " ".repeat(70_000), token).statusCode());

            assertEquals(200, client.send("POST", "report", String.format(report, good), token).statusCode());
            assertEquals(429, client.send("POST", "report", String.format(report, good), token).statusCode());
            JsonObject server = client.get("overview").getAsJsonArray("servers").get(0).getAsJsonObject();
            assertEquals("{\"tps\":20.0}", server.get("metrics").toString());
            assertEquals("{}", server.get("metadata").toString());
            assertTrue(server.get("address").isJsonNull());
            assertTrue(server.get("lastHeartbeat").getAsString().startsWith("20") && !server.get("lastHeartbeat").getAsString().startsWith("2999"));

            Client flood = new Client(dashboard);
            int accepted = 0;
            while (accepted < 20 && flood.status("POST", "links", object("network", "main")) == 200) {
                accepted++;
            }
            assertEquals(10, accepted);
        }
    }

    @Test
    void thePrivacyPolicyHasTheValuesOfTheInstallation() {
        try (Dashboard dashboard = new Dashboard("mariadb", 5)) {
            Client client = new Client(dashboard);
            for (String page : new String[] {"privacy", "terms"}) {
                var response = client.send("GET", "../../" + page, null);
                assertEquals(200, response.statusCode());
                assertTrue(response.body().contains("Jane &lt;Doe&gt; &amp; Co, Street 1") && response.body().contains("mailto:jane@example.com"));
                assertFalse(response.body().contains("{{"), page);
            }
            String privacy = client.send("GET", "../../privacy", null).body();
            assertTrue(privacy.contains("<td>30 days</td>") && privacy.contains("at most 12 hours"));
        }
    }

    @Test
    void withoutHostedNetworksNothingOfThisExists() {
        try (Dashboard dashboard = new Dashboard("mariadb", 0); Network network = new Network("mariadb")) {
            Client client = new Client(dashboard);
            assertFalse(client.get("registration").get("open").getAsBoolean());
            for (String path : new String[] {"register", "links", "report"}) {
                assertEquals(401, client.status("POST", path, "{}"), path);
            }
            assertEquals(404, client.status("GET", "../../privacy", null));
            ServerCoreRuntime server = network.startReady("lobby", PlatformType.PAPER);
            assertEquals(1, await(ServerCoreCommand.run(server, true, "link", dashboard.address())).size());
            for (String address : new String[] {"http://panel.example.com", "ftp://localhost", "https://", "https://user@panel.example.com", "%"}) {
                assertTrue(await(ServerCoreCommand.run(server, true, "link", address)).getFirst().contains("must look like"), address);
            }
            assertTrue(Files.notExists(network.directory("lobby").resolve("dashboard.properties")));
        }
    }
}
