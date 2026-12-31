package dev.servercore.examples.announcer;

import dev.servercore.api.ApiVersion;
import dev.servercore.api.extensions.ExtensionContext;
import dev.servercore.api.extensions.ExtensionDescriptor;
import dev.servercore.api.extensions.ServerCoreExtension;
import dev.servercore.api.messaging.MessageChannel;
import dev.servercore.api.servers.ServerStatus;
import dev.servercore.api.servers.ServerStatusChangedEvent;
import java.util.List;

/**
 * Example extension for all platforms. It logs announcements of other servers and warns when a server crashes.
 * Everything it registers through the context ends with it.
 */
public final class AnnouncerExtension implements ServerCoreExtension {

    /** Other code can publish on this channel by name: {@code messaging().publish("network.announcement", ...)}. */
    public static final MessageChannel<Announcement> CHANNEL =
            MessageChannel.of("network.announcement", Announcement.class).durable();

    /**
     * An announcement. The constructor runs for received messages too, so invalid ones never reach the handler.
     *
     * @param author who wrote it
     * @param text   the text
     */
    public record Announcement(String author, String text) {

        public Announcement {
            if (author == null || text == null || text.isBlank() || text.length() > 500) {
                throw new IllegalArgumentException("An announcement needs an author and up to 500 characters");
            }
        }
    }

    @Override
    public ExtensionDescriptor descriptor() {
        return new ExtensionDescriptor("example-announcer", "1.0", new ApiVersion(0, 1), List.of());
    }

    @Override
    public void onEnable(ExtensionContext context) {
        System.Logger logger = context.logger();
        context.messaging().register(CHANNEL);
        context.messaging().subscribe(CHANNEL, message -> logger.log(System.Logger.Level.INFO, "[{0}] {1}: {2}",
                message.source(), message.payload().author(), message.payload().text()));
        context.events().subscribe(ServerStatusChangedEvent.class, (event, source) -> {
            if (event.server().status() == ServerStatus.UNAVAILABLE) {
                logger.log(System.Logger.Level.WARNING, "Server {0} does not respond", event.server().id());
            }
        });
    }
}
