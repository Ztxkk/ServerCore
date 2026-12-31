package dev.servercore.admin;

import static dev.servercore.admin.AdminServer.allow;
import static dev.servercore.admin.AdminServer.await;
import static dev.servercore.admin.AdminServer.notFound;

import dev.servercore.admin.Accounts.HostedNetwork;
import dev.servercore.admin.Accounts.Offer;
import dev.servercore.admin.Accounts.Reported;
import dev.servercore.admin.AdminServer.ComponentView;
import dev.servercore.admin.AdminServer.HealthView;
import dev.servercore.admin.AdminServer.Overview;
import dev.servercore.admin.Http.Request;
import dev.servercore.admin.Http.Response;
import dev.servercore.admin.Sessions.Session;
import dev.servercore.api.storage.Storage;
import dev.servercore.core.NetworkReport;
import dev.servercore.core.NetworkReport.Answer;
import dev.servercore.core.NetworkReport.LinkOffer;
import dev.servercore.core.NetworkReport.LinkRequest;
import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Networks of other people. Owners only reach what this class returns, and every query of theirs starts with a network
 * that belongs to their account.
 */
final class Hosted {

    private static final Logger LOGGER = LoggerFactory.getLogger(Hosted.class);
    /** nginx.conf has the same limit. */
    private static final int MAX_REPORT = 64 * 1024;
    /** Hosted networks are sampled less often than the own one, because there can be many of them. */
    private static final int SAMPLE_FACTOR = 4;
    private static final Pattern NETWORK_PATH = Pattern.compile("networks/([0-9a-f-]{36})");

    record ClaimRequest(String code) {
    }

    private record NetworkView(UUID id, String name, String account, int servers, Instant reportedAt) {

        static NetworkView of(HostedNetwork network) {
            return new NetworkView(network.id(), network.name(), network.account(),
                    network.report() == null ? 0 : network.report().servers().size(), network.reportedAt());
        }
    }

    private record NetworksView(List<NetworkView> networks) {
    }

    private record HostedView(List<NetworkView> networks, List<Accounts.Account> accounts) {
    }

    private final AdminConfig config;
    private final String version;
    private final History history;
    private final HistoryApi historyApi;
    private final Accounts accounts;
    private final LoginLimiter linkLimiter = new LoginLimiter(System::nanoTime);
    private final Duration sampleInterval;

    Hosted(AdminConfig config, Storage storage, String tablePrefix, String version, History history, HistoryApi historyApi) {
        this.config = config;
        this.version = version;
        this.history = history;
        this.historyApi = historyApi;
        this.accounts = new Accounts(storage, tablePrefix, config.hostedNetworks());
        this.sampleInterval = config.sampleInterval().multipliedBy(SAMPLE_FACTOR);
    }

    Accounts accounts() {
        return accounts;
    }

    // ---- requests of servers

    Response offer(Request request) throws IOException {
        LinkRequest link = request.body(LinkRequest.class);
        if (link.network() == null || !link.network().matches("[a-z0-9_-]{1,32}")) {
            throw new HttpFailure(400, "INVALID", "The name of the network is not valid");
        }
        AdminServer.limit(linkLimiter, request.client(config.behindProxy()));
        Offer offer = await(accounts.offer(link.network()));
        return Response.json(new LinkOffer(offer.code(), offer.token(), (int) Accounts.OFFER_VALID.toSeconds()));
    }

    Response report(Request request) throws IOException {
        String token = request.bearerToken();
        if (token.isEmpty()) {
            throw unknownNetwork();
        }
        // Whole milliseconds, like in the database.
        Instant now = Instant.ofEpochMilli(System.currentTimeMillis());
        NetworkReport report = Reports.check(request.body(NetworkReport.class, MAX_REPORT), now);
        Duration interval = config.reportInterval();
        Reported result = await(accounts.report(token, report, now, interval.dividedBy(2))).orElseThrow(Hosted::unknownNetwork);
        HostedNetwork network = result.before();
        if (result.tooEarly()) {
            throw new HttpFailure(429, "OVERLOADED", "The network reports too often", Map.of("Retry-After", "5"));
        }
        if (network.account() == null) {
            return Response.json(new Answer(false, (int) Math.min(5, interval.toSeconds())));
        }
        long step = sampleInterval.toMillis();
        await(history.addSamples(network.id(), Instant.ofEpochMilli(Math.floorDiv(now.toEpochMilli(), step) * step),
                Reports.samples(network, report, now), Reports.latency(report, "redis"), Reports.latency(report, "database")));
        List<AdminEvent> events = Reports.events(network, report);
        if (!events.isEmpty()) {
            await(history.addEvents(network.id(), events));
        }
        return Response.json(new Answer(true, (int) interval.toSeconds()));
    }

    private static HttpFailure unknownNetwork() {
        return new HttpFailure(401, "UNAUTHORIZED", "No network has this token", Map.of("WWW-Authenticate", "Bearer"));
    }

    // ---- requests of owners

    Response owner(Request request, Session session, String path) throws IOException {
        Matcher network = NETWORK_PATH.matcher(path);
        if (network.matches()) {
            allow(request, "DELETE");
            return remove(UUID.fromString(network.group(1)), session.user());
        }
        if (path.equals("networks/claim")) {
            allow(request, "POST");
            ClaimRequest claim = request.body(ClaimRequest.class);
            await(accounts.claim(session.user(), code(claim.code())));
            LOGGER.info("User '{}' linked a network", session.user());
            return networks(session.user());
        }
        allow(request, "GET");
        if (path.equals("networks")) {
            return networks(session.user());
        }
        HostedNetwork selected = select(request, session.user());
        boolean outdated = selected != null && (selected.reportedAt() == null
                || selected.reportedAt().plus(config.reportInterval().multipliedBy(4)).isBefore(Instant.now()));
        return switch (path) {
            case "overview" -> Response.json(new Overview(selected == null ? "" : selected.name(), version, Instant.now(),
                    selected == null ? List.of() : Reports.servers(selected, outdated)));
            case "health" -> Response.json(health(selected, outdated));
            // An ID that no network has, for accounts without networks.
            case "history" -> historyApi.chart(selected == null ? UUID.randomUUID() : selected.id(), request.query(), sampleInterval);
            case "events" -> historyApi.events(selected == null ? UUID.randomUUID() : selected.id(), request.query());
            default -> throw notFound();
        };
    }

    static String code(String text) {
        if (text == null || !text.strip().toUpperCase(java.util.Locale.ROOT).matches("[A-Z0-9-]{14}")) {
            throw new HttpFailure(400, "INVALID", "The code has the form XXXX-XXXX-XXXX");
        }
        return text.strip().toUpperCase(java.util.Locale.ROOT);
    }

    private Response networks(String account) {
        return Response.json(new NetworksView(await(accounts.networks(account)).stream().map(NetworkView::of).toList()));
    }

    /** Returns the network of the query, or the first one. Null if the account has none. */
    private HostedNetwork select(Request request, String account) {
        List<HostedNetwork> own = await(accounts.networks(account));
        String wanted = request.query().get("network");
        if (wanted == null) {
            return own.isEmpty() ? null : own.getFirst();
        }
        return own.stream().filter(network -> network.id().toString().equals(wanted)).findFirst()
                .orElseThrow(() -> new HttpFailure(404, "NOT_FOUND", "This network is not linked to your account"));
    }

    private static HealthView health(HostedNetwork network, boolean outdated) {
        if (network == null || network.report() == null) {
            return new HealthView(false, List.of());
        }
        List<ComponentView> components = network.report().components().stream()
                .sorted(java.util.Comparator.comparing(NetworkReport.Component::name))
                .map(component -> new ComponentView(component.name(), component.healthy() && !outdated, component.latencyMs(),
                        outdated ? "The network has stopped to report" : component.detail(), Map.of()))
                .toList();
        return new HealthView(components.stream().allMatch(ComponentView::healthy), components);
    }

    /** @param account the owner, or null if an operator removes the network */
    Response remove(UUID network, String account) {
        if (!await(accounts.remove(network, account))) {
            throw notFound();
        }
        await(history.delete(network));
        return new Response(204, "application/json", new byte[0], Map.of());
    }

    void deleteAccount(String account) {
        List<HostedNetwork> own = await(accounts.networks(account));
        if (!await(accounts.delete(account))) {
            throw notFound();
        }
        own.forEach(network -> await(history.delete(network.id())));
        LOGGER.info("The account '{}' was deleted", account);
    }

    // ---- requests of operators

    Response all() {
        return Response.json(new HostedView(await(accounts.allNetworks()).stream().map(NetworkView::of).toList(), await(accounts.all())));
    }
}
