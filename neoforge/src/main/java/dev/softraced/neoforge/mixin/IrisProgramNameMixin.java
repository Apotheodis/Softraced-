package dev.softraced.neoforge.mixin;

import dev.softraced.neoforge.NeoForgeGpuPassProfiler;
import net.irisshaders.iris.gl.shader.GlShader;
import net.irisshaders.iris.gl.shader.ProgramCreator;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Captures Iris' logical name for compute programs. */
@Mixin(value = ProgramCreator.class, remap = false)
abstract class IrisProgramNameMixin {
    @Inject(
        method = "create(Ljava/lang/String;[Lnet/irisshaders/iris/gl/shader/GlShader;)I",
        at = @At("RETURN"),
        remap = false
    )
    private static void softraced$registerComputeProgram(
            String name, GlShader[] shaders, CallbackInfoReturnable<Integer> cir) {
        if (shaders == null) return;
        for (GlShader shader : shaders) {
            if (shader == null) continue;
            String shaderName = shader.getName();
            if (shaderName != null && (shaderName.endsWith(".csh") || shaderName.endsWith(".comp"))) {
                NeoForgeGpuPassProfiler.registerProgram(name, cir.getReturnValueI());
                return;
            }
        }
    }
}
