package dev.softraced.mixin;

import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;
import org.spongepowered.asm.service.MixinService;

/**
 * Guards every optional-mod mixin so Softraced stays crash-free on vanilla Fabric, Sodium-only,
 * and Iris + Sodium setups across Minecraft 1.21.11, 26.3, and 26.4.1.
 *
 * Optional targets are probed through {@code MixinService.getService().getBytecodeProvider().getClassNode(...)},
 * which reads class bytes without defining or initializing the class. {@code Class.forName} is never used,
 * because it would trigger premature classloading before transformers of the target mod have run.
 */
public final class SoftracedFabricMixinPlugin implements IMixinConfigPlugin {
    public static final String IRIS_COMPOSITE = "net.irisshaders.iris.pipeline.CompositeRenderer";
    public static final String IRIS_PROGRAM_CREATOR = "net.irisshaders.iris.gl.shader.ProgramCreator";
    public static final String IRIS_COMPUTE = "net.irisshaders.iris.gl.program.ComputeProgram";
    public static final String IRIS_SHADERPACK = "net.irisshaders.iris.shaderpack.ShaderPack";
    public static final String IRIS_PIPELINE = "net.irisshaders.iris.pipeline.IrisRenderingPipeline";
    public static final String IRIS = "net.irisshaders.iris.Iris";
    public static final String IRIS_VULKAN_COMPUTE = "net.irisshaders.iris.vulkan.VulkanComputePipeline";
    public static final String SODIUM_WORLD_RENDERER = "net.caffeinemc.mods.sodium.client.render.SodiumWorldRenderer";
    public static final String SODIUM_SECTION_MANAGER = "net.caffeinemc.mods.sodium.client.render.chunk.RenderSectionManager";

    private static final ConcurrentHashMap<String, Boolean> PRESENCE = new ConcurrentHashMap<>();
    private static volatile Predicate<String> probe = SoftracedFabricMixinPlugin::bytecodePresent;

    @Override public void onLoad(String mixinPackage) {}
    @Override public String getRefMapperConfig() { return null; }

    @Override
    public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
        return shouldApply(mixinClassName, SoftracedFabricMixinPlugin::present);
    }

    /** Pure decision logic, testable with a fake class-presence probe. */
    public static boolean shouldApply(String mixinClassName, Predicate<String> present) {
        String simple = mixinClassName.substring(mixinClassName.lastIndexOf('.') + 1);
        switch (simple) {
            case "GpuDispatchMixin":
            case "GpuDispatchMixin263": return present.test(IRIS_COMPOSITE);
            case "IrisProgramNameMixin": return present.test(IRIS_PROGRAM_CREATOR);
            case "IrisComputeProgramDestroyMixin":
            case "IrisProgramNameMixin263": return present.test(IRIS_COMPUTE);
            case "IrisShaderSourceProviderMixin263": return present.test(IRIS_SHADERPACK);
            case "IrisVulkanComputeDispatchMixin263": return present.test(IRIS_VULKAN_COMPUTE);
            case "IrisPipelineLifecycleMixin": return present.test(IRIS_PIPELINE);
            case "IrisReloadMixin": return present.test(IRIS);
            case "SodiumWorldRendererMixin": return present.test(SODIUM_WORLD_RENDERER);
            case "SodiumSectionRebuildMixin": return present.test(SODIUM_SECTION_MANAGER);
            default:
                // Minecraft mixins (LevelRenderer / LevelExtractor, ClientChunkCache) and non-mod adapters always apply.
                return true;
        }
    }

    public static boolean present(String className) {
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
    public static void setProbeForTest(Predicate<String> p) {
        probe = p == null ? SoftracedFabricMixinPlugin::bytecodePresent : p;
        PRESENCE.clear();
    }

    @Override public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) {}
    @Override public List<String> getMixins() { return null; }
    @Override public void preApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {}
    @Override public void postApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {}
}
