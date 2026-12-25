package dev.softraced.forge.mixin;

import dev.softraced.core.SrEngine;
import dev.softraced.core.SrHookRouter;
import dev.softraced.core.SrLayout;

import java.util.HashSet;
import java.util.Set;

/** SoftracedMixinPlugin class-guarding and hook event routing checks. */
public final class ForgeHooksSelfTest {
    static int fails;
    static void check(boolean c, String w) {
        if (!c) { fails++; System.out.println("FAIL: " + w); }
        else System.out.println("ok:   " + w);
    }

    static java.util.function.Predicate<String> only(String... names) {
        Set<String> s = new HashSet<>(java.util.Arrays.asList(names));
        return s::contains;
    }

    static final String P = "dev.softraced.forge.mixin.";

    public static void main(String[] args) {
        guarding();
        routing();
        engineDrain();
        if (fails != 0) {
            System.out.println("FAILED: " + fails);
            System.exit(1);
        }
        System.out.println("ForgeHooksSelfTest passed");
    }

    static void guarding() {
        var vanilla = only("net.minecraft.client.renderer.LevelRenderer");
        check(SoftracedMixinPlugin.shouldApply(P + "LevelRendererHooksMixin", vanilla), "vanilla Forge: Minecraft LevelRenderer hook applies");
        check(SoftracedMixinPlugin.shouldApply(P + "ClientChunkCacheHooksMixin", vanilla), "vanilla Forge: ClientChunkCache hook applies");
        check(!SoftracedMixinPlugin.shouldApply(P + "OculusPipelineLifecycleMixin", vanilla), "vanilla Forge: Oculus pipeline hook skipped");
        check(!SoftracedMixinPlugin.shouldApply(P + "OculusShaderSourceProviderMixin", vanilla), "vanilla Forge: Oculus source-provider hook skipped");
        check(!SoftracedMixinPlugin.shouldApply(P + "OculusComputeDispatchMixin", vanilla), "vanilla Forge: Oculus compute hook skipped");
        check(!SoftracedMixinPlugin.shouldApply(P + "OculusReloadMixin", vanilla), "vanilla Forge: Oculus reload hook skipped");
        check(!SoftracedMixinPlugin.shouldApply(P + "EmbeddiumWorldRendererMixin", vanilla), "vanilla Forge: Embeddium terrain hook skipped");
        check(!SoftracedMixinPlugin.shouldApply(P + "EmbeddiumSectionRebuildMixin", vanilla), "vanilla Forge: Embeddium rebuild hook skipped");
        check(!SoftracedMixinPlugin.shouldApply(P + "EmbeddiumSectionRebuildAltMixin", vanilla), "vanilla Forge: relocated Embeddium hook skipped");

        var embeddiumOnly = only(SoftracedMixinPlugin.EMBEDDIUM_WORLD_RENDERER, SoftracedMixinPlugin.EMBEDDIUM_SECTION_MANAGER);
        check(SoftracedMixinPlugin.shouldApply(P + "EmbeddiumWorldRendererMixin", embeddiumOnly), "Embeddium-only: terrain hook applies");
        check(SoftracedMixinPlugin.shouldApply(P + "EmbeddiumSectionRebuildMixin", embeddiumOnly), "Embeddium/Rubidium: legacy rebuild hook applies");
        check(!SoftracedMixinPlugin.shouldApply(P + "EmbeddiumSectionRebuildAltMixin", embeddiumOnly), "legacy Embeddium present: relocated rebuild hook skipped");
        check(!SoftracedMixinPlugin.shouldApply(P + "OculusPipelineLifecycleMixin", embeddiumOnly), "Embeddium-only: Oculus pipeline hook skipped");

        var full = only(SoftracedMixinPlugin.EMBEDDIUM_WORLD_RENDERER, SoftracedMixinPlugin.EMBEDDIUM_SECTION_MANAGER,
                SoftracedMixinPlugin.OCULUS_COMPUTE, SoftracedMixinPlugin.OCULUS_PROGRAM_CREATOR, SoftracedMixinPlugin.OCULUS_SHADERPACK,
                SoftracedMixinPlugin.OCULUS_PIPELINE, SoftracedMixinPlugin.OCULUS_IRIS);
        for (String m : new String[]{"OculusComputeDispatchMixin", "OculusProgramNameMixin", "OculusShaderSourceProviderMixin",
                "OculusPipelineLifecycleMixin", "OculusReloadMixin", "EmbeddiumWorldRendererMixin", "EmbeddiumSectionRebuildMixin"}) {
            check(SoftracedMixinPlugin.shouldApply(P + m, full), "Oculus+Embeddium: " + m + " applies");
        }

        var relocated = only(SoftracedMixinPlugin.EMBEDDIUM_SECTION_MANAGER_ALT);
        check(SoftracedMixinPlugin.shouldApply(P + "EmbeddiumSectionRebuildAltMixin", relocated), "relocated Embeddium namespace: alt rebuild hook applies");

        // The live probe path must use the bytecode provider and treat failures as absence, never throw.
        SoftracedMixinPlugin.setProbeForTest(n -> { throw new IllegalStateException("boom"); });
        boolean threw = false, present = true;
        try { present = SoftracedMixinPlugin.present("anything"); } catch (Throwable t) { threw = true; }
        check(!threw && !present, "probe failure is treated as absent class without throwing");
        SoftracedMixinPlugin.setProbeForTest(null);

        boolean classForName = false;
        try {
            var in = ForgeHooksSelfTest.class.getResourceAsStream("SoftracedMixinPlugin.class");
            byte[] bytes = in.readAllBytes();
            classForName = new String(bytes, java.nio.charset.StandardCharsets.ISO_8859_1).contains("forName");
        } catch (Exception e) { classForName = true; }
        check(!classForName, "SoftracedMixinPlugin never references Class.forName");
    }

    static void routing() {
        SrHookRouter.resetForTest();
        SrHookRouter.sectionDirty(SrHookRouter.Source.MINECRAFT_SECTION, -3, 4, 7);
        Long k = SrHookRouter.pollSection();
        check(k != null && SrHookRouter.unpackX(k) == -3 && SrHookRouter.unpackY(k) == 4 && SrHookRouter.unpackZ(k) == 7,
                "negative section coordinates round-trip through the packed queue");
        SrHookRouter.blockDirty(SrHookRouter.Source.MINECRAFT_BLOCK, -1, -17, 31);
        k = SrHookRouter.pollSection();
        check(k != null && SrHookRouter.unpackX(k) == -1 && SrHookRouter.unpackY(k) == -2 && SrHookRouter.unpackZ(k) == 1,
                "block dirty routes to its containing section");
        SrHookRouter.chunkColumnDirty(SrHookRouter.Source.MINECRAFT_CHUNK_LOAD, 2, 3);
        check(SrHookRouter.queuedSections() == 32, "chunk load queues a full vertical section span");
        check(SrHookRouter.count(SrHookRouter.Source.MINECRAFT_CHUNK_LOAD) == 1, "chunk load counted once");
        while (SrHookRouter.pollSection() != null) {}
        SrHookRouter.worldChanged(SrHookRouter.Source.MINECRAFT_WORLD);
        check(SrHookRouter.consumeWorldReset() && !SrHookRouter.consumeWorldReset(), "world lifecycle flag is consumed once");
        SrHookRouter.pipelineLifecycle(SrHookRouter.Source.OCULUS_PIPELINE_CREATED);
        check(SrHookRouter.pipelineReloadPending() && SrHookRouter.consumePipelineReload() && !SrHookRouter.pipelineReloadPending(),
                "Oculus pipeline lifecycle flag is consumed once");
        SrHookRouter.levelRenderBegin(SrHookRouter.Source.OCULUS_LEVEL_BEGIN);
        check(SrHookRouter.count(SrHookRouter.Source.OCULUS_LEVEL_BEGIN) == 1 && SrHookRouter.queuedSections() == 0,
                "Oculus beginLevelRendering is counted without queueing rescans");
        for (int i = 0; i < SrHookRouter.MAX_QUEUED + 10; i++) SrHookRouter.sectionDirty(SrHookRouter.Source.EMBEDDIUM_REBUILD, i, 0, 0);
        check(SrHookRouter.queuedSections() <= SrHookRouter.MAX_QUEUED, "dirty queue is bounded");
        check(SrHookRouter.consumeOverflow(), "overflow sets the full-refresh fallback flag");
        SrHookRouter.resetForTest();
    }

    static void engineDrain() {
        SrHookRouter.resetForTest();
        SrEngine engine = new SrEngine();
        engine.grid.setOrigin(0, 0, 0);
        int before = engine.applyHookDirtySections();
        check(before == 0, "no notifications marks no columns");
        int sx = (SrLayout.WINDOW_X / 2) >> 4, sz = (SrLayout.WINDOW_Z / 2) >> 4;
        SrHookRouter.sectionDirty(SrHookRouter.Source.EMBEDDIUM_REBUILD, sx, 4, sz);
        int marked = engine.applyHookDirtySections();
        check(marked >= 4 && marked <= 16, "one dirty section marks its overlapped 8x8 columns plus halo (marked=" + marked + ")");
        SrHookRouter.sectionDirty(SrHookRouter.Source.MINECRAFT_SECTION, sx, 4, sz);
        check(engine.applyHookDirtySections() == 0, "duplicate notification of an already-dirty section marks nothing new");
        SrHookRouter.sectionDirty(SrHookRouter.Source.MINECRAFT_SECTION, 100000, 4, 100000);
        check(engine.applyHookDirtySections() == 0, "sections outside the voxel window are ignored");
        check(SrHookRouter.queuedSections() == 0, "drain empties the queue");
    }
}
