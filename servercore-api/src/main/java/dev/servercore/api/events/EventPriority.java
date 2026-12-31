package dev.servercore.api.events;

/** Order in which listeners are called. Listeners with the same priority run in registration order. */
public enum EventPriority {
    EARLY, NORMAL, LATE
}
