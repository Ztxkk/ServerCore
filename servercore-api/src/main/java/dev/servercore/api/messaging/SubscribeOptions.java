package dev.servercore.api.messaging;

import java.util.Objects;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Options of a subscription.
 *
 * @param group      durable channels only: servers that subscribe with the same group share the messages, so
 *                   that each message is handled by one of them. Without a group every server gets every
 *                   message.
 * @param retry      durable channels only: how often a failing handler is retried before the message moves to
 *                   the dead-letter stream. Later messages of the subscription wait meanwhile.
 * @param receiveOwn whether messages sent by this server are delivered too
 */
public record SubscribeOptions(Optional<String> group, RetryPolicy retry, boolean receiveOwn) {

    private static final Pattern GROUP = Pattern.compile("[a-z0-9][a-z0-9._-]{0,63}");

    /** Every server gets every message except its own. */
    public static final SubscribeOptions DEFAULT = new SubscribeOptions(Optional.empty(), RetryPolicy.DEFAULT, false);

    public SubscribeOptions {
        Objects.requireNonNull(retry, "retry");
        group.ifPresent(name -> {
            if (!GROUP.matcher(name).matches()) {
                throw new IllegalArgumentException("Invalid group name '" + name + "'");
            }
        });
    }

    /**
     * Shares messages between all servers that use the same group. Own messages are included, because the
     * sender may be the member that has to handle them.
     *
     * @param group the group name
     * @return the options
     */
    public static SubscribeOptions sharedGroup(String group) {
        return new SubscribeOptions(Optional.of(group), RetryPolicy.DEFAULT, true);
    }

    public SubscribeOptions withRetry(RetryPolicy newRetry) {
        return new SubscribeOptions(group, newRetry, receiveOwn);
    }

    public SubscribeOptions withReceiveOwn(boolean newReceiveOwn) {
        return new SubscribeOptions(group, retry, newReceiveOwn);
    }
}
