package dev.softraced.neoforge.mixin;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Redirect;

import java.lang.reflect.Method;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Workaround for an upstream Iris 1.11.4+mc26.1.2 bug in {@code SodiumCoreTransformer.transform}:
 * Iris calls {@code root.rename("normalMatrix", "mat3(u_ModelViewMatrix)")}, which throws
 * {@code IllegalArgumentException: Invalid identifier name: mat3(u_ModelViewMatrix)} because
 * {@code Root.rename} only accepts valid GLSL identifiers. Redirects that specific call to
 * {@code root.replaceReferenceExpressions(parser, "normalMatrix", "mat3(u_ModelViewMatrix)")}.
 * Harmlessly no-ops if a future Iris release fixes the call upstream.
 */
@Pseudo
@Mixin(targets = "net.irisshaders.iris.pipeline.transform.transformer.SodiumCoreTransformer", remap = false)
abstract class IrisSodiumCoreTransformerMixin2612 {
    private static final Logger SOFTRACED_LOG = LoggerFactory.getLogger("Softraced/shader-compat");
    private static final AtomicBoolean LOGGED_FIX = new AtomicBoolean();
    private static volatile Method cachedRename;
    private static volatile Method cachedReplaceRef;

    @Redirect(
        method = "transform(Lio/github/douira/glsl_transformer/ast/transform/ASTParser;Lio/github/douira/glsl_transformer/ast/node/TranslationUnit;Lio/github/douira/glsl_transformer/ast/query/Root;Lnet/irisshaders/iris/pipeline/transform/parameter/SodiumParameters;)V",
        at = @At(
            value = "INVOKE",
            target = "Lio/github/douira/glsl_transformer/ast/query/Root;rename(Ljava/lang/String;Ljava/lang/String;)Z"
        ),
        remap = false,
        require = 0
    )
    private static boolean softraced$fixNormalMatrixRename(
            @Coerce Object root, String oldName, String newName,
            @Coerce Object parser, @Coerce Object tree, @Coerce Object originalRoot, @Coerce Object parameters) {
        try {
            if ("normalMatrix".equals(oldName) && newName != null && newName.indexOf('(') >= 0) {
                Method replace = cachedReplaceRef;
                if (replace == null) {
                    for (Method m : root.getClass().getMethods()) {
                        if ("replaceReferenceExpressions".equals(m.getName()) && m.getParameterCount() == 3 && m.getParameterTypes()[1] == String.class && m.getParameterTypes()[2] == String.class) {
                            replace = m;
                            cachedReplaceRef = m;
                            break;
                        }
                    }
                }
                if (replace != null) {
                    replace.invoke(root, parser, oldName, newName);
                    if (LOGGED_FIX.compareAndSet(false, true)) {
                        SOFTRACED_LOG.info("Applied Iris 1.11.4 SodiumCoreTransformer normalMatrix expression-replacement fix.");
                    }
                    return true;
                }
            }
            Method rename = cachedRename;
            if (rename == null) {
                rename = root.getClass().getMethod("rename", String.class, String.class);
                cachedRename = rename;
            }
            return Boolean.TRUE.equals(rename.invoke(root, oldName, newName));
        } catch (ReflectiveOperationException e) {
            throw new RuntimeException("Softraced failed to invoke Root transform helper", e);
        }
    }
}
