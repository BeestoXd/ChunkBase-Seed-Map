package net.seedbase.gui;

import net.minecraft.client.gui.GuiGraphicsExtractor;

/**
 * 2D directional pointer renderer using pixel-center half-space and edge distance
 * evaluation so rotated red-and-white arrows retain uniform outline thickness at every yaw.
 */
public final class DirectionPointerRenderer {
    private DirectionPointerRenderer() {}

    public static void renderPlayerDirectionTriangle(
            GuiGraphicsExtractor context,
            float centerX, float centerY,
            float yaw,
            float baseDist, float tipDist, float baseHalfWidth
    ) {
        double rad = Math.toRadians(yaw);
        float dirX = (float) -Math.sin(rad);
        float dirY = (float) Math.cos(rad);
        float perpX = -dirY;
        float perpY = dirX;

        renderFramedTriangle(
                context, centerX, centerY, dirX, dirY, perpX, perpY,
                baseDist, tipDist, baseHalfWidth
        );
    }

    public static void renderAnglePointerTriangle(
            GuiGraphicsExtractor context,
            float tipX, float tipY,
            double angleRad,
            float length, float halfWidth
    ) {
        float dirX = (float) Math.cos(angleRad);
        float dirY = (float) Math.sin(angleRad);
        float perpX = -dirY;
        float perpY = dirX;

        float baseCenterX = tipX - dirX * length;
        float baseCenterY = tipY - dirY * length;
        renderFramedTriangle(
                context, baseCenterX, baseCenterY, dirX, dirY, perpX, perpY,
                0.0f, length, halfWidth
        );
    }

    /**
     * Draws a symmetric triangle (black outer rim -> red border -> crisp white core)
     * using exact pixel-center signed distance to the core triangle boundary.
     */
    private static void renderFramedTriangle(
            GuiGraphicsExtractor context,
            float originX, float originY,
            float dirX, float dirY,
            float perpX, float perpY,
            float baseDist, float tipDist, float baseHalfWidth
    ) {
        float x0 = originX + dirX * tipDist;
        float y0 = originY + dirY * tipDist;
        float x1 = originX + dirX * baseDist + perpX * baseHalfWidth;
        float y1 = originY + dirY * baseDist + perpY * baseHalfWidth;
        float x2 = originX + dirX * baseDist - perpX * baseHalfWidth;
        float y2 = originY + dirY * baseDist - perpY * baseHalfWidth;

        // Core white triangle inset symmetrically so all three edges keep equal red + dark borders
        float pad = 2.4f;
        int minPx = (int) Math.floor(Math.min(x0, Math.min(x1, x2)) - pad);
        int maxPx = (int) Math.ceil(Math.max(x0, Math.max(x1, x2)) + pad);
        int minPy = (int) Math.floor(Math.min(y0, Math.min(y1, y2)) - pad);
        int maxPy = (int) Math.ceil(Math.max(y0, Math.max(y1, y2)) + pad);

        // Ensure consistent orientation for inside test
        float cross = (x1 - x0) * (y2 - y0) - (y1 - y0) * (x2 - x0);
        float sign = cross >= 0.0f ? 1.0f : -1.0f;

        for (int py = minPy; py <= maxPy; py++) {
            float cy = py + 0.5f;
            int runStart = Integer.MIN_VALUE;
            int runColor = 0;

            for (int px = minPx; px <= maxPx + 1; px++) {
                int color = 0;
                if (px <= maxPx) {
                    float cx = px + 0.5f;
                    float sd = signedDistanceToTriangle(cx, cy, x0, y0, x1, y1, x2, y2, sign);
                    if (sd <= -0.85f) {
                        color = 0xFFFFFFFF; // Crisp white interior
                    } else if (sd <= 0.35f) {
                        color = 0xFFE74C3C; // Uniform vibrant red frame
                    } else if (sd <= 1.25f) {
                        color = 0xCC000000; // Symmetric dark outline
                    }
                }

                if (color != runColor) {
                    if (runColor != 0) {
                        context.fill(runStart, py, px, py + 1, runColor);
                    }
                    runStart = px;
                    runColor = color;
                }
            }
        }
    }

    private static float signedDistanceToTriangle(
            float px, float py,
            float x0, float y0,
            float x1, float y1,
            float x2, float y2,
            float windingSign
    ) {
        float d0 = pointToSegmentDistSq(px, py, x0, y0, x1, y1);
        float d1 = pointToSegmentDistSq(px, py, x1, y1, x2, y2);
        float d2 = pointToSegmentDistSq(px, py, x2, y2, x0, y0);
        float minDist = (float) Math.sqrt(Math.min(d0, Math.min(d1, d2)));

        float e0 = ((x1 - x0) * (py - y0) - (y1 - y0) * (px - x0)) * windingSign;
        float e1 = ((x2 - x1) * (py - y1) - (y2 - y1) * (px - x1)) * windingSign;
        float e2 = ((x0 - x2) * (py - y2) - (y0 - y2) * (px - x2)) * windingSign;
        boolean inside = (e0 >= 0.0f && e1 >= 0.0f && e2 >= 0.0f);
        return inside ? -minDist : minDist;
    }

    private static float pointToSegmentDistSq(float px, float py, float ax, float ay, float bx, float by) {
        float abx = bx - ax;
        float aby = by - ay;
        float lenSq = abx * abx + aby * aby;
        if (lenSq <= 1e-6f) {
            float dx = px - ax;
            float dy = py - ay;
            return dx * dx + dy * dy;
        }
        float t = Math.clamp(((px - ax) * abx + (py - ay) * aby) / lenSq, 0.0f, 1.0f);
        float cx = ax + abx * t;
        float cy = ay + aby * t;
        float dx = px - cx;
        float dy = py - cy;
        return dx * dx + dy * dy;
    }
}
