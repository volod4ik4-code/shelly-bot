package com.bs.shellybot;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.View;

/**
 * Pure-cyan (#00E5FF) AI debug radar showing:
 * - Outer 100% chip ring (680 dmg)
 * - Inner 42% point-blank MAX DAMAGE ring (3400 Attack / 6480 Super!)
 */
public final class RadarOverlayView extends View {

    private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint outerConePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint killZonePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pathPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint asciiBgPaint = new Paint();
    private final Paint asciiTextPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF coneRect = new RectF();

    private ShellyVision.Observation obs;
    private ShellyBrain.Decision dec;

    public RadarOverlayView(Context context) {
        super(context);
        strokePaint.setStyle(Paint.Style.STROKE);
        strokePaint.setStrokeWidth(3.5f);
        strokePaint.setColor(0xDD00E5FF);

        outerConePaint.setStyle(Paint.Style.STROKE);
        outerConePaint.setStrokeWidth(1.8f);
        outerConePaint.setColor(0x4400E5FF);

        killZonePaint.setStyle(Paint.Style.STROKE);
        killZonePaint.setStrokeWidth(2.8f);
        killZonePaint.setColor(0xAA00E5FF);

        textPaint.setColor(0xEE00E5FF);
        textPaint.setTextSize(24f);

        pathPaint.setStyle(Paint.Style.STROKE);
        pathPaint.setStrokeWidth(4.0f);
        pathPaint.setColor(0xEE69F0AE);

        asciiBgPaint.setStyle(Paint.Style.FILL);
        asciiBgPaint.setColor(0xB80E0B1A);

        asciiTextPaint.setColor(0xEE80D8FF);
        asciiTextPaint.setTypeface(android.graphics.Typeface.MONOSPACE);
        asciiTextPaint.setTextSize(15f);
    }

    public void updateTelemetry(ShellyVision.Observation obs, ShellyBrain.Decision dec) {
        this.obs = obs;
        this.dec = dec;
        postInvalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        ShellyVision.Observation o = this.obs;
        ShellyBrain.Decision d = this.dec;
        if (o == null || o.blindFallback) return;

        int w = getWidth();
        int h = getHeight();
        if (w < 50 || h < 50) return;

        float sx = o.selfX * w;
        float sy = o.selfY * h;

        // Outer 100% chip range (680 dmg)
        float rx = ShellyVision.CONE_RADIUS_X * w;
        float ry = ShellyVision.CONE_RADIUS_Y * h;
        coneRect.set(sx - rx, sy - ry, sx + rx, sy + ry);
        canvas.drawOval(coneRect, outerConePaint);

        // Inner 42% point-blank MAX DAMAGE kill-zone (3400 Attack / 6480 Super!)
        float krx = rx * ShellyBrain.KILL_ZONE_RANGE;
        float kry = ry * ShellyBrain.KILL_ZONE_RANGE;
        coneRect.set(sx - krx, sy - kry, sx + krx, sy + kry);
        canvas.drawOval(coneRect, killZonePaint);

        canvas.drawCircle(sx, sy, 12f, strokePaint);

        // Draw live A* path on the arena + compact live ASCII Text Map in top-left corner
        if (o.scene != null && o.scene.calibrated) {
            if (o.scene.lastPathLen > 0) {
                float px = sx;
                float py = sy;
                for (int i = 0; i < o.scene.lastPathLen; i++) {
                    int idx = o.scene.lastPath[i];
                    float nx = o.scene.cellCenterNx(idx % TextMapEngine.GW) * w;
                    float ny = o.scene.cellCenterNy(idx / TextMapEngine.GW) * h;
                    canvas.drawLine(px, py, nx, ny, pathPaint);
                    px = nx;
                    py = ny;
                }
                canvas.drawCircle(px, py, 9f, pathPaint);
            }
            if (BotConfig.get().showAsciiMap) {
                float boxX = 14f;
                float boxY = h * 0.13f;
                float lineH = 16f;
                float boxW = TextMapEngine.GW * 9.2f + 16f;
                float boxH = TextMapEngine.GH * lineH + 28f;
                canvas.drawRoundRect(boxX, boxY, boxX + boxW, boxY + boxH, 10f, 10f, asciiBgPaint);
                String hdr = o.pylaAiActive
                        ? ("PylaAI ONNX " + o.pylaInferMs + "ms (# стіна ~ вода * кущ @ ти)")
                        : "TEXT MAP (# стіна ~ вода * кущ @ ти)";
                canvas.drawText(hdr, boxX + 8f, boxY + 16f, asciiTextPaint);
                for (int gy = 0; gy < TextMapEngine.GH; gy++) {
                    String row = new String(o.scene.grid, gy * TextMapEngine.GW, TextMapEngine.GW);
                    canvas.drawText(row, boxX + 8f, boxY + 32f + gy * lineH, asciiTextPaint);
                }
            }
        }

        if (d != null && d.active && Math.hypot(d.moveX, d.moveY) > 0.08f) {
            canvas.drawLine(sx, sy, sx + d.moveX * 95f, sy + d.moveY * 95f, strokePaint);
        }

        if (o.hasEnemy) {
            float ex = o.enemyX * w;
            float ey = o.enemyY * h;
            canvas.drawCircle(ex, ey, 22f, strokePaint);
            canvas.drawLine(sx, sy, ex, ey, outerConePaint);
            int pct = Math.round(o.enemyRange * 100f);
            String zone = o.enemyRange <= ShellyBrain.KILL_ZONE_RANGE ? "MAX 3400/6480!" : (pct + "%");
            canvas.drawText(zone + " [" + o.ammoCount + " патр]", ex - 55f, Math.max(30f, ey - 28f), textPaint);
        } else if (o.hasPowerBox) {
            float bx = o.boxX * w;
            float by = o.boxY * h;
            canvas.drawCircle(bx, by, 18f, killZonePaint);
            canvas.drawLine(sx, sy, bx, by, outerConePaint);
            int pct = Math.round(o.boxRange * 100f);
            canvas.drawText("БАНКА " + pct + "% [" + o.ammoCount + " патр]",
                    bx - 65f, Math.max(30f, by - 24f), textPaint);
        } else if (o.inBush) {
            canvas.drawText("🌿 В КУЩАХ", sx - 55f, Math.max(30f, sy - 42f), textPaint);
        } else if (o.hasBush) {
            float gx = o.bushX * w;
            float gy = o.bushY * h;
            canvas.drawCircle(gx, gy, 16f, outerConePaint);
            canvas.drawLine(sx, sy, gx, gy, outerConePaint);
            canvas.drawText("🌿 КУЩ", gx - 35f, Math.max(30f, gy - 20f), textPaint);
        }
    }
}
