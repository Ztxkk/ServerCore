package dev.servercore.admin;

import dev.servercore.api.ErrorCode;
import dev.servercore.api.ServerCoreException;
import dev.servercore.api.storage.Migration;
import dev.servercore.api.storage.SqlFunction;
import dev.servercore.api.storage.Storage;
import dev.servercore.common.Json;
import dev.servercore.core.NetworkReport;
import java.security.SecureRandom;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/** Accounts of people who link their own networks, and the last report of each network. */
final class Accounts {

    /**
     * A network of somebody else.
     *
     * @param reportedAt time of the last report, or null
     * @param report     the last report, or null
     */
    record HostedNetwork(UUID id, String account, String name, Instant reportedAt, NetworkReport report) {
    }

    record Account(String name, Instant createdAt) {
    }

    /** @param token what the network identifies itself with. Only hashes of the code and the token are kept. */
    record Offer(String code, String token) {
    }

    /** @param before the state before the report. Its account is null if nobody has accepted the link yet. */
    record Reported(HostedNetwork before, boolean tooEarly) {
    }

    static final Duration OFFER_VALID = Duration.ofMinutes(15);
    private static final int MAX_OFFERS = 1000;
    private static final int MAX_PER_ACCOUNT = 20;
    /** Without characters that look alike. */
    private static final String ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final String COLUMNS = "SELECT id, account, name, reported_at, report FROM ";

    private final Storage storage;
    private final int maxNetworks;
    private final String accounts;
    private final String networks;

    Accounts(Storage storage, String tablePrefix, int maxNetworks) {
        this.storage = storage;
        this.maxNetworks = maxNetworks;
        this.accounts = tablePrefix + "admin_accounts";
        this.networks = tablePrefix + "admin_networks";
    }

    CompletableFuture<Integer> migrate() {
        return storage.migrate("servercore-accounts", List.of(new Migration(1, "create accounts and networks", dialect -> List.of(
                "CREATE TABLE IF NOT EXISTS " + accounts + " (name VARCHAR(32) NOT NULL PRIMARY KEY, "
                        + "password_hash VARCHAR(255) NOT NULL, created_at BIGINT NOT NULL)",
                "CREATE TABLE IF NOT EXISTS " + networks + " (id UUID NOT NULL PRIMARY KEY, account VARCHAR(32), "
                        + "name VARCHAR(32) NOT NULL, token_hash CHAR(64) NOT NULL UNIQUE, code_hash CHAR(64) UNIQUE, "
                        + "created_at BIGINT NOT NULL, reported_at BIGINT, report " + dialect.longText() + ")",
                "CREATE INDEX IF NOT EXISTS " + networks + "_account ON " + networks + " (account)"))));
    }

    private static String hash(String secret) {
        return HexFormat.of().formatHex(Passwords.sha256(secret));
    }

    private static int update(Connection connection, String sql, Object... parameters) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            History.bind(statement, parameters);
            return statement.executeUpdate();
        }
    }

    private static int count(Connection connection, String sql, Object... parameters) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            History.bind(statement, parameters);
            try (ResultSet row = statement.executeQuery()) {
                row.next();
                return row.getInt(1);
            }
        }
    }

    // ---- accounts

    CompletableFuture<Optional<String>> passwordHash(String name) {
        return storage.query(connection -> {
            // codeforge:ignore CF-S0110 -- only the table name is inserted, and its prefix is checked in JdbcStorage
            try (PreparedStatement statement = connection.prepareStatement("SELECT password_hash FROM " + accounts + " WHERE name = ?")) {
                History.bind(statement, name);
                try (ResultSet row = statement.executeQuery()) {
                    return row.next() ? Optional.of(row.getString(1)) : Optional.<String>empty();
                }
            }
        });
    }

    /** Creates an account together with its first network, so that only people with a server can have one. */
    CompletableFuture<Void> register(String name, String passwordHash, String code) {
        return storage.transaction(connection -> {
            if (count(connection, "SELECT COUNT(*) FROM " + accounts + " WHERE name = ?", name) > 0) {
                throw new ServerCoreException(ErrorCode.CONFLICT, "This user name is taken");
            }
            update(connection, "INSERT INTO " + accounts + " (name, password_hash, created_at) VALUES (?, ?, ?)", name, passwordHash,
                    Instant.now());
            claim(connection, name, code);
            return null;
        });
    }

    CompletableFuture<Void> setPassword(String name, String passwordHash) {
        return storage.query(connection -> {
            update(connection, "UPDATE " + accounts + " SET password_hash = ? WHERE name = ?", passwordHash, name);
            return null;
        });
    }

    /** Deletes an account with its networks. Returns whether it existed. */
    CompletableFuture<Boolean> delete(String name) {
        return storage.transaction(connection -> {
            update(connection, "DELETE FROM " + networks + " WHERE account = ?", name);
            return update(connection, "DELETE FROM " + accounts + " WHERE name = ?", name) > 0;
        });
    }

    CompletableFuture<List<Account>> all() {
        return storage.query(connection -> {
            // codeforge:ignore CF-S0110 -- only the table name is inserted, and its prefix is checked in JdbcStorage
            try (PreparedStatement statement = connection.prepareStatement("SELECT name, created_at FROM " + accounts + " ORDER BY name");
                    ResultSet row = statement.executeQuery()) {
                List<Account> found = new ArrayList<>();
                while (row.next()) {
                    found.add(new Account(row.getString(1), Instant.ofEpochMilli(row.getLong(2))));
                }
                return found;
            }
        });
    }

    // ---- links

    CompletableFuture<Offer> offer(String networkName) {
        StringBuilder code = new StringBuilder();
        for (int i = 0; i < 12; i++) {
            code.append(i > 0 && i % 4 == 0 ? "-" : "").append(ALPHABET.charAt(RANDOM.nextInt(ALPHABET.length())));
        }
        Offer offer = new Offer(code.toString(), Passwords.token());
        return storage.transaction(connection -> {
            update(connection, "DELETE FROM " + networks + " WHERE account IS NULL AND created_at < ?", Instant.now().minus(OFFER_VALID));
            if (count(connection, "SELECT COUNT(*) FROM " + networks + " WHERE account IS NULL") >= MAX_OFFERS) {
                throw new ServerCoreException(ErrorCode.OVERLOADED, "Too many networks are being linked. Try again later");
            }
            update(connection, "INSERT INTO " + networks + " (id, name, token_hash, code_hash, created_at) VALUES (?, ?, ?, ?, ?)",
                    UUID.randomUUID(), networkName, hash(offer.token()), hash(offer.code()), Instant.now());
            return offer;
        });
    }

    CompletableFuture<Void> claim(String account, String code) {
        return storage.transaction(connection -> {
            claim(connection, account, code);
            return null;
        });
    }

    private void claim(Connection connection, String account, String code) throws SQLException {
        if (count(connection, "SELECT COUNT(*) FROM " + networks + " WHERE account IS NOT NULL") >= maxNetworks) {
            throw new ServerCoreException(ErrorCode.OVERLOADED, "This dashboard has no room for further networks");
        }
        if (count(connection, "SELECT COUNT(*) FROM " + networks + " WHERE account = ?", account) >= MAX_PER_ACCOUNT) {
            throw new ServerCoreException(ErrorCode.CONFLICT, "An account can have " + MAX_PER_ACCOUNT + " networks");
        }
        if (update(connection, "UPDATE " + networks + " SET account = ?, code_hash = NULL WHERE code_hash = ? AND account IS NULL "
                + "AND created_at >= ?", account, hash(code), Instant.now().minus(OFFER_VALID)) == 0) {
            throw new ServerCoreException(ErrorCode.NOT_FOUND, "The code is wrong or has expired. Run 'servercore link' again");
        }
    }

    // ---- networks

    CompletableFuture<List<HostedNetwork>> networks(String account) {
        return storage.query(networksWhere("account = ?", account));
    }

    CompletableFuture<List<HostedNetwork>> allNetworks() {
        return storage.query(networksWhere("account IS NOT NULL"));
    }

    private SqlFunction<List<HostedNetwork>> networksWhere(String condition, Object... parameters) {
        return connection -> read(connection, COLUMNS + networks + " WHERE " + condition + " ORDER BY name, id", parameters);
    }

    private static List<HostedNetwork> read(Connection connection, String sql, Object... parameters) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            History.bind(statement, parameters);
            List<HostedNetwork> found = new ArrayList<>();
            try (ResultSet row = statement.executeQuery()) {
                while (row.next()) {
                    String report = row.getString(5);
                    found.add(new HostedNetwork(row.getObject(1, UUID.class), row.getString(2), row.getString(3),
                            report == null ? null : Instant.ofEpochMilli(row.getLong(4)),
                            report == null ? null : Json.read(report, NetworkReport.class)));
                }
            }
            return found;
        }
    }

    /**
     * Stores a report if the network belongs to an account.
     *
     * @param minGap reports that follow faster are not stored
     * @return the state before, or empty if no network has this token
     */
    CompletableFuture<Optional<Reported>> report(String token, NetworkReport report, Instant now, Duration minGap) {
        return storage.transaction(connection -> {
            List<HostedNetwork> found = read(connection, COLUMNS + networks
                    + " WHERE token_hash = ? AND (account IS NOT NULL OR created_at >= ?) FOR UPDATE", hash(token), now.minus(OFFER_VALID));
            if (found.isEmpty()) {
                return Optional.empty();
            }
            HostedNetwork before = found.getFirst();
            boolean tooEarly = before.reportedAt() != null && now.isBefore(before.reportedAt().plus(minGap));
            if (before.account() != null && !tooEarly) {
                update(connection, "UPDATE " + networks + " SET reported_at = ?, report = ? WHERE id = ?", now, Json.write(report),
                        before.id());
            }
            return Optional.of(new Reported(before, tooEarly));
        });
    }

    /** @param account the owner, or null if an operator removes the network */
    CompletableFuture<Boolean> remove(UUID network, String account) {
        return storage.query(connection -> (account == null
                ? update(connection, "DELETE FROM " + networks + " WHERE id = ?", network)
                : update(connection, "DELETE FROM " + networks + " WHERE id = ? AND account = ?", network, account)) > 0);
    }
}
