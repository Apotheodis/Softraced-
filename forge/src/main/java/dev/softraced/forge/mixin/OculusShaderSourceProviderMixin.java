package dev.softraced.forge.mixin;

import com.google.common.collect.ImmutableList;
import dev.softraced.forge.OculusShaderSourceRewriter;
import net.irisshaders.iris.helpers.StringPair;
import net.irisshaders.iris.shaderpack.include.AbsolutePackPath;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.nio.file.Path;
import java.util.Map;
import java.util.function.Function;

/** Wraps Oculus 1.6.x's source provider at the end of ShaderPack's three-argument constructor, after its field has been initialized. */
@Mixin(targets = "net.irisshaders.iris.shaderpack.ShaderPack", remap = false)
abstract class OculusShaderSourceProviderMixin {
    @Shadow(remap = false)
    @Final
    @Mutable
    private Function<AbsolutePackPath, String> sourceProvider;

    @Inject(
            method = "<init>(Ljava/nio/file/Path;Ljava/util/Map;Lcom/google/common/collect/ImmutableList;)V",
            at = @At("RETURN"),
            remap = false,
            require = 0
    )
    private void softraced$wrapOculusShaderSourceProvider(
            Path root,
            Map<String, String> changedConfigs,
            ImmutableList<StringPair> environmentDefines,
            CallbackInfo ci
    ) {
        if (sourceProvider != null) {
            sourceProvider = OculusShaderSourceRewriter.wrap(sourceProvider);
        }
    }
}
