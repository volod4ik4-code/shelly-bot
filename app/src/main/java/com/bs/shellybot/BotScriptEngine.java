package com.bs.shellybot;

import java.util.ArrayList;
import java.util.List;

/**
 * Lightweight, human-readable text rule script engine for Shelly Bot.
 * Each mode runs a readable text script (editable in the overlay menu) that reads
 * structured facts from the ASCII TextMap (enemy_dist, box_dist, los, in_bush, gas_near, ammo, hp)
 * and outputs exact A* path / combat commands.
 *
 * Syntax (one rule per line, '#' comments ignored):
 *   IF <cond> [AND <cond>...] -> <action> [; <action>...]
 *   ELSE -> <action> [; <action>...]
 */
public final class BotScriptEngine {

    public static final class Rule {
        public final String[] conditions;
        public final String[] actions;
        public final boolean isElse;

        Rule(String[] conditions, String[] actions, boolean isElse) {
            this.conditions = conditions;
            this.actions = actions;
            this.isElse = isElse;
        }
    }

    public static final class ScriptOutput {
        public boolean matched;
        public String moveAction = "";
        public boolean wantAttack;
        public boolean wantSpamBox;
        public boolean wantSuper;
        public boolean wantGadget;
        public boolean wantHyper;
        public String label = "";
    }

    public static String getDefaultScript(BotConfig.Mode mode) {
        switch (mode) {
            case AFK:
                return "# АФК: сидить у кущах по A* карті, виходить лише від яду чи ворога поруч\n"
                        + "IF gas_near -> flee_gas\n"
                        + "IF enemy_dist <= 45 AND los -> super; attack; rush_enemy\n"
                        + "IF enemy_dist <= 65 -> flee_enemy\n"
                        + "IF in_bush -> wait_bush\n"
                        + "IF has_bush -> path_bush\n"
                        + "ELSE -> path_center";
            case RUSH:
                return "# Агресор: пуш упритул 3400/6480 по A* маршруту\n"
                        + "IF gas_near -> flee_gas\n"
                        + "IF enemy_dist <= 78 AND hyper_ready -> hyper; path_enemy\n"
                        + "IF enemy_dist <= 45 AND los -> super; attack; orbit_enemy\n"
                        + "IF enemy_dist <= 72 AND los AND ammo >= 2 -> attack; path_enemy\n"
                        + "IF no_enemy_near AND box_dist <= 56 -> spam_box\n"
                        + "IF no_enemy_near AND has_box -> path_box\n"
                        + "IF has_enemy -> path_enemy\n"
                        + "ELSE -> path_explore";
            case AMBUSH:
                return "# Крокодил: засідка в кущі, вибух впритул\n"
                        + "IF gas_near -> flee_gas\n"
                        + "IF enemy_dist <= 50 AND los -> super; attack; rush_enemy\n"
                        + "IF in_bush -> wait_bush\n"
                        + "IF no_enemy_near AND box_dist <= 56 -> spam_box\n"
                        + "IF has_bush -> path_bush\n"
                        + "ELSE -> path_center";
            case SURVIVAL:
                return "# Виживання ШД: фарм банок, обхід стін/води, сейв\n"
                        + "IF gas_near -> flee_gas\n"
                        + "IF enemy_dist <= 45 AND los -> super; attack; orbit_enemy\n"
                        + "IF enemy_dist <= 85 -> flee_enemy\n"
                        + "IF no_enemy_near AND box_dist <= 56 -> spam_box\n"
                        + "IF no_enemy_near AND has_box -> path_box\n"
                        + "IF in_bush -> wait_bush\n"
                        + "IF has_bush -> path_bush\n"
                        + "ELSE -> path_center";
            case BALANCED:
            default:
                return "# Про-Баланс: A* обхід стін/води, спам банок, 3400/6480 впритул\n"
                        + "IF gas_near -> flee_gas\n"
                        + "IF enemy_dist <= 78 AND hyper_ready -> hyper; path_enemy\n"
                        + "IF enemy_dist <= 45 AND los -> super; attack; orbit_enemy\n"
                        + "IF enemy_dist <= 72 AND los AND ammo >= 2 -> attack; path_enemy\n"
                        + "IF enemy_dist <= 98 AND los AND ammo >= 3 AND !super_ready -> attack; path_enemy\n"
                        + "IF no_enemy_near AND box_dist <= 56 -> spam_box\n"
                        + "IF no_enemy_near AND has_box -> path_box\n"
                        + "IF has_enemy AND hp < 34 AND !super_ready -> flee_enemy\n"
                        + "IF has_enemy -> path_enemy\n"
                        + "IF hp < 65 AND has_bush -> path_bush\n"
                        + "ELSE -> path_explore";
        }
    }

    public static List<Rule> parse(String scriptText) {
        List<Rule> rules = new ArrayList<>();
        if (scriptText == null) return rules;
        String[] lines = scriptText.split("\\r?\\n");
        for (String raw : lines) {
            String line = raw.trim();
            if (line.isEmpty() || line.startsWith("#") || line.startsWith("//")) continue;
            int arrow = line.indexOf("->");
            if (arrow < 0) continue;
            String lhs = line.substring(0, arrow).trim();
            String rhs = line.substring(arrow + 2).trim();
            if (rhs.isEmpty()) continue;

            String[] actions = splitTrim(rhs, ";");
            if (lhs.equalsIgnoreCase("ELSE") || lhs.equalsIgnoreCase("ALWAYS")) {
                rules.add(new Rule(new String[0], actions, true));
            } else {
                if (lhs.regionMatches(true, 0, "IF ", 0, 3)) {
                    lhs = lhs.substring(3).trim();
                }
                String[] conds = splitTrim(lhs, " AND ");
                rules.add(new Rule(conds, actions, false));
            }
        }
        return rules;
    }

    public static ScriptOutput evaluate(List<Rule> rules,
                                        ShellyVision.Observation obs,
                                        boolean sittingInBush,
                                        boolean spammingCloseBox,
                                        int liveAmmo) {
        ScriptOutput out = new ScriptOutput();
        if (rules == null || rules.isEmpty()) return out;

        for (Rule r : rules) {
            boolean ok = r.isElse || matchesAll(r.conditions, obs, sittingInBush, spammingCloseBox, liveAmmo);
            if (!ok) continue;
            out.matched = true;
            for (String act : r.actions) {
                String a = act.toLowerCase();
                if ("super".equals(a)) {
                    out.wantSuper = true;
                } else if ("attack".equals(a)) {
                    out.wantAttack = true;
                } else if ("gadget".equals(a)) {
                    out.wantGadget = true;
                } else if ("hyper".equals(a)) {
                    out.wantHyper = true;
                } else if ("spam_box".equals(a)) {
                    out.wantSpamBox = true;
                    out.moveAction = "spam_box";
                } else {
                    out.moveAction = a;
                }
            }
            out.label = out.moveAction;
            return out;
        }
        return out;
    }

    private static boolean matchesAll(String[] conds, ShellyVision.Observation obs,
                                      boolean sittingInBush, boolean spammingCloseBox, int liveAmmo) {
        for (String c : conds) {
            if (!evalCondition(c, obs, sittingInBush, spammingCloseBox, liveAmmo)) {
                return false;
            }
        }
        return true;
    }

    private static boolean evalCondition(String raw, ShellyVision.Observation obs,
                                         boolean sittingInBush, boolean spammingCloseBox, int liveAmmo) {
        String c = raw.trim().toLowerCase();
        boolean negate = false;
        if (c.startsWith("!")) {
            negate = true;
            c = c.substring(1).trim();
        }
        boolean val = evalPositive(c, obs, sittingInBush, spammingCloseBox, liveAmmo);
        return negate != val;
    }

    private static boolean evalPositive(String c, ShellyVision.Observation obs,
                                        boolean sittingInBush, boolean spammingCloseBox, int liveAmmo) {
        if ("gas_near".equals(c)) {
            double hazMag = Math.hypot(obs.hazardPushX, obs.hazardPushY);
            return obs.inPoisonGas || hazMag > (sittingInBush ? 0.58f : 0.45f);
        }
        if ("in_bush".equals(c)) return obs.inBush || sittingInBush;
        if ("has_bush".equals(c)) return obs.hasBush;
        if ("has_enemy".equals(c)) return obs.hasEnemy;
        if ("no_enemy_near".equals(c)) return !obs.hasEnemy || obs.enemyRange > 1.05f;
        if ("has_box".equals(c)) return obs.hasPowerBox || spammingCloseBox;
        if ("los".equals(c)) return obs.scene == null || obs.scene.enemyLos;
        if ("box_los".equals(c)) return obs.scene == null || obs.scene.boxLos;
        if ("super_ready".equals(c)) return obs.superReady;
        if ("hyper_ready".equals(c)) return obs.hyperReady;
        if ("gadget_ready".equals(c)) return obs.gadgetReady;

        // Numeric comparisons: enemy_dist <= 45, box_dist <= 56, ammo >= 2, hp < 34
        String[] ops = {"<=", ">=", "<", ">", "=="};
        for (String op : ops) {
            int idx = c.indexOf(op);
            if (idx > 0) {
                String key = c.substring(0, idx).trim();
                float rhs = parseFloatSafe(c.substring(idx + op.length()).trim(), 0f);
                float lhs;
                if ("enemy_dist".equals(key)) {
                    if (!obs.hasEnemy) return false;
                    lhs = obs.enemyRange * 100f;
                } else if ("box_dist".equals(key)) {
                    if (spammingCloseBox && !obs.hasPowerBox) {
                        lhs = 30f;
                    } else if (!obs.hasPowerBox) {
                        return false;
                    } else {
                        lhs = obs.boxRange * 100f;
                    }
                } else if ("ammo".equals(key)) {
                    lhs = liveAmmo;
                } else if ("hp".equals(key)) {
                    lhs = obs.selfHp * 100f;
                } else {
                    return false;
                }
                if ("<=".equals(op)) return lhs <= rhs;
                if (">=".equals(op)) return lhs >= rhs;
                if ("<".equals(op)) return lhs < rhs;
                if (">".equals(op)) return lhs > rhs;
                return Math.abs(lhs - rhs) < 0.01f;
            }
        }
        return false;
    }

    private static float parseFloatSafe(String s, float def) {
        try {
            return Float.parseFloat(s);
        } catch (Throwable t) {
            return def;
        }
    }

    private static String[] splitTrim(String s, String delim) {
        List<String> parts = new ArrayList<>();
        int start = 0;
        String lower = s.toLowerCase();
        String dLower = delim.toLowerCase();
        while (true) {
            int idx = lower.indexOf(dLower, start);
            if (idx < 0) {
                String tail = s.substring(start).trim();
                if (!tail.isEmpty()) parts.add(tail);
                break;
            }
            String piece = s.substring(start, idx).trim();
            if (!piece.isEmpty()) parts.add(piece);
            start = idx + delim.length();
        }
        return parts.toArray(new String[0]);
    }
}
