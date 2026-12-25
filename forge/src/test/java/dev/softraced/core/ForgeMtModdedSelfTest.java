package dev.softraced.core;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/** Multi-threading v2, modded dimension, and modded emissive-block checks. */
public final class ForgeMtModdedSelfTest {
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
        if (fails != 0) {
            System.out.println("FAILED: " + fails);
            System.exit(1);
        }
        System.out.println("ForgeMtModdedSelfTest passed");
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
    }

    static void dimensions() {
        SrDimensionProfile profile = new SrDimensionProfile();
        boolean first = profile.update("twilightforest:twilight_forest", -32, 288, true, false, 0f);
        check(first && profile.minY() == -32 && profile.maxYExclusive() == 288, "custom dimension minY/maxY are taken from the live level (-32..288)");
        check(profile.clampY(-100) == -32 && profile.clampY(400) == 287 && profile.clampY(10) == 10, "Y coordinates clamp to the custom dimension build range");
        boolean same = profile.update("twilightforest:twilight_forest", -32, 288, true, false, 0f);
        check(!same, "staying in the same modded dimension does not report a dimension change");
        boolean changed = profile.update("aether:the_aether", 0, 256, true, false, 0f);
        check(changed && profile.key().equals("aether:the_aether"), "switching into another modded dimension is detected by its ResourceLocation key");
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
    }

    static void poolReuse() {
        try (SrTaskPool pool = new SrTaskPool(2)) {
            List<Callable<Integer>> tasks = new ArrayList<>();
            for (int i = 0; i < 6; i++) { final int v = i; tasks.add(() -> v * 2); }
            List<Integer> a = pool.invokeAll(tasks);
            List<Integer> b = pool.invokeAll(tasks);
            check(a.equals(List.of(0, 2, 4, 6, 8, 10)) && b.equals(a), "reusable CPU batch path preserves submission order across consecutive batches");
        }
    }
}
