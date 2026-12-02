package uz.yangidunyo.ishxona;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.os.Message;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.CookieManager;
import android.webkit.GeolocationPermissions;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;

import java.net.URISyntaxException;

/**
 * Yangi Dunyo — Telegram Mini App'ning Android o'rami.
 * Ilova saytni WebView ichida ochadi. Kirish faqat Telegram bot orqali tasdiqlanadi
 * (veb ilova "YangiDunyoApk" belgisini ko'rib, bot orqali kirish ekranini ko'rsatadi).
 */
public class MainActivity extends Activity {

    static final String HOME = "https://javoxirmedia0701-cpu.github.io/yangi-dunyo-app/";
    static final String APP_HOST = "javoxirmedia0701-cpu.github.io";
    static final String APP_PATH = "/yangi-dunyo-app";

    private static final int REQ_LOCATION = 41;
    private static final int REQ_FILE = 42;

    private WebView web;
    private String pendingGeoOrigin;
    private GeolocationPermissions.Callback pendingGeoCallback;
    private ValueCallback<Uri[]> fileCallback;
    private boolean pageFailed;

    @SuppressLint({"SetJavaScriptEnabled", "AddJavascriptInterface"})
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        setTheme(R.style.AppTheme);
        super.onCreate(savedInstanceState);

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.parseColor("#F4F6FB"));
        web = new WebView(this);
        root.addView(web, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        setContentView(root);

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setGeolocationEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setSupportMultipleWindows(true);
        s.setJavaScriptCanOpenWindowsAutomatically(true);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(true);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        s.setTextZoom(100);
        s.setUserAgentString(s.getUserAgentString() + " YangiDunyoApk/" + BuildConfig.VERSION_NAME);

        CookieManager.getInstance().setAcceptCookie(true);
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true);

        web.addJavascriptInterface(new Bridge(), "GYApk");
        web.setWebViewClient(new Client());
        web.setWebChromeClient(new Chrome());
        web.setOverScrollMode(View.OVER_SCROLL_NEVER);

        if (savedInstanceState != null) {
            web.restoreState(savedInstanceState);
        } else {
            web.loadUrl(HOME);
        }
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        if (web != null) web.saveState(outState);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        // Bot "Ilovaga qaytish" havolasi orqali qaytildi — kirish so'rovini darhol tekshirtiramiz.
        if (web != null) {
            web.evaluateJavascript("try{window.__gyApkResume&&window.__gyApkResume()}catch(e){}", null);
        }
    }

    @Override
    public void onBackPressed() {
        if (web != null && web.canGoBack()) {
            web.goBack();
        } else {
            super.onBackPressed();
        }
    }

    @Override
    protected void onDestroy() {
        if (web != null) {
            web.destroy();
            web = null;
        }
        super.onDestroy();
    }

    // ---------------------------------------------------------------- tashqi havolalar

    static boolean isAppUrl(Uri u) {
        if (u == null) return false;
        String scheme = u.getScheme();
        if (!"https".equalsIgnoreCase(scheme)) return false;
        String host = u.getHost();
        String path = u.getPath() == null ? "" : u.getPath();
        return APP_HOST.equalsIgnoreCase(host) && path.startsWith(APP_PATH);
    }

    void openExternal(String url) {
        if (url == null || url.isEmpty()) return;
        try {
            Intent i;
            if (url.startsWith("intent:")) {
                i = Intent.parseUri(url, Intent.URI_INTENT_SCHEME);
                i.addCategory(Intent.CATEGORY_BROWSABLE);
                i.setComponent(null);
                i.setSelector(null);
                try {
                    startActivity(i);
                } catch (ActivityNotFoundException e) {
                    String fallback = i.getStringExtra("browser_fallback_url");
                    if (fallback != null) openExternal(fallback);
                }
                return;
            }
            Uri u = Uri.parse(url);
            if ("tg".equalsIgnoreCase(u.getScheme()) || isTelegramWeb(u)) {
                openTelegram(u);
                return;
            }
            i = new Intent(Intent.ACTION_VIEW, u);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
        } catch (URISyntaxException | ActivityNotFoundException e) {
            // ochadigan ilova yo'q — jim o'tamiz
        }
    }

    static boolean isTelegramWeb(Uri u) {
        String h = u.getHost();
        return h != null && (h.equalsIgnoreCase("t.me") || h.equalsIgnoreCase("telegram.me"));
    }

    /** t.me/<bot>?start=X → tg://resolve?domain=<bot>&start=X, Telegram o'rnatilgan bo'lsa to'g'ridan-to'g'ri ochiladi. */
    void openTelegram(Uri u) {
        Uri target = u;
        if (isTelegramWeb(u)) {
            String p = u.getPath() == null ? "" : u.getPath().replaceAll("^/+", "");
            if (!p.isEmpty() && !p.contains("/") && !p.startsWith("+") && !p.equals("joinchat")) {
                Uri.Builder b = new Uri.Builder().scheme("tg").authority("resolve")
                        .appendQueryParameter("domain", p);
                String start = u.getQueryParameter("start");
                if (start != null) b.appendQueryParameter("start", start);
                target = b.build();
            }
        }
        try {
            Intent i = new Intent(Intent.ACTION_VIEW, target);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
        } catch (ActivityNotFoundException e) {
            if (target != u) {
                try {
                    Intent i = new Intent(Intent.ACTION_VIEW, u);
                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    startActivity(i);
                } catch (ActivityNotFoundException ignored) { }
            }
        }
    }

    // ---------------------------------------------------------------- JS ko'prigi

    class Bridge {
        @JavascriptInterface
        public void openExternal(final String url) {
            runOnUiThread(() -> MainActivity.this.openExternal(url));
        }

        @JavascriptInterface
        public String version() {
            return BuildConfig.VERSION_NAME;
        }

        @JavascriptInterface
        public void exit() {
            runOnUiThread(MainActivity.this::finish);
        }

        @JavascriptInterface
        public void reload() {
            runOnUiThread(() -> { if (web != null) web.loadUrl(HOME); });
        }
    }

    // ---------------------------------------------------------------- WebViewClient

    class Client extends WebViewClient {
        @Override
        public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
            Uri u = request.getUrl();
            if (isAppUrl(u)) return false;
            String scheme = u.getScheme() == null ? "" : u.getScheme().toLowerCase();
            if (scheme.equals("about") || scheme.equals("blob") || scheme.equals("data")) return false;
            openExternal(u.toString());
            return true;
        }

        @Override
        public void onPageStarted(WebView view, String url, Bitmap favicon) {
            pageFailed = false;
        }

        @Override
        public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
            if (request.isForMainFrame()) {
                pageFailed = true;
                view.loadDataWithBaseURL(HOME, OFFLINE_HTML, "text/html", "utf-8", null);
            }
        }
    }

    static final String OFFLINE_HTML =
            "<!doctype html><html><head><meta charset='utf-8'><meta name='viewport' content='width=device-width,initial-scale=1'>" +
            "<style>body{margin:0;min-height:100vh;display:flex;align-items:center;justify-content:center;background:#F4F6FB;" +
            "font-family:system-ui,sans-serif;color:#17233d;padding:24px;box-sizing:border-box;text-align:center}" +
            ".c{background:#fff;border-radius:22px;padding:28px 22px;max-width:340px;box-shadow:0 14px 34px rgba(23,35,61,.08)}" +
            "h2{margin:0 0 8px;font-size:19px}p{color:#6b7790;font-size:14px;line-height:1.5;margin:0 0 18px}" +
            "button{width:100%;border:0;border-radius:14px;padding:15px;background:#2563eb;color:#fff;font-size:15px;font-weight:700}</style></head>" +
            "<body><div class='c'><div style='font-size:40px'>📡</div><h2>Internet yo‘q</h2>" +
            "<p>Ulanishni tekshiring va qaytadan urinib ko‘ring.</p>" +
            "<button onclick='GYApk.reload()'>Qayta urinish</button></div></body></html>";

    // ---------------------------------------------------------------- WebChromeClient

    class Chrome extends WebChromeClient {
        @Override
        public void onGeolocationPermissionsShowPrompt(String origin, GeolocationPermissions.Callback callback) {
            if (hasLocationPermission()) {
                callback.invoke(origin, true, false);
                return;
            }
            pendingGeoOrigin = origin;
            pendingGeoCallback = callback;
            requestPermissions(new String[]{
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION}, REQ_LOCATION);
        }

        @Override
        public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback, FileChooserParams params) {
            if (fileCallback != null) fileCallback.onReceiveValue(null);
            fileCallback = callback;
            Intent pick = new Intent(Intent.ACTION_GET_CONTENT);
            pick.addCategory(Intent.CATEGORY_OPENABLE);
            pick.setType("image/*");
            if (params != null && params.getMode() == FileChooserParams.MODE_OPEN_MULTIPLE) {
                pick.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
            }
            try {
                startActivityForResult(Intent.createChooser(pick, "Surat tanlash"), REQ_FILE);
            } catch (ActivityNotFoundException e) {
                fileCallback = null;
                callback.onReceiveValue(null);
                return false;
            }
            return true;
        }

        /** window.open(...) va target=_blank havolalari — tashqi ilovada ochiladi. */
        @Override
        public boolean onCreateWindow(WebView view, boolean isDialog, boolean isUserGesture, Message resultMsg) {
            WebView probe = new WebView(MainActivity.this);
            probe.setWebViewClient(new WebViewClient() {
                @Override
                public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                    Uri u = r.getUrl();
                    if (isAppUrl(u)) web.loadUrl(u.toString());
                    else openExternal(u.toString());
                    v.post(v::destroy);
                    return true;
                }
            });
            WebView.WebViewTransport t = (WebView.WebViewTransport) resultMsg.obj;
            t.setWebView(probe);
            resultMsg.sendToTarget();
            return true;
        }
    }

    boolean hasLocationPermission() {
        return checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
                || checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_LOCATION && pendingGeoCallback != null) {
            boolean ok = hasLocationPermission();
            pendingGeoCallback.invoke(pendingGeoOrigin, ok, false);
            pendingGeoCallback = null;
            pendingGeoOrigin = null;
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_FILE || fileCallback == null) return;
        Uri[] result = null;
        if (resultCode == RESULT_OK && data != null) {
            if (data.getClipData() != null) {
                int n = data.getClipData().getItemCount();
                result = new Uri[n];
                for (int k = 0; k < n; k++) result[k] = data.getClipData().getItemAt(k).getUri();
            } else if (data.getData() != null) {
                result = new Uri[]{data.getData()};
            }
        }
        fileCallback.onReceiveValue(result);
        fileCallback = null;
    }
}
