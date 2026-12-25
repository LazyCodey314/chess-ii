package io.github.lazycodey314.chess2;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInstaller;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;

/**
 * In-app updates for the Android shell.
 *
 * The APK is published as the asset "Chess-II-Android.apk" of the GitHub release "android".
 * When that asset is newer than the moment this copy was installed, the app offers the update,
 * downloads it straight into an install session and hands over to Android's install screen
 * (Android always asks the user to confirm installs of apps from outside a store).
 * The game itself is the live website, so game updates never need a new APK.
 */
final class Updater {
  static final String API = "https://api.github.com/repos/LazyCodey314/chess-ii/releases/tags/android";
  static final String ASSET = "Chess-II-Android.apk";
  static final String FALLBACK = "https://github.com/LazyCodey314/chess-ii/releases/download/android/" + ASSET;
  static final String ACTION_STATUS = "io.github.lazycodey314.chess2.INSTALL_STATUS";
  static final long CHECK_EVERY = 30 * 60 * 1000L;      // at most one check per 30 minutes
  static final long SNOOZE = 12 * 60 * 60 * 1000L;      // "Later" hides that update for 12 hours
  static final long MARGIN = 3 * 60 * 1000L;            // clock slack between GitHub and the phone

  private final Activity act;
  private final SharedPreferences prefs;
  private boolean busy, waitingForPermission;
  private String pendingUrl; private long pendingSize;

  Updater(Activity a) { act = a; prefs = a.getSharedPreferences("updater", Context.MODE_PRIVATE); }

  /** Called on launch and resume. manual = the player asked (shows "up to date" too). */
  void check(final boolean manual) {
    long now = System.currentTimeMillis();
    if (busy || (!manual && now - prefs.getLong("lastCheck", 0) < CHECK_EVERY)) return;
    prefs.edit().putLong("lastCheck", now).apply();
    busy = true;
    new Thread(() -> {
      try {
        JSONObject rel = new JSONObject(get(API));
        JSONArray assets = rel.getJSONArray("assets");
        JSONObject apk = null;
        for (int i = 0; i < assets.length(); i++) if (ASSET.equals(assets.getJSONObject(i).optString("name"))) apk = assets.getJSONObject(i);
        if (apk == null) { done(manual ? "No update found." : null); return; }
        long published = parse(apk.getString("updated_at"));
        long installed = act.getPackageManager().getPackageInfo(act.getPackageName(), 0).lastUpdateTime;
        final String url = apk.optString("browser_download_url", FALLBACK);
        final long size = apk.optLong("size", 0);
        if (published <= installed + MARGIN) { done(manual ? "Chess Roguelike is up to date." : null); return; }
        if (!manual && prefs.getLong("snooze_" + published, 0) > System.currentTimeMillis()) { done(null); return; }
        act.runOnUiThread(() -> { busy = false; offer(url, size, published); });
      } catch (Exception e) {
        done(manual ? "Couldn't check for updates. Are you online?" : null);
      }
    }).start();
  }

  private void done(final String toast) {
    act.runOnUiThread(() -> { busy = false; if (toast != null) Toast.makeText(act, toast, Toast.LENGTH_SHORT).show(); });
  }

  private void offer(final String url, final long size, final long published) {
    if (act.isFinishing()) return;
    String mb = size > 0 ? String.format(Locale.US, " (%.1f MB)", size / 1048576.0) : "";
    new AlertDialog.Builder(act)
        .setTitle("Update available")
        .setMessage("A new version of the Chess Roguelike app is ready" + mb + ". Update now? It only takes a few seconds.")
        .setPositiveButton("Update", (d, w) -> start(url, size))
        .setNegativeButton("Later", (d, w) -> prefs.edit().putLong("snooze_" + published, System.currentTimeMillis() + SNOOZE).apply())
        .show();
  }

  private void start(String url, long size) {
    // Android 8+: the player must allow this app to install updates, once
    if (Build.VERSION.SDK_INT >= 26 && !act.getPackageManager().canRequestPackageInstalls()) {
      pendingUrl = url; pendingSize = size; waitingForPermission = true;
      new AlertDialog.Builder(act)
          .setTitle("One-time permission")
          .setMessage("Android needs your OK for Chess Roguelike to install its own updates. On the next screen, switch on \"Allow from this source\", then come back.")
          .setPositiveButton("Continue", (d, w) -> {
            try { act.startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + act.getPackageName()))); }
            catch (Exception e) { waitingForPermission = false; browser(url); }
          })
          .setNegativeButton("Cancel", (d, w) -> waitingForPermission = false)
          .show();
      return;
    }
    download(url, size);
  }

  /** Called from onResume: carry on after the player came back from the permission screen. */
  void resume() {
    if (!waitingForPermission) return;
    waitingForPermission = false;
    if (Build.VERSION.SDK_INT >= 26 && act.getPackageManager().canRequestPackageInstalls()) download(pendingUrl, pendingSize);
    else Toast.makeText(act, "Update not installed: the permission is still off.", Toast.LENGTH_LONG).show();
  }

  private void download(final String url, final long size) {
    final LinearLayout box = new LinearLayout(act);
    box.setOrientation(LinearLayout.VERTICAL);
    int pad = (int) (20 * act.getResources().getDisplayMetrics().density);
    box.setPadding(pad, pad, pad, pad / 2);
    final TextView label = new TextView(act);
    label.setText("Downloading the update…");
    final ProgressBar bar = new ProgressBar(act, null, android.R.attr.progressBarStyleHorizontal);
    bar.setMax(100);
    box.addView(label); box.addView(bar);
    final AlertDialog dlg = new AlertDialog.Builder(act).setTitle("Updating Chess Roguelike").setView(box).setCancelable(false).show();
    busy = true;
    new Thread(() -> {
      PackageInstaller.Session session = null;
      try {
        PackageInstaller pi = act.getPackageManager().getPackageInstaller();
        PackageInstaller.SessionParams params = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        params.setAppPackageName(act.getPackageName());
        if (Build.VERSION.SDK_INT >= 31) params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED);
        int id = pi.createSession(params);
        session = pi.openSession(id);
        HttpURLConnection c = open(url);
        long total = c.getContentLengthLong() > 0 ? c.getContentLengthLong() : size;
        try (InputStream in = c.getInputStream(); OutputStream out = session.openWrite("base.apk", 0, total > 0 ? total : -1)) {
          byte[] buf = new byte[16384]; long got = 0; int n, last = -1;
          while ((n = in.read(buf)) > 0) {
            out.write(buf, 0, n); got += n;
            final int pct = total > 0 ? (int) (got * 100 / total) : 0;
            if (pct != last) { last = pct; act.runOnUiThread(() -> bar.setProgress(pct)); }
          }
          session.fsync(out);
        }
        Intent status = new Intent(act, MainActivity.class).setAction(ACTION_STATUS);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0);
        PendingIntent p = PendingIntent.getActivity(act, 7, status, flags);
        session.commit(p.getIntentSender());
        session.close();
        act.runOnUiThread(() -> { busy = false; try { dlg.dismiss(); } catch (Exception ignored) {} });
      } catch (Exception e) {
        if (session != null) try { session.abandon(); } catch (Exception ignored) {}
        act.runOnUiThread(() -> {
          busy = false; try { dlg.dismiss(); } catch (Exception ignored) {}
          Toast.makeText(act, "The update couldn't be installed here, so it opens in your browser instead.", Toast.LENGTH_LONG).show();
          browser(url);
        });
      }
    }).start();
  }

  /** Install-session callbacks arrive as an intent to MainActivity. Returns true if it was ours. */
  @SuppressWarnings("deprecation")
  boolean handle(Intent i) {
    if (i == null || !ACTION_STATUS.equals(i.getAction())) return false;
    int st = i.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
    if (st == PackageInstaller.STATUS_PENDING_USER_ACTION) {
      Intent confirm = i.getParcelableExtra(Intent.EXTRA_INTENT);
      if (confirm != null) try { act.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); } catch (Exception e) { browser(FALLBACK); }
    } else if (st == PackageInstaller.STATUS_SUCCESS) {
      Toast.makeText(act, "Chess Roguelike is up to date.", Toast.LENGTH_SHORT).show();
    } else if (st != PackageInstaller.STATUS_FAILURE_ABORTED) {
      String msg = i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
      Toast.makeText(act, "Update failed" + (msg != null ? ": " + msg : "") + ". Opening the download instead.", Toast.LENGTH_LONG).show();
      browser(FALLBACK);
    }
    return true;
  }

  private void browser(String url) {
    try { act.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url))); } catch (Exception ignored) {}
  }

  private static HttpURLConnection open(String url) throws Exception {
    HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
    c.setConnectTimeout(10000); c.setReadTimeout(20000);
    c.setRequestProperty("User-Agent", "Chess2Android");
    c.setRequestProperty("Accept", "application/vnd.github+json, application/octet-stream, */*");
    c.setInstanceFollowRedirects(true);
    int code = c.getResponseCode();
    // follow redirects across hosts (GitHub sends release downloads to its file servers)
    for (int hops = 0; (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) && hops < 5; hops++) {
      String loc = c.getHeaderField("Location"); c.disconnect();
      c = (HttpURLConnection) new URL(new URL(url), loc).openConnection();
      c.setConnectTimeout(10000); c.setReadTimeout(20000); c.setRequestProperty("User-Agent", "Chess2Android");
      code = c.getResponseCode();
    }
    if (code != 200) throw new Exception("HTTP " + code);
    return c;
  }

  private static String get(String url) throws Exception {
    HttpURLConnection c = open(url);
    try (InputStream in = c.getInputStream(); ByteArrayOutputStream b = new ByteArrayOutputStream()) {
      byte[] buf = new byte[8192]; int n;
      while ((n = in.read(buf)) > 0) b.write(buf, 0, n);
      return b.toString("UTF-8");
    }
  }

  private static long parse(String iso) throws Exception {
    SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US);
    f.setTimeZone(TimeZone.getTimeZone("UTC"));
    Date d = f.parse(iso);
    return d == null ? 0 : d.getTime();
  }
}
