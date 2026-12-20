package com.bs.shellybot;

import android.app.Activity;
import android.app.Dialog;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

public final class GitHubUpdater {

    public static final class ReleaseInfo {
        public final String tagName;
        public final String body;
        public final String apkUrl;

        public ReleaseInfo(String tagName, String body, String apkUrl) {
            this.tagName = tagName;
            this.body = body;
            this.apkUrl = apkUrl;
        }
    }

    private static Handler mainHandler;
    private static final AtomicBoolean CHECKING = new AtomicBoolean(false);
    private static volatile String skippedTagThisProcess = "";
    private static volatile File pendingApkForPermission = null;

    private static synchronized Handler mainHandler() {
        if (mainHandler == null) {
            mainHandler = new Handler(Looper.getMainLooper());
        }
        return mainHandler;
    }

    private static Dialog activeDialog;
    private static ProgressBar dialogProgress;
    private static TextView dialogStatusTv;
    private static TextView dialogCloseBtn;

    private GitHubUpdater() {}

    /**
     * Normalizes "owner/repo" or full "https://github.com/owner/repo..." URL into "owner/repo".
     */
    public static String parseRepoSlug(String raw) {
        if (raw == null) return "";
        String s = raw.trim();
        if (s.isEmpty()) return "";
        int ghIdx = s.toLowerCase().indexOf("github.com/");
        if (ghIdx >= 0) {
            s = s.substring(ghIdx + "github.com/".length());
        }
        while (s.startsWith("/")) s = s.substring(1);
        if (s.endsWith(".git")) s = s.substring(0, s.length() - 4);
        String[] parts = s.split("/");
        if (parts.length < 2) return "";
        String owner = parts[0].trim();
        String repo = parts[1].trim();
        if (owner.isEmpty() || repo.isEmpty()) return "";
        if (!owner.matches("[A-Za-z0-9_.-]+") || !repo.matches("[A-Za-z0-9_.-]+")) return "";
        return owner + "/" + repo;
    }

    /**
     * Compares numeric segments of remote release tag (e.g. "v1.3.0") against local versionName (e.g. "1.2").
     */
    public static boolean isNewerVersion(String remoteTag, String localVersion) {
        int[] rem = parseVersionParts(remoteTag);
        int[] loc = parseVersionParts(localVersion);
        if (rem.length == 0) return false;
        int max = Math.max(rem.length, loc.length);
        for (int i = 0; i < max; i++) {
            int r = i < rem.length ? rem[i] : 0;
            int l = i < loc.length ? loc[i] : 0;
            if (r > l) return true;
            if (r < l) return false;
        }
        return false;
    }

    private static int[] parseVersionParts(String v) {
        if (v == null) return new int[0];
        String s = v.trim();
        int start = 0;
        while (start < s.length() && !Character.isDigit(s.charAt(start))) {
            start++;
        }
        if (start >= s.length()) return new int[0];
        s = s.substring(start);
        int dash = s.indexOf('-');
        if (dash > 0) s = s.substring(0, dash);
        String[] tokens = s.split("\\.");
        List<Integer> list = new ArrayList<Integer>();
        for (String t : tokens) {
            StringBuilder digits = new StringBuilder();
            for (int i = 0; i < t.length(); i++) {
                char c = t.charAt(i);
                if (Character.isDigit(c)) digits.append(c);
                else break;
            }
            if (digits.length() > 0) {
                try {
                    list.add(Integer.parseInt(digits.toString()));
                } catch (NumberFormatException ignored) {
                }
            }
        }
        int[] out = new int[list.size()];
        for (int i = 0; i < list.size(); i++) out[i] = list.get(i);
        return out;
    }

    /**
     * Pure-Java parser for GitHub /repos/{owner}/{repo}/releases/latest JSON response.
     */
    public static ReleaseInfo parseLatestReleaseJson(String json) {
        String[] abis = null;
        try {
            abis = Build.SUPPORTED_ABIS;
        } catch (Throwable ignored) {
        }
        return parseLatestReleaseJson(json, abis);
    }

    public static ReleaseInfo parseLatestReleaseJson(String json, String[] supportedAbis) {
        if (json == null || json.isEmpty()) return null;
        String tag = extractFirstJsonStringValue(json, "tag_name", 0);
        if (tag == null || tag.isEmpty()) return null;
        String body = extractFirstJsonStringValue(json, "body", 0);

        List<String> apkUrls = new ArrayList<String>();
        int searchFrom = 0;
        while (true) {
            int keyPos = findJsonKey(json, "browser_download_url", searchFrom);
            if (keyPos < 0) break;
            String url = extractJsonStringAtKey(json, keyPos, "browser_download_url");
            searchFrom = keyPos + 20;
            if (url != null) {
                String clean = url;
                int q = clean.indexOf('?');
                if (q >= 0) clean = clean.substring(0, q);
                if (clean.toLowerCase().endsWith(".apk")) {
                    apkUrls.add(url);
                }
            }
        }
        String apkUrl = pickApkForAbis(apkUrls, supportedAbis);
        return new ReleaseInfo(tag, body != null ? body : "", apkUrl);
    }

    private static String pickApkForAbis(List<String> apkUrls, String[] abis) {
        if (apkUrls.isEmpty()) return null;
        boolean preferX86 = false;
        if (abis != null && abis.length > 0) {
            boolean hasArm64 = false;
            boolean hasX86_64 = false;
            for (String a : abis) {
                if ("arm64-v8a".equalsIgnoreCase(a)) hasArm64 = true;
                else if ("x86_64".equalsIgnoreCase(a)) hasX86_64 = true;
            }
            preferX86 = hasX86_64 && !hasArm64;
        }
        if (preferX86) {
            for (String u : apkUrls) {
                if (u.toLowerCase().contains("x86_64")) return u;
            }
        } else {
            for (String u : apkUrls) {
                if (!u.toLowerCase().contains("x86_64")) return u;
            }
        }
        return apkUrls.get(0);
    }

    private static String extractFirstJsonStringValue(String json, String key, int from) {
        int keyPos = findJsonKey(json, key, from);
        if (keyPos < 0) return null;
        return extractJsonStringAtKey(json, keyPos, key);
    }

    private static int findJsonKey(String json, String key, int from) {
        String needle = "\"" + key + "\"";
        int idx = from;
        while (idx < json.length()) {
            int pos = json.indexOf(needle, idx);
            if (pos < 0) return -1;
            int after = pos + needle.length();
            while (after < json.length() && Character.isWhitespace(json.charAt(after))) after++;
            if (after < json.length() && json.charAt(after) == ':') {
                return pos;
            }
            idx = pos + needle.length();
        }
        return -1;
    }

    private static String extractJsonStringAtKey(String json, int keyPos, String key) {
        int i = keyPos + key.length() + 2;
        while (i < json.length() && Character.isWhitespace(json.charAt(i))) i++;
        if (i >= json.length() || json.charAt(i) != ':') return null;
        i++;
        while (i < json.length() && Character.isWhitespace(json.charAt(i))) i++;
        if (i >= json.length() || json.charAt(i) != '"') return null;
        i++;
        StringBuilder sb = new StringBuilder();
        while (i < json.length()) {
            char c = json.charAt(i++);
            if (c == '"') {
                return sb.toString();
            }
            if (c == '\\' && i < json.length()) {
                char esc = json.charAt(i++);
                switch (esc) {
                    case '"': sb.append('"'); break;
                    case '\\': sb.append('\\'); break;
                    case '/': sb.append('/'); break;
                    case 'n': sb.append('\n'); break;
                    case 'r': break;
                    case 't': sb.append('\t'); break;
                    case 'u':
                        if (i + 4 <= json.length()) {
                            try {
                                sb.append((char) Integer.parseInt(json.substring(i, i + 4), 16));
                            } catch (NumberFormatException ignored) {
                            }
                            i += 4;
                        }
                        break;
                    default: sb.append(esc); break;
                }
            } else {
                sb.append(c);
            }
        }
        return null;
    }

    public static void checkOnStartup(final Activity activity, final boolean manualClick) {
        final String slug = parseRepoSlug(BotConfig.get().githubRepo);
        if (slug.isEmpty()) {
            if (manualClick) {
                Toast.makeText(activity, "Вкажи GitHub репозиторій (username/repo)", Toast.LENGTH_SHORT).show();
            }
            return;
        }
        if (!CHECKING.compareAndSet(false, true)) {
            return;
        }

        if (manualClick) {
            Toast.makeText(activity, "Перевірка оновлень на GitHub (" + slug + ")...", Toast.LENGTH_SHORT).show();
        }

        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    String apiUrl = "https://api.github.com/repos/" + slug + "/releases/latest";
                    String json = httpGetString(apiUrl);
                    final ReleaseInfo rel = parseLatestReleaseJson(json);

                    PackageInfo myInfo = activity.getPackageManager().getPackageInfo(activity.getPackageName(), 0);
                    final String localVer = myInfo.versionName != null ? myInfo.versionName : "1.0";
                    final int localCode = myInfo.versionCode;

                    if (rel == null || rel.apkUrl == null || rel.apkUrl.isEmpty()) {
                        CHECKING.set(false);
                        if (manualClick) {
                            postToast(activity, "Релізів з APK на GitHub поки немає");
                        }
                        return;
                    }

                    if (!isNewerVersion(rel.tagName, localVer) || rel.tagName.equals(skippedTagThisProcess)) {
                        CHECKING.set(false);
                        if (manualClick) {
                            postToast(activity, "✅ У тебе вже остання версія (" + localVer + ")");
                        }
                        return;
                    }

                    // Show Update Progress Window immediately WITHOUT confirmation prompt!
                    mainHandler().post(new Runnable() {
                        @Override
                        public void run() {
                            showUpdateProgressWindow(activity, rel, localVer);
                        }
                    });

                    File outApk = new File(activity.getCacheDir(), "shelly_update.apk");
                    downloadFileWithProgress(rel.apkUrl, outApk);

                    // Verify downloaded APK integrity & versionCode to avoid corrupt/loop updates
                    PackageInfo archive = activity.getPackageManager()
                            .getPackageArchiveInfo(outApk.getAbsolutePath(), 0);
                    if (archive == null || !activity.getPackageName().equals(archive.packageName)) {
                        throw new IllegalStateException("Завантажений APK пошкоджений або має інший packageId");
                    }
                    if (archive.versionCode <= localCode && !isNewerVersion(archive.versionName, localVer)) {
                        skippedTagThisProcess = rel.tagName;
                        CHECKING.set(false);
                        onInstallerFeedback("Реліз " + rel.tagName + " містить ту саму версію APK.", true, false);
                        return;
                    }

                    installApkAutomatically(activity, outApk);
                } catch (final Throwable t) {
                    CHECKING.set(false);
                    if (activeDialog != null) {
                        onInstallerFeedback("Помилка оновлення: " + t.getMessage(), true, true);
                    } else if (manualClick) {
                        postToast(activity, "Помилка перевірки GitHub: " + t.getMessage());
                    }
                }
            }
        }, "ShellyGitHubUpdater").start();
    }

    public static void resumePendingInstallIfReady(Activity activity) {
        File apk = pendingApkForPermission;
        if (apk != null && apk.exists() && canInstallPackages(activity)) {
            pendingApkForPermission = null;
            installApkAutomatically(activity, apk);
        }
    }

    public static boolean canInstallPackages(Context ctx) {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.O
                || ctx.getPackageManager().canRequestPackageInstalls();
    }

    private static void installApkAutomatically(final Activity activity, final File apkFile) {
        // Remove floating overlay & radar so Android's tapjacking guard does not block installer/permission taps
        OverlayBotService.stopForSystemDialog(activity);
        if (!canInstallPackages(activity)) {
            pendingApkForPermission = apkFile;
            CHECKING.set(false);
            onInstallerFeedback(
                    "Дозволь «Установлення невідомих програм» для Shelly Bot — після повернення оновлення встановиться само!",
                    true, false);
            mainHandler().post(new Runnable() {
                @Override
                public void run() {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        try {
                            Intent i = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                    Uri.parse("package:" + activity.getPackageName()));
                            activity.startActivity(i);
                        } catch (Throwable ignored) {
                        }
                    }
                }
            });
            return;
        }

        onInstallerFeedback("Встановлення оновлення...", false, false);

        new Thread(new Runnable() {
            @Override
            public void run() {
                PackageInstaller.Session session = null;
                try {
                    PackageInstaller installer = activity.getPackageManager().getPackageInstaller();
                    PackageInstaller.SessionParams params =
                            new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
                    params.setAppPackageName(activity.getPackageName());

                    // Official Android 12+ silent self-update API (no confirmation dialog when owned by app)
                    if (Build.VERSION.SDK_INT >= 31) {
                        params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED);
                    }
                    if (Build.VERSION.SDK_INT >= 34) {
                        params.setRequestUpdateOwnership(true);
                    }

                    int sessionId = installer.createSession(params);
                    session = installer.openSession(sessionId);

                    long totalBytes = apkFile.length();
                    InputStream in = new FileInputStream(apkFile);
                    OutputStream out = session.openWrite("shelly_update_apk", 0, totalBytes);
                    try {
                        byte[] buf = new byte[16384];
                        int n;
                        while ((n = in.read(buf)) != -1) {
                            out.write(buf, 0, n);
                        }
                        session.fsync(out);
                    } finally {
                        try { in.close(); } catch (Throwable ignored) {}
                        try { out.close(); } catch (Throwable ignored) {}
                    }

                    Intent cbIntent = new Intent(activity, UpdateInstallReceiver.class);
                    cbIntent.setAction(UpdateInstallReceiver.ACTION_INSTALL_COMMIT);
                    cbIntent.setPackage(activity.getPackageName());

                    int piFlags = PendingIntent.FLAG_UPDATE_CURRENT
                            | (Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0);
                    PendingIntent pi = PendingIntent.getBroadcast(activity, sessionId, cbIntent, piFlags);

                    session.commit(pi.getIntentSender());
                    session.close();
                    CHECKING.set(false);
                } catch (Throwable t) {
                    if (session != null) {
                        try { session.abandon(); } catch (Throwable ignored) {}
                    }
                    CHECKING.set(false);
                    onInstallerFeedback("Помилка інсталятора: " + t.getMessage(), true, true);
                }
            }
        }, "ShellyApkInstaller").start();
    }

    private static void showUpdateProgressWindow(Activity activity, ReleaseInfo rel, String localVer) {
        if (activity.isFinishing()) return;
        dismissDialogSafe();

        Dialog dlg = new Dialog(activity);
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dlg.setCancelable(false);
        dlg.setCanceledOnTouchOutside(false);
        if (dlg.getWindow() != null) {
            dlg.getWindow().setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        }

        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xFF1B152E);
        bg.setCornerRadius(dp(activity, 16));
        bg.setStroke(dp(activity, 2), 0xFF9C4DFF);
        box.setBackground(bg);
        int pad = dp(activity, 18);
        box.setPadding(pad, pad, pad, pad);

        TextView title = new TextView(activity);
        title.setText("🔄 Оновлення Shelly Bot " + rel.tagName);
        title.setTextColor(0xFFFFD54F);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        box.addView(title);

        TextView verSub = new TextView(activity);
        verSub.setText("Поточна версія: v" + localVer + "  →  Нова: " + rel.tagName);
        verSub.setTextColor(0xFFB39DDB);
        verSub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        verSub.setPadding(0, dp(activity, 4), 0, dp(activity, 8));
        box.addView(verSub);

        if (rel.body != null && !rel.body.trim().isEmpty()) {
            TextView notes = new TextView(activity);
            String text = rel.body.trim();
            if (text.length() > 260) text = text.substring(0, 260) + "...";
            notes.setText(text);
            notes.setTextColor(0xFFE0E0E0);
            notes.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            notes.setPadding(0, 0, 0, dp(activity, 10));
            box.addView(notes);
        }

        ProgressBar pb = new ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal);
        pb.setMax(100);
        pb.setProgress(0);
        LinearLayout.LayoutParams pblp = new LinearLayout.LayoutParams(
                dp(activity, 270), LinearLayout.LayoutParams.WRAP_CONTENT);
        pblp.topMargin = dp(activity, 4);
        pblp.bottomMargin = dp(activity, 8);
        box.addView(pb, pblp);

        TextView status = new TextView(activity);
        status.setText("Завантаження APK з GitHub: 0%...");
        status.setTextColor(Color.WHITE);
        status.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        box.addView(status);

        TextView closeBtn = new TextView(activity);
        closeBtn.setText("Закрити");
        closeBtn.setGravity(Gravity.CENTER);
        closeBtn.setTextColor(Color.WHITE);
        closeBtn.setTypeface(Typeface.DEFAULT_BOLD);
        GradientDrawable btnBg = new GradientDrawable();
        btnBg.setColor(0xFF455A64);
        btnBg.setCornerRadius(dp(activity, 8));
        closeBtn.setBackground(btnBg);
        closeBtn.setPadding(dp(activity, 12), dp(activity, 8), dp(activity, 12), dp(activity, 8));
        closeBtn.setVisibility(View.GONE);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        clp.topMargin = dp(activity, 12);
        closeBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dismissDialogSafe();
            }
        });
        box.addView(closeBtn, clp);

        dlg.setContentView(box);
        activeDialog = dlg;
        dialogProgress = pb;
        dialogStatusTv = status;
        dialogCloseBtn = closeBtn;
        try {
            dlg.show();
        } catch (Throwable ignored) {
        }
    }

    public static void onInstallerFeedback(final String message, final boolean allowClose, final boolean isError) {
        mainHandler().post(new Runnable() {
            @Override
            public void run() {
                if (dialogStatusTv != null) {
                    dialogStatusTv.setText(message);
                    dialogStatusTv.setTextColor(isError ? 0xFFFF8A80 : 0xFF69F0AE);
                }
                if (dialogProgress != null && !isError) {
                    dialogProgress.setProgress(100);
                }
                if (dialogCloseBtn != null && allowClose) {
                    dialogCloseBtn.setVisibility(View.VISIBLE);
                }
                if (activeDialog != null && allowClose) {
                    activeDialog.setCancelable(true);
                }
            }
        });
    }

    private static void dismissDialogSafe() {
        if (activeDialog != null) {
            try {
                activeDialog.dismiss();
            } catch (Throwable ignored) {
            }
            activeDialog = null;
        }
    }

    private static String httpGetString(String urlStr) throws Exception {
        HttpURLConnection conn = openFollowingRedirects(urlStr, "application/vnd.github+json");
        try {
            int code = conn.getResponseCode();
            if (code == 404) {
                return "";
            }
            if (code < 200 || code >= 300) {
                throw new IllegalStateException("GitHub HTTP " + code);
            }
            InputStream in = new BufferedInputStream(conn.getInputStream());
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) != -1) {
                bos.write(buf, 0, n);
            }
            in.close();
            return new String(bos.toByteArray(), StandardCharsets.UTF_8);
        } finally {
            conn.disconnect();
        }
    }

    private static void downloadFileWithProgress(String urlStr, File destFile) throws Exception {
        HttpURLConnection conn = openFollowingRedirects(urlStr, "application/octet-stream");
        try {
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) {
                throw new IllegalStateException("Download HTTP " + code);
            }
            final int total = conn.getContentLength();
            InputStream in = new BufferedInputStream(conn.getInputStream());
            File tmp = new File(destFile.getParentFile(), "shelly_update.part");
            FileOutputStream out = new FileOutputStream(tmp);
            try {
                byte[] buf = new byte[16384];
                int read = 0;
                int lastPct = -1;
                int n;
                while ((n = in.read(buf)) != -1) {
                    out.write(buf, 0, n);
                    read += n;
                    final int pct = total > 0 ? Math.min(100, (int) ((read * 100L) / total)) : 50;
                    if (pct != lastPct) {
                        lastPct = pct;
                        final int kb = read / 1024;
                        mainHandler().post(new Runnable() {
                            @Override
                            public void run() {
                                if (dialogProgress != null) dialogProgress.setProgress(pct);
                                if (dialogStatusTv != null) {
                                    dialogStatusTv.setText("Завантаження з GitHub: " + pct + "% (" + kb + " КБ)");
                                }
                            }
                        });
                    }
                }
                out.flush();
            } finally {
                try { in.close(); } catch (Throwable ignored) {}
                try { out.close(); } catch (Throwable ignored) {}
            }
            if (destFile.exists()) destFile.delete();
            if (!tmp.renameTo(destFile)) {
                throw new IllegalStateException("Не вдалося зберегти APK");
            }
        } finally {
            conn.disconnect();
        }
    }

    private static HttpURLConnection openFollowingRedirects(String urlStr, String accept) throws Exception {
        String current = urlStr;
        for (int hop = 0; hop < 6; hop++) {
            HttpURLConnection conn = (HttpURLConnection) new URL(current).openConnection();
            conn.setInstanceFollowRedirects(true);
            conn.setConnectTimeout(9000);
            conn.setReadTimeout(15000);
            conn.setRequestProperty("User-Agent", "ShellyBot-Android-Updater");
            conn.setRequestProperty("Accept", accept);
            int code = conn.getResponseCode();
            if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                String loc = conn.getHeaderField("Location");
                conn.disconnect();
                if (loc == null || loc.isEmpty()) {
                    throw new IllegalStateException("Порожній редірект GitHub");
                }
                current = new URL(new URL(current), loc).toString();
                continue;
            }
            return conn;
        }
        throw new IllegalStateException("Забагато редіректів");
    }

    private static void postToast(final Activity activity, final String text) {
        mainHandler().post(new Runnable() {
            @Override
            public void run() {
                Toast.makeText(activity, text, Toast.LENGTH_SHORT).show();
            }
        });
    }

    private static int dp(Context ctx, int v) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, v, ctx.getResources().getDisplayMetrics()));
    }
}
