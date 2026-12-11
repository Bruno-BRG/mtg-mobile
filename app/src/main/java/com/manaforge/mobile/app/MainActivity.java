package com.manaforge.mobile.app;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.graphics.Color;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.TextView;

import com.manaforge.mobile.MobileApp;

/**
 * The app's one screen: the ManaForge web UI in a full-screen web view, served by the phone's own server. A short
 * splash shows while the first start prepares Forge's rules. The screen stays in landscape (the table plays sideways)
 * and survives folding and unfolding without reloading the page.
 */
public final class MainActivity extends Activity {

    private WebView web;
    private TextView splash;
    private final Handler main = new Handler(Looper.getMainLooper());

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if (Build.VERSION.SDK_INT >= 28) {
            getWindow().getAttributes().layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        }
        if (Build.VERSION.SDK_INT >= 30) {
            getWindow().setDecorFitsSystemWindows(false);
        }

        var root = new FrameLayout(this);
        root.setBackgroundColor(Color.rgb(14, 14, 16));
        web = newWebView();
        root.addView(web, new FrameLayout.LayoutParams(-1, -1));
        splash = new TextView(this);
        splash.setTextColor(Color.rgb(236, 209, 156));
        splash.setTextSize(16);
        splash.setGravity(Gravity.CENTER);
        splash.setBackgroundColor(Color.rgb(14, 14, 16));
        root.addView(splash, new FrameLayout.LayoutParams(-1, -1));
        setContentView(root);
        hideSystemBars();

        if (state != null) {
            web.restoreState(state);
        }
        waitForApp();
    }

    private void waitForApp() {
        var application = (ManaForgeApplication) getApplication();
        splash.setText("ManaForge\n\n" + application.stage());
        if (!application.app().isDone()) {
            main.postDelayed(this::waitForApp, 150);
            return;
        }
        try {
            MobileApp app = application.app().join();
            String path = requestedPath(getIntent());
            if (web.getUrl() == null || path != null) {
                web.loadUrl(app.url() + (path == null ? "" : path.substring(1)));
            }
            splash.animate().alpha(0).setDuration(250).withEndAction(() -> splash.setVisibility(View.GONE));
        } catch (RuntimeException failure) {
            splash.setText("ManaForge could not start.\n\n" + failure.getCause());
        }
    }

    /** A page of the app to open, as the extra "path" (/tables/ABC123). Only paths on the app's own server. */
    private static String requestedPath(Intent intent) {
        String path = intent == null ? null : intent.getStringExtra("path");
        return path != null && path.startsWith("/") && !path.startsWith("//") ? path : null;
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (requestedPath(intent) != null && ((ManaForgeApplication) getApplication()).app().isDone()) {
            waitForApp();
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private WebView newWebView() {
        var view = new WebView(this);
        WebSettings settings = view.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setMediaPlaybackRequiresUserGesture(false);
        settings.setTextZoom(100);
        settings.setSupportZoom(false);
        view.setBackgroundColor(Color.rgb(14, 14, 16));
        view.setOverScrollMode(View.OVER_SCROLL_NEVER);
        view.setWebChromeClient(new WebChromeClient());
        view.setWebViewClient(new WebViewClient());
        WebView.setWebContentsDebuggingEnabled(true);
        return view;
    }

    @SuppressWarnings("deprecation")
    private void hideSystemBars() {
        if (Build.VERSION.SDK_INT >= 30) {
            WindowInsetsController controller = getWindow().getInsetsController();
            if (controller != null) {
                controller.hide(WindowInsets.Type.systemBars());
                controller.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            }
        } else {
            getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                    | View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                    | View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                    | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
        }
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) {
            hideSystemBars();
        }
    }

    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() {
        if (web.canGoBack()) {
            web.goBack();
        } else {
            super.onBackPressed();
        }
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        web.saveState(out);
    }

    @Override
    protected void onDestroy() {
        web.destroy();
        super.onDestroy();
    }
}
