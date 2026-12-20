package com.bs.shellybot;

import android.content.Context;
import android.content.SharedPreferences;

public final class BotConfig {
    private static final String PREFS = "shelly_bot_prefs_v3";
    private static final BotConfig INSTANCE = new BotConfig();

    public enum Mode {
        RUSH("⚡ Агресор (Танк-бастер)", "Активний пуш упритул, Гаджет + Гіперзаряд + ланцюг Ульти"),
        BALANCED("⚖ Про-Баланс (Кайт 3 Прайм)", "Набиття першої Ульти з дистанції, контроль кутів і патронів"),
        AMBUSH("🌿 Крокодил (Кущі й Засідка)", "Терпляча гра від кущів і стін, вибуховий вихід упритул"),
        SURVIVAL("🛡 Виживання (Шоудаун)", "Макс. ухиляння, обхід води й газу, бій на самозахисті"),
        AFK("😴 АФК (Кущі ШД)", "Шукає кущі й сидить у них майже постійно; виходить лише від яду чи ворога поруч"),
        PYLA_AI("🧠 PylaAI (Офіційний ШД)", "Порт PylaAI showdown_survivor: обхід газу й стін, бій по прострілу (ульта/гіпер/гаджет) + збір банок");

        public final String title;
        public final String hint;

        Mode(String title, String hint) {
            this.title = title;
            this.hint = hint;
        }
    }

    public volatile Mode mode = Mode.BALANCED;
    public volatile boolean botEnabled = false;
    public volatile boolean autoDetectMatch = false;
    public volatile boolean autoSuper = true;
    public volatile boolean autoGadget = true;
    public volatile boolean autoHyper = true;
    public volatile boolean autoPlayAgain = true;
    public volatile boolean showRadar = false;
    public volatile boolean showAsciiMap = true;
    public volatile boolean hideGameBotView = false;
    public volatile boolean highDodge = true;
    public volatile boolean aimSwipe = true;
    public volatile boolean onlyShowInGame = false;
    public volatile String targetPackageFilter = "brawl,bs,nulls,rebirth,retro,magic,classic";
    public volatile String githubRepo = "";
    public volatile String lastExternalPackage = "";
    public volatile String liveStatus = "Готова";

    // Calibrated directly from 1280x590 / 1280x576 Brawl Stars phone gameplay recordings
    public volatile float moveX = 0.147f;
    public volatile float moveY = 0.755f;
    public volatile float moveRadiusH = 0.168f;

    public volatile float attackX = 0.838f;
    public volatile float attackY = 0.622f;
    public volatile float attackRadiusH = 0.145f;

    public volatile float superX = 0.700f;
    public volatile float superY = 0.744f;
    public volatile float superRadiusH = 0.135f;

    public volatile float hyperX = 0.643f;
    public volatile float hyperY = 0.882f;

    public volatile float gadgetX = 0.788f;
    public volatile float gadgetY = 0.882f;

    // Live normalized overlay pill & radar HUD bounds so ShellyVision masks out its own UI panels
    public volatile float overlayNx0 = -1f;
    public volatile float overlayNy0 = -1f;
    public volatile float overlayNx1 = -1f;
    public volatile float overlayNy1 = -1f;

    public volatile float radarHudNx0 = -1f;
    public volatile float radarHudNy0 = -1f;
    public volatile float radarHudNx1 = -1f;
    public volatile float radarHudNy1 = -1f;

    public static BotConfig get() {
        return INSTANCE;
    }

    public boolean isTransientSystemPackage(String pkg, String className) {
        if (pkg == null || pkg.isEmpty()) return true;
        if ("com.bs.shellybot".equals(pkg)) {
            return className == null || !className.contains("MainActivity");
        }
        String lower = pkg.toLowerCase();
        return "android".equals(lower)
                || lower.contains("systemui")
                || lower.contains("inputmethod")
                || lower.contains("keyboard")
                || lower.contains("honeyboard")
                || lower.contains("volume")
                || lower.contains("permissioncontroller")
                || lower.contains("gametools")
                || lower.contains("gamehome")
                || lower.contains("gamelauncher")
                || lower.contains("game.gos")
                || lower.contains("cocktailbar")
                || lower.contains("smartcapture")
                || lower.contains("floating")
                || lower.contains("bixby");
    }

    public boolean isLauncherOrHomePackage(String pkg) {
        if (pkg == null || pkg.isEmpty()) return false;
        String lower = pkg.toLowerCase();
        return lower.contains("launcher")
                || lower.contains("trebuchet")
                || lower.contains("miui.home")
                || lower.contains("oppo.launcher")
                || lower.equals("com.android.settings");
    }

    public boolean matchesTargetGame(String pkg) {
        if (pkg == null || pkg.isEmpty()) return false;
        if ("com.bs.shellybot".equals(pkg) || isLauncherOrHomePackage(pkg)) return false;
        String lowerPkg = pkg.toLowerCase();
        String filter = targetPackageFilter == null ? "" : targetPackageFilter.trim().toLowerCase();
        if (filter.isEmpty() || "*".equals(filter)) return true;
        String[] tokens = filter.split("[,;\\s]+");
        for (String token : tokens) {
            if (!token.isEmpty() && lowerPkg.contains(token)) {
                return true;
            }
        }
        return false;
    }

    public void load(Context ctx) {
        SharedPreferences sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        try {
            mode = Mode.valueOf(sp.getString("mode", Mode.BALANCED.name()));
        } catch (IllegalArgumentException ignored) {
            mode = Mode.BALANCED;
        }
        autoDetectMatch = sp.getBoolean("autoDetectMatch", false);
        autoSuper = sp.getBoolean("autoSuper", true);
        autoGadget = sp.getBoolean("autoGadget", true);
        autoHyper = sp.getBoolean("autoHyper", true);
        autoPlayAgain = sp.getBoolean("autoPlayAgain_v2", true);
        showRadar = sp.getBoolean("showRadar", false);
        showAsciiMap = sp.getBoolean("showAsciiMap", true);
        hideGameBotView = sp.getBoolean("hideGameBotView", false);
        highDodge = sp.getBoolean("highDodge", true);
        aimSwipe = sp.getBoolean("aimSwipe", true);
        onlyShowInGame = sp.getBoolean("onlyShowInGame", false);
        targetPackageFilter = sp.getString("targetPackageFilter", "brawl,bs,nulls,rebirth,retro,magic,classic");

        String builtInRepo = "";
        try {
            builtInRepo = ctx.getString(R.string.default_github_repo).trim();
        } catch (Throwable ignored) {
        }
        String savedRepo = sp.getString("githubRepo", "").trim();
        githubRepo = !savedRepo.isEmpty() ? savedRepo : builtInRepo;
    }

    public void save(Context ctx) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .putString("mode", mode.name())
                .putBoolean("autoDetectMatch", autoDetectMatch)
                .putBoolean("autoSuper", autoSuper)
                .putBoolean("autoGadget", autoGadget)
                .putBoolean("autoHyper", autoHyper)
                .putBoolean("autoPlayAgain_v2", autoPlayAgain)
                .putBoolean("showRadar", showRadar)
                .putBoolean("showAsciiMap", showAsciiMap)
                .putBoolean("hideGameBotView", hideGameBotView)
                .putBoolean("highDodge", highDodge)
                .putBoolean("aimSwipe", aimSwipe)
                .putBoolean("onlyShowInGame", onlyShowInGame)
                .putString("targetPackageFilter", targetPackageFilter)
                .putString("githubRepo", githubRepo == null ? "" : githubRepo.trim())
                .apply();
    }
}
