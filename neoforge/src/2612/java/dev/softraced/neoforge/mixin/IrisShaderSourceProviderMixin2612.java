package dev.softraced.neoforge.mixin;

import com.google.common.collect.ImmutableList;
import dev.softraced.neoforge.IrisShaderSourceRewriter2612;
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

/** Wraps Iris 1.11.4's shader source provider inside ShaderPack's four-argument constructor. */
@Pseudo
@Mixin(targets = "net.irisshaders.iris.shaderpack.ShaderPack", remap = false)
abstract class IrisShaderSourceProviderMixin2612 {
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
            CallbackInfo ci) {
        Function<AbsolutePackPath, String> current = sourceProvider;
        if (current != null) {
            sourceProvider = IrisShaderSourceRewriter2612.wrap(current);
        }
    }
}
