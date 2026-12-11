package com.manaforge.engine.internal;

/**
 * Threads for the engine on Android, which has neither virtual threads nor Thread.ofPlatform. A match thread parks
 * while a person thinks, so each match keeps one platform thread for its life; a phone runs one or two matches.
 */
final class EngineThreads {

    /** Forge's AI recurses deeply in some searches; the default Android stack (1 MB) is not always enough. */
    private static final long STACK_BYTES = 16L * 1024 * 1024;

    private EngineThreads() {}

    static Thread start(String name, Runnable task) {
        Thread thread = new Thread(null, task, name, STACK_BYTES);
        thread.start();
        return thread;
    }

    static Thread daemon(String name, Runnable task) {
        Thread thread = new Thread(null, task, name, STACK_BYTES);
        thread.setDaemon(true);
        thread.start();
        return thread;
    }
}
