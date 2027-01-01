package ru.main.spbplus;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.net.Uri;
import android.net.http.SslError;
import android.os.Bundle;
import android.util.Log;
import android.view.View;
import android.view.Window;
import android.webkit.CookieManager;
import android.webkit.SslErrorHandler;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebStorage;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import java.util.concurrent.atomic.AtomicBoolean;

public class LoginActivity extends Activity {
    private static final String TAG = "DnevnikLogin";
    private static final String DNEVNIK_URL = "https://dnevnik2.petersburgedu.ru";
    private final Api api = new Api(null);
    private SharedPreferences prefs;
    private final AtomicBoolean isFinished = new AtomicBoolean(false);
    private String badToken;

    private WebView web;
    private ProgressBar progressBar;
    private TextView tvStatus;
    private Button btnRetry;

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        requestWindowFeature(Window.FEATURE_NO_TITLE);

        prefs = getSharedPreferences("dnevnik", MODE_PRIVATE);

        boolean forceRelogin = getIntent().getBooleanExtra("force_relogin", false);
        boolean clearSession = getIntent().getBooleanExtra("clear_session", false);
        String savedToken = prefs.getString("token", null);
        badToken = getIntent().getStringExtra("bad_token");
        if (badToken == null) badToken = savedToken;
        if (badToken != null) badToken = badToken.trim();

        // Токен из прошлой сессии пускаем дальше только если он ещё не истёк.
        if (!forceRelogin && TokenUtils.isUsable(savedToken)) {
            openDiary();
            return;
        }
        if (savedToken != null) {
            prefs.edit().remove("token").remove("token_time").apply();
        }

        if (clearSession) {
            CookieManager.getInstance().removeAllCookies(value -> {});
            CookieManager.getInstance().flush();
            WebStorage.getInstance().deleteAllData();
        } else {
            clearStaleDnevnikSession();
        }

        FrameLayout root = new FrameLayout(this);

        web = new WebView(this);
        root.addView(web, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        LinearLayout loadingLayout = new LinearLayout(this);
        loadingLayout.setOrientation(LinearLayout.VERTICAL);
        loadingLayout.setGravity(android.view.Gravity.CENTER);
        int pad = (int) (24 * getResources().getDisplayMetrics().density);
        loadingLayout.setPadding(pad, pad, pad, pad);

        progressBar = new ProgressBar(this);
        loadingLayout.addView(progressBar);

        tvStatus = new TextView(this);
        tvStatus.setText("Подключение к Госуслугам...");
        tvStatus.setTextSize(15);
        tvStatus.setGravity(android.view.Gravity.CENTER);
        tvStatus.setPadding(0, (int) (12 * getResources().getDisplayMetrics().density), 0, 0);
        loadingLayout.addView(tvStatus);

        btnRetry = new Button(this);
        btnRetry.setText("Повторить");
        btnRetry.setVisibility(View.GONE);
        btnRetry.setOnClickListener(v -> startLogin());
        loadingLayout.addView(btnRetry);

        root.addView(loadingLayout, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        setContentView(root);

        WebSettings ws = web.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setDomStorageEnabled(true);
        ws.setDatabaseEnabled(true);
        ws.setCacheMode(WebSettings.LOAD_DEFAULT);
        ws.setJavaScriptCanOpenWindowsAutomatically(true);

        String ua = ws.getUserAgentString().replace("; wv", "");
        ws.setUserAgentString(ua);

        CookieManager cm = CookieManager.getInstance();
        cm.setAcceptCookie(true);
        cm.setAcceptThirdPartyCookies(web, true);

        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onProgressChanged(WebView view, int newProgress) {
                if (newProgress > 15) {
                    progressBar.setVisibility(View.GONE);
                    tvStatus.setVisibility(View.GONE);
                }
            }
        });

        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                String url = request.getUrl().toString();
                if (checkTokenAndOpen(url)) {
                    view.stopLoading();
                    return true;
                }
                return false;
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, String url) {
                if (checkTokenAndOpen(url)) {
                    view.stopLoading();
                    return true;
                }
                return false;
            }

            @Override
            public void onPageStarted(WebView view, String url, Bitmap favicon) {
                super.onPageStarted(view, url, favicon);
                progressBar.setVisibility(View.GONE);
                tvStatus.setVisibility(View.GONE);

                if (checkTokenAndOpen(url)) {
                    view.stopLoading();
                }
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                super.onPageFinished(view, url);
                progressBar.setVisibility(View.GONE);
                tvStatus.setVisibility(View.GONE);

                CookieManager.getInstance().flush();

                if (checkTokenAndOpen(url)) {
                    return;
                }

                // Дополнительная проверка на случай если токен лег в куки
                checkCookies();

                // Проверка LocalStorage
                if (url != null && url.contains("dnevnik2.petersburgedu.ru")) {
                    view.evaluateJavascript(
                        "(function() { return localStorage.getItem('token') || localStorage.getItem('jwt') || localStorage.getItem('X-JWT-Token'); })();",
                        val -> {
                            if (val != null && !val.equals("null") && val.length() > 30) {
                                String clean = val.replace("\"", "").trim();
                                if (clean.startsWith("eyJ")) {
                                    onTokenFound(clean);
                                }
                            }
                        }
                    );
                }
            }

            @Override
            public void onReceivedSslError(WebView view, SslErrorHandler handler, SslError error) {
                // Никакого proceed(): невалидный сертификат — это MITM, соединение рвём.
                handler.cancel();
                progressBar.setVisibility(View.GONE);
                tvStatus.setVisibility(View.VISIBLE);
                tvStatus.setText("Ошибка проверки сертификата сервера. Соединение отклонено.");
                btnRetry.setVisibility(View.VISIBLE);
            }

            @Override
            public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
                super.onReceivedError(view, request, error);
                if (request != null && request.isForMainFrame() && !isFinished.get()) {
                    progressBar.setVisibility(View.GONE);
                    tvStatus.setVisibility(View.VISIBLE);
                    tvStatus.setText("Не удалось загрузить страницу входа. Проверьте подключение.");
                    btnRetry.setVisibility(View.VISIBLE);
                }
            }
        });

        startLogin();
    }

    // Мгновенный захват x-access-token из адреса редиректа
    private boolean checkTokenAndOpen(String url) {
        if (url == null || isFinished.get()) return false;

        try {
            Uri uri = Uri.parse(url);
            String jwt = uri.getQueryParameter("x-access-token");
            if (jwt != null && onTokenFound(jwt)) {
                return true;
            }
            String t = uri.getQueryParameter("token");
            if (t != null && onTokenFound(t)) {
                return true;
            }
        } catch (Exception ignored) {}

        // Резервный поиск по подстроке
        if (url.contains("x-access-token=eyJ")) {
            try {
                int start = url.indexOf("x-access-token=") + "x-access-token=".length();
                int end = url.indexOf("&", start);
                String jwt = (end == -1) ? url.substring(start) : url.substring(start, end);
                jwt = Uri.decode(jwt);
                if (onTokenFound(jwt)) {
                    return true;
                }
            } catch (Exception ignored) {}
        }

        return false;
    }

    private void checkCookies() {
        if (isFinished.get()) return;
        String cookies = CookieManager.getInstance().getCookie(DNEVNIK_URL);
        if (cookies != null) {
            for (String cookie : cookies.split(";")) {
                String[] pair = cookie.trim().split("=", 2);
                if (pair.length == 2) {
                    String name = pair[0].trim();
                    String val = pair[1].trim();
                    if ((name.equalsIgnoreCase("X-JWT-Token") || name.equalsIgnoreCase("token"))
                            && onTokenFound(val)) {
                        return;
                    }
                }
            }
        }
    }

    // Убираем старый токен из cookie/localStorage дневника, чтобы после
    // перелогина WebView не подхватил протухшую сессию по кругу.
    private void clearStaleDnevnikSession() {
        try {
            CookieManager cm = CookieManager.getInstance();
            String cookies = cm.getCookie(DNEVNIK_URL);
            if (cookies != null) {
                for (String cookie : cookies.split(";")) {
                    int eq = cookie.indexOf('=');
                    if (eq <= 0) continue;
                    String name = cookie.substring(0, eq).trim();
                    if (name.isEmpty()) continue;
                    cm.setCookie(DNEVNIK_URL, name + "=; Max-Age=0; Path=/");
                }
            }
            cm.flush();
            WebStorage.getInstance().deleteOrigin(DNEVNIK_URL);
        } catch (Exception ignored) {}
    }

    private void startLogin() {
        isFinished.set(false);
        btnRetry.setVisibility(View.GONE);
        progressBar.setVisibility(View.VISIBLE);
        tvStatus.setVisibility(View.VISIBLE);
        tvStatus.setText("Подключение к Госуслугам...");

        new Thread(() -> {
            try {
                String url = api.getEsiaLoginUrl();
                runOnUiThread(() -> web.loadUrl(url));
            } catch (Exception e) {
                Log.e(TAG, "Не удалось получить ссылку входа: " + e.getClass().getSimpleName());
                runOnUiThread(() -> {
                    progressBar.setVisibility(View.GONE);
                    tvStatus.setText("Ошибка сети. Проверьте подключение.\n" + e.getMessage());
                    btnRetry.setVisibility(View.VISIBLE);
                });
            }
        }).start();
    }

    private boolean onTokenFound(String token) {
        if (token == null) return false;
        String clean = token.trim();
        // Отсекаем протухший токен, повторно вытащенный из cookie/localStorage,
        // и тот же самый токен, который только что получил 401 от API.
        if (!TokenUtils.isUsable(clean)) return false;
        if (clean.equals(badToken)) return false;

        if (isFinished.compareAndSet(false, true)) {
            Log.i(TAG, "Токен принят, открываю дневник");
            CookieManager.getInstance().flush();
            prefs.edit()
                 .putString("token", clean)
                 .putLong("token_time", System.currentTimeMillis())
                 .apply();

            runOnUiThread(this::openDiary);
        }
        return true;
    }

    private void openDiary() {
        Intent intent = new Intent(this, DiaryActivity.class);
        intent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_NEW_TASK);
        startActivity(intent);
        finish();
    }
}