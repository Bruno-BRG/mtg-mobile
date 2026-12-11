package com.manaforge.engine.internal;

import java.text.MessageFormat;

/**
 * Stands in for System.Logger, which Android does not have. Writes to standard error, which Android sends to logcat.
 * Messages use MessageFormat placeholders like System.Logger; a trailing Throwable is printed with its stack.
 */
final class EngineLog {

    static final String INFO = "INFO";
    static final String ERROR = "ERROR";

    private final String name;

    EngineLog(String name) {
        this.name = name.substring(name.lastIndexOf('.') + 1);
    }

    void log(String level, String message, Object... args) {
        Throwable failure = args.length > 0 && args[args.length - 1] instanceof Throwable t ? t : null;
        String text = args.length == 0 || (args.length == 1 && failure != null) ? message : MessageFormat.format(message, args);
        System.err.println(level + " " + name + ": " + text);
        if (failure != null) {
            failure.printStackTrace();
        }
    }
}
