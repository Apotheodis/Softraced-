package dev.softraced.core;

import dev.softraced.core.BlockData;
import dev.softraced.core.SrDimensionProfile;
import dev.softraced.core.SrEmissiveColor;
import dev.softraced.core.SrEngine;
import dev.softraced.core.SrHookRouter;
import dev.softraced.core.SrSectionPriority;
import dev.softraced.core.SrStagingHandoff;
import dev.softraced.core.SrTaskPool;
import dev.softraced.core.WorldView;
import dev.softraced.neoforge.mixin.SoftracedNeoForgeMixinPlugin;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/** Multi-threading v2, modded dimension, modded emissive-block, and guarded mixin hook checks (NeoForge 1.21.1 + 26.1.2). */
public final class NeoForgeMtModdedHooksSelfTest {
    static int fails;
    static void check(boolean c, String w) {
        if (!c) { fails++; System.out.println("FAIL: " + w); }
        else System.out.println("ok:   " + w);
    }

    public static void main(String[] args) throws Exception {
        handoffConcurrency();
        cameraPriority();
        dimensions();
        emissive();
        workers();
        poolReuse();
        hooks();
        mixinGuards();
        if (fails != 0) {
            System.out.println("FAILED: " + fails);
            System.exit(1);
        }
        System.out.println("NeoForgeMtModdedHooksSelfTest passed");
    }

    static final class Packed {
        final int seq;
        final int[] buffers = new int[7];
        Packed(int seq) { this.seq = seq; java.util.Arrays.fill(buffers, seq); }
    }

    static void handoffConcurrency() throws Exception {
        SrStagingHandoff<Packed> handoff = new SrStagingHandoff<>();
        int publications = 4000;
        AtomicInteger taken = new AtomicInteger();
        AtomicInteger last = new AtomicInteger(-1);
        AtomicReference<String> error = new AtomicReference<>();
        CountDownLatch start = new CountDownLatch(1);
        Thread producer = new Thread(() -> {
            try { start.await(); } catch (InterruptedException e) { return; }
            for (int i = 1; i <= publications; i++) {
                final int seq = i;
                handoff.publish(new Packed(seq), (old, incoming) -> {
                    for (int b = 0; b < incoming.buffers.length; b++)
                        if (incoming.buffers[b] == 0) incoming.buffers[b] = old.buffers[b];
                    return incoming.seq >= old.seq ? incoming : old;
                });
            }
        }, "handoff-producer");
        Thread consumer = new Thread(() -> {
            try { start.await(); } catch (InterruptedException e) { return; }
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (System.nanoTime() < deadline) {
                Packed p = handoff.take();
                if (p == null) { Thread.onSpinWait(); continue; }
                if (p.seq < last.get()) error.compareAndSet(null, "stale publication " + p.seq + " after " + last.get());
                last.set(Math.max(last.get(), p.seq));
                taken.incrementAndGet();
                if (p.seq == publications) return;
            }
        }, "handoff-consumer");
        producer.start();
        consumer.start();
        start.countDown();
        producer.join(5000);
        consumer.join(5000);
        Packed tail = handoff.take();
        if (tail != null) last.set(Math.max(last.get(), tail.seq));
        check(error.get() == null, "lock-free staging handoff never delivers an older publication after a newer one" + (error.get() == null ? "" : ": " + error.get()));
        check(last.get() == publications, "lock-free staging handoff delivers the newest packed set under concurrency (last=" + last.get() + ", takes=" + taken.get() + ")");
        check(!handoff.hasPending(), "staging handoff is empty after the render thread takes the published set");

        // Render thread takes while the producer is idle and the "engine lock" is held elsewhere: take never blocks.
        Object engineLock = new Object();
        CountDownLatch held = new CountDownLatch(1), release = new CountDownLatch(1);
        Thread holder = new Thread(() -> { synchronized (engineLock) { held.countDown(); try { release.await(); } catch (InterruptedException ignored) {} } });
        holder.start();
        held.await(5, TimeUnit.SECONDS);
        handoff.publish(new Packed(7));
        long t0 = System.nanoTime();
        Packed got = handoff.take();
        long ms = (System.nanoTime() - t0) / 1_000_000L;
        release.countDown();
        holder.join(5000);
        check(got != null && got.seq == 7 && ms < 500, "render-thread take succeeds while another thread holds an unrelated lock (" + ms + " ms)");
    }

    static void cameraPriority() {
        int cols = 16, wcols = 4;
        boolean[] swept = new boolean[cols];
        int originX = 0, originZ = 0;
        int cameraX = 4, cameraZ = 4; // centre of column 0
        int first = SrSectionPriority.nearestUnswept(swept, null, cols, wcols, originX, originZ, cameraX, cameraZ);
        check(first == 0, "camera-distance priority extracts the column under the camera first (got " + first + ")");
        swept[first] = true;
        int second = SrSectionPriority.nearestUnswept(swept, null, cols, wcols, originX, originZ, cameraX, cameraZ);
        int sx = originX + (second % wcols) * 8;
        int sz = originZ + (second / wcols) * 8;
        long dist = SrSectionPriority.distanceSquared(sx, sz, cameraX, cameraZ);
        check(second != first && dist <= 8L * 8L + 8L * 8L, "next dirty column is a camera neighbour, not a far round-robin column (col " + second + ", dist2 " + dist + ")");
        int budget = 3;
        int extracted = 1;
        while (extracted < budget) {
            int next = SrSectionPriority.nearestUnswept(swept, null, cols, wcols, originX, originZ, cameraX, cameraZ);
            if (next < 0) break;
            swept[next] = true;
            extracted++;
        }
        int remaining = 0;
        for (boolean s : swept) if (!s) remaining++;
        check(extracted == budget && remaining == cols - budget, "per-frame budget stops extraction after " + budget + " columns and leaves the rest for later frames");
        boolean[] eligible = new boolean[cols];
        eligible[15] = true;
        check(SrSectionPriority.nearestUnswept(null, eligible, cols, wcols, originX, originZ, cameraX, cameraZ) == 15,
                "hook-dirty eligibility mask restricts priority selection to flagged columns");
    }

    static void dimensions() {
        SrDimensionProfile profile = new SrDimensionProfile();
        boolean first = profile.update("twilightforest:twilight_forest", -32, 288, true, false, 0f);
        check(first && profile.minY() == -32 && profile.maxYExclusive() == 288, "custom dimension minY/maxY are taken from the live level (-32..288)");
        check(profile.clampY(-100) == -32 && profile.clampY(400) == 287 && profile.clampY(10) == 10, "Y coordinates clamp to the custom dimension build range");
        boolean same = profile.update("twilightforest:twilight_forest", -32, 288, true, false, 0f);
        check(!same, "staying in the same modded dimension does not report a dimension change");
        boolean changed = profile.update("aether:the_aether", 0, 256, true, false, 0f);
        check(changed && profile.key().equals("aether:the_aether"), "switching into another modded dimension is detected by its registry key");
        profile.update("undergarden:undergarden", -64, 256, false, true, 0.1f);
        check(!profile.hasSkyLight() && profile.hasCeiling(), "dimension without skylight and with a ceiling keeps those flags");
        check(Math.abs(profile.skyContribution() - 0.1f) < 1e-6f, "ceiling/no-skylight dimensions fall back to ambient light instead of open sky");
        profile.update("ad_astra:moon", -64, 320, true, false, 0f);
        check(profile.hasSkyLight() && !profile.hasCeiling() && profile.skyContribution() == 1f, "open-sky modded dimension keeps full sky contribution");
        SrEngine engine = new SrEngine();
        WorldView world = new WorldView() {
            public int minY() { return -16; }
            public int maxYExclusive() { return 240; }
            public Object stateAt(int x, int y, int z) { return null; }
            public BlockData describe(Object state) { return BlockData.airBlock(); }
            public String dimensionKey() { return "mod:deep"; }
            public boolean hasSkyLight() { return false; }
            public boolean hasCeiling() { return true; }
            public float ambientLight() { return 0.2f; }
        };
        engine.dimension.update(world.dimensionKey(), world.minY(), world.maxYExclusive(), world.hasSkyLight(), world.hasCeiling(), world.ambientLight());
        check(engine.dimension.minY() == -16 && engine.dimension.maxYExclusive() == 240 && !engine.dimension.hasSkyLight(),
                "engine dimension profile stores modded height bounds and sky-light state");
    }

    static void emissive() {
        check(SrEmissiveColor.emission(12, 0) == 12, "positional modded light emission wins over a zero state emission");
        check(SrEmissiveColor.emission(null, 7) == 7, "state light emission is the fallback outside live world access");
        check(SrEmissiveColor.isEmitter(SrEmissiveColor.emission(null, 1)), "any positive emission, including weak modded emitters, is discovered");
        check(!SrEmissiveColor.isEmitter(0), "non-emitting blocks are not treated as lights");
        int sprite = 0x20A0FF;
        int resolved = SrEmissiveColor.resolveRgb(sprite, -1, 0xFFFFFF);
        check(resolved == sprite, "emissive colour prefers the runtime sprite/texture average");
        int tinted = SrEmissiveColor.resolveRgb(0xFFFFFF, 0xFF0000, 0x00FF00);
        check(tinted == 0xFF0000, "BlockColors tint multiplies the sprite average for coloured modded lamps");
        int map = SrEmissiveColor.resolveRgb(-1, -1, 0x336699);
        check(map == 0x336699, "map colour is the fallback when no sprite or texture average exists");
        BlockData modded = new BlockData("mod:glow_machine", null, 11, false, true, false, 0x112233, null, new int[]{0x2040FF, 0x2040FF, 0x2040FF, 0x2040FF, 0x2040FF, 0x2040FF});
        float[] colour = SrEngine.emitterColour(modded);
        check(colour[2] > colour[0] && colour[2] > colour[1], "modded emitter colour follows its blue texture instead of a vanilla block list");
        check(SrEngine.shouldCreateAutomaticEmitter(modded.emission()), "modded light-emitting block creates an automatic emitter");
    }

    static void workers() {
        check(SrTaskPool.automaticWorkerCount(2) == 1, "2-core/mobile automatic worker count stays 1");
        check(SrTaskPool.automaticWorkerCount(4) == 1, "4-core automatic worker count reserves headroom for chunk builders");
        check(SrTaskPool.automaticWorkerCount(6) == 2, "6-core automatic worker count is 2");
        check(SrTaskPool.automaticWorkerCount(8) == 3, "8-core automatic worker count is 3");
        check(SrTaskPool.automaticWorkerCount(16) == 4, "large CPUs cap automatic workers at 4");
        check(SrTaskPool.automaticWorkerCount() >= 1 && SrTaskPool.automaticWorkerCount() <= 4, "shared pool automatic size is within 1..4");
    }

    static void poolReuse() throws Exception {
        try (SrTaskPool pool = new SrTaskPool(2)) {
            List<Callable<Integer>> tasks = new ArrayList<>();
            for (int i = 0; i < 6; i++) { final int v = i; tasks.add(() -> v * 2); }
            List<Integer> a = pool.invokeAll(tasks);
            List<Integer> b = pool.invokeAll(tasks);
            check(a.equals(List.of(0, 2, 4, 6, 8, 10)) && b.equals(a), "reusable CPU batch path preserves submission order across consecutive batches");
            AtomicReference<List<Integer>> other = new AtomicReference<>();
            Thread t = new Thread(() -> other.set(pool.invokeAll(tasks)));
            t.start();
            List<Integer> c = pool.invokeAll(tasks);
            t.join(5000);
            check(c.equals(a) && a.equals(other.get()), "per-thread scratch lists stay independent across concurrent callers");
        }
    }

    static void hooks() {
        SrHookRouter.resetForTest();
        SrHookRouter.sectionDirty(SrHookRouter.Source.MINECRAFT_SECTION, -3, 2, 5);
        SrHookRouter.blockDirty(SrHookRouter.Source.MINECRAFT_BLOCK, 17, -20, -33);
        SrHookRouter.sectionDirty(SrHookRouter.Source.SODIUM_REBUILD, 1, 1, 1);
        Long a = SrHookRouter.pollSection();
        check(a != null && SrHookRouter.unpackX(a) == -3 && SrHookRouter.unpackY(a) == 2 && SrHookRouter.unpackZ(a) == 5,
                "dirty-section queue round-trips negative section coordinates");
        Long b = SrHookRouter.pollSection();
        check(b != null && SrHookRouter.unpackX(b) == 1 && SrHookRouter.unpackY(b) == -2 && SrHookRouter.unpackZ(b) == -3,
                "block dirty notification converts to its section (17,-20,-33 -> 1,-2,-3)");
        Long c = SrHookRouter.pollSection();
        check(c != null && SrHookRouter.unpackX(c) == 1 && SrHookRouter.pollSection() == null, "Sodium rebuild notification is queued and drained in order");
        check(SrHookRouter.count(SrHookRouter.Source.SODIUM_REBUILD) == 1, "hook source counters record Sodium rebuild notifications");

        SrEngine engine = new SrEngine();
        SrHookRouter.sectionDirty(SrHookRouter.Source.MINECRAFT_SECTION, 0, 0, 0);
        int marked = engine.applyHookDirtySections();
        check(marked > 0, "engine maps queued dirty sections onto 8x8 columns (" + marked + " marked)");
        check(engine.applyHookDirtySections() == 0, "drained hook queue marks nothing on the next drain");

        SrHookRouter.worldChanged(SrHookRouter.Source.MINECRAFT_WORLD);
        check(SrHookRouter.consumeWorldReset() && !SrHookRouter.consumeWorldReset(), "world lifecycle hook flag is consumed exactly once");
        SrHookRouter.pipelineLifecycle(SrHookRouter.Source.IRIS_PIPELINE_CREATED);
        check(SrHookRouter.consumePipelineReload() && !SrHookRouter.pipelineReloadPending(), "Iris pipeline lifecycle hook flag is consumed exactly once");

        SrHookRouter.resetForTest();
        for (int i = 0; i < 9000; i++) SrHookRouter.sectionDirty(SrHookRouter.Source.SODIUM_REBUILD, i, 0, 0);
        check(SrHookRouter.queuedSections() <= 8192, "hook queue stays bounded under a rebuild burst (" + SrHookRouter.queuedSections() + ")");
        check(engine.applyHookDirtySections() == 0 && engine.hookOverflowFallbacks() == 1,
                "queue overflow drops the backlog and falls back to the periodic sweep");
        SrHookRouter.resetForTest();
    }

    static void mixinGuards() {
        String p = "dev.softraced.neoforge.mixin.";
        Set<String> none = Set.of();
        Set<String> sodiumOnly = Set.of(SoftracedNeoForgeMixinPlugin.SODIUM_WORLD_RENDERER, SoftracedNeoForgeMixinPlugin.SODIUM_SECTION_MANAGER);
        Set<String> irisSodium = Set.of(SoftracedNeoForgeMixinPlugin.SODIUM_WORLD_RENDERER, SoftracedNeoForgeMixinPlugin.SODIUM_SECTION_MANAGER,
                SoftracedNeoForgeMixinPlugin.IRIS_COMPUTE, SoftracedNeoForgeMixinPlugin.IRIS_PROGRAM_CREATOR, SoftracedNeoForgeMixinPlugin.IRIS_SHADERPACK,
                SoftracedNeoForgeMixinPlugin.IRIS_PIPELINE, SoftracedNeoForgeMixinPlugin.IRIS_IRIS, SoftracedNeoForgeMixinPlugin.IRIS_SODIUM_TRANSFORMER);
        String[] irisMixins = {"IrisComputeDispatchMixin", "IrisProgramNameMixin", "IrisShaderSourceProviderMixin2612", "IrisSodiumCoreTransformerMixin2612", "IrisPipelineLifecycleMixin", "IrisReloadMixin"};
        String[] sodiumMixins = {"SodiumWorldRendererMixin", "SodiumSectionRebuildMixin"};
        boolean vanillaOk = true, sodiumOk = true, fullOk = true;
        for (String m : irisMixins) {
            vanillaOk &= !SoftracedNeoForgeMixinPlugin.shouldApply(p + m, none::contains);
            sodiumOk &= !SoftracedNeoForgeMixinPlugin.shouldApply(p + m, sodiumOnly::contains);
            fullOk &= SoftracedNeoForgeMixinPlugin.shouldApply(p + m, irisSodium::contains);
        }
        for (String m : sodiumMixins) {
            vanillaOk &= !SoftracedNeoForgeMixinPlugin.shouldApply(p + m, none::contains);
            sodiumOk &= SoftracedNeoForgeMixinPlugin.shouldApply(p + m, sodiumOnly::contains);
            fullOk &= SoftracedNeoForgeMixinPlugin.shouldApply(p + m, irisSodium::contains);
        }
        check(vanillaOk, "vanilla NeoForge (no Iris, no Sodium): every optional Iris/Sodium mixin is skipped");
        check(sodiumOk, "Sodium-only: Sodium hooks apply and Iris hooks are skipped");
        check(fullOk, "Iris + Sodium: all Iris and Sodium hooks apply");
        check(SoftracedNeoForgeMixinPlugin.shouldApply(p + "LevelRendererHooksMixin", none::contains)
                        && SoftracedNeoForgeMixinPlugin.shouldApply(p + "ClientChunkCacheHooksMixin", none::contains),
                "Minecraft section-dirty and chunk lifecycle mixins always apply");
        SoftracedNeoForgeMixinPlugin.setProbeForTest(irisSodium::contains);
        check(SoftracedNeoForgeMixinPlugin.present(SoftracedNeoForgeMixinPlugin.IRIS_PIPELINE), "plugin presence cache uses the bytecode probe");
        SoftracedNeoForgeMixinPlugin.setProbeForTest(null);
    }
}
