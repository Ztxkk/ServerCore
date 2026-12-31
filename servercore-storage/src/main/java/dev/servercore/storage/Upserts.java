package dev.servercore.storage;

import java.util.Collections;
import java.util.List;

/** The part of an upsert that is the same in all databases. */
final class Upserts {

    private Upserts() {
    }

    static String insert(String table, List<List<String>> parts) {
        List<String> columns = parts.stream().flatMap(List::stream).toList();
        return "INSERT INTO " + table + " (" + String.join(", ", columns) + ") VALUES ("
                + String.join(", ", Collections.nCopies(columns.size(), "?")) + ")";
    }
}
