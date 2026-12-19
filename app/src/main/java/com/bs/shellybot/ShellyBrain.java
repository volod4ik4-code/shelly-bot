package com.bs.shellybot;

public final class ShellyBrain {

    public static final class Decision {
        public boolean active;
        public float moveX;
        public float moveY;
        public boolean fireAttack;
        public boolean fireSuper;
        public boolean autoTapAim;
        public float aimDx;
        public float aimDy;
        public String status;

        public static Decision idle(String status) {
            Decision d = new Decision();
            d.active = false;
            d.status = status;
            return d;
        }
    }

    private float virtualAmmo = 3.0f;
    private long lastTickMs = 0L;
    private long lastFireMs = 0L;
    private long lastBlindSuperMs = 0L;

    private int strafeSign = 1;
    private long nextStrafeFlipMs = 0L;

    private int dodgeSign = 1;
    private long dodgeLockUntilMs = 0L;

    private float roamAngle = 0.4f;
    private long nextRoamChangeMs = 0L;

    private int stuckTicks = 0;
    private long unstuckUntilMs = 0L;
    private int unstuckSign = 1;
    private boolean commandedMoveLastTick = false;

    public Decision decide(ShellyVision.Observation obs, BotConfig cfg, long nowMs) {
        if (!cfg.botEnabled) {
            commandedMoveLastTick = false;
            return Decision.idle("Пауза");
        }
        if (cfg.autoDetectMatch && !obs.blindFallback && !obs.inMatch) {
            commandedMoveLastTick = false;
            return Decision.idle("Лобі (авто-пауза)");
        }

        float dtSec = lastTickMs == 0L ? 0.1f : Math.min(0.5f, Math.max(0.02f, (nowMs - lastTickMs) / 1000f));
        lastTickMs = nowMs;
        virtualAmmo = Math.min(3.0f, virtualAmmo + dtSec / 1.5f);

        if (nowMs >= nextStrafeFlipMs) {
            strafeSign = -strafeSign;
            long jitter = 620L + ((nowMs * 37L) & 511L);
            nextStrafeFlipMs = nowMs + (cfg.highDodge ? (long) (jitter * 0.72f) : jitter);
        }

        // Blind patrol+weave fallback when Screen Capture permission wasn't granted
        if (obs.blindFallback) {
            return decideBlindFallback(cfg, nowMs);
        }

        // Wall / obstacle stuck check
        if (commandedMoveLastTick && obs.arenaMotion < 1.25f) {
            stuckTicks++;
            if (stuckTicks >= 5 && nowMs > unstuckUntilMs) {
                unstuckUntilMs = nowMs + 800L;
                unstuckSign = -unstuckSign;
                stuckTicks = 0;
            }
        } else {
            stuckTicks = Math.max(0, stuckTicks - 1);
        }

        Decision d = new Decision();
        d.active = true;

        float mx;
        float my;
        String stateLabel;

        // 1. Immediate bullet dodge if fast projectile is heading near Shelly
        if (obs.hasThreat) {
            if (nowMs > dodgeLockUntilMs) {
                float px = -obs.threatDy;
                float py = obs.threatDx;
                float scorePlus = px * obs.gasPushX + py * obs.gasPushY
                        - (obs.hasEnemy ? (px * obs.enemyDx + py * obs.enemyDy) : 0f);
                dodgeSign = scorePlus >= 0f ? 1 : -1;
                dodgeLockUntilMs = nowMs + 360L;
            }
            mx = -obs.threatDy * dodgeSign - obs.threatDx * 0.35f;
            my = obs.threatDx * dodgeSign - obs.threatDy * 0.35f;
            stateLabel = "Ухиляння!";
        } else {
            switch (cfg.mode) {
                case RUSH:
                    stateLabel = computeRushMove(obs, cfg, nowMs, d);
                    mx = d.moveX;
                    my = d.moveY;
                    break;
                case AMBUSH:
                    stateLabel = computeAmbushMove(obs, cfg, nowMs, d);
                    mx = d.moveX;
                    my = d.moveY;
                    break;
                case SURVIVAL:
                    stateLabel = computeSurvivalMove(obs, cfg, nowMs, d);
                    mx = d.moveX;
                    my = d.moveY;
                    break;
                case BALANCED:
                default:
                    stateLabel = computeBalancedMove(obs, cfg, nowMs, d);
                    mx = d.moveX;
                    my = d.moveY;
                    break;
            }
        }

        // Apply Showdown poison gas avoidance push
        if (Math.hypot(obs.gasPushX, obs.gasPushY) > 0.05f) {
            mx = mx * 0.55f + obs.gasPushX * 1.15f;
            my = my * 0.55f + obs.gasPushY * 1.15f;
            stateLabel = "Відхід від газу";
        }

        // Wall unstuck deflection
        if (nowMs < unstuckUntilMs && Math.hypot(mx, my) > 0.1f) {
            float rx = -my * unstuckSign - mx * 0.25f;
            float ry = mx * unstuckSign - my * 0.25f;
            mx = rx;
            my = ry;
            stateLabel = "Обхід стіни";
        }

        float moveMag = (float) Math.hypot(mx, my);
        if (moveMag > 0.08f) {
            d.moveX = mx / moveMag;
            d.moveY = my / moveMag;
            commandedMoveLastTick = true;
        } else {
            d.moveX = 0f;
            d.moveY = 0f;
            commandedMoveLastTick = false;
        }

        evaluateShellyFire(obs, cfg, nowMs, d);
        if (d.fireSuper) {
            stateLabel = "УЛЬТА ШЕЛЛІ!";
        } else if (d.fireAttack && !obs.hasThreat) {
            stateLabel = "Постріл";
        }
        d.status = stateLabel;
        return d;
    }

    private Decision decideBlindFallback(BotConfig cfg, long nowMs) {
        Decision d = new Decision();
        d.active = true;
        setRoamVector(nowMs, d);
        // Add zig-zag dodge weave on top of patrol vector
        float weave = (cfg.highDodge ? 0.65f : 0.35f) * strafeSign;
        float mx = d.moveX - d.moveY * weave;
        float my = d.moveY + d.moveX * weave;
        float mag = (float) Math.hypot(mx, my);
        if (mag > 0.01f) {
            d.moveX = mx / mag;
            d.moveY = my / mag;
        }
        d.autoTapAim = true;

        long fireInterval = (cfg.mode == BotConfig.Mode.RUSH) ? 1450L
                : (cfg.mode == BotConfig.Mode.SURVIVAL ? 2800L : 1950L);

        if (cfg.autoSuper && (nowMs - lastBlindSuperMs) > 5200L && cfg.mode != BotConfig.Mode.SURVIVAL) {
            d.fireSuper = true;
            lastBlindSuperMs = nowMs;
            lastFireMs = nowMs;
        } else if ((nowMs - lastFireMs) > fireInterval) {
            d.fireAttack = true;
            lastFireMs = nowMs;
        }
        d.status = "Авто-рух (без екрана)";
        return d;
    }

    private String computeRushMove(ShellyVision.Observation obs, BotConfig cfg, long nowMs, Decision out) {
        if (obs.hasEnemy) {
            if (obs.selfHp < 0.23f && !obs.superReady) {
                setRetreatVector(obs, out);
                return "Відступ (мало HP)";
            }
            float ex = obs.enemyDx / Math.max(0.001f, obs.enemyDist);
            float ey = obs.enemyDy / Math.max(0.001f, obs.enemyDist);
            if (obs.enemyDist > 0.11f) {
                float weave = (cfg.highDodge ? 0.58f : 0.36f) * strafeSign;
                out.moveX = ex - ey * weave;
                out.moveY = ey + ex * weave;
                return "Раш впритул";
            } else {
                out.moveX = -ey * strafeSign;
                out.moveY = ex * strafeSign;
                return "Впритул!";
            }
        }
        setRoamVector(nowMs, out);
        return "Пошук ворога";
    }

    private String computeBalancedMove(ShellyVision.Observation obs, BotConfig cfg, long nowMs, Decision out) {
        if (obs.hasEnemy) {
            boolean lowHp = obs.selfHp < 0.38f;
            boolean reloading = virtualAmmo < 0.85f && !obs.superReady;
            if (lowHp || (reloading && obs.enemyDist < 0.26f)) {
                setRetreatVector(obs, out);
                return lowHp ? "Відхід на хіл" : "Кайт (КД)";
            }

            float ex = obs.enemyDx / Math.max(0.001f, obs.enemyDist);
            float ey = obs.enemyDy / Math.max(0.001f, obs.enemyDist);
            float px = -ey * strafeSign;
            float py = ex * strafeSign;

            float idealDist = (cfg.autoSuper && obs.superReady) ? 0.17f : 0.24f;
            float radial = clamp((obs.enemyDist - idealDist) * 4.2f, -0.85f, 0.95f);
            float strafeWeight = cfg.highDodge ? 0.95f : 0.70f;

            out.moveX = ex * radial + px * strafeWeight;
            out.moveY = ey * radial + py * strafeWeight;
            return "Кайт і стрейф";
        }
        if (obs.selfHp < 0.65f && obs.hasBush && !obs.inBush) {
            out.moveX = obs.bushDx;
            out.moveY = obs.bushDy;
            return "У кущі на хіл";
        }
        setRoamVector(nowMs, out);
        return "Патруль";
    }

    private String computeAmbushMove(ShellyVision.Observation obs, BotConfig cfg, long nowMs, Decision out) {
        if (obs.hasEnemy && obs.enemyDist <= 0.23f && (obs.selfHp > 0.28f || obs.superReady)) {
            float ex = obs.enemyDx / Math.max(0.001f, obs.enemyDist);
            float ey = obs.enemyDy / Math.max(0.001f, obs.enemyDist);
            out.moveX = ex - ey * (0.28f * strafeSign);
            out.moveY = ey + ex * (0.28f * strafeSign);
            return "Вихід із засідки!";
        }
        if (obs.hasEnemy && obs.selfHp < 0.35f && !obs.inBush) {
            setRetreatVector(obs, out);
            return "Відхід у кущі";
        }
        if (obs.inBush) {
            out.moveX = 0f;
            out.moveY = 0f;
            return "Засідка в кущах";
        }
        if (obs.hasBush) {
            float bx = obs.bushDx;
            float by = obs.bushDy;
            if (obs.hasEnemy && cfg.highDodge) {
                bx += -obs.enemyDy * 0.35f * strafeSign;
                by += obs.enemyDx * 0.35f * strafeSign;
            }
            out.moveX = bx;
            out.moveY = by;
            return "Біг у кущі";
        }
        return computeBalancedMove(obs, cfg, nowMs, out);
    }

    private String computeSurvivalMove(ShellyVision.Observation obs, BotConfig cfg, long nowMs, Decision out) {
        if (obs.hasEnemy) {
            float ex = obs.enemyDx / Math.max(0.001f, obs.enemyDist);
            float ey = obs.enemyDy / Math.max(0.001f, obs.enemyDist);
            if (obs.selfHp < 0.55f || obs.enemyDist < 0.31f) {
                float weave = (cfg.highDodge ? 0.85f : 0.55f) * strafeSign;
                out.moveX = -ex - ey * weave;
                out.moveY = -ey + ex * weave;
                return "Ухиляння";
            }
            out.moveX = -ey * strafeSign;
            out.moveY = ex * strafeSign;
            return "Обережний обхід";
        }
        if (obs.hasBush && !obs.inBush) {
            out.moveX = obs.bushDx;
            out.moveY = obs.bushDy;
            return "Схованка в кущі";
        }
        if (obs.inBush) {
            out.moveX = 0f;
            out.moveY = 0f;
            return "Вичікування в кущі";
        }
        setRoamVector(nowMs, out);
        return "Виживання";
    }

    private void evaluateShellyFire(ShellyVision.Observation obs, BotConfig cfg, long nowMs, Decision d) {
        if (!obs.hasEnemy || (nowMs - lastFireMs) < 420L) {
            return;
        }
        if (cfg.mode == BotConfig.Mode.AMBUSH && obs.inBush && obs.enemyDist > 0.23f) {
            return;
        }

        float leadX = obs.enemyDx + obs.enemyVelX * 1.5f;
        float leadY = obs.enemyDy + obs.enemyVelY * 1.5f;
        float aimMag = (float) Math.hypot(leadX, leadY);
        if (aimMag > 0.001f) {
            d.aimDx = leadX / aimMag;
            d.aimDy = leadY / aimMag;
        } else {
            d.aimDx = 1f;
            d.aimDy = 0f;
        }
        d.autoTapAim = !cfg.aimSwipe || obs.enemyDist < 0.19f;

        float superRange = (obs.selfHp < 0.40f || cfg.mode == BotConfig.Mode.SURVIVAL) ? 0.26f : 0.235f;
        if (cfg.autoSuper && obs.superReady && obs.enemyDist <= superRange) {
            d.fireSuper = true;
            lastFireMs = nowMs;
            return;
        }

        float maxShotRange;
        switch (cfg.mode) {
            case RUSH:
                maxShotRange = 0.31f;
                break;
            case SURVIVAL:
                maxShotRange = 0.29f;
                break;
            default:
                maxShotRange = 0.34f;
                break;
        }
        float minAmmoNeeded = (obs.enemyDist < 0.21f) ? 0.95f : 1.45f;
        if (obs.enemyDist <= maxShotRange && virtualAmmo >= minAmmoNeeded) {
            d.fireAttack = true;
            virtualAmmo = Math.max(0f, virtualAmmo - 1.0f);
            lastFireMs = nowMs;
        }
    }

    private void setRetreatVector(ShellyVision.Observation obs, Decision out) {
        float ex = obs.enemyDx / Math.max(0.001f, obs.enemyDist);
        float ey = obs.enemyDy / Math.max(0.001f, obs.enemyDist);
        float rx = -ex - ey * (0.55f * strafeSign);
        float ry = -ey + ex * (0.55f * strafeSign);
        if (obs.hasBush) {
            float dotEnemy = obs.bushDx * ex + obs.bushDy * ey;
            if (dotEnemy < 0.05f) {
                rx = rx * 0.6f + obs.bushDx * 1.4f;
                ry = ry * 0.6f + obs.bushDy * 1.4f;
            }
        }
        out.moveX = rx;
        out.moveY = ry;
    }

    private void setRoamVector(long nowMs, Decision out) {
        if (nowMs >= nextRoamChangeMs) {
            roamAngle += 1.05f + (((nowMs >> 4) & 7) * 0.24f);
            if (roamAngle > (float) (Math.PI * 2)) {
                roamAngle -= (float) (Math.PI * 2);
            }
            nextRoamChangeMs = nowMs + 1650L + ((nowMs * 19L) & 511L);
        }
        out.moveX = (float) Math.cos(roamAngle);
        out.moveY = (float) Math.sin(roamAngle);
    }

    private static float clamp(float v, float min, float max) {
        return Math.max(min, Math.min(max, v));
    }
}
