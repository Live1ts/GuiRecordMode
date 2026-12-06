package com.guirecordmode.cursor;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Ultra-fast, supersampled anti-aliased cursor compositor for recorded RGBA frames.
 * Renders crisp OS-style cursor shapes directly into the captured bottom-up OpenGL RGBA buffer
 * on the background encoder thread so the in-game display never shows a duplicate cursor.
 */
public final class CursorRenderer {
    private static final int SUBSAMPLES = 4;

    // Standard crisp desktop pointer arrow silhouette (logical units, ~13x20, hotspot at (0,0))
    private static final double[] ARROW_OUTER_X = {0.0, 0.0, 3.6, 6.2, 8.9, 6.4, 11.4};
    private static final double[] ARROW_OUTER_Y = {0.0, 17.5, 13.7, 19.3, 18.0, 12.4, 12.0};

    private static final double[] ARROW_INNER_X = {1.15, 1.15, 3.9, 6.65, 7.55, 4.95, 8.95};
    private static final double[] ARROW_INNER_Y = {2.55, 14.9, 12.1, 17.85, 17.4, 11.5, 11.15};

    // High-resolution 16x22 pixel templates for secondary cursor shapes (0=empty, 1=black outline, 2=white fill)
    private static final String[] HAND_TEMPLATE = {
            ".....11.........",
            "....1221........",
            "....1221........",
            "....1221........",
            "....122111......",
            "....122122111...",
            "....12212212211.",
            ".11.122122122121",
            "1221122222222121",
            "1222122222222221",
            ".122222222222221",
            "..12222222222221",
            "..12222222222221",
            "...122222222221.",
            "...122222222221.",
            "....1222222221..",
            "....1222222221..",
            "....1111111111.."
    };

    private static final String[] IBEAM_TEMPLATE = {
            "1111.1111",
            "122212221",
            "111222111",
            "...121...",
            "...121...",
            "...121...",
            "...121...",
            "...121...",
            "...121...",
            "...121...",
            "...121...",
            "...121...",
            "...121...",
            "...121...",
            "...121...",
            "111222111",
            "122212221",
            "1111.1111"
    };

    private static final String[] CROSSHAIR_TEMPLATE = {
            "......111......",
            "......121......",
            "......121......",
            "......121......",
            "......121......",
            "......121......",
            "111111121111111",
            "122222222222221",
            "111111121111111",
            "......121......",
            "......121......",
            "......121......",
            "......121......",
            "......121......",
            "......111......"
    };

    private static final String[] RESIZE_NS_TEMPLATE = {
            "....1....",
            "...121...",
            "..12221..",
            ".1222221.",
            "122222221",
            "111121111",
            "...121...",
            "...121...",
            "...121...",
            "...121...",
            "...121...",
            "...121...",
            "111121111",
            "122222221",
            ".1222221.",
            "..12221..",
            "...121...",
            "....1...."
    };

    private static final String[] RESIZE_EW_TEMPLATE = {
            "....11........11....",
            "...121........121...",
            "..1221........1221..",
            ".122211111111112221.",
            "12222222222222222221",
            ".122211111111112221.",
            "..1221........1221..",
            "...121........121...",
            "....11........11...."
    };

    private static final String[] RESIZE_ALL_TEMPLATE = {
            "........1........",
            ".......121.......",
            "......12221......",
            ".....1222221.....",
            "....111121111....",
            "...1...121...1...",
            "..12...121...21..",
            ".122111121111221.",
            "12222222222222221",
            ".122111121111221.",
            "..12...121...21..",
            "...1...121...1...",
            "....111121111....",
            ".....1222221.....",
            "......12221......",
            ".......121.......",
            "........1........"
    };

    private static final String[] NOT_ALLOWED_TEMPLATE = {
            "....1111111....",
            "..11222222211..",
            ".1221111111221.",
            ".12111...11121.",
            "121121....11121",
            "121.121....1121",
            "121..121....121",
            "121...121...121",
            "121....121..121",
            "1211....121.121",
            "12111....121121",
            ".12111...11121.",
            ".1221111111221.",
            "..11222222211..",
            "....1111111...."
    };

    private final Map<SpriteKey, CursorSprite> cache = new ConcurrentHashMap<>();

    public CursorSprite getSprite(CursorShape shape, int frameHeight, double userScale) {
        CursorShape effectiveShape = shape != null ? shape : CursorShape.ARROW;
        double baseScale = Math.max(0.75, Math.min(3.5, (frameHeight / 900.0) * userScale));
        int scaleBucket = (int) Math.round(baseScale * 16.0);
        double quantizedScale = scaleBucket / 16.0;
        SpriteKey key = new SpriteKey(effectiveShape, scaleBucket);
        return cache.computeIfAbsent(key, k -> buildSprite(effectiveShape, quantizedScale));
    }

    /**
     * Alpha-blends the cursor onto a bottom-up RGBA frame buffer (OpenGL glReadPixels layout).
     *
     * @param rgbaBottomUp tightly packed bottom-up RGBA bytes of size frameWidth * frameHeight * 4
     * @param frameWidth   width of the video frame in pixels
     * @param frameHeight  height of the video frame in pixels
     * @param screenX      top-down pixel X coordinate of the mouse cursor hotspot
     * @param screenY      top-down pixel Y coordinate of the mouse cursor hotspot
     * @param shape        active cursor shape
     * @param userScale    user scale multiplier from config
     */
    public void compositeBottomUp(
            byte[] rgbaBottomUp,
            int frameWidth,
            int frameHeight,
            int screenX,
            int screenY,
            CursorShape shape,
            double userScale
    ) {
        if (rgbaBottomUp == null || frameWidth <= 0 || frameHeight <= 0) {
            return;
        }
        CursorSprite sprite = getSprite(shape, frameHeight, userScale);
        int originX = screenX - sprite.hotspotX;
        int originY = screenY - sprite.hotspotY;

        int minSx = Math.max(0, -originX);
        int maxSx = Math.min(sprite.width, frameWidth - originX);
        int minSy = Math.max(0, -originY);
        int maxSy = Math.min(sprite.height, frameHeight - originY);
        if (minSx >= maxSx || minSy >= maxSy) {
            return;
        }

        int[] pixels = sprite.argb;
        int spriteW = sprite.width;
        for (int sy = minSy; sy < maxSy; sy++) {
            int py = originY + sy;
            int bufY = (frameHeight - 1) - py;
            int rowBase = bufY * frameWidth;
            int spriteRowBase = sy * spriteW;
            for (int sx = minSx; sx < maxSx; sx++) {
                int argb = pixels[spriteRowBase + sx];
                int a = (argb >>> 24) & 0xFF;
                if (a == 0) {
                    continue;
                }
                int off = (rowBase + originX + sx) << 2;
                int r = (argb >>> 16) & 0xFF;
                int g = (argb >>> 8) & 0xFF;
                int b = argb & 0xFF;
                if (a == 255) {
                    rgbaBottomUp[off] = (byte) r;
                    rgbaBottomUp[off + 1] = (byte) g;
                    rgbaBottomUp[off + 2] = (byte) b;
                    rgbaBottomUp[off + 3] = (byte) 255;
                } else {
                    int invA = 255 - a;
                    int dstR = rgbaBottomUp[off] & 0xFF;
                    int dstG = rgbaBottomUp[off + 1] & 0xFF;
                    int dstB = rgbaBottomUp[off + 2] & 0xFF;
                    rgbaBottomUp[off] = (byte) ((r * a + dstR * invA + 127) / 255);
                    rgbaBottomUp[off + 1] = (byte) ((g * a + dstG * invA + 127) / 255);
                    rgbaBottomUp[off + 2] = (byte) ((b * a + dstB * invA + 127) / 255);
                    rgbaBottomUp[off + 3] = (byte) 255;
                }
            }
        }
    }

    private static CursorSprite buildSprite(CursorShape shape, double scale) {
        return switch (shape) {
            case ARROW -> buildVectorArrowSprite(scale);
            case POINTING_HAND -> buildTemplateSprite(HAND_TEMPLATE, 5, 0, scale);
            case IBEAM -> buildTemplateSprite(IBEAM_TEMPLATE, 4, 9, scale);
            case CROSSHAIR -> buildTemplateSprite(CROSSHAIR_TEMPLATE, 7, 7, scale);
            case RESIZE_NS -> buildTemplateSprite(RESIZE_NS_TEMPLATE, 4, 9, scale);
            case RESIZE_EW -> buildTemplateSprite(RESIZE_EW_TEMPLATE, 10, 4, scale);
            case RESIZE_ALL -> buildTemplateSprite(RESIZE_ALL_TEMPLATE, 8, 8, scale);
            case NOT_ALLOWED -> buildTemplateSprite(NOT_ALLOWED_TEMPLATE, 7, 7, scale);
        };
    }

    private static CursorSprite buildVectorArrowSprite(double scale) {
        int pad = Math.max(2, (int) Math.ceil(2.5 * scale));
        int width = (int) Math.ceil(13.5 * scale) + pad * 2;
        int height = (int) Math.ceil(21.5 * scale) + pad * 2;
        int[] argb = new int[width * height];

        double shadowDx = 1.05 * scale;
        double shadowDy = 1.45 * scale;
        int totalSamples = SUBSAMPLES * SUBSAMPLES;

        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                double sumR = 0.0;
                double sumG = 0.0;
                double sumB = 0.0;
                double sumA = 0.0;

                for (int sy = 0; sy < SUBSAMPLES; sy++) {
                    double py = (y + (sy + 0.5) / SUBSAMPLES) - pad;
                    for (int sx = 0; sx < SUBSAMPLES; sx++) {
                        double px = (x + (sx + 0.5) / SUBSAMPLES) - pad;
                        double lx = px / scale;
                        double ly = py / scale;

                        if (pointInPolygon(lx, ly, ARROW_INNER_X, ARROW_INNER_Y)) {
                            sumR += 255.0;
                            sumG += 255.0;
                            sumB += 255.0;
                            sumA += 1.0;
                        } else if (pointInPolygon(lx, ly, ARROW_OUTER_X, ARROW_OUTER_Y)) {
                            // Crisp black border
                            sumR += 16.0;
                            sumG += 16.0;
                            sumB += 20.0;
                            sumA += 1.0;
                        } else {
                            // Soft drop shadow behind arrow
                            double slx = (px - shadowDx) / scale;
                            double sly = (py - shadowDy) / scale;
                            if (pointInPolygon(slx, sly, ARROW_OUTER_X, ARROW_OUTER_Y)) {
                                sumA += 0.30;
                            }
                        }
                    }
                }

                if (sumA > 0.0) {
                    double outA = sumA / totalSamples;
                    int a = clampByte((int) Math.round(outA * 255.0));
                    int r = clampByte((int) Math.round(sumR / sumA));
                    int g = clampByte((int) Math.round(sumG / sumA));
                    int b = clampByte((int) Math.round(sumB / sumA));
                    argb[y * width + x] = (a << 24) | (r << 16) | (g << 8) | b;
                }
            }
        }
        return new CursorSprite(width, height, pad, pad, argb);
    }

    private static CursorSprite buildTemplateSprite(String[] template, int hotspotX, int hotspotY, double scale) {
        int srcH = template.length;
        int srcW = template[0].length();
        int pad = Math.max(2, (int) Math.ceil(2.0 * scale));
        int dstW = Math.max(1, (int) Math.round(srcW * scale)) + pad * 2;
        int dstH = Math.max(1, (int) Math.round(srcH * scale)) + pad * 2;
        int[] argb = new int[dstW * dstH];

        double shadowDx = 1.0 * scale;
        double shadowDy = 1.2 * scale;
        int totalSamples = SUBSAMPLES * SUBSAMPLES;

        for (int y = 0; y < dstH; y++) {
            for (int x = 0; x < dstW; x++) {
                double sumR = 0.0;
                double sumG = 0.0;
                double sumB = 0.0;
                double sumA = 0.0;

                for (int sy = 0; sy < SUBSAMPLES; sy++) {
                    double py = (y + (sy + 0.5) / SUBSAMPLES) - pad;
                    for (int sx = 0; sx < SUBSAMPLES; sx++) {
                        double px = (x + (sx + 0.5) / SUBSAMPLES) - pad;
                        char sample = sampleTemplate(template, srcW, srcH, px / scale, py / scale);
                        if (sample == '2') {
                            sumR += 255.0;
                            sumG += 255.0;
                            sumB += 255.0;
                            sumA += 1.0;
                        } else if (sample == '1') {
                            sumR += 16.0;
                            sumG += 16.0;
                            sumB += 20.0;
                            sumA += 1.0;
                        } else {
                            char shadowSample = sampleTemplate(template, srcW, srcH, (px - shadowDx) / scale, (py - shadowDy) / scale);
                            if (shadowSample == '1' || shadowSample == '2') {
                                sumA += 0.28;
                            }
                        }
                    }
                }

                if (sumA > 0.0) {
                    double outA = sumA / totalSamples;
                    int a = clampByte((int) Math.round(outA * 255.0));
                    int r = clampByte((int) Math.round(sumR / sumA));
                    int g = clampByte((int) Math.round(sumG / sumA));
                    int b = clampByte((int) Math.round(sumB / sumA));
                    argb[y * dstW + x] = (a << 24) | (r << 16) | (g << 8) | b;
                }
            }
        }
        int scaledHotX = pad + (int) Math.round(hotspotX * scale);
        int scaledHotY = pad + (int) Math.round(hotspotY * scale);
        return new CursorSprite(dstW, dstH, scaledHotX, scaledHotY, argb);
    }

    private static char sampleTemplate(String[] template, int w, int h, double tx, double ty) {
        int ix = (int) Math.floor(tx);
        int iy = (int) Math.floor(ty);
        if (ix < 0 || ix >= w || iy < 0 || iy >= h) {
            return '.';
        }
        return template[iy].charAt(ix);
    }

    private static boolean pointInPolygon(double px, double py, double[] vx, double[] vy) {
        boolean inside = false;
        int n = vx.length;
        for (int i = 0, j = n - 1; i < n; j = i++) {
            double yi = vy[i];
            double yj = vy[j];
            if ((yi > py) != (yj > py)) {
                double intersectX = (vx[j] - vx[i]) * (py - yi) / (yj - yi) + vx[i];
                if (px < intersectX) {
                    inside = !inside;
                }
            }
        }
        return inside;
    }

    private static int clampByte(int value) {
        if (value < 0) return 0;
        if (value > 255) return 255;
        return value;
    }

    private record SpriteKey(CursorShape shape, int scaleBucket) {
    }

    public static final class CursorSprite {
        public final int width;
        public final int height;
        public final int hotspotX;
        public final int hotspotY;
        public final int[] argb;

        CursorSprite(int width, int height, int hotspotX, int hotspotY, int[] argb) {
            this.width = width;
            this.height = height;
            this.hotspotX = hotspotX;
            this.hotspotY = hotspotY;
            this.argb = argb;
        }
    }
}
