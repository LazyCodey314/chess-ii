package io.github.lazycodey314.chess2;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

/** Chess II for Android: the live game in a full-screen WebView. Game updates arrive with the website; app updates are offered in-app by Updater. */
public class MainActivity extends Activity {
  static final String HOST = "lazycodey314.github.io";
  static final String HOME = "https://" + HOST + "/chess-ii/play/";
  static final String OFFLINE = "<html><body style='background:#141a16;color:#eee;font-family:sans-serif;display:flex;align-items:center;justify-content:center;height:90vh;text-align:center'>"
      + "<div><h2>Chess II needs the internet the first time</h2><p>Connect once and the game keeps working offline.</p>"
      + "<p><a style='color:#e3b341;font-size:20px' href='" + HOME + "'>Try again</a></p></div></body></html>";
  private WebView web;
  private Updater updater;

  /** Lets the game page ask the app to look for an app update (Settings button). */
  public class Bridge {
    @JavascriptInterface public void checkForUpdate() { runOnUiThread(() -> updater.check(true)); }
    @JavascriptInterface public String version() {
      try { return getPackageManager().getPackageInfo(getPackageName(), 0).versionName; } catch (Exception e) { return ""; }
    }
  }

  @Override protected void onCreate(Bundle state) {
    super.onCreate(state);
    getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    web = new WebView(this);
    web.setBackgroundColor(Color.parseColor("#141a16"));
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
      @Override public void onReceivedError(WebView v, WebResourceRequest r, WebResourceError e) {
        if (r.isForMainFrame()) v.loadDataWithBaseURL(HOME, OFFLINE, "text/html", "utf-8", null);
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

  @Override protected void onNewIntent(Intent i) {
    super.onNewIntent(i);
    if (updater.handle(i)) return;                       // install-session status
    if (i.getData() != null) web.loadUrl(startUrl(i));
  }

  @Override protected void onSaveInstanceState(Bundle out) { super.onSaveInstanceState(out); web.saveState(out); }
  @Override protected void onPause() { web.onPause(); super.onPause(); }
  @Override protected void onResume() { super.onResume(); web.onResume(); if (updater != null) { updater.resume(); updater.check(false); } }

  @SuppressWarnings("deprecation")
  @Override public void onBackPressed() {
    if (web.canGoBack()) web.goBack();   // the game uses history to close panels and return to the menu
    else super.onBackPressed();
  }
}
