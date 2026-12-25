package dev.softraced.iris;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

/**
 * Plain-main regression test for the Iris 1.12.3 / Minecraft 26.3 shader source-provider rewriter.
 * Run directly, or through {@code ./gradlew selfTest} on the 26.3 profile (invoked from GraphicsBackendSupportReference).
 *
 * <p>The rewriter lives in the Fabric 26.3 source set only. The shared test sources are also compiled by the
 * 1.21.11 profile, so this test reaches the rewriter reflectively and reports a skip when the class is absent.
 */
public final class IrisShaderSourceRewriter263Reference {
    private static final String REWRITER = "dev.softraced.iris.IrisShaderSourceRewriter263";
    private static Method rewriteMethod;
    private static Method wrapMethod;

    private IrisShaderSourceRewriter263Reference() {}

    public static void main(String[] args) throws Exception {
        Class<?> rewriter;
        try {
            rewriter = Class.forName(REWRITER);
        } catch (ClassNotFoundException absent) {
            System.out.println("IrisShaderSourceRewriter263Reference: SKIP (IrisShaderSourceRewriter263 is not part of this profile)");
            return;
        }
        rewriteMethod = rewriter.getMethod("rewriteReservedPackedIdentifier", String.class);
        wrapMethod = rewriter.getMethod("wrap", Function.class);

        preservesLayoutQualifiersCommentsAndStrings();
        rewritesWholeIdentifiersOnly();
        isIdempotent();
        handlesNullAndEmptySources();
        handlesUnterminatedCommentsStringsAndStrayParentheses();
        handlesNestedLayoutParentheses();
        preservesLineStructureAndNonAscii();
        rejectsNullProvider();
        System.out.println("IrisShaderSourceRewriter263Reference: PASS");
    }

    private record Result(String source, int replacements) {}

    private static Result rewrite(String source) throws Exception {
        Object result = invoke(rewriteMethod, source);
        String out = (String) result.getClass().getMethod("source").invoke(result);
        int replacements = (Integer) result.getClass().getMethod("replacements").invoke(result);
        return new Result(out, replacements);
    }

    @SuppressWarnings("unchecked")
    private static Function<Object, String> wrap(Function<Object, String> original) throws Exception {
        return (Function<Object, String>) invoke(wrapMethod, original);
    }

    private static Object invoke(Method method, Object argument) throws Exception {
        try {
            return method.invoke(null, argument);
        } catch (InvocationTargetException wrapped) {
            Throwable cause = wrapped.getCause();
            if (cause instanceof Exception exception) throw exception;
            if (cause instanceof Error error) throw error;
            throw wrapped;
        }
    }

    private static void preservesLayoutQualifiersCommentsAndStrings() throws Exception {
        String source = """
                int packed = 0; // packed stays in a line comment
                layout(std430, packed) buffer A { int value; };
                layout ( packed ) uniform B { int value; };
                /* packed stays in a block comment */
                const char *notGlsl = "packed";
                """;
        Result result = rewrite(source);
        require(result.replacements() == 1, "expected only the variable identifier to change");
        require(result.source().contains("int srPacked = 0;"), "variable declaration was not renamed");
        require(result.source().contains("layout(std430, packed)"), "std430 layout qualifier changed");
        require(result.source().contains("layout ( packed )"), "spaced layout qualifier changed");
        require(result.source().contains("// packed stays in a line comment"), "line comment changed");
        require(result.source().contains("/* packed stays in a block comment */"), "block comment changed");
        require(result.source().contains("\"packed\""), "quoted text changed");
    }

    private static void rewritesWholeIdentifiersOnly() throws Exception {
        String source = "int packed = 0; int unpacked = packed; int packedValue = 2; int _packed = 3; int packed_ = 4;\n";
        Result result = rewrite(source);
        require(result.replacements() == 2, "whole-token matching failed: " + result.replacements());
        require(result.source().contains("int srPacked = 0;"), "declaration not renamed");
        require(result.source().contains("int unpacked = srPacked;"), "use site not renamed");
        require(result.source().contains("int packedValue = 2;"), "larger identifier was changed");
        require(result.source().contains("int _packed = 3;"), "underscore-prefixed identifier was changed");
        require(result.source().contains("int packed_ = 4;"), "underscore-suffixed identifier was changed");

        String untouched = "void main() { gl_Position = vec4(1.0); }\n";
        Result same = rewrite(untouched);
        require(same.replacements() == 0 && same.source() == untouched, "fast path should return the original instance");
    }

    private static void isIdempotent() throws Exception {
        String source = """
                struct S { int packed; };
                layout(std430, packed) buffer B { S s; };
                int f(int packed) { return packed + s.packed; } // packed
                """;
        Result first = rewrite(source);
        require(first.replacements() == 4, "expected four identifier renames, got " + first.replacements());
        Result second = rewrite(first.source());
        require(second.replacements() == 0, "second pass renamed something");
        require(second.source().equals(first.source()), "second pass changed the rewritten source");

        AtomicInteger calls = new AtomicInteger();
        Function<Object, String> wrapped = wrap(key -> { calls.incrementAndGet(); return source; });
        String once = wrapped.apply("a.fsh");
        Function<Object, String> twice = wrap(wrapped);
        require(twice.apply("a.fsh").equals(once), "double wrapping changed the result");
        require(calls.get() == 2, "original provider call count unexpected");
    }

    private static void handlesNullAndEmptySources() throws Exception {
        Function<Object, String> nullProvider = wrap(key -> null);
        require(nullProvider.apply("disabled.csh") == null, "disabled source should remain null");
        Function<Object, String> emptyProvider = wrap(key -> "");
        require("".equals(emptyProvider.apply("empty.fsh")), "empty source should remain empty");
        Result empty = rewrite("");
        require(empty.replacements() == 0 && empty.source().isEmpty(), "empty rewrite failed");
        boolean threw = false;
        try {
            rewrite(null);
        } catch (NullPointerException expected) {
            threw = true;
        }
        require(threw, "null source should be rejected explicitly");

        List<Object> seen = new ArrayList<>();
        Function<Object, String> passthrough = wrap(key -> { seen.add(key); return "int packed;"; });
        require("int srPacked;".equals(passthrough.apply("/shaders/x.vsh")), "wrapped provider did not rewrite");
        require(seen.equals(List.of("/shaders/x.vsh")), "wrapped provider did not forward the key");
    }

    private static void handlesUnterminatedCommentsStringsAndStrayParentheses() throws Exception {
        Result line = rewrite("int a; // packed");
        require(line.replacements() == 0 && line.source().equals("int a; // packed"), "unterminated line comment changed");
        Result block = rewrite("int packed; /* packed");
        require(block.replacements() == 1 && block.source().equals("int srPacked; /* packed"), "unterminated block comment handling failed");
        Result str = rewrite("x = \"packed \\\" packed\" + packed;");
        require(str.replacements() == 1 && str.source().equals("x = \"packed \\\" packed\" + srPacked;"), "escaped quote handling failed: " + str.source());
        Result stray = rewrite("))) packed (((");
        require(stray.replacements() == 1 && stray.source().equals("))) srPacked ((("), "stray parentheses handling failed");
        Result trailing = rewrite("int packed");
        require(trailing.replacements() == 1 && trailing.source().equals("int srPacked"), "end-of-source identifier failed");
    }

    private static void handlesNestedLayoutParentheses() throws Exception {
        String source = "layout(binding = (1 + 2), packed) buffer A { int packed; }; int packed;";
        Result result = rewrite(source);
        require(result.source().equals("layout(binding = (1 + 2), packed) buffer A { int srPacked; }; int srPacked;"),
                "nested layout parentheses handling failed: " + result.source());
        Result legacy = rewrite("layout(std430) packed buffer A { int x; };");
        require(legacy.replacements() == 1, "packed outside layout(...) should be renamed");
    }

    private static void preservesLineStructureAndNonAscii() throws Exception {
        String source = "#version 430\r\nint packed;\r\n// ünïcödé packed\r\nfloat packed\t= 1.0;\n";
        Result result = rewrite(source);
        require(result.replacements() == 2, "CRLF rewrite count failed: " + result.replacements());
        require(result.source().equals("#version 430\r\nint srPacked;\r\n// ünïcödé packed\r\nfloat srPacked\t= 1.0;\n"),
                "line structure or non-ASCII text changed");
    }

    private static void rejectsNullProvider() throws Exception {
        boolean threw = false;
        try {
            wrap(null);
        } catch (NullPointerException expected) {
            threw = true;
        }
        require(threw, "null provider should be rejected explicitly");
    }

    private static void require(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }
}
