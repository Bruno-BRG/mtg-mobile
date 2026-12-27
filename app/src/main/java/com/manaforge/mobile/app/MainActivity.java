package com.manaforge.mobile.app;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.graphics.Color;
import android.content.Intent;
import android.net.Uri;
import android.webkit.WebResourceRequest;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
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
import android.webkit.RenderProcessGoneDetail;
import android.widget.FrameLayout;
import android.widget.TextView;

import com.manaforge.mobile.MobileApp;

/**
 * The app's one screen: the ManaForge web UI in a full-screen web view, served by the phone's own server. A short
 * splash shows while the first start prepares Forge's rules. The screen stays in landscape (the table plays sideways)
 * and survives folding and unfolding without reloading the page.
 */
public final class MainActivity extends Activity {

    /** The secret kept while Google sign-in runs in the browser. */
    private static final String VERIFIER = "verifier";

    private WebView web;
    private FrameLayout root;
    private TextView splash;
    /** The page to reload after the renderer dies and the web view is replaced. */
    private String currentUrl;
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
        this.root = root;
        root.setBackgroundColor(Color.rgb(14, 14, 16));
        // Remote debugging of the page is for development builds only; a release build must not leave the door open.
        if ((getApplicationInfo().flags & ApplicationInfo.FLAG_DEBUGGABLE) != 0) {
            WebView.setWebContentsDebuggingEnabled(true);
        }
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
            // Each request is taken once: a sign-in code must not be sent again when the activity comes back.
            setIntent(new Intent());
            if (web.getUrl() == null || (path != null && !isOpen(app, path))) {
                currentUrl = app.url() + (path == null ? "" : path.substring(1));
                web.loadUrl(currentUrl);
            }
            splash.animate().alpha(0).setDuration(250).withEndAction(() -> splash.setVisibility(View.GONE));
        } catch (RuntimeException failure) {
            splash.setText("ManaForge could not start.\n\n" + failure.getCause());
        }
    }

    /** A turn alert opens the page of its match, which is usually still there and must not load again. */
    private boolean isOpen(MobileApp app, String path) {
        return (app.url() + path.substring(1)).equals(web.getUrl());
    }

    /**
     * A page of the app to open: the extra "path" (/tables/ABC123), only paths on the app's own server; or, for the
     * manaforge://auth link the browser opens after Google sign-in, the server's finish step with the code and the
     * secret kept when sign-in began.
     */
    private String requestedPath(Intent intent) {
        if (intent == null) {
            return null;
        }
        Uri data = intent.getData();
        if (data != null && "manaforge".equals(data.getScheme()) && "auth".equals(data.getHost())) {
            String code = data.getQueryParameter("code");
            String verifier = signIns().getString(VERIFIER, null);
            signIns().edit().remove(VERIFIER).apply();
            if (code == null || verifier == null) {
                return "/login?error=google_failed";
            }
            return "/api/auth/mobile/finish?code=" + Uri.encode(code) + "&verifier=" + Uri.encode(verifier);
        }
        String path = intent.getStringExtra("path");
        return path != null && path.startsWith("/") && !path.startsWith("//") ? path : null;
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        boolean request = intent.getData() != null || intent.getStringExtra("path") != null;
        if (request && ((ManaForgeApplication) getApplication()).app().isDone()) {
            waitForApp();
        }
    }

    /**
     * Google refuses sign-in inside a web view, so the app's "Continue with Google" opens the phone's browser on the
     * server, with the SHA-256 of a secret kept here. The browser comes back with a one-time code that only that
     * secret unlocks (see requestedPath).
     */
    private void startGoogleSignIn() {
        var application = (ManaForgeApplication) getApplication();
        if (!application.app().isDone()) {
            return;
        }
        byte[] secret = new byte[32];
        new SecureRandom().nextBytes(secret);
        String verifier = Base64.getUrlEncoder().withoutPadding().encodeToString(secret);
        signIns().edit().putString(VERIFIER, verifier).apply();
        String server = application.app().join().serverUrl().replaceAll("/+$", "");
        Uri start = Uri.parse(server + "/api/auth/mobile/google?challenge=" + Uri.encode(challengeOf(verifier))
                + "&app=" + getPackageName());
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, start).addCategory(Intent.CATEGORY_BROWSABLE));
        } catch (ActivityNotFoundException e) {
            web.loadUrl(application.app().join().url() + "login?error=google_failed");
        }
    }

    private SharedPreferences signIns() {
        return getSharedPreferences("sign-in", MODE_PRIVATE);
    }

    /** PKCE's S256: the secret's SHA-256 in URL-safe base64 without padding. */
    private static String challengeOf(String verifier) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.US_ASCII));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(hash);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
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
        view.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest request) {
                Uri url = request.getUrl();
                String path = url.getPath();
                if ("127.0.0.1".equals(url.getHost()) && path != null
                        && path.startsWith("/oauth2/authorization/google")) {
                    startGoogleSignIn();
                    return true;
                }
                return false;
            }

            @Override
            public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
                // The renderer died (usually out of memory). A destroyed web view never draws again, so put a new one
                // in its place and reload the page instead of leaving a black screen.
                replaceWebView(view);
                return true;
            }
        });
        return view;
    }

    /** Swaps a dead web view for a live one, under the splash, and loads the page again. */
    private void replaceWebView(WebView dead) {
        main.post(() -> {
            if (dead != web) {
                return;
            }
            root.removeView(dead);
            dead.destroy();
            web = newWebView();
            root.addView(web, 0, new FrameLayout.LayoutParams(-1, -1));
            if (currentUrl != null) {
                web.loadUrl(currentUrl);
            }
        });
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
    protected void onStart() {
        super.onStart();
        turnAlerts().onScreen(this);
    }

    @Override
    protected void onStop() {
        super.onStop();
        if (!isFinishing()) {
            turnAlerts().offScreen();
        }
    }

    @Override
    public void onRequestPermissionsResult(int request, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(request, permissions, results);
        if (request == TurnAlerts.PERMISSION_REQUEST) {
            turnAlerts().answered();
        }
    }

    private TurnAlerts turnAlerts() {
        return ((ManaForgeApplication) getApplication()).turnAlerts();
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
        // The page goes with the screen, and with it whoever would say that the match waits.
        turnAlerts().stopWatching();
        web.destroy();
        super.onDestroy();
    }
}
