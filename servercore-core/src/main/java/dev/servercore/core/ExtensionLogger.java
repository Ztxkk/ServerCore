package dev.servercore.core;

import java.text.MessageFormat;
import java.util.ResourceBundle;
import org.slf4j.LoggerFactory;

/** Sends the JDK logger of the public API to SLF4J, which all platforms use. */
final class ExtensionLogger implements System.Logger {

    private final org.slf4j.Logger target;

    ExtensionLogger(String name) {
        this.target = LoggerFactory.getLogger(name);
    }

    private static org.slf4j.event.Level convert(Level level) {
        return switch (level) {
            case ALL, TRACE -> org.slf4j.event.Level.TRACE;
            case DEBUG -> org.slf4j.event.Level.DEBUG;
            case INFO -> org.slf4j.event.Level.INFO;
            case WARNING -> org.slf4j.event.Level.WARN;
            case ERROR, OFF -> org.slf4j.event.Level.ERROR;
        };
    }

    @Override
    public String getName() {
        return target.getName();
    }

    @Override
    public boolean isLoggable(Level level) {
        return level != Level.OFF && target.isEnabledForLevel(convert(level));
    }

    @Override
    public void log(Level level, ResourceBundle bundle, String message, Throwable thrown) {
        if (isLoggable(level)) {
            target.atLevel(convert(level)).setCause(thrown).log(message);
        }
    }

    @Override
    public void log(Level level, ResourceBundle bundle, String format, Object... parameters) {
        if (isLoggable(level)) {
            target.atLevel(convert(level)).log(parameters == null || parameters.length == 0 ? format
                    : MessageFormat.format(format, parameters));
        }
    }
}
