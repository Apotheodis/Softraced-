package dev.softraced.iris;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;

/**
 * In-memory GLSL syntax compatibility transforms at Iris 1.12.3's (Minecraft 26.3) shader source-provider boundary.
 * Mirrors the Forge/Oculus rewriter: renames the reserved identifier {@code packed} to {@code srPacked} outside
 * {@code layout(...)} qualifiers, comments and quoted text. Never edits the shaderpack on disk and does not change
 * its rendering pipeline or resource layout. Loader-independent and allocation-light: one pass, no regex.
 */
public final class IrisShaderSourceRewriter263 {
    private static final Logger LOG = LoggerFactory.getLogger("Softraced/shader-compat");
    private static final AtomicBoolean LOGGED_PROVIDER = new AtomicBoolean();
    private static final AtomicBoolean LOGGED_REPAIR = new AtomicBoolean();
    static final String REPLACEMENT = "srPacked";

    private IrisShaderSourceRewriter263() {}

    public record RewriteResult(String source, int replacements) {}

    /** Returns a provider that applies {@link #rewriteReservedPackedIdentifier(String)} to every non-empty source. */
    public static <T> Function<T, String> wrap(Function<T, String> original) {
        Objects.requireNonNull(original, "original source provider");
        if (LOGGED_PROVIDER.compareAndSet(false, true)) {
            LOG.info("Softraced Iris 26.3 source-provider injection active; applying non-destructive in-memory GLSL compatibility transforms.");
        }
        return key -> {
            String source = original.apply(key);
            if (source == null || source.isEmpty()) return source;
            RewriteResult result = rewriteReservedPackedIdentifier(source);
            if (result.replacements() > 0 && LOGGED_REPAIR.compareAndSet(false, true)) {
                LOG.info("Applied in-memory GLSL compatibility repair to {} reserved 'packed' identifier occurrence(s) (Iris 26.3).",
                        result.replacements());
            }
            return result.source();
        };
    }

    public static RewriteResult rewriteReservedPackedIdentifier(String source) {
        Objects.requireNonNull(source, "source");
        // Fast path: nothing to rename, return the original instance without allocating.
        if (source.indexOf("packed") < 0) return new RewriteResult(source, 0);

        StringBuilder output = new StringBuilder(source.length() + 16);
        Deque<Boolean> layoutParentheses = new ArrayDeque<>();
        boolean layoutPending = false;
        int replacements = 0;
        final int length = source.length();

        for (int i = 0; i < length;) {
            if (source.startsWith("//", i)) {
                int end = source.indexOf('\n', i);
                if (end < 0) {
                    output.append(source, i, length);
                    break;
                }
                output.append(source, i, end + 1);
                i = end + 1;
                continue;
            }
            if (source.startsWith("/*", i)) {
                int end = source.indexOf("*/", i + 2);
                end = end < 0 ? length : end + 2;
                output.append(source, i, end);
                i = end;
                continue;
            }

            char ch = source.charAt(i);
            if (Character.isWhitespace(ch)) {
                output.append(ch);
                i++;
                continue;
            }
            if (ch == '"' || ch == '\'') {
                char quote = ch;
                int end = i + 1;
                while (end < length) {
                    char current = source.charAt(end);
                    if (current == '\\') {
                        end = Math.min(length, end + 2);
                        continue;
                    }
                    end++;
                    if (current == quote) break;
                }
                output.append(source, i, end);
                i = end;
                layoutPending = false;
                continue;
            }
            if (isIdentifierStart(ch)) {
                int end = i + 1;
                while (end < length && isIdentifierPart(source.charAt(end))) end++;
                if (end - i == 6 && source.startsWith("layout", i)) {
                    layoutPending = true;
                    output.append(source, i, end);
                } else if (end - i == 6 && source.startsWith("packed", i) && !insideLayoutQualifier(layoutParentheses)) {
                    output.append(REPLACEMENT);
                    replacements++;
                    layoutPending = false;
                } else {
                    output.append(source, i, end);
                    if (layoutPending) layoutPending = false;
                }
                i = end;
                continue;
            }

            if (ch == '(') {
                layoutParentheses.push(layoutPending);
                layoutPending = false;
            } else if (ch == ')') {
                if (!layoutParentheses.isEmpty()) layoutParentheses.pop();
                layoutPending = false;
            } else {
                layoutPending = false;
            }
            output.append(ch);
            i++;
        }

        return replacements == 0
                ? new RewriteResult(source, 0)
                : new RewriteResult(output.toString(), replacements);
    }

    private static boolean insideLayoutQualifier(Deque<Boolean> layoutParentheses) {
        for (boolean isLayout : layoutParentheses) if (isLayout) return true;
        return false;
    }

    private static boolean isIdentifierStart(char ch) {
        return ch == '_' || (ch >= 'A' && ch <= 'Z') || (ch >= 'a' && ch <= 'z');
    }

    private static boolean isIdentifierPart(char ch) {
        return isIdentifierStart(ch) || (ch >= '0' && ch <= '9');
    }
}
