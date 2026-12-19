package com.bs.shellybot;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.graphics.Path;
import android.os.SystemClock;
import android.view.accessibility.AccessibilityEvent;

public class BotAccessibilityService extends AccessibilityService {

    private static volatile BotAccessibilityService instance;
    private static volatile boolean gameInForeground = false;

    private volatile boolean gestureInFlight = false;
    private volatile long gestureStartMs = 0L;

    public static BotAccessibilityService getInstance() {
        return instance;
    }

    public static boolean isGameInForeground() {
        return gameInForeground;
    }

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        instance = this;
        BotConfig.get().load(this);
        OverlayBotService.notifyGameForegroundChanged(gameInForeground);
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event == null || event.getEventType() != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            return;
        }
        CharSequence pkgCs = event.getPackageName();
        CharSequence clsCs = event.getClassName();
        String pkg = pkgCs != null ? pkgCs.toString() : "";
        String cls = clsCs != null ? clsCs.toString() : "";

        BotConfig cfg = BotConfig.get();
        if (cfg.isTransientSystemPackage(pkg, cls)) {
            return;
        }
        if (!"com.bs.shellybot".equals(pkg)) {
            cfg.lastExternalPackage = pkg;
        }

        boolean matched;
        if ("com.bs.shellybot".equals(pkg) || cfg.isLauncherOrHomePackage(pkg)) {
            matched = false;
        } else if (cfg.matchesTargetGame(pkg)) {
            matched = true;
        } else {
            matched = false;
        }

        if (matched != gameInForeground) {
            gameInForeground = matched;
            OverlayBotService.notifyGameForegroundChanged(matched);
        }
    }

    @Override
    public void onInterrupt() {
        resetStrokeState();
    }

    @Override
    public void onDestroy() {
        resetStrokeState();
        if (instance == this) {
            instance = null;
        }
        gameInForeground = false;
        super.onDestroy();
    }

    public void resetStrokeState() {
        gestureInFlight = false;
    }

    public void releaseMovementIfHeld() {
        gestureInFlight = false;
    }

    /**
     * Dispatches Samsung/Android-14 compatible multi-touch joystick gesture.
     * Uses rim-oscillation Path so PathMeasure snaps from center to outer joystick rim in ~70ms
     * and holds full movement speed for ~310ms without fragile OEM continueStroke bugs.
     */
    public void applyDecision(ShellyBrain.Decision d, int screenW, int screenH, BotConfig cfg) {
        if (d == null || !d.active || screenW < 100 || screenH < 100) {
            return;
        }

        long now = SystemClock.uptimeMillis();
        if (gestureInFlight) {
            if (now - gestureStartMs < 460L) {
                return;
            }
            gestureInFlight = false;
        }

        // In Brawl Stars (always landscape), ensure landscape orientation dimensions
        int w = Math.max(screenW, screenH);
        int h = Math.min(screenW, screenH);

        boolean wantMove = Math.hypot(d.moveX, d.moveY) > 0.08f;
        boolean wantFire = d.fireSuper || d.fireAttack;
        if (!wantMove && !wantFire) {
            return;
        }

        GestureDescription.Builder builder = new GestureDescription.Builder();

        if (wantMove) {
            float cx = clamp(cfg.effectiveMoveX(w, h) * w, 24f, w - 24f);
            float cy = clamp(cfg.moveY * h, 24f, h - 24f);
            float rad = cfg.moveRadiusH * h;
            float tx = clamp(cx + d.moveX * rad, 18f, w - 18f);
            float ty = clamp(cy + d.moveY * rad, 18f, h - 18f);

            // Perpendicular micro-wiggle at outer rim keeps finger held at full tilt for 80% of stroke duration
            float px = -d.moveY * 5.0f;
            float py = d.moveX * 5.0f;

            Path mp = new Path();
            mp.moveTo(cx, cy);
            mp.lineTo(tx, ty);
            for (int i = 0; i < 18; i++) {
                float sign = (i % 2 == 0) ? 1f : -1f;
                mp.lineTo(clamp(tx + px * sign, 16f, w - 16f), clamp(ty + py * sign, 16f, h - 16f));
            }
            builder.addStroke(new GestureDescription.StrokeDescription(mp, 0L, 360L));
        }

        if (wantFire) {
            float baseAx = d.fireSuper ? cfg.effectiveSuperX(w, h) : cfg.effectiveAttackX(w, h);
            float baseAy = d.fireSuper ? cfg.superY : cfg.attackY;
            float ax = clamp(baseAx * w, 24f, w - 24f);
            float ay = clamp(baseAy * h, 24f, h - 24f);
            float arad = (d.fireSuper ? cfg.superRadiusH : cfg.attackRadiusH) * h;

            Path fp = new Path();
            fp.moveTo(ax, ay);
            long fireStart = wantMove ? 35L : 0L;
            long fireDur;
            if (d.autoTapAim) {
                fp.lineTo(ax + 3f, ay + 3f);
                fireDur = 55L;
            } else {
                float fx = clamp(ax + d.aimDx * arad, 18f, w - 18f);
                float fy = clamp(ay + d.aimDy * arad, 18f, h - 18f);
                fp.lineTo(fx, fy);
                fp.lineTo(clamp(fx + d.aimDx * 4f, 16f, w - 16f), clamp(fy + d.aimDy * 4f, 16f, h - 16f));
                fireDur = 110L;
            }
            builder.addStroke(new GestureDescription.StrokeDescription(fp, fireStart, fireDur));
        }

        try {
            gestureInFlight = true;
            gestureStartMs = now;
            boolean accepted = dispatchGesture(builder.build(), new GestureResultCallback() {
                @Override
                public void onCompleted(GestureDescription gestureDescription) {
                    gestureInFlight = false;
                }

                @Override
                public void onCancelled(GestureDescription gestureDescription) {
                    gestureInFlight = false;
                }
            }, null);
            if (!accepted) {
                gestureInFlight = false;
            }
        } catch (Throwable t) {
            gestureInFlight = false;
        }
    }

    private static float clamp(float v, float min, float max) {
        return Math.max(min, Math.min(max, v));
    }
}
