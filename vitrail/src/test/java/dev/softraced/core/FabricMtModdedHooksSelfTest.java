package dev.softraced.core;

import dev.softraced.mixin.SoftracedFabricMixinPlugin;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/** Multi-threading v2, modded dimensions, modded emissive blocks, and guarded Fabric hook checks. */
public final class FabricMtModdedHooksSelfTest {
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
        router();
        guarding();
        if (fails != 0) {
            System.out.println("FAILED: " + fails);
            System.exit(1);
        }
        System.out.println("FabricMtModdedHooksSelfTest passed");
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
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (System.nanoTime() < deadline) {
                Packed p = handoff.take();
                if (p == null) {
                    if (!producer.isAlive() && !handoff.hasPending()) break;
                    Thread.onSpinWait();
                    continue;
                }
                if (p.seq < last.get()) { error.compareAndSet(null, "stale publication " + p.seq + " after " + last.get()); break; }
                for (int b : p.buffers) if (b == 0) { error.compareAndSet(null, "merge dropped a buffer"); break; }
                last.set(p.seq);
                taken.incrementAndGet();
            }
        }, "handoff-consumer");
        producer.start();
        consumer.start();
        start.countDown();
        producer.join(15000);
        consumer.join(15000);
        check(error.get() == null, "concurrent staging handoff never returns stale or incomplete data" + (error.get() == null ? "" : ": " + error.get()));
        check(last.get() == publications, "latest publication is eventually visible to the render thread (last=" + last.get() + ")");
        check(taken.get() > 0, "render-thread takes succeed while the producer is publishing");
        SrStagingHandoff<String> simple = new SrStagingHandoff<>();
        simple.publish("a");
        check(simple.hasPending() && "a".equals(simple.peek()), "published value is pending until taken");
        check("a".equals(simple.take()) && simple.take() == null, "take returns the value once");
        simple.publish("b");
        simple.clear();
        check(!simple.hasPending(), "clear drops the pending value");
    }

    static void cameraPriority() {
        int cols = 16, wcols = 4;
        boolean[] swept = new boolean[cols];
        int first = SrSectionPriority.nearestUnswept(swept, null, cols, wcols, 0, 0, 4, 4);
        check(first == 0, "nearest column to a camera inside column 0 is column 0 (got " + first + ")");
        swept[first] = true;
        int second = SrSectionPriority.nearestUnswept(swept, null, cols, wcols, 0, 0, 4, 4);
        check(second != first && second >= 0, "already swept column is skipped");
        for (int i = 0; i < cols; i++) swept[i] = true;
        check(SrSectionPriority.allSwept(swept, cols), "allSwept detects a finished sweep");
        check(SrSectionPriority.nearestUnswept(swept, null, cols, wcols, 0, 0, 4, 4) == -1, "finished sweep returns -1");
        boolean[] eligible = new boolean[cols];
        eligible[15] = true;
        check(SrSectionPriority.nearestUnswept(null, eligible, cols, wcols, 0, 0, 0, 0) == 15, "eligibility mask restricts the choice");
        long near = SrSectionPriority.distanceSquared(0, 0, 4, 4);
        long far = SrSectionPriority.distanceSquared(24, 24, 4, 4);
        check(near < far, "distance grows with camera separation");
    }

    static void dimensions() {
        SrDimensionProfile profile = new SrDimensionProfile();
        boolean changed = profile.update("mod:deep", -16, 240, false, true, 0.1f);
        check(changed, "first dimension key is a change");
        check(profile.minY() == -16 && profile.maxYExclusive() == 240, "modded dimension keeps live minY/maxY");
        check(!profile.hasSkyLight() && profile.hasCeiling(), "dimension without skylight and with a ceiling keeps those flags");
        check(Math.abs(profile.skyContribution() - 0.1f) < 1e-6f, "ceiling dimension falls back to ambient light");
        check(profile.clampY(-100) == -16 && profile.clampY(1000) == 239, "Y clamps into the modded build range");
        check(!profile.update("mod:deep", -16, 240, false, true, 0.1f), "same dimension key is not a change");
        profile.update("mod:sky", 0, 256, true, false, 0f);
        check(profile.hasSkyLight() && !profile.hasCeiling() && profile.skyContribution() == 1f, "open-sky modded dimension keeps full sky contribution");
        profile.clear();
        check(profile.key().isEmpty(), "clear forgets the dimension key");

        WorldView world = new WorldView() {
            public int minY() { return -16; }
            public int maxYExclusive() { return 240; }
            public String dimensionKey() { return "mod:deep"; }
            public boolean hasSkyLight() { return false; }
            public boolean hasCeiling() { return true; }
            public float ambientLight() { return 0.1f; }
            public Object stateAt(int x, int y, int z) { return null; }
            public BlockData describe(Object state) { return BlockData.airBlock(); }
        };
        SrEngine engine = new SrEngine();
        engine.dimension.update(world.dimensionKey(), world.minY(), world.maxYExclusive(), world.hasSkyLight(), world.hasCeiling(), world.ambientLight());
        check(engine.dimension.minY() == -16 && engine.dimension.maxYExclusive() == 240 && !engine.dimension.hasSkyLight(),
                "engine dimension profile follows the live modded world");
    }

    static void emissive() {
        check(SrEmissiveColor.emission(12, 0) == 12, "positional modded light emission wins over a zero state emission");
        check(SrEmissiveColor.emission(null, 7) == 7, "state light emission is the fallback outside live world access");
        check(SrEmissiveColor.isEmitter(SrEmissiveColor.emission(null, 1)), "any positive emission, including weak modded emitters, is discovered");
        check(!SrEmissiveColor.isEmitter(0), "non-emitting blocks are not treated as lights");
        check(SrEmissiveColor.emission(null, 99) == 15 && SrEmissiveColor.emission(null, -3) == 0, "emission is clamped to 0..15");
        int sprite = 0x3366CC;
        int resolved = SrEmissiveColor.resolveRgb(sprite, -1, 0xFFFFFF);
        check(resolved == sprite, "sprite/texture average is preferred for emitter colour");
        int tinted = SrEmissiveColor.resolveRgb(0xFFFFFF, 0xFF0000, 0x00FF00);
        check(tinted == 0xFF0000, "block colour tint multiplies the texture average");
        int map = SrEmissiveColor.resolveRgb(-1, -1, 0x336699);
        check(map == 0x336699, "map colour is the fallback when no texture or tint is available");
        check(SrEmissiveColor.resolveRgb(-1, -1, -1) == -1, "unknown colour stays unknown");
    }

    static void workers() {
        check(SrTaskPool.automaticWorkerCount(2) == 1, "2-core/mobile automatic worker count stays 1");
        check(SrTaskPool.automaticWorkerCount(4) == 1, "4-core automatic worker count reserves headroom for chunk builders");
        check(SrTaskPool.automaticWorkerCount(5) == 2 && SrTaskPool.automaticWorkerCount(6) == 2, "5-6 core automatic worker count is 2");
        check(SrTaskPool.automaticWorkerCount(7) == 3 && SrTaskPool.automaticWorkerCount(8) == 3, "7-8 core automatic worker count is 3");
        check(SrTaskPool.automaticWorkerCount(16) == 4, "large CPUs cap automatic workers at 4");
    }

    static void poolReuse() throws Exception {
        try (SrTaskPool pool = new SrTaskPool(2)) {
            List<Callable<Integer>> tasks = new ArrayList<>();
            for (int i = 0; i < 8; i++) { final int v = i; tasks.add(() -> v * 2); }
            List<Integer> first = pool.invokeAll(tasks);
            List<Integer> second = pool.invokeAll(tasks);
            check(first.size() == 8 && first.get(7) == 14, "first batch returns ordered results");
            check(second.size() == 8 && second.get(3) == 6, "reused per-thread scratch does not leak results between batches");
            check(first != second, "returned result list is independent of the reused scratch list");
            first.set(0, -1);
            check(second.get(0) == 0, "mutating a returned list does not affect later batches");
        }
    }

    static void router() {
        SrHookRouter.resetForTest();
        SrHookRouter.sectionDirty(SrHookRouter.Source.MINECRAFT_SECTION, -3, 4, 7);
        Long k = SrHookRouter.pollSection();
        check(k != null && SrHookRouter.unpackX(k) == -3 && SrHookRouter.unpackY(k) == 4 && SrHookRouter.unpackZ(k) == 7,
                "section coordinates round-trip through the packed hook queue, including negatives");
        SrHookRouter.blockDirty(SrHookRouter.Source.MINECRAFT_BLOCK, -1, -17, 31);
        k = SrHookRouter.pollSection();
        check(k != null && SrHookRouter.unpackX(k) == -1 && SrHookRouter.unpackY(k) == -2 && SrHookRouter.unpackZ(k) == 1,
                "block dirty converts to its section with floor division");
        SrHookRouter.chunkColumnDirty(SrHookRouter.Source.MINECRAFT_CHUNK_LOAD, 2, 3);
        check(SrHookRouter.queuedSections() == 32, "chunk load queues a full vertical section span");
        check(SrHookRouter.count(SrHookRouter.Source.MINECRAFT_CHUNK_LOAD) == 1, "chunk load counted once");
        while (SrHookRouter.pollSection() != null) {}
        SrHookRouter.worldChanged(SrHookRouter.Source.MINECRAFT_WORLD);
        check(SrHookRouter.consumeWorldReset() && !SrHookRouter.consumeWorldReset(), "world lifecycle flag is consumed once");
        SrHookRouter.pipelineLifecycle(SrHookRouter.Source.IRIS_PIPELINE_CREATED);
        check(SrHookRouter.pipelineReloadPending() && SrHookRouter.consumePipelineReload() && !SrHookRouter.pipelineReloadPending(),
                "Iris pipeline reload flag is consumed once");
        SrHookRouter.levelRenderBegin(SrHookRouter.Source.IRIS_LEVEL_BEGIN);
        check(SrHookRouter.count(SrHookRouter.Source.IRIS_LEVEL_BEGIN) == 1 && SrHookRouter.queuedSections() == 0,
                "Iris level begin is counted without queueing sections");
        for (int i = 0; i < SrHookRouter.MAX_QUEUED + 10; i++) SrHookRouter.sectionDirty(SrHookRouter.Source.SODIUM_REBUILD, i, 0, 0);
        check(SrHookRouter.queuedSections() <= SrHookRouter.MAX_QUEUED, "dirty queue is bounded");
        check(SrHookRouter.consumeOverflow(), "overflow sets the full-refresh fallback flag");
        SrHookRouter.resetForTest();
    }

    static java.util.function.Predicate<String> only(String... names) {
        Set<String> s = new HashSet<>(java.util.Arrays.asList(names));
        return s::contains;
    }

    static final String P = "dev.softraced.mixin.";

    static void guarding() {
        var vanilla = only("net.minecraft.client.renderer.LevelRenderer");
        check(SoftracedFabricMixinPlugin.shouldApply(P + "LevelRendererHooksMixin", vanilla), "vanilla Fabric: Minecraft LevelRenderer hook applies");
        check(SoftracedFabricMixinPlugin.shouldApply(P + "LevelExtractorHooksMixin", vanilla), "vanilla Fabric: Minecraft LevelExtractor hook applies");
        check(SoftracedFabricMixinPlugin.shouldApply(P + "ClientChunkCacheHooksMixin", vanilla), "vanilla Fabric: ClientChunkCache hook applies");
        check(!SoftracedFabricMixinPlugin.shouldApply(P + "IrisPipelineLifecycleMixin", vanilla), "vanilla Fabric: Iris pipeline hook skipped");
        check(!SoftracedFabricMixinPlugin.shouldApply(P + "IrisReloadMixin", vanilla), "vanilla Fabric: Iris reload hook skipped");
        check(!SoftracedFabricMixinPlugin.shouldApply(P + "IrisShaderSourceProviderMixin263", vanilla), "vanilla Fabric: Iris source-provider hook skipped");
        check(!SoftracedFabricMixinPlugin.shouldApply(P + "GpuDispatchMixin", vanilla), "vanilla Fabric: Iris composite hook skipped");
        check(!SoftracedFabricMixinPlugin.shouldApply(P + "SodiumWorldRendererMixin", vanilla), "vanilla Fabric: Sodium terrain hook skipped");
        check(!SoftracedFabricMixinPlugin.shouldApply(P + "SodiumSectionRebuildMixin", vanilla), "vanilla Fabric: Sodium rebuild hook skipped");

        var sodiumOnly = only(SoftracedFabricMixinPlugin.SODIUM_WORLD_RENDERER, SoftracedFabricMixinPlugin.SODIUM_SECTION_MANAGER);
        check(SoftracedFabricMixinPlugin.shouldApply(P + "SodiumWorldRendererMixin", sodiumOnly), "Sodium-only: terrain hook applies");
        check(SoftracedFabricMixinPlugin.shouldApply(P + "SodiumSectionRebuildMixin", sodiumOnly), "Sodium-only: rebuild hook applies");
        check(!SoftracedFabricMixinPlugin.shouldApply(P + "IrisPipelineLifecycleMixin", sodiumOnly), "Sodium-only: Iris pipeline hook skipped");

        var full = only(SoftracedFabricMixinPlugin.SODIUM_WORLD_RENDERER, SoftracedFabricMixinPlugin.SODIUM_SECTION_MANAGER,
                SoftracedFabricMixinPlugin.IRIS_COMPOSITE, SoftracedFabricMixinPlugin.IRIS_PROGRAM_CREATOR, SoftracedFabricMixinPlugin.IRIS_COMPUTE,
                SoftracedFabricMixinPlugin.IRIS_SHADERPACK, SoftracedFabricMixinPlugin.IRIS_PIPELINE, SoftracedFabricMixinPlugin.IRIS,
                SoftracedFabricMixinPlugin.IRIS_VULKAN_COMPUTE);
        for (String m : new String[]{"GpuDispatchMixin", "GpuDispatchMixin263", "IrisProgramNameMixin", "IrisComputeProgramDestroyMixin",
                "IrisProgramNameMixin263", "IrisShaderSourceProviderMixin263", "IrisVulkanComputeDispatchMixin263",
                "IrisPipelineLifecycleMixin", "IrisReloadMixin", "SodiumWorldRendererMixin", "SodiumSectionRebuildMixin"}) {
            check(SoftracedFabricMixinPlugin.shouldApply(P + m, full), "Iris+Sodium: " + m + " applies");
        }

        SoftracedFabricMixinPlugin.setProbeForTest(n -> { throw new IllegalStateException("boom"); });
        boolean threw = false, present = true;
        try { present = SoftracedFabricMixinPlugin.present("anything"); } catch (Throwable t) { threw = true; }
        check(!threw && !present, "probe failure is treated as absent class without throwing");
        SoftracedFabricMixinPlugin.setProbeForTest(null);

        boolean classForName = false;
        try {
            var in = SoftracedFabricMixinPlugin.class.getResourceAsStream("SoftracedFabricMixinPlugin.class");
            byte[] bytes = in.readAllBytes();
            classForName = new String(bytes, java.nio.charset.StandardCharsets.ISO_8859_1).contains("forName");
        } catch (Exception e) { classForName = true; }
        check(!classForName, "SoftracedFabricMixinPlugin never references Class.forName");
    }
}
