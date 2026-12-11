package com.manaforge.engine.internal;

import com.manaforge.engine.api.EngineCatalog;
import com.manaforge.engine.api.MatchEngine;
import com.manaforge.engine.api.MatchJournal;
import com.manaforge.engine.api.PrintingIndex;

import java.time.Duration;
import java.util.Optional;
import java.util.OptionalLong;

/**
 * Builds the ManaForge engine without Spring, the way the backend's context does: one ForgeRuntime for the process,
 * a DeckResolver over it, and a ForgeMatchEngine with the given journal and printing index.
 * Forge keeps its card database in statics, so a process loads it once, whatever the number of instances.
 */
public final class MobileEngines {

    private final ForgeRuntime runtime;
    private final DeckResolver catalog;
    private final ForgeMatchEngine engine;

    /**
     * @param forgeDir the folder that holds res/ (Forge's forge-gui folder), absolute
     * @param forgeRevision the pinned Forge commit reported in every MatchView
     */
    public MobileEngines(String forgeDir, String forgeRevision, MatchJournal journal, PrintingIndex printing) {
        ForgeProperties properties = new ForgeProperties(forgeDir, forgeRevision);
        this.runtime = new ForgeRuntime(properties);
        this.catalog = new DeckResolver(runtime);
        this.engine = new ForgeMatchEngine(journal, printing, runtime, catalog, properties);
    }

    /** Starts loading the card database on a background thread. Returns at once. */
    public void startLoading() {
        runtime.start();
    }

    public boolean ready() {
        return runtime.ready();
    }

    /** Waits until the card database loaded or failed. True when it finished either way within the timeout. */
    public boolean awaitLoaded(Duration timeout) {
        return runtime.awaitLoaded(timeout);
    }

    public Optional<String> failure() {
        return runtime.failure();
    }

    public OptionalLong loadMillis() {
        return runtime.loadMillis();
    }

    public MatchEngine engine() {
        return engine;
    }

    public EngineCatalog catalog() {
        return catalog;
    }
}
