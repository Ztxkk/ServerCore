package dev.servercore.api.events;

import java.util.UUID;

/**
 * Where an event came from.
 *
 * @param source  ID of the server that published the event
 * @param remote  whether the event came from another server
 * @param eventId unique ID of this publication; the same on every server that receives it
 */
public record EventContext(String source, boolean remote, UUID eventId) {
}
