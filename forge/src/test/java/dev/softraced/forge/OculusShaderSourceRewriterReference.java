package dev.softraced.forge;

import java.util.function.Function;

/** Plain-main regression test for the Oculus shader source-provider rewriter. */
public final class OculusShaderSourceRewriterReference {
    private OculusShaderSourceRewriterReference() {}

    public static void main(String[] args) {
        preservesLayoutQualifiersCommentsAndStrings();
        rewritesWholeIdentifiersOnly();
        keepsDisabledProgramsNull();
        System.out.println("OculusShaderSourceRewriterReference: PASS");
    }

    private static void preservesLayoutQualifiersCommentsAndStrings() {
        String source = """
                int packed = 0; // packed stays in a line comment
                layout(std430, packed) buffer A { int value; };
                layout ( packed ) uniform B { int value; };
                /* packed stays in a block comment */
                const char *notGlsl = "packed";
                """;
        OculusShaderSourceRewriter.RewriteResult result =
                OculusShaderSourceRewriter.rewriteReservedPackedIdentifier(source);
        require(result.replacements() == 1, "expected only the variable identifier to change");
        require(result.source().contains("int srPacked = 0;"), "variable declaration was not renamed");
        require(result.source().contains("layout(std430, packed)"), "std430 layout qualifier changed");
        require(result.source().contains("layout ( packed )"), "spaced layout qualifier changed");
        require(result.source().contains("// packed stays in a line comment"), "line comment changed");
        require(result.source().contains("/* packed stays in a block comment */"), "block comment changed");
        require(result.source().contains("\"packed\""), "quoted text changed");
    }

    private static void rewritesWholeIdentifiersOnly() {
        String source = "int packed = 0; int unpacked = packed; int packedValue = 2;\n";
        OculusShaderSourceRewriter.RewriteResult result =
                OculusShaderSourceRewriter.rewriteReservedPackedIdentifier(source);
        require(result.replacements() == 2, "whole-token matching failed");
        require(result.source().contains("int srPacked = 0;"), "declaration not renamed");
        require(result.source().contains("int unpacked = srPacked;"), "use site not renamed");
        require(result.source().contains("int packedValue = 2;"), "larger identifier was changed");
    }

    private static void keepsDisabledProgramsNull() {
        Function<String, String> wrapped = OculusShaderSourceRewriter.wrap(key -> null);
        require(wrapped.apply("disabled.csh") == null, "disabled source should remain null");
    }

    private static void require(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }
}
