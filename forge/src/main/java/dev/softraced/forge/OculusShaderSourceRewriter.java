package dev.softraced.forge;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;

/**
 * In-memory GLSL syntax compatibility transforms at Oculus' shader source-provider boundary.
 * Does not edit the shaderpack or change its rendering pipeline/resource layout.
 */
public final class OculusShaderSourceRewriter {
    private static final Logger LOG = LoggerFactory.getLogger("Softraced/shader-compat");
    private static final AtomicBoolean LOGGED_PROVIDER = new AtomicBoolean();
    private static final AtomicBoolean LOGGED_REPAIR = new AtomicBoolean();

    private OculusShaderSourceRewriter() {}

    public record RewriteResult(String source, int replacements) {}

    public static <T> Function<T, String> wrap(Function<T, String> original) {
        Objects.requireNonNull(original, "original source provider");
        if (LOGGED_PROVIDER.compareAndSet(false, true)) {
            LOG.info("Softraced Oculus source-provider injection active; applying non-destructive in-memory GLSL compatibility transforms.");
        }
        return key -> {
            String source = original.apply(key);
            if (source == null || source.isEmpty()) return source;
            RewriteResult result = rewriteReservedPackedIdentifier(source);
            if (result.replacements() > 0 && LOGGED_REPAIR.compareAndSet(false, true)) {
                LOG.info("Applied in-memory GLSL compatibility repair to {} reserved 'packed' identifier occurrence(s).",
                        result.replacements());
            }
            return result.source();
        };
    }

    public static RewriteResult rewriteReservedPackedIdentifier(String source) {
        Objects.requireNonNull(source, "source");
        StringBuilder output = new StringBuilder(source.length());
        Deque<Boolean> layoutParentheses = new ArrayDeque<>();
        boolean layoutPending = false;
        int replacements = 0;

        for (int i = 0; i < source.length();) {
            if (source.startsWith("//", i)) {
                int end = source.indexOf('\n', i);
                if (end < 0) {
                    output.append(source, i, source.length());
                    break;
                }
                output.append(source, i, end + 1);
                i = end + 1;
                continue;
            }
            if (source.startsWith("/*", i)) {
                int end = source.indexOf("*/", i + 2);
                end = end < 0 ? source.length() : end + 2;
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
                while (end < source.length()) {
                    char current = source.charAt(end);
                    if (current == '\\') {
                        end = Math.min(source.length(), end + 2);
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
                while (end < source.length() && isIdentifierPart(source.charAt(end))) end++;
                String token = source.substring(i, end);
                if ("layout".equals(token)) {
                    layoutPending = true;
                    output.append(token);
                } else if ("packed".equals(token) && !insideLayoutQualifier(layoutParentheses)) {
                    output.append("srPacked");
                    replacements++;
                    layoutPending = false;
                } else {
                    output.append(token);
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
