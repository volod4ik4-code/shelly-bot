package com.bs.shellybot;

public final class ShellyVision {
    private static final int GRID_W = 48;
    private static final int GRID_H = 27;

    public static final class Observation {
        public boolean blindFallback;
        public boolean inMatch;
        public float selfHp = 0.9f;
        public boolean superReady;

        public boolean hasEnemy;
        public float enemyDx;
        public float enemyDy;
        public float enemyDist = 1.0f;
        public float enemyVelX;
        public float enemyVelY;

        public boolean hasThreat;
        public float threatDx;
        public float threatDy;

        public boolean hasBush;
        public boolean inBush;
        public float bushDx;
        public float bushDy;

        public float gasPushX;
        public float gasPushY;
        public float arenaMotion;
    }

    private final int[] prevProj = new int[GRID_W * GRID_H];
    private final int[] prevLuma = new int[GRID_W * GRID_H];
    private boolean hasPrevFrame = false;
    private float smoothedHp = 0.9f;
    private boolean hadPrevEnemy = false;
    private float prevEnemyDx;
    private float prevEnemyDy;
    private float prevEnemyBarDy;

    public Observation analyze(int[] argb, int width, int height, BotConfig cfg) {
        Observation obs = new Observation();
        if (argb == null || width < 32 || height < 32 || argb.length < width * height) {
            return obs;
        }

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
        int centerBushHits = 0;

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
                if (luma > 40 && luma < 225) arenaToneCount++;

                // Lobby bottom-right big yellow PLAY rectangle signature
                if (nx > 0.78f && nx < 0.96f && ny > 0.81f && ny < 0.96f) {
                    playSampleTotal++;
                    if (r > 215 && g > 145 && b < 68) {
                        playYellowCount++;
                    }
                }

                // Central arena floor motion (for stuck-on-wall detection)
                if (nx > 0.28f && nx < 0.72f && ny > 0.22f && ny < 0.76f) {
                    if (hasPrevFrame) {
                        motionAccum += Math.abs(luma - prevLuma[idx]);
                        motionSamples++;
                    }
                }
                prevLuma[idx] = luma;

                boolean inHud = ny < 0.12f
                        || (nx < 0.26f && ny > 0.56f)
                        || (nx > 0.70f && ny > 0.50f);

                // Showdown toxic green gas on borders -> push Shelly inward
                if (!inHud && (nx < 0.16f || nx > 0.84f || ny < 0.20f || ny > 0.84f)) {
                    if (g > 185 && r > 95 && r < 195 && b < 95 && (g - b) > 95) {
                        obs.gasPushX += (0.50f - nx) * 0.25f;
                        obs.gasPushY += (0.50f - ny) * 0.25f;
                    }
                }

                // Bush detection (saturated green map bushes)
                if (!inHud && g > 120 && (g - r) > 26 && (g - b) > 28 && r < 145) {
                    float dx = nx - 0.50f;
                    float dy = ny - 0.50f;
                    float d = (float) Math.hypot(dx, dy);
                    if (d < 0.08f) {
                        centerBushHits++;
                    }
                    if (d > 0.05f && d < bestBushDist) {
                        bestBushDist = d;
                        obs.hasBush = true;
                        obs.bushDx = dx;
                        obs.bushDy = dy;
                    }
                }

                // Moving enemy projectile detection (red/orange/magenta flash approaching Shelly)
                int projScore = (r > 195 && ((r - g > 65 && r - b > 65) || (b > 175 && r - g > 75))) ? (r + (b >> 1)) : 0;
                if (!inHud && hasPrevFrame && projScore > 210 && (projScore - prevProj[idx]) > 85) {
                    float dx = nx - 0.50f;
                    float dy = ny - 0.50f;
                    float d = (float) Math.hypot(dx, dy);
                    if (d > 0.05f && d < 0.32f && d < bestThreatDist) {
                        bestThreatDist = d;
                        obs.hasThreat = true;
                        obs.threatDx = dx;
                        obs.threatDy = dy;
                    }
                }
                prevProj[idx] = projScore;
            }
        }

        hasPrevFrame = true;
        obs.inBush = centerBushHits >= 2;
        obs.arenaMotion = motionSamples > 0 ? (motionAccum / motionSamples) : 4.0f;

        float gasMag = (float) Math.hypot(obs.gasPushX, obs.gasPushY);
        if (gasMag > 1.0f) {
            obs.gasPushX /= gasMag;
            obs.gasPushY /= gasMag;
        }

        // 2. Scan Shelly's own HP bar right above center (0.45..0.55, 0.29..0.46)
        int greenHp = 0;
        int lowRedHp = 0;
        int selfHudHits = 0;
        int x0 = (int) (width * 0.45f);
        int x1 = (int) (width * 0.55f);
        int y0 = (int) (height * 0.29f);
        int y1 = (int) (height * 0.46f);
        for (int y = y0; y <= y1; y += 2) {
            int rowGreen = 0;
            int rowLow = 0;
            for (int x = x0; x <= x1; x += 2) {
                int c = argb[y * width + x];
                int r = (c >> 16) & 0xFF;
                int g = (c >> 8) & 0xFF;
                int b = c & 0xFF;
                if (g > 175 && (g - r) > 40 && b < 165) {
                    rowGreen++;
                } else if (r > 195 && g > 55 && g < 165 && b < 75) {
                    rowLow++;
                }
            }
            if (rowGreen + rowLow >= 3) {
                selfHudHits++;
                greenHp += rowGreen;
                lowRedHp += rowLow;
            }
        }
        if (selfHudHits > 0) {
            float spanSamples = Math.max(1f, ((x1 - x0) / 2f) * selfHudHits);
            float rawRatio = (greenHp >= lowRedHp)
                    ? Math.min(1.0f, (greenHp * 1.45f) / spanSamples)
                    : Math.min(0.38f, (lowRedHp * 1.1f) / spanSamples);
            smoothedHp = smoothedHp * 0.65f + Math.max(0.15f, rawRatio) * 0.35f;
        }
        obs.selfHp = smoothedHp;

        // 3. Check Super button golden glow (adapted for 16:9 or 20:9 phone)
        float sx = cfg.effectiveSuperX(width, height);
        obs.superReady = countGoldenMatches(argb, width, height,
                sx - 0.04f, cfg.superY - 0.05f,
                sx + 0.04f, cfg.superY + 0.05f) >= 5;

        // 4. Scan for enemy horizontal red HP bars across the arena
        float bestEnemyDist = 9f;
        float bestEnemyBarDy = 0f;
        int minRun = Math.max(5, width / 52);
        int eyStart = (int) (height * 0.13f);
        int eyEnd = (int) (height * 0.88f);
        int exStart = (int) (width * 0.06f);
        int exEnd = (int) (width * 0.94f);

        for (int y = eyStart; y < eyEnd; y += 2) {
            float ny = y / (float) height;
            int run = 0;
            int runStartX = 0;
            for (int x = exStart; x < exEnd; x += 2) {
                float nx = x / (float) width;
                boolean excluded = (nx < 0.26f && ny > 0.56f)
                        || (nx > 0.70f && ny > 0.50f)
                        || (nx > 0.445f && nx < 0.555f && ny > 0.28f && ny < 0.48f);
                boolean isEnemyRed = false;
                if (!excluded) {
                    int c = argb[y * width + x];
                    int r = (c >> 16) & 0xFF;
                    int g = (c >> 8) & 0xFF;
                    int b = c & 0xFF;
                    isEnemyRed = r > 185 && g < 82 && b < 90 && (r - g) > 108 && (r - b) > 98;
                }
                if (isEnemyRed) {
                    if (run == 0) runStartX = x;
                    run++;
                } else {
                    if (run >= minRun) {
                        float barCenterNx = ((runStartX + x - 2) * 0.5f) / width;
                        float bodyNy = Math.min(0.90f, ny + 0.055f);
                        float dx = barCenterNx - 0.50f;
                        float dy = bodyNy - 0.50f;
                        float dist = (float) Math.hypot(dx, dy);
                        if (dist < bestEnemyDist) {
                            bestEnemyDist = dist;
                            bestEnemyBarDy = ny - 0.50f;
                            obs.hasEnemy = true;
                            obs.enemyDx = dx;
                            obs.enemyDy = dy;
                            obs.enemyDist = dist;
                        }
                    }
                    run = 0;
                }
            }
            if (run >= minRun) {
                float barCenterNx = ((runStartX + exEnd) * 0.5f) / width;
                float bodyNy = Math.min(0.90f, ny + 0.055f);
                float dx = barCenterNx - 0.50f;
                float dy = bodyNy - 0.50f;
                float dist = (float) Math.hypot(dx, dy);
                if (dist < bestEnemyDist) {
                    bestEnemyDist = dist;
                    bestEnemyBarDy = ny - 0.50f;
                    obs.hasEnemy = true;
                    obs.enemyDx = dx;
                    obs.enemyDy = dy;
                    obs.enemyDist = dist;
                }
            }
        }

        if (obs.hasEnemy) {
            if (obs.hasThreat && hadPrevEnemy
                    && Math.hypot(obs.threatDx - prevEnemyDx, obs.threatDy - prevEnemyBarDy) < 0.055f) {
                obs.hasThreat = false;
            }
            if (hadPrevEnemy) {
                obs.enemyVelX = clamp(obs.enemyDx - prevEnemyDx, -0.08f, 0.08f);
                obs.enemyVelY = clamp(obs.enemyDy - prevEnemyDy, -0.08f, 0.08f);
            }
            prevEnemyDx = obs.enemyDx;
            prevEnemyDy = obs.enemyDy;
            prevEnemyBarDy = bestEnemyBarDy;
            hadPrevEnemy = true;
        } else {
            hadPrevEnemy = false;
        }

        // Only pause on clear black loading screens or clear yellow Lobby PLAY rectangle
        boolean isBlackLoading = sampleTotal > 0 && (darkCount / (float) sampleTotal) > 0.65f;
        boolean hasLobbyPlayBtn = playSampleTotal > 4 && (playYellowCount / (float) playSampleTotal) > 0.45f;
        boolean hasVisibleScreen = sampleTotal > 0 && (arenaToneCount / (float) sampleTotal) > 0.20f;
        obs.inMatch = !isBlackLoading && !hasLobbyPlayBtn && hasVisibleScreen;

        return obs;
    }

    private static int countGoldenMatches(int[] argb, int w, int h,
                                          float nx0, float ny0, float nx1, float ny1) {
        int x0 = Math.max(0, (int) (w * nx0));
        int x1 = Math.min(w - 1, (int) (w * nx1));
        int y0 = Math.max(0, (int) (h * ny0));
        int y1 = Math.min(h - 1, (int) (h * ny1));
        int hits = 0;
        for (int y = y0; y <= y1; y += 2) {
            for (int x = x0; x <= x1; x += 2) {
                int c = argb[y * w + x];
                int r = (c >> 16) & 0xFF;
                int g = (c >> 8) & 0xFF;
                int b = c & 0xFF;
                if (r > 215 && g > 170 && b < 85) hits++;
            }
        }
        return hits;
    }

    private static float clamp(float v, float min, float max) {
        return Math.max(min, Math.min(max, v));
    }
}
