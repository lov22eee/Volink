package com.volink.app;

import android.annotation.SuppressLint;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.os.Message;
import android.view.View;
import android.webkit.JsResult;
import android.webkit.WebChromeClient;
import android.widget.FrameLayout;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.webkit.CookieManager;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.Set;
import org.json.JSONObject;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import org.json.JSONTokener;

/**
 * The lab's in-app browser for 1365 (see LabPlugin). Only https pages load here; anything else opens outside the app.
 * "이 화면 가져오기" returns the page's visible text (at most 100,000 characters). The 1365 login cookies are removed when the
 * screen closes, so nothing of the session stays in the app.
 */
public class LabActivity extends AppCompatActivity {
    private static final int MAX = 100_000;
    private WebView web;
    private TextView where;
    private TextView guide;
    private Button take;
    private String stepScript;
    private int lastStep = 0;
    private Button close;
    /** Pages taken in this visit (one 실적 page, one 신청 현황 page, others added); the window stays open until 완료. */
    private final ArrayList<String> pages = new ArrayList<>();
    private int summaryAt = -1, applicationsAt = -1;
    private String host = "";
    /** S = 봉사참여 실적, A = 신청 현황: the one page this visit is for; taking it returns to the app at once. */
    private String target = "";
    /** The 1365 page asked for; after logging in (or on the other page) the app goes there once by itself. */
    private String targetUrl = "";
    private boolean jumped = false;

    /** A login page (password box) was seen; once it is gone the person is taken as logged in. */
    private boolean sawLogin = false, loggedIn = false;
    /** 로그인 유지 (week 7): keep the 1365 cookies on close; hadLogin = cookies were there when the window opened. */
    private boolean keep = false, hadLogin = false;

    private String stepCall(String text) {
        // Only a password box the person can see counts (1365 pages keep a hidden login form, 2026-11-06).
        // 2026-11-12: a box with no size, or under a hidden / see-through layer, is not shown either (the 활동인증형 tab said
        // ‘로그인이 풀렸어요’ while logged in).
        return "(function(t,pw,ds,da,full,was,tg){" + stepScript + "})(" + text + ",Array.prototype.some.call(document.querySelectorAll('input[type=password]'),function(e){"
                + "if(e.offsetParent===null)return false;var r=e.getBoundingClientRect();if(r.width<4||r.height<4)return false;"
                + "for(var n=e;n&&n.nodeType===1;n=n.parentElement){var c=getComputedStyle(n);if(c.visibility==='hidden'||c.display==='none'||parseFloat(c.opacity)===0)return false;}"
                + "return true;}),"
                + (summaryAt >= 0) + "," + (applicationsAt >= 0)
                + ",(document.body?String(document.body.textContent||'').slice(0,60000):'')," + loggedIn + ",'" + target + "')";
    }
    private final Handler timer = new Handler(Looper.getMainLooper());
    /** Every 1.5s: run the app's step script on the page and show its line (① 로그인 … ④ 이 화면 가져오기). */
    private final Runnable checkStep = new Runnable() {
        @Override public void run() {
            // 정보 확인 (2026-11-19): while the 1365 member page is being read behind the cover, the step guide waits.
            if (verifying || held) { timer.postDelayed(this, 1500); return; }
            // 2026-11-30 (기기 확인): a kept login whose 1365 session had ended showed the gauge at 10% forever — the 실적 page
            // came with no list and no login box, so nothing said "logged out". Under the cover with nothing being read
            // for 15 seconds → the cookies go and the 1365 login shows; the same again after that login → said so.
            if ("S".equals(target) && covered() && !harvestStarted && !harvesting && !otherAsked && !watchArmed) { watchArmed = true; timer.removeCallbacks(loginWatch); timer.postDelayed(loginWatch, 15000); }
            if (web != null && stepScript != null && !stepScript.isEmpty()) {
                String js = "(function(){try{return " + stepCall("document.body?document.body.innerText.slice(0,20000):''") + ";}catch(e){return '';}})()";
                web.evaluateJavascript(js, value -> {
                    String out;
                    try { Object parsed = new JSONTokener(value).nextValue(); out = parsed == null ? "" : parsed.toString(); } catch (Exception e) { out = ""; }
                    if (out.length() > 3 && out.charAt(2) == '|') {
                        int step = out.charAt(0) - '0';
                        // Left the login page (no password box any more) → logged in, so the guide moves on to ②.
                        // Only the password-box line mentions 간편인증. After it, the first page without the box = logged in.
                        if (out.contains("간편인증")) {
                            sawLogin = true;
                            if (trusted) { trusted = false; verified = false; } // a new login: checked for real after it
                            // The 1365 login (again): the person's turn, so the 1365 page shows.
                            if (covered()) {
                                harvesting = false; harvestStarted = false; jumped = false; loggedIn = false;
                                uncover(hadLogin ? "1365 로그인 시간이 끝났어요 · 한 번만 다시 로그인해 주세요" : "로그인이 풀렸어요 · 다시 로그인하면 이어서 가져와요");
                            }
                        }
                        else if (sawLogin && !loggedIn) { loggedIn = true; lastStep = 0; return; }
                        if (step == 1) jumped = false; // on the login page: once logged in, go to the page again
                        if ((step == 2 || step == 3) && needVerify()) { startVerify(); return; }
                        if ((step == 2 || step == 3) && !jumped && !targetUrl.isEmpty() && !targetUrl.equals(web.getUrl())) { jumped = true; web.loadUrl(targetUrl); if (both) { coverLoading("1365에서 가져오는 중이에요"); setGoal(10, 30); } }
                        showStep(step, out.substring(3));
                        updateTake();
                        maybeStartHarvest();
                    }
                });
            }
            timer.postDelayed(this, 1500);
        }
    };

    private static final int BLUE = Color.parseColor("#2B5AA8"), GREEN = Color.parseColor("#2E7D5B"), INK = Color.parseColor("#1F2A24");
    private TextView badge, stepLabel;
    private LinearLayout card;
    private final View[] bars = new View[4];

    /** Rounded fill (and optional line) for the plain views below. */
    private GradientDrawable round(int fill, int radiusDp) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(fill);
        shape.setCornerRadius(dp(radiusDp));
        return shape;
    }

    private void showStep(int step, String line) {
        // The script's lines start with ① … ④; the badge shows the number, so it is taken off the line.
        if (!line.isEmpty() && "①②③④".indexOf(line.charAt(0)) >= 0) line = line.substring(1).trim();
        guide.setText(line);
        if (step == lastStep) return;
        lastStep = step;
        boolean ready = step == 4, finished = step == 5;
        int tone = ready || finished ? GREEN : BLUE;
        card.setBackground(round(Color.parseColor(ready || finished ? "#E8F5EE" : "#EEF3FB"), 16));
        badge.setBackground(round(tone, 15));
        badge.setText(finished ? "✓" : String.valueOf(Math.max(1, step)));
        stepLabel.setText(finished ? "가져오기 완료" : Math.max(1, step) + " / 4 단계");
        stepLabel.setTextColor(tone);
        for (int i = 0; i < bars.length; i++) bars[i].setBackground(round(i < Math.min(step, 4) ? tone : Color.parseColor(ready || finished ? "#CFE6DA" : "#D5DEEC"), 2));

    }

    private int dp(int value) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, getResources().getDisplayMetrics());
    }

    /** Pretendard like the app's screens (2026-11-08): res/font, a 500 and a 700 cut of the bundled variable font. */
    private Typeface regular, bold;
    private Typeface face(boolean strong) {
        if (regular == null) {
            try { regular = androidx.core.content.res.ResourcesCompat.getFont(this, R.font.pretendard_medium); } catch (Exception e) { regular = Typeface.DEFAULT; }
            try { bold = androidx.core.content.res.ResourcesCompat.getFont(this, R.font.pretendard_bold); } catch (Exception e) { bold = Typeface.DEFAULT_BOLD; }
            if (regular == null) regular = Typeface.DEFAULT;
            if (bold == null) bold = Typeface.DEFAULT_BOLD;
        }
        return strong ? bold : regular;
    }

    private TextView text(String value, float size, int color, boolean strong) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(size);
        view.setTextColor(color);
        view.setTypeface(face(strong));
        return view;
    }

    private View line() {
        View view = new View(this);
        view.setBackgroundColor(Color.parseColor("#E6EBE7"));
        return view;
    }

    /** 1365 origins opened in this visit, for clearing their web storage on close. */
    private final Set<String> visited = new LinkedHashSet<>();

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        // The 1365 login is typed here: no screenshots, screen recording or recent-apps preview of this screen.
        // No screenshots or screen recording of the 1365 window (password, own record). Only the 녹화용 test APK
        // (-PvolinkRecord=true, for a backup demo video) leaves it off.
        if (!BuildConfig.ALLOW_CAPTURE) getWindow().setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE);
        getWindow().setStatusBarColor(Color.WHITE);
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.WHITE);
        // Edge to edge (Android 15+): keep the header and the button clear of the status and navigation bars.
        ViewCompat.setOnApplyWindowInsetsListener(root, (view, insets) -> {
            Insets edge = insets.getInsets(WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.ime());
            view.setPadding(0, edge.top, 0, edge.bottom);
            return WindowInsetsCompat.CONSUMED;
        });
        LinearLayout.LayoutParams wide = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);

        // Header: ✕ · 1365 연결 (host) · 완료 (n)
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(4), dp(6), dp(14), dp(6));
        close = new Button(this);
        close.setText("✕");
        close.setTextSize(20);
        close.setTextColor(INK);
        close.setBackgroundColor(Color.TRANSPARENT);
        close.setContentDescription("닫기");
        close.setOnClickListener(v -> done());
        LinearLayout titles = new LinearLayout(this);
        titles.setOrientation(LinearLayout.VERTICAL);
        titles.addView(text("1365 연결", 16, INK, true));
        where = text("www.1365.go.kr", 11.5f, Color.parseColor("#7A867F"), false);
        titles.addView(where);
        header.addView(close, new LinearLayout.LayoutParams(dp(48), dp(48)));
        header.addView(titles, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        // Guide card: step badge, "2 / 4 단계", the line, four bars.
        card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(14), dp(12), dp(14), dp(12));
        card.setBackground(round(Color.parseColor("#EEF3FB"), 16));
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        badge = text("1", 14, Color.WHITE, true);
        badge.setGravity(Gravity.CENTER);
        badge.setBackground(round(BLUE, 15));
        LinearLayout words = new LinearLayout(this);
        words.setOrientation(LinearLayout.VERTICAL);
        words.setPadding(dp(12), 0, 0, 0);
        stepLabel = text("1 / 4 단계", 11.5f, BLUE, true);
        guide = text("", 14.5f, INK, true);
        guide.setLineSpacing(dp(2), 1f);
        String guideText = getIntent().getStringExtra("guide");
        stepScript = getIntent().getStringExtra("step");
        String wanted = getIntent().getStringExtra("target");
        target = "S".equals(wanted) || "A".equals(wanted) || "P".equals(wanted) ? wanted : "";
        guide.setText(guideText == null ? "" : guideText);
        words.addView(stepLabel);
        words.addView(guide);
        row.addView(badge, new LinearLayout.LayoutParams(dp(30), dp(30)));
        row.addView(words, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        LinearLayout progress = new LinearLayout(this);
        progress.setOrientation(LinearLayout.HORIZONTAL);
        progress.setPadding(0, dp(10), 0, 0);
        for (int i = 0; i < bars.length; i++) {
            bars[i] = new View(this);
            bars[i].setBackground(round(i == 0 ? BLUE : Color.parseColor("#D5DEEC"), 2));
            LinearLayout.LayoutParams part = new LinearLayout.LayoutParams(0, dp(4), 1f);
            if (i > 0) part.leftMargin = dp(4);
            progress.addView(bars[i], part);
        }
        card.addView(row);
        card.addView(progress);
        LinearLayout.LayoutParams cardAt = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cardAt.setMargins(dp(12), 0, dp(12), dp(10));

        web = new WebView(this);
        setUp(web);
        web.setWebViewClient(new Guard(true));
        // 간편인증 (2026-11-07): the auth window is a popup that tells 1365 and closes itself. It opens over the 1365 page in
        // its own view (window.opener stays), and closing it shows the 1365 page again.
        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onCreateWindow(WebView view, boolean isDialog, boolean isUserGesture, Message resultMsg) {
                closePopup();
                popup = new WebView(LabActivity.this);
                setUp(popup);
                popup.setWebViewClient(new Guard(false));
                popup.setWebChromeClient(new WebChromeClient() {
                    @Override public void onCloseWindow(WebView window) { closePopup(); }

                    @Override
                    public boolean onJsAlert(WebView view, String url, String message, JsResult result) { return quietAlert(message, result); }
                });
                frame.addView(popup, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
                ((WebView.WebViewTransport) resultMsg.obj).setWebView(popup);
                resultMsg.sendToTarget();
                return true;
            }

            @Override public void onCloseWindow(WebView window) { closePopup(); }

            @Override
            public boolean onJsAlert(WebView view, String url, String message, JsResult result) { return quietAlert(message, result); }
        });

        // Bottom: the button exists only on the 실적 / 신청 현황 page itself (updateTake), green.
        bottom = new LinearLayout(this);
        bottom.setPadding(dp(14), dp(10), dp(14), dp(12));
        take = new Button(this);
        // 2026-11-06 (A안): the button says what it takes; one page per visit, so no 완료 button.
        take.setText(takeLabel());
        take.setTextSize(16);
        take.setTypeface(face(true));
        take.setAllCaps(false);
        take.setStateListAnimator(null);
        take.setBackground(round(GREEN, 14));
        take.setTextColor(Color.WHITE);
        take.setOnClickListener(v -> { if ("P".equals(target) && !jumped && !applied) goToProgram(); else takePage(); });
        bottom.setVisibility(View.GONE);
        bottom.addView(take, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(52)));

        root.addView(header, wide);
        // 2026-11-06: the step card is gone (it guessed wrong too often); the page check still turns the button green
        // and moves to the asked page after logging in.
        root.addView(line(), new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1));
        frame = new FrameLayout(this);
        frame.addView(web, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        progressCard = buildProgressCard();
        FrameLayout.LayoutParams cardPlace = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM);
        cardPlace.setMargins(dp(12), 0, dp(12), dp(12));
        frame.addView(progressCard, cardPlace);
        slim = text("", 13.5f, Color.parseColor("#1E3A8A"), true);
        slim.setPadding(dp(14), dp(11), dp(14), dp(11));
        slim.setVisibility(View.GONE);
        FrameLayout.LayoutParams slimPlace = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM);
        slimPlace.setMargins(dp(12), 0, dp(12), dp(12));
        frame.addView(slim, slimPlace);
        cover = buildCover();
        frame.addView(cover, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        root.addView(frame, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        root.addView(bottom, wide);
        setContentView(root);
        String start = getIntent().getStringExtra("url");
        startUrl = start == null ? LabPlugin.HOME : start;
        String wantName = getIntent().getStringExtra("verifyName"), wantLast4 = getIntent().getStringExtra("verifyLast4");
        verifyName = wantName == null ? "" : wantName.replaceAll("\\s+", "");
        verifyLast4 = wantLast4 == null ? "" : wantLast4.replaceAll("\\D", "");
        trusted = getIntent().getBooleanExtra("verifyTrusted", false);
        targetUrl = start != null && !start.equals(LabPlugin.HOME) ? start : "";
        web.loadUrl(start == null ? LabPlugin.HOME : start);
        timer.postDelayed(checkStep, 1200);
        String other = getIntent().getStringExtra("other");
        otherUrl = other != null && other.startsWith(LabPlugin.HOME + "/") ? other : "";
        // 2026-11-08 (user decision): 1365 가져오기 always takes both — 실적 first, then 신청 현황, with no question between.
        both = "S".equals(target) && !otherUrl.isEmpty();
        try { motion = android.provider.Settings.Global.getFloat(getContentResolver(), android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0f; } catch (Exception ignored) { }
        keep = getIntent().getBooleanExtra("keep", false);
        // 로그인 유지: still logged in from last time → straight to Volink's screen (it goes if 1365 asks for the login again).
        hadLogin = keep && CookieManager.getInstance().hasCookies();
        // 2026-11-30 (기기 확인): kept login + 정보 확인 still to do → "정보를 확인하고 있어요" first; the gauge starts only after
        // "정보를 확인했어요" (coverChecked), not at 8% before the check as before.
        // 2026-11-30 (기기 확인): with 정보 확인 to do, the check itself starts at once (it opens 회원정보 behind the cover and
        // shows the 1365 login if 1365 ended its own session) — a cover alone stayed on "정보를 확인하고 있어요" forever.
        if (both && hadLogin && needVerify() && trusted) { held = true; coverChecking(); timer.postDelayed(this::coverChecked, 900); }
        else if (both && hadLogin) { if (needVerify()) timer.post(this::startVerify); else { coverLoading("1365에서 가져오는 중이에요"); setGoal(8, 30); } }
        else if (both) showSlim("① 1365에 로그인해 주세요 · 로그인하면 실적부터 가져와요", 1, false);
        if ("P".equals(target)) {
            String next = getIntent().getStringExtra("next");
            listUrl = next != null && next.startsWith(LabPlugin.HOME + "/") ? next : "";
            // Login first (the 신청 현황 page asks for it), then the program page (2026-11-08, user decision).
            String program = getIntent().getStringExtra("program");
            targetUrl = program != null && program.startsWith(LabPlugin.HOME + "/") ? program : "";
            progressMain.setOnClickListener(v -> done());
            progressAgain.setOnClickListener(v -> retryRead());
            showSlim("① 1365에 로그인해 주세요", 1, false);
            timer.postDelayed(applyTick, 1500);
        }
    }

    // ---- 1365 신청 반자동 (2026-11-08, target P): the person applies on the 1365 program page themselves; when 1365 says the
    // application is done (an alert or the page's words), the app opens the 신청 현황 page, reads it and returns to Volink.
    // The app never presses 신청 or ticks a consent box.
    private boolean applied = false, applyRead = false;
    /** Ticks in a row without a password box: the login is taken as finished after two (so its redirects can end first). */
    private int clearTicks = 0;
    private String listUrl = "";
    private static final java.util.regex.Pattern APPLIED_WORDS = java.util.regex.Pattern.compile(
            "신청이완료|신청완료되었|신청되었습니다|신청이되었습니다|정상적으로신청|신청이접수|접수되었습니다|이미신청");
    private static boolean appliedText(String text) {
        return text != null && APPLIED_WORDS.matcher(text.replaceAll("\\s+", "")).find();
    }
    private final Runnable applyTick = new Runnable() {
        @Override public void run() {
            if (web == null || !"P".equals(target)) return;
            String js = "(function(){var pw=Array.prototype.some.call(document.querySelectorAll('input[type=password]'),function(e){return e.offsetParent!==null;});"
                    + "var t=document.body?String(document.body.innerText||'').slice(0,20000):'';"
                    + "var h=document.documentElement?String(document.documentElement.innerHTML||'').slice(0,300000):'';var c=document.body?String(document.body.textContent||''):'';return JSON.stringify({pw:pw,len:t.length,out:/로그아웃/.test(c)||/logout/i.test(h)||/님\\s*(환영|안녕)/.test(t),done:/(신청이\\s*완료|신청\\s*되었습니다|정상적으로\\s*신청|신청이\\s*접수)/.test(t)});})()";
            web.evaluateJavascript(js, value -> {
                try {
                    Object parsed = new JSONTokener(value).nextValue();
                    JSONObject page = new JSONObject(parsed == null ? "{}" : parsed.toString());
                    boolean pw = page.optBoolean("pw"), done = page.optBoolean("done");
                    if (pw) { sawLogin = true; jumped = false; clearTicks = 0; } else clearTicks++;
                    // Logged in = the page offers 로그아웃 (or the 신청 현황 list opened), no password box for two ticks, no 간편인증 window open.
                    String at = web.getUrl() == null ? "" : web.getUrl().toLowerCase();
                    if (!pw && !applied && !jumped && !targetUrl.isEmpty() && clearTicks >= 2 && !at.contains("login")
                            && (page.optBoolean("out") || (onApplicationsPage() && page.optInt("len") > 300))) {
                        // to the program page (a 간편인증 window still open is closed first).
                        if (popup != null) closePopup();
                        goToProgram();
                    }
                    updateTake();
                    // Only on the program (after the login step), so nothing on the 신청 현황 page is taken for a new application.
                    if (done && !applied && jumped && !onApplicationsPage()) applyDetected();
                    if (applied && !applyRead && onApplicationsPage() && page.optInt("len") > 100) readApplications();
                } catch (Exception ignored) { }
            });
            if (!applyRead) timer.postDelayed(this, 1500);
        }
    };

    /** 로그인 → 이 봉사 페이지 (by itself after the login, or with the button [로그인했어요 · 이 봉사로 가기]). */
    private void goToProgram() {
        if (jumped || targetUrl.isEmpty() || web == null) return;
        loggedIn = true; jumped = true;
        web.loadUrl(targetUrl);
        updateTake();
        uncover(null);
        applyCard("1365 신청을 도와드릴게요", 1, 30, "");
        // The person's turn again: fold the card to one line so the 신청 page is not covered.
        timer.postDelayed(() -> { if (!applied) showSlim("③ 신청 진행하기", 3, true); }, 2500);
    }

    /** One line at the bottom (the person's turn): ① login (blue) or ③ 신청 진행하기 (orange), with "n / 4". */
    private void showSlim(String line, int step, boolean warm) {
        progressCard.setVisibility(View.GONE);
        slim.setText(both ? line : line + "      " + step + " / 4");
        slim.setTextColor(Color.parseColor(warm ? "#9A4F00" : "#1E3A8A"));
        GradientDrawable bg = round(Color.parseColor(warm ? "#FFF8EF" : "#EEF3FB"), 14);
        bg.setStroke(dp(1), Color.parseColor(warm ? "#F1C99A" : "#B9CBE8"));
        slim.setBackground(bg);
        slim.setVisibility(View.VISIBLE);
    }

    // ---- 1365 가져오기 = 실적 + 신청 현황 (2026-11-08): one card, four steps, gentle motion -------------------------------
    private boolean both = false;
    private int bothStep = -1;
    private final String[] bothSteps = { "로그인", "봉사참여 실적", "신청 현황", "내 활동에 정리하기" };
    private final String[] bothDoing = { "1365에 로그인해 주세요", "봉사참여 실적 읽는 중", "신청 현황 읽는 중", "내 활동에 정리하는 중" };
    private final String[] bothDone = { "로그인했어요", "봉사참여 실적", "신청 현황", "내 활동에 정리했어요" };
    private final String[] bothNote = { "", "", "", "" };
    private android.animation.ObjectAnimator breathing;
    private boolean motion = true;

    /** Steps before {@code current} done (✓ green), {@code current} going (● bold, breathing), the rest waiting (○ grey). */
    private void bothCard(String title, int current, int percent) {
        // Week 7: the 실적+신청 visit uses the cover (Volink's screen over 1365) instead of the card.
        if (both) {
            coverLoading("1365에서 가져오는 중이에요");
            coverStepLines(bothSteps, bothNote, current);
            float next = current <= 0 ? 30 : current == 1 ? 62 : current == 2 ? 88 : 100;
            setGoal(percent, next);
            if (current >= 4) finishing = true;
            return;
        }
        TextView[] lines = { progressPeriod, progressTime, progressActivity, progressExtra };
        boolean first = progressCard.getVisibility() != View.VISIBLE;
        for (int i = 0; i < 4; i++) {
            TextView line = lines[i];
            boolean ok = i < current, now = i == current;
            String note = bothNote[i].isEmpty() ? "" : "   " + bothNote[i];
            line.setVisibility(View.VISIBLE);
            line.setText((ok ? "✓  " + bothDone[i] : now ? "●  " + bothDoing[i] : "○  " + bothSteps[i]) + note);
            line.setTextColor(ok ? GREEN : now ? INK : Color.parseColor("#A3ACA7"));
            line.setTypeface(face(now));
            line.setAlpha(1f);
            // A step that has just finished: a small pop.
            if (ok && i >= bothStep && bothStep >= 0 && i < current && motion) {
                line.setScaleX(1.06f); line.setScaleY(1.06f);
                line.setPivotX(0); line.animate().scaleX(1f).scaleY(1f).setDuration(220).start();
            }
        }
        if (breathing != null) breathing.cancel();
        if (current < 4 && motion) {
            breathing = android.animation.ObjectAnimator.ofFloat(lines[current], "alpha", 1f, 0.55f);
            breathing.setDuration(700);
            breathing.setRepeatMode(android.animation.ValueAnimator.REVERSE);
            breathing.setRepeatCount(android.animation.ValueAnimator.INFINITE);
            breathing.start();
        }
        bothStep = current;
        progressTitle.setText(title);
        progressNote.setText(current < 4 ? "화면을 닫지 말고 잠깐만 기다려 주세요" : "Volink로 돌아가요");
        progressNote.setVisibility(View.VISIBLE);
        progressButtons.setVisibility(View.GONE);
        progressBar.setVisibility(View.VISIBLE);
        progressBar.setIndeterminate(false);
        moveBar(percent);
        slim.setVisibility(View.GONE);
        progressCard.setVisibility(View.VISIBLE);
        if (first && motion) {
            progressCard.setAlpha(0f);
            progressCard.setTranslationY(dp(24));
            progressCard.animate().alpha(1f).translationY(0).setDuration(260).setInterpolator(new android.view.animation.DecelerateInterpolator()).start();
        }
    }

    /** The bar fills smoothly instead of jumping. */
    private void moveBar(int percent) {
        if (!motion) { progressBar.setProgress(percent); return; }
        android.animation.ObjectAnimator fill = android.animation.ObjectAnimator.ofInt(progressBar, "progress", progressBar.getProgress(), percent);
        fill.setDuration(450);
        fill.setInterpolator(new android.view.animation.DecelerateInterpolator());
        fill.start();
    }

    /** The step card (the app's turn): done steps ✓, the current one ●, the rest ○. */
    private void applyCard(String title, int current, int percent, String note) {
        String[] steps = { "로그인", "신청 페이지로 이동", "신청 진행하기", "신청 내역 확인 · 내 활동에 넣기" };
        String[] doing = { "1365에 로그인해 주세요", "신청 페이지로 이동하는 중…", "신청 진행하기", "신청 내역 확인하는 중…" };
        String[] done = { "로그인 확인됐어요", "신청 페이지", "신청 완료 (1365)", "신청 내역을 읽었어요" };
        TextView[] lines = { progressPeriod, progressTime, progressActivity, progressExtra };
        for (int i = 0; i < 4; i++) {
            lines[i].setVisibility(View.VISIBLE);
            lines[i].setText(i < current ? "✓ " + done[i] : i == current ? "● " + doing[i] : "○ " + steps[i]);
            lines[i].setTextColor(i < current ? GREEN : i == current ? INK : Color.parseColor("#9AA3A0"));
            lines[i].setTypeface(face(i == current));
        }
        progressTitle.setText(title);
        progressBar.setIndeterminate(false);
        progressBar.setProgress(percent);
        progressNote.setText(note);
        progressNote.setVisibility(note.isEmpty() ? View.GONE : View.VISIBLE);
        progressButtons.setVisibility(View.GONE);
        slim.setVisibility(View.GONE);
        progressCard.setVisibility(View.VISIBLE);
    }

    /** 신청 내역 not read in 20 s: [다시 시도] reads the 신청 현황 page again, [닫기] goes back with what there is. */
    private void retryRead() {
        applyRead = false;
        applyCard("신청됐어요!", 3, 80, "신청 현황에서 이 봉사만 읽어요");
        if (web != null && !listUrl.isEmpty()) web.loadUrl(listUrl);
        timer.postDelayed(applyTick, 1500);
        timer.postDelayed(this::readStuck, 20000);
    }

    private void readStuck() {
        if (applyRead || isFinishing()) return;
        applyRead = true;
        timer.removeCallbacks(applyTick);
        // Week 7: back to the app at once; it shows 신청은 됐는데 내역을 못 읽었어요 (노랑) with its own next steps.
        done();
    }

    private boolean onApplicationsPage() {
        String url = web == null ? null : web.getUrl();
        if (url == null || !url.startsWith(LabPlugin.HOME + "/")) return false;
        String path = pathOf(url);
        return path != null && path.endsWith(APPLICATIONS_PAGE);
    }

    /** 1365 said the application went through: show it, then go to 신청 현황 (20 s at most, then back with what we have). */
    private void applyDetected() {
        if (applied) return;
        applied = true;
        bottom.setVisibility(View.GONE);
        coverLoading("신청 내역을 확인하고 있어요");
        coverStepLines(new String[] { "로그인", "신청 페이지", "1365 신청", "신청 내역 확인" }, new String[] { "", "", "", "" }, 3);
        shown = 0f; goal = 0f; cap = 0f;
        setGoal(45, 90);
        timer.postDelayed(() -> { if (web != null && !listUrl.isEmpty() && !onApplicationsPage()) web.loadUrl(listUrl); }, 1200);
        timer.postDelayed(this::readStuck, 20000);
    }

    private void readApplications() {
        applyRead = true;
        timer.postDelayed(() -> web.evaluateJavascript("(function(){return document.body?document.body.innerText:'';})()", value -> {
            String text = "";
            try { Object parsed = new JSONTokener(value).nextValue(); text = parsed == null ? "" : parsed.toString(); } catch (Exception ignored) { }
            if (text.length() > MAX) text = text.substring(0, MAX);
            if (!text.trim().isEmpty()) { pages.add(text); applicationsAt = pages.size() - 1; }
            Uri page = Uri.parse(web.getUrl() == null ? "" : web.getUrl());
            host = page.getHost() == null ? "" : page.getHost();
            finishing = true;
            timer.postDelayed(this::done, 700);
        }), 1200);
    }



    // ---- 정보 확인 (2026-11-19, user decision): after the 1365 login, before anything is read, the 1365 account's 성명 and
    // 휴대폰 번호 (회원정보 page) must match the Volink account (name, and the last 4 digits of the verified phone). It runs
    // behind the cover; the person only sees 정보를 확인하고 있어요 → ✓ 정보를 확인했어요, or ! 계정 정보가 달라요 with no
    // detail of what differs. The values are compared here on the phone and are never sent anywhere or kept.
    private static final String MEMBER_PAGE = LabPlugin.HOME + "/vols/1478149574230/myPage/volsMber.do?type=save";
    private String verifyName = "", verifyLast4 = "", startUrl = LabPlugin.HOME;
    private boolean verified = false, verifying = false, held = false; // held: 계정이 달라요/확인 못 함 on screen, nothing goes on
    private int verifyTries = 0;
    // 2026-11-30 (기기 확인): 1365 showed its login (its own session ended) or asked for the password again before 회원정보 →
    // the 1365 page is shown with one line, and the check goes on by itself once the password box is gone.
    private boolean askedLogin = false;
    // 2026-11-30 (기기 확인, 2차): whatever 1365 showed instead of 회원정보 (a login this code did not recognise), the first
    // failure starts over with a clean 1365 login on screen; only a second failure says 정보를 확인하지 못했어요.
    private boolean startedOver = false;
    // 2026-11-30 (user decision): this same 1365 login already passed 정보 확인 within the kept time (the app says so) →
    // the 회원정보 page is not read again; ✓ 정보를 확인했어요 and on. A new 1365 login in this window is checked for real.
    private boolean trusted = false;

    private boolean needVerify() { return !verified && !verifyName.isEmpty() && verifyLast4.length() == 4; }

    private void startVerify() {
        if (verifying || web == null) return;
        // 시연용 APK (BuildConfig.DEMO_SKIP_VERIFY, 2026-11-30 user decision for the 12/1 presentation): 회원정보 is not opened
        // and nothing is compared — the same two screens, then on. Off in every other build.
        if (BuildConfig.DEMO_SKIP_VERIFY) { if (held) return; held = true; demoTries = 0; demoAtTarget = false; coverChecking(); timer.postDelayed(demoLogin, 900); return; }
        verifying = true; held = false; verifyTries = 0; askedLogin = false;
        coverChecking();
        web.stopLoading();
        web.loadUrl(MEMBER_PAGE);
        timer.postDelayed(readMember, 1200);
    }

    // 시연용 APK: nothing is compared, but ✓ 정보를 확인했어요 shows only when 1365 is really logged in.
    // 2026-11-30 (기기 확인, twice): 로그아웃 in the page was not proof — with an ended 1365 session the ✓ and the gauge still
    // came up. For 가져오기 (target S) the proof is now the 실적 page itself showing the person's list (현재페이지 and 총 n시간,
    // no password box): it is opened behind the cover and looked at for about 10 seconds. Not there → the cookies go and
    // the 1365 login shows first; not there again after that login → 정보를 확인하지 못했어요.
    private int demoTries = 0;
    private boolean demoAtTarget = false;
    private static final String DEMO_LOGIN_JS = "(function(){if(document.readyState!=='complete'||!document.body)return '';"
            + "if(/login/i.test(location.href))return 'N';"
            + "var pw=Array.prototype.some.call(document.querySelectorAll('input[type=password]'),function(e){if(e.offsetParent===null)return false;var r=e.getBoundingClientRect();return r.width>3&&r.height>3;});"
            + "if(pw)return 'N';"
            + "var t=(document.body.innerText||'').replace(/\\s+/g,'');"
            + "if(%S%)return (t.indexOf('현재페이지')>=0&&/총\\d+시간/.test(t))?'Y':'N';"
            + "return t.indexOf('로그아웃')>=0?'Y':'N';})()";
    private final Runnable demoLogin = new Runnable() {
        @Override public void run() {
            if (web == null || !held) return;
            boolean records = "S".equals(target) && !targetUrl.isEmpty();
            if (records && !demoAtTarget) { demoAtTarget = true; web.stopLoading(); web.loadUrl(targetUrl); timer.postDelayed(this, 1200); return; }
            web.evaluateJavascript(DEMO_LOGIN_JS.replace("%S%", records ? "true" : "false"), value -> {
                if (value != null && value.contains("Y")) { coverChecked(); return; }
                if (++demoTries < (startedOver ? 20 : 12)) { timer.postDelayed(this, 800); return; }
                if (!startedOver) { startedOver = true; loginAgain(); return; }
                coverProblem("?", "정보를 확인하지 못했어요", "잠시 뒤 다시 시도해 주세요", "다시 시도", () -> { held = false; startVerify(); }, null, null, "닫기", () -> { pages.clear(); done(); });
            });
        }
    };

    private static final String MEMBER_JS = "(function(){function cell(l){var c=document.querySelectorAll('th,dt,label');for(var i=0;i<c.length;i++){"
            + "if((c[i].innerText||'').replace(/\\s/g,'')===l){return c[i].nextElementSibling||c[i].parentElement;}}return null;}"
            + "var n=cell('성명'),p=cell('휴대폰번호'),name='',phone='';"
            + "if(n){var k=n.cloneNode(true);k.querySelectorAll('button,a,input,select').forEach(function(e){e.remove();});name=(k.innerText||k.textContent||'').replace(/\\s/g,'');}"
            + "if(p){phone=Array.prototype.map.call(p.querySelectorAll('select,input[type=text],input[type=tel],input:not([type])'),function(e){return e.value||'';}).join('').replace(/\\D/g,'');}"
            + "var member=location.pathname.indexOf('volsMber')>=0,pw=!!document.querySelector('input[type=password]');"
            + "var login=(!member&&pw)||/login/i.test(location.href);"
            + "return name+'|'+phone+'|'+(login?'1':'0')+'|'+(pw?'1':'0');})()";

    private final Runnable readMember = new Runnable() {
        @Override public void run() {
            if (!verifying || web == null) return;
            web.evaluateJavascript(MEMBER_JS, value -> {
                String out;
                try { Object parsed = new JSONTokener(value).nextValue(); out = parsed == null ? "" : parsed.toString(); } catch (Exception e) { out = ""; }
                String[] parts = out.split("\\|", -1);
                String name = parts.length > 0 ? parts[0] : "", phone = parts.length > 1 ? parts[1] : "";
                // A login page (another address, or "login" in it), or a password box on 회원정보 that stays (re-check).
                boolean password = parts.length > 2 && "1".equals(parts[2]) || parts.length > 3 && "1".equals(parts[3]) && verifyTries >= 3;
                if ((name.isEmpty() || phone.length() < 10) && password) {
                    // A login or password check from 1365 itself: the person's turn; look again every second.
                    if (!askedLogin) { askedLogin = true; uncover("1365 정보 확인을 위해 로그인(비밀번호)을 한 번만 해 주세요"); }
                    timer.postDelayed(this, 1000);
                    return;
                }
                if ((name.isEmpty() || phone.length() < 10) && askedLogin) {
                    // Logged in again: back to the 회원정보 page behind the cover and check from the start.
                    askedLogin = false; verifyTries = 0;
                    coverChecking();
                    web.loadUrl(MEMBER_PAGE);
                    timer.postDelayed(this, 1200);
                    return;
                }
                if (name.isEmpty() || phone.length() < 10) {
                    // The page is still loading (or 1365 asked something first): a few more tries, then say so.
                    if (++verifyTries < (startedOver ? 12 : 7)) { timer.postDelayed(this, 800); return; }
                    if (!startedOver) { startedOver = true; loginAgain(); return; }
                    verifying = false; held = true;
                    coverProblem("?", "정보를 확인하지 못했어요", "잠시 뒤 다시 시도해 주세요", "다시 시도", LabActivity.this::startVerify, null, null, "닫기", () -> { pages.clear(); done(); });
                    return;
                }
                boolean same = name.equals(verifyName) && phone.endsWith(verifyLast4);
                verifying = false;
                if (!covered()) coverChecking(); // shown again after a login on the 1365 page
                if (same) { held = true; coverChecked(); } else { held = true; coverMismatch(); }
            });
        }
    };

    /** 정보를 확인하고 있어요: a turning ring and one line, nothing else. */
    private void coverChecking() {
        cover.setVisibility(View.VISIBLE);
        timer.removeCallbacks(gaugeTick);
        coverLogos.setVisibility(View.GONE); coverRing.setVisibility(View.GONE);
        coverSpin.setIndeterminateTintList(android.content.res.ColorStateList.valueOf(GREEN));
        coverSpin.setVisibility(View.VISIBLE);
        coverTitle.setText("정보를 확인하고 있어요"); coverTitle.setAlpha(1f); coverSub.setText("");
        coverBar.setVisibility(View.GONE); coverPercent.setVisibility(View.GONE); coverFold.setVisibility(View.GONE); coverSteps.setVisibility(View.GONE);
        coverMain.setVisibility(View.GONE); coverSecond.setVisibility(View.GONE); coverText.setVisibility(View.GONE);
        slim.setVisibility(View.GONE); progressCard.setVisibility(View.GONE); bottom.setVisibility(View.GONE);
    }

    /** ✓ first, then 정보를 확인했어요, then on to the page asked for and the usual gauge. */
    private void coverChecked() {
        coverSpin.setVisibility(View.GONE);
        GradientDrawable bg = new GradientDrawable(); bg.setShape(GradientDrawable.OVAL); bg.setColor(GREEN);
        coverRing.setBackground(bg); coverRing.setTextColor(Color.WHITE); coverRing.setText("✓");
        coverRing.setVisibility(View.VISIBLE);
        coverTitle.setText("정보를 확인했어요"); coverSub.setText("");
        if (motion) {
            coverRing.setScaleX(0.4f); coverRing.setScaleY(0.4f); coverRing.setAlpha(0f);
            coverRing.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(380).start();
            coverTitle.setAlpha(0f); coverTitle.setTranslationY(dp(8));
            coverTitle.animate().alpha(1f).translationY(0).setStartDelay(420).setDuration(260).start();
        }
        timer.postDelayed(() -> {
            verified = true; held = false;
            coverTitle.animate().cancel(); coverTitle.setAlpha(1f); coverTitle.setTranslationY(0);
            jumped = true;
            String next = targetUrl.isEmpty() ? startUrl : targetUrl;
            if (web != null) web.loadUrl(next);
            if (both || "S".equals(target)) {
                coverLoading("1365에서 가져오는 중이에요"); setGoal(10, 30);
                // 2026-11-22 (device check): the cover was already up for 정보 확인, so coverLoading did not start the gauge
                // again (it does only when the cover first opens) and it stayed at 0%. Started here.
                timer.removeCallbacks(gaugeTick); timer.post(gaugeTick);
            }
            else uncover(null);
        }, 1500);
    }

    /** ! first, then 계정 정보가 달라요 · 본인 계정으로 로그인해 주세요 (what differs is not said). Nothing is read. */
    private void coverMismatch() {
        coverProblem("!", "계정 정보가 달라요", "본인 계정으로 로그인해 주세요", "다른 계정으로 로그인", this::loginAgain, null, null, "닫기", () -> { pages.clear(); done(); });
        if (motion) {
            coverRing.setScaleX(0.4f); coverRing.setScaleY(0.4f); coverRing.setAlpha(0f);
            coverRing.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(380).start();
            coverTitle.setAlpha(0f); coverSub.setAlpha(0f);
            coverTitle.animate().alpha(1f).setStartDelay(420).setDuration(260).start();
            coverSub.animate().alpha(1f).setStartDelay(520).setDuration(260).start();
        }
    }

    /** 다른 계정으로 로그인: this 1365 login is wiped and the login page opens again. */
    private boolean watchArmed = false, watchedOnce = false;
    private final Runnable loginWatch = new Runnable() {
        @Override public void run() {
            watchArmed = false;
            if (isFinishing() || web == null || !"S".equals(target) || !covered() || harvestStarted || harvesting || otherAsked) return;
            if (verifying || held) return; // the check screens have their own ending; armed again after them
            if (!watchedOnce) { watchedOnce = true; loginAgain(); return; }
            held = true;
            coverProblem("?", "1365에서 가져오지 못했어요", "잠시 뒤 다시 시도해 주세요", "다시 로그인하기", LabActivity.this::loginAgain, null, null, "닫기", () -> { pages.clear(); done(); });
        }
    };

    private void loginAgain() {
        CookieManager.getInstance().removeAllCookies(ok -> {
            if (web == null) return;
            sawLogin = false; loggedIn = false; jumped = false; verified = false; verifying = false; held = false; hadLogin = false; watchArmed = false;
            pages.clear();
            coverSub.setAlpha(1f); coverTitle.setAlpha(1f);
            uncover("1365에 다시 로그인해 주세요");
            web.loadUrl(startUrl);
        });
    }

    // ---- 덮개 (2026-11-09, week 7 · 교수님 피드백): after the login only Volink's own screen shows, a smooth gauge and the
    // steps folded away. Any problem hides the gauge and says what to do. The 1365 page is shown again only when the
    // person has to act there (login, 간편인증, extra 1365 checks).
    private FrameLayout cover;
    private LinearLayout coverSteps, coverButtons, coverLogos;
    private TextView coverTitle, coverSub, coverPercent, coverFold, coverRing;
    private TextView[] coverLines = new TextView[4];
    private android.widget.ProgressBar coverBar, coverSpin;
    private Button coverMain, coverSecond, coverText;
    private float shown = 0f, goal = 0f, cap = 0f;
    private boolean finishing = false;
    private final Runnable gaugeTick = new Runnable() {
        @Override public void run() {
            if (cover == null || cover.getVisibility() != View.VISIBLE) return;
            // Toward the step's goal by a part of what is left (smooth, slowing), then very slowly on toward the cap just before
            // the next goal, so a slow 1365 never looks frozen. Never backwards.
            if (finishing) shown = Math.min(100f, shown + Math.max(1.5f, (100f - shown) * 0.18f));
            else if (shown < goal) shown += Math.max(0.12f, (goal - shown) * 0.07f);
            else if (shown < cap) shown += Math.max(0.01f, (cap - shown) * 0.004f);
            int value = Math.round(shown * 10);
            coverBar.setProgress(value);
            coverPercent.setText(Math.min(100, Math.round(shown)) + "%");
            timer.postDelayed(this, 40);
        }
    };
    /** Goal for a step (0 로그인 → 10, 1 실적 → up to 60, 2 신청 현황 → 85, 3 정리 → 100) and the cap before the next one. */
    private void setGoal(float to, float next) {
        goal = Math.max(goal, to);
        cap = Math.max(cap, Math.max(goal, next - 3f));
    }

    private boolean foldOpen() {
        return getSharedPreferences("volink", MODE_PRIVATE).getBoolean("lab.fold", false);
    }

    private TextView ring(String mark, int fill, int ink) {
        TextView view = text(mark, 26, ink, true);
        view.setGravity(Gravity.CENTER);
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        bg.setColor(fill);
        view.setBackground(bg);
        return view;
    }

    private Button coverButton(boolean filled) {
        Button button = new Button(this);
        button.setAllCaps(false);
        button.setTextSize(15.5f);
        button.setTypeface(face(true));
        button.setStateListAnimator(null);
        if (filled) { button.setTextColor(Color.WHITE); button.setBackground(round(GREEN, 14)); }
        else {
            button.setTextColor(INK);
            GradientDrawable line = round(Color.WHITE, 14);
            line.setStroke(dp(1), Color.parseColor("#DCDFDC"));
            button.setBackground(line);
        }
        return button;
    }

    private FrameLayout buildCover() {
        FrameLayout box = new FrameLayout(this);
        box.setBackgroundColor(Color.parseColor("#F5F5F2"));
        box.setClickable(true);
        LinearLayout middle = new LinearLayout(this);
        middle.setOrientation(LinearLayout.VERTICAL);
        middle.setGravity(Gravity.CENTER_HORIZONTAL);
        middle.setPadding(dp(28), 0, dp(28), 0);
        coverLogos = new LinearLayout(this);
        coverLogos.setOrientation(LinearLayout.HORIZONTAL);
        coverLogos.setGravity(Gravity.CENTER_VERTICAL);
        TextView a = text("1365", 13, Color.WHITE, true); a.setGravity(Gravity.CENTER); a.setBackground(round(Color.parseColor("#1D4F91"), 16));
        TextView v = text("V", 17, Color.WHITE, true); v.setGravity(Gravity.CENTER); v.setBackground(round(GREEN, 16));
        TextView dots = text("· · · ·", 13, Color.parseColor("#9AA3A0"), true); dots.setGravity(Gravity.CENTER);
        coverLogos.addView(a, new LinearLayout.LayoutParams(dp(54), dp(54)));
        coverLogos.addView(dots, new LinearLayout.LayoutParams(dp(56), ViewGroup.LayoutParams.WRAP_CONTENT));
        coverLogos.addView(v, new LinearLayout.LayoutParams(dp(54), dp(54)));
        coverRing = ring("!", Color.parseColor("#FBEEE2"), Color.parseColor("#C4561F"));
        coverRing.setVisibility(View.GONE);
        coverSpin = new android.widget.ProgressBar(this);
        coverSpin.setIndeterminateTintList(android.content.res.ColorStateList.valueOf(Color.parseColor("#D9822B")));
        coverSpin.setVisibility(View.GONE);
        coverTitle = text("", 19, INK, true); coverTitle.setGravity(Gravity.CENTER);
        coverSub = text("", 13.5f, Color.parseColor("#6B766F"), false); coverSub.setGravity(Gravity.CENTER); coverSub.setLineSpacing(dp(2), 1f);
        coverBar = new android.widget.ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        coverBar.setMax(1000);
        coverBar.setProgressTintList(android.content.res.ColorStateList.valueOf(GREEN));
        coverBar.setProgressBackgroundTintList(android.content.res.ColorStateList.valueOf(Color.parseColor("#E2E6E3")));
        coverPercent = text("0%", 12.5f, Color.parseColor("#6B766F"), true); coverPercent.setGravity(Gravity.CENTER);
        coverFold = text("", 13, Color.parseColor("#55605A"), true); coverFold.setGravity(Gravity.CENTER); coverFold.setPadding(dp(16), dp(10), dp(16), dp(10));
        coverSteps = new LinearLayout(this);
        coverSteps.setOrientation(LinearLayout.VERTICAL);
        coverSteps.setPadding(dp(14), dp(6), dp(14), dp(6));
        GradientDrawable stepsBg = round(Color.WHITE, 14);
        stepsBg.setStroke(dp(1), Color.parseColor("#E6E8E5"));
        coverSteps.setBackground(stepsBg);
        for (int i = 0; i < 4; i++) { coverLines[i] = text("", 14, Color.parseColor("#A3ACA7"), false); coverLines[i].setPadding(0, dp(7), 0, dp(7)); coverSteps.addView(coverLines[i]); }
        coverFold.setOnClickListener(view -> {
            boolean open = coverSteps.getVisibility() != View.VISIBLE;
            getSharedPreferences("volink", MODE_PRIVATE).edit().putBoolean("lab.fold", open).apply();
            coverSteps.setVisibility(open ? View.VISIBLE : View.GONE);
            coverFold.setText(open ? "접기  ˄" : "자세히  ˅");
        });
        LinearLayout.LayoutParams center = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        center.gravity = Gravity.CENTER_HORIZONTAL;
        middle.addView(coverLogos, center);
        LinearLayout.LayoutParams ringAt = new LinearLayout.LayoutParams(dp(68), dp(68)); ringAt.gravity = Gravity.CENTER_HORIZONTAL;
        middle.addView(coverRing, ringAt);
        LinearLayout.LayoutParams spinAt = new LinearLayout.LayoutParams(dp(60), dp(60)); spinAt.gravity = Gravity.CENTER_HORIZONTAL;
        middle.addView(coverSpin, spinAt);
        LinearLayout.LayoutParams titleAt = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT); titleAt.topMargin = dp(18);
        middle.addView(coverTitle, titleAt);
        LinearLayout.LayoutParams subAt = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT); subAt.topMargin = dp(6);
        middle.addView(coverSub, subAt);
        LinearLayout.LayoutParams barAt = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(8)); barAt.topMargin = dp(22);
        middle.addView(coverBar, barAt);
        LinearLayout.LayoutParams pctAt = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT); pctAt.topMargin = dp(8);
        middle.addView(coverPercent, pctAt);
        middle.addView(coverFold, center);
        LinearLayout.LayoutParams stepsAt = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT); stepsAt.topMargin = dp(4);
        middle.addView(coverSteps, stepsAt);
        box.addView(middle, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        coverButtons = new LinearLayout(this);
        coverButtons.setOrientation(LinearLayout.VERTICAL);
        coverButtons.setPadding(dp(16), 0, dp(16), dp(16));
        coverMain = coverButton(true); coverSecond = coverButton(false);
        coverText = new Button(this); coverText.setAllCaps(false); coverText.setTextSize(14); coverText.setTypeface(face(true));
        coverText.setTextColor(Color.parseColor("#6B766F")); coverText.setBackgroundColor(Color.TRANSPARENT); coverText.setStateListAnimator(null);
        LinearLayout.LayoutParams tall = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(52));
        LinearLayout.LayoutParams tall2 = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(52)); tall2.topMargin = dp(8);
        coverButtons.addView(coverMain, tall);
        coverButtons.addView(coverSecond, tall2);
        coverButtons.addView(coverText, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(46)));
        box.addView(coverButtons, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM));
        box.setVisibility(View.GONE);
        return box;
    }

    /** The loading look: logos, title, gauge, [자세히] and 그만두기. */
    private void coverLoading(String title) {
        boolean first = cover.getVisibility() != View.VISIBLE;
        coverLogos.setVisibility(View.VISIBLE); coverRing.setVisibility(View.GONE); coverSpin.setVisibility(View.GONE);
        coverTitle.setText(title);
        coverSub.setText("잠깐만 기다려 주세요");
        coverBar.setVisibility(View.VISIBLE); coverPercent.setVisibility(View.VISIBLE);
        boolean steps = both || "P".equals(target);
        coverFold.setVisibility(steps ? View.VISIBLE : View.GONE);
        boolean open = steps && foldOpen();
        coverSteps.setVisibility(open ? View.VISIBLE : View.GONE);
        coverFold.setText(open ? "접기  ˄" : "자세히  ˅");
        coverMain.setVisibility(View.GONE); coverSecond.setVisibility(View.GONE);
        coverText.setVisibility(View.VISIBLE);
        coverText.setText("그만두기");
        coverText.setOnClickListener(view -> askStop());
        slim.setVisibility(View.GONE);
        progressCard.setVisibility(View.GONE);
        bottom.setVisibility(View.GONE);
        if (first) {
            cover.setVisibility(View.VISIBLE);
            if (motion) { cover.setAlpha(0f); cover.animate().alpha(1f).setDuration(220).start(); }
            timer.removeCallbacks(gaugeTick);
            timer.post(gaugeTick);
        }
    }

    /** Steps under [자세히]: before {@code current} ✓, {@code current} ● bold, the rest ○. */
    private void coverStepLines(String[] names, String[] notes, int current) {
        for (int i = 0; i < 4; i++) {
            boolean ok = i < current, now = i == current;
            coverLines[i].setText((ok ? "✓   " : now ? "●   " : "○   ") + names[i] + (notes[i].isEmpty() ? "" : "   " + notes[i]));
            coverLines[i].setTextColor(ok ? GREEN : now ? INK : Color.parseColor("#A3ACA7"));
            coverLines[i].setTypeface(face(now));
        }
    }

    /** Something is wrong: no gauge, what happened and what the person can do. */
    private void coverProblem(String mark, String title, String sub, String main, Runnable onMain, String second, Runnable onSecond, String last, Runnable onLast) {
        cover.setVisibility(View.VISIBLE);
        timer.removeCallbacks(gaugeTick);
        coverLogos.setVisibility(View.GONE); coverSpin.setVisibility(View.GONE);
        coverRing.setVisibility(View.VISIBLE);
        boolean grey = "?".equals(mark);
        GradientDrawable bg = new GradientDrawable(); bg.setShape(GradientDrawable.OVAL);
        bg.setColor(Color.parseColor(grey ? "#ECEEEC" : "#FBEEE2"));
        coverRing.setBackground(bg);
        coverRing.setTextColor(Color.parseColor(grey ? "#5F6A64" : "#C4561F"));
        coverRing.setText(mark);
        coverTitle.setText(title); coverSub.setText(sub);
        coverBar.setVisibility(View.GONE); coverPercent.setVisibility(View.GONE); coverFold.setVisibility(View.GONE); coverSteps.setVisibility(View.GONE);
        coverMain.setVisibility(main == null ? View.GONE : View.VISIBLE);
        if (main != null) { coverMain.setText(main); coverMain.setOnClickListener(view -> onMain.run()); }
        coverSecond.setVisibility(second == null ? View.GONE : View.VISIBLE);
        if (second != null) { coverSecond.setText(second); coverSecond.setOnClickListener(view -> onSecond.run()); }
        coverText.setVisibility(last == null ? View.GONE : View.VISIBLE);
        if (last != null) { coverText.setText(last); coverText.setOnClickListener(view -> onLast.run()); }
    }

    /** A short drop in the connection: a spinner (no gauge) while the page is tried again (2/3). */
    private void coverReconnect(int attempt) {
        cover.setVisibility(View.VISIBLE);
        timer.removeCallbacks(gaugeTick);
        coverLogos.setVisibility(View.GONE); coverRing.setVisibility(View.GONE); coverSpin.setVisibility(View.VISIBLE);
        coverTitle.setText("다시 연결하는 중이에요");
        coverSub.setText("연결이 잠깐 끊겼어요 (" + attempt + "/3)");
        coverBar.setVisibility(View.GONE); coverPercent.setVisibility(View.GONE); coverFold.setVisibility(View.GONE); coverSteps.setVisibility(View.GONE);
        coverMain.setVisibility(View.GONE); coverSecond.setVisibility(View.GONE); coverText.setVisibility(View.GONE);
    }

    /** The person's turn on the 1365 page again (login, 간편인증, another 1365 check): the cover goes, one line says why. */
    private void uncover(String line) {
        if (cover == null || cover.getVisibility() != View.VISIBLE) return;
        timer.removeCallbacks(gaugeTick);
        cover.setVisibility(View.GONE);
        if (line != null) showSlim(line, 1, true);
    }

    private boolean covered() { return cover != null && cover.getVisibility() == View.VISIBLE; }

    /** 그만두기 / 뒤로가기 while reading: keep what was read, go on, or leave with nothing. */
    private void askStop() {
        int got = harvestRows;
        androidx.appcompat.app.AlertDialog.Builder dialog = new androidx.appcompat.app.AlertDialog.Builder(this).setTitle("그만둘까요?");
        if (got > 0 && !"P".equals(target)) {
            dialog.setMessage("지금까지 봉사참여 실적 " + got + "건을 가져왔어요")
                    .setPositiveButton(got + "건만 넣고 그만두기", (d, w) -> { harvesting = false; partial = true; pages.clear(); pages.addAll(carried); pages.addAll(harvestTexts.values()); done(); })
                    .setNeutralButton("계속 가져오기", null)
                    .setNegativeButton("아무것도 안 넣고 나가기", (d, w) -> { pages.clear(); applied = false; done(); });
        } else {
            dialog.setMessage("지금 그만두면 아무것도 넣지 않아요")
                    .setPositiveButton("그만두기", (d, w) -> { if (!"P".equals(target)) { pages.clear(); } done(); })
                    .setNegativeButton("계속 가져오기", null);
        }
        dialog.show();
    }

    // Connection drops (main page only): tried again three times, then a problem screen.
    private int dropped = 0;
    private long lastFinished = 0;
    private boolean partial = false;

    private void connectionLost() {
        if (isFinishing()) return;
        if (++dropped <= 3) {
            coverReconnect(dropped);
            timer.postDelayed(() -> { if (web != null && !isFinishing()) web.reload(); }, 2500);
            return;
        }
        coverProblem("!", "인터넷 연결을 확인해 주세요", "와이파이나 모바일 데이터가 꺼져 있어요\n이미 넣은 기록은 그대로예요",
                "다시 시도", this::tryAgain, null, null, "나중에 할게요", this::done);
    }

    /** [다시 시도]: the gauge starts again from 0; pages already read are skipped by the reading itself. */
    private void tryAgain() {
        dropped = 0;
        shown = 0f; goal = 0f; cap = 0f; finishing = false;
        if (cover != null) cover.setVisibility(View.GONE);
        coverLoading("P".equals(target) ? "신청 내역을 확인하고 있어요" : "1365에서 가져오는 중이에요");
        setGoal(10, 60);
        harvesting = false; harvestStarted = false;
        if (web == null) return;
        if ("P".equals(target) && !listUrl.isEmpty()) { applyRead = false; web.loadUrl(listUrl); timer.postDelayed(applyTick, 1500); }
        else if (otherAsked && !otherRead && !otherUrl.isEmpty()) { otherTicks = 0; web.loadUrl(otherUrl); timer.postDelayed(otherTick, 1500); }
        else if (!targetUrl.isEmpty()) web.loadUrl(targetUrl);
        else web.reload();
    }

    private LinearLayout bottom;
    /** 실적 목록 자동 읽기 (2026-11-07): one step on the page per call; the activity drives the order (see harvestTick). */
    private static final String HARVEST = ""
            + "var T=document.body?document.body.innerText:'';\n"
            + "function nz(s){return String(s||'').replace(/\\s+/g,'');}\n"
            + "var C=nz(T);\n"
            // An empty list (활동인증형 0건) has no 현재페이지 line: read it as an empty page instead of waiting (2026-11-12).
            + "var empty=/전체0건|조회된(내용|결과|데이터|자료|실적)(이|가)?없|검색(된)?결과가없|(내역|실적)이없/.test(C);\n"
            + "if(C.indexOf('현재페이지')<0&&!empty)return JSON.stringify({a:'wait'});\n"
            + "var inA=C.indexOf('활동인증형자원봉사실적')>=0,inT=C.indexOf('시간인증형자원봉사실적')>=0;\n"
            + "var tab=inA&&!inT?'activity':(inT&&!inA?'time':'');\n"
            + "function vis(e){return !!(e.offsetWidth||e.offsetHeight||e.getClientRects().length);}\n"
            + "function find(sel,txt,scope){var els=(scope||document).querySelectorAll(sel);for(var i=0;i<els.length;i++){var e=els[i];if(!vis(e))continue;var t=nz(e.innerText||e.value||e.textContent);if(t===txt)return e;}return null;}\n"
            + "if(tab!==st.phase){var want=st.phase==='time'?'시간인증형':'활동인증형';var b=find('a,button',want)||find('li,span,strong,div',want);if(!b)return JSON.stringify({a:'stuck',m:'tab'});b.click();return JSON.stringify({a:'tab'});}\n"
            + "var all=null,rs=document.querySelectorAll('input[type=radio]');\n"
            + "for(var i=0;i<rs.length;i++){var r=rs[i];var l=r.id?document.querySelector('label[for=\"'+r.id+'\"]'):null;var t=nz(l?l.innerText:'');if(!t&&r.nextSibling)t=nz(r.nextSibling.textContent);if(!t&&r.parentNode&&r.parentNode.tagName==='LABEL')t=nz(r.parentNode.innerText);if(t==='전체'){all=r;break;}}\n"
            + "var early=false,ds=document.querySelectorAll('input');for(var j=0;j<ds.length;j++){var m=/^(\\d{4})[-.]\\d{1,2}[-.]\\d{1,2}$/.exec(String(ds[j].value||''));if(m){early=Number(m[1])<=2000;break;}}\n"
            + "if(all&&!all.checked&&!early&&st.searched<2){all.click();var s=find('button,a,input[type=button],input[type=submit]','검색');if(!s)return JSON.stringify({a:'stuck',m:'search'});setTimeout(function(){s.click();},200);return JSON.stringify({a:'search'});}\n"
            + "var pm=/현재페이지\\s*(\\d+)\\s*\\/\\s*(\\d+)/.exec(T);var cur=pm?Number(pm[1]):1,last=pm?Number(pm[2]):1;\n"
            + "var tm=/전체\\s*(\\d+)\\s*건/.exec(T);var total=tm?Number(tm[1]):-1;\n"
            + "var key=st.phase+'-'+cur;\n"
            + "if(st.seen.indexOf(key)<0){\n"
            + "var s0=T.indexOf('현재페이지');var e0=T.lastIndexOf('중복여부');if(e0<s0)e0=s0+12000;\n"
            + "var head=(st.phase==='time'&&cur===1)?T.slice(0,Math.min(s0,8000)):'';\n"
            + "var body=T.slice(Math.max(0,s0-1500),Math.min(T.length,e0+300));\n"
            + "var n=(body.match(/(봉사|활동)\\s*일자/g)||[]).length;\n"
            + "return JSON.stringify({a:'read',key:key,cur:cur,last:last,total:total,rows:n,text:(st.phase==='time'?'시간인증형 자원봉사 실적':'활동인증형 자원봉사 실적')+'\\n'+head+'\\n'+body});}\n"
            + "if(cur<last){var nx=String(cur+1);var pg=document.querySelector('[class*=pag],[id*=pag],[class*=Pag]');var a=(pg&&find('a,button',nx,pg))||find('a',nx)||(pg&&(find('a,button','다음',pg)||pg.querySelector('[class*=next],[title*=다음],[aria-label*=다음]')));if(!a)return JSON.stringify({a:'stuck',m:'page'});a.click();return JSON.stringify({a:'next',cur:cur,last:last});}\n"
            + "return JSON.stringify({a:st.phase==='time'?'phase':'done'});\n";

    // ---- 실적 목록 자동 읽기 (2026-11-07, target S): on the 실적 page the app sets 기간 전체 and 검색, reads every page of
    // 시간인증형 then 활동인증형, shows its progress and returns to Volink by itself. Only while the person has this screen
    // open, at most MAX_PAGES pages, never past a login or security step: anything unexpected stops and asks.
    private static final int MAX_PAGES = 20, MAX_TICKS = 150;
    private boolean harvesting = false, harvestStarted = false;
    private String harvestPhase = "time";
    private final java.util.List<String> harvestSeen = new ArrayList<>();
    private final java.util.LinkedHashMap<String, String> harvestTexts = new java.util.LinkedHashMap<>();
    private int harvestSearched = 0, harvestIdle = 0, harvestCool = 0, harvestTries = 0, harvestTicks = 0, harvestRows = 0;
    private LinearLayout progressCard, progressButtons;
    private TextView progressTitle, progressNote, progressPeriod, progressTime, progressActivity, progressExtra;
    /** 신청 반자동: the one-line note at the bottom while it is the person's turn (login, then 신청). */
    private TextView slim;
    private android.widget.ProgressBar progressBar;
    private Button progressMain, progressAgain;

    private final Runnable harvestTick = new Runnable() {
        @Override public void run() {
            if (!harvesting || web == null) return;
            if (++harvestTicks > MAX_TICKS) { harvestStuck(); return; }
            if (harvestCool > 0) { harvestCool--; timer.postDelayed(this, 900); return; }
            String state;
            try {
                state = new JSONObject().put("phase", harvestPhase).put("searched", harvestSearched).put("seen", new org.json.JSONArray(harvestSeen)).toString();
            } catch (Exception e) { harvestStuck(); return; }
            String js = "(function(st){try{" + HARVEST + "}catch(e){return JSON.stringify({a:'err'});}})(" + state + ")";
            web.evaluateJavascript(js, value -> {
                if (!harvesting) return;
                JSONObject out;
                try { Object parsed = new JSONTokener(value).nextValue(); out = new JSONObject(parsed == null ? "{}" : parsed.toString()); } catch (Exception e) { out = new JSONObject(); }
                handleHarvest(out);
                if (harvesting) timer.postDelayed(harvestTick, 900);
            });
        }
    };

    private void handleHarvest(JSONObject out) {
        String a = out.optString("a", "");
        switch (a) {
            case "wait":
                if (++harvestIdle > 20) harvestStuck();
                break;
            case "tab":
            case "next":
                harvestIdle = 0; harvestCool = 2;
                if (++harvestTries > 4) harvestStuck();
                break;
            case "search":
                harvestIdle = 0; harvestCool = 2; harvestSearched++;
                if (!both) progressPeriod.setText("✓ 기간을 전체로 맞췄어요");
                break;
            case "read":
                harvestIdle = 0; harvestTries = 0;
                String key = out.optString("key", "");
                if (!harvestSeen.contains(key)) {
                    harvestSeen.add(key);
                    harvestTexts.put(key, out.optString("text", ""));
                    harvestRows += out.optInt("rows", 0);
                }
                int cur = out.optInt("cur", 1), last = Math.max(1, out.optInt("last", 1));
                if (both) {
                    bothNote[1] = harvestSeen.size() + "쪽 · " + harvestRows + "건";
                    bothCard("1365에서 가져오는 중", 1, "time".equals(harvestPhase) ? 10 + (int) (35.0 * cur / last) : 45 + (int) (15.0 * cur / last));
                    if (harvestSeen.size() >= MAX_PAGES) harvestFinish();
                    break;
                }
                if (harvestSearched == 0) progressPeriod.setText("✓ 기간을 전체로 맞췄어요");
                if ("time".equals(harvestPhase)) {
                    progressTime.setText("● 시간인증형 " + last + "쪽 중 " + cur + "쪽");
                    progressBar.setProgress(10 + (int) (55.0 * cur / last));
                } else {
                    progressActivity.setText("● 활동인증형 " + last + "쪽 중 " + cur + "쪽");
                    progressBar.setProgress(70 + (int) (25.0 * cur / last));
                }
                if (harvestSeen.size() >= MAX_PAGES) harvestFinish();
                break;
            case "phase":
                harvestPhase = "activity"; harvestSearched = 0; harvestTries = 0; harvestIdle = 0;
                if (!both) {
                    progressTime.setText("✓ 시간인증형을 읽었어요");
                    progressActivity.setText("● 활동인증형 읽는 중");
                }
                break;
            case "done":
                if (!both) progressActivity.setText("✓ 활동인증형을 읽었어요");
                harvestFinish();
                break;
            default:
                harvestStuck();
        }
    }

    /** The card's two buttons as the 실적 reading uses them ([n건만 가져가기]/[닫기] and [다시 읽기]). */
    private void harvestButtons() {
        progressMain.setOnClickListener(v -> {
            pages.clear();
            pages.addAll(carried);
            pages.addAll(harvestTexts.values());
            done();
        });
        progressAgain.setText("다시 읽기");
        progressAgain.setOnClickListener(v -> startHarvest());
    }

    private void startHarvest() {
        harvestButtons();
        harvestStarted = true;
        harvesting = true;
        harvestPhase = "time";
        harvestSeen.clear(); harvestTexts.clear();
        harvestSearched = 0; harvestIdle = 0; harvestCool = 0; harvestTries = 0; harvestTicks = 0; harvestRows = 0;
        bottom.setVisibility(View.GONE);
        if (both) {
            bothNote[1] = ""; bothNote[2] = "";
            progressBar.setProgress(0);
            bothCard("1365에서 가져오는 중", 1, 8);
            timer.postDelayed(harvestTick, 600);
            return;
        }
        progressTitle.setText("1365 실적을 읽고 있어요");
        progressNote.setText("화면을 닫지 말고 잠깐만 기다려 주세요");
        progressPeriod.setText("● 기간을 전체로 맞추는 중");
        progressTime.setText("○ 시간인증형");
        progressActivity.setText("○ 활동인증형");
        progressPeriod.setVisibility(View.VISIBLE); progressTime.setVisibility(View.VISIBLE); progressActivity.setVisibility(View.VISIBLE);
        progressBar.setVisibility(View.VISIBLE);
        progressBar.setProgress(5);
        progressButtons.setVisibility(View.GONE);
        progressCard.setVisibility(View.VISIBLE);
        timer.postDelayed(harvestTick, 600);
    }

    private void harvestFinish() {
        harvesting = false;
        timer.removeCallbacks(harvestTick);
        progressBar.setProgress(100);
        progressTitle.setText(harvestRows > 0 ? "✓ " + harvestRows + "건을 다 읽었어요" : "✓ 다 읽었어요");
        progressNote.setText("Volink로 돌아가요…");
        pages.clear();
        pages.addAll(carried);
        pages.addAll(harvestTexts.values());
        Uri page = Uri.parse(web.getUrl() == null ? "" : web.getUrl());
        host = page.getHost() == null ? "" : page.getHost();
        // Both (2026-11-08): straight on to 신청 현황 in this same window, no question.
        if (both && !otherAsked) {
            otherAsked = true;
            bothNote[1] = harvestRows + "건";
            readOther();
            return;
        }
        // A안 (2026-11-08): while still logged in, offer the other page (신청 현황) in this same window.
        if (!otherAsked && !otherUrl.isEmpty() && carried.isEmpty()) {
            askOther("신청 현황도 가져올까요?", "신청 현황도 가져오기", () -> readOther());
            return;
        }
        timer.postDelayed(this::done, 1000);
    }

    // ---- 이어서 가져오기 (A안, 2026-11-08): 실적 → 신청 현황, or 신청 현황 → 실적, in one visit (one login) ----
    private String otherUrl = "";
    private boolean otherAsked = false, otherRead = false;
    /** Pages already taken before the 실적 reading started (신청 현황 first): kept when the reading finishes. */
    private final ArrayList<String> carried = new ArrayList<>();
    private int otherTicks = 0;

    /** The card asks for the other page: [그것도 가져오기] / [Volink로 돌아가기]. */
    private void askOther(String question, String yes, Runnable go) {
        progressNote.setText(question);
        progressNote.setVisibility(View.VISIBLE);
        progressMain.setText(yes);
        progressMain.setOnClickListener(v -> { otherAsked = true; go.run(); });
        progressAgain.setText("Volink로 돌아가기");
        progressAgain.setOnClickListener(v -> { otherAsked = true; done(); });
        progressButtons.setVisibility(View.VISIBLE);
        progressCard.setVisibility(View.VISIBLE);
    }

    /** 실적 done → the 신청 현황 page in the same window, read once its list is there (20 s at most). */
    private void readOther() {
        if (both) {
            bothCard("1365에서 가져오는 중", 2, 70);
            otherTicks = 0;
            // 2026-11-08 (Galaxy Note10): a 실적 page step still going on could swallow the jump; stop it first, then go.
            timer.postDelayed(() -> { if (web != null && !otherRead) { web.stopLoading(); web.loadUrl(otherUrl); } }, 700);
            timer.postDelayed(otherTick, 2000);
            return;
        }
        progressButtons.setVisibility(View.GONE);
        progressTitle.setText("신청 현황을 읽고 있어요");
        progressPeriod.setText("✓ 실적 " + harvestRows + "건");
        progressTime.setText("● 신청 현황 읽는 중…");
        progressActivity.setVisibility(View.GONE);
        progressBar.setVisibility(View.VISIBLE);
        progressBar.setProgress(85);
        progressNote.setText("화면을 닫지 말고 잠깐만 기다려 주세요");
        otherTicks = 0;
        web.loadUrl(otherUrl);
        timer.postDelayed(otherTick, 1500);
    }

    /** The page path without a ;jsessionid=… part (1365 adds one on some first visits, so the page was not recognised). */
    private static String pathOf(String url) {
        String path = Uri.parse(url).getPath();
        if (path == null) return null;
        int semi = path.indexOf(';');
        return semi >= 0 ? path.substring(0, semi) : path;
    }

    private void nudgeOther() {
        if (web == null) return;
        String js = "(function(){var as=document.querySelectorAll('a[href*=\\'reqstDtls\\']');for(var i=0;i<as.length;i++){as[i].click();return true;}"
                + "var all=document.querySelectorAll('a');for(var j=0;j<all.length;j++){var t=String(all[j].textContent||'').replace(/\\s+/g,'');if(t==='신청현황'||t==='신청내역'){all[j].click();return true;}}return false;})()";
        web.evaluateJavascript(js, value -> { if (!"true".equals(value) && web != null && !otherRead) { web.stopLoading(); web.loadUrl(otherUrl); } });
    }

    private final Runnable otherTick = new Runnable() {
        @Override public void run() {
            if (web == null || otherRead) return;
            if (++otherTicks > 20) { otherRead = true; partial = true; done(); return; }
            if (!onApplicationsPage()) {
                // Not there yet (the jump was lost or 1365 sent us elsewhere): every 3 tries, tap the page's own 신청 현황 link
                // like a person would, or load the page again when there is no such link.
                if (otherTicks % 3 == 0) nudgeOther();
                timer.postDelayed(this, 1500);
                return;
            }
            web.evaluateJavascript("(function(){return document.body?document.body.innerText:'';})()", value -> {
                String text = "";
                try { Object parsed = new JSONTokener(value).nextValue(); text = parsed == null ? "" : parsed.toString(); } catch (Exception ignored) { }
                if (text.trim().length() < 100) { timer.postDelayed(otherTick, 1500); return; }
                otherRead = true;
                if (text.length() > MAX) text = text.substring(0, MAX);
                pages.add(text);
                if (both) {
                    bothCard("1365에서 가져오는 중", 3, 90);
                    timer.postDelayed(() -> bothCard("다 됐어요", 4, 100), 500);
                    timer.postDelayed(LabActivity.this::done, 1300);
                    return;
                }
                progressTime.setText("✓ 신청 현황을 읽었어요");
                progressBar.setProgress(100);
                progressTitle.setText("✓ 다 읽었어요");
                progressNote.setText("Volink로 돌아가요…");
                timer.postDelayed(LabActivity.this::done, 1000);
            });
        }
    };

    private void harvestStuck() {
        harvesting = false;
        timer.removeCallbacks(harvestTick);
        if (both) {
            boolean silent = System.currentTimeMillis() - lastFinished > 30000;
            if (harvestRows > 0) coverProblem("!", "끝까지 읽지 못했어요", "지금까지 실적 " + harvestRows + "건을 읽었어요",
                    harvestRows + "건만 넣기", () -> { partial = true; pages.clear(); pages.addAll(carried); pages.addAll(harvestTexts.values()); done(); },
                    "다시 시도", this::tryAgain, null, null);
            else if (silent) coverProblem("!", "1365가 응답하지 않아요", "1365 점검 중이거나 느려요\n잠시 뒤에 다시 해 주세요",
                    "다시 시도", this::tryAgain, null, null, "나중에 할게요", () -> { pages.clear(); done(); });
            else coverProblem("?", "지금은 가져올 수 없어요", "1365 화면이 바뀌어서 읽지 못했어요\n이미 넣은 기록은 그대로예요",
                    "다시 시도", this::tryAgain, null, null, "닫기", () -> { pages.clear(); done(); });
            return;
        }
        progressTitle.setText("끝까지 읽지 못했어요");
        progressNote.setText(harvestRows > 0 ? "지금까지 읽은 " + harvestRows + "건만 가져갈 수 있어요" : "1365 화면이 달라졌을 수 있어요. 다시 읽거나 닫아 주세요");
        progressPeriod.setVisibility(View.GONE); progressTime.setVisibility(View.GONE); progressActivity.setVisibility(View.GONE);
        progressBar.setVisibility(View.GONE);
        progressMain.setText(harvestRows > 0 ? harvestRows + "건만 가져가기" : "닫기");
        progressButtons.setVisibility(View.VISIBLE);
    }

    private TextView progressLine() {
        TextView view = text("", 13.5f, INK, false);
        view.setPadding(0, dp(4), 0, 0);
        return view;
    }

    /** The progress card at the bottom (instead of a button) while the 실적 list is read. */
    private LinearLayout buildProgressCard() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(16), dp(14), dp(16), dp(14));
        GradientDrawable bg = round(Color.WHITE, 18);
        bg.setStroke(dp(1), Color.parseColor("#E1E6E2"));
        box.setBackground(bg);
        progressTitle = text("", 15.5f, INK, true);
        progressPeriod = progressLine(); progressTime = progressLine(); progressActivity = progressLine();
        progressBar = new android.widget.ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progressBar.setMax(100);
        progressBar.setProgressTintList(android.content.res.ColorStateList.valueOf(GREEN));
        progressNote = text("", 12.5f, Color.parseColor("#7A867F"), false);
        progressNote.setPadding(0, dp(6), 0, 0);
        progressButtons = new LinearLayout(this);
        progressButtons.setOrientation(LinearLayout.VERTICAL);
        progressButtons.setPadding(0, dp(10), 0, 0);
        progressMain = new Button(this);
        progressMain.setAllCaps(false);
        progressMain.setTextColor(Color.WHITE);
        progressMain.setBackground(round(GREEN, 12));
        progressMain.setOnClickListener(v -> {
            if (harvestTexts.isEmpty()) { done(); return; }
            pages.clear();
            pages.addAll(harvestTexts.values());
            done();
        });
        progressAgain = new Button(this);
        progressAgain.setAllCaps(false);
        progressAgain.setText("다시 읽기");
        progressAgain.setTextColor(INK);
        GradientDrawable line = round(Color.WHITE, 12);
        line.setStroke(dp(1), Color.parseColor("#CFD8D2"));
        progressAgain.setBackground(line);
        progressAgain.setOnClickListener(v -> startHarvest());
        LinearLayout.LayoutParams tall = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(46));
        LinearLayout.LayoutParams tall2 = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(46));
        tall2.topMargin = dp(8);
        progressButtons.addView(progressMain, tall);
        progressButtons.addView(progressAgain, tall2);
        box.addView(progressTitle);
        box.addView(progressPeriod); box.addView(progressTime); box.addView(progressActivity);
        progressExtra = progressLine();
        progressExtra.setVisibility(View.GONE);
        box.addView(progressExtra);
        LinearLayout.LayoutParams barAt = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(8));
        barAt.topMargin = dp(10);
        box.addView(progressBar, barAt);
        box.addView(progressNote);
        box.addView(progressButtons);
        box.setVisibility(View.GONE);
        return box;
    }

    /** On the 실적 page with its list (현재페이지 shown): start reading by itself, once per visit. */
    private void maybeStartHarvest() {
        if (!"S".equals(target) || harvestStarted || harvesting || web == null || !onAllowedPage()) return;
        if (needVerify()) { startVerify(); return; }
        web.evaluateJavascript("(function(){return document.body&&document.body.innerText.replace(/\\s+/g,'').indexOf('현재페이지')>=0;})()", value -> {
            if ("true".equals(value) && !harvestStarted && onAllowedPage()) startHarvest();
        });
    }
    /** The two 1365 pages that may be taken (2026-11-06: never a login page, whose text could hold account details). */
    private static final String SUMMARY_PAGE = "/mypage/partcptnAcmslt.do", APPLICATIONS_PAGE = "/mypage/reqstDtls.do";

    /** True only on the page asked for (or either of the two when none was asked). */
    private boolean onAllowedPage() {
        String url = web == null ? null : web.getUrl();
        if (url == null || !url.startsWith(LabPlugin.HOME + "/")) return false;
        String path = pathOf(url);
        if (path == null) return false;
        if ("S".equals(target)) return path.endsWith(SUMMARY_PAGE);
        if ("A".equals(target) || "P".equals(target)) return path.endsWith(APPLICATIONS_PAGE);
        return path.endsWith(SUMMARY_PAGE) || path.endsWith(APPLICATIONS_PAGE);
    }

    private void updateTake() {
        if (bottom == null) return;
        // 실적 (S): no button — the list is read by itself (maybeStartHarvest).
        // 신청 반자동 before the program page: a button that goes there (if the login was not noticed by itself).
        boolean toProgram = false; // 2026-11-08: no button while logging in (it got in the way); the login is noticed by itself
        boolean show = toProgram || (onAllowedPage() && !"S".equals(target) && !applied && (!"P".equals(target) || jumped));
        if (take != null && take.isEnabled()) take.setText(toProgram ? "로그인했어요 · 이 봉사로 가기" : takeLabel());
        if (show && bottom.getVisibility() != View.VISIBLE)
            take.animate().scaleX(1.04f).scaleY(1.04f).setDuration(160).withEndAction(() -> take.animate().scaleX(1f).scaleY(1f).setDuration(160).start()).start();
        bottom.setVisibility(show ? View.VISIBLE : View.GONE);
    }

    private String takeLabel() {
        return "S".equals(target) ? "실적 가져오기" : "A".equals(target) || "P".equals(target) ? "신청 현황 가져오기" : "이 화면 가져오기";
    }

    /** The button shows "가져오는 중…" (lighter, not pressable) while the page is read, then the app takes over. */
    private void setTaking(boolean on) {
        take.setEnabled(!on);
        take.setText(on ? "가져오는 중…" : takeLabel());
        take.setBackground(round(on ? Color.parseColor("#7FB39B") : GREEN, 14));
    }

    /** Takes this page's text (and which page it is) back to the app. */
    private void takePage() {
        if (!onAllowedPage()) { updateTake(); return; }
        setTaking(true);
        String kindCall = stepScript == null || stepScript.isEmpty() ? "''" : stepCall("t");
        String js = "(function(){var t=document.body?document.body.innerText:'';var k='';try{k=" + kindCall + ";}catch(e){}"
                + "return JSON.stringify({text:t,kind:String(k).charAt(1)});})()";
        web.evaluateJavascript(js, value -> {
            String text = "", kind = "-";
            try {
                Object parsed = new JSONTokener(value).nextValue();
                JSONObject page = new JSONObject(parsed == null ? "{}" : parsed.toString());
                text = page.optString("text", "");
                kind = page.optString("kind", "-");
            } catch (Exception ignored) { }
            if (text.length() > MAX) text = text.substring(0, MAX);
            if (text.trim().isEmpty()) { setTaking(false); Toast.makeText(this, "읽을 글자가 없어요", Toast.LENGTH_SHORT).show(); return; }
            int at = "S".equals(kind) ? summaryAt : "A".equals(kind) ? applicationsAt : -1;
            if (at >= 0) pages.set(at, text); else { pages.add(text); at = pages.size() - 1; }
            if ("S".equals(kind)) summaryAt = at;
            if ("A".equals(kind)) applicationsAt = at;
            Uri page = Uri.parse(web.getUrl() == null ? "" : web.getUrl());
            host = page.getHost() == null ? "" : page.getHost();
            lastStep = 0;
            // A안 (2026-11-08): 신청 현황 taken → offer 실적 in the same window (the reading starts by itself there).
            if ("A".equals(target) && !otherAsked && !otherUrl.isEmpty()) {
                bottom.setVisibility(View.GONE);
                progressTitle.setText("✓ 신청 현황을 가져왔어요");
                progressPeriod.setVisibility(View.GONE); progressTime.setVisibility(View.GONE); progressActivity.setVisibility(View.GONE);
                progressBar.setVisibility(View.GONE);
                askOther("봉사참여 실적도 가져올까요?", "실적도 가져오기", () -> {
                    carried.clear();
                    carried.addAll(pages);
                    target = "S";
                    progressButtons.setVisibility(View.GONE);
                    progressTitle.setText("봉사참여 실적으로 이동하고 있어요");
                    progressNote.setText("화면을 닫지 말고 잠깐만 기다려 주세요");
                    web.loadUrl(otherUrl);
                });
                return;
            }
            // One page per visit: back to the app (its result screen) right after "가져오는 중…" has been seen.
            timer.postDelayed(this::done, 400);
        });
    }

    /** 닫기 / 완료: the pages taken so far go back to the app; none taken = cancelled. */
    private void done() {
        if (breathing != null) breathing.cancel();
        if (pages.isEmpty() && !applied) { setResult(RESULT_CANCELED); finish(); return; }
        int total = 0;
        ArrayList<String> out = new ArrayList<>();
        for (String text : pages) { if (total + text.length() > MAX) break; out.add(text); total += text.length(); }
        Intent data = new Intent();
        data.putExtra("text", String.join("\n\n", out));
        data.putStringArrayListExtra("texts", out);
        data.putExtra("host", host);
        data.putExtra("applied", applied);
        data.putExtra("partial", partial);
        setResult(RESULT_OK, data);
        finish();
    }

    @Override
    public void onBackPressed() {
        if (covered() && coverBar.getVisibility() == View.VISIBLE) { askStop(); return; }
        if (popup != null) { if (popup.canGoBack()) popup.goBack(); else closePopup(); }
        else if (web != null && web.canGoBack()) web.goBack();
        else done();
    }

    private FrameLayout frame;
    /** The 간편인증 window while it is open (over the 1365 page). */
    private WebView popup;

    @SuppressLint("SetJavaScriptEnabled")
    private void setUp(WebView view) {
        WebSettings settings = view.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setSaveFormData(false);
        settings.setSupportMultipleWindows(true);
        settings.setJavaScriptCanOpenWindowsAutomatically(true);
        // The auth pages are framed or set their cookies from another site; everything is wiped when this screen closes.
        CookieManager.getInstance().setAcceptThirdPartyCookies(view, true);
    }

    /**
     * 1365 says '로그인 정보가 없습니다' when its 실적/신청 page is opened before signing in (the app opens that page directly),
     * then goes to its login page by itself: that one alert is passed over. Any other alert shows as usual.
     */
    private boolean quietAlert(String message, JsResult result) {
        if (message != null && message.replace(" ", "").contains("로그인정보가없")) { result.confirm(); return true; }
        // 신청 반자동: 1365's "신청이 완료되었습니다" (or "이미 신청한 …") is confirmed for the person and shown as a short note.
        if ("P".equals(target) && jumped && appliedText(message)) {
            result.confirm();
            Toast.makeText(this, message.trim(), Toast.LENGTH_SHORT).show();
            applyDetected();
            return true;
        }
        return false;
    }

    private void closePopup() {
        if (popup == null) return;
        WebView gone = popup;
        popup = null;
        frame.removeView(gone);
        gone.stopLoading();
        gone.destroy();
        updateTake();
    }

    /**
     * Which pages may open in this screen: 1365 itself and the sign-in services its 간편인증 goes through. Anything else
     * goes to the phone's browser (a link) or is stopped (a redirect), and its host is shown so it can be added if 1365
     * needs it. Framed parts of a page are not stopped; the take button stays on the two 1365 pages only.
     */
    private class Guard extends WebViewClient {
        private final boolean main;
        Guard(boolean main) { this.main = main; }

        @Override
        public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
            Uri url = request.getUrl();
            String scheme = url.getScheme() == null ? "" : url.getScheme();
            if (scheme.equals("intent")) { openApp(url.toString()); return true; }
            if (!scheme.equals("https") && !scheme.equals("http")) {
                // kakaotalk://, tauthlink:// and other sign-in apps.
                try { startActivity(new Intent(Intent.ACTION_VIEW, url)); } catch (Exception e) { Toast.makeText(LabActivity.this, "인증 앱을 열지 못했어요", Toast.LENGTH_SHORT).show(); }
                return true;
            }
            if (!request.isForMainFrame() || allowed(url)) return false;
            try { startActivity(new Intent(Intent.ACTION_VIEW, url)); } catch (Exception ignored) { }
            Toast.makeText(LabActivity.this, "1365 밖의 주소는 브라우저로 열어요 (" + url.getHost() + ")", Toast.LENGTH_LONG).show();
            return true;
        }

        @Override
        public void onPageStarted(WebView view, String url, android.graphics.Bitmap favicon) {
            Uri page = Uri.parse(url);
            if (url.startsWith("about:") || allowed(page)) {
                if (page.getHost() != null) visited.add(page.getScheme() + "://" + page.getHost());
                // A sign-in page outside 1365 (간편인증, an extra 1365 check): the person's turn, so the cover goes.
                if (main && !url.startsWith("about:") && !is1365(page)) uncover("1365에서 확인이 필요해요 · 마치면 이어서 가져와요");
                return;
            }
            // A redirect that slipped past the check above: stop before anything is shown or typed, and say which host it was.
            view.stopLoading();
            Toast.makeText(LabActivity.this, "막힌 주소: " + page.getHost(), Toast.LENGTH_LONG).show();
            if (!main) return;
            if (view.canGoBack()) view.goBack(); else view.loadUrl(LabPlugin.HOME);
        }

        @Override
        public void onReceivedError(WebView view, WebResourceRequest request, android.webkit.WebResourceError error) {
            // No connection while Volink's screen covers 1365: try again, then say so (the gauge goes).
            if (main && request.isForMainFrame() && covered()) connectionLost();
        }

        @Override
        public void onPageFinished(WebView view, String url) {
            if (!main) return;
            lastFinished = System.currentTimeMillis();
            if (dropped > 0 && covered() && coverSpin.getVisibility() == View.VISIBLE) { dropped = 0; coverLoading(both ? "1365에서 가져오는 중이에요" : "신청 내역을 확인하고 있어요"); timer.post(gaugeTick); }
            Uri page = Uri.parse(url);
            where.setText(page.getHost() == null ? "" : page.getHost());
            updateTake();
            maybeStartHarvest();
        }
    }

    /** An intent:// link (a sign-in app): open the app, or its web fallback, or its store page. */
    private void openApp(String link) {
        try {
            Intent intent = Intent.parseUri(link, Intent.URI_INTENT_SCHEME);
            intent.addCategory(Intent.CATEGORY_BROWSABLE);
            intent.setComponent(null);
            intent.setSelector(null);
            try { startActivity(intent); return; } catch (Exception notInstalled) { /* below */ }
            String fallback = intent.getStringExtra("browser_fallback_url");
            if (fallback != null && allowed(Uri.parse(fallback)) && popup != null) { popup.loadUrl(fallback); return; }
            if (fallback != null && allowed(Uri.parse(fallback))) { web.loadUrl(fallback); return; }
            if (intent.getPackage() != null) startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=" + intent.getPackage())));
        } catch (Exception e) {
            Toast.makeText(LabActivity.this, "인증 앱을 열지 못했어요", Toast.LENGTH_SHORT).show();
        }
    }

    /** 1365 (also over http, which 1365 sometimes redirects through). */
    static boolean is1365(Uri url) {
        String host = url.getHost();
        String scheme = url.getScheme();
        return ("https".equals(scheme) || "http".equals(scheme)) && host != null && (host.equals("1365.go.kr") || host.endsWith(".1365.go.kr"));
    }

    /**
     * Sign-in services 1365's 간편인증 may pass through (2026-11-07, white screen after 카카오 인증): government sign-in
     * (*.go.kr) and the 간편인증 companies. Only https. Checked on the phone with the host shown when something is stopped.
     */
    private static final String[] AUTH_HOSTS = { "go.kr", "kakao.com", "naver.com", "toss.im", "tosspayments.com", "payco.com",
            "kbstar.com", "shinhan.com", "samsungpass.com", "pass.go.kr", "passauth.co.kr", "kcb.co.kr", "niceid.co.kr", "nice.co.kr",
            "sktelecom.com", "kt.com", "uplus.co.kr", "yessign.or.kr", "kftc.or.kr", "signkorea.com", "dreamsecurity.com", "raonsecure.com" };

    static boolean allowed(Uri url) {
        if (is1365(url)) return true;
        String host = url.getHost();
        if (!"https".equals(url.getScheme()) || host == null) return false;
        for (String suffix : AUTH_HOSTS) if (host.equals(suffix) || host.endsWith("." + suffix)) return true;
        return false;
    }

    /**
     * Log out of 1365 on this phone: every cookie (the 1365 login is a cookie; the Volink app keeps none: its token is not a
     * cookie). 2026-11-30 (기기 확인): no longer WebStorage.deleteAllData() — the app's own pages share that storage, so it
     * also deleted Volink's saved login and the person was logged out of Volink after every 1365 window. The 1365 pages'
     * own storage is cleared from inside the 1365 window instead ({@link #clearPageStorage}).
     */
    static void forget1365() {
        CookieManager cookies = CookieManager.getInstance();
        cookies.removeSessionCookies(null);
        cookies.removeAllCookies(null);
        cookies.flush();
    }

    /** The 1365 page's local and session storage (its own origin only), when the window closes without 로그인 유지. */
    private void clearPageStorage() {
        if (web == null) return;
        try { web.evaluateJavascript("try{localStorage.clear();sessionStorage.clear()}catch(e){}", null); } catch (RuntimeException ignored) { /* page gone */ }
    }

    @Override
    protected void onDestroy() {
        // Log out of 1365 and leave nothing behind: every cookie (the Volink app itself keeps none: its token is not a cookie),
        // the 1365 sites' web storage, this screen's cache, form data and history.
        if (keep) CookieManager.getInstance().flush(); // 로그인 유지: the 1365 login stays on this phone only (설정 › 1365 로그아웃)
        else { clearPageStorage(); forget1365(); }
        timer.removeCallbacks(gaugeTick);
        timer.removeCallbacks(checkStep);
        timer.removeCallbacks(harvestTick);
        timer.removeCallbacks(applyTick);
        timer.removeCallbacks(otherTick);
        closePopup();
        if (web != null) {
            web.stopLoading();
            web.clearCache(true);
            web.clearFormData();
            web.clearHistory();
            web.destroy();
        }
        super.onDestroy();
    }
}
