package uz.subtitr.kamera;

import android.Manifest;
import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.media.AudioManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.util.Base64;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.PermissionRequest;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;

import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;

/**
 * Kamera + jonli subtitr.
 * UI (kamera, canvas, video yozish) WebView ichida, assets/index.html da.
 * Ovozni matnga aylantirish Android'ning SpeechRecognizer'i orqali (WebView'da Web Speech API yo'q).
 */
public class MainActivity extends Activity {

    private static final String HOST = "kamera.local";
    private static final int REQ_PERMS = 7;
    private static final int[] MUTE_STREAMS = {AudioManager.STREAM_MUSIC, AudioManager.STREAM_NOTIFICATION, AudioManager.STREAM_SYSTEM};

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Handler loop = new Handler(Looper.getMainLooper()); // faqat qayta ishga tushirish uchun
    private WebView web;
    private SpeechRecognizer recognizer;
    private boolean listening = false;
    private boolean muted = false;
    private String lang = "uz-UZ";
    private PermissionRequest pendingRequest;

    private OutputStream fileOut;
    private String fileWhere = "";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        getWindow().setStatusBarColor(Color.parseColor("#0b0b0d"));
        getWindow().setNavigationBarColor(Color.parseColor("#0b0b0d"));

        web = new WebView(this);
        web.setBackgroundColor(Color.parseColor("#0b0b0d"));
        setContentView(web);

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setAllowFileAccess(false);

        // index.html ni https://kamera.local/ manzilidan beramiz: https bo'lgani uchun kamera ruxsat etiladi
        web.setWebViewClient(new WebViewClient() {
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                Uri u = request.getUrl();
                if (HOST.equals(u.getHost())) {
                    String path = u.getPath();
                    if (path == null || path.equals("/") || path.isEmpty()) path = "/index.html";
                    try {
                        InputStream in = getAssets().open(path.substring(1));
                        String mime = path.endsWith(".html") ? "text/html" : path.endsWith(".js") ? "text/javascript"
                                : path.endsWith(".css") ? "text/css" : "application/octet-stream";
                        return new WebResourceResponse(mime, "utf-8", in);
                    } catch (Exception e) {
                        return new WebResourceResponse("text/plain", "utf-8", 404, "Not Found", null, null);
                    }
                }
                return null;
            }
        });

        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onPermissionRequest(final PermissionRequest request) {
                ui.post(() -> {
                    if (hasPerms()) {
                        request.grant(request.getResources());
                    } else {
                        pendingRequest = request;
                        askPerms();
                    }
                });
            }
        });

        web.addJavascriptInterface(new Bridge(), "AndroidBridge");
        web.loadUrl("https://" + HOST + "/index.html");
        askPerms();
    }

    // ---------- ruxsatlar ----------
    private boolean hasPerms() {
        if (Build.VERSION.SDK_INT < 23) return true;
        return checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
                && checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
    }

    private void askPerms() {
        if (Build.VERSION.SDK_INT >= 23 && !hasPerms()) {
            requestPermissions(new String[]{Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO}, REQ_PERMS);
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (pendingRequest != null) {
            if (hasPerms()) pendingRequest.grant(pendingRequest.getResources());
            else {
                pendingRequest.deny();
                Toast.makeText(this, "Kamera va mikrofonga ruxsat kerak", Toast.LENGTH_LONG).show();
            }
            pendingRequest = null;
        }
    }

    // ---------- ovozni matnga aylantirish ----------
    private final RecognitionListener listener = new RecognitionListener() {
        @Override public void onReadyForSpeech(Bundle params) { emit("ready", ""); }
        @Override public void onBeginningOfSpeech() { }
        @Override public void onRmsChanged(float rmsdB) { }
        @Override public void onBufferReceived(byte[] buffer) { }
        @Override public void onEndOfSpeech() { }
        @Override public void onEvent(int eventType, Bundle params) { }

        @Override
        public void onPartialResults(Bundle b) {
            String t = first(b);
            if (t != null && !t.isEmpty()) emit("partial", t);
        }

        @Override
        public void onResults(Bundle b) {
            String t = first(b);
            emit("final", t == null ? "" : t);
            restart(50);
        }

        @Override
        public void onError(int error) {
            emit("error", String.valueOf(error));
            // 9 = ruxsat yo'q, 12/13 = til qo'llanmaydi: qayta urinmaymiz
            if (error == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS || error == 12 || error == 13) {
                stopListening();
                return;
            }
            if (error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY) {
                try { recognizer.cancel(); } catch (Exception ignored) { }
                restart(400);
            } else if (error == SpeechRecognizer.ERROR_NETWORK || error == SpeechRecognizer.ERROR_NETWORK_TIMEOUT) {
                restart(1500);
            } else {
                restart(120);
            }
        }
    };

    private static String first(Bundle b) {
        if (b == null) return null;
        ArrayList<String> list = b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
        return (list == null || list.isEmpty()) ? null : list.get(0);
    }

    private void startListening() {
        if (!listening) return;
        if (recognizer == null) {
            recognizer = SpeechRecognizer.createSpeechRecognizer(this);
            recognizer.setRecognitionListener(listener);
        }
        Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE, lang);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, lang);
        i.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true);
        i.putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1);
        i.putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, getPackageName());
        i.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1200L);
        try {
            recognizer.startListening(i);
        } catch (Exception e) {
            restart(500);
        }
    }

    private void restart(long delayMs) {
        if (listening) loop.postDelayed(this::startListening, delayMs);
    }

    private void stopListening() {
        listening = false;
        loop.removeCallbacksAndMessages(null);
        if (recognizer != null) {
            try { recognizer.cancel(); } catch (Exception ignored) { }
        }
        setMuted(false);
    }

    /** Har qayta ishga tushganda "bip" ovozi videoga tushmasligi uchun tizim ovozlarini vaqtincha o'chiramiz. */
    private void setMuted(boolean m) {
        if (muted == m || Build.VERSION.SDK_INT < 23) return;
        AudioManager am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
        for (int st : MUTE_STREAMS) {
            try {
                am.adjustStreamVolume(st, m ? AudioManager.ADJUST_MUTE : AudioManager.ADJUST_UNMUTE, 0);
            } catch (Exception ignored) { }
        }
        muted = m;
    }

    private void emit(final String type, final String text) {
        final String js = "window.onNativeSpeech&&window.onNativeSpeech('" + type + "'," + JSONObject.quote(text) + ")";
        ui.post(() -> web.evaluateJavascript(js, null));
    }

    // ---------- JS ko'prigi ----------
    private class Bridge {
        @JavascriptInterface
        public boolean hasSpeech() {
            return SpeechRecognizer.isRecognitionAvailable(MainActivity.this);
        }

        @JavascriptInterface
        public void startSpeech(final String language) {
            ui.post(() -> {
                lang = (language == null || language.isEmpty()) ? "uz-UZ" : language;
                listening = true;
                setMuted(true);
                startListening();
            });
        }

        @JavascriptInterface
        public void stopSpeech() {
            ui.post(MainActivity.this::stopListening);
        }

        @JavascriptInterface
        public void toast(final String msg) {
            ui.post(() -> Toast.makeText(MainActivity.this, msg, Toast.LENGTH_LONG).show());
        }

        @JavascriptInterface
        public void copy(String text) {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("matn", text));
        }

        /** Fayl ochadi. Bo'sh satr = muvaffaqiyat, aks holda xato matni. */
        @JavascriptInterface
        public String beginFile(String name, String mime) {
            try {
                closeFile();
                boolean video = mime != null && mime.startsWith("video/");
                if (Build.VERSION.SDK_INT >= 29) {
                    ContentValues v = new ContentValues();
                    v.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
                    v.put(MediaStore.MediaColumns.MIME_TYPE, mime);
                    String dir = (video ? Environment.DIRECTORY_MOVIES : Environment.DIRECTORY_DOWNLOADS) + "/Kamera Subtitr";
                    v.put(MediaStore.MediaColumns.RELATIVE_PATH, dir);
                    Uri col = video ? MediaStore.Video.Media.EXTERNAL_CONTENT_URI : MediaStore.Downloads.EXTERNAL_CONTENT_URI;
                    Uri uri = getContentResolver().insert(col, v);
                    if (uri == null) return "Faylni yaratib bo'lmadi";
                    fileOut = getContentResolver().openOutputStream(uri);
                    fileWhere = dir + "/" + name;
                } else {
                    File dir = getExternalFilesDir(video ? Environment.DIRECTORY_MOVIES : Environment.DIRECTORY_DOWNLOADS);
                    if (dir == null) return "Xotira topilmadi";
                    dir.mkdirs();
                    File f = new File(dir, name);
                    fileOut = new FileOutputStream(f);
                    fileWhere = f.getAbsolutePath();
                }
                return fileOut == null ? "Faylni ochib bo'lmadi" : "";
            } catch (Exception e) {
                return "Xato: " + e.getMessage();
            }
        }

        @JavascriptInterface
        public boolean appendChunk(String b64) {
            try {
                if (fileOut == null) return false;
                fileOut.write(Base64.decode(b64, Base64.DEFAULT));
                return true;
            } catch (Exception e) {
                return false;
            }
        }

        @JavascriptInterface
        public String endFile() {
            closeFile();
            return fileWhere;
        }
    }

    private void closeFile() {
        if (fileOut != null) {
            try { fileOut.flush(); fileOut.close(); } catch (Exception ignored) { }
            fileOut = null;
        }
    }

    // ---------- hayot sikli ----------
    @Override
    protected void onPause() {
        super.onPause();
        setMuted(false);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (listening) setMuted(true);
    }

    @Override
    protected void onDestroy() {
        stopListening();
        if (recognizer != null) {
            try { recognizer.destroy(); } catch (Exception ignored) { }
            recognizer = null;
        }
        closeFile();
        if (web != null) web.destroy();
        super.onDestroy();
    }
}
