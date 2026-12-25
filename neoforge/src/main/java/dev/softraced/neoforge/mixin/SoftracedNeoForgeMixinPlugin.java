package dev.softraced.neoforge.mixin;

import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;
import org.spongepowered.asm.service.MixinService;

/**
 * Guards every optional-mod mixin so Softraced stays crash-free on vanilla NeoForge, Sodium-only,
 * and Iris + Sodium setups on both NeoForge 1.21.1 and NeoForge 26.1.2.
 *
 * Optional targets are probed through {@code MixinService.getService().getBytecodeProvider().getClassNode(...)},
 * which reads class bytes without defining or initializing the class. {@code Class.forName} is never used,
 * because it would trigger premature classloading before transformers of the target mod have run.
 */
public final class SoftracedNeoForgeMixinPlugin implements IMixinConfigPlugin {
    public static final String IRIS_COMPUTE = "net.irisshaders.iris.gl.program.ComputeProgram";
    public static final String IRIS_PROGRAM_CREATOR = "net.irisshaders.iris.gl.shader.ProgramCreator";
    public static final String IRIS_SHADERPACK = "net.irisshaders.iris.shaderpack.ShaderPack";
    public static final String IRIS_PIPELINE = "net.irisshaders.iris.pipeline.IrisRenderingPipeline";
    public static final String IRIS_IRIS = "net.irisshaders.iris.Iris";
    public static final String IRIS_SODIUM_TRANSFORMER = "net.irisshaders.iris.pipeline.transform.transformer.SodiumCoreTransformer";
    public static final String SODIUM_WORLD_RENDERER = "net.caffeinemc.mods.sodium.client.render.SodiumWorldRenderer";
    public static final String SODIUM_SECTION_MANAGER = "net.caffeinemc.mods.sodium.client.render.chunk.RenderSectionManager";

    private static final ConcurrentHashMap<String, Boolean> PRESENCE = new ConcurrentHashMap<>();
    private static volatile Predicate<String> probe = SoftracedNeoForgeMixinPlugin::bytecodePresent;
    private static final System.Logger LOG = System.getLogger("Softraced/mixin");
    private static volatile boolean logged;

    @Override public void onLoad(String mixinPackage) {
        if (!logged) {
            logged = true;
            LOG.log(System.Logger.Level.INFO, "Softraced guarded mixin plugin active (Iris present={0}, Sodium present={1})",
                    present(IRIS_PIPELINE), present(SODIUM_SECTION_MANAGER));
        }
    }
    @Override public String getRefMapperConfig() { return null; }

    @Override
    public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
        return shouldApply(mixinClassName, SoftracedNeoForgeMixinPlugin::present);
    }

    /** Pure decision logic, testable with a fake class-presence probe. */
    public static boolean shouldApply(String mixinClassName, Predicate<String> present) {
        String simple = mixinClassName.substring(mixinClassName.lastIndexOf('.') + 1);
        switch (simple) {
            case "IrisComputeDispatchMixin": return present.test(IRIS_COMPUTE);
            case "IrisProgramNameMixin": return present.test(IRIS_PROGRAM_CREATOR);
            case "IrisShaderSourceProviderMixin2612": return present.test(IRIS_SHADERPACK);
            case "IrisSodiumCoreTransformerMixin2612": return present.test(IRIS_SODIUM_TRANSFORMER);
            case "IrisPipelineLifecycleMixin": return present.test(IRIS_PIPELINE);
            case "IrisReloadMixin": return present.test(IRIS_IRIS);
            case "SodiumWorldRendererMixin": return present.test(SODIUM_WORLD_RENDERER);
            case "SodiumSectionRebuildMixin": return present.test(SODIUM_SECTION_MANAGER);
            default:
                // Minecraft mixins (LevelRenderer, ClientChunkCache) always apply.
                return true;
        }
    }

    public static boolean present(String className) {
        return PRESENCE.computeIfAbsent(className, n -> probe.test(n));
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
        probe = p == null ? SoftracedNeoForgeMixinPlugin::bytecodePresent : p;
        PRESENCE.clear();
    }

    @Override public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) {}
    @Override public List<String> getMixins() { return null; }
    @Override public void preApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {}
    @Override public void postApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {}
}
