package dev.softraced.iris;

/** Plain-main regression checks for launcher/mobile OpenGL renderer detection. */
public final class GraphicsBackendSupportReference {
    private GraphicsBackendSupportReference() {}

    public static void main(String[] args) {
        check(true, GraphicsBackendSupport.supportsDesktopTimerQueries(
                "4.6.0 NVIDIA", "NVIDIA GeForce", "NVIDIA", "OpenGL", true, false), "desktop OpenGL");
        check(true, GraphicsBackendSupport.supportsDesktopTimerQueries(
                "4.5 Mesa", "llvmpipe", "Mesa", "OpenGL", false, true), "ARB timer-query desktop");
        check(false, GraphicsBackendSupport.supportsDesktopTimerQueries(
                "OpenGL ES 3.2", "Mali-G720", "ARM", "OpenGL", true, true), "native GLES");
        check(false, GraphicsBackendSupport.supportsDesktopTimerQueries(
                "4.6.0 MobileGL 26.11-alpha.2, Direct (GLES) Backend", "Espryt (MobileGL Core) (Mali-G720 MC7)", "MobileGL", "OpenGL", true, true),
                "MobileGL desktop-version GLES translation");
        check(false, GraphicsBackendSupport.supportsDesktopTimerQueries(
                "4.6.0 MobileGlues", "MobileGlues GLES renderer", "MobileGlues", "OpenGL", true, true),
                "MobileGlues renderer");
        check(false, GraphicsBackendSupport.supportsDesktopTimerQueries(
                "4.6.0 ANGLE", "ANGLE (OpenGL ES 3.2)", "Google", "OpenGL", true, true),
                "ANGLE GLES translation");
        check(false, GraphicsBackendSupport.supportsDesktopTimerQueries(
                "4.6.0 NVIDIA", "NVIDIA GeForce", "NVIDIA", "Vulkan", true, true), "Vulkan backend");
        check(false, GraphicsBackendSupport.supportsDesktopTimerQueries(
                null, "unknown", "unknown", "OpenGL", true, true), "missing GL version");
        check(false, GraphicsBackendSupport.supportsDesktopTimerQueries(
                "3.2 Mesa", "Mesa", "Mesa", "OpenGL", false, false), "missing timer-query API");
        System.out.println("Graphics backend compatibility reference checks passed.");
        runIris263SourceRewriterReferenceIfPresent();
    }

    /**
     * Runs the Iris 1.12.3 / Minecraft 26.3 source-rewriter regression test when that class exists.
     * The rewriter lives in the 26.3 source set only, so the 1.21.11 profile skips it.
     */
    private static void runIris263SourceRewriterReferenceIfPresent() {
        Class<?> reference;
        try {
            reference = Class.forName("dev.softraced.iris.IrisShaderSourceRewriter263Reference");
        } catch (ClassNotFoundException absent) {
            return;
        }
        try {
            reference.getMethod("main", String[].class).invoke(null, (Object) new String[0]);
        } catch (ReflectiveOperationException failure) {
            Throwable cause = failure.getCause() != null ? failure.getCause() : failure;
            if (cause instanceof RuntimeException runtime) throw runtime;
            if (cause instanceof Error error) throw error;
            throw new AssertionError("IrisShaderSourceRewriter263Reference failed", cause);
        }
    }

    private static void check(boolean expected, boolean actual, String name) {
        if (actual != expected) throw new AssertionError(name + ": expected " + expected + ", got " + actual);
    }
}
