package dev.softraced.config;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Wave 8C: mirrors the Softraced quality preset ({@code lightingScale} + {@code restirPreset}) into the active
 * shader pack's Iris/Oculus/Vitrail option override file ({@code shaderpacks/<pack>.txt}).
 *
 * <p>Only {@code SR_LIGHTING_MODE}, {@code SR_RESTIR_PRESET} and {@code SR_LIGHTING_SCALE} are touched; every other
 * line (comments, blank lines, unrelated options, ordering, line endings) is preserved byte-for-byte. The operation is
 * idempotent and fails open: a missing pack, missing parent directory, read-only file or I/O error never throws.
 *
 * <ul>
 *   <li>restirPreset 0 (LOW): {@code SR_LIGHTING_MODE=1} (BASIC), {@code SR_LIGHTING_SCALE=<scale>}; SR_RESTIR_PRESET untouched.</li>
 *   <li>restirPreset 1 (MEDIUM): {@code SR_LIGHTING_MODE=2}, {@code SR_RESTIR_PRESET=0} (shader-pack Custom / balanced defaults), {@code SR_LIGHTING_SCALE=<scale>}.</li>
 *   <li>restirPreset 2 (HIGH): {@code SR_LIGHTING_MODE=2}, {@code SR_RESTIR_PRESET=2}, {@code SR_LIGHTING_SCALE=<scale>}.</li>
 * </ul>
 */
public final class ShaderOptionSync {
    public static final String LIGHTING_MODE = "SR_LIGHTING_MODE";
    public static final String RESTIR_PRESET = "SR_RESTIR_PRESET";
    public static final String LIGHTING_SCALE = "SR_LIGHTING_SCALE";

    private ShaderOptionSync() {}

    public enum Result { UPDATED, UNCHANGED, NO_PACK, FAILED }

    /** Shader option values for the given Softraced preset fields (insertion order = write order). */
    public static Map<String, String> desiredOptions(int restirPreset, int lightingScale) {
        int rp = Math.max(0, Math.min(2, restirPreset));
        int scale = lightingScale <= 62 ? 50 : lightingScale <= 87 ? 75 : 100;
        Map<String, String> m = new LinkedHashMap<>();
        m.put(LIGHTING_MODE, rp == 0 ? "1" : "2");
        if (rp != 0) m.put(RESTIR_PRESET, rp == 1 ? "0" : "2");
        m.put(LIGHTING_SCALE, Integer.toString(scale));
        return m;
    }

    /** Pure text transform: returns {@code text} with the managed keys set to {@code desired}. */
    public static String rewrite(String text, Map<String, String> desired) {
        String src = text == null ? "" : text;
        String nl = src.contains("\r\n") ? "\r\n" : "\n";
        boolean trailingNl = src.isEmpty() || src.endsWith("\n");
        List<String> lines = new ArrayList<>();
        if (!src.isEmpty()) {
            String body = trailingNl ? src.substring(0, src.length() - (src.endsWith("\r\n") ? 2 : 1)) : src;
            for (String l : body.split("\r?\n", -1)) lines.add(l);
        }
        Map<String, Boolean> seen = new LinkedHashMap<>();
        for (String k : desired.keySet()) seen.put(k, Boolean.FALSE);
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            String key = keyOf(line);
            if (key == null || !desired.containsKey(key)) continue;
            seen.put(key, Boolean.TRUE);
            String cr = line.endsWith("\r") ? "\r" : "";
            String core = cr.isEmpty() ? line : line.substring(0, line.length() - 1);
            int eq = core.indexOf('=');
            if (eq < 0) eq = core.indexOf(':');
            String prefix;
            if (eq >= 0) {
                int v = eq + 1;
                while (v < core.length() && (core.charAt(v) == ' ' || core.charAt(v) == '\t')) v++;
                prefix = core.substring(0, v);
            } else {
                int k = 0;
                while (k < core.length() && Character.isWhitespace(core.charAt(k))) k++;
                int e = k;
                while (e < core.length() && !Character.isWhitespace(core.charAt(e))) e++;
                int v = e;
                while (v < core.length() && Character.isWhitespace(core.charAt(v))) v++;
                prefix = core.substring(0, v) + (v == e ? "=" : "");
            }
            lines.set(i, prefix + desired.get(key) + cr);
        }
        StringBuilder tail = new StringBuilder();
        for (Map.Entry<String, Boolean> e : seen.entrySet()) {
            if (!e.getValue()) tail.append(e.getKey()).append('=').append(desired.get(e.getKey())).append(nl);
        }
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < lines.size(); i++) {
            out.append(lines.get(i));
            if (i < lines.size() - 1 || trailingNl) out.append(nl);
        }
        if (tail.length() > 0) {
            if (out.length() > 0 && !trailingNl) out.append(nl);
            out.append(tail);
        }
        return out.toString();
    }

    /** Key of a {@code key=value} / {@code key:value} property line, or null for comments/blank/other lines. */
    static String keyOf(String line) {
        String t = line.trim();
        if (t.isEmpty() || t.startsWith("#") || t.startsWith("!")) return null;
        int end = t.length();
        for (int i = 0; i < t.length(); i++) {
            char c = t.charAt(i);
            if (c == '=' || c == ':' || Character.isWhitespace(c)) { end = i; break; }
        }
        return end == 0 ? null : t.substring(0, end);
    }

    /**
     * Applies the preset to {@code optionsFile}. Never throws.
     * @param optionsFile the active pack's {@code shaderpacks/<pack>.txt}, or null when no pack is active
     */
    public static Result sync(Path optionsFile, int restirPreset, int lightingScale) {
        if (optionsFile == null) return Result.NO_PACK;
        Path tmp = null;
        try {
            Path abs = optionsFile.toAbsolutePath();
            Path parent = abs.getParent();
            if (parent == null || !Files.isDirectory(parent)) return Result.NO_PACK;
            boolean exists = Files.exists(abs);
            if (exists && (!Files.isRegularFile(abs) || !Files.isWritable(abs))) return Result.FAILED;
            if (!exists && !Files.isWritable(parent)) return Result.FAILED;
            String before = exists ? new String(Files.readAllBytes(abs), StandardCharsets.UTF_8) : "";
            String after = rewrite(before, desiredOptions(restirPreset, lightingScale));
            if (exists && after.equals(before)) return Result.UNCHANGED;
            tmp = Files.createTempFile(parent, ".softraced-options-", ".tmp");
            Files.write(tmp, after.getBytes(StandardCharsets.UTF_8));
            try {
                Files.move(tmp, abs, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, abs, StandardCopyOption.REPLACE_EXISTING);
            }
            tmp = null;
            return Result.UPDATED;
        } catch (IOException | RuntimeException e) {
            return Result.FAILED;
        } finally {
            if (tmp != null) try { Files.deleteIfExists(tmp); } catch (IOException ignored) { }
        }
    }
}
