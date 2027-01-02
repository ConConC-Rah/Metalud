package com.conconc.metalud;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.app.PendingIntent;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.*;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.*;
import android.webkit.CookieManager;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebChromeClient;
import android.webkit.ValueCallback;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.*;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends Activity {
    // The store reads this file. Edit it on GitHub and the store updates.
    static final String CATALOG_URL =
        "https://raw.githubusercontent.com/ConConC-Rah/Metalud/main/catalog.json";

    static final String OLD_STORE = "com.conconc.queststore";
    static final String ACCOUNT_ORIGIN = "https://metalud.com";
    static final String ACCOUNT_URL = ACCOUNT_ORIGIN + "/account";

    static final int BG = Color.rgb(28, 28, 30);
    static final int CARD = Color.rgb(44, 45, 49);
    static final int NAVY = Color.rgb(38, 56, 140);
    static final int TEXT = Color.WHITE;
    static final int TEXT2 = Color.rgb(176, 179, 186);
    static final int DARK = Color.rgb(28, 30, 33);
    static final int GREEN = Color.rgb(49, 204, 70);
    static final int GLASS = Color.argb(215, 74, 76, 88);
    static final long HERO_MS = 7000;

    final ExecutorService accountNet = Executors.newSingleThreadExecutor();
    final ExecutorService net = Executors.newFixedThreadPool(4);
    final Handler ui = new Handler(Looper.getMainLooper());
    final Map<String, Bitmap> imageCache = new HashMap<>();
    final Map<String, String> progress = new HashMap<>(); // package -> "42%" while downloading
    final Map<String, String> downloadErrors = new HashMap<>(); // last actionable error; stays visible until retry
    final List<Runnable> liveLabels = new ArrayList<>();  // refresh button text without redrawing the page

    List<JSONObject> apps = new ArrayList<>();
    List<JSONObject> privateApps = new ArrayList<>();
    List<JSONObject> accessibleApps() { Map<String,JSONObject> list=new LinkedHashMap<>();for(JSONObject a:apps)list.put(a.optString("package"),a);for(JSONObject a:privateApps)list.put(a.optString("package"),a);return new ArrayList<>(list.values()); }
    boolean loaded = false, failed = false;
    boolean selfUpdateStarted = false;
    boolean permissionGate = false, storeBuilt = false, accountBusy = false, queueDialogOpen = false, oldRemovalOffered = false, accountOverlayOpen = false;
    JSONObject signedIn = null;
    ImageView accountAvatar;
    final Set<String> promptedInstalls = new HashSet<>();
    int accountGeneration = 0;
    ValueCallback<Uri[]> filePicker;
    final Set<Uri> chosenDocuments = java.util.Collections.synchronizedSet(new HashSet<>());
    WebView portalView, trailerView;
    String trailerKey = "";
    FrameLayout videoFullscreen;
    WebChromeClient.CustomViewCallback videoFullscreenCallback;
    final Set<String> clearedPending = new HashSet<>();


    String page = "home";       // home | game | app | library
    String genre = null;        // set after "See all" on a genre row
    String query = "";
    JSONObject detail = null;   // app being viewed, or null

    FrameLayout root;
    LinearLayout content, tabs;
    ScrollView scroll;
    EditText search;
    int heroIndex = 0;
    Runnable heroTick;
    Runnable newYearTick;
    Dialog newYearDialog;
    boolean foreground = false, oldStoreDialogOpen = false;
    // The same one-off UTC times as the Metalud website. No recurring timer.
    static final long NEW_YEAR_EVENT_MS = 1798830000000L; // 1 Jan 2027, 19:00 UTC
    static final long NEW_YEAR_END_MS = 1798848000000L; // midnight UTC
    static final String ROTBOUND = "com.rotbound.game";
    static final String NEW_YEAR_SEEN = "metalud_newyear_2027_dismissed";

    // ---------- lifecycle ----------

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BG);
        root = new FrameLayout(this);
        root.setBackgroundColor(BG);
        setContentView(root);
        // Older builds could leave empty, uncommitted sessions after an auth/network failure.
        net.execute(this::clearStaleInstallSessions);
        if (!getPackageManager().canRequestPackageInstalls()) showPermissionGate();
        else { build(); storeBuilt = true; }
    }

    // Metalud replaced an app with a different package name, so Android keeps both. Offer once to remove it.
    void offerOldStoreRemoval() {
        SharedPreferences prefs = getPreferences(MODE_PRIVATE);
        if (oldRemovalOffered || installedVersion(OLD_STORE) < 0 || prefs.getBoolean("old_store_asked", false)) return;
        oldRemovalOffered = true; oldStoreDialogOpen = true;
        new AlertDialog.Builder(this)
            .setTitle("Remove the old store?")
            .setMessage("You're on the new Metalud now. The old Quest Store app isn't needed any more.")
            .setPositiveButton("Remove", (d, w) -> startActivity(new Intent(Intent.ACTION_DELETE, Uri.parse("package:" + OLD_STORE))))
            .setNegativeButton("Keep it", null)
            .setOnDismissListener(d -> { prefs.edit().putBoolean("old_store_asked", true).apply(); oldStoreDialogOpen = false; showNewYearWelcome(); })
            .show();
    }

    @Override protected void onResume() {
        super.onResume(); foreground = true;
        if (!getPackageManager().canRequestPackageInstalls()) { showPermissionGate(); return; }
        if (!storeBuilt || permissionGate) { permissionGate = false; build(); storeBuilt = true; }
        render(true); load(); syncAccount();
        offerOldStoreRemoval();
        showNewYearWelcome();
    }

    // Until the user grants Android's own install permission, show only this screen.
    void showPermissionGate() {
        stopHero(); stopNewYearTick(); permissionGate = true; storeBuilt = false;
        clearTrailer();
        root.removeAllViews();
        LinearLayout gate = column();
        gate.setGravity(Gravity.CENTER);
        gate.setPadding(dp(32), dp(32), dp(32), dp(32));
        TextView title = text("Allow sideloading", 29, TEXT, true);
        title.setGravity(Gravity.CENTER); gate.addView(title);
        TextView body = text("Metalud needs permission to install games and its own updates. Allow installs from Metalud in Quest settings, then return here.", 16, TEXT2, false);
        body.setGravity(Gravity.CENTER); body.setPadding(0, dp(14), 0, dp(24)); gate.addView(body);
        TextView grant = pill("Allow sideloading"); tap(grant, this::askInstallPermission);
        gate.addView(grant, new LinearLayout.LayoutParams(-2, -2));
        root.addView(gate, new FrameLayout.LayoutParams(-1, -1));
    }

    @Override protected void onPause() {
        super.onPause(); foreground = false; stopHero(); stopNewYearTick();
        if (trailerView != null) trailerView.onPause();
    }

    @Override protected void onDestroy() {
        foreground = false;
        if (newYearDialog != null) { newYearDialog.dismiss(); newYearDialog = null; }
        ui.removeCallbacksAndMessages(null);
        clearTrailer();
        if (filePicker != null) { filePicker.onReceiveValue(null); filePicker = null; }
        accountNet.shutdownNow();
        super.onDestroy();
    }

    // The window was resized: lay everything out again for the new width.
    @Override public void onConfigurationChanged(Configuration c) { super.onConfigurationChanged(c); if (!getPackageManager().canRequestPackageInstalls()) showPermissionGate(); else { permissionGate = false; build(); storeBuilt = true; } }

    @Override public void onBackPressed() {
        if (videoFullscreen != null) { hideVideoFullscreen(); return; }
        if (permissionGate) { super.onBackPressed(); return; }
        if (detail != null) { detail = null; render(false); }
        else if (!query.isEmpty()) search.setText("");
        else if (genre != null) { genre = null; render(false); }
        else if (!page.equals("home")) go("home");
        else super.onBackPressed();
    }

    void load() {
        net.execute(() -> {
            try {
                JSONObject cat;
                try { cat = new JSONObject(readUrl(ACCOUNT_ORIGIN + "/api/secure-catalog")); }
                catch (Exception offline) { cat = new JSONObject(readUrl(CATALOG_URL + "?t=" + System.currentTimeMillis())); }

                List<JSONObject> list = new ArrayList<>();
                JSONArray a = cat.optJSONArray("apps");
                JSONObject self = null; // Metalud's own entry: not shown, only used to update itself
                for (int i = 0; a != null && i < a.length(); i++) {
                    JSONObject o = a.optJSONObject(i);
                    if (o == null) continue;
                    if (getPackageName().equals(o.optString("package"))) self = o; else list.add(o);
                }
                // The GitHub release catalog is authoritative for Metalud's own APK.
                try {
                    JSONArray live = new JSONObject(readUrl(CATALOG_URL + "?t=" + System.currentTimeMillis())).optJSONArray("apps");
                    if (live != null) for (int i = 0; i < live.length(); i++) {
                        JSONObject entry = live.optJSONObject(i);
                        if (entry != null && getPackageName().equals(entry.optString("package")) && (self == null || entry.optInt("version_code") > self.optInt("version_code"))) { self = entry; break; }
                    }
                } catch (Exception ignored) {}
                final JSONObject store = self;
                ui.post(() -> {
                    apps = list; loaded = true; failed = false;
                    if (detail != null && !"private".equals(detail.optString("visibility")) && !"beta".equals(detail.optString("channel"))) {
                        for (JSONObject item : apps) if (item.optString("package").equals(detail.optString("package"))) { detail = item; break; }
                    }
                    if (!permissionGate) { render(true); if (store != null) maybeSelfUpdate(store); showPendingInstall(); }
                });
            } catch (Exception e) {
                ui.post(() -> {
                    failed = true;
                    if (loaded) toast("Can't reach the store. Check your Wi-Fi.");
                    if (!permissionGate) render(true);
                });
            }
        });
    }

    // The store updates itself: if the catalog says a newer store exists, install it.
    void maybeSelfUpdate(JSONObject store) {
        if (selfUpdateStarted) return;
        int latest = store.optInt("version_code", 0);
        int mine = installedVersion(getPackageName());
        String url = store.optString("apk_url");
        if (latest > mine && !url.isEmpty() && getPackageManager().canRequestPackageInstalls()) {
            selfUpdateStarted = true;
            toast("Updating Metalud...");
            download(getPackageName(), url);
        }
    }

    // ---------- frame: scrolling page with the navigation floating on top ----------

    void build() {
        root.removeAllViews();
        scroll = new ScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);
        content = column();
        scroll.addView(content, new FrameLayout.LayoutParams(-1, -2));
        root.addView(scroll, new FrameLayout.LayoutParams(-1, -1));

        LinearLayout header = narrow() ? column() : row();
        header.setPadding(dp(gutter()), dp(16), dp(gutter()), 0);
        // Take initial focus so the search box doesn't open the keyboard by itself
        header.setFocusableInTouchMode(true);

        tabs = row();
        tabs.setBackground(round(GLASS, 24));
        tabs.setPadding(dp(4), dp(4), dp(4), dp(4));
        header.addView(tabs, new LinearLayout.LayoutParams(-2, dp(48)));
        if (!narrow()) header.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1));

        LinearLayout right = row();
        search = new EditText(this);
        search.setHint("Search");
        search.setHintTextColor(Color.rgb(225, 226, 230));
        search.setTextColor(TEXT);
        search.setTextSize(15);
        search.setSingleLine(true);
        search.setInputType(InputType.TYPE_CLASS_TEXT);
        search.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        search.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        search.setBackground(round(GLASS, 24));
        search.setPadding(dp(16), 0, dp(16), 0);
        search.setCompoundDrawablePadding(dp(10));
        Drawable glass = new Glyph(false);
        glass.setBounds(0, 0, dp(18), dp(18));
        search.setCompoundDrawablesRelative(glass, null, null, null);
        search.setText(query);
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void afterTextChanged(Editable e) {
                query = e.toString().trim();
                detail = null;
                render(false);
            }
        });
        right.addView(search, narrow() ? new LinearLayout.LayoutParams(0, dp(48), 1)
                                       : new LinearLayout.LayoutParams(dp(170), dp(48)));
        ImageView avatar = new ImageView(this);
        avatar.setBackground(new Glyph(true));
        avatar.setScaleType(ImageView.ScaleType.CENTER_CROP);
        clip(avatar, 23);
        avatar.setContentDescription("Metalud profile menu");
        accountAvatar = avatar;
        tap(avatar, () -> showProfileMenu(avatar));
        refreshAvatar();
        LinearLayout.LayoutParams al = new LinearLayout.LayoutParams(dp(46), dp(46));
        al.leftMargin = dp(12);
        right.addView(avatar, al);
        LinearLayout.LayoutParams rl = new LinearLayout.LayoutParams(narrow() ? -1 : -2, -2);
        if (narrow()) rl.topMargin = dp(10);
        header.addView(right, rl);
        root.addView(header, new FrameLayout.LayoutParams(-1, -2, Gravity.TOP));
        render(false);
    }

    // The same first-party account portal used by the website. All form values
    // remain in the HTTPS page; the Quest system keyboard handles text input.
    boolean isAccountUrl(Uri url) {
        return url != null && "https".equalsIgnoreCase(url.getScheme())
            && "metalud.com".equalsIgnoreCase(url.getHost())
            && (url.getPort() == -1 || url.getPort() == 443);
    }

    void configureWebView(WebView web, boolean portal) {
        WebSettings settings = web.getSettings();
        // Only first-party Metalud pages run in the management view. They need JS
        // for APK/video uploads and icon cropping, but no native JavaScript bridge.
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(portal);
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(portal); // for user-selected document URIs
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        settings.setSupportMultipleWindows(false);
        settings.setJavaScriptCanOpenWindowsAutomatically(false);
        settings.setMediaPlaybackRequiresUserGesture(true);
        CookieManager.getInstance().setAcceptCookie(true);
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, false);
        web.setBackgroundColor(BG);
    }

    static String pickMime(String[] accepted) {
        if (accepted == null || accepted.length == 0) return "*/*";
        boolean image = false, video = false, other = false;
        for (String item : accepted) for (String raw : item.split(",")) {
            String value = raw.trim().toLowerCase(java.util.Locale.ROOT);
            if (value.startsWith("image/")) image = true;
            else if (value.startsWith("video/")) video = true;
            else if (!value.isEmpty()) other = true;
        }
        if (!other && image && !video) return "image/*";
        if (!other && video && !image) return "video/*";
        return "*/*";
    }

    boolean isTrailerFrame(Uri url) {
        return url != null && "https".equalsIgnoreCase(url.getScheme())
            && (url.getPort() == -1 || url.getPort() == 443)
            && ("www.youtube-nocookie.com".equalsIgnoreCase(url.getHost())
                || "www.youtube.com".equalsIgnoreCase(url.getHost())
                || "youtube.com".equalsIgnoreCase(url.getHost()));
    }

    String trailerIdentity(JSONObject a) {
        String video = a.optString("trailer_url");
        String youtube = a.optString("youtube_id");
        if (video.isEmpty() && youtube.isEmpty()) return "";
        return a.optString("package") + "|" + a.optString("channel") + "|" + video + "|" + youtube;
    }

    void hideVideoFullscreen() {
        if (videoFullscreen == null) return;
        root.removeView(videoFullscreen); videoFullscreen.removeAllViews(); videoFullscreen = null;
        WebChromeClient.CustomViewCallback callback = videoFullscreenCallback;
        videoFullscreenCallback = null;
        if (callback != null) callback.onCustomViewHidden();
    }

    void clearTrailer() {
        hideVideoFullscreen();
        if (trailerView != null) {
            if (trailerView.getParent() instanceof android.view.ViewGroup)
                ((android.view.ViewGroup) trailerView.getParent()).removeView(trailerView);
            trailerView.stopLoading(); trailerView.destroy(); trailerView = null;
        }
        trailerKey = "";
    }

    void addInlineTrailer(JSONObject a) {
        if (accountOverlayOpen) return;
        String key = trailerIdentity(a);
        if (key.isEmpty()) return;
        if (trailerView == null || !key.equals(trailerKey)) {
            clearTrailer();
            try {
                WebView movie = new WebView(this);
                configureWebView(movie, false);
                final String url = ACCOUNT_ORIGIN + "/trailer?app=" + Uri.encode(a.optString("package")) + "&embed=1";
                movie.setWebViewClient(new WebViewClient() {
                    @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                        Uri uri = request.getUrl();
                        if (!request.isForMainFrame()) return !isTrailerFrame(uri) && !isAccountUrl(uri);
                        return !isAccountUrl(uri) || !"/trailer".equals(uri.getPath());
                    }
                });
                movie.setWebChromeClient(new WebChromeClient() {
                    @Override public void onShowCustomView(View view, CustomViewCallback callback) {
                        if (videoFullscreen != null) { callback.onCustomViewHidden(); return; }
                        videoFullscreenCallback = callback;
                        videoFullscreen = new FrameLayout(MainActivity.this);
                        videoFullscreen.setBackgroundColor(Color.BLACK);
                        videoFullscreen.addView(view, new FrameLayout.LayoutParams(-1, -1));
                        root.addView(videoFullscreen, new FrameLayout.LayoutParams(-1, -1));
                    }
                    @Override public void onHideCustomView() { hideVideoFullscreen(); }
                });
                trailerView = movie; trailerKey = key;
                movie.loadUrl(url);
            } catch (Exception unavailable) {
                clearTrailer();
                TextView failed = text("Trailer player unavailable on this headset.", 15, TEXT2, false);
                failed.setPadding(dp(gutter()), dp(16), dp(gutter()), 0);
                content.addView(failed); return;
            }
        }
        if (trailerView.getParent() instanceof android.view.ViewGroup)
            ((android.view.ViewGroup) trailerView.getParent()).removeView(trailerView);
        LinearLayout block = column();
        block.setPadding(dp(gutter()), dp(22), dp(gutter()), 0);
        TextView title = text("Trailer", 19, TEXT, true);
        title.setPadding(0, 0, 0, dp(10)); block.addView(title);
        int available = Math.max(200, getResources().getConfiguration().screenWidthDp - gutter() * 2);
        int width = Math.min(720, available);
        block.addView(trailerView, new LinearLayout.LayoutParams(dp(width), dp(width * 9 / 16)));
        content.addView(block);
        trailerView.onResume();
    }

    void openAccount() { openAccount("/account"); }

    void openAccount(String path) {
        if (portalView != null || accountOverlayOpen) return;
        clearTrailer();
        try {
            final WebView account = new WebView(this);
            portalView = account;
            configureWebView(account, true);
            account.setFocusable(true);
            account.setFocusableInTouchMode(true);

            // Use a non-floating, full-window dialog so Quest can focus the
            // WebView and the Android input method can resize its content.
            final Dialog dialog = new Dialog(this, android.R.style.Theme_Material_NoActionBar);
            LinearLayout panel = column();
            panel.setBackgroundColor(BG);
            LinearLayout header = row();
            header.setPadding(dp(12), dp(6), dp(12), dp(6));
            TextView back = text("‹ Back", 15, TEXT, true);
            back.setGravity(Gravity.CENTER);
            back.setPadding(dp(12), dp(2), dp(12), dp(2));
            back.setBackground(round(CARD, 8));
            back.setFocusable(false);
            back.setFocusableInTouchMode(false);
            header.addView(back, new LinearLayout.LayoutParams(-2, dp(44)));
            tap(back, () -> { if (account.canGoBack()) account.goBack(); else dialog.dismiss(); });
            TextView title = text("Metalud", 19, TEXT, true);
            title.setGravity(Gravity.CENTER);
            header.addView(title, new LinearLayout.LayoutParams(0, dp(44), 1));
            TextView close = pill("Done");
            tap(close, dialog::dismiss);
            header.addView(close, new LinearLayout.LayoutParams(-2, dp(44)));
            panel.addView(header, new LinearLayout.LayoutParams(-1, -2));
            panel.addView(account, new LinearLayout.LayoutParams(-1, 0, 1));

            account.setWebViewClient(new WebViewClient() {
                @Override public android.webkit.WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                    Uri url = request.getUrl();
                    if ("content".equalsIgnoreCase(url.getScheme()) && !chosenDocuments.contains(url))
                        return new android.webkit.WebResourceResponse("text/plain", "UTF-8", new ByteArrayInputStream(new byte[0]));
                    return super.shouldInterceptRequest(view, request);
                }
                @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                    Uri url = request.getUrl();
                    if (!request.isForMainFrame()) return !isAccountUrl(url) && !isTrailerFrame(url);
                    if (isAccountUrl(url)) {
                        if ("/store/".equals(url.getPath())) {
                            String pkg = url.getQueryParameter("app");
                            if (pkg == null || pkg.isEmpty()) { dialog.dismiss(); return true; }
                            for (JSONObject item : accessibleApps()) if (pkg.equals(item.optString("package"))) {
                                dialog.dismiss(); open(item); return true;
                            }
                        }
                        return false;
                    }
                    // Third-party sites cannot inherit the Metalud account session.
                    if (request.hasGesture() && "https".equalsIgnoreCase(url.getScheme())) {
                        try { startActivity(new Intent(Intent.ACTION_VIEW, url)); } catch (Exception ignored) {}
                    }
                    return true;
                }

            });
            account.setWebChromeClient(new WebChromeClient() {
                @Override public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback, FileChooserParams params) {
                    if (!isAccountUrl(Uri.parse(view.getUrl() == null ? "" : view.getUrl()))) { callback.onReceiveValue(null); return true; }
                    if (filePicker != null) filePicker.onReceiveValue(null);
                    filePicker = callback;
                    // Quest's document picker provides a user-selected content URI.
                    // APK providers may label APKs as octet-stream, so show all files.
                    String type = pickMime(params.getAcceptTypes());
                    Intent choose = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                    choose.addCategory(Intent.CATEGORY_OPENABLE); choose.setType(type);
                    choose.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    try { startActivityForResult(choose, 5150); }
                    catch (Exception unavailable) {
                        Intent fallback = new Intent(Intent.ACTION_GET_CONTENT);
                        fallback.addCategory(Intent.CATEGORY_OPENABLE); fallback.setType(type);
                        fallback.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                        try { startActivityForResult(fallback, 5150); }
                        catch (Exception noPicker) { filePicker = null; callback.onReceiveValue(null); toast("No file picker is available on this headset."); }
                    }
                    return true;
                }
            });
            dialog.setContentView(panel);
            dialog.setOnDismissListener(d -> {
                if (filePicker != null) { filePicker.onReceiveValue(null); filePicker = null; }
                CookieManager.getInstance().flush();
                chosenDocuments.clear();
                account.stopLoading();
                panel.removeView(account);
                account.destroy();
                portalView = null; accountOverlayOpen = false; signedIn = null;
                clearTrailer(); promptedInstalls.clear(); clearedPending.clear(); refreshAvatar();
                if (!permissionGate && !isFinishing() && !isDestroyed()) { render(true); load(); syncAccount(); }
            });
            dialog.show();
            accountOverlayOpen = true;
            Window window = dialog.getWindow();
            if (window != null) {
                window.setLayout(WindowManager.LayoutParams.MATCH_PARENT,
                                 WindowManager.LayoutParams.MATCH_PARENT);
                window.clearFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                                | WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM
                                | WindowManager.LayoutParams.FLAG_FULLSCREEN);
                window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                                      | WindowManager.LayoutParams.SOFT_INPUT_STATE_UNSPECIFIED);
                window.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(BG));
            }
            account.requestFocus();
            account.loadUrl(ACCOUNT_ORIGIN + path);
        } catch (Exception unavailable) {
            portalView = null; accountOverlayOpen = false;
            if (path.equals("/account") || path.startsWith("/login") || path.startsWith("/register")) {
                try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(ACCOUNT_ORIGIN + path))); }
                catch (Exception noBrowser) { toast("Unable to open Metalud sign-in."); }
            } else toast("Unable to open Metalud management. Please restart the app.");
        }
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == 5150 && filePicker != null) {
            ValueCallback<Uri[]> callback = filePicker; filePicker = null;
            Uri selected = result == RESULT_OK && data != null ? data.getData() : null;
            // Never let a file chooser hand the page an arbitrary file:// URI or app-private provider.
            Uri chosenDocument = selected != null && "content".equalsIgnoreCase(selected.getScheme())
                && selected.getAuthority() != null && !selected.getAuthority().startsWith(getPackageName()) ? selected : null;
            if (chosenDocument != null) chosenDocuments.add(chosenDocument);
            callback.onReceiveValue(chosenDocument == null ? null : new Uri[]{chosenDocument});
        }
    }

    void showProfileMenu(View anchor) {
        PopupMenu menu = new PopupMenu(this, anchor);
        menu.getMenu().add("Profile");
        menu.getMenu().add("Settings");
        menu.getMenu().add("Redeem invite");
        if (signedIn == null) menu.getMenu().add("Sign in / Create account");
        else {
            menu.getMenu().add("Publish / Manage apps");
            if (signedIn.optBoolean("admin")) menu.getMenu().add("Manage ownership");
        }
        menu.setOnMenuItemClickListener(item -> {
            switch (item.getTitle().toString()) {
                case "Profile": go("profile"); break;
                case "Settings": openAccount("/settings"); break;
                case "Redeem invite": redeemInvite(); break;
                case "Publish / Manage apps": openPublish(null); break;
                case "Manage ownership": openAccount("/admin"); break;
                default: openAccount(); break;
            }
            return true;
        });
        menu.show();
    }

    void redeemInvite() {
        EditText field = new EditText(this);
        field.setSingleLine(true); field.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        field.setHint("Paste a Metalud private or beta invite link");
        new AlertDialog.Builder(this).setTitle("Redeem invite").setView(field)
            .setNegativeButton("Cancel", null).setPositiveButton("Open", (dialog, which) -> {
                try {
                    Uri uri = Uri.parse(field.getText().toString().trim());
                    String path = uri.getPath();
                    // Previously shared invite links remain redeemable on the new domain.
                    boolean legacyInvite = "https".equalsIgnoreCase(uri.getScheme())
                        && "metalud-accounts.connorcross212.workers.dev".equalsIgnoreCase(uri.getHost())
                        && (uri.getPort() == -1 || uri.getPort() == 443);
                    if ((!isAccountUrl(uri) && !legacyInvite) || path == null || !path.matches("/(?:invite|beta-invite)/[a-f0-9]{64}")) {
                        toast("Paste a valid Metalud invite link."); return;
                    }
                    openAccount(path);
                } catch (Exception invalid) { toast("Invalid invite link."); }
            }).show();
    }

    void openPublish(String pkg) {
        String path = "/publish" + (pkg == null ? "" : "?app=" + Uri.encode(pkg));
        openAccount(path);
    }

    void refreshAvatar() {
        if (accountAvatar == null) return;
        accountAvatar.setImageDrawable(null); accountAvatar.setTag("");
        String url = signedIn == null ? "" : signedIn.optString("avatar_url");
        if (url.startsWith("https://")) loadImage(url, accountAvatar, false);
    }

    Set<String> accountSet(String field) {
        Set<String> out = new LinkedHashSet<>();
        JSONArray list = signedIn == null ? null : signedIn.optJSONArray(field);
        if (list != null) for (int i = 0; i < list.length(); i++) out.add(list.optString(i));
        return out;
    }

    // CookieManager keeps the same authenticated session as the account WebView.
    // Send cookies only to the exact HTTPS account origin, never to third-party URLs.
    JSONObject accountRequest(String path, String cookie, JSONObject body) throws Exception {
        HttpURLConnection c = open(ACCOUNT_ORIGIN + path);
        c.setInstanceFollowRedirects(false);
        if (cookie != null && !cookie.isEmpty()) c.setRequestProperty("Cookie", cookie);
        if (body != null) {
            c.setRequestMethod("POST"); c.setDoOutput(true);
            c.setRequestProperty("Origin", ACCOUNT_ORIGIN);
            c.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            try (OutputStream out = c.getOutputStream()) { out.write(body.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8)); }
        }
        try {
            int code = c.getResponseCode();
            if (code == 401) return null;
            if (code != 200) throw new IOException("Account service HTTP " + code);
            String setCookie = c.getHeaderField("Set-Cookie");
            if (setCookie != null) {
                ui.post(() -> { CookieManager.getInstance().setCookie(ACCOUNT_ORIGIN, setCookie); CookieManager.getInstance().flush(); });
            }
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(c.getInputStream(), java.nio.charset.StandardCharsets.UTF_8))) {
                StringBuilder data = new StringBuilder(); String line;
                while ((line = reader.readLine()) != null) data.append(line);
                return new JSONObject(data.toString());
            }
        } finally { c.disconnect(); }
    }

    void syncAccount() {
        if (permissionGate) return;
        int generation = ++accountGeneration;
        String cookie = CookieManager.getInstance().getCookie(ACCOUNT_ORIGIN);
        accountBusy = true;
        accountNet.execute(() -> {
            try {
                final JSONObject data = cookie == null || !cookie.contains("__Host-metalud_session=")
                    ? null : accountRequest("/api/me", cookie, null);
                final List<JSONObject> privateList = new ArrayList<>();
                if (data != null) {
                    JSONObject catalog = accountRequest("/api/my-catalog", cookie, null);
                    JSONArray entries = catalog == null ? null : catalog.optJSONArray("apps");
                    for (int i = 0; entries != null && i < entries.length(); i++) {
                        JSONObject game = entries.optJSONObject(i);
                        if (game != null && "private".equals(game.optString("visibility"))) privateList.add(game);
                    }
                    JSONArray betas=catalog==null?null:catalog.optJSONArray("beta_apps");
                    for(int i=0;betas!=null&&i<betas.length();i++){JSONObject game=betas.optJSONObject(i);if(game!=null)privateList.add(game);}
                }
                ui.post(() -> {
                    if (generation != accountGeneration || isFinishing() || isDestroyed()) return;
                    String previous = signedIn == null ? "" : signedIn.optString("username");
                    String next = data == null ? "" : data.optString("username");
                    if (!previous.equals(next)) { promptedInstalls.clear(); clearedPending.clear(); }
                    privateApps = privateList;
                    if (detail != null && ("private".equals(detail.optString("visibility")) || "beta".equals(detail.optString("channel")))) {
                        JSONObject updated = null;
                        for (JSONObject game : privateApps) if (game.optString("package").equals(detail.optString("package"))) updated = game;
                        detail = updated;
                    }
                    signedIn = data; accountBusy = false; refreshAvatar();
                    if(data != null) net.execute(() -> LicenseStore.retryPending(getApplicationContext()));
                    if (!permissionGate) { render(true); showPendingInstall(); }
                });
            } catch (Exception e) {
                ui.post(() -> {
                    if (generation != accountGeneration) return;
                    accountBusy = false; privateApps = new ArrayList<>();
                    if (detail != null && ("private".equals(detail.optString("visibility")) || "beta".equals(detail.optString("channel")))) detail = null;
                    if (!permissionGate) render(true);
                });
            }
        });
    }

    void libraryAction(String action, String pkg, Runnable after) {
        JSONObject account = signedIn;
        if (account == null) { if (after != null) after.run(); return; }
        String cookie = CookieManager.getInstance().getCookie(ACCOUNT_ORIGIN);
        String csrf = account.optString("csrf");
        if (!hasMetaludSession(cookie) || csrf.isEmpty()) { requireInstallSignIn(pkg); return; }
        // A fresh API response can set a new CSRF cookie before WebView's cookie store flushes.
        if (!cookie.contains("__Host-metalud_csrf=")) cookie += "; __Host-metalud_csrf=" + csrf;
        final String requestCookie = cookie;
        final String accountName = account.optString("username");
        accountNet.execute(() -> {
            try {
                JSONObject payload = new JSONObject();
                payload.put("action", action); payload.put("package", pkg); payload.put("csrf", csrf);
                JSONObject result = accountRequest("/api/library", requestCookie, payload);
                if (result == null) throw new InstallSignInRequired();
                if (!result.optBoolean("ok")) throw new IOException("Could not sync library");
                ui.post(() -> {
                    if (signedIn == null || !accountName.equals(signedIn.optString("username")) || isDestroyed()) return;
                    if (after != null) after.run();
                    syncAccount();
                });
            } catch (InstallSignInRequired e) {
                ui.post(() -> requireInstallSignIn(pkg));
            } catch (Exception e) {
                ui.post(() -> { showDownloadError(pkg, "Could not sync library. Check Wi-Fi and try again."); });
            }
        });
    }

    void showPendingInstall() {
        if (permissionGate || !loaded || signedIn == null || queueDialogOpen || accountOverlayOpen || isFinishing() || isDestroyed()) return;
        if (selfUpdateStarted || newYearDialog != null || oldStoreDialogOpen) return;
        for (String pkg : accountSet("pending")) {
            JSONObject target = null;
            for (JSONObject a : accessibleApps()) if (pkg.equals(a.optString("package"))) { target = a; break; }
            if (target == null) continue;
            final JSONObject app = target;
            if (installedVersion(pkg) >= app.optInt("version_code", 1) && !needsUpdate(app)) {
                if (clearedPending.add(pkg)) libraryAction("dismiss", pkg, null);
                continue;
            }
            if (!promptedInstalls.add(pkg)) continue;
            queueDialogOpen = true;
            new AlertDialog.Builder(this)
                .setTitle("Install " + app.optString("name") + "?")
                .setMessage("You requested this game on the Metalud website. Install on this headset now?")
                .setPositiveButton("Install", (dialog, which) -> {
                    if (!getPackageManager().canRequestPackageInstalls()) askInstallPermission();
                    else download(app);
                })
                .setNeutralButton("Clear request", (dialog, which) -> libraryAction("dismiss", pkg, null))
                .setNegativeButton("Later", null)
                .setOnDismissListener(dialog -> { queueDialogOpen = false; })
                .show();
            break;
        }
    }

    void renderProfile() {
        titleBar("Profile");
        if (signedIn == null) {
            TextView label = text(accountBusy ? "Loading your account…" : "Sign in to sync your library and publish games.", 17, TEXT2, false);
            label.setPadding(dp(gutter()), dp(18), dp(gutter()), dp(14));content.addView(label);
            TextView signIn = pill("Sign in / Create account");tap(signIn, this::openAccount);
            content.addView(signIn, new LinearLayout.LayoutParams(-2, -2));
            return;
        }
        LinearLayout profile = column(); profile.setPadding(dp(gutter()), dp(12), dp(gutter()), dp(22));
        ImageView pic = new ImageView(this);pic.setBackground(new Glyph(true));pic.setScaleType(ImageView.ScaleType.CENTER_CROP);clip(pic, 40);
        profile.addView(pic, new LinearLayout.LayoutParams(dp(80), dp(80)));
        if (signedIn.optString("avatar_url").startsWith("https://")) loadImage(signedIn.optString("avatar_url"), pic, false);
        TextView name = text(signedIn.optString("username"), 26, TEXT, true);name.setPadding(0, dp(12), 0, dp(4));profile.addView(name);
        profile.addView(text(signedIn.optString("bio"), 16, TEXT2, false));
        LinearLayout controls = row();controls.setPadding(0, dp(12), 0, dp(8));
        TextView settings = pill("Settings");tap(settings, () -> openAccount("/settings"));controls.addView(settings);
        TextView publish = pill("Publish");tap(publish, () -> openPublish(null));controls.addView(publish);
        TextView signOut = pill("Account");tap(signOut, this::openAccount);controls.addView(signOut);profile.addView(controls);
        content.addView(profile);
        List<JSONObject> projects = new ArrayList<>(), library = new ArrayList<>();
        Set<String> owned = accountSet("projects"), saved = accountSet("library");
        for (JSONObject a : accessibleApps()) { if (owned.contains(a.optString("package"))) projects.add(a); if (saved.contains(a.optString("package"))) library.add(a); }
        shelf("Your published apps", projects, null);
        if (projects.isEmpty()) { TextView empty=text("No published games or apps yet", 15, TEXT2, false);empty.setPadding(dp(gutter()), 0, 0, dp(14));content.addView(empty); }
        shelf("Your library", library, () -> go("library"));
    }

    void go(String p) {
        page = p; genre = null; detail = null;
        if (!query.isEmpty()) search.setText(""); // also redraws
        else render(false);
    }

    void open(JSONObject a) { detail = a; render(false); }

    // ---------- pages ----------

    void render(boolean keepScroll) {
        if (permissionGate || scroll == null || content == null) return;
        int y = keepScroll ? scroll.getScrollY() : 0;
        stopHero(); stopNewYearTick();
        if (accountOverlayOpen || detail == null || !trailerIdentity(detail).equals(trailerKey)) clearTrailer();
        liveLabels.clear();
        content.removeAllViews();

        tabs.removeAllViews();
        tabs.addView(tab("Home", "home"));
        tabs.addView(tab("Games", "game"));
        tabs.addView(tab("Apps", "app"));
        tabs.addView(tab("Library", "library"));

        if (detail != null) renderDetail(detail);
        else if (!query.isEmpty()) renderSearch();
        else if (page.equals("profile")) renderProfile();
        else if (page.equals("home") && genre == null) renderHome();
        else renderList();

        content.addView(new View(this), new LinearLayout.LayoutParams(1, dp(36)));
        scroll.post(() -> scroll.scrollTo(0, y));
    }

    void renderHome() {
        List<JSONObject> newest = new ArrayList<>(apps); // publishing adds to the end of the catalog
        Collections.reverse(newest);

        List<JSONObject> featured = new ArrayList<>();
        for (JSONObject a : newest) if (a.optBoolean("featured") && featured.size() < 7) featured.add(a);
        if (featured.isEmpty()) featured.addAll(newest.subList(0, Math.min(5, newest.size())));
        content.addView(hero(featured));
        for (JSONObject game : apps) if (ROTBOUND.equals(game.optString("package"))) { addNewYearEvent(game, true); break; }

        if (apps.isEmpty()) return;
        shelf("New and updated", newest.subList(0, Math.min(10, newest.size())), null);
        Map<String, List<JSONObject>> genres = new LinkedHashMap<>();
        for (JSONObject a : newest) {
            String g = a.optString("genre").trim();
            if (!g.isEmpty()) genres.computeIfAbsent(g, k -> new ArrayList<>()).add(a);
        }
        for (Map.Entry<String, List<JSONObject>> g : genres.entrySet())
            shelf(g.getKey(), g.getValue(), () -> { genre = g.getKey(); render(false); });
        shelf("Games", inCategory("game"), () -> go("game"));
        shelf("Apps", inCategory("app"), () -> go("app"));
    }

    void renderList() {
        List<JSONObject> shown = new ArrayList<>();
        String title, empty;
        if (genre != null) {
            title = genre; empty = "Nothing here yet";
            for (JSONObject a : apps) if (a.optString("genre").trim().equals(genre)) shown.add(a);
        } else if (page.equals("library")) {
            title = "Library"; empty = signedIn == null ? "Sign in to sync your library across headsets" : "Your library is empty";
            Set<String> saved = accountSet("library");
            for (JSONObject a : accessibleApps()) if ((signedIn == null && installedVersion(a.optString("package")) >= 0) || saved.contains(a.optString("package"))) {
                if (needsUpdate(a)) shown.add(0, a); else shown.add(a);
            }
        } else {
            boolean games = page.equals("game");
            title = games ? "Games" : "Apps"; empty = games ? "No games yet" : "No apps yet";
            shown = inCategory(page);
        }
        titleBar(title);
        grid(shown, empty);
    }

    void renderSearch() {
        String q = query.toLowerCase(Locale.ROOT);
        List<JSONObject> shown = new ArrayList<>();
        for (JSONObject a : apps) {
            String hay = a.optString("name") + " " + a.optString("developer") + " " + a.optString("genre")
                + " " + a.optString("tagline") + " " + a.optString("description");
            if (hay.toLowerCase(Locale.ROOT).contains(q)) shown.add(a);
        }
        titleBar("Results for “" + query + "”");
        grid(shown, "No matches");
    }

    List<JSONObject> inCategory(String c) {
        List<JSONObject> out = new ArrayList<>();
        for (JSONObject a : apps) if (a.optString("category", "game").equals(c)) out.add(a);
        return out;
    }


    // ---------- one-off New Year event ----------

    TextView centered(String value, float size, int color, boolean bold) {
        TextView t = text(value, size, color, bold);
        t.setGravity(Gravity.CENTER); return t;
    }

    void showNewYearWelcome() {
        if (!foreground || permissionGate || !storeBuilt || isFinishing() || isDestroyed()
                || System.currentTimeMillis() >= NEW_YEAR_END_MS || newYearDialog != null
                || oldStoreDialogOpen || accountOverlayOpen || queueDialogOpen || selfUpdateStarted) return;
        SharedPreferences prefs = getPreferences(MODE_PRIVATE);
        if (prefs.getBoolean(NEW_YEAR_SEEN, false)) return;
        final Dialog d = new Dialog(this);
        newYearDialog = d;
        d.requestWindowFeature(Window.FEATURE_NO_TITLE);
        d.setCanceledOnTouchOutside(false);
        LinearLayout panel = column(); panel.setGravity(Gravity.CENTER_HORIZONTAL);
        panel.setPadding(dp(26), dp(26), dp(26), dp(26));
        GradientDrawable background = round(CARD, 24);
        background.setStroke(dp(1), Color.rgb(99, 101, 113)); panel.setBackground(background);
        panel.addView(new NewYearFireworks(true, false), new LinearLayout.LayoutParams(dp(112), dp(62)));
        TextView title = centered("Happy New Year!", 28, TEXT, true);
        title.setPadding(0, dp(12), 0, dp(10)); panel.addView(title, new LinearLayout.LayoutParams(-1, -2));
        TextView description = centered("Happy 2027 from Metalud!\nThanks for being part of our community.", 16, Color.rgb(214,216,222), false);
        description.setLineSpacing(dp(3), 1f); panel.addView(description, new LinearLayout.LayoutParams(-1, -2));
        TextView okay = pill("Okay"); okay.setMinWidth(dp(164)); okay.setGravity(Gravity.CENTER);
        okay.setContentDescription("Okay");
        okay.setFocusable(true); okay.setClickable(true);
        LinearLayout.LayoutParams okayLp = new LinearLayout.LayoutParams(-2, -2); okayLp.topMargin = dp(24);
        panel.addView(okay, okayLp);
        tap(okay, () -> { prefs.edit().putBoolean(NEW_YEAR_SEEN, true).apply(); d.dismiss(); });
        d.setOnCancelListener(dialog -> prefs.edit().putBoolean(NEW_YEAR_SEEN, true).apply());
        d.setOnDismissListener(dialog -> {
            if (newYearDialog == d) newYearDialog = null;
            if (foreground && !isFinishing() && !isDestroyed()) showPendingInstall();
        });
        d.setContentView(panel);
        if (d.getWindow() == null) { newYearDialog = null; return; }
        d.getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
        d.getWindow().addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        d.getWindow().setDimAmount(0.70f);
        d.show();
        d.getWindow().setLayout(Math.min(dp(440), Math.max(dp(220), getResources().getDisplayMetrics().widthPixels - dp(32))), -2);
        okay.requestFocus();
    }

    void stopNewYearTick() {
        if (newYearTick != null) ui.removeCallbacks(newYearTick);
        newYearTick = null;
    }

    void addNewYearEvent(JSONObject game, boolean onHome) {
        if (!ROTBOUND.equals(game.optString("package")) || System.currentTimeMillis() >= NEW_YEAR_END_MS) return;
        LinearLayout banner = row(); banner.setGravity(Gravity.CENTER);
        banner.setPadding(dp(narrow() ? 8 : 18), dp(18), dp(narrow() ? 8 : 18), dp(18));
        GradientDrawable bg = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
            new int[]{Color.rgb(36,32,57),Color.rgb(54,47,84),Color.rgb(41,32,62)});
        bg.setCornerRadius(dp(18)); bg.setStroke(dp(1), Color.rgb(113,98,170)); banner.setBackground(bg);
        int artW = narrow() ? Math.max(32,Math.min(62,getResources().getConfiguration().screenWidthDp/9)) : 142;
        banner.addView(new NewYearFireworks(false, false), new LinearLayout.LayoutParams(dp(artW), dp(132)));
        LinearLayout middle = column(); middle.setGravity(Gravity.CENTER_HORIZONTAL);
        TextView kicker = centered("NEW YEAR COMMUNITY EVENT", narrow() ? 10 : 12, Color.rgb(255,212,106), true);
        kicker.setLetterSpacing(0.07f); middle.addView(kicker, new LinearLayout.LayoutParams(-1,-2));
        TextView title = centered("Come join us in Rotbound!", narrow() ? 19 : 25, TEXT, true);
        title.setPadding(0, dp(5), 0, dp(5)); middle.addView(title, new LinearLayout.LayoutParams(-1,-2));
        TextView description = centered("Get your headset ready. Event starts in:", narrow() ? 13 : 15, Color.rgb(217,214,238), false);
        description.setPadding(0, 0, 0, dp(11)); middle.addView(description, new LinearLayout.LayoutParams(-1,-2));
        LinearLayout timer = row(); timer.setGravity(Gravity.CENTER);
        TextView[] amounts = new TextView[3];
        String[] units = {"HOURS", "MINUTES", "SECONDS"};
        for(int i=0;i<3;i++){
            LinearLayout tile = column(); tile.setGravity(Gravity.CENTER);
            tile.setPadding(dp(4),dp(8),dp(4),dp(7));
            GradientDrawable tileBg = round(Color.rgb(24,21,38),8); tileBg.setStroke(dp(1),Color.rgb(86,80,110)); tile.setBackground(tileBg);
            amounts[i] = centered("00", narrow()?22:28, TEXT, true);
            amounts[i].setTypeface(Typeface.MONOSPACE,Typeface.BOLD);
            tile.addView(amounts[i],new LinearLayout.LayoutParams(-1,-2));
            tile.addView(centered(units[i],narrow()?8:10,Color.rgb(200,200,216),false),new LinearLayout.LayoutParams(-1,-2));
            timer.addView(tile,new LinearLayout.LayoutParams(dp(narrow()?48:72),-2));
            if(i<2){
                TextView separator=centered(":",narrow()?17:24,Color.rgb(201,191,220),true);
                timer.addView(separator,new LinearLayout.LayoutParams(dp(narrow()?9:17),-2));
            }
        }
        middle.addView(timer,new LinearLayout.LayoutParams(-2,-2));
        TextView note = centered("Starts 7:00 pm UK time · 1 January", 12, Color.rgb(201,196,220), false);
        note.setPadding(0,dp(10),0,0); middle.addView(note,new LinearLayout.LayoutParams(-1,-2));
        if(onHome){
            TextView view=pill("View Rotbound"); tap(view,()->open(game));
            LinearLayout.LayoutParams link=new LinearLayout.LayoutParams(-2,-2);link.topMargin=dp(13);middle.addView(view,link);
        }
        banner.addView(middle,new LinearLayout.LayoutParams(0,-2,1));
        banner.addView(new NewYearFireworks(false, true),new LinearLayout.LayoutParams(dp(artW),dp(132)));
        LinearLayout.LayoutParams outer=new LinearLayout.LayoutParams(-1,-2);
        outer.setMargins(dp(gutter()),dp(22),dp(gutter()),dp(8));content.addView(banner,outer);
        stopNewYearTick();
        newYearTick = new Runnable(){
            @Override public void run(){
                long now=System.currentTimeMillis();
                if(now>=NEW_YEAR_END_MS){banner.setVisibility(View.GONE);stopNewYearTick();return;}
                long seconds=Math.max(0L,(NEW_YEAR_EVENT_MS-now+999L)/1000L);
                if(seconds==0){
                    description.setText("The event is live! Join Rotbound now.");
                    note.setText("Happy New Year!");timer.setVisibility(View.GONE);
                }else{
                    timer.setVisibility(View.VISIBLE);
                    description.setText("Get your headset ready. Event starts in:");
                    note.setText("Starts 7:00 pm UK time · 1 January");
                    long[] parts={seconds/3600,(seconds/60)%60,seconds%60};
                    for(int i=0;i<3;i++)amounts[i].setText(String.format(Locale.ROOT,"%02d",parts[i]));
                }
                if(foreground && newYearTick==this)ui.postDelayed(this,1000);
            }
        };
        newYearTick.run();
    }

    // Draw matching fireworks without a network request, video, or flashing.
    final class NewYearFireworks extends View {
        final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        final boolean small, mirror;
        NewYearFireworks(boolean small, boolean mirror) {
            super(MainActivity.this); this.small=small; this.mirror=mirror;
            setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        }
        void burst(Canvas c,float x,float y,float radius,int color,int rays){
            p.setColor(color);p.setStrokeWidth(2.3f);p.setStrokeCap(Paint.Cap.ROUND);
            for(int i=0;i<rays;i++){
                double a=2*Math.PI*i/rays;
                float dx=(float)Math.cos(a),dy=(float)Math.sin(a);
                p.setAlpha(i%3==0?163:255);
                c.drawLine(x+dx*radius*.30f,y+dy*radius*.30f,x+dx*radius,y+dy*radius,p);
            }
            p.setAlpha(255);c.drawCircle(x,y,2.1f,p);
        }
        @Override protected void onDraw(Canvas c){
            super.onDraw(c);float w=small?112f:180f,h=small?62f:150f;
            float scale=Math.min(getWidth()/w,getHeight()/h);
            c.save();c.translate((getWidth()-w*scale)/2f,(getHeight()-h*scale)/2f);c.scale(scale,scale);
            if(mirror){c.translate(w,0);c.scale(-1,1);}
            int gold=Color.rgb(255,212,106),violet=Color.rgb(169,167,255),pink=Color.rgb(251,139,208),cyan=Color.rgb(121,232,239);
            if(small){burst(c,56,34,25,gold,14);burst(c,26,21,15,violet,14);burst(c,87,21,15,pink,14);}
            else{burst(c,63,60,40,gold,14);burst(c,132,31,25,violet,14);burst(c,138,114,23,pink,14);burst(c,25,121,16,cyan,14);}
            c.restore();
        }
    }

    // ---------- big banner ----------

    View hero(List<JSONObject> list) {
        FrameLayout box = new FrameLayout(this);
        box.setBackgroundColor(NAVY);
        box.setLayoutParams(new LinearLayout.LayoutParams(-1, dp(narrow() ? 380 : 340)));

        ImageView art = new ImageView(this);
        art.setScaleType(ImageView.ScaleType.CENTER_CROP);
        FrameLayout.LayoutParams artLp = new FrameLayout.LayoutParams(
            narrow() ? -1 : (int) (getResources().getDisplayMetrics().widthPixels * 0.68f), -1, Gravity.END);
        box.addView(art, artLp);

        int clear = Color.argb(0, 38, 56, 140);
        View fade = new View(this);
        fade.setBackground(narrow()
            ? new GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP, new int[]{NAVY, NAVY, clear})
            : new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, new int[]{NAVY, clear, clear}));
        FrameLayout.LayoutParams fadeLp = new FrameLayout.LayoutParams(artLp);
        box.addView(fade, fadeLp);
        View shade = new View(this); // keeps the navigation readable over bright art
        shade.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
            new int[]{Color.argb(170, 12, 14, 24), Color.TRANSPARENT}));
        box.addView(shade, new FrameLayout.LayoutParams(-1, dp(130)));

        LinearLayout col = column();
        col.setGravity(Gravity.BOTTOM | Gravity.START);
        col.setPadding(dp(gutter()), 0, dp(gutter()), dp(narrow() ? 48 : 60));
        TextView title = text("", 28, TEXT, true);
        oneLine(title);
        TextView sub = text("", 15, Color.rgb(222, 225, 236), false);
        sub.setMaxLines(2);
        sub.setEllipsize(TextUtils.TruncateAt.END);
        sub.setPadding(0, dp(8), 0, dp(18));
        TextView button = pill("See details");
        col.addView(title);
        col.addView(sub);
        col.addView(button);
        box.addView(col, new FrameLayout.LayoutParams(narrow() ? -1 : dp(440), -1, Gravity.START));

        if (list.isEmpty()) {
            title.setText("Metalud");
            sub.setText(loaded ? "New games and apps show up here as soon as they're published."
                : failed ? "Can't reach the store. Check your Wi-Fi and try again." : "Loading...");
            button.setText(failed && !loaded ? "Try again" : "Refresh");
            button.setVisibility(loaded || failed ? View.VISIBLE : View.GONE);
            tap(button, () -> { button.setText("Refreshing..."); load(); });
            return box;
        }

        LinearLayout dots = row();
        Runnable[] show = new Runnable[1];
        show[0] = () -> {
            heroIndex = Math.floorMod(heroIndex, list.size());
            JSONObject a = list.get(heroIndex);
            title.setText(a.optString("name"));
            String tag = a.optString("tagline");
            sub.setText((tag.isEmpty() ? "" : tag + "\n") + meta(a));
            tap(button, () -> open(a));
            art.setImageDrawable(null);
            loadArt(a, art);
            art.setAlpha(0f);
            art.animate().alpha(1f).setDuration(400).start();
            dots.removeAllViews();
            for (int i = 0; i < list.size() && list.size() > 1; i++) {
                final int n = i;
                FrameLayout hit = new FrameLayout(this); // bigger than the dot, easier to aim at
                View dot = new View(this);
                dot.setBackground(round(i == heroIndex ? Color.WHITE : Color.argb(170, 255, 255, 255), 5));
                hit.addView(dot, new FrameLayout.LayoutParams(dp(i == heroIndex ? 20 : 9), dp(9), Gravity.CENTER));
                hit.setOnClickListener(v -> { heroIndex = n; show[0].run(); startHero(); });
                dots.addView(hit, new LinearLayout.LayoutParams(dp(i == heroIndex ? 30 : 20), dp(32)));
            }
        };
        FrameLayout.LayoutParams dl = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.END);
        dl.setMargins(0, 0, dp(gutter()), dp(8));
        box.addView(dots, dl);
        show[0].run();
        if (list.size() > 1) {
            heroTick = () -> { heroIndex++; show[0].run(); startHero(); };
            startHero();
        }
        return box;
    }

    void startHero() {
        if (heroTick == null) return;
        ui.removeCallbacks(heroTick);
        ui.postDelayed(heroTick, HERO_MS);
    }

    void stopHero() {
        if (heroTick != null) ui.removeCallbacks(heroTick);
        heroTick = null;
    }

    // ---------- rows, grids and cards ----------

    void shelf(String title, List<JSONObject> list, Runnable seeAll) {
        if (list.isEmpty()) return;
        LinearLayout head = row();
        head.setPadding(dp(gutter()), dp(26), dp(gutter()), dp(14));
        head.addView(oneLine(text(title, 19, TEXT, true)), new LinearLayout.LayoutParams(0, -2, 1));
        if (seeAll != null) {
            TextView all = text("See all", 15, TEXT, false);
            all.setPadding(dp(12), dp(4), 0, dp(4));
            tap(all, seeAll);
            head.addView(all);
        }
        content.addView(head);

        HorizontalScrollView hs = new HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        hs.setClipToPadding(false);
        hs.setPadding(dp(gutter()), 0, dp(gutter()), 0);
        LinearLayout cards = row();
        cards.setGravity(Gravity.TOP);
        for (JSONObject a : list) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(218), -2);
            lp.rightMargin = dp(18);
            cards.addView(card(a, dp(218)), lp);
        }
        hs.addView(cards);
        content.addView(hs);
    }

    void titleBar(String title) {
        TextView t = oneLine(text(title, 26, TEXT, true));
        t.setPadding(dp(gutter()), dp(narrow() ? 148 : 92), dp(gutter()), dp(18));
        content.addView(t);
    }

    void grid(List<JSONObject> list, String empty) {
        if (list.isEmpty()) {
            TextView t = text(loaded ? empty : failed ? "Can't reach the store. Check your Wi-Fi." : "Loading...", 16, TEXT2, false);
            t.setPadding(dp(gutter()), dp(4), dp(gutter()), dp(18));
            content.addView(t);
            TextView b = pill("Refresh");
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
            lp.leftMargin = dp(gutter());
            tap(b, () -> { b.setText("Refreshing..."); load(); });
            content.addView(b, lp);
            return;
        }
        int usable = getResources().getDisplayMetrics().widthPixels - 2 * dp(gutter());
        int cols = Math.max(1, (usable + dp(18)) / dp(218));
        int w = (usable - (cols - 1) * dp(18)) / cols;
        LinearLayout r = null;
        for (int i = 0; i < list.size(); i++) {
            if (i % cols == 0) {
                r = row();
                r.setGravity(Gravity.TOP);
                r.setPadding(dp(gutter()), 0, dp(gutter()), dp(24));
                content.addView(r);
            }
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(w, -2);
            if (i % cols > 0) lp.leftMargin = dp(18);
            r.addView(card(list.get(i), w), lp);
        }
    }

    View card(JSONObject a, int width) {
        LinearLayout c = column();
        FrameLayout pic = new FrameLayout(this);
        pic.setBackground(round(CARD, 12));
        clip(pic, 12);
        ImageView iv = new ImageView(this);
        loadArt(a, iv);
        pic.addView(iv, new FrameLayout.LayoutParams(-1, -1));
        String badge = needsUpdate(a) ? "Update" : a.optString("badge");
        if (!badge.isEmpty()) {
            TextView t = oneLine(text(badge, 12, DARK, true));
            t.setBackground(round(Color.WHITE, 5));
            t.setPadding(dp(8), dp(3), dp(8), dp(3));
            FrameLayout.LayoutParams bl = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.START);
            bl.setMargins(dp(6), dp(6), dp(6), 0);
            pic.addView(t, bl);
        }
        c.addView(pic, new LinearLayout.LayoutParams(-1, width * 9 / 16));
        TextView name = oneLine(text(a.optString("name"), 16, TEXT, true));
        name.setPadding(0, dp(10), 0, dp(2));
        c.addView(name);
        c.addView(oneLine(text(kind(a), 13, TEXT2, false)));
        TextView state = text("", 14, GREEN, true);
        state.setPadding(0, dp(2), 0, 0);
        live(() -> state.setText(stateLabel(a)));
        c.addView(state);
        tap(c, () -> open(a));
        return c;
    }

    // ---------- app page ----------

    void renderDetail(JSONObject a) {
        LinearLayout top = column();
        top.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{NAVY, BG}));
        top.setPadding(dp(gutter()), dp(narrow() ? 140 : 84), dp(gutter()), dp(8));
        TextView back = text("‹  Back", 16, TEXT, true);
        back.setPadding(0, dp(6), dp(20), dp(16));
        tap(back, this::onBackPressed);
        top.addView(back, new LinearLayout.LayoutParams(-2, -2));

        LinearLayout head = narrow() ? column() : row();
        FrameLayout pic = new FrameLayout(this);
        pic.setBackground(round(CARD, 16));
        clip(pic, 16);
        ImageView iv = new ImageView(this);
        loadArt(a, iv);
        pic.addView(iv, new FrameLayout.LayoutParams(-1, -1));
        head.addView(pic, new LinearLayout.LayoutParams(dp(narrow() ? 288 : 384), dp(narrow() ? 162 : 216)));

        LinearLayout col = column();
        col.setPadding(narrow() ? 0 : dp(30), narrow() ? dp(18) : 0, 0, 0);
        col.addView(text(a.optString("name") + ("beta".equals(a.optString("channel")) ? " (BETA)" : ""), 30, TEXT, true));
        if (!a.optString("developer").isEmpty()) col.addView(text(a.optString("developer"), 16, TEXT2, false));
        TextView m = text(meta(a) + (a.optString("version_name").isEmpty() ? "" : " • Version " + a.optString("version_name")), 15, TEXT2, false);
        m.setPadding(0, dp(6), 0, dp(20));
        col.addView(m);
        col.addView(actionButton(a), new LinearLayout.LayoutParams(-2, -2));
        TextView downloadNotice = text("", 14, Color.rgb(255,174,174), false);
        downloadNotice.setPadding(0, dp(8), 0, dp(6));
        live(() -> { String message=downloadErrors.get(a.optString("package")); downloadNotice.setText(message==null?"":message); downloadNotice.setVisibility(message==null?View.GONE:View.VISIBLE); });
        col.addView(downloadNotice, new LinearLayout.LayoutParams(-1,-2));
        if (signedIn != null && !accountSet("library").contains(a.optString("package"))) {
            TextView save = pill("Add to library");tap(save, () -> libraryAction("add", a.optString("package"), null));col.addView(save);
        }
        if (signedIn != null && accountSet("projects").contains(a.optString("package"))) {
            TextView manage = pill("Edit / Manage game");tap(manage, () -> openPublish(a.optString("package")));col.addView(manage);
        }
        head.addView(col, narrow() ? new LinearLayout.LayoutParams(-1, -2) : new LinearLayout.LayoutParams(0, -2, 1));
        top.addView(head);
        content.addView(top);
        if (!"beta".equals(a.optString("channel"))) addNewYearEvent(a, false);
        addInlineTrailer(a);

        JSONArray shots = a.optJSONArray("screenshots");
        if (shots != null && shots.length() > 0) {
            HorizontalScrollView hs = new HorizontalScrollView(this);
            hs.setHorizontalScrollBarEnabled(false);
            hs.setClipToPadding(false);
            hs.setPadding(dp(gutter()), dp(24), dp(gutter()), 0);
            LinearLayout r = row();
            for (int i = 0; i < shots.length(); i++) {
                ImageView s = new ImageView(this);
                s.setScaleType(ImageView.ScaleType.CENTER_CROP);
                s.setBackground(round(CARD, 14));
                clip(s, 14);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(368), dp(207));
                lp.rightMargin = dp(16);
                r.addView(s, lp);
                loadImage(shots.optString(i), s, false);
            }
            hs.addView(r);
            content.addView(hs);
        }

        TextView h = text("About", 19, TEXT, true);
        h.setPadding(dp(gutter()), dp(28), dp(gutter()), dp(10));
        content.addView(h);
        String about = a.optString("description");
        TextView desc = text(about.isEmpty() ? "No description." : about, 16, Color.rgb(214, 216, 222), false);
        desc.setLinkTextColor(Color.rgb(169, 188, 255));
        android.text.util.Linkify.addLinks(desc, android.text.util.Linkify.WEB_URLS);
        desc.setLinksClickable(true);
        desc.setMovementMethod(android.text.method.LinkMovementMethod.getInstance());
        desc.setLineSpacing(0, 1.3f);
        desc.setPadding(dp(gutter()), 0, dp(gutter()), 0);
        content.addView(desc);
    }

    // ---------- install button ----------

    boolean needsUpdate(JSONObject a) {
        String pkg = a.optString("package"), release = a.optString("release_id");
        int have = installedVersion(pkg), latest = a.optInt("version_code", 0);
        if (have < 0 || have > latest) return false; // Android disallows version downgrades.
        return have < latest || (release.matches("[a-f0-9]{64}") && !LicenseStore.isCurrentRelease(this,pkg,release));
    }

    String stateLabel(JSONObject a) {
        String pkg = a.optString("package");
        if (progress.containsKey(pkg)) return progress.get(pkg);
        if (installedVersion(pkg) < 0) return accountSet("library").contains(pkg) ? "Install" : "Free";
        return needsUpdate(a) ? "Update available" : "Installed";
    }

    View actionButton(JSONObject a) {
        String pkg = a.optString("package");
        TextView b = pill("");
        b.setTextSize(17);
        b.setPadding(dp(44), dp(13), dp(44), dp(13));
        live(() -> {
            if(progress.containsKey(pkg)) { b.setText(progress.get(pkg)); return; }
            boolean install=installedVersion(pkg)<0, update=needsUpdate(a);
            if(!install&&!update) { b.setText("Open"); return; }
            boolean login=requiresDownloadAccount(a.optString("apk_url"))&&signedIn==null;
            b.setText(login?(install?"Sign in to install":"Sign in to update"):(install?"Install":"Update"));
        });
        tap(b, () -> {
            if (progress.containsKey(pkg)) return;
            if (installedVersion(pkg) >= 0 && !needsUpdate(a)) {
                Intent li = getPackageManager().getLaunchIntentForPackage(pkg);
                if (li != null) startActivity(li);
                else toast("Launch it from your Quest library (Unknown Sources)");
            } else if (!getPackageManager().canRequestPackageInstalls()) askInstallPermission();
            else {
                downloadErrors.remove(pkg);
                if (requiresDownloadAccount(a.optString("apk_url"))) {
                    String cookie=CookieManager.getInstance().getCookie(ACCOUNT_ORIGIN);
                    if (!hasMetaludSession(cookie) || signedIn==null) {
                        if (accountBusy && hasMetaludSession(cookie)) { toast("Checking your Metalud account. Try again in a moment."); return; }
                        requireInstallSignIn(pkg); return;
                    }
                }
                libraryAction("add", pkg, () -> download(a));
            }
        });
        return b;
    }

    void askInstallPermission() {
        toast("Allow Metalud to install apps, then come back");
        try { startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + getPackageName()))); }
        catch (Exception unavailable) { toast("Open Quest settings and allow installs from Metalud."); }
    }

    // Run now, and again whenever download progress changes.
    void live(Runnable r) { liveLabels.add(r); r.run(); }

    void setProgress(String pkg, String p) {
        if (p == null) progress.remove(pkg); else progress.put(pkg, p);
        for (Runnable r : liveLabels) r.run();
    }


    static class InstallSignInRequired extends IOException {
        InstallSignInRequired() { super("Sign in to Metalud to install this game"); }
    }
    boolean hasMetaludSession(String cookie) {
        return cookie != null && java.util.regex.Pattern.compile("(?:^|;\\s*)__Host-metalud_session=[0-9a-f]{64}(?:;|$)").matcher(cookie).find();
    }
    boolean requiresDownloadAccount(String url) {
        return url.startsWith(ACCOUNT_ORIGIN + "/api/game-download?app=")
            || url.startsWith(ACCOUNT_ORIGIN + "/api/private-download?app=")
            || url.startsWith(ACCOUNT_ORIGIN + "/api/beta-download?app=");
    }
    void showDownloadError(String pkg, String message) {
        downloadErrors.put(pkg,message); setProgress(pkg,null); toast(message);
    }
    void requireInstallSignIn(String pkg) {
        if (isFinishing() || isDestroyed()) return;
        signedIn=null; refreshAvatar();
        String message="Sign in to Metalud, tap Done, then try Install again.";
        downloadErrors.put(pkg,message); setProgress(pkg,null);
        toast(message);
        if (!accountOverlayOpen) openAccount("/account");
    }
    void clearStaleInstallSessions() {
        // Only Metalud-owned, inactive, unsealed non-staged sessions are abandoned.
        // A real installed game or a session waiting for Android confirmation is untouched.
        if(android.os.Build.VERSION.SDK_INT<30)return;
        try {
            PackageInstaller installer=getPackageManager().getPackageInstaller();
            long cutoff=System.currentTimeMillis()-60_000L;
            for(PackageInstaller.SessionInfo info:installer.getMySessions()) {
                if(!info.isActive()&&!info.isSealed()&&!info.isStaged()&&info.getCreatedMillis()<cutoff) {
                    try { installer.abandonSession(info.getSessionId()); } catch(Exception ignored) {}
                }
            }
        } catch(Exception ignored) {}
    }

    void download(JSONObject app) {
        download(app.optString("package"), app.optString("apk_url"), app.optString("release_id"), app.optInt("version_code",0));
    }
    void download(String pkg, String url) { download(pkg,url,"",0); }

    void checkRelease(JSONObject grant, String expected, int version) throws IOException {
        String actual=grant.optString("release_id","");
        if ((!expected.isEmpty() && !expected.equals(actual))
            || (version>0 && grant.has("version_code") && grant.optInt("version_code")!=version))
            throw new IOException("A newer release is available. Refresh the store and try again.");
    }

    void download(String pkg, String url, String expectedRelease, int expectedVersion) {
        if(progress.containsKey(pkg))return;
        final boolean beta = url.startsWith(ACCOUNT_ORIGIN + "/api/beta-download?app=");
        final boolean encrypted = beta || url.startsWith(ACCOUNT_ORIGIN + "/api/private-download?app=");
        final boolean secured = url.startsWith(ACCOUNT_ORIGIN + "/api/game-download?app=");
        final String accountCookie = encrypted || secured ? CookieManager.getInstance().getCookie(ACCOUNT_ORIGIN) : null;
        if ((encrypted || secured) && !hasMetaludSession(accountCookie)) { requireInstallSignIn(pkg); return; }
        downloadErrors.remove(pkg);setProgress(pkg, "Starting...");
        net.execute(() -> {
            PackageInstaller installer=null;int id=-1;boolean committed=false;
            try {
                String installedRelease=expectedRelease,downloadUrl=url;
                int releaseVersion=expectedVersion;
                JSONObject grant=null;
                // Authenticate and validate the release before allocating an Android install session.
                if (encrypted || secured) {
                    String path=encrypted?(beta?"/api/beta-download?app=":"/api/private-download?app=")+Uri.encode(pkg)+"&secure=1":"/api/game-download?app="+Uri.encode(pkg);
                    grant=accountRequest(path,accountCookie,null);
                    if(grant==null)throw new InstallSignInRequired();
                    checkRelease(grant,expectedRelease,expectedVersion);
                    installedRelease=grant.optString("release_id","");
                    releaseVersion=grant.optInt("version_code",expectedVersion);
                    if (secured) {
                        downloadUrl=grant.optString("url");
                        if (!trustedReleaseAsset(downloadUrl)) throw new IOException("Invalid download URL");
                    }
                }
                installer=getPackageManager().getPackageInstaller();
                PackageInstaller.SessionParams p=new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
                p.setAppPackageName(pkg);id=installer.createSession(p);
                try(PackageInstaller.Session session=installer.openSession(id)) {
                    if(encrypted) installPrivateApk(session,pkg,grant);
                    else {
                        HttpURLConnection connection=open(downloadUrl);
                        try {
                            int status=connection.getResponseCode();
                            if(status!=200)throw new IOException("Download server HTTP "+status);
                            long total=connection.getContentLengthLong();
                            try(CountingStream in=new CountingStream(connection.getInputStream(),total,pkg)) {
                                if(url.toLowerCase(Locale.US).endsWith(".xapk")) installXapk(session,pkg,in);
                                else try(OutputStream out=session.openWrite("app.apk",0,total>0?total:-1)) {
                                    copy(in,out);session.fsync(out);
                                }
                                if(!url.toLowerCase(Locale.US).endsWith(".xapk")&&total>0&&in.done!=total)throw new IOException("Incomplete APK download");
                            }
                        } finally { connection.disconnect(); }
                    }
                    ui.post(()->setProgress(pkg,"Installing..."));
                    LicenseStore.pending(this,id,pkg,installedRelease,releaseVersion);
                    Intent cb=new Intent(this,InstallReceiver.class).putExtra("pkg",pkg).putExtra("license_session",id);
                    PendingIntent pend=PendingIntent.getBroadcast(this,id,cb,PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_MUTABLE);
                    session.commit(pend.getIntentSender());committed=true;
                }
                ui.postDelayed(()->{setProgress(pkg,null);render(true);},15000);
            } catch(InstallSignInRequired e) {
                ui.post(()->requireInstallSignIn(pkg));
            } catch(Exception e) {
                // Avoid printing a signed GitHub download URL or other credentials in the UI.
                String reason=e.getMessage(),message="Download failed. Check your connection and try again.";
                if(reason!=null&&(reason.matches("(?:Account service|Download server) HTTP [0-9]{3}")
                    ||reason.equals("A newer release is available. Refresh the store and try again.")
                    ||reason.equals("Incomplete APK download")||reason.equals("Incomplete private APK")
                    ||reason.equals("Invalid download URL")||reason.equals("Invalid private download")))message=reason;
                final String error=message;
                ui.post(()->{if(pkg.equals(getPackageName()))selfUpdateStarted=false;showDownloadError(pkg,error);});
            } finally {
                if(!committed&&installer!=null&&id>=0)try{installer.abandonSession(id);}catch(Exception ignored){}
            }
        });
    }

    boolean trustedReleaseAsset(String url) {
        Uri u = Uri.parse(url); String host = u.getHost();
        return "https".equals(u.getScheme()) && u.getUserInfo() == null && ("release-assets.githubusercontent.com".equals(host) || "objects.githubusercontent.com".equals(host) || "github-releases.githubusercontent.com".equals(host));
    }

    // Decrypt one bounded record at a time. The key is only returned by
    // Metalud after confirming the current account owns or redeemed the invite.
    void installPrivateApk(PackageInstaller.Session session, String pkg, JSONObject grant) throws Exception {
        final int record = 1024 * 1024;
        String id = grant.optString("id"), keyText = grant.optString("key"), asset = grant.optString("url");
        long total = grant.optLong("size");
        if (!id.matches("[a-f0-9]{32}") || !keyText.matches("[a-f0-9]{64}") || total <= 0 || total > 2000000000L
            || !(asset.equals("https://github.com/ConConC-Rah/Metalud/releases/download/metalud-upload-" + id + "/application.enc") || trustedReleaseAsset(asset)))
            throw new IOException("Invalid private download");
        byte[] key = new byte[32];
        for (int i=0; i<32; i++) key[i]=(byte)Integer.parseInt(keyText.substring(i*2,i*2+2),16);
        HttpURLConnection connection = open(asset);
        try (InputStream input = connection.getInputStream(); OutputStream output = session.openWrite("app.apk", 0, total)) {
            long remaining=total; int part=0;
            while (remaining > 0) {
                int n=(int)Math.min(record,remaining); byte[] packet=new byte[n+28];
                int at=0; while (at<packet.length) { int read=input.read(packet,at,packet.length-at); if(read<0)throw new IOException("Incomplete private APK"); at+=read; }
                javax.crypto.Cipher cipher=javax.crypto.Cipher.getInstance("AES/GCM/NoPadding");
                cipher.init(javax.crypto.Cipher.DECRYPT_MODE,new javax.crypto.spec.SecretKeySpec(key,"AES"),new javax.crypto.spec.GCMParameterSpec(128,packet,0,12));
                cipher.updateAAD((id+":"+part).getBytes(java.nio.charset.StandardCharsets.UTF_8));
                output.write(cipher.doFinal(packet,12,packet.length-12));
                remaining-=n; part++;
                final String percent=(100*(total-remaining)/total)+"%";
                ui.post(() -> setProgress(pkg,percent));
            }
            if(input.read()!=-1)throw new IOException("Unexpected private APK data");
            session.fsync(output);
        } finally { java.util.Arrays.fill(key,(byte)0); connection.disconnect(); }
    }

    // ---------- XAPK ----------

    // An XAPK is a zip: one or more .apk files (base + splits) and optional OBB data under Android/obb/.
    // Stream it once: every .apk goes into the same install session, OBB files go to /sdcard/Android/obb/.
    void installXapk(PackageInstaller.Session s, String pkg, InputStream raw) throws IOException {
        int apks = 0;
        try (java.util.zip.ZipInputStream zip = new java.util.zip.ZipInputStream(new BufferedInputStream(raw, 1 << 16))) {
            java.util.zip.ZipEntry e;
            while ((e = zip.getNextEntry()) != null) {
                String name = e.getName();
                if (e.isDirectory() || name.contains("..")) continue;
                String lower = name.toLowerCase(Locale.US);
                if (lower.endsWith(".apk")) {
                    String part = "part" + (apks++) + ".apk";
                    try (OutputStream out = s.openWrite(part, 0, e.getSize() > 0 ? e.getSize() : -1)) {
                        copy(zip, out);
                        s.fsync(out);
                    }
                } else if (lower.endsWith(".obb")) {
                    // Install path is Android/obb/<package>/<file>. Installer apps may write there on Android 11+.
                    String fileName = name.substring(name.lastIndexOf('/') + 1);
                    File dir = new File(android.os.Environment.getExternalStorageDirectory(), "Android/obb/" + pkg);
                    if (!dir.exists() && !dir.mkdirs())
                        throw new IOException("Can't create " + dir + " for the game's data files");
                    File tmp = new File(dir, fileName + ".part");
                    try (OutputStream out = new FileOutputStream(tmp)) { copy(zip, out); }
                    File dest = new File(dir, fileName);
                    if (dest.exists()) dest.delete();
                    if (!tmp.renameTo(dest)) throw new IOException("Can't save " + fileName);
                }
            }
        }
        if (apks == 0) throw new IOException("No APK inside this XAPK");
    }

    static void copy(InputStream in, OutputStream out) throws IOException {
        byte[] buf = new byte[1 << 16]; int r;
        while ((r = in.read(buf)) > 0) out.write(buf, 0, r);
    }

    // Wraps the download stream and shows percent progress on the button.
    class CountingStream extends FilterInputStream {
        final long total; final String pkg; long done; int last = -1;
        CountingStream(InputStream in, long total, String pkg) { super(in); this.total = total; this.pkg = pkg; }
        void count(long n) {
            if (n <= 0 || total <= 0) return;
            done += n;
            int pct = (int) (done * 100 / total);
            if (pct != last) { last = pct; final String t = pct + "%"; ui.post(() -> setProgress(pkg, t)); }
        }
        @Override public int read() throws IOException { int b = super.read(); if (b >= 0) count(1); return b; }
        @Override public int read(byte[] b, int off, int len) throws IOException { int n = super.read(b, off, len); count(n); return n; }
    }

    // ---------- small view helpers ----------

    // "Games • Shooter", or just "Games" when no genre was given
    String kind(JSONObject a) {
        String type = "beta".equals(a.optString("channel")) ? "BETA 🔒" : a.optString("category", "game").equals("app") ? "Apps" : "Games";
        String g = a.optString("genre").trim();
        return g.isEmpty() ? type : type + " • " + g;
    }

    String meta(JSONObject a) { return "Free • " + kind(a); }

    View tab(String label, String key) {
        boolean on = page.equals(key) && query.isEmpty() && genre == null;
        TextView t = text(label, 15, on ? DARK : TEXT, true);
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(narrow() ? 13 : 18), 0, dp(narrow() ? 13 : 18), 0);
        t.setLayoutParams(new LinearLayout.LayoutParams(-2, -1));
        if (on) t.setBackground(round(Color.WHITE, 20));
        t.setOnClickListener(v -> go(key));
        return t;
    }

    TextView pill(String label) {
        TextView b = text(label, 15, DARK, true);
        b.setGravity(Gravity.CENTER);
        b.setPadding(dp(28), dp(11), dp(28), dp(11));
        b.setBackground(round(Color.WHITE, 26));
        b.setLayoutParams(new LinearLayout.LayoutParams(-2, -2));
        return b;
    }

    TextView text(String s, float sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        t.setTypeface(Typeface.create("sans-serif" + (bold ? "-medium" : ""), Typeface.NORMAL));
        t.setGravity(Gravity.START);
        return t;
    }

    TextView oneLine(TextView t) { t.setMaxLines(1); t.setEllipsize(TextUtils.TruncateAt.END); return t; }

    // Click, plus a small lift while the controller points at it
    void tap(View v, Runnable r) {
        v.setOnClickListener(x -> r.run());
        v.setOnHoverListener((x, e) -> {
            boolean out = e.getAction() == MotionEvent.ACTION_HOVER_EXIT;
            if (out || e.getAction() == MotionEvent.ACTION_HOVER_ENTER)
                x.animate().scaleX(out ? 1f : 1.03f).scaleY(out ? 1f : 1.03f).setDuration(120).start();
            return false;
        });
    }

    LinearLayout row() {
        LinearLayout r = new LinearLayout(this);
        r.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        return r;
    }

    LinearLayout column() {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        return c;
    }

    GradientDrawable round(int color, int radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(radiusDp));
        return g;
    }

    void clip(View v, int radiusDp) {
        v.setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View view, Outline o) {
                o.setRoundRect(0, 0, view.getWidth(), view.getHeight(), dp(radiusDp));
            }
        });
        v.setClipToOutline(true);
    }

    // Draws the round face (avatar) or the magnifying glass.
    static class Glyph extends Drawable {
        final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        final boolean face;
        Glyph(boolean face) { this.face = face; }
        @Override public void draw(Canvas c) {
            Rect b = getBounds();
            float s = b.width(), x = b.left, y = b.top;
            if (face) {
                p.setStyle(Paint.Style.FILL);
                p.setColor(NAVY);
                c.drawCircle(x + s / 2, y + s / 2, s / 2, p);
                p.setColor(Color.WHITE);
                c.drawCircle(x+s*0.5f, y+s*0.35f, s*0.145f, p);
                c.drawRoundRect(x+s*0.245f, y+s*0.53f, x+s*0.755f, y+s*0.82f, s*0.14f, s*0.14f, p);
            } else {
                p.setColor(Color.WHITE);
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(s * 0.13f);
                p.setStrokeCap(Paint.Cap.ROUND);
                c.drawCircle(x + s * 0.42f, y + s * 0.42f, s * 0.33f, p);
                c.drawLine(x + s * 0.67f, y + s * 0.67f, x + s * 0.92f, y + s * 0.92f, p);
            }
        }
        @Override public void setAlpha(int a) { p.setAlpha(a); }
        @Override public void setColorFilter(ColorFilter f) { p.setColorFilter(f); }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_LONG).show(); }

    int gutter() { return narrow() ? 16 : 28; }

    boolean narrow() { return getResources().getConfiguration().screenWidthDp < 700; }

    int dp(float v) { return (int) (v * getResources().getDisplayMetrics().density + 0.5f); }

    int installedVersion(String pkg) {
        try {
            PackageInfo pi = getPackageManager().getPackageInfo(pkg, 0);
            return (int) pi.getLongVersionCode();
        } catch (PackageManager.NameNotFoundException e) { return -1; }
    }

    // ---------- networking ----------

    // Wide art fills the frame. An app with only a logo gets the logo over a blurred copy of itself.
    void loadArt(JSONObject a, ImageView into) {
        String url = a.optString("banner_url");
        JSONArray shots = a.optJSONArray("screenshots");
        if (url.isEmpty() && shots != null) url = shots.optString(0);
        into.setScaleType(ImageView.ScaleType.CENTER_CROP);
        if (url.isEmpty()) loadImage(a.optString("icon_url"), into, true);
        else loadImage(url, into, false);
    }

    void loadImage(String url, ImageView into, boolean blurFill) {
        final boolean accountIcon = url != null && url.matches(java.util.regex.Pattern.quote(ACCOUNT_ORIGIN + "/game-icon/") + "[a-f0-9]{32}");
        final String iconCookie = accountIcon ? CookieManager.getInstance().getCookie(ACCOUNT_ORIGIN) : null;
        final String accountName = signedIn == null ? "" : signedIn.optString("username");
        String key = (blurFill ? "blur:" : "") + url + (accountIcon ? "#"+accountName : "");
        into.setTag(key); // the banner reuses its view, so ignore images that arrive late
        if (url == null || url.isEmpty()) return;
        Bitmap cached = imageCache.get(key);
        if (cached != null) { into.setImageBitmap(cached); return; }
        net.execute(() -> {
            try {
                HttpURLConnection connection = open(url);
                if (accountIcon) {
                    connection.setInstanceFollowRedirects(false);
                    if (iconCookie != null) connection.setRequestProperty("Cookie", iconCookie);
                }
                try (InputStream in = connection.getInputStream()) {
                Bitmap raw = BitmapFactory.decodeStream(in);
                if (raw == null) return;
                Bitmap bm = blurFill ? logoOnBlur(raw) : raw;
                ui.post(() -> {
                    if (accountIcon && !accountName.equals(signedIn == null ? "" : signedIn.optString("username"))) return;
                    imageCache.put(key, bm); if (key.equals(into.getTag())) into.setImageBitmap(bm);
                });
                } finally { connection.disconnect(); }
            } catch (Exception ignored) {}
        });
    }

    static Bitmap logoOnBlur(Bitmap logo) {
        int w = 960, h = 540;
        Paint smooth = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
        // Shrink the middle of the logo to a few pixels, then grow it in steps: a cheap, soft blur
        int cw = logo.getWidth(), ch = Math.max(1, Math.min(logo.getHeight(), cw * h / w));
        Bitmap b = Bitmap.createBitmap(logo, 0, (logo.getHeight() - ch) / 2, cw, ch);
        while (b.getWidth() > 30) b = Bitmap.createScaledBitmap(b, Math.max(15, b.getWidth() / 2), Math.max(8, b.getHeight() / 2), true);
        while (b.getWidth() < w / 2) b = Bitmap.createScaledBitmap(b, b.getWidth() * 2, b.getHeight() * 2, true);
        Bitmap out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(out);
        c.drawColor(CARD);
        c.drawBitmap(b, null, new Rect(0, 0, w, h), smooth);
        c.drawColor(Color.argb(70, 0, 0, 0)); // so the logo stands out
        float size = h * 0.72f, scale = size / Math.max(logo.getWidth(), logo.getHeight());
        float lw = logo.getWidth() * scale, lh = logo.getHeight() * scale;
        RectF r = new RectF((w - lw) / 2, (h - lh) / 2, (w + lw) / 2, (h + lh) / 2);
        Path round = new Path();
        round.addRoundRect(r, 56, 56, Path.Direction.CW);
        c.clipPath(round);
        c.drawBitmap(logo, null, r, smooth);
        return out;
    }

    static HttpURLConnection open(String u) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(u).openConnection();
        c.setInstanceFollowRedirects(true);
        c.setConnectTimeout(15000); c.setReadTimeout(30000);
        c.setRequestProperty("User-Agent", "Metalud");
        return c;
    }

    static String readUrl(String u) throws IOException {
        HttpURLConnection c = open(u);
        if (c.getResponseCode() != 200) throw new IOException("HTTP " + c.getResponseCode());
        try (BufferedReader r = new BufferedReader(new InputStreamReader(c.getInputStream()))) {
            StringBuilder sb = new StringBuilder(); String l;
            while ((l = r.readLine()) != null) sb.append(l).append('\n');
            return sb.toString();
        }
    }
}


