package dev.servercore.examples.coins;

import dev.servercore.api.events.NetworkEvent;
import dev.servercore.api.events.NetworkEventType;
import dev.servercore.api.messaging.Delivery;
import java.util.UUID;

/**
 * Tells all servers that a player got coins, so that the server of the player can show a message.
 *
 * @param receiver the player
 * @param sender   name of the sender
 * @param amount   number of coins
 */
public record CoinsReceivedEvent(UUID receiver, String sender, long amount) implements NetworkEvent {

    /** A lost message is harmless here, because the coins themselves are in the database. */
    public static final NetworkEventType<CoinsReceivedEvent> TYPE =
            new NetworkEventType<>("example-coins.received", 1, CoinsReceivedEvent.class, Delivery.TRANSIENT);
}
