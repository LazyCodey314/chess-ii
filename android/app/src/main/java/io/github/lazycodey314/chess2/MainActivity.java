package io.github.lazycodey314.chess2;

import android.app.Activity;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.MediaStore;
import android.util.Base64;
import android.widget.Toast;
import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.view.Window;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

/** Chess Roguelike for Android: the live game in a full-screen WebView. Game updates arrive with the website; app updates are offered in-app by Updater. */
public class MainActivity extends Activity {
  static final String HOST = "lazycodey314.github.io";
  static final String HOME = "https://" + HOST + "/chess-ii/play/";
  static final int BG = 0xFF141A16;                     // matches the game's dark UI (#141a16)
  /** Shown when the game can't load at all (no connection and nothing cached yet). Retry asks the app to reload the live game. */
  static final String OFFLINE = "<!DOCTYPE html><html><head><meta name='viewport' content='width=device-width,initial-scale=1'>"
      + "<style>html,body{margin:0;height:100%;background:#141a16;color:#f3eee2;font-family:sans-serif}"
      + "body{display:flex;align-items:center;justify-content:center;text-align:center;padding:24px;box-sizing:border-box}"
      + ".k{font-size:64px;line-height:1;margin-bottom:12px;opacity:.9}h1{font-size:24px;margin:0 0 8px}"
      + "p{color:#bdb8aa;margin:0 0 26px;font-size:16px;line-height:1.5}"
      + "button{font:800 18px sans-serif;color:#1b1406;background:#e0ab47;border:0;border-radius:14px;padding:15px 40px;box-shadow:0 5px 0 #9a6f22}"
      + "button:active{transform:translateY(3px);box-shadow:0 2px 0 #9a6f22}</style></head><body><div>"
      + "<div class='k'>&#9822;</div><h1>No connection</h1>"
      + "<p>Chess Roguelike needs the internet the first time.<br>After that it keeps working offline.</p>"
      + "<button id='r' onclick=\"this.textContent='Loading\u2026';try{Chess2App.retry()}catch(e){location.href='" + HOME + "'}\">Retry</button>"
      + "</div></body></html>";
  private WebView web;
  private ByteArrayOutputStream clip;   // a win clip on its way from the page
  private String clipName, clipMime;
  private Updater updater;
  private String failedUrl;          // the page that couldn't load; Retry goes back to it
  private boolean offline;           // the offline screen is showing
  private boolean forgetHistory;     // after Retry, drop the offline screen from Back history once the game loads

  /**
   * window.Chess2App: lets the game page talk to the app.
   * JS calls arrive on a background thread, so anything that touches views or windows hops to the UI thread.
   */
  public class Bridge {
    /** Look for an app update now (Settings button). */
    @JavascriptInterface public void checkForUpdate() { runOnUiThread(() -> updater.check(true)); }

    /** The app's version name, e.g. "5.4". */
    @JavascriptInterface public String version() {
      try { return getPackageManager().getPackageInfo(getPackageName(), 0).versionName; } catch (Exception e) { return ""; }
    }

    /** A short buzz for hits, captures and wins. ms is clamped to 1..1000. */
    @JavascriptInterface public void vibrate(int ms) { buzz(ms); }

    /** Keep the screen on (true) or let it sleep normally (false). */
    @JavascriptInterface public void keepAwake(final boolean on) {
      runOnUiThread(() -> {
        if (on) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
      });
    }

    /** Opens Android's share sheet with this text (navigator.share is unreliable in a WebView). */
    @JavascriptInterface public void share(final String text) {
      runOnUiThread(() -> shareText(text));
    }

    /** Win clips: the page sends the video in base64 pieces, then clipEnd saves it to Movies/Chess Roguelike and opens the share sheet. Android 10+. */
    @JavascriptInterface public void clipBegin(String name, String mime) { synchronized (MainActivity.this) { clip = new ByteArrayOutputStream(); clipName = name; clipMime = mime; } }
    @JavascriptInterface public void clipChunk(String b64) {
      synchronized (MainActivity.this) { if (clip == null) return; byte[] d = Base64.decode(b64, Base64.DEFAULT); clip.write(d, 0, d.length); }
    }
    @JavascriptInterface public boolean clipEnd() {
      final byte[] data; final String name, mime;
      synchronized (MainActivity.this) { if (clip == null) return false; data = clip.toByteArray(); name = clipName; mime = clipMime; clip = null; }
      if (Build.VERSION.SDK_INT < 29) return false;
      Uri uri = saveMedia(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, Environment.DIRECTORY_MOVIES, name, mime, data);
      if (uri == null) uri = saveMedia(MediaStore.Downloads.EXTERNAL_CONTENT_URI, Environment.DIRECTORY_DOWNLOADS, name, mime, data);
      if (uri == null) return false;
      final Uri saved = uri;
      runOnUiThread(() -> {
        Toast.makeText(MainActivity.this, "Saved to your phone", Toast.LENGTH_SHORT).show();
        try {
          Intent s = new Intent(Intent.ACTION_SEND); s.setType(mime); s.putExtra(Intent.EXTRA_STREAM, saved); s.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
          startActivity(Intent.createChooser(s, "Share your win"));
        } catch (Exception e) { /* nothing to share with: the clip is still saved */ }
      });
      return true;
    }

    /** Used by the offline screen's Retry button. */
    @JavascriptInterface public void retry() { runOnUiThread(() -> reload()); }
  }

  @Override protected void onCreate(Bundle state) {
    super.onCreate(state);
    Window w = getWindow();
    w.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);   // on by default; the game can turn it off with keepAwake(false)
    w.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
    w.clearFlags(WindowManager.LayoutParams.FLAG_TRANSLUCENT_STATUS | WindowManager.LayoutParams.FLAG_TRANSLUCENT_NAVIGATION);
    w.setStatusBarColor(BG);                                     // dark bars with light icons, like the game
    w.setNavigationBarColor(BG);
    w.getDecorView().setBackgroundColor(BG);
    web = new WebView(this);
    web.setBackgroundColor(BG);
    setContentView(web);
    WebSettings s = web.getSettings();
    s.setJavaScriptEnabled(true);
    s.setDomStorageEnabled(true);
    s.setDatabaseEnabled(true);
    s.setMediaPlaybackRequiresUserGesture(false);
    s.setUserAgentString(s.getUserAgentString() + " Chess2Android/1");
    web.setWebChromeClient(new WebChromeClient());
    web.setWebViewClient(new WebViewClient() {
      @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
        Uri u = r.getUrl();
        if (HOST.equals(u.getHost())) return false;          // the game stays in the app
        try { startActivity(new Intent(Intent.ACTION_VIEW, u)); } catch (Exception e) { /* no browser */ }
        return true;                                          // feedback form, GitHub, etc. open in the browser
      }
      @Override public void onPageFinished(WebView v, String url) {
        if (forgetHistory && !offline) { forgetHistory = false; v.clearHistory(); }
      }
      @Override public void onReceivedError(WebView v, WebResourceRequest r, WebResourceError e) {
        if (!r.isForMainFrame()) return;                      // a missing image or sound is not an outage
        String u = r.getUrl() == null ? null : r.getUrl().toString();
        failedUrl = u != null && u.startsWith("https://" + HOST + "/") ? u : HOME;
        offline = true;
        v.stopLoading();
        v.loadDataWithBaseURL(HOME, OFFLINE, "text/html", "utf-8", null);
      }
    });
    updater = new Updater(this);
    web.addJavascriptInterface(new Bridge(), "Chess2App");
    if (state != null) web.restoreState(state);
    else web.loadUrl(startUrl(getIntent()));
    updater.handle(getIntent());
    web.postDelayed(() -> updater.check(false), 4000);   // look for a newer app a few seconds after launch
  }

  private static String startUrl(Intent i) {
    Uri d = i == null ? null : i.getData();
    return d != null && HOST.equals(d.getHost()) ? d.toString() : HOME;
  }

  /** Leave the offline screen and try the live game again. */
  private void reload() {
    String u = failedUrl != null ? failedUrl : HOME;
    offline = false;
    forgetHistory = true;                                 // don't let Back return to the offline screen
    web.loadUrl(u);
  }

  @SuppressWarnings("deprecation")
  private void buzz(int ms) {
    int len = Math.max(1, Math.min(ms, 1000));
    try {
      Vibrator v = (Vibrator) getSystemService(Context.VIBRATOR_SERVICE);
      if (v == null || !v.hasVibrator()) return;
      if (Build.VERSION.SDK_INT >= 26) v.vibrate(VibrationEffect.createOneShot(len, VibrationEffect.DEFAULT_AMPLITUDE));
      else v.vibrate(len);
    } catch (Exception e) { /* no vibrator or not allowed: stay silent */ }
  }

  /** Writes a file into a shared media folder (Android 10+, no permission needed). Returns its uri, or null. */
  @android.annotation.TargetApi(29)
  private Uri saveMedia(Uri collection, String dir, String name, String mime, byte[] data) {
    try {
      ContentValues v = new ContentValues();
      v.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
      v.put(MediaStore.MediaColumns.MIME_TYPE, mime);
      v.put(MediaStore.MediaColumns.RELATIVE_PATH, dir + "/Chess Roguelike");
      Uri uri = getContentResolver().insert(collection, v);
      if (uri == null) return null;
      try (OutputStream o = getContentResolver().openOutputStream(uri)) { if (o == null) return null; o.write(data); }
      return uri;
    } catch (Exception e) { return null; }
  }

  private void shareText(String text) {
    if (text == null || text.trim().isEmpty()) return;
    Intent send = new Intent(Intent.ACTION_SEND);
    send.setType("text/plain");
    send.putExtra(Intent.EXTRA_TEXT, text);
    send.putExtra(Intent.EXTRA_SUBJECT, "Chess Roguelike");
    try { startActivity(Intent.createChooser(send, "Share Chess Roguelike")); } catch (Exception e) { /* nothing can share */ }
  }

  @Override protected void onNewIntent(Intent i) {
    super.onNewIntent(i);
    if (updater.handle(i)) return;                       // install-session status
    if (i.getData() != null) { offline = false; web.loadUrl(startUrl(i)); }
  }

  @Override protected void onSaveInstanceState(Bundle out) { super.onSaveInstanceState(out); web.saveState(out); }
  @Override protected void onPause() { web.onPause(); super.onPause(); }
  @Override protected void onResume() { super.onResume(); web.onResume(); if (updater != null) { updater.resume(); updater.check(false); } }

  @SuppressWarnings("deprecation")
  @Override public void onBackPressed() {
    if (offline) super.onBackPressed();  // the offline screen has nowhere to go back to
    else if (web.canGoBack()) web.goBack();   // the game uses history to close panels and return to the menu
    else super.onBackPressed();
  }
}
