package dev.servercore.events;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import dev.servercore.api.ErrorCode;
import dev.servercore.api.Registration;
import dev.servercore.api.ServerCoreException;
import dev.servercore.api.events.EventPriority;
import dev.servercore.api.events.NetworkEvent;
import dev.servercore.api.events.ServerCoreEvent;
import dev.servercore.common.Futures;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** Local behavior. The network part is tested against Redis in servercore-integration-tests. */
class EventBusTest {

    interface Base extends ServerCoreEvent {
    }

    record First(int number) implements Base {
    }

    record Second() implements Base {
    }

    record Unregistered() implements NetworkEvent {
    }

    private final EventBus bus = new EventBus("self", null);
    private final List<String> calls = new CopyOnWriteArrayList<>();

    @AfterEach
    void close() {
        bus.close();
    }

    private static void await(CompletableFuture<?> future) {
        Futures.await(future, Duration.ofSeconds(5));
    }

    @Test
    void callsListenersByPriorityAndType() {
        bus.subscribe(First.class, EventPriority.LATE, (event, context) -> calls.add("late"));
        bus.subscribe(Base.class, (event, context) -> calls.add("base " + context.source() + " " + context.remote()));
        bus.subscribe(First.class, EventPriority.EARLY, (event, context) -> calls.add("early"));
        Registration second = bus.subscribe(Second.class, (event, context) -> calls.add("second"));
        await(bus.publish(new First(1)));
        assertEquals(List.of("early", "base self false", "late"), calls);
        second.close();
        second.close();
        await(bus.publish(new Second()));
        assertEquals("base self false", calls.getLast());
    }

    @Test
    void oneFailingListenerDoesNotStopTheOthers() {
        bus.subscribe(First.class, EventPriority.EARLY, (event, context) -> {
            throw new java.io.IOException("expected in this test");
        });
        bus.subscribe(First.class, (event, context) -> calls.add("still called"));
        var failure = assertThrows(ServerCoreException.class, () -> await(bus.publish(new First(1))));
        assertEquals(ErrorCode.INTERNAL, failure.code());
        assertEquals(List.of("still called"), calls);
    }

    @Test
    void keepsTheOrderOfOneEventClass() {
        List<Integer> numbers = new CopyOnWriteArrayList<>();
        bus.subscribe(First.class, (event, context) -> numbers.add(event.number()));
        IntStream.range(0, 1000).mapToObj(i -> bus.publish(new First(i))).toList().forEach(EventBusTest::await);
        assertEquals(IntStream.range(0, 1000).boxed().toList(), numbers);
    }

    @Test
    void networkEventsMustBeRegistered() {
        assertEquals(ErrorCode.NOT_FOUND,
                assertThrows(ServerCoreException.class, () -> await(bus.broadcast(new Unregistered()))).code());
    }
}
