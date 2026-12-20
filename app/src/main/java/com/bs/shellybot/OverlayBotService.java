package com.bs.shellybot;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.Point;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.Image;
import android.media.ImageReader;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Display;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.Surface;
import android.view.View;
import android.view.WindowManager;
import android.widget.CheckBox;
import android.widget.CompoundButton;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.nio.ByteBuffer;

public class OverlayBotService extends Service {

    public static final String ACTION_START_OVERLAY_ONLY = "com.bs.shellybot.START_OVERLAY_ONLY";
    public static final String ACTION_START_PROJECTION = "com.bs.shellybot.START_PROJECTION";
    public static final String ACTION_STOP_SERVICE = "com.bs.shellybot.STOP_SERVICE";
    public static final String EXTRA_RESULT_CODE = "result_code";
    public static final String EXTRA_RESULT_DATA = "result_data";

    private static final String CHANNEL_ID = "shelly_bot_bg";
    private static final int NOTIF_ID = 101;
    private static final int FGS_TYPE_SPECIAL_USE = 1 << 30;
    private static final long TICK_MS = 33L; // 30 Hz smooth vision & radar without starving ONNX CPU cores!

    private static volatile OverlayBotService instance;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private WindowManager windowManager;
    private DisplayManager displayManager;
    private WindowManager.LayoutParams overlayParams;
    private LinearLayout rootOverlay;
    private LinearLayout menuPanel;
    private RadarOverlayView radarView;
    private TextView pillPlayBtn;
    private TextView pillRecBtn;
    private TextView pillTitleTv;
    private TextView menuToggleBtn;
    private TextView menuRecordBtn;
    private TextView modeHintTv;
    private final TextView[] modeButtons = new TextView[BotConfig.Mode.values().length];
    private final int[] overlayLoc = new int[2];
    private boolean menuExpanded = false;

    private final ScreenRecorderHelper screenRecorder = new ScreenRecorderHelper();

    private MediaProjection mediaProjection;
    private volatile String lastProjectionError = "";
    private VirtualDisplay virtualDisplay;
    private ImageReader imageReader;
    private int capW = 0;
    private int capH = 0;
    private int[] frameBuffer;
    private int[] smallFrameBuffer;
    private int smallCapW = 0;
    private int smallCapH = 0;
    private ShellyVision.Observation lastVisionObs = null;
    private ShellyBrain.Decision lastDecision = null;
    private long lastVisionFrameMs = 0L;
    private long hzWindowStartMs = 0L;
    private int hzTickCount = 0;
    private int measuredLoopHz = 60;
    private int blindOverlayTicks = 0;
    private CheckBox hideGameSwitch;

    private final ShellyVision vision = new ShellyVision();
    private final PylaOnnxDetector pylaDetector = new PylaOnnxDetector();
    private final ShellyBrain brain = new ShellyBrain();
    private boolean loopRunning = false;

    private final Runnable botTickRunnable = new Runnable() {
        @Override
        public void run() {
            if (!loopRunning) return;
            try {
                runSingleTick();
            } catch (Throwable ignored) {
            }
            mainHandler.postDelayed(this, TICK_MS);
        }
    };

    public static boolean isRunning() {
        return instance != null;
    }

    public static boolean hasActiveProjection() {
        return instance != null && instance.mediaProjection != null;
    }

    public static void stopForSystemDialog(Context ctx) {
        BotConfig.get().botEnabled = false;
        final OverlayBotService svc = instance;
        if (svc != null) {
            Runnable r = new Runnable() {
                @Override
                public void run() {
                    svc.removeRadarOverlay();
                    svc.removeOverlay();
                    svc.stopSelf();
                }
            };
            if (Looper.myLooper() == Looper.getMainLooper()) {
                r.run();
            } else {
                svc.mainHandler.post(r);
            }
        } else if (ctx != null) {
            try {
                Intent stop = new Intent(ctx, OverlayBotService.class);
                stop.setAction(ACTION_STOP_SERVICE);
                ctx.stopService(stop);
            } catch (Throwable ignored) {
            }
        }
    }

    public static void notifyGestureCompleted(final boolean wasSpamTap) {
        final OverlayBotService svc = instance;
        if (svc == null || !svc.loopRunning) return;
        final long delay = wasSpamTap ? 135L : 1L;
        svc.mainHandler.post(new Runnable() {
            @Override
            public void run() {
                if (!svc.loopRunning) return;
                svc.mainHandler.removeCallbacks(svc.botTickRunnable);
                svc.mainHandler.postDelayed(svc.botTickRunnable, delay);
            }
        });
    }

    public static void notifyGameForegroundChanged(final boolean inGame) {
        final OverlayBotService svc = instance;
        if (svc != null) {
            svc.mainHandler.post(new Runnable() {
                @Override
                public void run() {
                    svc.updateOverlayVisibility();
                }
            });
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        BotConfig.get().load(this);
        windowManager = (WindowManager) getSystemService(Context.WINDOW_SERVICE);
        displayManager = (DisplayManager) getSystemService(Context.DISPLAY_SERVICE);
        startForegroundSafe(false);
        setupOverlayIfPermitted();
        syncRadarOverlay();
        pylaDetector.initAsync(this);
        loopRunning = true;
        mainHandler.postDelayed(botTickRunnable, TICK_MS);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        setupOverlayIfPermitted();
        if (intent != null) {
            String action = intent.getAction();
            if (ACTION_STOP_SERVICE.equals(action)) {
                BotConfig.get().botEnabled = false;
                stopSelf();
                return START_NOT_STICKY;
            }
            if (ACTION_START_PROJECTION.equals(action)) {
                int code = intent.getIntExtra(EXTRA_RESULT_CODE, 0);
                Intent data = intent.getParcelableExtra(EXTRA_RESULT_DATA);
                if (code != 0 && data != null) {
                    startForegroundSafe(true);
                    initMediaProjectionSafe(code, data);
                } else {
                    startForegroundSafe(false);
                }
            } else {
                startForegroundSafe(mediaProjection != null);
            }
        } else {
            startForegroundSafe(mediaProjection != null);
        }
        updateOverlayVisibility();
        syncRadarOverlay();
        refreshUiLabels();
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        loopRunning = false;
        mainHandler.removeCallbacksAndMessages(null);
        BotAccessibilityService acc = BotAccessibilityService.getInstance();
        if (acc != null) {
            acc.releaseMovementIfHeld();
        }
        releaseProjection();
        pylaDetector.close();
        removeRadarOverlay();
        removeOverlay();
        if (instance == this) {
            instance = null;
        }
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private void startForegroundSafe(boolean withMediaProjectionType) {
        try {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && nm != null) {
                NotificationChannel ch = new NotificationChannel(
                        CHANNEL_ID, "Shelly Bot Background", NotificationManager.IMPORTANCE_LOW);
                ch.setDescription("Фоновий сервіс меню бота Шеллі");
                nm.createNotificationChannel(ch);
            }

            Intent openIntent = new Intent(this, MainActivity.class);
            int piFlags = PendingIntent.FLAG_UPDATE_CURRENT
                    | (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M ? PendingIntent.FLAG_IMMUTABLE : 0);
            PendingIntent pi = PendingIntent.getActivity(this, 0, openIntent, piFlags);

            Notification.Builder nb = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                    ? new Notification.Builder(this, CHANNEL_ID)
                    : new Notification.Builder(this);

            Notification notif = nb
                    .setContentTitle("Shelly Bot v" + getAppVersionName() + " активний")
                    .setContentText("Про-Шеллі: Гаджет, Гіперзаряд, Кайт і Ульта")
                    .setSmallIcon(android.R.drawable.ic_media_play)
                    .setContentIntent(pi)
                    .setOngoing(true)
                    .build();

            if (Build.VERSION.SDK_INT >= 34) {
                int type = withMediaProjectionType
                        ? ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
                        : FGS_TYPE_SPECIAL_USE;
                startForeground(NOTIF_ID, notif, type);
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                if (withMediaProjectionType) {
                    startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
                } else {
                    startForeground(NOTIF_ID, notif);
                }
            } else {
                startForeground(NOTIF_ID, notif);
            }
        } catch (Throwable t) {
            if (withMediaProjectionType) {
                lastProjectionError = "FGS: " + t.getClass().getSimpleName() + ": " + t.getMessage();
            }
            try {
                Notification notif = (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                        ? new Notification.Builder(this, CHANNEL_ID)
                        : new Notification.Builder(this))
                        .setContentTitle("Shelly Bot")
                        .setSmallIcon(android.R.drawable.ic_media_play)
                        .build();
                startForeground(NOTIF_ID, notif);
            } catch (Throwable ignored2) {
            }
        }
    }

    private void initMediaProjectionSafe(int resultCode, Intent resultData) {
        try {
            releaseProjection();
            MediaProjectionManager mpm = (MediaProjectionManager) getSystemService(Context.MEDIA_PROJECTION_SERVICE);
            if (mpm == null) return;
            mediaProjection = mpm.getMediaProjection(resultCode, resultData);
            if (mediaProjection == null) return;

            lastProjectionError = "";
            mediaProjection.registerCallback(new MediaProjection.Callback() {
                @Override
                public void onStop() {
                    mainHandler.post(new Runnable() {
                        @Override
                        public void run() {
                            lastProjectionError = "Зупинено системою (onStop)";
                            releaseProjection();
                            refreshUiLabels();
                        }
                    });
                }
            }, mainHandler);

            int[] size = getTrueDisplaySizeAndDpi();
            ensureCaptureSurface(size[0], size[1], size[2]);
        } catch (Throwable t) {
            lastProjectionError = t.getClass().getSimpleName() + ": " + t.getMessage();
            releaseProjection();
            Toast.makeText(this, "Помилка захоплення: " + lastProjectionError, Toast.LENGTH_LONG).show();
        }
    }

    private void ensureCaptureSurface(int realW, int realH, int dpi) {
        if (mediaProjection == null || realW < 100 || realH < 100) return;
        if (screenRecorder.isRecording()) return;
        int targetW;
        int targetH;
        // Capture at native 640px width for crisp PylaAI ONNX detection (tiny dropped green power_cubes!),
        // while ShellyVision fast pixel HUD scanner uses a 2x2-downsampled 320px buffer.
        if (realW >= realH) {
            targetW = 640;
            targetH = Math.max(192, (int) Math.round(640.0 * realH / realW));
        } else {
            targetH = 640;
            targetW = Math.max(192, (int) Math.round(640.0 * realW / realH));
        }
        targetW &= ~3;
        targetH &= ~3;

        if (imageReader != null && virtualDisplay != null && targetW == capW && targetH == capH) {
            return;
        }

        try {
            ImageReader oldReader = imageReader;
            ImageReader newReader = ImageReader.newInstance(targetW, targetH, PixelFormat.RGBA_8888, 2);
            capW = targetW;
            capH = targetH;
            frameBuffer = new int[capW * capH];
            smallCapW = capW >> 1;
            smallCapH = capH >> 1;
            smallFrameBuffer = new int[smallCapW * smallCapH];
            imageReader = newReader;

            if (virtualDisplay == null) {
                virtualDisplay = mediaProjection.createVirtualDisplay(
                        "ShellyBotVision",
                        capW, capH, dpi,
                        DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                        newReader.getSurface(),
                        null, mainHandler);
            } else {
                virtualDisplay.resize(capW, capH, dpi);
                virtualDisplay.setSurface(newReader.getSurface());
            }

            if (oldReader != null) {
                try {
                    oldReader.close();
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable t) {
            lastProjectionError = "Surface: " + t.getClass().getSimpleName() + ": " + t.getMessage();
            releaseProjection();
            Toast.makeText(this, "Помилка екрана: " + lastProjectionError, Toast.LENGTH_LONG).show();
        }
    }

    private static void downsample2x(int[] src, int sw, int sh, int[] dst, int dw, int dh) {
        if (src == null || dst == null) return;
        for (int y = 0; y < dh; y++) {
            int sRow = (y << 1) * sw;
            int dRow = y * dw;
            for (int x = 0; x < dw; x++) {
                dst[dRow + x] = src[sRow + (x << 1)];
            }
        }
    }

    private void releaseProjection() {
        if (screenRecorder.isRecording()) {
            screenRecorder.stop(this);
        }
        if (virtualDisplay != null) {
            try { virtualDisplay.release(); } catch (Throwable ignored) {}
            virtualDisplay = null;
        }
        if (imageReader != null) {
            try { imageReader.close(); } catch (Throwable ignored) {}
            imageReader = null;
        }
        if (mediaProjection != null) {
            try { mediaProjection.stop(); } catch (Throwable ignored) {}
            mediaProjection = null;
        }
        capW = 0;
        capH = 0;
        lastVisionObs = null;
    }

    private void runSingleTick() {
        BotConfig cfg = BotConfig.get();
        updateOverlayVisibility();
        syncRadarOverlay();

        boolean allowedOnScreen = !cfg.onlyShowInGame || BotAccessibilityService.isGameInForeground();
        BotAccessibilityService acc = BotAccessibilityService.getInstance();

        boolean wantPassiveRadar = !cfg.botEnabled && (cfg.showRadar || cfg.hideGameBotView)
                && mediaProjection != null && allowedOnScreen && !menuExpanded;

        if ((!cfg.botEnabled && !wantPassiveRadar) || !allowedOnScreen || menuExpanded) {
            if (acc != null) {
                acc.releaseMovementIfHeld();
            }
            if (radarView != null) {
                radarView.updateTelemetry(null, null, pylaDetector.getStatusText(), false);
            }
            if (menuExpanded && cfg.botEnabled) {
                cfg.liveStatus = "Меню (пауза)";
            } else if (!cfg.botEnabled) {
                cfg.liveStatus = "Готова";
            } else {
                cfg.liveStatus = "Чекаю гру";
            }
            refreshUiLabels();
            return;
        }

        if (cfg.botEnabled && acc == null) {
            cfg.liveStatus = "Увімкни Спецможливості!";
            refreshUiLabels();
            return;
        }

        long now = SystemClock.uptimeMillis();
        if (hzWindowStartMs == 0L) hzWindowStartMs = now;
        hzTickCount++;
        if (now - hzWindowStartMs >= 1000L) {
            measuredLoopHz = (int) Math.min(60, Math.round(hzTickCount * 1000.0 / Math.max(1L, now - hzWindowStartMs)));
            hzWindowStartMs = now;
            hzTickCount = 0;
        }

        int[] size = getTrueDisplaySizeAndDpi();
        int realW = size[0];
        int realH = size[1];
        int dpi = size[2];

        updateOverlayBounds(cfg, realW, realH);

        // 60 Hz continuous vision & radar: ALWAYS grab frames & feed PylaAI even while joystick gesture is held!
        ShellyVision.Observation obs = null;
        if (mediaProjection != null) {
            ensureCaptureSurface(realW, realH, dpi);
            if (readLatestFrame()) {
                // Auto-safety: if user chose "Whole screen" instead of "Single app -> Brawl Stars",
                // our opaque Bot-Vision screen would blind MediaProjection — detect & disable it automatically!
                if (cfg.hideGameBotView && ShellyVision.isBotVisionOverlayBlindingCapture(frameBuffer, capW, capH)) {
                    blindOverlayTicks++;
                    if (blindOverlayTicks >= 3) {
                        cfg.hideGameBotView = false;
                        cfg.save(this);
                        blindOverlayTicks = 0;
                        if (hideGameSwitch != null) hideGameSwitch.setChecked(false);
                        syncRadarOverlay();
                        Toast.makeText(this,
                                "Обери «Один додаток → Brawl Stars» у дозволі екрана, щоб ховати гру без осліплення бота!",
                                Toast.LENGTH_LONG).show();
                    }
                } else {
                    blindOverlayTicks = 0;
                }
                pylaDetector.submitFrameAsync(frameBuffer, capW, capH, now);
                downsample2x(frameBuffer, capW, capH, smallFrameBuffer, smallCapW, smallCapH);
                vision.recordFrameClock(now);
                obs = vision.analyze(smallFrameBuffer, smallCapW, smallCapH, cfg);
                if (obs.inMatch) {
                    vision.applyPylaResult(obs, pylaDetector.getLatestFreshResult(now));
                }
                lastVisionObs = obs;
                lastVisionFrameMs = now;
            } else if (lastVisionObs != null
                    && ((now - lastVisionFrameMs) < 3500L || lastVisionObs.hasLobbyPlayBtn || lastVisionObs.hasExitBtn)) {
                obs = lastVisionObs;
                if (obs.inMatch) {
                    vision.applyPylaResult(obs, pylaDetector.getLatestFreshResult(now));
                }
            }
        }

        if (obs == null) {
            obs = new ShellyVision.Observation();
            obs.blindFallback = true;
            obs.inMatch = true;
        }

        String hudStatus = pylaDetector.getStatusText() + " | " + measuredLoopHz + " Гц";

        // While 85-105ms continuous joystick segment is in flight, repaint radar at 60 Hz without burning brain cooldowns!
        if (cfg.botEnabled && acc != null && acc.isBusy(now)) {
            if (radarView != null) {
                radarView.updateTelemetry(obs, lastDecision, hudStatus, true, realW, realH);
            }
            return;
        }

        float aspect = Math.max(realW, realH) / (float) Math.max(1, Math.min(realW, realH));
        if (!cfg.botEnabled) {
            // Passive radar mode: temporarily preview what brain & A* see without touching joysticks!
            cfg.botEnabled = true;
            ShellyBrain.Decision preview = brain.decide(obs, cfg, aspect, now);
            cfg.botEnabled = false;
            lastDecision = preview;
            cfg.liveStatus = "Готова (Радар)";
            if (radarView != null) {
                radarView.updateTelemetry(obs, preview, hudStatus, false, realW, realH);
            }
            refreshUiLabels();
            return;
        }

        ShellyBrain.Decision decision = brain.decide(obs, cfg, aspect, now);
        lastDecision = decision;
        cfg.liveStatus = decision.status;

        if (radarView != null) {
            radarView.updateTelemetry(obs, decision, hudStatus, true, realW, realH);
        }

        acc.applyDecision(decision, realW, realH, cfg);
        refreshUiLabels();
    }

    private boolean readLatestFrame() {
        if (frameBuffer != null && screenRecorder.isRecording()
                && screenRecorder.copyLatestVisionFrame(frameBuffer, capW, capH)) {
            return true;
        }
        if (imageReader == null || frameBuffer == null) return false;
        Image img = null;
        try {
            img = imageReader.acquireLatestImage();
            if (img == null) return false;
            Image.Plane[] planes = img.getPlanes();
            if (planes == null || planes.length == 0) return false;

            ByteBuffer buf = planes[0].getBuffer();
            int pixelStride = planes[0].getPixelStride();
            int rowStride = planes[0].getRowStride();
            int w = img.getWidth();
            int h = img.getHeight();
            if (w != capW || h != capH) return false;

            int cap = buf.capacity();
            for (int y = 0; y < h; y++) {
                int rowStart = y * rowStride;
                int dstRow = y * w;
                for (int x = 0; x < w; x++) {
                    int off = rowStart + x * pixelStride;
                    if (off + 2 >= cap) break;
                    int r = buf.get(off) & 0xFF;
                    int g = buf.get(off + 1) & 0xFF;
                    int b = buf.get(off + 2) & 0xFF;
                    frameBuffer[dstRow + x] = 0xFF000000 | (r << 16) | (g << 8) | b;
                }
            }
            return true;
        } catch (Throwable ignored) {
            return false;
        } finally {
            if (img != null) {
                try { img.close(); } catch (Throwable ignored) {}
            }
        }
    }

    private int[] getTrueDisplaySizeAndDpi() {
        Display disp = displayManager != null ? displayManager.getDisplay(Display.DEFAULT_DISPLAY) : null;
        if (disp == null && windowManager != null) {
            disp = windowManager.getDefaultDisplay();
        }
        DisplayMetrics dm = getResources().getDisplayMetrics();
        int w = dm.widthPixels;
        int h = dm.heightPixels;
        int dpi = dm.densityDpi;
        if (disp != null) {
            Point pt = new Point();
            disp.getRealSize(pt);
            DisplayMetrics rdm = new DisplayMetrics();
            disp.getRealMetrics(rdm);
            dpi = rdm.densityDpi;
            int rot = disp.getRotation();
            boolean landscape = (rot == Surface.ROTATION_90 || rot == Surface.ROTATION_270);
            if (landscape) {
                w = Math.max(pt.x, pt.y);
                h = Math.min(pt.x, pt.y);
            } else {
                w = Math.min(pt.x, pt.y);
                h = Math.max(pt.x, pt.y);
            }
        }
        return new int[]{w, h, dpi};
    }

    private boolean canDrawOverlays() {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(this);
    }

    private void syncRadarOverlay() {
        BotConfig cfg = BotConfig.get();
        boolean wantRadar = (cfg.showRadar || cfg.hideGameBotView) && canDrawOverlays()
                && (!cfg.onlyShowInGame || BotAccessibilityService.isGameInForeground());
        if (wantRadar && radarView == null && windowManager != null) {
            int overlayType = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                    ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                    : WindowManager.LayoutParams.TYPE_PHONE;
            WindowManager.LayoutParams rlp = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.MATCH_PARENT,
                    overlayType,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                            | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                    PixelFormat.TRANSLUCENT);
        if (Build.VERSION.SDK_INT >= 30) {
            rlp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            rlp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        }
            RadarOverlayView rv = new RadarOverlayView(this);
            try {
                windowManager.addView(rv, rlp);
                radarView = rv;
            } catch (Throwable ignored) {
            }
        } else if (!wantRadar && radarView != null) {
            removeRadarOverlay();
        }
    }

    private void removeRadarOverlay() {
        BotConfig cfg = BotConfig.get();
        cfg.radarHudNx0 = -1f;
        cfg.radarHudNy0 = -1f;
        cfg.radarHudNx1 = -1f;
        cfg.radarHudNy1 = -1f;
        if (radarView != null && windowManager != null) {
            try { windowManager.removeView(radarView); } catch (Throwable ignored) {}
            radarView = null;
        }
    }

    private void setupOverlayIfPermitted() {
        if (rootOverlay != null || !canDrawOverlays() || windowManager == null) {
            return;
        }

        int overlayType = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                : WindowManager.LayoutParams.TYPE_PHONE;

        overlayParams = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                overlayType,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT);
        overlayParams.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
        overlayParams.x = 0;
        overlayParams.y = dp(6);

        rootOverlay = new LinearLayout(this);
        rootOverlay.setOrientation(LinearLayout.VERTICAL);
        rootOverlay.setGravity(Gravity.CENTER_HORIZONTAL);

        LinearLayout topPill = new LinearLayout(this);
        topPill.setOrientation(LinearLayout.HORIZONTAL);
        topPill.setGravity(Gravity.CENTER_VERTICAL);
        topPill.setBackground(roundRect(0xE61A162B, 0xFF9C4DFF, dp(1), dp(20)));
        topPill.setPadding(dp(10), dp(5), dp(10), dp(5));

        pillPlayBtn = new TextView(this);
        pillPlayBtn.setSingleLine(true);
        pillPlayBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        pillPlayBtn.setTypeface(Typeface.DEFAULT_BOLD);
        pillPlayBtn.setTextColor(Color.WHITE);
        pillPlayBtn.setPadding(dp(10), dp(4), dp(10), dp(4));
        pillPlayBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                BotConfig cfg = BotConfig.get();
                cfg.botEnabled = !cfg.botEnabled;
                if (cfg.botEnabled && menuExpanded) {
                    menuExpanded = false;
                    menuPanel.setVisibility(View.GONE);
                }
                refreshUiLabels();
            }
        });

        pillTitleTv = new TextView(this);
        pillTitleTv.setSingleLine(true);
        pillTitleTv.setEllipsize(android.text.TextUtils.TruncateAt.END);
        pillTitleTv.setMaxWidth(dp(185));
        pillTitleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        pillTitleTv.setTypeface(Typeface.DEFAULT_BOLD);
        pillTitleTv.setTextColor(0xFFEDE7F6);
        pillTitleTv.setPadding(dp(8), dp(2), dp(6), dp(2));

        TextView gearTv = new TextView(this);
        gearTv.setSingleLine(true);
        gearTv.setText("⚙ Меню");
        gearTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        gearTv.setTypeface(Typeface.DEFAULT_BOLD);
        gearTv.setTextColor(0xFFFFD54F);
        gearTv.setPadding(dp(6), dp(2), dp(4), dp(2));

        View.OnTouchListener dragOrToggleMenu = new View.OnTouchListener() {
            private int startParamX;
            private int startParamY;
            private float downRawX;
            private float downRawY;
            private boolean dragged;

            @Override
            public boolean onTouch(View v, MotionEvent event) {
                switch (event.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        startParamX = overlayParams.x;
                        startParamY = overlayParams.y;
                        downRawX = event.getRawX();
                        downRawY = event.getRawY();
                        dragged = false;
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        int dx = Math.round(event.getRawX() - downRawX);
                        int dy = Math.round(event.getRawY() - downRawY);
                        if (Math.abs(dx) > dp(6) || Math.abs(dy) > dp(6)) {
                            dragged = true;
                        }
                        if (dragged && rootOverlay != null) {
                            overlayParams.x = startParamX + dx;
                            overlayParams.y = Math.max(0, startParamY + dy);
                            try { windowManager.updateViewLayout(rootOverlay, overlayParams); } catch (Throwable ignored) {}
                        }
                        return true;
                    case MotionEvent.ACTION_UP:
                        if (!dragged) {
                            menuExpanded = !menuExpanded;
                            menuPanel.setVisibility(menuExpanded ? View.VISIBLE : View.GONE);
                            refreshUiLabels();
                        }
                        return true;
                }
                return false;
            }
        };
        pillTitleTv.setOnTouchListener(dragOrToggleMenu);
        gearTv.setOnTouchListener(dragOrToggleMenu);

        topPill.addView(pillPlayBtn);

        pillRecBtn = new TextView(this);
        pillRecBtn.setSingleLine(true);
        pillRecBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        pillRecBtn.setTypeface(Typeface.DEFAULT_BOLD);
        pillRecBtn.setTextColor(Color.WHITE);
        pillRecBtn.setPadding(dp(8), dp(4), dp(8), dp(4));
        pillRecBtn.setVisibility(View.GONE);
        pillRecBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                toggleScreenRecording();
            }
        });
        LinearLayout.LayoutParams recPillLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        recPillLp.leftMargin = dp(6);
        topPill.addView(pillRecBtn, recPillLp);

        topPill.addView(pillTitleTv);
        topPill.addView(gearTv);
        rootOverlay.addView(topPill);

        menuPanel = buildMenuPanel();
        menuPanel.setVisibility(View.GONE);
        LinearLayout.LayoutParams menuLp = new LinearLayout.LayoutParams(dp(305), WindowManager.LayoutParams.WRAP_CONTENT);
        menuLp.topMargin = dp(6);
        rootOverlay.addView(menuPanel, menuLp);

        try {
            windowManager.addView(rootOverlay, overlayParams);
        } catch (Throwable ignored) {
            rootOverlay = null;
            return;
        }
        updateOverlayVisibility();
        refreshUiLabels();
    }

    private LinearLayout buildMenuPanel() {
        final BotConfig cfg = BotConfig.get();

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(roundRect(0xF2161324, 0xFF7E57C2, dp(1), dp(14)));
        card.setPadding(dp(12), dp(10), dp(12), dp(10));

        TextView header = new TextView(this);
        header.setText("🟣 Shelly Bot PRO v" + getAppVersionName() + " (Шеллі 3 Прайм)");
        header.setTextColor(0xFFFFD54F);
        header.setTypeface(Typeface.DEFAULT_BOLD);
        header.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        card.addView(header);

        ScrollView scroll = new ScrollView(this);
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);

        menuToggleBtn = new TextView(this);
        menuToggleBtn.setGravity(Gravity.CENTER);
        menuToggleBtn.setTypeface(Typeface.DEFAULT_BOLD);
        menuToggleBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        menuToggleBtn.setTextColor(Color.WHITE);
        menuToggleBtn.setPadding(dp(10), dp(8), dp(10), dp(8));
        LinearLayout.LayoutParams toggleLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        toggleLp.topMargin = dp(8);
        toggleLp.bottomMargin = dp(8);
        menuToggleBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                cfg.botEnabled = !cfg.botEnabled;
                if (cfg.botEnabled) {
                    menuExpanded = false;
                    menuPanel.setVisibility(View.GONE);
                }
                refreshUiLabels();
            }
        });
        body.addView(menuToggleBtn, toggleLp);

        TextView modeLabel = new TextView(this);
        modeLabel.setText("Стиль гри на Шеллі:");
        modeLabel.setTextColor(0xFFB39DDB);
        modeLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        modeLabel.setTypeface(Typeface.DEFAULT_BOLD);
        body.addView(modeLabel);

        final BotConfig.Mode[] modes = BotConfig.Mode.values();
        for (int i = 0; i < modes.length; i++) {
            final BotConfig.Mode m = modes[i];
            TextView mb = new TextView(this);
            mb.setText(m.title);
            mb.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            mb.setTypeface(Typeface.DEFAULT_BOLD);
            mb.setPadding(dp(10), dp(6), dp(10), dp(6));
            LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            mlp.topMargin = dp(4);
            mb.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    cfg.mode = m;
                    cfg.save(OverlayBotService.this);
                    refreshUiLabels();
                }
            });
            modeButtons[i] = mb;
            body.addView(mb, mlp);
        }

        modeHintTv = new TextView(this);
        modeHintTv.setTextColor(0xFFCFD8DC);
        modeHintTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        modeHintTv.setPadding(dp(2), dp(5), dp(2), dp(6));
        body.addView(modeHintTv);

        body.addView(makeSwitch("🟢 Авто-Гаджет Шеллі", cfg.autoGadget,
                new CompoundButton.OnCheckedChangeListener() {
                    @Override
                    public void onCheckedChanged(CompoundButton b, boolean checked) {
                        cfg.autoGadget = checked;
                        cfg.save(OverlayBotService.this);
                    }
                }));

        body.addView(makeSwitch("🟣 Авто-Гіперзаряд Шеллі", cfg.autoHyper,
                new CompoundButton.OnCheckedChangeListener() {
                    @Override
                    public void onCheckedChanged(CompoundButton b, boolean checked) {
                        cfg.autoHyper = checked;
                        cfg.save(OverlayBotService.this);
                    }
                }));

        body.addView(makeSwitch("⚡ Авто-Ульта Шеллі (ланцюг)", cfg.autoSuper,
                new CompoundButton.OnCheckedChangeListener() {
                    @Override
                    public void onCheckedChanged(CompoundButton b, boolean checked) {
                        cfg.autoSuper = checked;
                        cfg.save(OverlayBotService.this);
                    }
                }));

        body.addView(makeSwitch("🔄 Авто-нова гра (Фарм кубків)", cfg.autoPlayAgain,
                new CompoundButton.OnCheckedChangeListener() {
                    @Override
                    public void onCheckedChanged(CompoundButton b, boolean checked) {
                        cfg.autoPlayAgain = checked;
                        cfg.save(OverlayBotService.this);
                    }
                }));

        body.addView(makeSwitch("👁 Радар зору + A* шлях + ASCII-карта", cfg.showRadar,
                new CompoundButton.OnCheckedChangeListener() {
                    @Override
                    public void onCheckedChanged(CompoundButton b, boolean checked) {
                        cfg.showRadar = checked;
                        cfg.save(OverlayBotService.this);
                        syncRadarOverlay();
                    }
                }));

        hideGameSwitch = makeSwitch("🕶 Сховати гру (Екран зору бота)", cfg.hideGameBotView,
                new CompoundButton.OnCheckedChangeListener() {
                    @Override
                    public void onCheckedChanged(CompoundButton b, boolean checked) {
                        cfg.hideGameBotView = checked;
                        blindOverlayTicks = 0;
                        cfg.save(OverlayBotService.this);
                        syncRadarOverlay();
                        if (checked) {
                            Toast.makeText(OverlayBotService.this,
                                    "Режим «Очима бота» увімкнено (для гри обери «Один додаток → Brawl Stars»)",
                                    Toast.LENGTH_SHORT).show();
                        }
                    }
                });
        body.addView(hideGameSwitch);

        body.addView(makeSwitch("🗺 Показувати текстову ASCII-карту", cfg.showAsciiMap,
                new CompoundButton.OnCheckedChangeListener() {
                    @Override
                    public void onCheckedChanged(CompoundButton b, boolean checked) {
                        cfg.showAsciiMap = checked;
                        cfg.save(OverlayBotService.this);
                    }
                }));

        body.addView(makeSwitch("Інтенсивне ухиляння від куль", cfg.highDodge,
                new CompoundButton.OnCheckedChangeListener() {
                    @Override
                    public void onCheckedChanged(CompoundButton b, boolean checked) {
                        cfg.highDodge = checked;
                        cfg.save(OverlayBotService.this);
                    }
                }));

        body.addView(makeSwitch("Свайп-приціл на середній дист.", cfg.aimSwipe,
                new CompoundButton.OnCheckedChangeListener() {
                    @Override
                    public void onCheckedChanged(CompoundButton b, boolean checked) {
                        cfg.aimSwipe = checked;
                        cfg.save(OverlayBotService.this);
                    }
                }));

        menuRecordBtn = new TextView(this);
        menuRecordBtn.setGravity(Gravity.CENTER);
        menuRecordBtn.setTypeface(Typeface.DEFAULT_BOLD);
        menuRecordBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        menuRecordBtn.setTextColor(Color.WHITE);
        menuRecordBtn.setPadding(dp(10), dp(8), dp(10), dp(8));
        LinearLayout.LayoutParams recLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        recLp.topMargin = dp(8);
        menuRecordBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                toggleScreenRecording();
            }
        });
        body.addView(menuRecordBtn, recLp);

        TextView closeBtn = new TextView(this);
        closeBtn.setText("✕ Закрити меню");
        closeBtn.setGravity(Gravity.CENTER);
        closeBtn.setTextColor(0xFFE0E0E0);
        closeBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        closeBtn.setBackground(roundRect(0xFF2B2640, 0xFF5E35B1, dp(1), dp(8)));
        closeBtn.setPadding(dp(8), dp(6), dp(8), dp(6));
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        clp.topMargin = dp(8);
        closeBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                menuExpanded = false;
                menuPanel.setVisibility(View.GONE);
                refreshUiLabels();
            }
        });
        body.addView(closeBtn, clp);

        TextView stopSvcBtn = new TextView(this);
        stopSvcBtn.setText("⏹ Вимкнути меню (з фону)");
        stopSvcBtn.setGravity(Gravity.CENTER);
        stopSvcBtn.setTypeface(Typeface.DEFAULT_BOLD);
        stopSvcBtn.setTextColor(Color.WHITE);
        stopSvcBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        stopSvcBtn.setBackground(roundRect(0xFFB71C1C, 0xFFFF5252, dp(1), dp(8)));
        stopSvcBtn.setPadding(dp(8), dp(7), dp(8), dp(7));
        LinearLayout.LayoutParams stopLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        stopLp.topMargin = dp(6);
        stopSvcBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                cfg.botEnabled = false;
                menuExpanded = false;
                stopSelf();
            }
        });
        body.addView(stopSvcBtn, stopLp);

        scroll.addView(body);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(290));
        card.addView(scroll, slp);
        return card;
    }

    private CheckBox makeSwitch(String label, boolean initial, CompoundButton.OnCheckedChangeListener listener) {
        CheckBox cb = new CheckBox(this);
        cb.setText(label);
        cb.setTextColor(0xFFEDE7F6);
        cb.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        cb.setChecked(initial);
        cb.setOnCheckedChangeListener(listener);
        return cb;
    }

    private void updateOverlayVisibility() {
        if (rootOverlay == null) {
            setupOverlayIfPermitted();
            if (rootOverlay == null) return;
        }
        BotConfig cfg = BotConfig.get();
        boolean visible = !cfg.onlyShowInGame || BotAccessibilityService.isGameInForeground();
        int targetVis = visible ? View.VISIBLE : View.GONE;
        if (rootOverlay.getVisibility() != targetVis) {
            if (!visible) {
                menuExpanded = false;
                if (menuPanel != null) menuPanel.setVisibility(View.GONE);
            }
            rootOverlay.setVisibility(targetVis);
        }
    }

    private void toggleScreenRecording() {
        if (screenRecorder.isRecording()) {
            try {
                if (virtualDisplay != null) virtualDisplay.setSurface(null);
            } catch (Throwable ignored) {
            }
            String saved = screenRecorder.stop(this);
            int[] sz = getTrueDisplaySizeAndDpi();
            if (virtualDisplay != null && imageReader != null && capW >= 100 && capH >= 96) {
                try {
                    virtualDisplay.resize(capW, capH, sz[2]);
                    virtualDisplay.setSurface(imageReader.getSurface());
                } catch (Throwable ignored) {
                }
            }
            Toast.makeText(this, "Відео збережено: " + saved, Toast.LENGTH_LONG).show();
            refreshUiLabels();
            return;
        }
        if (mediaProjection == null) {
            String msg = lastProjectionError.isEmpty()
                    ? "Відкрий Shelly Bot → «Запустити з розумним зором екрана» (1 дозвіл для бота і запису)"
                    : "Немає захоплення: " + lastProjectionError;
            Toast.makeText(this, msg, Toast.LENGTH_LONG).show();
            return;
        }
        int[] size = getTrueDisplaySizeAndDpi();
        ensureCaptureSurface(size[0], size[1], size[2]);
        if (virtualDisplay == null || imageReader == null) {
            Toast.makeText(this, "Помилка: VirtualDisplay не готовий", Toast.LENGTH_LONG).show();
            return;
        }
        int rawW = Math.max(size[0], size[1]);
        int rawH = Math.min(size[0], size[1]);
        int recW = Math.min(1280, rawW) & ~15;
        int recH = Math.max(288, (int) Math.round((double) recW * rawH / rawW)) & ~15;

        // Detach VirtualDisplay from ImageReader BEFORE EGL attaches to it (BufferQueue allows 1 producer)
        try {
            virtualDisplay.setSurface(null);
        } catch (Throwable ignored) {
        }

        // GPU fan-out on the single existing VirtualDisplay (1280px, 24fps H.264 + live bot vision)
        String err = screenRecorder.start(this, recW, recH, imageReader.getSurface(), capW, capH);
        if (err != null) {
            try {
                virtualDisplay.resize(capW, capH, size[2]);
                virtualDisplay.setSurface(imageReader.getSurface());
            } catch (Throwable ignored) {
            }
            Toast.makeText(this, err, Toast.LENGTH_LONG).show();
        } else {
            try {
                virtualDisplay.resize(recW, recH, size[2]);
                virtualDisplay.setSurface(screenRecorder.getInputSurface());
            } catch (Throwable t) {
                screenRecorder.stop(this);
                try {
                    virtualDisplay.resize(capW, capH, size[2]);
                    virtualDisplay.setSurface(imageReader.getSurface());
                } catch (Throwable ignored) {
                }
                Toast.makeText(this, "Помилка resize: " + t.getMessage(), Toast.LENGTH_LONG).show();
                refreshUiLabels();
                return;
            }
            menuExpanded = false;
            if (menuPanel != null) menuPanel.setVisibility(View.GONE);
            Toast.makeText(this, "🔴 Запис " + recW + "x" + recH + " @ 24fps + зір активний", Toast.LENGTH_SHORT).show();
        }
        refreshUiLabels();
    }

    private void refreshUiLabels() {
        if (rootOverlay == null) return;
        BotConfig cfg = BotConfig.get();
        boolean rec = screenRecorder.isRecording();

        if (pillPlayBtn != null) {
            pillPlayBtn.setText(cfg.botEnabled ? "⏹ СТОП" : "▶ СТАРТ");
            pillPlayBtn.setBackground(roundRect(
                    cfg.botEnabled ? 0xFFC62828 : 0xFF2E7D32,
                    cfg.botEnabled ? 0xFFFF8A80 : 0xFF69F0AE,
                    dp(1), dp(12)));
        }
        if (pillRecBtn != null) {
            pillRecBtn.setVisibility(rec ? View.VISIBLE : View.GONE);
            if (rec) {
                int sec = screenRecorder.getElapsedSeconds();
                pillRecBtn.setText(String.format(java.util.Locale.US, "🔴 %02d:%02d", sec / 60, sec % 60));
                pillRecBtn.setBackground(roundRect(0xFFB71C1C, 0xFFFF8A80, dp(1), dp(12)));
            }
        }
        if (menuRecordBtn != null) {
            if (rec) {
                int sec = screenRecorder.getElapsedSeconds();
                menuRecordBtn.setText(String.format(java.util.Locale.US, "⏹ Зупинити зйомку (%02d:%02d)", sec / 60, sec % 60));
                menuRecordBtn.setBackground(roundRect(0xFFC62828, 0xFFFF8A80, dp(1), dp(8)));
            } else {
                menuRecordBtn.setText("🎥 Зйомка екрану (MP4 у Галерею)");
                menuRecordBtn.setBackground(roundRect(0xFF1565C0, 0xFF64B5F6, dp(1), dp(8)));
            }
        }
        if (pillTitleTv != null) {
            pillTitleTv.setText("Шеллі v" + getAppVersionName() + " • " + cfg.liveStatus);
        }
        if (menuToggleBtn != null) {
            menuToggleBtn.setText(cfg.botEnabled ? "⏹ ЗУПИНИТИ БОТА" : "▶ ЗАПУСТИТИ ПРО-ШЕЛЛІ");
            menuToggleBtn.setBackground(roundRect(
                    cfg.botEnabled ? 0xFFC62828 : 0xFF2E7D32,
                    cfg.botEnabled ? 0xFFFF8A80 : 0xFF69F0AE,
                    dp(1), dp(10)));
        }
        if (modeHintTv != null) {
            modeHintTv.setText("Тактика: " + cfg.mode.hint);
        }
        BotConfig.Mode[] modes = BotConfig.Mode.values();
        for (int i = 0; i < modes.length; i++) {
            TextView mb = modeButtons[i];
            if (mb == null) continue;
            boolean sel = cfg.mode == modes[i];
            mb.setTextColor(sel ? 0xFF1A162B : 0xFFEDE7F6);
            mb.setBackground(roundRect(
                    sel ? 0xFFFFD54F : 0xFF26203B,
                    sel ? 0xFFFFF59D : 0xFF512DA8,
                    dp(1), dp(8)));
        }
    }

    private void updateOverlayBounds(BotConfig cfg, int realW, int realH) {
        if (rootOverlay != null && rootOverlay.getVisibility() == View.VISIBLE
                && rootOverlay.getWidth() > 0 && realW > 100 && realH > 100) {
            int w = Math.max(realW, realH);
            int h = Math.min(realW, realH);
            try {
                rootOverlay.getLocationOnScreen(overlayLoc);
                cfg.overlayNx0 = (overlayLoc[0] / (float) w) - 0.01f;
                cfg.overlayNy0 = (overlayLoc[1] / (float) h) - 0.01f;
                cfg.overlayNx1 = ((overlayLoc[0] + rootOverlay.getWidth()) / (float) w) + 0.01f;
                cfg.overlayNy1 = ((overlayLoc[1] + rootOverlay.getHeight()) / (float) h) + 0.01f;
                return;
            } catch (Throwable ignored) {
            }
        }
        cfg.overlayNx0 = -1f;
    }

    private void removeOverlay() {
        if (rootOverlay != null && windowManager != null) {
            try { windowManager.removeView(rootOverlay); } catch (Throwable ignored) {}
            rootOverlay = null;
        }
    }

    private GradientDrawable roundRect(int fillColor, int strokeColor, int strokePx, int radiusPx) {
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(fillColor);
        gd.setCornerRadius(radiusPx);
        gd.setStroke(strokePx, strokeColor);
        return gd;
    }

    private String getAppVersionName() {
        try {
            android.content.pm.PackageInfo pi = getPackageManager().getPackageInfo(getPackageName(), 0);
            if (pi.versionName != null && !pi.versionName.isEmpty()) return pi.versionName;
        } catch (Throwable ignored) {
        }
        return "?";
    }

    private int dp(int value) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, value, getResources().getDisplayMetrics()));
    }
}
