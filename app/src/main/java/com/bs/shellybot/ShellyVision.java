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
        public boolean hasLobbyPlayBtn;
        public float playBtnX = 0.87f;
        public float playBtnY = 0.90f;

        public boolean hasExitBtn;
        public float exitBtnX = 0.87f;
        public float exitBtnY = 0.90f;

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
        // 1.0f = exact max reach of Shelly's normal shotgun cone; <=0.45f = point-blank full burst
        public float enemyRange = 9.0f;
        public float enemyVelX;
        public float enemyVelY;

        public boolean hasThreat;
        public float threatDx;
        public float threatDy;

        public boolean hasBush;
        public boolean inBush;
        public float bushDx;
        public float bushDy;

        public float hazardPushX;
        public float hazardPushY;
        public float arenaMotion;
    }

    private final int[] prevProj = new int[GRID_W * GRID_H];
    private final int[] prevLuma = new int[GRID_W * GRID_H];
    private boolean hasPrevFrame = false;

    private float trackedSelfX = 0.50f;
    private float trackedSelfY = 0.50f;
    private float smoothedHp = 0.95f;
    private int lastAmmo = 3;

    private boolean hadPrevEnemy = false;
    private float prevEnemyX;
    private float prevEnemyY;
    private float prevEnemyBarY;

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

        // 1. Locate Shelly's unique bright neon-green self HP bar anywhere in the playfield
        // Measured from video: SelfGreenHP RGB = (89, 255, 57) -> G > 215, G - R > 75, G - B > 95
        long sumSelfX = 0;
        int selfGreenPixels = 0;
        int minGreenPy = height;
        int maxGreenPy = 0;
        int sx0 = (int) (width * 0.12f);
        int sx1 = (int) (width * 0.88f);
        int sy0 = (int) (height * 0.12f);
        int sy1 = (int) (height * 0.86f);

        for (int y = sy0; y < sy1; y++) {
            int rowHits = 0;
            int rowSumX = 0;
            for (int x = sx0; x < sx1; x++) {
                float nx = x / (float) width;
                float ny = y / (float) height;
                if (nx > 0.68f && ny > 0.72f) continue;

                int c = argb[y * width + x];
                int r = (c >> 16) & 0xFF;
                int g = (c >> 8) & 0xFF;
                int b = c & 0xFF;
                if (g > 210 && r > 55 && r < 175 && b > 35 && b < 150 && (g - r) > 70 && (g - b) > 85) {
                    rowHits++;
                    rowSumX += x;
                }
            }
            if (rowHits >= 4) {
                sumSelfX += rowSumX;
                selfGreenPixels += rowHits;
                if (y < minGreenPy) minGreenPy = y;
                if (y > maxGreenPy) maxGreenPy = y;
            }
        }

        float barCenterX;
        float barCenterY;
        if (selfGreenPixels >= 5 && maxGreenPy >= minGreenPy) {
            barCenterX = (sumSelfX / (float) selfGreenPixels) / width;
            barCenterY = (minGreenPy / (float) height) + 0.035f;
            trackedSelfX = clamp(barCenterX, 0.10f, 0.90f);
            // If green foot ring was also captured (span > 0.10*H), Shelly's feet are near maxGreenPy - 0.035*H
            float spanNy = (maxGreenPy - minGreenPy) / (float) height;
            trackedSelfY = spanNy > 0.10f
                    ? clamp((maxGreenPy / (float) height) - 0.035f, 0.18f, 0.90f)
                    : clamp(barCenterY + 0.095f, 0.18f, 0.90f);

            int hpRowPy = clampInt((int) (barCenterY * height), 0, height - 1);
            int bxStart = Math.max(0, (int) ((barCenterX - 0.032f) * width));
            int bxEnd = Math.min(width - 1, (int) ((barCenterX + 0.032f) * width));
            int gCols = 0;
            int totCols = 0;
            for (int x = bxStart; x <= bxEnd; x++) {
                totCols++;
                int c = argb[hpRowPy * width + x];
                int g = (c >> 8) & 0xFF;
                int b = c & 0xFF;
                if (g > 180 && (g - b) > 55) gCols++;
            }
            if (totCols > 0 && gCols >= 2) {
                float rawHp = clamp((gCols * 1.25f) / totCols, 0.20f, 1.0f);
                smoothedHp = smoothedHp * 0.6f + rawHp * 0.4f;
            }

            // Scan between top green HUD (minGreenPy) and Shelly's head (minGreenPy + 0.08*H) for 3 orange ammo slots
            int ammoY0 = clampInt(minGreenPy + 2, 0, height - 1);
            int ammoY1 = clampInt(minGreenPy + (int) (height * 0.085f), 0, height - 1);
            int detectedAmmo = 0;
            for (int slot = 0; slot < 3; slot++) {
                float slotNx = barCenterX - 0.015f + slot * 0.015f;
                int slotPx = clampInt((int) (slotNx * width), 1, width - 2);
                boolean slotFilled = false;
                for (int py = ammoY0; py <= ammoY1 && !slotFilled; py++) {
                    for (int dx = -1; dx <= 1 && !slotFilled; dx++) {
                        int c = argb[py * width + clampInt(slotPx + dx, 0, width - 1)];
                        int r = (c >> 16) & 0xFF;
                        int g = (c >> 8) & 0xFF;
                        int b = c & 0xFF;
                        if (r > 138 && g > 55 && g < 160 && b < 92 && (r - b) > 65 && (r - g) > 35) {
                            slotFilled = true;
                        }
                    }
                }
                if (slotFilled) detectedAmmo++;
            }
            lastAmmo = detectedAmmo;
        } else {
            // When HP drops critically low, bar turns red/orange -> decay smoothly toward center
            trackedSelfX = trackedSelfX * 0.85f + 0.50f * 0.15f;
            trackedSelfY = trackedSelfY * 0.85f + 0.50f * 0.15f;
            barCenterX = trackedSelfX;
            barCenterY = trackedSelfY - 0.095f;
        }

        obs.selfX = trackedSelfX;
        obs.selfY = trackedSelfY;
        obs.selfHp = smoothedHp;
        obs.ammoCount = lastAmmo;

        // 2. Grid scan: arena motion, bushes, water ponds, toxic gas, projectiles, lobby button
        int darkCount = 0;
        int arenaToneCount = 0;
        int sampleTotal = 0;
        int playYellowCount = 0;
        int playSampleTotal = 0;

        int stepX = Math.max(1, width / GRID_W);
        int stepY = Math.max(1, height / GRID_H);

        float motionAccum = 0f;
        int motionSamples = 0;
        float bestThreatDist = 9f;
        float bestBushDist = 9f;
        int nearBushHits = 0;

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

                // Lobby / Match-End bottom-right PLAY / EXIT yellow-orange rectangle
                if (nx > 0.78f && nx < 0.96f && ny > 0.82f && ny < 0.96f) {
                    playSampleTotal++;
                    if (r > 215 && g > 145 && b < 68) {
                        playYellowCount++;
                    }
                }

                if (nx > 0.25f && nx < 0.75f && ny > 0.20f && ny < 0.78f) {
                    if (hasPrevFrame) {
                        motionAccum += Math.abs(luma - prevLuma[idx]);
                        motionSamples++;
                    }
                }
                prevLuma[idx] = luma;

                boolean inHud = ny < 0.11f
                        || (nx < 0.25f && ny > 0.56f)
                        || (nx > 0.61f && ny > 0.60f)
                        || (nx > 0.41f && nx < 0.63f && ny > 0.86f); // bottom Training Cave buttons

                if (inHud) {
                    prevProj[idx] = 0;
                    continue;
                }

                float dx = nx - obs.selfX;
                float dy = ny - obs.selfY;
                float range = computeShellyRange(dx, dy);

                // Water pond avoidance! Measured from video: BlueWaterPond RGB=(40, 158, 219)
                if (b > 190 && g > 120 && g < 195 && r < 78 && (b - r) > 125 && range < 0.65f) {
                    float wgt = (0.70f - range) * 0.45f;
                    obs.hazardPushX -= (dx / Math.max(0.04f, range)) * wgt;
                    obs.hazardPushY -= (dy / Math.max(0.04f, range)) * wgt;
                }

                // Showdown toxic green gas on borders
                if ((nx < 0.16f || nx > 0.84f || ny < 0.18f || ny > 0.84f)
                        && g > 188 && r > 98 && r < 195 && b < 90 && (g - b) > 100) {
                    obs.hazardPushX += (0.50f - nx) * 0.30f;
                    obs.hazardPushY += (0.50f - ny) * 0.30f;
                }

                // Map bush detection: Measured GreenBush RGB=(51, 189, 50)
                if (g > 135 && r < 110 && b < 95 && (g - r) > 55 && (g - b) > 55) {
                    if (range < 0.28f) nearBushHits++;
                    if (range > 0.18f && range < bestBushDist) {
                        bestBushDist = range;
                        obs.hasBush = true;
                        obs.bushDx = dx;
                        obs.bushDy = dy;
                    }
                }

                // Fast incoming enemy projectile detection
                int projScore = (r > 200 && g < 95 && ((r - g > 110 && r - b > 75) || (b > 185 && r - g > 90)))
                        ? (r + (b >> 1)) : 0;
                if (hasPrevFrame && projScore > 215 && (projScore - prevProj[idx]) > 90) {
                    if (range > 0.15f && range < 1.15f && range < bestThreatDist) {
                        bestThreatDist = range;
                        obs.hasThreat = true;
                        obs.threatDx = dx;
                        obs.threatDy = dy;
                    }
                }
                prevProj[idx] = projScore;
            }
        }

        hasPrevFrame = true;
        obs.inBush = nearBushHits >= 2;
        obs.arenaMotion = motionSamples > 0 ? (motionAccum / motionSamples) : 4.0f;

        float hazMag = (float) Math.hypot(obs.hazardPushX, obs.hazardPushY);
        if (hazMag > 1.2f) {
            obs.hazardPushX = (obs.hazardPushX / hazMag) * 1.2f;
            obs.hazardPushY = (obs.hazardPushY / hazMag) * 1.2f;
        }

        // 3. Dynamically track HUD Super (Yellow), Hypercharge (Electric Purple), and Gadget (Emerald Green)
        detectHudButton(argb, width, height, 0.65f, 0.64f, 0.79f, 0.84f, 1, obs); // Yellow Super
        detectHudButton(argb, width, height, 0.58f, 0.78f, 0.72f, 0.96f, 2, obs); // Purple Hypercharge
        detectHudButton(argb, width, height, 0.74f, 0.77f, 0.93f, 0.96f, 3, obs); // Green Gadget

        // 4. Scan EVERY row & column (y++, x++) so 1px-tall downscaled HP bars (e.g. at 320x148) are never skipped!
        float bestEnemyRange = 99f;
        float bestEnemyBarY = 0f;
        int minRun = Math.max(5, width / 60);
        int eyStart = (int) (height * 0.02f);
        int eyEnd = (int) (height * 0.92f);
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
                        || (Math.abs(nx - barCenterX) < 0.048f && Math.abs(ny - barCenterY) < 0.045f);
                boolean isCrimsonHp = false;
                if (!excluded) {
                    int c = argb[y * width + x];
                    int r = (c >> 16) & 0xFF;
                    int g = (c >> 8) & 0xFF;
                    int b = c & 0xFF;
                    isCrimsonHp = r > 168 && g < 58 && b < 112 && (r - g) > 120 && (r - b) > 85;
                }
                if (isCrimsonHp) {
                    if (run == 0) runStartX = x;
                    run++;
                    lastRedX = x;
                    gap = 0;
                } else {
                    // Allow up to 2px white-digit text gap inside HP bar numbers (e.g. "78080", "4000")
                    if (run > 0 && gap < 2) {
                        gap++;
                    } else {
                        if (run >= minRun) {
                            recordEnemyCandidate(obs, ((runStartX + lastRedX) * 0.5f) / width, ny,
                                    bestEnemyRange);
                            if (obs.enemyRange < bestEnemyRange) {
                                bestEnemyRange = obs.enemyRange;
                                bestEnemyBarY = ny;
                            }
                        }
                        run = 0;
                        gap = 0;
                    }
                }
            }
            if (run >= minRun) {
                recordEnemyCandidate(obs, ((runStartX + lastRedX) * 0.5f) / width, ny, bestEnemyRange);
                if (obs.enemyRange < bestEnemyRange) {
                    bestEnemyRange = obs.enemyRange;
                    bestEnemyBarY = ny;
                }
            }
        }

        if (obs.hasEnemy) {
            if (obs.hasThreat && hadPrevEnemy
                    && Math.hypot(obs.threatDx - (prevEnemyX - obs.selfX),
                    obs.threatDy - (prevEnemyBarY - obs.selfY)) < 0.06f) {
                obs.hasThreat = false;
            }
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
        detectPlayAgainButton(argb, width, height, obs);
        // Only look for Showdown "Вийти" (Exit) button when Shelly is dead (no self HP bar) and Play Again isn't showing
        if (!obs.hasLobbyPlayBtn && selfGreenPixels < 5 && !isBlackLoading) {
            detectShowdownExitButton(argb, width, height, obs);
        }
        boolean hasVisibleScreen = sampleTotal > 0 && (arenaToneCount / (float) sampleTotal) > 0.20f;
        obs.inMatch = !isBlackLoading && !obs.hasLobbyPlayBtn && !obs.hasExitBtn && hasVisibleScreen;

        return obs;
    }

    private static void detectPlayAgainButton(int[] argb, int w, int h, Observation obs) {
        int x0 = clampInt((int) (w * 0.68f), 0, w - 1);
        int x1 = clampInt((int) (w * 0.97f), 0, w - 1);
        int y0 = clampInt((int) (h * 0.78f), 0, h - 1);
        int y1 = clampInt((int) (h * 0.97f), 0, h - 1);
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
                if (r > 210 && g > 145 && b < 75 && (r - b) > 140) {
                    sumX += x;
                    sumY += y;
                    hits++;
                }
            }
        }
        if (total > 0 && (hits / (float) total) > 0.14f) {
            obs.hasLobbyPlayBtn = true;
            obs.playBtnX = (sumX / (float) hits) / w;
            obs.playBtnY = (sumY / (float) hits) / h;
        }
    }

    private static void detectShowdownExitButton(int[] argb, int w, int h, Observation obs) {
        // Check bottom-right first (standard Showdown Exit), then bottom-center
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
        for (int y = y0; y <= y1; y += 2) {
            for (int x = x0; x <= x1; x += 2) {
                int c = argb[y * w + x];
                int r = (c >> 16) & 0xFF;
                int g = (c >> 8) & 0xFF;
                int b = c & 0xFF;
                boolean match = false;
                if (kind == 1) {
                    // Golden Yellow Super circle: R > 220, G > 165, B < 65
                    match = r > 220 && g > 165 && b < 65 && (r - b) > 160;
                } else if (kind == 2) {
                    // Electric Purple Hypercharge circle: B > 210, R > 140, G < 82
                    match = b > 210 && r > 140 && g < 82 && (b - g) > 135;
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
        if (hits >= 5) {
            float cx = (sumX / (float) hits) / w;
            float cy = (sumY / (float) hits) / h;
            if (kind == 1) {
                obs.superReady = true;
                obs.liveSuperX = cx;
                obs.liveSuperY = cy;
            } else if (kind == 2) {
                obs.hyperReady = true;
                obs.liveHyperX = cx;
                obs.liveHyperY = cy;
            } else if (kind == 3) {
                obs.gadgetReady = true;
                obs.liveGadgetX = cx;
                obs.liveGadgetY = cy;
            }
        }
    }

    private static int clampInt(int v, int min, int max) {
        return Math.max(min, Math.min(max, v));
    }

    private static float clamp(float v, float min, float max) {
        return Math.max(min, Math.min(max, v));
    }
}
