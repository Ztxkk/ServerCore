package dev.servercore.api.messaging;

import dev.servercore.api.Registration;
import java.util.concurrent.CompletableFuture;

/** An active subscription. Close it to stop receiving messages. */
public interface Subscription extends Registration {

    /**
     * Completes once Redis has confirmed the subscription. Transient messages that were sent earlier are not
     * received.
     *
     * @return the confirmation
     */
    CompletableFuture<Void> ready();
}
