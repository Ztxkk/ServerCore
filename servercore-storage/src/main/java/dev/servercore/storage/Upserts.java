package dev.servercore.storage;

import dev.servercore.api.ErrorCode;
import dev.servercore.api.ServerCoreException;
import java.util.Collections;
import java.util.List;
import java.util.regex.Pattern;

/** The part of an upsert that is the same in all databases. */
final class Upserts {

    private static final Pattern COLUMN = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");
    private static final Pattern TABLE = Pattern.compile("(" + COLUMN + "\\.)?" + COLUMN);

    private Upserts() {
    }

    /** Names cannot be parameters of a statement, so everything that is not a plain name is refused. */
    static String insert(String table, List<List<String>> parts) {
        List<String> columns = parts.stream().flatMap(List::stream).toList();
        check(TABLE, table);
        columns.forEach(column -> check(COLUMN, column));
        return "INSERT INTO " + table + " (" + String.join(", ", columns) + ") VALUES ("
                + String.join(", ", Collections.nCopies(columns.size(), "?")) + ")";
    }

    private static void check(Pattern allowed, String name) {
        if (!allowed.matcher(name).matches()) {
            throw new ServerCoreException(ErrorCode.INVALID, "Not a valid name of a table or column: '" + name + "'");
        }
    }
}
