package com.bs.shellybot;

public final class ShellyVision {
    // Measured directly from Shelly's aiming cone on 1280x590 screen:
    // Horizontal max cone reach = 0.245 * W, Vertical max cone reach = 0.370 * H
    public static final float CONE_RADIUS_X = 0.245f;
    public static final float CONE_RADIUS_Y = 0.370f;

    private static final int GRID_W = 48;
    private static final int GRID_H = 27;

    public static final class Observation {
        public boolean blindFallback;
        public boolean inMatch;
        public boolean inMatchmaking;
        public boolean hasLobbyPlayBtn;
        public float playBtnX = 0.87f;
        public float playBtnY = 0.90f;

        public boolean hasExitBtn;
        public float exitBtnX = 0.87f;
        public float exitBtnY = 0.90f;

        public boolean hasCombatHud;
        public boolean inPoisonGas;

        // Tracked live Shelly position on screen (shifts away from 0.5,0.5 near map borders!)
        public float selfX = 0.50f;
        public float selfY = 0.50f;
        public float selfHp = 0.95f;
        public int ammoCount = 3;

        public boolean superReady;
        public float liveSuperX;
        public float liveSuperY;

        public boolean hyperReady;
        public float liveHyperX;
        public float liveHyperY;

        public boolean gadgetReady;
        public float liveGadgetX;
        public float liveGadgetY;

        public boolean hasEnemy;
        public float enemyX;
        public float enemyY;
        public float enemyDx;
        public float enemyDy;
        // 1.0f = exact max reach of Shelly's normal shotgun cone; <=0.42f = point-blank full burst
        public float enemyRange = 9.0f;
        public float enemyVelX;
        public float enemyVelY;

        public boolean hasPowerBox;
        public float boxX;
        public float boxY;
        public float boxDx;
        public float boxDy;
        public float boxRange = 9.0f;

        public boolean hasPowerCube;
        public float cubeX;
        public float cubeY;
        public float cubeDx;
        public float cubeDy;
        public float cubeRange = 9.0f;

        public boolean hasThreat;
        public float threatX;
        public float threatY;
        public float threatDx;
        public float threatDy;

        public boolean hasBush;
        public boolean inBush;
        public float bushX;
        public float bushY;
        public float bushDx;
        public float bushDy;
        public float bushRange = 9.0f;

        public float hazardPushX;
        public float hazardPushY;
        public float waterPushX;
        public float waterPushY;
        public float arenaMotion;
        public boolean cameraMoved = true;
        public TextMapEngine.SceneText scene;
        public boolean pylaAiActive;
        public int pylaInferMs;
        public int pylaEntMs;
        public int pylaElemMs;
        public int pylaTileMs;
    }

    private final TextMapEngine textMapEngine = new TextMapEngine();
    private final int[] prevProj = new int[GRID_W * GRID_H];
    private final int[] currProj = new int[GRID_W * GRID_H];
    private final boolean[] projHot = new boolean[GRID_W * GRID_H];
    private final int[] prevLuma = new int[GRID_W * GRID_H];
    private final int[] currLuma = new int[GRID_W * GRID_H];
    private final boolean[] bushGrid = new boolean[GRID_W * GRID_H];
    private boolean hasPrevFrame = false;
    private int lastCamDx = 0;
    private int lastCamDy = 0;
    private int scrollWindowTicks = 0;
    private int recentEnemyTicks = 0;

    // 30fps cumulative camera-scroll ring buffer: shifts staggered PylaAI tileDetector grids in real time (zero wall lag!)
    private static final int SCROLL_HIST = 64;
    private final long[] scrollHistMs = new long[SCROLL_HIST];
    private final float[] scrollHistX = new float[SCROLL_HIST];
    private final float[] scrollHistY = new float[SCROLL_HIST];
    private int scrollHistIdx = 0;
    private int scrollHistCount = 0;
    private float cumScrollX = 0f;
    private float cumScrollY = 0f;
    private long currentFrameClockMs = 0L;

    public void recordFrameClock(long nowMs) {
        currentFrameClockMs = nowMs;
    }

    private float trackedSelfX = 0.50f;
    private float trackedSelfY = 0.50f;
    private float lastPylaSelfX = 0.50f;
    private float lastPylaSelfY = 0.50f;
    private boolean hasPylaSelf = false;
    private float smoothedHp = 0.95f;
    private int lastAmmo = 3;
    private int[] lastAnalyzedArgb = null;
    private int lastAnalyzedW = 0;
    private int lastAnalyzedH = 0;

    private boolean hadPrevEnemy = false;
    private float prevEnemyX;
    private float prevEnemyY;
    private float prevEnemyBarY;

    private int liveHudStreak = 0;
    private int noHudStreak = 0;
    private boolean wasInLiveMatch = false;

    public static float computeShellyRange(float dx, float dy) {
        return (float) Math.hypot(dx / CONE_RADIUS_X, dy / CONE_RADIUS_Y);
    }

    public Observation analyze(int[] argb, int width, int height, BotConfig cfg) {
        Observation obs = new Observation();
        obs.liveSuperX = cfg.superX;
        obs.liveSuperY = cfg.superY;
        obs.liveHyperX = cfg.hyperX;
        obs.liveHyperY = cfg.hyperY;
        obs.liveGadgetX = cfg.gadgetX;
        obs.liveGadgetY = cfg.gadgetY;

        if (argb == null || width < 32 || height < 32 || argb.length < width * height) {
            return obs;
        }
        lastAnalyzedArgb = argb;
        lastAnalyzedW = width;
        lastAnalyzedH = height;

        // 1. Locate Shelly's compact overhead HP bar (healthy neon-green OR damaged yellow/orange under green name)
        // Rejects neon-green acid canals/rivers & orange map crates via local ammo + white-digit signature
        int bestScore = -1;
        int bestCx = width / 2;
        int bestY = (int) (height * 0.41f);
        int maxSelfRun = Math.max(20, width / 15);
        int sx0 = (int) (width * 0.08f);
        int sx1 = (int) (width * 0.88f);
        int sy0 = (int) (height * 0.13f);
        int sy1 = (int) (height * 0.74f);

        for (int y = sy0; y < sy1; y++) {
            float ny = y / (float) height;
            int run = 0;
            int runStart = 0;
            boolean hasGreenInRun = false;

            for (int x = sx0; x <= sx1; x++) {
                boolean match = false;
                boolean isGreen = false;
                if (x < sx1) {
                    float nx = x / (float) width;
                    if (!isInsideOverlay(nx, ny, cfg) && !(nx > 0.66f && ny > 0.68f)) {
                        int c = argb[y * width + x];
                        int r = (c >> 16) & 0xFF;
                        int g = (c >> 8) & 0xFF;
                        int b = c & 0xFF;
                        isGreen = g > 185 && r < 185 && b < 155 && (g - r) > 55 && (g - b) > 65;
                        boolean isYellow = r > 205 && g > 175 && b < 155 && (r - b) > 75 && (g - b) > 65;
                        boolean isRedSelf = r > 175 && g < 110 && b < 105 && (r - g) > 75 && (r - b) > 70;
                        match = isGreen || isYellow || isRedSelf;
                    }
                }
                if (match) {
                    if (run == 0) {
                        runStart = x;
                        hasGreenInRun = false;
                    }
                    if (isGreen) hasGreenInRun = true;
                    run++;
                } else {
                    if (run >= 2 && run <= maxSelfRun) {
                        int cx = (runStart + x - 1) >> 1;
                        int sc = scoreSelfHudCandidate(argb, width, height, cx, y, run, hasGreenInRun);
                        if (sc > bestScore) {
                            bestScore = sc;
                            bestCx = cx;
                            bestY = y;
                        }
                    }
                    run = 0;
                }
            }
        }

        boolean bestSelfFound = bestScore > 0;
        float barCenterX;
        float barCenterY;
        if (bestSelfFound) {
            barCenterX = bestCx / (float) width;
            barCenterY = bestY / (float) height;
            float candSelfX = clamp(barCenterX, 0.08f, 0.92f);
            float candSelfY = clamp(barCenterY + 0.085f, 0.16f, 0.90f);
            float jump = (float) Math.hypot(candSelfX - trackedSelfX, candSelfY - trackedSelfY);
            // Anti-teleport guard: reject sudden >0.14 jumps on weak heuristic locks (prevents radar flying off player!)
            if (!hasPrevFrame || jump <= 0.14f || bestScore >= 115) {
                trackedSelfX = candSelfX;
                trackedSelfY = candSelfY;
            } else {
                trackedSelfX = trackedSelfX * 0.90f + 0.50f * 0.10f;
                trackedSelfY = trackedSelfY * 0.90f + 0.50f * 0.10f;
            }

            float measured = measureSelfHpBar(argb, width, height, barCenterX, barCenterY);
            if (measured > 0f) {
                smoothedHp = !hasPrevFrame ? measured : (smoothedHp * 0.55f + measured * 0.45f);
            }

            // Scan 3 orange ammo slots directly underneath HP bar (bestY + 1 .. bestY + 0.045*H)
            int ammoY0 = clampInt(bestY + 1, 0, height - 1);
            int ammoY1 = clampInt(bestY + Math.max(5, (int) (height * 0.045f)), 0, height - 1);
            int detectedAmmo = 0;
            for (int slot = 0; slot < 3; slot++) {
                float slotNx = barCenterX - 0.015f + slot * 0.015f;
                int slotPx = clampInt((int) (slotNx * width), 1, width - 2);
                boolean slotFilled = false;
                for (int py = ammoY0; py <= ammoY1 && !slotFilled; py++) {
                    for (int dx = -1; dx <= 1 && !slotFilled; dx++) {
                        int c = argb[py * width + clampInt(slotPx + dx, 0, width - 1)];
                        if (isAmmoOrange((c >> 16) & 0xFF, (c >> 8) & 0xFF, c & 0xFF)) {
                            slotFilled = true;
                        }
                    }
                }
                if (slotFilled) detectedAmmo++;
            }
            lastAmmo = detectedAmmo;
        } else {
            trackedSelfX = trackedSelfX * 0.85f + 0.50f * 0.15f;
            trackedSelfY = trackedSelfY * 0.85f + 0.50f * 0.15f;
            barCenterX = trackedSelfX;
            barCenterY = trackedSelfY - 0.085f;
        }

        obs.selfX = trackedSelfX;
        obs.selfY = trackedSelfY;
        obs.selfHp = smoothedHp;
        obs.ammoCount = lastAmmo;

        // 2. Grid scan: arena motion, poison gas, acid rivers, water ponds, bushes, projectiles
        int darkCount = 0;
        int arenaToneCount = 0;
        int blueBgCount = 0;
        int sampleTotal = 0;

        int stepX = Math.max(1, width / GRID_W);
        int stepY = Math.max(1, height / GRID_H);

        float motionAccum = 0f;
        int motionSamples = 0;
        int nearBushHits = 0;
        int nearGasHits = 0;
        java.util.Arrays.fill(bushGrid, false);
        java.util.Arrays.fill(currProj, 0);
        java.util.Arrays.fill(projHot, false);

        for (int gy = 0; gy < GRID_H; gy++) {
            int py = Math.min(height - 1, gy * stepY + stepY / 2);
            float ny = py / (float) height;

            for (int gx = 0; gx < GRID_W; gx++) {
                int px = Math.min(width - 1, gx * stepX + stepX / 2);
                float nx = px / (float) width;
                int c = argb[py * width + px];
                int r = (c >> 16) & 0xFF;
                int g = (c >> 8) & 0xFF;
                int b = c & 0xFF;
                int luma = (r * 77 + g * 150 + b * 29) >> 8;

                int idx = gy * GRID_W + gx;
                sampleTotal++;
                if (luma < 22) darkCount++;
                if (luma > 38 && luma < 228) arenaToneCount++;
                if (b > 160 && g > 80 && g < 168 && r < 98 && (b - r) > 68) blueBgCount++;

                if (nx > 0.25f && nx < 0.75f && ny > 0.20f && ny < 0.78f) {
                    if (hasPrevFrame) {
                        motionAccum += Math.abs(luma - prevLuma[idx]);
                        motionSamples++;
                    }
                }
                currLuma[idx] = luma;

                boolean inHud = ny < 0.11f
                        || (nx < 0.25f && ny > 0.56f)
                        || (nx > 0.61f && ny > 0.60f)
                        || (nx > 0.41f && nx < 0.63f && ny > 0.86f)
                        || isInsideOverlay(nx, ny, cfg);

                if (inHud) {
                    currProj[idx] = 0;
                    continue;
                }

                float dx = nx - obs.selfX;
                float dy = ny - obs.selfY;
                float range = computeShellyRange(dx, dy);

                // Showdown pastel mint-green toxic poison gas ANYWHERE in arena (measured RGB ~(155, 244, 136))
                boolean isAcidRiver = g > 185 && r < 72 && b > 35 && b < 115 && (g - r) > 130 && (g - b) > 95;
                boolean isBlueWater = b > g + 22 && b > 150 && r < 95 && (b - r) > 95;
                boolean isPastelGas = g > 205 && r > 118 && r < 198 && b > 105 && b < 178
                        && (g - r) > 42 && (g - b) > 52;
                boolean isBorderGas = !isAcidRiver
                        && (nx < 0.16f || nx > 0.84f || ny < 0.18f || ny > 0.84f)
                        && g > 198 && r > 112 && r < 198 && b > 95 && b < 175
                        && (g - r) > 38 && (g - b) > 48;

                if ((isPastelGas || isBorderGas) && range < 1.25f) {
                    float wgt = (1.30f - range) * 0.80f;
                    obs.hazardPushX -= (dx / Math.max(0.05f, range)) * wgt;
                    obs.hazardPushY -= (dy / Math.max(0.05f, range)) * wgt;
                    if (range < 0.45f) nearGasHits++;
                } else if ((isAcidRiver || isBlueWater) && range < 0.65f) {
                    // Separate impassable water/acid canal repulsion so Shelly slides around shoreline instead of bouncing
                    float wgt = (0.70f - range) * 0.60f;
                    obs.waterPushX -= (dx / Math.max(0.04f, range)) * wgt;
                    obs.waterPushY -= (dy / Math.max(0.04f, range)) * wgt;
                } else if (!isAcidRiver && !isBlueWater && isBushPixel(r, g, b, false)) {
                    // Multi-theme Showdown bushes (classic green, spooky teal, desert golden-yellow/olive)
                    bushGrid[idx] = true;
                    if (range < 0.16f) nearBushHits++;
                }

                // Multi-color enemy projectile energy (crimson/red/magenta glow OR fiery orange-yellow/white bullet core)
                int projScore = 0;
                if (r > 205 && g < 105 && ((r - g > 105 && r - b > 70) || (b > 180 && r - g > 95))) {
                    projScore = r + (b >> 1);
                } else if (r > 228 && g > 165 && b < 120 && (r - b) > 115) {
                    projScore = r + (g >> 1);
                } else if (luma > 238 && (r > 235 && g > 225)) {
                    projScore = 240;
                }
                currProj[idx] = projScore;
            }
        }

        boolean hadPrev = hasPrevFrame;
        if (!hasPrevFrame) {
            obs.cameraMoved = true;
            System.arraycopy(currLuma, 0, prevLuma, 0, currLuma.length);
            hasPrevFrame = true;
            scrollWindowTicks = 0;
        } else {
            obs.cameraMoved = detectCameraScroll();
            if (obs.cameraMoved) {
                cumScrollX += lastCamDx / (float) GRID_W;
                cumScrollY += lastCamDy / (float) GRID_H;
            }
            scrollWindowTicks++;
            // Only advance camera-scroll reference when real movement occurred OR every 8 frames (~260-320ms),
            // so smooth walking during fast 85ms joystick steps accumulates >=1 grid cell instead of falsely looking stuck!
            if (obs.cameraMoved || scrollWindowTicks >= 8) {
                System.arraycopy(currLuma, 0, prevLuma, 0, currLuma.length);
                scrollWindowTicks = 0;
            }
        }
        if (currentFrameClockMs > 0L) {
            scrollHistMs[scrollHistIdx] = currentFrameClockMs;
            scrollHistX[scrollHistIdx] = cumScrollX;
            scrollHistY[scrollHistIdx] = cumScrollY;
            scrollHistIdx = (scrollHistIdx + 1) % SCROLL_HIST;
            if (scrollHistCount < SCROLL_HIST) scrollHistCount++;
        }
        resolveBushClusterAndInBush(argb, width, height, stepX, stepY, nearBushHits, obs);
        obs.inPoisonGas = nearGasHits >= 2;
        obs.arenaMotion = motionSamples > 0 ? (motionAccum / motionSamples) : 4.0f;

        float hazMax = obs.inPoisonGas ? 2.0f : 1.35f;
        float hazMag = (float) Math.hypot(obs.hazardPushX, obs.hazardPushY);
        if (hazMag > hazMax) {
            obs.hazardPushX = (obs.hazardPushX / hazMag) * hazMax;
            obs.hazardPushY = (obs.hazardPushY / hazMag) * hazMax;
        }
        float watMag = (float) Math.hypot(obs.waterPushX, obs.waterPushY);
        if (watMag > 1.35f) {
            obs.waterPushX = (obs.waterPushX / watMag) * 1.35f;
            obs.waterPushY = (obs.waterPushY / watMag) * 1.35f;
        }

        // 3. Dynamically track HUD Super (Yellow), Hypercharge (Electric Purple), and tightened Gadget box
        detectHudButton(argb, width, height, 0.65f, 0.66f, 0.76f, 0.83f, 1, obs); // Yellow Super
        detectHudButton(argb, width, height, 0.59f, 0.80f, 0.70f, 0.96f, 2, obs); // Purple Hypercharge
        detectHudButton(argb, width, height, 0.73f, 0.80f, 0.835f, 0.955f, 3, obs); // Tight Green Gadget box
        obs.hasCombatHud = obs.superReady || obs.hyperReady || obs.gadgetReady
                || hasUnchargedCombatHud(argb, width, height);

        // 4. Scan EVERY row & column for crimson HP bars, splitting Power Cube Crates from Real Enemies
        float bestEnemyRange = 99f;
        float bestEnemyBarY = 0f;
        int minRun = Math.max(5, width / 60);
        int eyStart = (int) (height * 0.095f);
        int eyEnd = (int) (height * 0.87f);
        int exStart = (int) (width * 0.04f);
        int exEnd = (int) (width * 0.96f);

        for (int y = eyStart; y < eyEnd; y++) {
            float ny = y / (float) height;
            int run = 0;
            int gap = 0;
            int runStartX = 0;
            int lastRedX = 0;
            for (int x = exStart; x < exEnd; x++) {
                float nx = x / (float) width;
                boolean excluded = (nx < 0.24f && ny > 0.58f)
                        || (nx > 0.61f && ny > 0.56f)
                        || isInsideOverlay(nx, ny, cfg)
                        || (bestSelfFound && Math.abs(nx - barCenterX) < 0.026f
                        && ny >= barCenterY - 0.045f && ny <= barCenterY + 0.105f);
                boolean isCrimsonHp = !excluded && isCrimsonHpPixel(argb[y * width + x]);
                if (isCrimsonHp) {
                    if (run == 0) runStartX = x;
                    run++;
                    lastRedX = x;
                    gap = 0;
                } else {
                    if (run > 0 && gap < 3) {
                        gap++;
                    } else {
                        if (run >= 1) {
                            bestEnemyRange = processCrimsonBar(argb, width, height,
                                    (runStartX + lastRedX) >> 1, y, run, minRun, obs, bestEnemyRange);
                            if (obs.hasEnemy && obs.enemyRange == bestEnemyRange) {
                                bestEnemyBarY = ny;
                            }
                        }
                        run = 0;
                        gap = 0;
                    }
                }
            }
            if (run >= 1) {
                bestEnemyRange = processCrimsonBar(argb, width, height,
                        (runStartX + lastRedX) >> 1, y, run, minRun, obs, bestEnemyRange);
                if (obs.hasEnemy && obs.enemyRange == bestEnemyRange) {
                    bestEnemyBarY = ny;
                }
            }
        }

        // Camera-compensated projectile cluster detector:
        // Compares currProj against prevProj shifted by (lastCamDx, lastCamDy) so scrolling past red map props
        // NEVER triggers false "Ухиляння!", and requires an enemy nearby + a compact >=2-cell moving bullet cluster!
        if (obs.hasEnemy) {
            recentEnemyTicks = 8;
        } else if (recentEnemyTicks > 0) {
            recentEnemyTicks--;
        }
        if (hadPrev && (obs.hasEnemy || recentEnemyTicks > 0 || cfg.dodgeTestMode)) {
            int totalHot = 0;
            for (int gy = 1; gy < GRID_H - 1; gy++) {
                int pgy = gy + lastCamDy;
                if (pgy < 0 || pgy >= GRID_H) continue;
                for (int gx = 1; gx < GRID_W - 1; gx++) {
                    int pgx = gx + lastCamDx;
                    if (pgx < 0 || pgx >= GRID_W) continue;
                    int idx = gy * GRID_W + gx;
                    int cur = currProj[idx];
                    if (cur <= 215) continue;
                    // Check 3x3 neighborhood around camera-compensated previous cell so 1-cell jitter doesn't false-fire
                    int maxPrev = 0;
                    for (int oy = -1; oy <= 1; oy++) {
                        int nyi = pgy + oy;
                        if (nyi < 0 || nyi >= GRID_H) continue;
                        int row = nyi * GRID_W;
                        for (int ox = -1; ox <= 1; ox++) {
                            int nxi = pgx + ox;
                            if (nxi >= 0 && nxi < GRID_W) {
                                int pv = prevProj[row + nxi];
                                if (pv > maxPrev) maxPrev = pv;
                            }
                        }
                    }
                    if ((cur - maxPrev) > 105) {
                        projHot[idx] = true;
                        totalHot++;
                    }
                }
            }
            // Reject full-screen flashes / UI transitions (totalHot > 18) and isolated 1-pixel noise
            if (totalHot >= 2 && totalHot <= 18) {
                float bestThreatDist = 9f;
                for (int gy = 1; gy < GRID_H - 1; gy++) {
                    for (int gx = 1; gx < GRID_W - 1; gx++) {
                        int idx = gy * GRID_W + gx;
                        if (!projHot[idx]) continue;
                        int adj = (projHot[idx - 1] ? 1 : 0) + (projHot[idx + 1] ? 1 : 0)
                                + (projHot[idx - GRID_W] ? 1 : 0) + (projHot[idx + GRID_W] ? 1 : 0);
                        if (adj < 1) continue; // must be a >=2-cell compact bullet cluster
                        float nx = (Math.min(width - 1, gx * stepX + stepX / 2)) / (float) width;
                        float ny = (Math.min(height - 1, gy * stepY + stepY / 2)) / (float) height;
                        float dx = nx - obs.selfX;
                        float dy = ny - obs.selfY;
                        float range = computeShellyRange(dx, dy);
                        if (range < 0.16f || range > 0.92f || range >= bestThreatDist) continue;
                        // Ignore pixels right on top of enemy body/HP bar or Power Cube crate
                        if (obs.hasEnemy && Math.hypot(dx - obs.enemyDx, dy - obs.enemyDy) < 0.08f) continue;
                        if (hadPrevEnemy && Math.hypot(dx - (prevEnemyX - obs.selfX),
                                dy - (prevEnemyBarY - obs.selfY)) < 0.08f) continue;
                        if (obs.hasPowerBox && Math.hypot(dx - obs.boxDx, dy - obs.boxDy) < 0.13f) continue;
                        // Bullet must lie generally on the enemy's side of Shelly (dot > 0.20) when enemy is visible
                        if (obs.hasEnemy) {
                            float dot = dx * obs.enemyDx + dy * obs.enemyDy;
                            float denom = (float) (Math.hypot(dx, dy) * Math.hypot(obs.enemyDx, obs.enemyDy));
                            if (denom > 0.001f && (dot / denom) < 0.20f) continue;
                        }
                        bestThreatDist = range;
                        obs.hasThreat = true;
                        obs.threatX = nx;
                        obs.threatY = ny;
                        obs.threatDx = dx;
                        obs.threatDy = dy;
                    }
                }
            }
        }
        System.arraycopy(currProj, 0, prevProj, 0, currProj.length);

        if (obs.hasEnemy) {
            if (hadPrevEnemy) {
                obs.enemyVelX = clamp(obs.enemyX - prevEnemyX, -0.07f, 0.07f);
                obs.enemyVelY = clamp(obs.enemyY - prevEnemyY, -0.07f, 0.07f);
            }
            prevEnemyX = obs.enemyX;
            prevEnemyY = obs.enemyY;
            prevEnemyBarY = bestEnemyBarY;
            hadPrevEnemy = true;
        } else {
            hadPrevEnemy = false;
        }

        boolean isBlackLoading = sampleTotal > 0 && (darkCount / (float) sampleTotal) > 0.65f;
        boolean isBlueResultsBg = sampleTotal > 0 && (blueBgCount / (float) sampleTotal) > 0.42f;
        boolean isSplashLoading = !obs.hasCombatHud && !isBlackLoading && detectLoadingSplashBar(argb, width, height);
        obs.inMatchmaking = !obs.hasCombatHud && !isBlackLoading && !isSplashLoading
                && detectMatchmakingCancelButton(argb, width, height);
        if (!obs.inMatchmaking && !isSplashLoading) {
            detectPlayAgainButton(argb, width, height, !obs.hasCombatHud || isBlueResultsBg, obs);
        }

        if (obs.hasLobbyPlayBtn || obs.inMatchmaking || isBlackLoading || isSplashLoading) {
            liveHudStreak = 0;
            noHudStreak = 0;
            wasInLiveMatch = false;
        } else if (obs.hasCombatHud && !isBlueResultsBg) {
            liveHudStreak++;
            noHudStreak = 0;
            if (liveHudStreak >= 6) {
                wasInLiveMatch = true;
            }
        } else {
            noHudStreak++;
        }

        // Only look for Showdown "Вийти"/"Выйти" when dead / on post-match results screen (never during Matchmaking or Loading!)
        if (!obs.hasLobbyPlayBtn && !obs.inMatchmaking && !isSplashLoading && (!obs.hasCombatHud || isBlueResultsBg) && !isBlackLoading) {
            if (!bestSelfFound || isBlueResultsBg) {
                detectShowdownBlueExitButton(argb, width, height, obs);
            }
            if (!obs.hasExitBtn && !isBlueResultsBg) {
                scanCustomExitBoxFloorIndependent(argb, width, height, obs);
            }
            // Fallback: if Shelly was actively fighting (combat HUD seen >=6 ticks) and HUD disappeared >=4 ticks, match ended!
            if (!obs.hasExitBtn && wasInLiveMatch && noHudStreak >= 4) {
                obs.hasExitBtn = true;
                obs.exitBtnX = isBlueResultsBg ? 0.890f : 0.520f;
                obs.exitBtnY = 0.918f;
            }
        }
        boolean hasVisibleScreen = sampleTotal > 0 && (arenaToneCount / (float) sampleTotal) > 0.20f;
        boolean combatActive = obs.hasCombatHud || (wasInLiveMatch && noHudStreak < 4);
        obs.inMatch = !isBlackLoading && !isSplashLoading && !obs.inMatchmaking && !obs.hasLobbyPlayBtn
                && !obs.hasExitBtn && hasVisibleScreen && combatActive;

        if (obs.inMatch) {
            obs.scene = textMapEngine.build(argb, width, height, obs, cfg);
        }

        return obs;
    }

    /**
     * Fuses PylaAI ONNX Runtime neural outputs (player/enemy ground keypoints + 15-class semantic terrain)
     * into Observation & TextMapEngine.SceneText, replacing heuristic color walls/enemies/bushes with ML ground truth.
     */
    public void applyPylaResult(Observation obs, PylaOnnxDetector.PylaResult pyla) {
        if (obs == null || pyla == null || !obs.inMatch) {
            return;
        }
        obs.pylaAiActive = true;
        obs.pylaInferMs = pyla.lastInferMs;
        obs.pylaEntMs = pyla.entMs;
        obs.pylaElemMs = pyla.elemMs;
        obs.pylaTileMs = pyla.tileMs;

        if (pyla.hasPlayer) {
            float pJump = (float) Math.hypot(pyla.playerX - lastPylaSelfX, pyla.playerY - lastPylaSelfY);
            if (!hasPylaSelf || pJump <= 0.22f || pyla.playerConf >= 0.65f) {
                lastPylaSelfX = pyla.playerX;
                lastPylaSelfY = pyla.playerY;
                hasPylaSelf = true;
            }
            obs.selfX = lastPylaSelfX;
            obs.selfY = lastPylaSelfY;
            trackedSelfX = lastPylaSelfX;
            trackedSelfY = lastPylaSelfY;
            // Re-measure HP bar directly above exact neural player head (immune to green foot-ring lock!)
            if (lastAnalyzedArgb != null) {
                float neuralHp = measureSelfHpBar(lastAnalyzedArgb, lastAnalyzedW, lastAnalyzedH,
                        obs.selfX, clamp(obs.selfY - 0.108f, 0.08f, 0.85f));
                if (neuralHp > 0f) {
                    smoothedHp = neuralHp;
                    obs.selfHp = neuralHp;
                }
            }
        } else if (hasPylaSelf) {
            // Player briefly occluded (explosion/bush): hold neural position decaying gently to center instead of jumping!
            lastPylaSelfX = lastPylaSelfX * 0.92f + 0.50f * 0.08f;
            lastPylaSelfY = lastPylaSelfY * 0.92f + 0.50f * 0.08f;
            obs.selfX = lastPylaSelfX;
            obs.selfY = lastPylaSelfY;
            trackedSelfX = lastPylaSelfX;
            trackedSelfY = lastPylaSelfY;
            // Re-measure HP bar directly above exact neural player head (immune to green foot-ring lock!)
            if (lastAnalyzedArgb != null) {
                float neuralHp = measureSelfHpBar(lastAnalyzedArgb, lastAnalyzedW, lastAnalyzedH,
                        obs.selfX, clamp(obs.selfY - 0.108f, 0.08f, 0.85f));
                if (neuralHp > 0f) {
                    smoothedHp = neuralHp;
                    obs.selfHp = neuralHp;
                }
            }
        }

        // Hybrid zero-lag enemy fusion:
        // Keep <1ms live crimson-HP enemy if PylaAI is slower (>260ms) or missed a closer real enemy right in front of us,
        // while rejecting self-overlapping crimson HP/rage bars (e.g. low-HP Ash rage bar) when PylaAI sees no melee enemy!
        boolean liveHasEnemy = obs.hasEnemy;
        float liveEx = obs.enemyX;
        float liveEy = obs.enemyY;
        float liveRange = liveHasEnemy ? computeShellyRange(liveEx - obs.selfX, liveEy - obs.selfY) : 9.0f;
        float pylaRange = pyla.hasEnemy
                ? computeShellyRange(pyla.enemyX - obs.selfX, pyla.enemyY - obs.selfY) : 9.0f;
        // Reject heuristic crimson bars sitting directly on top of our own neural player (e.g. Ash low-HP / rage bar on v_067, v_217, v_219);
        // PylaAI ONNX already tracks real melee enemies standing right next to us!
        if (liveHasEnemy && Math.abs(liveEx - obs.selfX) < 0.036f && Math.abs(liveEy - obs.selfY) < 0.055f) {
            liveHasEnemy = false;
            liveRange = 9.0f;
        }

        // Trust PylaAI neural mainInGameModel 100% for enemy presence so red walls, crates & map props
        // can NEVER trigger fake enemies! Only allow <1ms live crimson-HP tracking to de-lag an ALREADY
        // neural-confirmed enemy (not overlapping a Power Box or neural wall '#').
        boolean liveNearBox = liveHasEnemy && pyla.hasPowerBox
                && Math.hypot(liveEx - pyla.boxX, liveEy - pyla.boxY) < 0.08f;
        boolean liveOnWall = liveHasEnemy && pyla.hasTileMap
                && obs.scene != null
                && pyla.grid[clampInt((int) (liveEy * TextMapEngine.GH), 0, TextMapEngine.GH - 1) * TextMapEngine.GW
                        + clampInt((int) (liveEx * TextMapEngine.GW), 0, TextMapEngine.GW - 1)] == '#';
        if (liveNearBox || liveOnWall) {
            liveHasEnemy = false;
            liveRange = 9.0f;
        }

        boolean usePylaEnemy = pyla.hasEnemy;
        if (pyla.hasEnemy && liveHasEnemy && liveRange <= 1.00f) {
            float distToPyla = (float) Math.hypot(liveEx - pyla.enemyX, liveEy - pyla.enemyY);
            boolean pylaLooksLagging = pyla.lastInferMs > 450 && distToPyla > 0.12f;
            if (distToPyla <= 0.14f || pylaLooksLagging) {
                usePylaEnemy = false;
            }
        }

        if (usePylaEnemy) {
            if (hadPrevEnemy) {
                obs.enemyVelX = clamp(pyla.enemyX - prevEnemyX, -0.07f, 0.07f);
                obs.enemyVelY = clamp(pyla.enemyY - prevEnemyY, -0.07f, 0.07f);
            }
            obs.hasEnemy = true;
            obs.enemyX = pyla.enemyX;
            obs.enemyY = pyla.enemyY;
            obs.enemyDx = pyla.enemyX - obs.selfX;
            obs.enemyDy = pyla.enemyY - obs.selfY;
            obs.enemyRange = computeShellyRange(obs.enemyDx, obs.enemyDy);
            prevEnemyX = pyla.enemyX;
            prevEnemyY = pyla.enemyY;
            hadPrevEnemy = true;
        } else if (pyla.hasEnemy && liveHasEnemy && liveRange <= 1.00f) {
            obs.hasEnemy = true;
            obs.enemyX = liveEx;
            obs.enemyY = liveEy;
            obs.enemyDx = liveEx - obs.selfX;
            obs.enemyDy = liveEy - obs.selfY;
            obs.enemyRange = liveRange;
        } else {
            obs.hasEnemy = false;
            obs.enemyRange = 9.0f;
            hadPrevEnemy = false;
            // If PylaAI neural detector confirms ZERO enemies on screen, never fake-dodge static red props (except in dodge test mode)!
            if (recentEnemyTicks <= 0 && !BotConfig.get().dodgeTestMode) {
                obs.hasThreat = false;
            }
        }

        // Trust PylaAI neural gamemode-elements detector for Showdown Power Cube crates & dropped green Power Cubes!
        if (pyla.hasElementsModel) {
            if (pyla.hasPowerBox) {
                obs.hasPowerBox = true;
                obs.boxX = pyla.boxX;
                obs.boxY = pyla.boxY;
                obs.boxDx = pyla.boxX - obs.selfX;
                obs.boxDy = pyla.boxY - obs.selfY;
                obs.boxRange = computeShellyRange(obs.boxDx, obs.boxDy);
            } else {
                obs.hasPowerBox = false;
                obs.boxRange = 9.0f;
            }
            if (pyla.hasPowerCube) {
                obs.hasPowerCube = true;
                obs.cubeX = pyla.cubeX;
                obs.cubeY = pyla.cubeY;
                obs.cubeDx = pyla.cubeX - obs.selfX;
                obs.cubeDy = pyla.cubeY - obs.selfY;
                obs.cubeRange = computeShellyRange(obs.cubeDx, obs.cubeDy);
            } else {
                obs.hasPowerCube = false;
                obs.cubeRange = 9.0f;
            }
        } else if (obs.hasPowerBox) {
            obs.boxDx = obs.boxX - obs.selfX;
            obs.boxDy = obs.boxY - obs.selfY;
            obs.boxRange = computeShellyRange(obs.boxDx, obs.boxDy);
        }

        if (pyla.hasTileMap) {
            if (obs.scene == null) {
                obs.scene = new TextMapEngine.SceneText();
            }
            // Shift neural terrain grid by exact live camera scroll since tileDetector's frame was captured (eliminates 2-3 tile wall lag!)
            copyGridWithCameraShift(pyla.grid, obs.scene.grid, pyla.tileTimestampMs);
            // Fuse <1ms live pastel-mint poison gas clouds into neural grid so holes in tileDetector or Hypercharge flashes never erase gas!
            fuseLivePoisonGasIntoGrid(lastAnalyzedArgb, lastAnalyzedW, lastAnalyzedH, obs);
            obs.scene.calibrated = true;
            obs.scene.selfGx = obs.scene.nxToGx(obs.selfX);
            obs.scene.selfGy = obs.scene.nyToGy(obs.selfY);
            obs.scene.grid[obs.scene.selfGy * TextMapEngine.GW + obs.scene.selfGx] = '@';

            if (obs.hasPowerBox) {
                int bx = obs.scene.nxToGx(obs.boxX);
                int by = obs.scene.nyToGy(obs.boxY);
                if (isNearPoisonGasCell(obs.scene, bx, by)) {
                    obs.hasPowerBox = false;
                    obs.boxRange = 9.0f;
                } else {
                    if (!(bx == obs.scene.selfGx && by == obs.scene.selfGy)) {
                        obs.scene.grid[by * TextMapEngine.GW + bx] = 'B';
                    }
                    obs.scene.boxLos = TextMapEngine.hasLineOfSight(obs.scene, obs.scene.selfGx, obs.scene.selfGy, bx, by);
                }
            }
            if (obs.hasPowerCube) {
                int cx = obs.scene.nxToGx(obs.cubeX);
                int cy = obs.scene.nyToGy(obs.cubeY);
                // Never suicide into Showdown poison gas ('X') to pick up a dropped green cube!
                if (isNearPoisonGasCell(obs.scene, cx, cy)) {
                    obs.hasPowerCube = false;
                    obs.cubeRange = 9.0f;
                }
            }
            if (obs.hasEnemy) {
                int ex = obs.scene.nxToGx(obs.enemyX);
                int ey = obs.scene.nyToGy(obs.enemyY);
                if (!(ex == obs.scene.selfGx && ey == obs.scene.selfGy)) {
                    obs.scene.grid[ey * TextMapEngine.GW + ex] = 'E';
                }
                obs.scene.enemyLos = TextMapEngine.hasLineOfSight(obs.scene, obs.scene.selfGx, obs.scene.selfGy, ex, ey);
            }

            if (obs.hasThreat && obs.scene.at(obs.scene.nxToGx(obs.threatX), obs.scene.nyToGy(obs.threatY)) == '#') {
                obs.hasThreat = false;
            }
            obs.inBush = pyla.playerInBush || obs.scene.at(obs.scene.selfGx, obs.scene.selfGy) == '*';
            // Recompute nearest bush from camera-shifted grid so bush target also stays glued to real bushes!
            float bestBushR = 9f;
            obs.hasBush = false;
            obs.bushRange = 9.0f;
            for (int gy = 0; gy < TextMapEngine.GH; gy++) {
                float ny = obs.scene.cellCenterNy(gy);
                for (int gx = 0; gx < TextMapEngine.GW; gx++) {
                    if (obs.scene.grid[gy * TextMapEngine.GW + gx] != '*') continue;
                    float nx = obs.scene.cellCenterNx(gx);
                    float r = computeShellyRange(nx - obs.selfX, ny - obs.selfY);
                    if (r > 0.12f && r < bestBushR) {
                        bestBushR = r;
                        obs.hasBush = true;
                        obs.bushX = nx;
                        obs.bushY = ny;
                        obs.bushDx = nx - obs.selfX;
                        obs.bushDy = ny - obs.selfY;
                        obs.bushRange = r;
                    }
                }
            }
            // Recompute gas escape vector from fused neural + live 'X' grid (covers both tileDetector and instant pastel clouds!)
            recomputeFusedGasPush(obs);
            // Water/walls are now handled directly by A* on PylaAI's neural '#' and '~' grid
            obs.waterPushX = 0f;
            obs.waterPushY = 0f;
        }
    }

    private void copyGridWithCameraShift(char[] src, char[] dst, long tileFrameMs) {
        int shiftGx = 0;
        int shiftGy = 0;
        if (tileFrameMs > 0L && scrollHistCount > 0) {
            int bestIdx = -1;
            long bestDiff = Long.MAX_VALUE;
            for (int i = 0; i < scrollHistCount; i++) {
                long diff = Math.abs(scrollHistMs[i] - tileFrameMs);
                if (diff < bestDiff) {
                    bestDiff = diff;
                    bestIdx = i;
                }
            }
            if (bestIdx >= 0 && bestDiff <= 2500L) {
                float deltaNx = -(cumScrollX - scrollHistX[bestIdx]);
                float deltaNy = -(cumScrollY - scrollHistY[bestIdx]);
                float cellSpanX = (TextMapEngine.MAP_X1 - TextMapEngine.MAP_X0) / TextMapEngine.GW;
                float cellSpanY = (TextMapEngine.MAP_Y1 - TextMapEngine.MAP_Y0) / TextMapEngine.GH;
                shiftGx = clampInt(Math.round(deltaNx / cellSpanX), -6, 6);
                shiftGy = clampInt(Math.round(deltaNy / cellSpanY), -4, 4);
            }
        }
        if (shiftGx == 0 && shiftGy == 0) {
            System.arraycopy(src, 0, dst, 0, dst.length);
            return;
        }
        java.util.Arrays.fill(dst, '.');
        for (int gy = 0; gy < TextMapEngine.GH; gy++) {
            int dy = gy + shiftGy;
            if (dy < 0 || dy >= TextMapEngine.GH) continue;
            int srcRow = gy * TextMapEngine.GW;
            int dstRow = dy * TextMapEngine.GW;
            for (int gx = 0; gx < TextMapEngine.GW; gx++) {
                int dx = gx + shiftGx;
                if (dx < 0 || dx >= TextMapEngine.GW) continue;
                dst[dstRow + dx] = src[srcRow + gx];
            }
        }
    }

    private static void fuseLivePoisonGasIntoGrid(int[] argb, int w, int h, Observation obs) {
        if (argb == null || w < 32 || h < 32 || obs == null || obs.scene == null) return;
        float spanX = (TextMapEngine.MAP_X1 - TextMapEngine.MAP_X0) / TextMapEngine.GW;
        float spanY = (TextMapEngine.MAP_Y1 - TextMapEngine.MAP_Y0) / TextMapEngine.GH;
        for (int gy = 0; gy < TextMapEngine.GH; gy++) {
            float ny0 = TextMapEngine.MAP_Y0 + gy * spanY;
            float ny1 = ny0 + spanY;
            if (ny1 < 0.12f) continue;
            int cy0 = clampInt((int) (ny0 * h), 0, h - 1);
            int cy1 = clampInt((int) (ny1 * h), 0, h - 1);
            for (int gx = 0; gx < TextMapEngine.GW; gx++) {
                int idx = gy * TextMapEngine.GW + gx;
                if (obs.scene.grid[idx] == 'X') continue;
                float nx0 = TextMapEngine.MAP_X0 + gx * spanX;
                float nx1 = nx0 + spanX;
                // Skip right-hand combat buttons (green Gadget button can glow mint at edges!)
                if (nx0 > 0.62f && ny0 > 0.64f) continue;
                int cx0 = clampInt((int) (nx0 * w), 0, w - 1);
                int cx1 = clampInt((int) (nx1 * w), 0, w - 1);
                int mintHits = 0;
                int acidHits = 0;
                for (int py = cy0; py <= cy1; py++) {
                    int row = py * w;
                    for (int px = cx0; px <= cx1; px++) {
                        int c = argb[row + px];
                        int r = (c >> 16) & 0xFF;
                        int g = (c >> 8) & 0xFF;
                        int b = c & 0xFF;
                        if (g > 180 && r < 78 && b > 30 && b < 120 && (g - r) > 120) {
                            acidHits++;
                        } else if (g >= 205 && r >= 140 && r <= 212 && b >= 115 && b <= 188
                                && (g - r) >= 24 && (g - b) >= 32) {
                            mintHits++;
                        }
                    }
                }
                if (acidHits < 8 && mintHits >= 13) {
                    obs.scene.grid[idx] = 'X';
                }
            }
        }
    }

    private static void recomputeFusedGasPush(Observation obs) {
        int nearGasHits = 0;
        float minGasRange = 9.0f;
        float gPushX = 0f;
        float gPushY = 0f;
        float spanX = (TextMapEngine.MAP_X1 - TextMapEngine.MAP_X0) / TextMapEngine.GW;
        float spanY = (TextMapEngine.MAP_Y1 - TextMapEngine.MAP_Y0) / TextMapEngine.GH;
        for (int gy = 0; gy < TextMapEngine.GH; gy++) {
            float ny = TextMapEngine.MAP_Y0 + (gy + 0.5f) * spanY;
            for (int gx = 0; gx < TextMapEngine.GW; gx++) {
                if (obs.scene.grid[gy * TextMapEngine.GW + gx] != 'X') continue;
                float nx = TextMapEngine.MAP_X0 + (gx + 0.5f) * spanX;
                float dx = nx - obs.selfX;
                float dy = ny - obs.selfY;
                float r = computeShellyRange(dx, dy);
                if (r < minGasRange) minGasRange = r;
                if (r < 0.98f) {
                    float wgt = (1.02f - r);
                    gPushX -= (dx / Math.max(0.05f, r)) * wgt;
                    gPushY -= (dy / Math.max(0.05f, r)) * wgt;
                    if (r < 0.44f) nearGasHits++;
                }
            }
        }
        obs.inPoisonGas = nearGasHits >= 2;
        float gMag = (float) Math.hypot(gPushX, gPushY);
        float targetGasMag = obs.inPoisonGas ? 1.85f
                : (minGasRange < 0.65f ? 0.95f : (minGasRange < 0.80f ? 0.35f : 0.14f));
        if (gMag > 0.001f) {
            float scale = Math.min(targetGasMag, gMag) / gMag;
            gPushX *= scale;
            gPushY *= scale;
        }
        obs.hazardPushX = gPushX;
        obs.hazardPushY = gPushY;
    }

    /**
     * Measures exact player HP fraction [0.10..1.0] directly above the player's head:
     * anchors on the white HP digits row (e.g. "3140" / "844"), then measures the contiguous
     * green/yellow/red bar run directly underneath (whiteRowY + 1..3) divided by full bar width.
     */
    private static float measureSelfHpBar(int[] argb, int w, int h, float barNx, float barNy) {
        if (argb == null || w < 32 || h < 32) return -1f;
        int cx = clampInt((int) (barNx * w), 0, w - 1);
        int cy = clampInt((int) (barNy * h), 0, h - 1);
        int barHalfW = Math.max(6, (int) (w * 0.028f));
        int bxStart = Math.max(0, cx - barHalfW);
        int bxEnd = Math.min(w - 1, cx + barHalfW);

        // Scan top-down for the FIRST white HP digits row directly above the HP bar (never reaching brawler's white hair below!)
        int whiteRowY = -1;
        for (int dy = -5; dy <= 2; dy++) {
            int py = cy + dy;
            if (py < 0 || py >= h) continue;
            int row = py * w;
            int wCnt = 0;
            for (int x = bxStart; x <= bxEnd; x++) {
                int c = argb[row + x];
                if (((c >> 16) & 0xFF) > 175 && ((c >> 8) & 0xFF) > 175 && (c & 0xFF) > 175) {
                    wCnt++;
                }
            }
            if (wCnt >= 2) {
                whiteRowY = py;
                break;
            }
        }
        int scanY0 = whiteRowY >= 0 ? (whiteRowY + 1) : Math.max(0, cy - 1);
        int scanY1 = whiteRowY >= 0 ? Math.min(h - 1, whiteRowY + 3) : Math.min(h - 1, cy + 1);
        int bestHpRun = 0;
        for (int py = scanY0; py <= scanY1; py++) {
            int row = py * w;
            int curRun = 0;
            int gap = 0;
            for (int x = bxStart; x <= bxEnd; x++) {
                int c = argb[row + x];
                int r = (c >> 16) & 0xFF;
                int g = (c >> 8) & 0xFF;
                int b = c & 0xFF;
                boolean greenHp = g > 155 && (g - b) > 48 && r < 185;
                boolean yellowHp = r > 185 && g > 130 && b < 95 && (r - b) > 90;
                boolean redLowHp = r > 130 && g < 110 && b < 110 && (r - g) > 42 && (r - b) > 38;
                if (greenHp || yellowHp || redLowHp) {
                    curRun++;
                    gap = 0;
                    if (curRun > bestHpRun) bestHpRun = curRun;
                } else if (curRun > 0 && gap < 1) {
                    gap++;
                } else {
                    curRun = 0;
                    gap = 0;
                }
            }
        }
        if (bestHpRun < 1) return -1f;
        float fullBarPx = Math.max(8f, w * 0.035f);
        return clamp(bestHpRun / fullBarPx, 0.10f, 1.0f);
    }

    private int scoreSelfHudCandidate(int[] argb, int w, int h, int cx, int y,
                                      int run, boolean hasGreenInRun) {
        int greenAbove = 0;
        int greenNameAbove = 0;
        int whiteDigits = 0;
        for (int dy = -7; dy <= 0; dy++) {
            int py = y + dy;
            if (py < 0) continue;
            int row = py * w;
            for (int dx = -8; dx <= 8; dx++) {
                int px = clampInt(cx + dx, 0, w - 1);
                int c = argb[row + px];
                int r = (c >> 16) & 0xFF;
                int g = (c >> 8) & 0xFF;
                int b = c & 0xFF;
                if (g > 165 && r < 145 && (g - r) > 55 && (g - b) > 55) {
                    greenAbove++;
                    if (dy <= -3) greenNameAbove++;
                }
                if (dy >= -3 && r > 195 && g > 195 && b > 195) whiteDigits++;
            }
        }
        if (!hasGreenInRun && greenAbove < 3) {
            return -1;
        }

        int ammoOra = 0;
        int crateOraBelow = 0;
        int riverGreenBelow = 0;
        for (int dy = 1; dy <= 9 && (y + dy) < h; dy++) {
            int row = (y + dy) * w;
            for (int dx = -5; dx <= 5; dx++) {
                int px = clampInt(cx + dx, 0, w - 1);
                int c = argb[row + px];
                int r = (c >> 16) & 0xFF;
                int g = (c >> 8) & 0xFF;
                int b = c & 0xFF;
                boolean ora = isAmmoOrange(r, g, b);
                if (dy <= 3 && ora) ammoOra++;
                if (dy >= 5 && ora) crateOraBelow++;
                if (dy >= 2 && dy <= 6 && g > 195 && (g - r) > 125) riverGreenBelow++;
            }
        }
        if (riverGreenBelow >= 16 || crateOraBelow >= 14) {
            return -1;
        }

        int sc = run * 3 + ammoOra * 28 + Math.min(10, whiteDigits) * 10
                + Math.min(12, greenAbove) * 6 + Math.min(10, greenNameAbove) * 14
                - riverGreenBelow * 6 - crateOraBelow * 8;
        if (whiteDigits < 2) {
            // Prevents Shelly's neon-green foot ring next to a wooden crate (0 white HP digits) from beating her real overhead HP bar,
            // while keeping synthetic unit-test green bar valid as low-priority fallback
            sc = Math.min(sc, 35);
        }
        float candX = cx / (float) w;
        float candSelfY = (y / (float) h) + 0.085f;
        if (Math.hypot(candX - trackedSelfX, candSelfY - trackedSelfY) < 0.14f) {
            sc += 12;
        }
        return sc;
    }

    private float processCrimsonBar(int[] argb, int w, int h, int cx, int y,
                                    int run, int minRun, Observation obs, float currentBestEnemyRange) {
        // Reject thick crimson UI buttons AND tall red floating damage popups (e.g. "2440" spans 5+ red rows);
        // real brawler/crate HP bars at 320px are only 1-3px tall
        int vRed = 0;
        int nearRed = 0;
        int farAboveRed = 0;
        int farBelowRed = 0;
        for (int dy = -6; dy <= 6; dy++) {
            int py = y + dy;
            if (py < 0 || py >= h) continue;
            int row = py * w;
            boolean rowHasRed = false;
            for (int dx = -4; dx <= 4; dx += 2) {
                int px = clampInt(cx + dx, 0, w - 1);
                if (isCrimsonHpPixel(argb[row + px])) {
                    rowHasRed = true;
                    break;
                }
            }
            if (rowHasRed) {
                if (Math.abs(dy) <= 2) nearRed++;
                if (Math.abs(dy) <= 4) vRed++;
                if (dy <= -4) farAboveRed++;
                if (dy >= 4) farBelowRed++;
            }
        }
        int whiteAboveBar = 0;
        int darkOutline = 0;
        for (int dy = -3; dy <= 2; dy++) {
            int py = y + dy;
            if (py < 0 || py >= h) continue;
            int r2 = py * w;
            for (int dx = -6; dx <= 7; dx++) {
                int px = clampInt(cx + dx, 0, w - 1);
                int c = argb[r2 + px];
                int r = (c >> 16) & 0xFF;
                int g = (c >> 8) & 0xFF;
                int b = c & 0xFF;
                int luma = (r * 77 + g * 150 + b * 29) >> 8;
                if (dy >= -2 && luma < 58) {
                    darkOutline++;
                }
                if (dy <= 0 && dx >= -4 && dx <= 6) {
                    int maxC = Math.max(r, Math.max(g, b));
                    int minC = Math.min(r, Math.min(g, b));
                    // Pure crisp white HP digits (rejects light grey/beige/snow highlights above plain wooden crates!)
                    if (r > 205 && g > 205 && b > 205 && (maxC - minC) < 35) {
                        whiteAboveBar++;
                    }
                }
            }
        }
        // Reject thick UI buttons and 4+ row tall red damage popups (e.g. "2440", which have 0 white HP digits above)
        if (nearRed >= 4 || vRed >= 5 || (vRed >= 4 && whiteAboveBar < 2)
                || ((farAboveRed >= 2 || farBelowRed >= 2) && (run >= 14 || nearRed >= 3))) {
            return currentBestEnemyRange;
        }

        // Classify Showdown Power Cube Crate by wooden tan/orange cube directly underneath HP bar.
        // For low-HP crates (run 1..4, left-aligned red sliver), scan slightly right (dx = -1..+10) to cover the crate center.
        int dx0 = run < minRun ? -1 : -5;
        int dx1 = run < minRun ? 10 : 5;
        int tanWoodHits = 0;
        for (int dy = 3; dy <= 15 && (y + dy) < h; dy++) {
            int row = (y + dy) * w;
            for (int dx = dx0; dx <= dx1; dx++) {
                int px = clampInt(cx + dx, 0, w - 1);
                int c = argb[row + px];
                int r = (c >> 16) & 0xFF;
                int g = (c >> 8) & 0xFF;
                int b = c & 0xFF;
                if (r > 185 && g > 105 && g < 182 && b > 55 && b < 135 && (r - g) > 45 && (g - b) > 18) {
                    tanWoodHits++;
                }
            }
        }

        if (run < minRun) {
            int darkRight = 0;
            int row = y * w;
            for (int dx = 2; dx <= 10; dx++) {
                int px = clampInt(cx + dx, 0, w - 1);
                int c = argb[row + px];
                int luma = (((c >> 16) & 0xFF) * 77 + ((c >> 8) & 0xFF) * 150 + (c & 0xFF) * 29) >> 8;
                if (luma < 68) darkRight++;
            }
            // Low-HP Power Cube crate (e.g. "1020") MUST have crisp white HP digits + black bar outline + dark empty HP bar right;
            // rejects plain wooden wall crates that have no HP bar!
            if (tanWoodHits >= 12 && whiteAboveBar >= 2 && darkRight >= 3 && darkOutline >= 5 && nearRed <= 3 && vRed <= 3) {
                float boxCenterNx = Math.min(0.95f, (cx + 4f) / w);
                recordPowerBoxCandidate(obs, boxCenterNx, y / (float) h);
                return currentBestEnemyRange;
            }
            // Also detect low-HP enemy brawlers (2..4px red left sliver + dark empty HP bar right + white digits above)
            if (run >= 2 && nearRed <= 2 && vRed <= 2 && farAboveRed == 0 && farBelowRed == 0
                    && darkRight >= 4 && whiteAboveBar >= 3) {
                float enCenterNx = Math.min(0.95f, (cx + 4f) / w);
                recordEnemyCandidate(obs, enCenterNx, y / (float) h, currentBestEnemyRange);
                return obs.hasEnemy ? Math.min(currentBestEnemyRange, obs.enemyRange) : currentBestEnemyRange;
            }
            return currentBestEnemyRange;
        }

        float barNx = cx / (float) w;
        float barNy = y / (float) h;
        if (tanWoodHits >= 11) {
            // Only real Power Cube crates have BOTH crisp white HP digits (8500/6000/3060) AND solid black HP-bar border
            // AND a thin horizontal HP bar (vRed <= 3); plain wooden wall crates fail this and are rejected completely!
            if (whiteAboveBar >= 2 && darkOutline >= 5 && nearRed <= 3 && vRed <= 3) {
                recordPowerBoxCandidate(obs, barNx, barNy);
            }
            return currentBestEnemyRange;
        }

        recordEnemyCandidate(obs, barNx, barNy, currentBestEnemyRange);
        return obs.hasEnemy ? Math.min(currentBestEnemyRange, obs.enemyRange) : currentBestEnemyRange;
    }

    // 2D block-shift on the 48x27 luma grid: distinguishes true map scrolling from wall/water stuck wiggle
    private boolean detectCameraScroll() {
        long zeroSad = 0L;
        long bestSad = Long.MAX_VALUE;
        int bestDx = 0;
        int bestDy = 0;
        for (int dy = -2; dy <= 2; dy++) {
            for (int dx = -2; dx <= 2; dx++) {
                long sad = 0L;
                for (int gy = 6; gy <= 20; gy++) {
                    int dstRow = gy * GRID_W;
                    int srcRow = (gy + dy) * GRID_W;
                    for (int gx = 9; gx <= 38; gx++) {
                        if (gx >= 20 && gx <= 27 && gy >= 10 && gy <= 16) continue;
                        sad += Math.abs(currLuma[dstRow + gx] - prevLuma[srcRow + gx + dx]);
                    }
                }
                if (dx == 0 && dy == 0) zeroSad = sad;
                if (sad < bestSad) {
                    bestSad = sad;
                    bestDx = dx;
                    bestDy = dy;
                }
            }
        }
        boolean moved = (bestDx != 0 || bestDy != 0) && zeroSad > 0L && (bestSad * 100L) < (zeroSad * 88L);
        lastCamDx = moved ? bestDx : 0;
        lastCamDy = moved ? bestDy : 0;
        return moved;
    }

    // Multi-theme Brawl Stars Showdown bush classifier:
    // Covers classic green grass, spooky/mortuary teal bushes, desert golden-yellow/olive bushes,
    // and 50%-transparent faded bushes when Shelly stands inside them.
    static boolean isBushPixel(int r, int g, int b, boolean allowFaded) {
        // Never treat neon-green acid rivers or pastel mint poison gas as bushes
        if (g > 185 && r < 72 && b > 35 && b < 115 && (g - r) > 130 && (g - b) > 95) return false;
        if (g > 205 && r > 118 && r < 198 && b > 105 && b < 178 && (g - r) > 42 && (g - b) > 52) return false;
        // Never treat blue water ponds as bushes
        if (b > g + 22 && b > 150 && r < 95 && (b - r) > 95) return false;

        // Never treat bright metallic/neon green industrial sewer pipes as bushes
        if (g > 192 && r < 68 && (g - r) > 125) return false;

        if (!allowFaded) {
            boolean greenBush = g > 108 && g < 200 && r >= 15 && r < 130 && b < 110
                    && (g - r) > 36 && (g - b) > 36;
            boolean tealBush = g > 88 && g < 205 && b > 80 && b < 198 && r < 88
                    && (g - r) > 38 && (b - r) > 28 && (b - g) <= 22;
            boolean desertBush = r > 155 && r < 245 && g > 148 && g < 232 && b < 68
                    && (r - g) <= 28 && (g - r) <= 20 && (g - b) > 95 && (r - b) > 95;
            return greenBush || tealBush || desertBush;
        }
        // Faded/semi-transparent bush pixels blended over dark or sandy floor when player is inside
        boolean fadedGreen = g > 85 && g < 205 && r < 135 && b < 115
                && (g - r) > 26 && (g - b) > 24;
        boolean fadedTeal = g > 72 && g < 205 && b > 68 && b < 198 && r < 92
                && (g - r) > 26 && (b - r) > 20 && (b - g) <= 24;
        boolean fadedDesert = r > 150 && r < 240 && g > 145 && g < 228 && b < 72
                && (r - g) <= 24 && (g - r) <= 20 && (g - b) > 85 && (r - b) > 85;
        return fadedGreen || fadedTeal || fadedDesert;
    }

    private void resolveBushClusterAndInBush(int[] argb, int width, int height,
                                             int stepX, int stepY, int nearBushHits, Observation obs) {
        // 1. Find nearest IN-BOUNDS real bush CLUSTER (>=1 adjacent bush neighbor) and aim at its 3x3 center.
        // Excludes decorative out-of-bounds border trees/grass beyond the arena fence when camera clamps at map edges!
        float minBushNx = obs.selfX < 0.43f ? Math.max(0.12f, obs.selfX - 0.08f) : 0.12f;
        float maxBushNx = obs.selfX > 0.57f ? Math.min(0.88f, obs.selfX + 0.08f) : 0.88f;
        float minBushNy = obs.selfY < 0.42f ? Math.max(0.14f, obs.selfY - 0.08f) : 0.14f;
        float maxBushNy = obs.selfY > 0.58f ? Math.min(0.86f, obs.selfY + 0.08f) : 0.86f;

        float bestDist = 9f;
        int bestGx = -1;
        int bestGy = -1;
        for (int gy = 1; gy < GRID_H - 1; gy++) {
            int py = Math.min(height - 1, gy * stepY + stepY / 2);
            float ny = py / (float) height;
            if (ny < minBushNy || ny > maxBushNy) continue;
            for (int gx = 1; gx < GRID_W - 1; gx++) {
                int idx = gy * GRID_W + gx;
                if (!bushGrid[idx]) continue;
                int neighbors = (bushGrid[idx - 1] ? 1 : 0) + (bushGrid[idx + 1] ? 1 : 0)
                        + (bushGrid[idx - GRID_W] ? 1 : 0) + (bushGrid[idx + GRID_W] ? 1 : 0);
                if (neighbors < 1) continue;
                int px = Math.min(width - 1, gx * stepX + stepX / 2);
                float nx = px / (float) width;
                if (nx < minBushNx || nx > maxBushNx) continue;
                float dx = nx - obs.selfX;
                float dy = ny - obs.selfY;
                float range = computeShellyRange(dx, dy);
                if (range > 0.14f && range < bestDist) {
                    bestDist = range;
                    bestGx = gx;
                    bestGy = gy;
                }
            }
        }
        if (bestGx >= 0) {
            float sumX = 0f;
            float sumY = 0f;
            int cnt = 0;
            for (int oy = -2; oy <= 2; oy++) {
                int gy = bestGy + oy;
                if (gy < 0 || gy >= GRID_H) continue;
                for (int ox = -2; ox <= 2; ox++) {
                    int gx = bestGx + ox;
                    if (gx < 0 || gx >= GRID_W || !bushGrid[gy * GRID_W + gx]) continue;
                    int px = Math.min(width - 1, gx * stepX + stepX / 2);
                    int py = Math.min(height - 1, gy * stepY + stepY / 2);
                    float nx = px / (float) width;
                    float ny = py / (float) height;
                    if (nx < minBushNx || nx > maxBushNx || ny < minBushNy || ny > maxBushNy) continue;
                    sumX += nx;
                    sumY += ny;
                    cnt++;
                }
            }
            if (cnt > 0) {
                obs.hasBush = true;
                obs.bushX = sumX / cnt;
                obs.bushY = sumY / cnt;
                obs.bushDx = obs.bushX - obs.selfX;
                obs.bushDy = obs.bushY - obs.selfY;
                obs.bushRange = computeShellyRange(obs.bushDx, obs.bushDy);
            }
        }

        // 2. Dense ring scan tightly around player's feet (tolerating 50% semi-transparent bushes when hidden inside!)
        int ringHits = 0;
        int ringTotal = 0;
        int x0 = clampInt((int) ((obs.selfX - 0.066f) * width), 0, width - 1);
        int x1 = clampInt((int) ((obs.selfX + 0.066f) * width), 0, width - 1);
        int y0 = clampInt((int) ((obs.selfY - 0.048f) * height), 0, height - 1);
        int y1 = clampInt((int) ((obs.selfY + 0.056f) * height), 0, height - 1);
        for (int y = y0; y <= y1; y += 2) {
            float dy = (y / (float) height) - obs.selfY;
            int row = y * width;
            for (int x = x0; x <= x1; x += 2) {
                float dx = (x / (float) width) - obs.selfX;
                // Exclude player's own body & neon-green foot circle directly at center (prevents false "inBush" on empty floor!)
                if (Math.abs(dx) < 0.044f && dy > -0.042f && dy < 0.044f) continue;
                ringTotal++;
                int c = argb[row + x];
                if (isBushPixel((c >> 16) & 0xFF, (c >> 8) & 0xFF, c & 0xFF, true)) {
                    ringHits++;
                }
            }
        }
        obs.inBush = nearBushHits >= 3 || (ringTotal > 0 && (ringHits / (float) ringTotal) >= 0.42f);
    }

    /**
     * Detects when MediaProjection is capturing our own opaque Bot-Vision overlay (0xFF0B0A14)
     * because the user picked "Whole Screen" instead of "Single App -> Brawl Stars".
     */
    public static boolean isBotVisionOverlayBlindingCapture(int[] argb, int w, int h) {
        if (argb == null || w < 32 || h < 32 || argb.length < w * h) return false;
        int bgHits = 0;
        int total = 0;
        int stepX = Math.max(2, w / 24);
        int stepY = Math.max(2, h / 14);
        for (int y = h / 6; y < (h * 5) / 6; y += stepY) {
            int row = y * w;
            for (int x = w / 6; x < (w * 5) / 6; x += stepX) {
                total++;
                int c = argb[row + x];
                int r = (c >> 16) & 0xFF;
                int g = (c >> 8) & 0xFF;
                int b = c & 0xFF;
                // Match BOT_VISION_BG_COLOR (11, 10, 20) OR solid black FLAG_SECURE occlusion
                if (r <= 24 && g <= 22 && b <= 34) {
                    bgHits++;
                }
            }
        }
        return total > 0 && (bgHits / (float) total) >= 0.58f;
    }

    private static boolean isNearPoisonGasCell(TextMapEngine.SceneText st, int gx, int gy) {
        for (int dy = -1; dy <= 1; dy++) {
            for (int dx = -1; dx <= 1; dx++) {
                if (st.at(gx + dx, gy + dy) == 'X') return true;
            }
        }
        return false;
    }

    private static boolean isInsideOverlay(float nx, float ny, BotConfig cfg) {
        if (cfg == null) return false;
        boolean inPill = cfg.overlayNx0 >= -0.05f
                && nx >= cfg.overlayNx0 && nx <= cfg.overlayNx1
                && ny >= cfg.overlayNy0 && ny <= cfg.overlayNy1;
        if (inPill) return true;
        return cfg.showRadar && cfg.radarHudNx0 >= -0.05f
                && nx >= cfg.radarHudNx0 && nx <= cfg.radarHudNx1
                && ny >= cfg.radarHudNy0 && ny <= cfg.radarHudNy1;
    }

    private static boolean isAmmoOrange(int r, int g, int b) {
        return r > 138 && g > 52 && g < 172 && b < 132 && (r - b) > 42 && (r - g) > 25;
    }

    private static boolean isCrimsonHpPixel(int c) {
        int r = (c >> 16) & 0xFF;
        int g = (c >> 8) & 0xFF;
        int b = c & 0xFF;
        // Include both bright crimson HP (R>168) and digit-outline-darkened crimson HP (R>136, G<48)
        // Pink brick walls have G~125, safely rejected by G<56
        return (r > 168 && g < 58 && b < 112 && (r - g) > 120 && (r - b) > 85)
                || (r > 136 && g < 48 && b < 95 && (r - g) > 105 && (r - b) > 75);
    }

    private static boolean hasUnchargedCombatHud(int[] argb, int w, int h) {
        // Steel-blue Super skull circle at (0.665..0.730, 0.68..0.81):
        // Must contain steel-blue circle + dark navy outer ring + bright white skull pixels
        // (rejects flat blue "Место: X" background & teal bushes!)
        int sx0 = clampInt((int) (w * 0.665f), 0, w - 1);
        int sx1 = clampInt((int) (w * 0.730f), 0, w - 1);
        int sy0 = clampInt((int) (h * 0.68f), 0, h - 1);
        int sy1 = clampInt((int) (h * 0.81f), 0, h - 1);
        int supHits = 0;
        int supDark = 0;
        int supWhite = 0;
        int supTot = 0;
        for (int y = sy0; y <= sy1; y++) {
            int row = y * w;
            for (int x = sx0; x <= sx1; x++) {
                supTot++;
                int c = argb[row + x];
                int r = (c >> 16) & 0xFF;
                int g = (c >> 8) & 0xFF;
                int b = c & 0xFF;
                int luma = (r * 77 + g * 150 + b * 29) >> 8;
                if (b > 115 && g > 85 && r < 105 && (b - r) > 35) supHits++;
                if (luma < 58 && b >= r) supDark++;
                if (r > 140 && g > 155 && b > 170) supWhite++;
            }
        }
        if (supTot > 0 && (supHits / (float) supTot) >= 0.12f
                && (supDark / (float) supTot) >= 0.08f
                && (supWhite / (float) supTot) >= 0.015f) {
            return true;
        }

        // Purple Hypercharge ring at (0.610..0.675, 0.82..0.95):
        // Must also contain dark button interior + bright white flame icon (rejects purple walls on Поражение!)
        int hx0 = clampInt((int) (w * 0.610f), 0, w - 1);
        int hx1 = clampInt((int) (w * 0.675f), 0, w - 1);
        int hy0 = clampInt((int) (h * 0.82f), 0, h - 1);
        int hy1 = clampInt((int) (h * 0.95f), 0, h - 1);
        int hypHits = 0;
        int hypDark = 0;
        int hypWhite = 0;
        int hypTot = 0;
        for (int y = hy0; y <= hy1; y++) {
            int row = y * w;
            for (int x = hx0; x <= hx1; x++) {
                hypTot++;
                int c = argb[row + x];
                int r = (c >> 16) & 0xFF;
                int g = (c >> 8) & 0xFF;
                int b = c & 0xFF;
                int luma = (r * 77 + g * 150 + b * 29) >> 8;
                if (b > 135 && r > 75 && (b - g) > 48) hypHits++;
                if (luma < 55) hypDark++;
                if (r > 150 && g > 140 && b > 175) hypWhite++;
            }
        }
        return hypTot > 0 && (hypHits / (float) hypTot) >= 0.10f
                && (hypDark / (float) hypTot) >= 0.08f
                && (hypWhite / (float) hypTot) >= 0.015f;
    }

    private static boolean detectLoadingSplashBar(int[] argb, int w, int h) {
        // Brawl Stars loading splash screen: horizontal orange-coral progress bar centered at [0.40..0.60, 0.90..0.96]
        int x0 = clampInt((int) (w * 0.40f), 0, w - 1);
        int x1 = clampInt((int) (w * 0.60f), 0, w - 1);
        int y0 = clampInt((int) (h * 0.90f), 0, h - 1);
        int y1 = clampInt((int) (h * 0.96f), 0, h - 1);
        int coralHits = 0;
        int total = 0;
        for (int y = y0; y <= y1; y++) {
            int row = y * w;
            for (int x = x0; x <= x1; x += 2) {
                total++;
                int c = argb[row + x];
                int r = (c >> 16) & 0xFF;
                int g = (c >> 8) & 0xFF;
                int b = c & 0xFF;
                if (r > 180 && g > 72 && g < 155 && b < 98 && (r - b) > 105 && (r - g) > 55) {
                    coralHits++;
                }
            }
        }
        return total > 0 && (coralHits / (float) total) >= 0.24f;
    }

    private static boolean detectMatchmakingCancelButton(int[] argb, int w, int h) {
        // Matchmaking screen ("Найдено игроков: X из 10"):
        // 1) Active search: big crimson-red "Выйти" cancel button at bottom-left [0.12..0.26, 0.85..0.97]
        int x0 = clampInt((int) (w * 0.12f), 0, w - 1);
        int x1 = clampInt((int) (w * 0.26f), 0, w - 1);
        int y0 = clampInt((int) (h * 0.85f), 0, h - 1);
        int y1 = clampInt((int) (h * 0.97f), 0, h - 1);
        int redHits = 0;
        int greyHits = 0;
        int total = 0;
        for (int y = y0; y <= y1; y += 2) {
            int row = y * w;
            for (int x = x0; x <= x1; x += 2) {
                total++;
                int c = argb[row + x];
                int r = (c >> 16) & 0xFF;
                int g = (c >> 8) & 0xFF;
                int b = c & 0xFF;
                if (r > 185 && g < 72 && b < 85 && (r - g) > 120) {
                    redHits++;
                }
                int maxC = Math.max(r, Math.max(g, b));
                int minC = Math.min(r, Math.min(g, b));
                if (r > 78 && r < 148 && (maxC - minC) < 26) {
                    greyHits++;
                }
            }
        }
        if (total > 0 && (redHits / (float) total) >= 0.20f) {
            return true;
        }
        // 2) "10 из 10" lock-in: greyed-out bottom-left "Выйти" + solid black bottom tip strip [0.28..0.80, 0.90..0.99]
        if (total > 0 && (greyHits / (float) total) >= 0.24f) {
            int bx0 = clampInt((int) (w * 0.28f), 0, w - 1);
            int bx1 = clampInt((int) (w * 0.80f), 0, w - 1);
            int by0 = clampInt((int) (h * 0.90f), 0, h - 1);
            int by1 = clampInt((int) (h * 0.99f), 0, h - 1);
            int blackHits = 0;
            int bTot = 0;
            for (int y = by0; y <= by1; y += 2) {
                int row = y * w;
                for (int x = bx0; x <= bx1; x += 3) {
                    bTot++;
                    int c = argb[row + x];
                    int luma = (((c >> 16) & 0xFF) * 77 + ((c >> 8) & 0xFF) * 150 + (c & 0xFF) * 29) >> 8;
                    if (luma < 26) blackHits++;
                }
            }
            if (bTot > 0 && (blackHits / (float) bTot) >= 0.52f) {
                return true;
            }
        }
        return false;
    }

    private static void detectPlayAgainButton(int[] argb, int w, int h, boolean allowBottomCenter, Observation obs) {
        // Tight sliding-window scan along the bottom button bar (y=0.82..0.97, safely below Super button at y<=0.81):
        // Detects BOTH large Lobby "ІГРАТЬ"/"ГРАТИ" AND smaller results-screen "ГРАТИ ЗНОВУ" anywhere from x=0.30..0.98,
        // completely unaffected by 10% black letterbox bars or adjacent blue "ВИЙТИ" buttons!
        float startNx = allowBottomCenter ? 0.30f : 0.68f;
        float winW = 0.14f;
        float winH = 0.11f;
        float bestRatio = 0f;
        float bestCx = 0f;
        float bestCy = 0f;

        for (float wy0 = 0.82f; wy0 <= 0.865f; wy0 += 0.04f) {
            for (float wx0 = startNx; wx0 <= 0.98f - winW + 0.005f; wx0 += 0.045f) {
                int x0 = clampInt((int) (w * wx0), 0, w - 1);
                int x1 = clampInt((int) (w * Math.min(0.98f, wx0 + winW)), 0, w - 1);
                int y0 = clampInt((int) (h * wy0), 0, h - 1);
                int y1 = clampInt((int) (h * Math.min(0.975f, wy0 + winH)), 0, h - 1);
                long sumX = 0;
                long sumY = 0;
                int hits = 0;
                int total = 0;
                for (int y = y0; y <= y1; y += 2) {
                    int row = y * w;
                    for (int x = x0; x <= x1; x += 2) {
                        total++;
                        int c = argb[row + x];
                        int r = (c >> 16) & 0xFF;
                        int g = (c >> 8) & 0xFF;
                        int b = c & 0xFF;
                        if (r > 198 && g > 135 && b < 88 && (r - b) > 125) {
                            sumX += x;
                            sumY += y;
                            hits++;
                        }
                    }
                }
                if (total > 0) {
                    float ratio = hits / (float) total;
                    if (ratio > bestRatio) {
                        bestRatio = ratio;
                        bestCx = hits > 0 ? ((sumX / (float) hits) / w) : (wx0 + winW * 0.5f);
                        bestCy = hits > 0 ? ((sumY / (float) hits) / h) : (wy0 + winH * 0.5f);
                    }
                }
            }
        }
        // Real yellow Play / Play Again button fills >=22% of a 0.14x0.11 window even with bold white text inside!
        if (bestRatio >= 0.22f) {
            obs.hasLobbyPlayBtn = true;
            obs.playBtnX = clamp(bestCx, 0.34f, 0.95f);
            obs.playBtnY = clamp(bestCy, 0.84f, 0.95f);
        }
    }

    private static void detectShowdownBlueExitButton(int[] argb, int w, int h, Observation obs) {
        // Standard blue Showdown Exit button (bottom-right or bottom-center)
        if (scanBlueExitBox(argb, w, h, 0.72f, 0.80f, 0.97f, 0.97f, obs)) {
            return;
        }
        scanBlueExitBox(argb, w, h, 0.36f, 0.82f, 0.64f, 0.97f, obs);
    }

    private static boolean scanBlueExitBox(int[] argb, int w, int h,
                                           float nx0, float ny0, float nx1, float ny1,
                                           Observation obs) {
        int x0 = clampInt((int) (w * nx0), 0, w - 1);
        int x1 = clampInt((int) (w * nx1), 0, w - 1);
        int y0 = clampInt((int) (h * ny0), 0, h - 1);
        int y1 = clampInt((int) (h * ny1), 0, h - 1);
        long sumX = 0;
        long sumY = 0;
        int hits = 0;
        int total = 0;
        for (int y = y0; y <= y1; y += 2) {
            for (int x = x0; x <= x1; x += 2) {
                total++;
                int c = argb[y * w + x];
                int r = (c >> 16) & 0xFF;
                int g = (c >> 8) & 0xFF;
                int b = c & 0xFF;
                if (b > 175 && g > 95 && r < 95 && (b - r) > 95) {
                    sumX += x;
                    sumY += y;
                    hits++;
                }
            }
        }
        if (total > 0 && (hits / (float) total) > 0.14f) {
            obs.hasExitBtn = true;
            obs.exitBtnX = (sumX / (float) hits) / w;
            obs.exitBtnY = (sumY / (float) hits) / h;
            return true;
        }
        return false;
    }

    private static boolean scanCustomExitBoxFloorIndependent(int[] argb, int w, int h, Observation obs) {
        // Works on ANY map floor color (purple, green gas, acid water, sand, bushes):
        // Checks isolated white trapezoid border + "Выйти" text inside [0.492..0.546, 0.892..0.955]
        // while rejecting wide pre-match intro text ("Каждый сам за себя!") that spills into [0.435..0.480] & [0.558..0.603].
        int y0 = clampInt((int) (h * 0.892f), 0, h - 1);
        int y1 = clampInt((int) (h * 0.955f), 0, h - 1);
        int ix0 = clampInt((int) (w * 0.492f), 0, w - 1);
        int ix1 = clampInt((int) (w * 0.546f), 0, w - 1);
        int lx0 = clampInt((int) (w * 0.435f), 0, w - 1);
        int lx1 = clampInt((int) (w * 0.480f), 0, w - 1);
        int rx0 = clampInt((int) (w * 0.558f), 0, w - 1);
        int rx1 = clampInt((int) (w * 0.603f), 0, w - 1);

        int inWhite = 0;
        int inTot = 0;
        int outWhite = 0;
        int outTot = 0;
        for (int y = y0; y <= y1; y++) {
            int row = y * w;
            for (int x = ix0; x <= ix1; x++) {
                inTot++;
                if (isNeutralWhiteUiPixel(argb[row + x])) inWhite++;
            }
            for (int x = lx0; x <= lx1; x++) {
                outTot++;
                if (isNeutralWhiteUiPixel(argb[row + x])) outWhite++;
            }
            for (int x = rx0; x <= rx1; x++) {
                outTot++;
                if (isNeutralWhiteUiPixel(argb[row + x])) outWhite++;
            }
        }
        if (inTot > 0 && outTot > 0) {
            float inRatio = inWhite / (float) inTot;
            float outRatio = outWhite / (float) outTot;
            if (inRatio >= 0.045f && inRatio <= 0.195f && outRatio < 0.065f && inRatio > outRatio * 2.2f) {
                obs.hasExitBtn = true;
                obs.exitBtnX = 0.520f;
                obs.exitBtnY = 0.918f;
                return true;
            }
        }
        return false;
    }

    private static boolean isNeutralWhiteUiPixel(int c) {
        int r = (c >> 16) & 0xFF;
        int g = (c >> 8) & 0xFF;
        int b = c & 0xFF;
        int max = Math.max(r, Math.max(g, b));
        int min = Math.min(r, Math.min(g, b));
        return r > 148 && g > 142 && b > 148 && (max - min) < 58;
    }

    private static void recordPowerBoxCandidate(Observation obs, float barNx, float barNy) {
        float bodyNy = Math.min(0.93f, barNy + 0.068f);
        float dx = barNx - obs.selfX;
        float dy = bodyNy - obs.selfY;
        float range = computeShellyRange(dx, dy);
        if (!obs.hasPowerBox || range < obs.boxRange) {
            obs.hasPowerBox = true;
            obs.boxX = barNx;
            obs.boxY = bodyNy;
            obs.boxDx = dx;
            obs.boxDy = dy;
            obs.boxRange = range;
        }
    }

    private static void recordEnemyCandidate(Observation obs, float barNx, float barNy, float currentBestRange) {
        // Aim ~0.07*H below enemy's overhead HP bar so shells hit center of enemy hitbox
        float bodyNy = Math.min(0.93f, barNy + 0.070f);
        float dx = barNx - obs.selfX;
        float dy = bodyNy - obs.selfY;
        float range = computeShellyRange(dx, dy);
        if (range < currentBestRange) {
            obs.hasEnemy = true;
            obs.enemyX = barNx;
            obs.enemyY = bodyNy;
            obs.enemyDx = dx;
            obs.enemyDy = dy;
            obs.enemyRange = range;
        }
    }

    private static void detectHudButton(int[] argb, int w, int h,
                                        float nx0, float ny0, float nx1, float ny1,
                                        int kind, Observation obs) {
        int x0 = clampInt((int) (w * nx0), 0, w - 1);
        int x1 = clampInt((int) (w * nx1), 0, w - 1);
        int y0 = clampInt((int) (h * ny0), 0, h - 1);
        int y1 = clampInt((int) (h * ny1), 0, h - 1);
        long sumX = 0;
        long sumY = 0;
        int hits = 0;
        int auxA = 0;
        int auxB = 0;
        int darkCore = 0;
        for (int y = y0; y <= y1; y += 2) {
            for (int x = x0; x <= x1; x += 2) {
                int c = argb[y * w + x];
                int r = (c >> 16) & 0xFF;
                int g = (c >> 8) & 0xFF;
                int b = c & 0xFF;
                int luma = (r * 77 + g * 150 + b * 29) >> 8;
                boolean match = false;
                if (kind == 1) {
                    // Ready Golden Yellow Super circle: solid gold fill (yel>=16) or pulsing gold-white flash,
                    // rejecting partial 75-90% charge rings (which still have dark steel-blue interior darkCore>12) & battle cards!
                    if (r > 220 && g > 165 && b < 65 && (r - b) > 160) {
                        match = true;
                    }
                    if (r > 220 && g > 195 && b < 135 && (r - b) > 95) auxA++;
                    if (r > 175 && g > 195 && b > 205) auxB++;
                    // Count dark steel-blue uncharged core ONLY inside the Super button center (ignores teal bushes behind corners!)
                    if (b > 75 && b < 165 && g > 55 && g < 140 && r < 85 && (b - r) > 25 && luma < 120
                            && x >= (int) (w * 0.685f) && x <= (int) (w * 0.725f)
                            && y >= (int) (h * 0.71f) && y <= (int) (h * 0.78f)) {
                        darkCore++;
                    }
                } else if (kind == 2) {
                    // Ready Hypercharge: EITHER steady full electric-purple fill (>=22 hits, rejecting 40-95% thin arcs <=10)
                    // OR pulsing bright lavender-white ready halo (auxA>=34 && auxB>=15)!
                    if (b > 210 && r > 140 && g < 82 && (b - g) > 135) {
                        match = true;
                    }
                    if (r > 160 && b > 195 && g > 85 && g < 230 && (b - g) >= 18) {
                        auxA++;
                        if (!match) { sumX += x; sumY += y; }
                    }
                    if (r > 205 && g > 185 && b > 215 && b >= g) auxB++;
                } else if (kind == 3) {
                    // Bright Emerald Green Gadget circle (distinct from grass bush by cyan-emerald brightness)
                    match = g > 200 && r < 95 && b > 55 && b < 150 && (g - r) > 115;
                }
                if (match) {
                    sumX += x;
                    sumY += y;
                    hits++;
                }
            }
        }
        if (kind == 1) {
            boolean ready = darkCore <= 3 && (hits >= 16 || auxA >= 16 || (auxA >= 8 && auxB >= 4));
            if (ready) {
                obs.superReady = true;
                obs.liveSuperX = hits > 0 ? ((sumX / (float) hits) / w) : ((nx0 + nx1) * 0.5f);
                obs.liveSuperY = hits > 0 ? ((sumY / (float) hits) / h) : ((ny0 + ny1) * 0.5f);
            }
        } else if (kind == 2) {
            boolean steadyReady = hits >= 22;
            boolean pulseReady = auxA >= 34 && auxB >= 15;
            if (steadyReady || pulseReady) {
                int denom = Math.max(1, hits + auxA);
                obs.hyperReady = true;
                obs.liveHyperX = (sumX / (float) denom) / w;
                obs.liveHyperY = (sumY / (float) denom) / h;
            }
        } else if (kind == 3 && hits >= 5) {
            obs.gadgetReady = true;
            obs.liveGadgetX = (sumX / (float) hits) / w;
            obs.liveGadgetY = (sumY / (float) hits) / h;
        }
    }

    private static int clampInt(int v, int min, int max) {
        return Math.max(min, Math.min(max, v));
    }

    private static float clamp(float v, float min, float max) {
        return Math.max(min, Math.min(max, v));
    }
}
