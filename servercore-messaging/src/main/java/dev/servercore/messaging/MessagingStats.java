package dev.servercore.messaging;

import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.atomic.LongAdder;

/** Counters since the start of the server. */
public final class MessagingStats {

    final LongAdder published = new LongAdder();
    final LongAdder publishFailed = new LongAdder();
    final LongAdder handled = new LongAdder();
    final LongAdder handlerFailed = new LongAdder();
    final LongAdder retried = new LongAdder();
    final LongAdder deadLettered = new LongAdder();
    final LongAdder dropped = new LongAdder();
    final LongAdder rejected = new LongAdder();
    final LongAdder duplicates = new LongAdder();

    public Map<String, Double> snapshot() {
        Map<String, Double> values = new TreeMap<>();
        values.put("messaging.published", published.doubleValue());
        values.put("messaging.publish-failed", publishFailed.doubleValue());
        values.put("messaging.handled", handled.doubleValue());
        values.put("messaging.handler-failed", handlerFailed.doubleValue());
        values.put("messaging.retried", retried.doubleValue());
        values.put("messaging.dead-lettered", deadLettered.doubleValue());
        values.put("messaging.dropped", dropped.doubleValue());
        values.put("messaging.rejected", rejected.doubleValue());
        values.put("messaging.duplicates", duplicates.doubleValue());
        return values;
    }
}
