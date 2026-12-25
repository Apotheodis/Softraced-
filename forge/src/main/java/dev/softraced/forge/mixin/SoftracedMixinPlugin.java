package dev.softraced.forge.mixin;

import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;
import org.spongepowered.asm.service.MixinService;

/**
 * Guards every optional-mod mixin so Softraced stays crash-free on vanilla Forge, Embeddium-only,
 * Rubidium, and Oculus + Embeddium setups.
 *
 * Optional targets are probed through {@code MixinService.getService().getBytecodeProvider().getClassNode(...)},
 * which reads class bytes without defining or initializing the class. {@code Class.forName} is never used,
 * because it would trigger premature classloading before transformers of the target mod have run.
 */
public final class SoftracedMixinPlugin implements IMixinConfigPlugin {
    static final String OCULUS_COMPUTE = "net.irisshaders.iris.gl.program.ComputeProgram";
    static final String OCULUS_PROGRAM_CREATOR = "net.irisshaders.iris.gl.shader.ProgramCreator";
    static final String OCULUS_SHADERPACK = "net.irisshaders.iris.shaderpack.ShaderPack";
    static final String OCULUS_PIPELINE = "net.irisshaders.iris.pipeline.IrisRenderingPipeline";
    static final String OCULUS_IRIS = "net.irisshaders.iris.Iris";
    /** Embeddium 0.3.x and Rubidium keep Sodium's legacy renderer package on Forge 1.20.1. */
    static final String EMBEDDIUM_WORLD_RENDERER = "me.jellysquid.mods.sodium.client.render.SodiumWorldRenderer";
    static final String EMBEDDIUM_SECTION_MANAGER = "me.jellysquid.mods.sodium.client.render.chunk.RenderSectionManager";
    /** Newer Embeddium builds relocated to the embeddium namespace. */
    static final String EMBEDDIUM_SECTION_MANAGER_ALT = "org.embeddedt.embeddium.impl.render.chunk.RenderSectionManager";

    private static final ConcurrentHashMap<String, Boolean> PRESENCE = new ConcurrentHashMap<>();
    private static volatile Predicate<String> probe = SoftracedMixinPlugin::bytecodePresent;

    @Override public void onLoad(String mixinPackage) {}
    @Override public String getRefMapperConfig() { return null; }

    @Override
    public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
        return shouldApply(mixinClassName, SoftracedMixinPlugin::present);
    }

    /** Pure decision logic, testable with a fake class-presence probe. */
    static boolean shouldApply(String mixinClassName, Predicate<String> present) {
        String simple = mixinClassName.substring(mixinClassName.lastIndexOf('.') + 1);
        switch (simple) {
            case "OculusComputeDispatchMixin": return present.test(OCULUS_COMPUTE);
            case "OculusProgramNameMixin": return present.test(OCULUS_PROGRAM_CREATOR);
            case "OculusShaderSourceProviderMixin": return present.test(OCULUS_SHADERPACK);
            case "OculusPipelineLifecycleMixin": return present.test(OCULUS_PIPELINE);
            case "OculusReloadMixin": return present.test(OCULUS_IRIS);
            case "EmbeddiumWorldRendererMixin": return present.test(EMBEDDIUM_WORLD_RENDERER);
            case "EmbeddiumSectionRebuildMixin": return present.test(EMBEDDIUM_SECTION_MANAGER);
            case "EmbeddiumSectionRebuildAltMixin":
                return !present.test(EMBEDDIUM_SECTION_MANAGER) && present.test(EMBEDDIUM_SECTION_MANAGER_ALT);
            default:
                // Minecraft mixins (LevelRenderer, ClientChunkCache) always apply.
                return true;
        }
    }

    static boolean present(String className) {
        Boolean cached = PRESENCE.get(className);
        if (cached != null) return cached;
        boolean found;
        try {
            found = probe.test(className);
        } catch (Throwable missing) {
            found = false;
        }
        PRESENCE.put(className, found);
        return found;
    }

    private static boolean bytecodePresent(String className) {
        try {
            ClassNode node = MixinService.getService().getBytecodeProvider().getClassNode(className);
            return node != null;
        } catch (Throwable missing) {
            return false;
        }
    }

    /** Test hook. */
    static void setProbeForTest(Predicate<String> p) {
        probe = p == null ? SoftracedMixinPlugin::bytecodePresent : p;
        PRESENCE.clear();
    }

    @Override public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) {}
    @Override public List<String> getMixins() { return null; }
    @Override public void preApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {}
    @Override public void postApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {}
}
