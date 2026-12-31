package dev.servercore.api;

/** Something that was registered and can be removed again. Closing it more than once has no effect. */
@FunctionalInterface
public interface Registration extends AutoCloseable {

    @Override
    void close();
}
