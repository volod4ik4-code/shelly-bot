package com.bs.shellybot;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.View;

/**
 * Non-touchable pure-cyan (#00E5FF) AI debug radar overlay.
 * Cyan R=0,G=229,B=255 does not trigger any ShellyVision color detector (red HP, neon-green HP,
 * grass green, golden yellow Super, or electric purple Hypercharge).
 */
public final class RadarOverlayView extends View {

    private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint conePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF coneRect = new RectF();

    private ShellyVision.Observation obs;
    private ShellyBrain.Decision dec;

    public RadarOverlayView(Context context) {
        super(context);
        strokePaint.setStyle(Paint.Style.STROKE);
        strokePaint.setStrokeWidth(3.5f);
        strokePaint.setColor(0xCC00E5FF);

        conePaint.setStyle(Paint.Style.STROKE);
        conePaint.setStrokeWidth(2.0f);
        conePaint.setColor(0x6600E5FF);

        textPaint.setColor(0xEE00E5FF);
        textPaint.setTextSize(24f);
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

        // Draw Shelly's calibrated elliptical max shotgun range ring
        float rx = ShellyVision.CONE_RADIUS_X * w;
        float ry = ShellyVision.CONE_RADIUS_Y * h;
        coneRect.set(sx - rx, sy - ry, sx + rx, sy + ry);
        canvas.drawOval(coneRect, conePaint);
        canvas.drawCircle(sx, sy, 14f, strokePaint);

        // Draw movement vector arrow
        if (d != null && d.active && Math.hypot(d.moveX, d.moveY) > 0.08f) {
            canvas.drawLine(sx, sy, sx + d.moveX * 95f, sy + d.moveY * 95f, strokePaint);
        }

        // Draw locked enemy crosshair & range %
        if (o.hasEnemy) {
            float ex = o.enemyX * w;
            float ey = o.enemyY * h;
            canvas.drawCircle(ex, ey, 22f, strokePaint);
            canvas.drawLine(sx, sy, ex, ey, conePaint);
            int pct = Math.round(o.enemyRange * 100f);
            canvas.drawText("Dist:" + pct + "% Ammo:" + o.ammoCount, ex - 45f, Math.max(30f, ey - 28f), textPaint);
        }
    }
}
