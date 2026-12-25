package dev.softraced.core;

/**
 * Dynamic emissive discovery helpers. No vanilla block-id list is consulted: any block whose
 * runtime light emission is positive is an emitter, and its colour comes from the runtime
 * sprite/texture average, then the block tint, then the map colour.
 */
public final class SrEmissiveColor {
    private SrEmissiveColor() {}

    /** Positional emission when the live world answered; otherwise the state emission. */
    public static int emission(Integer positionalEmission, int stateEmission) {
        int value = positionalEmission != null ? positionalEmission : stateEmission;
        if (value < 0) return 0;
        return Math.min(15, value);
    }

    public static boolean isEmitter(int emission) { return emission > 0; }

    /**
     * @param spriteOrTextureAverage sRGB 0xRRGGBB, or -1 if unavailable
     * @param blockTint sRGB 0xRRGGBB from BlockColors, or -1 if the block has no tint
     * @param mapColor sRGB 0xRRGGBB, or -1 if unknown
     */
    public static int resolveRgb(int spriteOrTextureAverage, int blockTint, int mapColor) {
        int base = spriteOrTextureAverage >= 0 ? spriteOrTextureAverage : mapColor;
        if (base < 0 && blockTint >= 0) base = blockTint;
        if (base < 0) return -1;
        if (blockTint >= 0 && spriteOrTextureAverage >= 0) base = multiply(base, blockTint);
        return base & 0xFFFFFF;
    }

    static int multiply(int a, int b) {
        int r = (((a >> 16) & 255) * ((b >> 16) & 255)) / 255;
        int g = (((a >> 8) & 255) * ((b >> 8) & 255)) / 255;
        int bl = ((a & 255) * (b & 255)) / 255;
        return (r << 16) | (g << 8) | bl;
    }
}
