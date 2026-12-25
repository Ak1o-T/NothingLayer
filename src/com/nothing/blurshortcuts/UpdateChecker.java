package com.nothing.blurshortcuts;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.content.pm.SigningInfo;
import android.os.Build;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * Checks GitHub Releases for Ak1o-T/NothingLayer, downloads the latest APK
 * with progress reporting, and installs it via root (`su -c pm install -r`) with a
 * fallback to Android's PackageInstaller session API.
 */
public final class UpdateChecker {

    public static final String GITHUB_API_LATEST =
            "https://api.github.com/repos/Ak1o-T/NothingLayer/releases/latest";

    private UpdateChecker() {}

    public static final class ReleaseInfo {
        public final String tagName;
        public final String version;
        public final String notes;
        public final String apkUrl;
        public final String apkName;
        public final long apkSize;

        public ReleaseInfo(String tagName, String version, String notes,
                           String apkUrl, String apkName, long apkSize) {
            this.tagName = tagName;
            this.version = version;
            this.notes = notes;
            this.apkUrl = apkUrl;
            this.apkName = apkName;
            this.apkSize = apkSize;
        }
    }

    public interface CheckCallback {
        void onUpToDate(String latestTag);
        void onUpdateAvailable(ReleaseInfo info);
        void onError(String message);
    }

    public interface DownloadCallback {
        void onProgress(int percent, long downloaded, long total);
        void onInstalling();
        void onFallbackInstaller();
        void onInstalled();
        void onError(String message);
    }

    public static String normalizeVersion(String raw) {
        if (raw == null) return "0.0.0";
        String s = raw.trim();
        if (s.startsWith("v") || s.startsWith("V")) {
            s = s.substring(1);
        }
        int dash = s.indexOf('-');
        if (dash > 0) s = s.substring(0, dash);
        int space = s.indexOf(' ');
        if (space > 0) s = s.substring(0, space);
        return s.trim();
    }

    /** Returns > 0 if latest > current, 0 if equal, < 0 if latest < current. */
    public static int compareVersions(String latestRaw, String currentRaw) {
        String[] a = normalizeVersion(latestRaw).split("\\.");
        String[] b = normalizeVersion(currentRaw).split("\\.");
        int n = Math.max(a.length, b.length);
        for (int i = 0; i < n; i++) {
            int va = parseIntSafe(i < a.length ? a[i] : "0");
            int vb = parseIntSafe(i < b.length ? b[i] : "0");
            if (va != vb) return Integer.compare(va, vb);
        }
        return 0;
    }

    private static int parseIntSafe(String s) {
        if (s == null || s.isEmpty()) return 0;
        StringBuilder digits = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= '0' && c <= '9') digits.append(c);
            else break;
        }
        if (digits.length() == 0) return 0;
        try {
            return Integer.parseInt(digits.toString());
        } catch (Throwable ignored) {
            return 0;
        }
    }

    /**
     * Extracts the section matching the active app language from bilingual/multilingual
     * GitHub release notes (e.g. `## English` / `## Русский`) and cleans raw Markdown
     * syntax into readable plain text for the Android dialog.
     */
    public static String extractLocalizedNotes(String rawNotes, String lang) {
        if (rawNotes == null) return "";
        String normalized = rawNotes.replace("\r\n", "\n").trim();
        if (normalized.isEmpty()) return "";

        String[] wantedHeaders;
        if ("ru".equals(lang)) {
            wantedHeaders = new String[]{"русский", "russian", "ru"};
        } else if ("uk".equals(lang)) {
            wantedHeaders = new String[]{"українська", "ukrainian", "uk", "русский", "english"};
        } else if ("zh".equals(lang)) {
            wantedHeaders = new String[]{"中文", "chinese", "zh", "english"};
        } else if ("de".equals(lang)) {
            wantedHeaders = new String[]{"deutsch", "german", "de", "english"};
        } else if ("es".equals(lang)) {
            wantedHeaders = new String[]{"español", "spanish", "es", "english"};
        } else if ("fr".equals(lang)) {
            wantedHeaders = new String[]{"français", "french", "fr", "english"};
        } else if ("pt".equals(lang)) {
            wantedHeaders = new String[]{"português", "portuguese", "pt", "english"};
        } else if ("ja".equals(lang)) {
            wantedHeaders = new String[]{"日本語", "japanese", "ja", "english"};
        } else if ("ko".equals(lang)) {
            wantedHeaders = new String[]{"한국어", "korean", "ko", "english"};
        } else {
            wantedHeaders = new String[]{"english", "en"};
        }

        // Split by top-level `## ` language headings
        String[] lines = normalized.split("\n");
        java.util.LinkedHashMap<String, StringBuilder> sections = new java.util.LinkedHashMap<>();
        String currentKey = null;
        for (String line : lines) {
            String trimmed = line.trim();
            if (trimmed.startsWith("## ") && !trimmed.startsWith("### ")) {
                currentKey = trimmed.substring(3).trim().toLowerCase(java.util.Locale.ROOT);
                if (!sections.containsKey(currentKey)) {
                    sections.put(currentKey, new StringBuilder());
                }
                continue;
            }
            if (currentKey != null) {
                sections.get(currentKey).append(line).append('\n');
            }
        }

        String chosen = null;
        if (!sections.isEmpty()) {
            for (String wanted : wantedHeaders) {
                for (java.util.Map.Entry<String, StringBuilder> e : sections.entrySet()) {
                    if (e.getKey().equals(wanted) || e.getKey().contains(wanted)) {
                        String candidate = e.getValue().toString().trim();
                        if (!candidate.isEmpty()) {
                            chosen = candidate;
                            break;
                        }
                    }
                }
                if (chosen != null) break;
            }
        }
        if (chosen == null) chosen = normalized;
        return cleanMarkdownForDialog(chosen);
    }

    private static String cleanMarkdownForDialog(String text) {
        StringBuilder out = new StringBuilder();
        String[] lines = text.split("\n");
        boolean lastBlank = true;
        for (String raw : lines) {
            String line = raw.trim();
            if (line.equals("---") || line.equals("***") || line.equals("___")) continue;
            if (line.isEmpty()) {
                if (!lastBlank) {
                    out.append('\n');
                    lastBlank = true;
                }
                continue;
            }
            if (line.startsWith("#### ")) line = line.substring(5).trim();
            else if (line.startsWith("### ")) line = line.substring(4).trim();
            else if (line.startsWith("## ")) line = line.substring(3).trim();
            else if (line.startsWith("# ")) line = line.substring(2).trim();
            else if (line.startsWith("> ")) line = line.substring(2).trim();

            if (line.startsWith("- ") || line.startsWith("* ")) {
                line = "• " + line.substring(2).trim();
            }
            line = line.replace("**", "").replace("__", "").replace("`", "");
            out.append(line).append('\n');
            lastBlank = false;
        }
        return out.toString().trim();
    }

    public static void checkLatest(final String currentVersion, final CheckCallback cb) {
        new Thread(new Runnable() {
            @Override
            public void run() {
                HttpURLConnection conn = null;
                try {
                    conn = openConnection(GITHUB_API_LATEST);
                    conn.setRequestProperty("Accept", "application/vnd.github+json");
                    int code = conn.getResponseCode();
                    if (code != 200) {
                        cb.onError("HTTP " + code);
                        return;
                    }
                    StringBuilder sb = new StringBuilder();
                    BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream(), "UTF-8"));
                    try {
                        String line;
                        while ((line = br.readLine()) != null) sb.append(line);
                    } finally {
                        br.close();
                    }

                    JSONObject json = new JSONObject(sb.toString());
                    String tag = json.optString("tag_name", "").trim();
                    if (tag.isEmpty()) {
                        cb.onError("Empty release tag");
                        return;
                    }
                    String notes = json.optString("body", "").trim();

                    String apkUrl = null;
                    String apkName = null;
                    long apkSize = 0L;
                    JSONArray assets = json.optJSONArray("assets");
                    if (assets != null) {
                        for (int i = 0; i < assets.length(); i++) {
                            JSONObject asset = assets.optJSONObject(i);
                            if (asset == null) continue;
                            String name = asset.optString("name", "");
                            if (name.toLowerCase().endsWith(".apk")) {
                                apkUrl = asset.optString("browser_download_url", null);
                                apkName = name;
                                apkSize = asset.optLong("size", 0L);
                                break;
                            }
                        }
                    }

                    if (compareVersions(tag, currentVersion) > 0) {
                        cb.onUpdateAvailable(new ReleaseInfo(
                                tag, normalizeVersion(tag), notes, apkUrl, apkName, apkSize));
                    } else {
                        cb.onUpToDate(tag);
                    }
                } catch (Throwable t) {
                    String msg = t.getMessage();
                    cb.onError((msg != null && !msg.isEmpty()) ? msg : t.getClass().getSimpleName());
                } finally {
                    if (conn != null) conn.disconnect();
                }
            }
        }, "NothingBlurUpdateCheck").start();
    }

    public static void downloadAndInstall(final Context ctx, final ReleaseInfo info, final DownloadCallback cb) {
        new Thread(new Runnable() {
            @Override
            public void run() {
                File outFile = new File(ctx.getCacheDir(), "nbs_update.apk");
                HttpURLConnection conn = null;
                try {
                    if (info == null || info.apkUrl == null || info.apkUrl.isEmpty()) {
                        cb.onError("Missing APK URL");
                        return;
                    }
                    if (outFile.exists()) outFile.delete();

                    conn = openConnectionFollowingRedirects(info.apkUrl, 6);
                    int code = conn.getResponseCode();
                    if (code != 200) {
                        cb.onError("HTTP " + code);
                        return;
                    }

                    long total = conn.getContentLengthLong();
                    if (total <= 0L) total = info.apkSize;
                    if (total > MAX_UPDATE_APK_BYTES) {
                        cb.onError("Downloaded APK exceeds maximum allowed size");
                        return;
                    }

                    InputStream in = conn.getInputStream();
                    FileOutputStream fos = new FileOutputStream(outFile);
                    try {
                        byte[] buf = new byte[16384];
                        long downloaded = 0L;
                        int lastPct = -1;
                        int read;
                        while ((read = in.read(buf)) != -1) {
                            downloaded += read;
                            if (downloaded > MAX_UPDATE_APK_BYTES) {
                                throw new java.io.IOException("Downloaded APK exceeds maximum allowed size");
                            }
                            fos.write(buf, 0, read);
                            int pct = (total > 0L)
                                    ? (int) Math.min(100L, (downloaded * 100L) / total)
                                    : -1;
                            if (pct != lastPct || total <= 0L) {
                                lastPct = pct;
                                cb.onProgress(pct, downloaded, total);
                            }
                        }
                        fos.flush();
                    } finally {
                        try { fos.close(); } catch (Throwable ignored) {}
                        try { in.close(); } catch (Throwable ignored) {}
                    }

                    String validationErr = validateDownloadedApk(ctx, outFile);
                    if (validationErr != null) {
                        cb.onError(validationErr);
                        return;
                    }

                    cb.onInstalling();
                    String rootErr = installViaRoot(outFile);
                    if (rootErr == null) {
                        cb.onInstalled();
                        return;
                    }

                    // Root unavailable or denied -> fall back to Android PackageInstaller session UI
                    cb.onFallbackInstaller();
                    installViaPackageInstaller(ctx, outFile);
                } catch (Throwable t) {
                    String msg = t.getMessage();
                    cb.onError((msg != null && !msg.isEmpty()) ? msg : t.getClass().getSimpleName());
                } finally {
                    if (conn != null) conn.disconnect();
                    try {
                        if (outFile.exists()) outFile.delete();
                    } catch (Throwable ignored) {}
                }
            }
        }, "NothingBlurUpdateDownload").start();
    }

    private static HttpURLConnection openConnection(String urlStr) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setConnectTimeout(12000);
        conn.setReadTimeout(20000);
        conn.setInstanceFollowRedirects(true);
        conn.setRequestProperty("User-Agent", "NothingLayer-Updater");
        return conn;
    }

    private static HttpURLConnection openConnectionFollowingRedirects(String urlStr, int maxHops) throws Exception {
        String cur = urlStr;
        for (int i = 0; i < maxHops; i++) {
            URL curUrl = new URL(cur);
            if (!"https".equalsIgnoreCase(curUrl.getProtocol())) {
                throw new SecurityException("Blocked non-HTTPS update URL: " + curUrl.getProtocol());
            }
            HttpURLConnection conn = openConnection(cur);
            conn.setInstanceFollowRedirects(false);
            int code = conn.getResponseCode();
            if (code == HttpURLConnection.HTTP_MOVED_TEMP
                    || code == HttpURLConnection.HTTP_MOVED_PERM
                    || code == HttpURLConnection.HTTP_SEE_OTHER
                    || code == 307 || code == 308) {
                String loc = conn.getHeaderField("Location");
                if (loc == null || loc.isEmpty()) return conn;
                conn.disconnect();
                URL nextUrl = new URL(curUrl, loc);
                if (!"https".equalsIgnoreCase(nextUrl.getProtocol())) {
                    throw new SecurityException("Blocked non-HTTPS redirect: " + nextUrl.getProtocol());
                }
                cur = nextUrl.toString();
            } else {
                return conn;
            }
        }
        throw new java.io.IOException("Too many redirects");
    }

    private static final long MAX_UPDATE_APK_BYTES = 50L * 1024L * 1024L;

    /**
     * Validates that the downloaded APK is a genuine newer build of this package
     * signed by the exact same signing certificate(s) as the currently installed app.
     * Returns null if valid, or an error description on failure.
     */
    @SuppressWarnings("deprecation")
    private static String validateDownloadedApk(Context ctx, File apkFile) {
        if (apkFile == null || !apkFile.exists() || apkFile.length() < 1024L) {
            return "Downloaded APK is empty";
        }
        if (apkFile.length() > MAX_UPDATE_APK_BYTES) {
            return "Downloaded APK exceeds maximum allowed size";
        }
        try {
            PackageManager pm = ctx.getPackageManager();
            int flags = (Build.VERSION.SDK_INT >= 28)
                    ? PackageManager.GET_SIGNING_CERTIFICATES
                    : PackageManager.GET_SIGNATURES;
            PackageInfo archiveInfo = pm.getPackageArchiveInfo(apkFile.getAbsolutePath(), flags);
            if (archiveInfo == null) {
                return "Invalid APK archive";
            }
            String expectedPkg = ctx.getPackageName();
            if (!expectedPkg.equals(archiveInfo.packageName)) {
                return "APK package mismatch: " + archiveInfo.packageName;
            }
            PackageInfo installedInfo = pm.getPackageInfo(expectedPkg, flags);
            long archiveVc = (Build.VERSION.SDK_INT >= 28)
                    ? archiveInfo.getLongVersionCode()
                    : archiveInfo.versionCode;
            long installedVc = (Build.VERSION.SDK_INT >= 28)
                    ? installedInfo.getLongVersionCode()
                    : installedInfo.versionCode;
            if (archiveVc <= installedVc) {
                return "APK version (" + archiveVc + ") is not newer than installed (" + installedVc + ")";
            }
            if (!signaturesMatch(installedInfo, archiveInfo)) {
                return "APK signature does not match installed app";
            }
            return null;
        } catch (Throwable t) {
            String msg = t.getMessage();
            return "APK verification failed: " + ((msg != null && !msg.isEmpty()) ? msg : t.getClass().getSimpleName());
        }
    }

    @SuppressWarnings("deprecation")
    private static boolean signaturesMatch(PackageInfo installedInfo, PackageInfo archiveInfo) {
        Signature[] installedSigs = extractSigners(installedInfo);
        Signature[] archiveSigs = extractSigners(archiveInfo);
        if (installedSigs == null || installedSigs.length == 0
                || archiveSigs == null || archiveSigs.length == 0
                || installedSigs.length != archiveSigs.length) {
            return false;
        }
        Set<String> installedSet = new HashSet<>();
        for (Signature s : installedSigs) {
            if (s == null) return false;
            installedSet.add(Arrays.toString(s.toByteArray()));
        }
        for (Signature s : archiveSigs) {
            if (s == null || !installedSet.contains(Arrays.toString(s.toByteArray()))) {
                return false;
            }
        }
        return true;
    }

    @SuppressWarnings("deprecation")
    private static Signature[] extractSigners(PackageInfo info) {
        if (info == null) return null;
        if (Build.VERSION.SDK_INT >= 28) {
            SigningInfo si = info.signingInfo;
            if (si != null) {
                return si.hasMultipleSigners() ? si.getApkContentsSigners() : si.getSigningCertificateHistory();
            }
        }
        return info.signatures;
    }

    /** Returns null on success, or an error string on failure. */
    private static String installViaRoot(File apkFile) {
        try {
            String path = apkFile.getAbsolutePath().replace("'", "'\\''");
            String cmd = "cp '" + path + "' /data/local/tmp/nbs_update.apk"
                    + " && chmod 644 /data/local/tmp/nbs_update.apk"
                    + " && pm install -r /data/local/tmp/nbs_update.apk; "
                    + "rc=$?; rm -f /data/local/tmp/nbs_update.apk; exit $rc";
            ProcessBuilder pb = new ProcessBuilder("su", "-c", cmd);
            pb.redirectErrorStream(true);
            final Process p = pb.start();
            final StringBuilder out = new StringBuilder();
            Thread reader = new Thread(new Runnable() {
                @Override
                public void run() {
                    try (BufferedReader br = new BufferedReader(new InputStreamReader(p.getInputStream()))) {
                        String line;
                        while ((line = br.readLine()) != null) {
                            synchronized (out) {
                                if (out.length() < 8192) out.append(line).append('\n');
                            }
                        }
                    } catch (Throwable ignored) {}
                }
            }, "NothingBlurRootInstallReader");
            reader.setDaemon(true);
            reader.start();
            boolean finished = p.waitFor(60, TimeUnit.SECONDS);
            if (!finished) {
                p.destroyForcibly();
                try { reader.join(500); } catch (InterruptedException ignored) {}
                return "Root installer timed out";
            }
            try { reader.join(2000); } catch (InterruptedException ignored) {}
            int rc = p.exitValue();
            if (rc == 0) return null;
            String msg;
            synchronized (out) {
                msg = out.toString().trim();
            }
            return msg.isEmpty() ? ("exit " + rc) : msg;
        } catch (Throwable t) {
            return t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName();
        }
    }

    private static void installViaPackageInstaller(Context ctx, File apkFile) throws Exception {
        PackageInstaller pi = ctx.getPackageManager().getPackageInstaller();
        PackageInstaller.SessionParams params = new PackageInstaller.SessionParams(
                PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        params.setSize(apkFile.length());
        int sessionId = pi.createSession(params);
        PackageInstaller.Session session = pi.openSession(sessionId);
        try {
            OutputStream out = session.openWrite("nbs_update.apk", 0, apkFile.length());
            FileInputStream in = new FileInputStream(apkFile);
            try {
                byte[] buf = new byte[16384];
                int r;
                while ((r = in.read(buf)) != -1) {
                    out.write(buf, 0, r);
                }
                session.fsync(out);
            } finally {
                try { in.close(); } catch (Throwable ignored) {}
                try { out.close(); } catch (Throwable ignored) {}
            }
            Intent intent = new Intent(ctx, SettingsActivity.class);
            int flags = PendingIntent.FLAG_UPDATE_CURRENT;
            if (Build.VERSION.SDK_INT >= 31) flags |= PendingIntent.FLAG_MUTABLE;
            PendingIntent piIntent = PendingIntent.getActivity(ctx, sessionId, intent, flags);
            session.commit(piIntent.getIntentSender());
        } finally {
            session.close();
        }
    }
}
