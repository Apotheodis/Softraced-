package dev.softraced.core;

import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Optional Sodium/Embeddium render-thread handoff. The installed callback only drains
 * already-prepared GPU uploads; it never accesses live Minecraft world state or does CPU work.
 */
public final class SodiumRenderHook {
    private static final AtomicReference<Runnable> CALLBACK = new AtomicReference<>();
    private static final AtomicBoolean REPORTED = new AtomicBoolean();
    private static final Logger LOG = LoggerFactory.getLogger("Softraced/sodium");
    private SodiumRenderHook() {}
    public static void install(Runnable callback) { CALLBACK.set(callback); }
    public static void onTerrainLayer() {
        if (REPORTED.compareAndSet(false, true)) LOG.info("Softraced Sodium/Embeddium terrain hook active");
        Runnable callback = CALLBACK.get();
        if (callback == null) return;
        try { callback.run(); }
        catch (Throwable failure) {
            LOG.warn("Sodium/Embeddium render synchronization failed", failure);
        }
    }
}
