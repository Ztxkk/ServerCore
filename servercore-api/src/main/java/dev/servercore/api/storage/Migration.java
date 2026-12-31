package dev.servercore.api.storage;

import java.util.List;
import java.util.Objects;
import java.util.function.Function;

/**
 * One step of a schema. Applied migrations must never be edited; add a new one instead.
 *
 * <p>MariaDB commits each schema statement on its own. Write statements that can run again, for example with
 * {@code IF NOT EXISTS}, so that a migration that failed halfway can be repeated.
 *
 * @param version     position in the namespace, starting at 1
 * @param description short text for the logs
 * @param statements  creates the SQL statements for a database
 */
public record Migration(int version, String description, Function<SqlDialect, List<String>> statements) {

    public Migration {
        Objects.requireNonNull(description, "description");
        Objects.requireNonNull(statements, "statements");
        if (version < 1) {
            throw new IllegalArgumentException("Migration versions start at 1");
        }
    }

    /**
     * Creates a migration that is the same for all databases.
     *
     * @param version     position in the namespace
     * @param description short text for the logs
     * @param statements  the SQL statements
     * @return the migration
     */
    public static Migration of(int version, String description, String... statements) {
        List<String> list = List.of(statements);
        return new Migration(version, description, dialect -> list);
    }
}
