package com.bs.shellybot;

public final class ShellyBrain {

    public static final class Decision {
        public boolean active;
        public boolean longHoldMove;
        public float moveX;
        public float moveY;

        public boolean tapHyper;
        public float hyperX;
        public float hyperY;

        public boolean tapGadget;
        public float gadgetX;
        public float gadgetY;

        public boolean fireSuper;
        public float superX;
        public float superY;

        public boolean fireAttack;
        public boolean autoTapAim;
        public float aimDx;
        public float aimDy;

        public boolean tapPlayAgain;
        public float playAgainX;
        public float playAgainY;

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
    private long lastGadgetMs = 0L;
    private long gadgetActiveUntilMs = 0L;
    private long lastHyperMs = 0L;
    private long hyperActiveUntilMs = 0L;
    private long lastPlayAgainTapMs = 0L;
    private long lastBlindSuperMs = 0L;

    private int strafeSign = 1;
    private long nextStrafeFlipMs = 0L;

    private int dodgeSign = 1;
    private long dodgeLockUntilMs = 0L;

    private float roamAngle = -1.25f; // Start pushing upward out of bottom spawn!
    private long nextRoamChangeMs = 0L;

    private int stuckTicks = 0;
    private long unstuckUntilMs = 0L;
    private int unstuckSign = 1;
    private boolean commandedMoveLastTick = false;
    private float prevSelfX = 0.50f;
    private float prevSelfY = 0.50f;

    public Decision decide(ShellyVision.Observation obs, BotConfig cfg, float screenAspect, long nowMs) {
        if (!cfg.botEnabled) {
            commandedMoveLastTick = false;
            return Decision.idle("Пауза");
        }

        float aspect = (screenAspect > 1.1f && screenAspect < 3.0f) ? screenAspect : 2.15f;

        // Auto-Farm Next Match / Play Again (from @mvpbrawl AFK farm workflow)
        if (!obs.blindFallback && obs.hasLobbyPlayBtn) {
            commandedMoveLastTick = false;
            if (cfg.autoPlayAgain && (nowMs - lastPlayAgainTapMs) > 2200L) {
                lastPlayAgainTapMs = nowMs;
                Decision pd = new Decision();
                pd.active = true;
                pd.tapPlayAgain = true;
                pd.playAgainX = obs.playBtnX;
                pd.playAgainY = obs.playBtnY;
                pd.status = "Авто-старт бою...";
                return pd;
            }
            if (cfg.autoDetectMatch || cfg.autoPlayAgain) {
                return Decision.idle("Очікування матчу");
            }
        }

        if (cfg.autoDetectMatch && !obs.blindFallback && !obs.inMatch) {
            commandedMoveLastTick = false;
            return Decision.idle("Завантаження...");
        }

        float dtSec = lastTickMs == 0L ? 0.14f : Math.min(0.6f, Math.max(0.03f, (nowMs - lastTickMs) / 1000f));
        lastTickMs = nowMs;
        virtualAmmo = Math.min(3.0f, virtualAmmo + dtSec / 1.5f);

        // Gentle weave flip every ~1.25s (instead of 0.44s!) so Shelly actually covers map distance
        if (nowMs >= nextStrafeFlipMs) {
            strafeSign = -strafeSign;
            nextStrafeFlipMs = nowMs + (cfg.highDodge ? 1150L : 1550L);
        }

        if (obs.blindFallback) {
            return decideBlindFallback(cfg, nowMs);
        }

        // True stuck detection: neither arena floor scrolled nor Shelly shifted on screen
        float selfShift = (float) Math.hypot(obs.selfX - prevSelfX, obs.selfY - prevSelfY);
        prevSelfX = obs.selfX;
        prevSelfY = obs.selfY;

        if (commandedMoveLastTick && obs.arenaMotion < 1.15f && selfShift < 0.012f) {
            stuckTicks++;
            if (stuckTicks >= 4 && nowMs > unstuckUntilMs) {
                // Commit 1.35s lateral slide to clear full 3-tile Brawl Stars wall
                unstuckUntilMs = nowMs + 1350L;
                unstuckSign = -unstuckSign;
                roamAngle += 1.55f * unstuckSign;
                stuckTicks = 0;
            }
        } else {
            stuckTicks = Math.max(0, stuckTicks - 1);
        }

        Decision d = new Decision();
        d.active = true;
        d.superX = obs.liveSuperX;
        d.superY = obs.liveSuperY;
        d.hyperX = obs.liveHyperX;
        d.hyperY = obs.liveHyperY;
        d.gadgetX = obs.liveGadgetX;
        d.gadgetY = obs.liveGadgetY;

        boolean hyperActive = nowMs < hyperActiveUntilMs;
        boolean gadgetActive = nowMs < gadgetActiveUntilMs;

        float mx;
        float my;
        String stateLabel;

        // 1. Sharp 90-degree perpendicular dodge against incoming fast enemy bullets
        if (obs.hasThreat) {
            float tpx = obs.threatDx * aspect;
            float tpy = obs.threatDy;
            if (nowMs > dodgeLockUntilMs) {
                float perpX = -tpy;
                float perpY = tpx;
                float scorePlus = perpX * obs.hazardPushX + perpY * obs.hazardPushY
                        + perpX * (0.50f - obs.selfX) + perpY * (0.50f - obs.selfY);
                dodgeSign = scorePlus >= 0f ? 1 : -1;
                dodgeLockUntilMs = nowMs + 480L;
            }
            mx = -tpy * dodgeSign - tpx * 0.30f;
            my = tpx * dodgeSign - tpy * 0.30f;
            d.longHoldMove = false;
            stateLabel = "Ухиляння від кулі!";
        } else {
            switch (cfg.mode) {
                case RUSH:
                    stateLabel = computeRushMove(obs, cfg, aspect, hyperActive, nowMs, d);
                    break;
                case AMBUSH:
                    stateLabel = computeAmbushMove(obs, cfg, aspect, hyperActive, nowMs, d);
                    break;
                case SURVIVAL:
                    stateLabel = computeSurvivalMove(obs, cfg, aspect, nowMs, d);
                    break;
                case BALANCED:
                default:
                    stateLabel = computeBalancedMove(obs, cfg, aspect, hyperActive, gadgetActive, nowMs, d);
                    break;
            }
            mx = d.moveX;
            my = d.moveY;
        }

        // 2. Water pond & Showdown toxic gas avoidance
        if (Math.hypot(obs.hazardPushX, obs.hazardPushY) > 0.05f) {
            mx = mx * 0.55f + (obs.hazardPushX * aspect) * 1.15f;
            my = my * 0.55f + obs.hazardPushY * 1.15f;
            if (!obs.hasEnemy) stateLabel = "Обхід води/газу";
        }

        // 3. Committed wall-clearing slide
        if (nowMs < unstuckUntilMs && Math.hypot(mx, my) > 0.08f) {
            float rx = -my * unstuckSign;
            float ry = mx * unstuckSign;
            mx = rx;
            my = ry;
            d.longHoldMove = true;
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

        // 4. Pro Shelly Ability & Weapon Priority: Hypercharge -> Gadget -> Super -> Buckshot
        evaluateShellyAbilitiesAndFire(obs, cfg, aspect, hyperActive, gadgetActive, nowMs, d);

        if (d.tapHyper) {
            stateLabel = "🟣 ГІПЕРЗАРЯД!";
        } else if (d.tapGadget) {
            stateLabel = "🟢 ГАДЖЕТ!";
        } else if (d.fireSuper) {
            stateLabel = "⚡ УЛЬТА ШЕЛЛІ!";
        } else if (d.fireAttack && !obs.hasThreat) {
            stateLabel = gadgetActive ? "Снайп-постріл" : "Постріл";
        }
        d.status = stateLabel;
        return d;
    }

    private String computeRushMove(ShellyVision.Observation obs, BotConfig cfg, float aspect,
                                   boolean hyperActive, long nowMs, Decision out) {
        if (obs.hasEnemy) {
            if (obs.selfHp < 0.22f && !obs.superReady && !hyperActive) {
                setRetreatVector(obs, aspect, out);
                out.longHoldMove = true;
                return "Відступ (мало HP)";
            }
            float ex = obs.enemyDx * aspect;
            float ey = obs.enemyDy;
            float len = Math.max(0.001f, (float) Math.hypot(ex, ey));
            ex /= len;
            ey /= len;

            if (obs.enemyRange > 0.34f) {
                // Predominantly forward push (20 deg weave) so Shelly closes gap fast without stalling
                float weave = (cfg.highDodge && !hyperActive ? 0.36f : 0.20f) * strafeSign;
                out.moveX = ex - ey * weave;
                out.moveY = ey + ex * weave;
                out.longHoldMove = obs.enemyRange > 0.70f;
                return hyperActive ? "Гіпер-пуш!" : "Раш на ворога";
            } else {
                out.moveX = ex * 0.35f - ey * strafeSign;
                out.moveY = ey * 0.35f + ex * strafeSign;
                out.longHoldMove = false;
                return "Впритул!";
            }
        }
        setCommittedMapRoam(obs, aspect, nowMs, out);
        return "Пуш по карті";
    }

    private String computeBalancedMove(ShellyVision.Observation obs, BotConfig cfg, float aspect,
                                       boolean hyperActive, boolean gadgetActive, long nowMs, Decision out) {
        if (obs.hasEnemy) {
            if (hyperActive || (cfg.autoSuper && obs.superReady && obs.selfHp > 0.40f && obs.enemyRange < 0.95f)) {
                // Super or Hypercharge ready -> push in for devastating Super chain!
                return computeRushMove(obs, cfg, aspect, hyperActive, nowMs, out);
            }

            boolean lowHp = obs.selfHp < 0.36f;
            boolean outOfAmmo = obs.ammoCount == 0 && virtualAmmo < 0.8f;
            if (lowHp || (outOfAmmo && obs.enemyRange < 0.85f)) {
                setRetreatVector(obs, aspect, out);
                out.longHoldMove = true;
                return lowHp ? "Відхід на хіл" : "Кайт (0 патр.)";
            }

            float ex = obs.enemyDx * aspect;
            float ey = obs.enemyDy;
            float len = Math.max(0.001f, (float) Math.hypot(ex, ey));
            ex /= len;
            ey /= len;
            float px = -ey * strafeSign;
            float py = ex * strafeSign;

            // Optimal poke range to charge first Super (~0.78 cone units, or 1.05 with Clay Pigeons)
            float idealRange = gadgetActive ? 1.02f : 0.74f;
            if (obs.enemyRange > idealRange + 0.18f) {
                // Close distance cleanly with slight diagonal dodge
                out.moveX = ex + px * 0.35f;
                out.moveY = ey + py * 0.35f;
                out.longHoldMove = true;
                return "Зближення";
            } else if (obs.enemyRange < idealRange - 0.22f && !obs.superReady) {
                out.moveX = -ex * 0.70f + px * 0.65f;
                out.moveY = -ey * 0.70f + py * 0.65f;
                out.longHoldMove = false;
                return "Кайт назад";
            } else {
                out.moveX = px * 0.85f + ex * ((obs.enemyRange - idealRange) * 1.6f);
                out.moveY = py * 0.85f + ey * ((obs.enemyRange - idealRange) * 1.6f);
                out.longHoldMove = false;
                return "Кайт на Ульту";
            }
        }
        if (obs.selfHp < 0.65f && obs.hasBush && !obs.inBush) {
            out.moveX = obs.bushDx * aspect;
            out.moveY = obs.bushDy;
            out.longHoldMove = true;
            return "У кущі на хіл";
        }
        setCommittedMapRoam(obs, aspect, nowMs, out);
        return "Контроль карти";
    }

    private String computeAmbushMove(ShellyVision.Observation obs, BotConfig cfg, float aspect,
                                     boolean hyperActive, long nowMs, Decision out) {
        // "Crocodile" mentality from Shelly guide: hold bush patiently, pop off when enemy steps close!
        float ambushTrigger = (obs.superReady || hyperActive) ? 0.82f : 0.68f;
        if (obs.hasEnemy && obs.enemyRange <= ambushTrigger && (obs.selfHp > 0.28f || obs.superReady)) {
            return computeRushMove(obs, cfg, aspect, hyperActive, nowMs, out);
        }
        if (obs.hasEnemy && obs.selfHp < 0.38f && !obs.inBush) {
            setRetreatVector(obs, aspect, out);
            out.longHoldMove = true;
            return "Відхід у кущі";
        }
        if (obs.inBush) {
            out.moveX = 0f;
            out.moveY = 0f;
            out.longHoldMove = false;
            return "Засідка (Крокодил)";
        }
        if (obs.hasBush) {
            out.moveX = obs.bushDx * aspect;
            out.moveY = obs.bushDy;
            out.longHoldMove = true;
            return "Перехід у кущі";
        }
        return computeBalancedMove(obs, cfg, aspect, hyperActive, false, nowMs, out);
    }

    private String computeSurvivalMove(ShellyVision.Observation obs, BotConfig cfg, float aspect,
                                       long nowMs, Decision out) {
        if (obs.hasEnemy) {
            float ex = obs.enemyDx * aspect;
            float ey = obs.enemyDy;
            float len = Math.max(0.001f, (float) Math.hypot(ex, ey));
            ex /= len;
            ey /= len;
            if (obs.selfHp < 0.55f || obs.enemyRange < 0.95f) {
                float weave = (cfg.highDodge ? 0.55f : 0.35f) * strafeSign;
                out.moveX = -ex - ey * weave;
                out.moveY = -ey + ex * weave;
                out.longHoldMove = true;
                return "Відхід на дист.";
            }
            out.moveX = -ey * strafeSign;
            out.moveY = ex * strafeSign;
            out.longHoldMove = true;
            return "Обхід ворога";
        }
        if (obs.hasBush && !obs.inBush) {
            out.moveX = obs.bushDx * aspect;
            out.moveY = obs.bushDy;
            out.longHoldMove = true;
            return "Схованка в кущі";
        }
        if (obs.inBush) {
            out.moveX = 0f;
            out.moveY = 0f;
            return "Кущі (Шоудаун)";
        }
        setCommittedMapRoam(obs, aspect, nowMs, out);
        return "Виживання";
    }

    private void evaluateShellyAbilitiesAndFire(ShellyVision.Observation obs, BotConfig cfg, float aspect,
                                                boolean hyperActive, boolean gadgetActive,
                                                long nowMs, Decision d) {
        if (!obs.hasEnemy) {
            return;
        }
        // Hold stealth when waiting inside bush in AMBUSH mode while victim is still outside burst zone
        if (cfg.mode == BotConfig.Mode.AMBUSH && obs.inBush && obs.enemyRange > 0.72f) {
            return;
        }

        // True pixel-aspect-corrected aim vector with velocity lead
        float leadDx = (obs.enemyDx + obs.enemyVelX * 1.6f) * aspect;
        float leadDy = (obs.enemyDy + obs.enemyVelY * 1.6f);
        float aimMag = (float) Math.hypot(leadDx, leadDy);
        if (aimMag > 0.001f) {
            d.aimDx = leadDx / aimMag;
            d.aimDy = leadDy / aimMag;
        } else {
            d.aimDx = 1f;
            d.aimDy = 0f;
        }
        d.autoTapAim = !cfg.aimSwipe || obs.enemyRange <= 0.48f;

        // 1. Purple Hypercharge (Double Barrel + speed + shield): pop before Super/close fight!
        if (cfg.autoHyper && obs.hyperReady && (nowMs - lastHyperMs) > 4500L && obs.enemyRange <= 1.15f) {
            d.tapHyper = true;
            lastHyperMs = nowMs;
            hyperActiveUntilMs = nowMs + 5000L;
            return;
        }

        // 2. Green Gadget (Clay Pigeons narrow long-range shells OR Fast Forward dash)
        if (cfg.autoGadget && obs.gadgetReady && (nowMs - lastGadgetMs) > 6500L
                && obs.enemyRange >= 0.60f && obs.enemyRange <= 1.38f) {
            d.tapGadget = true;
            lastGadgetMs = nowMs;
            gadgetActiveUntilMs = nowMs + 5000L;
            return;
        }

        if ((nowMs - lastFireMs) < 380L) {
            return;
        }

        // 3. Super Shell: instant chain at <=0.78 cone range (up to 0.92 with Hypercharge or low-HP knockback)
        float superMaxRange = hyperActive ? 0.94f : (obs.selfHp < 0.42f ? 0.88f : 0.78f);
        if (cfg.autoSuper && obs.superReady && obs.enemyRange <= superMaxRange) {
            d.fireSuper = true;
            lastFireMs = nowMs;
            return;
        }

        // 4. Buckshot main attack (1.00 = exact normal cone tip; 1.36 = Clay Pigeons gadget active)
        float maxAttackRange = gadgetActive ? 1.36f : 0.99f;
        if (obs.enemyRange > maxAttackRange) {
            return;
        }

        int liveAmmo = Math.max(obs.ammoCount, (int) Math.floor(virtualAmmo));
        // Reserve 1 shell at far poke range (>0.65) unless charging first Super with 2+ shells or gadget active
        int minShellsRequired = (obs.enemyRange <= 0.65f || gadgetActive) ? 1 : 2;
        if (liveAmmo >= minShellsRequired) {
            d.fireAttack = true;
            virtualAmmo = Math.max(0f, virtualAmmo - 1.0f);
            lastFireMs = nowMs;
        }
    }

    private void setRetreatVector(ShellyVision.Observation obs, float aspect, Decision out) {
        float ex = obs.enemyDx * aspect;
        float ey = obs.enemyDy;
        float len = Math.max(0.001f, (float) Math.hypot(ex, ey));
        ex /= len;
        ey /= len;

        float rx = -ex - ey * (0.38f * strafeSign);
        float ry = -ey + ex * (0.38f * strafeSign);

        // Steer into nearby bush to break vision & heal if bush is away from enemy
        if (obs.hasBush) {
            float bx = obs.bushDx * aspect;
            float by = obs.bushDy;
            if (bx * ex + by * ey < 0.1f) {
                rx = rx * 0.5f + bx * 1.4f;
                ry = ry * 0.5f + by * 1.4f;
            }
        }
        // Avoid backing straight into outer map edge where camera is clamped
        rx += (0.50f - obs.selfX) * 1.4f;
        ry += (0.50f - obs.selfY) * 1.4f;
        out.moveX = rx;
        out.moveY = ry;
    }

    /**
     * Long 3.2-4.2s committed lane sweeps across the map.
     * Uses camera border offset (0.50 - selfX, 0.50 - selfY) to push Shelly out of spawn and away from outer walls!
     */
    private void setCommittedMapRoam(ShellyVision.Observation obs, float aspect, long nowMs, Decision out) {
        float offX = 0.50f - obs.selfX;
        float offY = 0.50f - obs.selfY;
        boolean nearMapBorder = Math.abs(offX) > 0.065f || Math.abs(offY) > 0.065f;

        if (nowMs >= nextRoamChangeMs) {
            if (nearMapBorder) {
                // Aim inward toward center of map with slight lane offset
                roamAngle = (float) Math.atan2(offY, offX * aspect) + (0.42f * strafeSign);
            } else {
                roamAngle += 1.15f + (((nowMs >> 5) & 3) * 0.35f);
            }
            nextRoamChangeMs = nowMs + 3200L + ((nowMs * 29L) & 1023L);
        }

        float vx = (float) Math.cos(roamAngle);
        float vy = (float) Math.sin(roamAngle);
        if (nearMapBorder) {
            vx += offX * aspect * 2.2f;
            vy += offY * 2.2f;
        }
        out.moveX = vx;
        out.moveY = vy;
        out.longHoldMove = true;
    }

    private Decision decideBlindFallback(BotConfig cfg, long nowMs) {
        Decision d = new Decision();
        d.active = true;
        d.longHoldMove = true;
        if (nowMs >= nextRoamChangeMs) {
            roamAngle += 1.25f;
            nextRoamChangeMs = nowMs + 3400L;
        }
        float vx = (float) Math.cos(roamAngle);
        float vy = (float) Math.sin(roamAngle);
        float weave = 0.25f * strafeSign;
        d.moveX = vx - vy * weave;
        d.moveY = vy + vx * weave;
        d.autoTapAim = true;
        d.superX = cfg.superX;
        d.superY = cfg.superY;

        if (cfg.autoSuper && (nowMs - lastBlindSuperMs) > 5200L && cfg.mode != BotConfig.Mode.SURVIVAL) {
            d.fireSuper = true;
            lastBlindSuperMs = nowMs;
            lastFireMs = nowMs;
        } else if ((nowMs - lastFireMs) > 1800L) {
            d.fireAttack = true;
            lastFireMs = nowMs;
        }
        d.status = "Авто-пуш (без екрана)";
        return d;
    }
}
