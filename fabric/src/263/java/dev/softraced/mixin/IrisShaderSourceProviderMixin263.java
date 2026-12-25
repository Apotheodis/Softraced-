package dev.softraced.mixin;

import com.google.common.collect.ImmutableList;
import dev.softraced.iris.IrisShaderSourceRewriter263;
import net.irisshaders.iris.helpers.StringPair;
import net.irisshaders.iris.shaderpack.include.AbsolutePackPath;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.nio.file.Path;
import java.util.Map;
import java.util.function.Function;

/**
 * Wraps Iris 1.12.3's (Minecraft 26.3) shader source provider inside {@code ShaderPack}'s four-argument constructor.
 *
 * <p>Verified against the Iris 1.12.3+mc26.3 bytecode: {@code sourceProvider} is assigned once
 * ({@code putfield}) and then read to build the base {@code ProgramSet} later in the same constructor, and again by
 * {@code lambda$getProgramSet$0} for per-dimension overrides. Injecting at constructor {@code RETURN} (as the Forge
 * Oculus mixin does) would therefore run after the base program sources were already read through the unwrapped
 * provider. This mixin instead wraps the field immediately after it is stored, so every program source Iris reads
 * passes through {@link IrisShaderSourceRewriter263}. The three-argument constructor delegates to this one.
 *
 * <p>{@link Pseudo} keeps startup safe if the Iris class is absent; {@code require = 0} keeps a signature change
 * from aborting the game.
 */
@Pseudo
@Mixin(targets = "net.irisshaders.iris.shaderpack.ShaderPack", remap = false)
abstract class IrisShaderSourceProviderMixin263 {
    @Shadow(remap = false)
    @Final
    @Mutable
    private Function<AbsolutePackPath, String> sourceProvider;

    @Inject(
            method = "<init>(Ljava/nio/file/Path;Ljava/util/Map;Lcom/google/common/collect/ImmutableList;Z)V",
            at = @At(
                    value = "FIELD",
                    target = "Lnet/irisshaders/iris/shaderpack/ShaderPack;sourceProvider:Ljava/util/function/Function;",
                    opcode = org.objectweb.asm.Opcodes.PUTFIELD,
                    shift = At.Shift.AFTER
            ),
            remap = false,
            require = 0
    )
    private void softraced$wrapIrisShaderSourceProvider(
            Path root,
            Map<String, String> changedConfigs,
            ImmutableList<StringPair> environmentDefines,
            boolean isZip,
            CallbackInfo ci
    ) {
        Function<AbsolutePackPath, String> current = sourceProvider;
        dev.softraced.config.SoftracedConfig.ensureLoaded();
        if (current != null && dev.softraced.config.SoftracedConfig.active().allowSourceProviderInjection) {
            sourceProvider = IrisShaderSourceRewriter263.wrap(current);
        }
    }
}
