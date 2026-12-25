package dev.softraced.core;

import com.google.gson.*;
import java.io.Reader;
import java.util.*;

/**
 * Reads Softraced light definitions:
 *   { "format":"softraced", "lights": { "minecraft:torch": { "color":"#rrggbb", "intensity":n,
 *     "radius":n, "traced":true } } }
 * A key may name properties ("minecraft:campfire[lit=true]"). It matches every state of the block that has
 * those values, whatever its other properties are; the definition naming the most properties wins.
 */
public final class LightDefinitions {
    public record Light(float r, float g, float b, float intensity, float radius, boolean traced) {}

    private final Map<String, Light> byBlock = new HashMap<>();       // key: "ns:block" (all states)
    private final Map<String, Light> byState = new LinkedHashMap<>(); // key: "ns:block[props]" (specific states)
    private final Map<String, List<Rule>> rules = new HashMap<>();    // block -> its byState entries, most specific first

    private record Rule(Set<String> properties, Light light) {}

    public static LightDefinitions parse(Reader reader) {
        JsonObject root = JsonParser.parseReader(reader).getAsJsonObject();
        if (!root.has("format") || !"softraced".equals(root.get("format").getAsString())) {
            throw new JsonParseException("Light definitions must declare format \"softraced\"");
        }
        JsonElement lightsElement = root.get("lights");
        if (lightsElement == null || !lightsElement.isJsonObject()) {
            throw new JsonParseException("Light definitions must contain a \"lights\" object");
        }
        LightDefinitions out = new LightDefinitions();
        for (var entry : lightsElement.getAsJsonObject().entrySet()) {
            JsonObject light = entry.getValue().getAsJsonObject();
            float[] rgb = resolveColor(light.get("color"));
            float intensity = resolveNumber(light.get("intensity"), 100f);
            float radius = resolveNumber(light.get("radius"), 15f);
            boolean traced = !light.has("traced") || light.get("traced").getAsBoolean();
            Light value = new Light(rgb[0], rgb[1], rgb[2], intensity, radius, traced);
            String id = entry.getKey();
            if (id.contains("[")) out.byState.put(id, value);
            else out.byBlock.put(id, value);
        }
        out.indexRules();
        return out;
    }

    /** @param stateKey the full state, e.g. "minecraft:campfire[facing=north,lit=true]", or null; @param blockKey "minecraft:campfire" */
    public Light lookup(String blockKey, String stateKey) {
        if (stateKey != null) {
            Light exact = byState.get(stateKey);
            if (exact != null) return exact;
            List<Rule> candidates = rules.get(blockKey);
            if (candidates != null) {
                Set<String> properties = properties(stateKey);
                for (Rule rule : candidates) if (properties.containsAll(rule.properties())) return rule.light();
            }
        }
        return byBlock.get(blockKey);
    }

    /** Entries of {@code other} replace entries of this definition set (user overrides). */
    public void putAll(LightDefinitions other) {
        // A block-wide override wins over every old per-state entry of that block.
        for (String blockKey : other.byBlock.keySet()) byState.keySet().removeIf(k -> blockOf(k).equals(blockKey));
        // A per-state override wins over old entries that name the same properties or more of them.
        for (String key : other.byState.keySet()) {
            String blockKey = blockOf(key);
            Set<String> override = properties(key);
            byState.keySet().removeIf(k -> blockOf(k).equals(blockKey) && properties(k).containsAll(override));
        }
        byBlock.putAll(other.byBlock); byState.putAll(other.byState);
        indexRules();
    }

    private void indexRules() {
        rules.clear();
        byState.forEach((key, light) -> rules.computeIfAbsent(blockOf(key), k -> new ArrayList<>()).add(new Rule(properties(key), light)));
        for (List<Rule> list : rules.values()) list.sort((x, y) -> y.properties().size() - x.properties().size());
    }

    private static String blockOf(String key) {
        int open = key.indexOf('[');
        return open < 0 ? key : key.substring(0, open);
    }

    private static Set<String> properties(String key) {
        int open = key.indexOf('['), close = key.lastIndexOf(']');
        if (open < 0 || close <= open + 1) return Set.of();
        Set<String> out = new HashSet<>();
        for (String part : key.substring(open + 1, close).split(",")) out.add(part.trim());
        return out;
    }

    public int size() { return byBlock.size() + byState.size(); }
    public Collection<String> stateKeys() { return byState.keySet(); }

    private static float resolveNumber(JsonElement e, float fallback) {
        if (e == null || e.isJsonNull()) return fallback;
        if (e.getAsJsonPrimitive().isNumber()) return e.getAsFloat();
        return Float.parseFloat(e.getAsString());
    }

    private static float[] resolveColor(JsonElement e) {
        if (e == null || e.isJsonNull()) return new float[]{1, 1, 1};
        String s = e.getAsString();
        if (s.startsWith("#") && s.length() == 7) {
            int v = Integer.parseInt(s.substring(1), 16);
            return new float[]{((v >> 16) & 255) / 255f, ((v >> 8) & 255) / 255f, (v & 255) / 255f};
        }
        return new float[]{1, 1, 1};
    }
}
