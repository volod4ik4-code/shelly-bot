package com.bs.shellybot;

import java.util.Arrays;

public final class ShellySelfCheck {

    public static void main(String[] args) {
        testSamsungAndPackageMatching();
        testPhone20x9Layout();
        testLobbyVsMatchVision();
        testBulletDodge();
        testBlindFallbackMoves();
        testShellyModes();
        testGitHubUpdaterParser();
        System.out.println("ALL SHELLY v1.2 SELF-CHECKS PASSED");
    }

    private static void testGitHubUpdaterParser() {
        assertTrue("volod/shelly-bot".equals(GitHubUpdater.parseRepoSlug("volod/shelly-bot")), "plain slug");
        assertTrue("volod/shelly-bot".equals(GitHubUpdater.parseRepoSlug("https://github.com/volod/shelly-bot/releases")), "full URL slug");
        assertTrue("volod/shelly-bot".equals(GitHubUpdater.parseRepoSlug("https://github.com/volod/shelly-bot.git")), ".git URL slug");
        assertTrue("".equals(GitHubUpdater.parseRepoSlug("invalid")), "invalid slug empty");

        assertTrue(GitHubUpdater.isNewerVersion("v1.3", "1.2"), "v1.3 > 1.2");
        assertTrue(GitHubUpdater.isNewerVersion("1.10.0", "1.2.9"), "1.10.0 > 1.2.9");
        assertTrue(!GitHubUpdater.isNewerVersion("v1.2", "1.2"), "v1.2 == 1.2");
        assertTrue(!GitHubUpdater.isNewerVersion("v1.1", "1.2"), "v1.1 < 1.2");

        String sampleJson = "{\n"
                + "  \"tag_name\": \"v1.3\",\n"
                + "  \"body\": \"Новий режим \\\"Шеллі\\\"\\nВиправлено баги\",\n"
                + "  \"assets\": [\n"
                + "    {\"name\": \"notes.txt\", \"browser_download_url\": \"https://github.com/u/r/releases/download/v1.3/notes.txt\"},\n"
                + "    {\"name\": \"ShellyBot.apk\", \"browser_download_url\": \"https://github.com/u/r/releases/download/v1.3/ShellyBot.apk\"}\n"
                + "  ]\n"
                + "}";
        GitHubUpdater.ReleaseInfo info = GitHubUpdater.parseLatestReleaseJson(sampleJson);
        assertTrue(info != null && "v1.3".equals(info.tagName), "must parse tag_name");
        assertTrue(info.body.contains("\"Шеллі\""), "must unescape quotes in release body");
        assertTrue("https://github.com/u/r/releases/download/v1.3/ShellyBot.apk".equals(info.apkUrl),
                "must pick .apk asset browser_download_url");
    }

    private static void testSamsungAndPackageMatching() {
        BotConfig cfg = new BotConfig();
        assertTrue(cfg.matchesTargetGame("com.supercell.brawlstars"), "must match standard BS");
        assertTrue(cfg.matchesTargetGame("com.magic.bs"), "must match custom BS server");
        assertTrue(cfg.matchesTargetGame("daniillnull.nulls.brawlstars"), "must match nulls");
        assertTrue(!cfg.matchesTargetGame("com.sec.android.app.launcher"), "must not match Samsung launcher");
        assertTrue(cfg.isTransientSystemPackage("com.samsung.android.game.gametools", "FloatingView"),
                "Samsung Game Booster overlay must be ignored as transient");
        assertTrue(cfg.isTransientSystemPackage("com.samsung.android.honeyboard", "Keyboard"),
                "Samsung keyboard must be ignored as transient");
    }

    private static void testPhone20x9Layout() {
        BotConfig cfg = new BotConfig();
        assertTrue(cfg.effectiveAttackX(2370, 1080) < cfg.effectiveAttackX(1280, 720),
                "20:9 phone must inset right HUD buttons inward from camera cutout");
    }

    private static void testLobbyVsMatchVision() {
        BotConfig cfg = new BotConfig();
        ShellyVision vision = new ShellyVision();
        int w = 320, h = 180;
        int[] frame = new int[w * h];

        Arrays.fill(frame, 0xFF1E3A6E);
        fillRect(frame, w, h, 0.78f, 0.81f, 0.96f, 0.96f, 0xFFFFC107);
        ShellyVision.Observation lobbyObs = vision.analyze(frame, w, h, cfg);
        assertTrue(!lobbyObs.inMatch, "Lobby with PLAY button must not trigger match mode");

        Arrays.fill(frame, 0xFFC59B6D);
        ShellyVision.Observation spawnObs = vision.analyze(frame, w, h, cfg);
        assertTrue(spawnObs.inMatch, "Empty match spawn must NOT freeze as false lobby");

        fillRect(frame, w, h, 0.46f, 0.38f, 0.54f, 0.41f, 0xFF35E048);
        fillRect(frame, w, h, 0.68f, 0.43f, 0.75f, 0.45f, 0xFFE5222A);
        float sx = cfg.effectiveSuperX(w, h);
        fillRect(frame, w, h, sx - 0.02f, cfg.superY - 0.02f, sx + 0.02f, cfg.superY + 0.02f, 0xFFFFD600);

        ShellyVision.Observation matchObs = vision.analyze(frame, w, h, cfg);
        assertTrue(matchObs.hasEnemy && matchObs.enemyDx > 0.15f, "Enemy to the right must be located");
        assertTrue(matchObs.superReady, "Charged yellow Super button must be detected");
    }

    private static void testBulletDodge() {
        BotConfig cfg = new BotConfig();
        cfg.botEnabled = true;
        ShellyVision vision = new ShellyVision();
        ShellyBrain brain = new ShellyBrain();
        int w = 320, h = 180;
        int[] frame = new int[w * h];

        Arrays.fill(frame, 0xFFC59B6D);
        fillRect(frame, w, h, 0.46f, 0.38f, 0.54f, 0.41f, 0xFF35E048);
        vision.analyze(frame, w, h, cfg);

        fillRect(frame, w, h, 0.48f, 0.31f, 0.52f, 0.34f, 0xFFFF2030);
        ShellyVision.Observation obs2 = vision.analyze(frame, w, h, cfg);
        assertTrue(obs2.hasThreat, "Sudden approaching projectile must trigger threat");

        ShellyBrain.Decision dec = brain.decide(obs2, cfg, 1000L);
        assertTrue(dec.active && Math.abs(dec.moveX) > 0.65f,
                "Bullet coming vertically must cause strong horizontal perpendicular dodge");
    }

    private static void testBlindFallbackMoves() {
        BotConfig cfg = new BotConfig();
        cfg.botEnabled = true;
        ShellyBrain brain = new ShellyBrain();
        ShellyVision.Observation blind = new ShellyVision.Observation();
        blind.blindFallback = true;
        blind.inMatch = true;

        ShellyBrain.Decision dec = brain.decide(blind, cfg, 2500L);
        assertTrue(dec.active && Math.hypot(dec.moveX, dec.moveY) > 0.9f,
                "Blind fallback (when screen capture denied) must still actively move Shelly");
    }

    private static void testShellyModes() {
        BotConfig cfg = new BotConfig();
        cfg.botEnabled = true;
        cfg.autoSuper = true;

        ShellyBrain brain = new ShellyBrain();

        cfg.mode = BotConfig.Mode.AMBUSH;
        ShellyVision.Observation bushFar = new ShellyVision.Observation();
        bushFar.inMatch = true;
        bushFar.inBush = true;
        bushFar.hasEnemy = true;
        bushFar.enemyDx = 0.30f;
        bushFar.enemyDy = 0f;
        bushFar.enemyDist = 0.30f;
        ShellyBrain.Decision hideDec = brain.decide(bushFar, cfg, 2000L);
        assertTrue(hideDec.moveX == 0f && hideDec.moveY == 0f && !hideDec.fireAttack,
                "Shelly in AMBUSH bush must stay still and hidden while enemy is far");

        ShellyVision.Observation bushClose = new ShellyVision.Observation();
        bushClose.inMatch = true;
        bushClose.inBush = true;
        bushClose.hasEnemy = true;
        bushClose.superReady = true;
        bushClose.enemyDx = 0.17f;
        bushClose.enemyDy = 0f;
        bushClose.enemyDist = 0.17f;
        ShellyBrain.Decision ambushBurst = brain.decide(bushClose, cfg, 3000L);
        assertTrue(ambushBurst.fireSuper && ambushBurst.autoTapAim,
                "Shelly in AMBUSH must slam auto-aim Super when enemy enters close range");

        cfg.mode = BotConfig.Mode.SURVIVAL;
        ShellyVision.Observation dangerClose = new ShellyVision.Observation();
        dangerClose.inMatch = true;
        dangerClose.selfHp = 0.45f;
        dangerClose.hasEnemy = true;
        dangerClose.enemyDx = 0.22f;
        dangerClose.enemyDy = 0f;
        dangerClose.enemyDist = 0.22f;
        ShellyBrain.Decision survDec = brain.decide(dangerClose, cfg, 4000L);
        assertTrue(survDec.moveX < -0.2f, "SURVIVAL mode must retreat away from nearby enemy");
    }

    private static void fillRect(int[] buf, int w, int h, float x0, float y0, float x1, float y1, int color) {
        int px0 = Math.max(0, (int) (x0 * w));
        int px1 = Math.min(w - 1, (int) (x1 * w));
        int py0 = Math.max(0, (int) (y0 * h));
        int py1 = Math.min(h - 1, (int) (y1 * h));
        for (int y = py0; y <= py1; y++) {
            for (int x = px0; x <= px1; x++) {
                buf[y * w + x] = color;
            }
        }
    }

    private static void assertTrue(boolean cond, String msg) {
        if (!cond) {
            throw new AssertionError("Self-check failed: " + msg);
        }
    }
}
