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
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.*;
import android.webkit.CookieManager;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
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
    static final String ACCOUNT_ORIGIN = "https://metalud-accounts.connorcross212.workers.dev";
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

    final ExecutorService net = Executors.newFixedThreadPool(4);
    final Handler ui = new Handler(Looper.getMainLooper());
    final Map<String, Bitmap> imageCache = new HashMap<>();
    final Map<String, String> progress = new HashMap<>(); // package -> "42%" while downloading
    final List<Runnable> liveLabels = new ArrayList<>();  // refresh button text without redrawing the page

    List<JSONObject> apps = new ArrayList<>();
    boolean loaded = false, failed = false;
    boolean selfUpdateStarted = false;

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

    // ---------- lifecycle ----------

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BG);
        root = new FrameLayout(this);
        root.setBackgroundColor(BG);
        setContentView(root);
        build();
        offerOldStoreRemoval();
    }

    // Metalud replaced an app with a different package name, so Android keeps both. Offer once to remove it.
    void offerOldStoreRemoval() {
        SharedPreferences prefs = getPreferences(MODE_PRIVATE);
        if (installedVersion(OLD_STORE) < 0 || prefs.getBoolean("old_store_asked", false)) return;
        new AlertDialog.Builder(this)
            .setTitle("Remove the old store?")
            .setMessage("You're on the new Metalud now. The old Quest Store app isn't needed any more.")
            .setPositiveButton("Remove", (d, w) -> startActivity(new Intent(Intent.ACTION_DELETE, Uri.parse("package:" + OLD_STORE))))
            .setNegativeButton("Keep it", null)
            .setOnDismissListener(d -> prefs.edit().putBoolean("old_store_asked", true).apply())
            .show();
    }

    @Override protected void onResume() { super.onResume(); render(true); load(); }

    @Override protected void onPause() { super.onPause(); stopHero(); }

    @Override protected void onDestroy() {
        ui.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    // The window was resized: lay everything out again for the new width.
    @Override public void onConfigurationChanged(Configuration c) { super.onConfigurationChanged(c); build(); }

    @Override public void onBackPressed() {
        if (detail != null) { detail = null; render(false); }
        else if (!query.isEmpty()) search.setText("");
        else if (genre != null) { genre = null; render(false); }
        else if (!page.equals("home")) go("home");
        else super.onBackPressed();
    }

    void load() {
        net.execute(() -> {
            try {
                JSONObject cat = new JSONObject(readUrl(CATALOG_URL + "?t=" + System.currentTimeMillis()));
                List<JSONObject> list = new ArrayList<>();
                JSONArray a = cat.optJSONArray("apps");
                JSONObject self = null; // Metalud's own entry: not shown, only used to update itself
                for (int i = 0; a != null && i < a.length(); i++) {
                    JSONObject o = a.optJSONObject(i);
                    if (o == null) continue;
                    if (getPackageName().equals(o.optString("package"))) self = o; else list.add(o);
                }
                final JSONObject store = self;
                ui.post(() -> {
                    apps = list; loaded = true; failed = false;
                    render(true);
                    if (store != null) maybeSelfUpdate(store);
                });
            } catch (Exception e) {
                ui.post(() -> {
                    failed = true;
                    if (loaded) toast("Can't reach the store. Check your Wi-Fi.");
                    render(true);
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
        View avatar = new View(this);
        avatar.setBackground(new Glyph(true));
        avatar.setContentDescription("Metalud account");
        tap(avatar, this::openAccount);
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
    // remain in the HTTPS page; the fallback keyboard only sends key presses.
    boolean isAccountUrl(Uri url) {
        return url != null && "https".equalsIgnoreCase(url.getScheme())
            && "metalud-accounts.connorcross212.workers.dev".equalsIgnoreCase(url.getHost())
            && (url.getPort() == -1 || url.getPort() == 443);
    }

    void openAccount() {
        try {
            final WebView account = new WebView(this);
            WebSettings settings = account.getSettings();
            // Only our locked-down account origin can load here. JavaScript is
            // needed for the local keyboard fallback; no Java bridge is exposed.
            settings.setJavaScriptEnabled(true);
            settings.setAllowFileAccess(false);
            settings.setAllowContentAccess(false);
            settings.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
            settings.setDomStorageEnabled(false);
            CookieManager.getInstance().setAcceptCookie(true);
            CookieManager.getInstance().setAcceptThirdPartyCookies(account, false);
            account.setBackgroundColor(BG);
            account.setFocusable(true);
            account.setFocusableInTouchMode(true);

            // Use a non-floating, full-window dialog so Quest can focus the
            // WebView and the Android input method can resize its content.
            final Dialog dialog = new Dialog(this, android.R.style.Theme_Material_NoActionBar);
            LinearLayout panel = column();
            panel.setBackgroundColor(BG);
            LinearLayout header = row();
            header.setPadding(dp(12), dp(6), dp(12), dp(6));
            TextView back = keyboardButton("‹ Back to store");
            header.addView(back, new LinearLayout.LayoutParams(-2, dp(44)));
            tap(back, dialog::dismiss);
            TextView title = text("Metalud account", 19, TEXT, true);
            title.setGravity(Gravity.CENTER);
            header.addView(title, new LinearLayout.LayoutParams(0, dp(44), 1));
            TextView toggle = keyboardButton("Hide keyboard");
            header.addView(toggle, new LinearLayout.LayoutParams(-2, dp(44)));
            panel.addView(header, new LinearLayout.LayoutParams(-1, -2));
            panel.addView(account, new LinearLayout.LayoutParams(-1, 0, 1));

            // Quest's system IME is not available on every sideloaded build.
            // Provide a controller-clickable keyboard that needs no system IME.
            LinearLayout keys = column();
            keys.setPadding(dp(12), dp(3), dp(12), dp(6));
            keys.setBackgroundColor(DARK);
            panel.addView(keys, new LinearLayout.LayoutParams(-1, -2));
            boolean[] wanted = {true};
            boolean[] hasForm = {false};
            boolean[] systemIme = {false};
            boolean[] shift = {false};
            boolean[] symbols = {false};
            Runnable refresh = () -> {
                keys.setVisibility(hasForm[0] && wanted[0] && !systemIme[0] ? View.VISIBLE : View.GONE);
                toggle.setVisibility(hasForm[0] ? View.VISIBLE : View.INVISIBLE);
                toggle.setText(wanted[0] ? "Hide keyboard" : "Show keyboard");
            };
            tap(toggle, () -> { wanted[0] = !wanted[0]; refresh.run(); });
            fillAccountKeyboard(keys, account, shift, symbols);
            refresh.run();

            if (android.os.Build.VERSION.SDK_INT >= 30) {
                panel.setOnApplyWindowInsetsListener((v, insets) -> {
                    systemIme[0] = insets.isVisible(WindowInsets.Type.ime());
                    refresh.run();
                    return insets;
                });
            }

            account.setWebViewClient(new WebViewClient() {
                @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                    Uri url = request.getUrl();
                    if (isAccountUrl(url)) return false;
                    if ("https".equalsIgnoreCase(url.getScheme())
                            && "conconc-rah.github.io".equalsIgnoreCase(url.getHost())
                            && "/Metalud/".equals(url.getPath())) {
                        dialog.dismiss();
                    }
                    return true;
                }

                @Override public void onPageFinished(WebView view, String url) {
                    if (!isAccountUrl(Uri.parse(url))) return;
                    view.evaluateJavascript(
                        "(function(){return location.origin===" + JSONObject.quote(ACCOUNT_ORIGIN)
                        + "&&!!document.querySelector('input[name=username]')})()",
                        result -> {
                            if (!dialog.isShowing() || !url.equals(view.getUrl())) return;
                            hasForm[0] = "true".equals(result);
                            wanted[0] = true;
                            refresh.run();
                        });
                }
            });
            dialog.setContentView(panel);
            dialog.setOnDismissListener(d -> {
                account.stopLoading();
                panel.removeView(account);
                account.destroy();
            });
            dialog.show();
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
            account.loadUrl(ACCOUNT_URL);
        } catch (Exception unavailable) {
            // If a headset has no Android WebView, use its system browser.
            try {
                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(ACCOUNT_URL)));
            } catch (Exception noBrowser) {
                toast("Open " + ACCOUNT_URL + " in your Quest browser.");
            }
        }
    }

    TextView keyboardButton(String label) {
        TextView button = text(label, 15, TEXT, true);
        button.setGravity(Gravity.CENTER);
        button.setPadding(dp(5), dp(2), dp(5), dp(2));
        button.setBackground(round(CARD, 8));
        // Keep the text input focused when clicking keys with a controller.
        button.setFocusable(false);
        button.setFocusableInTouchMode(false);
        return button;
    }

    void addKeyboardKey(LinearLayout line, String label, float weight, Runnable action) {
        TextView key = keyboardButton(label);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(37), weight);
        lp.setMargins(dp(2), dp(2), dp(2), dp(2));
        line.addView(key, lp);
        tap(key, action);
    }

    void fillAccountKeyboard(LinearLayout keys, WebView account, boolean[] shift, boolean[] symbols) {
        keys.removeAllViews();
        String[] rows = symbols[0]
            ? new String[]{"1234567890", "!@#$%^&*()", "-_=+[]{}|", ";:'\",.<>/?\\`~"}
            : new String[]{"1234567890", "qwertyuiop", "asdfghjkl", "zxcvbnm"};
        for (String characters : rows) {
            LinearLayout line = row();
            for (int i = 0; i < characters.length(); i++) {
                String character = characters.substring(i, i+1);
                String key = shift[0] && !symbols[0] ? character.toUpperCase(Locale.ROOT) : character;
                addKeyboardKey(line, key, 1, () -> accountKey(account, key));
            }
            keys.addView(line, new LinearLayout.LayoutParams(-1, -2));
        }
        LinearLayout controls = row();
        addKeyboardKey(controls, shift[0] ? "ABC ↑" : "⇧ Shift", 1.5f, () -> {
            shift[0] = !shift[0]; symbols[0] = false;
            fillAccountKeyboard(keys, account, shift, symbols);
        });
        addKeyboardKey(controls, symbols[0] ? "ABC" : "!#?", 1.3f, () -> {
            symbols[0] = !symbols[0];
            fillAccountKeyboard(keys, account, shift, symbols);
        });
        addKeyboardKey(controls, "_", 1, () -> accountKey(account, "_"));
        addKeyboardKey(controls, "Space", 3, () -> accountKey(account, " "));
        addKeyboardKey(controls, "⌫", 1.4f, () -> accountKey(account, "BACKSPACE"));
        addKeyboardKey(controls, "Next field", 1.8f, () -> accountKey(account, "NEXT"));
        keys.addView(controls, new LinearLayout.LayoutParams(-1, -2));
    }

    void accountKey(WebView account, String key) {
        String url = account.getUrl();
        if (url == null || !isAccountUrl(Uri.parse(url))) return;
        // No password or username is returned to Android or logged. Only edit
        // one of the two known input elements on our first-party account page.
        account.evaluateJavascript("(function(k){if(location.origin!==" + JSONObject.quote(ACCOUNT_ORIGIN)
            + ")return;var u=document.querySelector('input[name=username]'),p=document.querySelector('input[name=password]');"
            + "if(!u||!p)return;var e=document.activeElement;if(e!==u&&e!==p)e=u;"
            + "if(k==='NEXT'){(e===u?p:u).focus();return;}e.focus();"
            + "var a=e.selectionStart,b=e.selectionEnd;if(a===null||b===null)return;"
            + "if(k==='BACKSPACE'){if(a===b)a=Math.max(0,a-1);e.setRangeText('',a,b,'end');}"
            + "else{if(e===u&&!/^[A-Za-z0-9_]$/.test(k))return;"
            + "if(e.maxLength>=0&&e.value.length-(b-a)+k.length>e.maxLength)return;"
            + "e.setRangeText(k,a,b,'end');}e.dispatchEvent(new Event('input',{bubbles:true}));"
            + "})(" + JSONObject.quote(key) + ")", null);
    }

    void go(String p) {
        page = p; genre = null; detail = null;
        if (!query.isEmpty()) search.setText(""); // also redraws
        else render(false);
    }

    void open(JSONObject a) { detail = a; render(false); }

    // ---------- pages ----------

    void render(boolean keepScroll) {
        int y = keepScroll ? scroll.getScrollY() : 0;
        stopHero();
        liveLabels.clear();
        content.removeAllViews();

        tabs.removeAllViews();
        tabs.addView(tab("Home", "home"));
        tabs.addView(tab("Games", "game"));
        tabs.addView(tab("Apps", "app"));
        tabs.addView(tab("Library", "library"));

        if (detail != null) renderDetail(detail);
        else if (!query.isEmpty()) renderSearch();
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
            title = "Library"; empty = "Nothing installed from Metalud yet";
            for (JSONObject a : apps) if (needsUpdate(a)) shown.add(a);
            for (JSONObject a : apps) if (installedVersion(a.optString("package")) >= 0 && !needsUpdate(a)) shown.add(a);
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
        col.addView(text(a.optString("name"), 30, TEXT, true));
        if (!a.optString("developer").isEmpty()) col.addView(text(a.optString("developer"), 16, TEXT2, false));
        TextView m = text(meta(a) + (a.optString("version_name").isEmpty() ? "" : " • Version " + a.optString("version_name")), 15, TEXT2, false);
        m.setPadding(0, dp(6), 0, dp(20));
        col.addView(m);
        col.addView(actionButton(a), new LinearLayout.LayoutParams(-2, -2));
        head.addView(col, narrow() ? new LinearLayout.LayoutParams(-1, -2) : new LinearLayout.LayoutParams(0, -2, 1));
        top.addView(head);
        content.addView(top);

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
        desc.setLineSpacing(0, 1.3f);
        desc.setPadding(dp(gutter()), 0, dp(gutter()), 0);
        content.addView(desc);
    }

    // ---------- install button ----------

    boolean needsUpdate(JSONObject a) {
        int have = installedVersion(a.optString("package"));
        return have >= 0 && have < a.optInt("version_code", 0);
    }

    String stateLabel(JSONObject a) {
        String pkg = a.optString("package");
        if (progress.containsKey(pkg)) return progress.get(pkg);
        if (installedVersion(pkg) < 0) return "Free";
        return needsUpdate(a) ? "Update available" : "Installed";
    }

    View actionButton(JSONObject a) {
        String pkg = a.optString("package");
        TextView b = pill("");
        b.setTextSize(17);
        b.setPadding(dp(44), dp(13), dp(44), dp(13));
        live(() -> b.setText(progress.containsKey(pkg) ? progress.get(pkg)
            : installedVersion(pkg) < 0 ? "Install" : needsUpdate(a) ? "Update" : "Open"));
        tap(b, () -> {
            if (progress.containsKey(pkg)) return;
            if (installedVersion(pkg) >= 0 && !needsUpdate(a)) {
                Intent li = getPackageManager().getLaunchIntentForPackage(pkg);
                if (li != null) startActivity(li);
                else toast("Launch it from your Quest library (Unknown Sources)");
            } else if (!getPackageManager().canRequestPackageInstalls()) askInstallPermission();
            else download(pkg, a.optString("apk_url"));
        });
        return b;
    }

    void askInstallPermission() {
        toast("Allow Metalud to install apps, then come back");
        startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + getPackageName())));
    }

    // Run now, and again whenever download progress changes.
    void live(Runnable r) { liveLabels.add(r); r.run(); }

    void setProgress(String pkg, String p) {
        if (p == null) progress.remove(pkg); else progress.put(pkg, p);
        for (Runnable r : liveLabels) r.run();
    }

    void download(String pkg, String url) {
        setProgress(pkg, "Starting...");
        net.execute(() -> {
            try {
                PackageInstaller pi = getPackageManager().getPackageInstaller();
                PackageInstaller.SessionParams p = new PackageInstaller.SessionParams(
                    PackageInstaller.SessionParams.MODE_FULL_INSTALL);
                p.setAppPackageName(pkg);
                int id = pi.createSession(p);
                try (PackageInstaller.Session s = pi.openSession(id)) {
                    HttpURLConnection c = open(url);
                    long total = c.getContentLengthLong();
                    CountingStream in = new CountingStream(c.getInputStream(), total, pkg);
                    if (url.toLowerCase(Locale.US).endsWith(".xapk")) {
                        installXapk(s, pkg, in);
                    } else {
                        try (OutputStream out = s.openWrite("app.apk", 0, total > 0 ? total : -1)) {
                            copy(in, out);
                            s.fsync(out);
                        }
                    }
                    in.close();
                    ui.post(() -> setProgress(pkg, "Installing..."));
                    Intent cb = new Intent(this, InstallReceiver.class).putExtra("pkg", pkg);
                    PendingIntent pend = PendingIntent.getBroadcast(this, id, cb,
                        PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_MUTABLE);
                    s.commit(pend.getIntentSender());
                }
                // Clear the "Installing..." label after a while; onResume refreshes the real state.
                ui.postDelayed(() -> { setProgress(pkg, null); render(true); }, 15000);
            } catch (Exception e) {
                ui.post(() -> {
                    setProgress(pkg, null);
                    toast("Download failed: " + e.getMessage());
                });
            }
        });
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
        String type = a.optString("category", "game").equals("app") ? "Apps" : "Games";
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
                p.setColor(Color.rgb(20, 30, 255));
                c.drawCircle(x + s / 2, y + s / 2, s / 2, p);
                for (float ex : new float[]{0.33f, 0.67f}) {
                    p.setColor(Color.WHITE);
                    c.drawCircle(x + s * ex, y + s * 0.47f, s * 0.13f, p);
                    p.setColor(Color.BLACK);
                    c.drawCircle(x + s * ex, y + s * 0.47f, s * 0.065f, p);
                }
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
        String key = (blurFill ? "blur:" : "") + url;
        into.setTag(key); // the banner reuses its view, so ignore images that arrive late
        if (url == null || url.isEmpty()) return;
        Bitmap cached = imageCache.get(key);
        if (cached != null) { into.setImageBitmap(cached); return; }
        net.execute(() -> {
            try (InputStream in = open(url).getInputStream()) {
                Bitmap raw = BitmapFactory.decodeStream(in);
                if (raw == null) return;
                Bitmap bm = blurFill ? logoOnBlur(raw) : raw;
                ui.post(() -> { imageCache.put(key, bm); if (key.equals(into.getTag())) into.setImageBitmap(bm); });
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
