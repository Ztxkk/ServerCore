package dev.servercore.core;

import dev.servercore.api.ApiVersion;
import dev.servercore.api.ErrorCode;
import dev.servercore.api.Registration;
import dev.servercore.api.ServerCoreApi;
import dev.servercore.api.ServerCoreException;
import dev.servercore.api.extensions.ExtensionDescriptor;
import dev.servercore.api.extensions.Extensions;
import dev.servercore.api.extensions.ServerCoreExtension;
import dev.servercore.api.storage.StorageProvider;
import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.ServiceConfigurationError;
import java.util.ServiceLoader;
import java.util.concurrent.locks.ReentrantLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Loads, enables and disables extensions. */
final class ExtensionManager implements Extensions, AutoCloseable {

    private static final Logger LOGGER = LoggerFactory.getLogger(ExtensionManager.class);

    private record Active(ServerCoreExtension extension, ExtensionDescriptor descriptor, ExtensionScope scope) {
    }

    /** Not a monitor: until Java 24 a virtual thread that waits inside of one blocks its carrier thread. */
    private final ReentrantLock lock = new ReentrantLock();
    private final ServerCoreApi api;
    private final Path directory;
    private final List<ServerCoreExtension> loaded = new ArrayList<>();
    /** In the order of activation. Guarded by the lock. */
    private final Map<String, Active> active = new LinkedHashMap<>();
    private URLClassLoader classLoader;

    ExtensionManager(ServerCoreApi api, Path dataDirectory) {
        this.api = api;
        this.directory = dataDirectory.resolve("extensions");
    }

    /**
     * Loads the jars of the extensions folder. All of them share one class loader, so that an extension can use
     * classes of its dependencies.
     *
     * @return the storage providers that the extensions add
     */
    List<StorageProvider> loadJars() {
        lock.lock();
        try {
            List<URL> jars = new ArrayList<>();
            try {
                Files.createDirectories(directory);
                try (DirectoryStream<Path> files = Files.newDirectoryStream(directory, "*.jar")) {
                    for (Path file : files) {
                        jars.add(file.toUri().toURL());
                    }
                }
            } catch (IOException e) {
                throw new ServerCoreException(ErrorCode.INVALID, "Cannot read the extensions folder", e);
            }
            if (jars.isEmpty()) {
                return List.of();
            }
            classLoader = new URLClassLoader("servercore-extensions", jars.toArray(URL[]::new), getClass().getClassLoader());
            List<StorageProvider> providers = new ArrayList<>();
            Iterator<ServerCoreExtension> found = ServiceLoader.load(ServerCoreExtension.class, classLoader).iterator();
            while (true) {
                try {
                    if (!found.hasNext()) {
                        return providers;
                    }
                    ServerCoreExtension extension = found.next();
                    providers.addAll(extension.onLoad());
                    loaded.add(extension);
                } catch (ServiceConfigurationError | RuntimeException | LinkageError e) {
                    LOGGER.error("Cannot load an extension", e);
                }
            }
        } finally {
            lock.unlock();
        }
    }

    /** Enables the loaded extensions in the order of their dependencies. A broken one does not stop the others. */
    void enableLoaded() {
        lock.lock();
        try {
            List<ServerCoreExtension> waiting = new ArrayList<>(loaded);
            boolean progress = true;
            while (progress && !waiting.isEmpty()) {
                progress = false;
                for (ServerCoreExtension extension : List.copyOf(waiting)) {
                    if (active.keySet().containsAll(extension.descriptor().dependencies())) {
                        waiting.remove(extension);
                        try {
                            register(extension);
                            progress = true;
                        } catch (ServerCoreException e) {
                            LOGGER.error("Extension '{}' was not enabled", extension.descriptor().id(), e);
                        }
                    }
                }
            }
            waiting.forEach(extension -> LOGGER.error("Extension '{}' was not enabled: it needs {}, which are missing, "
                    + "broken or depend on each other", extension.descriptor().id(), extension.descriptor().dependencies()));
        } finally {
            lock.unlock();
        }
    }

    @Override
    public Registration register(ServerCoreExtension extension) {
        lock.lock();
        try {
            ExtensionDescriptor descriptor = extension.descriptor();
            if (active.containsKey(descriptor.id())) {
                throw new ServerCoreException(ErrorCode.CONFLICT, "Extension '" + descriptor.id() + "' is already enabled");
            }
            if (!ApiVersion.CURRENT.supports(descriptor.apiVersion())) {
                throw new ServerCoreException(ErrorCode.INVALID, "Extension '" + descriptor.id() + "' needs API version "
                        + descriptor.apiVersion() + ", this is " + ApiVersion.CURRENT);
            }
            List<String> missing = descriptor.dependencies().stream().filter(id -> !active.containsKey(id)).toList();
            if (!missing.isEmpty()) {
                throw new ServerCoreException(ErrorCode.NOT_FOUND, "Extension '" + descriptor.id() + "' needs " + missing);
            }
            ExtensionScope scope = new ExtensionScope(api, descriptor.id(), directory.resolve(descriptor.id()));
            try {
                Files.createDirectories(scope.dataDirectory());
                extension.onEnable(scope);
            } catch (Exception | LinkageError e) {
                scope.close();
                throw new ServerCoreException(ErrorCode.INTERNAL, "Extension '" + descriptor.id() + "' failed to start", e);
            }
            Active entry = new Active(extension, descriptor, scope);
            active.put(descriptor.id(), entry);
            LOGGER.info("Enabled extension {} {}", descriptor.id(), descriptor.version());
            return () -> disable(entry);
        } finally {
            lock.unlock();
        }
    }

    private void disable(Active entry) {
        lock.lock();
        try {
            if (active.get(entry.descriptor.id()) != entry) {
                return;
            }
            List.copyOf(active.values()).stream()
                    .filter(other -> other.descriptor.dependencies().contains(entry.descriptor.id()))
                    .forEach(this::disable);
            active.remove(entry.descriptor.id());
            try {
                entry.extension.onDisable();
            } catch (Exception | LinkageError e) {
                LOGGER.error("Extension '{}' failed to stop", entry.descriptor.id(), e);
            }
            entry.scope.close();
            LOGGER.info("Disabled extension {}", entry.descriptor.id());
        } finally {
            lock.unlock();
        }
    }

    @Override
    public List<ExtensionDescriptor> enabled() {
        lock.lock();
        try {
            return active.values().stream().map(Active::descriptor).toList();
        } finally {
            lock.unlock();
        }
    }

    @Override
    public void close() {
        lock.lock();
        try {
            List.copyOf(active.values()).reversed().forEach(this::disable);
            if (classLoader != null) {
                try {
                    classLoader.close();
                } catch (IOException e) {
                    LOGGER.warn("Cannot close the extension class loader", e);
                }
            }
        } finally {
            lock.unlock();
        }
    }
}
