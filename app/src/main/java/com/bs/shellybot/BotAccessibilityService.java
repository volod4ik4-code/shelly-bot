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
    private volatile boolean lastGestureWasSpamTap = false;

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
        } else {
            matched = cfg.matchesTargetGame(pkg);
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

    public boolean isBusy(long now) {
        if (!gestureInFlight) {
            return false;
        }
        if (now - gestureStartMs >= 720L) {
            gestureInFlight = false;
            return false;
        }
        return true;
    }

    public void applyDecision(ShellyBrain.Decision d, int screenW, int screenH, BotConfig cfg) {
        if (d == null || !d.active || screenW < 100 || screenH < 100) {
            return;
        }

        long now = SystemClock.uptimeMillis();
        if (isBusy(now)) {
            return;
        }

        int w = Math.max(screenW, screenH);
        int h = Math.min(screenW, screenH);

        if (d.tapPlayAgain) {
            dispatchUiButtonTap(d.playAgainX * w, d.playAgainY * h, w, h);
            return;
        }

        // Clean rapid single auto-tap when standing point-blank on a Power Cube box;
        // completion callback immediately schedules the next tap (~210ms cadence matching Shelly's max fire rate)
        if (d.spamAttack && !d.fireSuper && !d.tapGadget && !d.tapHyper && Math.hypot(d.moveX, d.moveY) <= 0.08f) {
            float ax = clamp(cfg.attackX * w, 24f, w - 24f);
            float ay = clamp(cfg.attackY * h, 24f, h - 24f);
            GestureDescription.Builder sb = new GestureDescription.Builder();
            addQuickTapStroke(sb, ax, ay, w, h, 0L);
            sendGesture(sb.build(), now, true);
            return;
        }

        boolean wantMove = Math.hypot(d.moveX, d.moveY) > 0.08f;
        boolean wantRightAction = d.tapHyper || d.tapGadget || d.fireSuper || d.fireAttack;
        if (!wantMove && !wantRightAction) {
            return;
        }

        GestureDescription.Builder builder = new GestureDescription.Builder();

        // Tiny 75ms micro-nudge inside bush to reset AFK timer without stepping out;
        // 210ms snappy hold in point-blank combat; 270ms agile hold; 460ms steady roam
        long moveDur = d.afkMicroNudge ? 75L : (d.closeCombatMove ? 210L : (d.longHoldMove ? 460L : 270L));
        int rimLoops = d.afkMicroNudge ? 2 : (d.closeCombatMove ? 10 : (d.longHoldMove ? 20 : 12));

        if (wantMove) {
            float cx = clamp(cfg.moveX * w, 24f, w - 24f);
            float cy = clamp(cfg.moveY * h, 24f, h - 24f);
            float rad = cfg.moveRadiusH * h * (d.afkMicroNudge ? 0.35f : 1.0f);
            float tx = clamp(cx + d.moveX * rad, 18f, w - 18f);
            float ty = clamp(cy + d.moveY * rad, 18f, h - 18f);

            float px = -d.moveY * 4.5f;
            float py = d.moveX * 4.5f;

            Path mp = new Path();
            mp.moveTo(cx, cy);
            mp.lineTo(tx, ty);
            for (int i = 0; i < rimLoops; i++) {
                float sign = (i % 2 == 0) ? 1f : -1f;
                mp.lineTo(clamp(tx + px * sign, 16f, w - 16f), clamp(ty + py * sign, 16f, h - 16f));
            }
            builder.addStroke(new GestureDescription.StrokeDescription(mp, 0L, moveDur));
        }

        if (d.tapHyper) {
            addQuickTapStroke(builder, d.hyperX * w, d.hyperY * h, w, h, wantMove ? 20L : 0L);
        } else if (d.tapGadget) {
            addQuickTapStroke(builder, d.gadgetX * w, d.gadgetY * h, w, h, wantMove ? 20L : 0L);
        } else if (d.fireSuper || d.fireAttack) {
            float ax = clamp((d.fireSuper ? d.superX : cfg.attackX) * w, 24f, w - 24f);
            float ay = clamp((d.fireSuper ? d.superY : cfg.attackY) * h, 24f, h - 24f);
            float arad = (d.fireSuper ? cfg.superRadiusH : cfg.attackRadiusH) * h;

            Path fp = new Path();
            fp.moveTo(ax, ay);
            long fireStart = wantMove ? 20L : 0L;
            long fireDur;
            if (d.autoTapAim) {
                fp.lineTo(ax + 3f, ay + 3f);
                fireDur = 65L;
            } else {
                float fx = clamp(ax + d.aimDx * arad, 18f, w - 18f);
                float fy = clamp(ay + d.aimDy * arad, 18f, h - 18f);
                fp.lineTo(fx, fy);
                fp.lineTo(clamp(fx + d.aimDx * 4f, 16f, w - 16f), clamp(fy + d.aimDy * 4f, 16f, h - 16f));
                fireDur = 95L;
            }
            builder.addStroke(new GestureDescription.StrokeDescription(fp, fireStart, fireDur));
        }

        sendGesture(builder.build(), now, false);
    }

    private void addQuickTapStroke(GestureDescription.Builder builder,
                                   float rawX, float rawY, int w, int h, long startMs) {
        float x = clamp(rawX, 18f, w - 18f);
        float y = clamp(rawY, 18f, h - 18f);
        Path p = new Path();
        p.moveTo(x, y);
        p.lineTo(x + 2.5f, y + 2.5f);
        builder.addStroke(new GestureDescription.StrokeDescription(p, startMs, 65L));
    }

    private void dispatchUiButtonTap(float rawX, float rawY, int w, int h) {
        float x = clamp(rawX, 18f, w - 18f);
        float y = clamp(rawY, 18f, h - 18f);
        Path p = new Path();
        p.moveTo(x, y);
        p.lineTo(x + 0.5f, y + 0.5f);
        GestureDescription.Builder b = new GestureDescription.Builder();
        b.addStroke(new GestureDescription.StrokeDescription(p, 0L, 85L));
        sendGesture(b.build(), SystemClock.uptimeMillis(), false);
    }

    private void sendGesture(GestureDescription gd, long now, boolean isSpamTap) {
        try {
            gestureInFlight = true;
            gestureStartMs = now;
            lastGestureWasSpamTap = isSpamTap;
            boolean accepted = dispatchGesture(gd, new GestureResultCallback() {
                @Override
                public void onCompleted(GestureDescription gestureDescription) {
                    gestureInFlight = false;
                    OverlayBotService.notifyGestureCompleted(lastGestureWasSpamTap);
                }

                @Override
                public void onCancelled(GestureDescription gestureDescription) {
                    gestureInFlight = false;
                    OverlayBotService.notifyGestureCompleted(false);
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
