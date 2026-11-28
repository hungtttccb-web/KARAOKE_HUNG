package vn.ptage.karaoke;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Intent;
import android.media.RingtoneManager;
import android.net.Uri;
import android.provider.MediaStore;
import android.webkit.ValueCallback;
import androidx.core.content.FileProvider;
import java.io.File;
import android.content.Context;
import android.content.DialogInterface;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

public class MainActivity extends Activity {
    private static final String PREFS = "karaoke";
    private static final String KEY_SERVER = "server";
    private static final String SETUP_URL = "file:///android_asset/setup.html";
    private static final int DEFAULT_PORT = 3000;

    private WebView web;
    private FrameLayout root;
    private View customView;
    private WebChromeClient.CustomViewCallback customCallback;
    private final AtomicBoolean scanning = new AtomicBoolean(false);
    private static final int PICK_IMAGE = 42;
    private ValueCallback<Uri[]> filePathCallback;
    private Uri cameraUri;

    @SuppressLint({"SetJavaScriptEnabled", "AddJavascriptInterface"})
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        root = new FrameLayout(this);
        root.setBackgroundColor(Color.parseColor("#0B0B1A"));
        web = new WebView(this);
        web.setBackgroundColor(Color.parseColor("#0B0B1A"));
        root.addView(web, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        setContentView(root);

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setLoadWithOverviewMode(true);
        s.setUseWideViewPort(true);
        s.setSupportZoom(false);
        s.setCacheMode(WebSettings.LOAD_DEFAULT);
        if (Build.VERSION.SDK_INT >= 21) s.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        s.setUserAgentString(s.getUserAgentString() + " KaraokePTAGE-Android/1.0");

        web.addJavascriptInterface(new Bridge(), "KaraokeApp");
        web.setWebViewClient(new Client());
        web.setWebChromeClient(new Chrome());

        String saved = getServer();
        if (saved.length() > 0) web.loadUrl(saved + "/mobile");
        else web.loadUrl(SETUP_URL);

        // Android 13+: xin quyền hiện thông báo (báo đến lượt hát khi tắt màn hình)
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission("android.permission.POST_NOTIFICATIONS") != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 7);
        }
        KeepAliveService.start(this);
    }

    static final String TURN_CHANNEL = "turn_alert";

    /** Thông báo đến lượt hát: rung + chuông, hiện cả khi màn hình đang tắt */
    void showTurnNotification(String title, String text) {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        Intent open = new Intent(this, MainActivity.class);
        open.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        int flags = Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT : PendingIntent.FLAG_UPDATE_CURRENT;
        PendingIntent pi = PendingIntent.getActivity(this, 1, open, flags);
        Notification.Builder b;
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel(TURN_CHANNEL, "Báo đến lượt hát", NotificationManager.IMPORTANCE_HIGH);
            ch.enableVibration(true);
            ch.setVibrationPattern(new long[]{0, 400, 150, 400, 150, 700});
            nm.createNotificationChannel(ch);
            b = new Notification.Builder(this, TURN_CHANNEL);
        } else {
            b = new Notification.Builder(this);
            b.setPriority(Notification.PRIORITY_HIGH);
            b.setVibrate(new long[]{0, 400, 150, 400, 150, 700});
            b.setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION));
        }
        b.setSmallIcon(android.R.drawable.ic_lock_silent_mode_off)
                .setContentTitle(title)
                .setContentText(text)
                .setAutoCancel(true)
                .setContentIntent(pi);
        try {
            nm.notify(2001, b.build());
        } catch (Exception ignored) { }
    }

    private SharedPreferences prefs() { return getSharedPreferences(PREFS, Context.MODE_PRIVATE); }
    private String getServer() { return prefs().getString(KEY_SERVER, ""); }
    private void setServer(String base) { prefs().edit().putString(KEY_SERVER, base).apply(); }

    static String normalize(String input) {
        if (input == null) return "";
        String u = input.trim();
        if (u.length() == 0) return "";
        if (!u.startsWith("http://") && !u.startsWith("https://")) u = "http://" + u;
        // bỏ phần đường dẫn (/mobile, /...) chỉ giữ http://host:port
        int start = u.indexOf("://") + 3;
        int slash = u.indexOf('/', start);
        if (slash >= 0) u = u.substring(0, slash);
        String hostPort = u.substring(start);
        if (hostPort.indexOf(':') < 0) u = u + ":" + DEFAULT_PORT;
        return u;
    }

    private void js(final String code) {
        runOnUiThread(new Runnable() { public void run() { web.evaluateJavascript(code, null); } });
    }

    private static String quote(String s) { return JSONObject.quote(s == null ? "" : s); }

    /** Kiểm tra máy chủ Karaoke tại base (http://ip:port). */
    static boolean probe(String base, int timeoutMs) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(base + "/api/health").openConnection();
            c.setConnectTimeout(timeoutMs);
            c.setReadTimeout(timeoutMs + 500);
            c.setUseCaches(false);
            if (c.getResponseCode() != 200) return false;
            BufferedReader r = new BufferedReader(new InputStreamReader(c.getInputStream(), "UTF-8"));
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = r.readLine()) != null && sb.length() < 4000) sb.append(line);
            r.close();
            String body = sb.toString();
            return body.contains("\"ok\"") && body.contains("serverStartedAt");
        } catch (Exception e) {
            return false;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    /** Lấy các địa chỉ IPv4 nội bộ của điện thoại (Wi-Fi, điểm phát). */
    private List<String> localIps() {
        Set<String> ips = new LinkedHashSet<String>();
        try {
            WifiManager wm = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            if (wm != null && wm.getConnectionInfo() != null) {
                int ip = wm.getConnectionInfo().getIpAddress();
                if (ip != 0) ips.add((ip & 0xff) + "." + ((ip >> 8) & 0xff) + "." + ((ip >> 16) & 0xff) + "." + ((ip >> 24) & 0xff));
            }
        } catch (Exception ignored) { }
        try {
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!ni.isUp() || ni.isLoopback()) continue;
                for (InetAddress a : Collections.list(ni.getInetAddresses())) {
                    if (a instanceof Inet4Address && a.isSiteLocalAddress()) ips.add(a.getHostAddress());
                }
            }
        } catch (Exception ignored) { }
        return new ArrayList<String>(ips);
    }

    private void scan(final int port) {
        if (!scanning.compareAndSet(false, true)) return;
        new Thread(new Runnable() {
            public void run() {
                final JSONArray found = new JSONArray();
                try {
                    List<String> mine = localIps();
                    Set<String> prefixes = new LinkedHashSet<String>();
                    for (String ip : mine) prefixes.add(ip.substring(0, ip.lastIndexOf('.') + 1));
                    if (prefixes.isEmpty()) {
                        js("window.onScanDone && window.onScanDone([], 'no_network')");
                        return;
                    }
                    final List<String> targets = new ArrayList<String>();
                    String saved = getServer();
                    if (saved.length() > 0) targets.add(saved);
                    for (String p : prefixes) for (int i = 1; i <= 254; i++) {
                        String ip = p + i;
                        if (mine.contains(ip)) continue;
                        targets.add("http://" + ip + ":" + port);
                    }
                    final int total = targets.size();
                    final AtomicInteger done = new AtomicInteger(0);
                    ExecutorService pool = Executors.newFixedThreadPool(48);
                    for (final String t : targets) {
                        pool.execute(new Runnable() {
                            public void run() {
                                if (probe(t, 700)) {
                                    synchronized (found) {
                                        boolean dup = false;
                                        for (int k = 0; k < found.length(); k++) if (t.equals(found.optString(k))) dup = true;
                                        if (!dup) found.put(t);
                                    }
                                    js("window.onScanFound && window.onScanFound(" + quote(t) + ")");
                                }
                                int d = done.incrementAndGet();
                                if (d % 16 == 0 || d == total) js("window.onScanProgress && window.onScanProgress(" + d + "," + total + ")");
                            }
                        });
                    }
                    pool.shutdown();
                    pool.awaitTermination(60, TimeUnit.SECONDS);
                    js("window.onScanDone && window.onScanDone(" + found.toString() + ", '')");
                } catch (Exception e) {
                    js("window.onScanDone && window.onScanDone(" + found.toString() + ", 'error')");
                } finally {
                    scanning.set(false);
                }
            }
        }).start();
    }

    private void openSetup(String error) {
        String url = SETUP_URL + (error != null ? "?err=" + error : "");
        web.loadUrl(url);
    }

    class Bridge {
        @JavascriptInterface public String getSavedServer() { return getServer(); }
        @JavascriptInterface public String getLocalIps() { return new JSONArray(localIps()).toString(); }
        @JavascriptInterface public void scanNetwork(int port) { scan(port > 0 ? port : DEFAULT_PORT); }
        @JavascriptInterface public void testServer(final String input) {
            new Thread(new Runnable() {
                public void run() {
                    String base = normalize(input);
                    boolean ok = base.length() > 0 && probe(base, 3000);
                    js("window.onTestResult && window.onTestResult(" + quote(base) + "," + ok + ")");
                }
            }).start();
        }
        @JavascriptInterface public void connect(final String input) {
            final String base = normalize(input);
            if (base.length() == 0) return;
            setServer(base);
            runOnUiThread(new Runnable() {
                public void run() {
                    web.clearHistory();
                    web.loadUrl(base + "/mobile");
                }
            });
        }
        @JavascriptInterface public void notifyTurn(final String title, final String text) {
            runOnUiThread(new Runnable() { public void run() { showTurnNotification(title, text); } });
        }
        @JavascriptInterface public void openSetupPage() {
            runOnUiThread(new Runnable() { public void run() { openSetup(null); } });
        }
    }

    class Client extends WebViewClient {
        @Override
        public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
            if (Build.VERSION.SDK_INT >= 21 && request.isForMainFrame()) {
                String u = request.getUrl().toString();
                if (!u.startsWith("file:")) openSetup("offline");
            }
        }

        @SuppressWarnings("deprecation")
        @Override
        public void onReceivedError(WebView view, int errorCode, String description, String failingUrl) {
            if (Build.VERSION.SDK_INT < 23 && failingUrl != null && !failingUrl.startsWith("file:")) openSetup("offline");
        }

        @Override
        public void onPageStarted(WebView view, String url, Bitmap favicon) { super.onPageStarted(view, url, favicon); }

        @SuppressWarnings("deprecation")
        @Override
        public boolean shouldOverrideUrlLoading(WebView view, String url) {
            return false; // mọi trang mở ngay trong ứng dụng
        }
    }

    class Chrome extends WebChromeClient {
        /** Nút "Gửi ảnh" trên trang: cho chọn ảnh trong máy hoặc chụp ảnh mới */
        @Override
        public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback, FileChooserParams params) {
            if (filePathCallback != null) filePathCallback.onReceiveValue(null);
            filePathCallback = callback;
            Intent gallery;
            try {
                gallery = params.createIntent();
            } catch (Exception e) {
                gallery = new Intent(Intent.ACTION_GET_CONTENT);
                gallery.setType("image/*");
                gallery.addCategory(Intent.CATEGORY_OPENABLE);
            }
            Intent chooser = Intent.createChooser(gallery, "Chọn ảnh hoặc chụp ảnh");
            cameraUri = null;
            try {
                File dir = new File(getCacheDir(), "photos");
                if (!dir.exists()) dir.mkdirs();
                File photo = new File(dir, "anh_" + System.currentTimeMillis() + ".jpg");
                cameraUri = FileProvider.getUriForFile(MainActivity.this, getPackageName() + ".files", photo);
                Intent camera = new Intent(MediaStore.ACTION_IMAGE_CAPTURE);
                camera.putExtra(MediaStore.EXTRA_OUTPUT, cameraUri);
                camera.addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_READ_URI_PERMISSION);
                if (camera.resolveActivity(getPackageManager()) != null) {
                    chooser.putExtra(Intent.EXTRA_INITIAL_INTENTS, new Intent[]{camera});
                } else {
                    cameraUri = null;
                }
            } catch (Exception e) {
                cameraUri = null;
            }
            try {
                startActivityForResult(chooser, PICK_IMAGE);
            } catch (Exception e) {
                filePathCallback = null;
                return false;
            }
            return true;
        }

        @Override
        public void onShowCustomView(View view, CustomViewCallback callback) {
            if (customView != null) { callback.onCustomViewHidden(); return; }
            customView = view;
            customCallback = callback;
            root.addView(view, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            web.setVisibility(View.GONE);
            getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
        }

        @Override
        public void onHideCustomView() {
            if (customView == null) return;
            root.removeView(customView);
            customView = null;
            web.setVisibility(View.VISIBLE);
            getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_VISIBLE);
            if (customCallback != null) customCallback.onCustomViewHidden();
            customCallback = null;
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != PICK_IMAGE || filePathCallback == null) return;
        Uri[] result = null;
        if (resultCode == RESULT_OK) {
            if (data != null && data.getClipData() != null && data.getClipData().getItemCount() > 0) {
                result = new Uri[]{data.getClipData().getItemAt(0).getUri()};
            } else if (data != null && data.getData() != null) {
                result = new Uri[]{data.getData()};
            } else if (cameraUri != null) {
                result = new Uri[]{cameraUri};
            }
        }
        filePathCallback.onReceiveValue(result);
        filePathCallback = null;
    }

    @SuppressWarnings("deprecation")
    @Override
    public void onBackPressed() {
        if (customView != null) { hideCustom(); return; }
        String url = web.getUrl() == null ? "" : web.getUrl();
        if (web.canGoBack() && !url.endsWith("/mobile")) { web.goBack(); return; }
        if (url.startsWith("file:") && getServer().length() == 0) { finish(); return; }
        new AlertDialog.Builder(this)
            .setTitle("Karaoke PTAGE")
            .setItems(new CharSequence[]{"Tải lại trang", "Đổi máy chủ (máy tính)", "Thoát ứng dụng"}, new DialogInterface.OnClickListener() {
                public void onClick(DialogInterface d, int which) {
                    if (which == 0) {
                        String srv = getServer();
                        if (srv.length() > 0) web.loadUrl(srv + "/mobile"); else web.reload();
                    } else if (which == 1) openSetup(null);
                    else finish();
                }
            })
            .setNegativeButton("Đóng", null)
            .show();
    }

    private void hideCustom() {
        if (customView == null) return;
        root.removeView(customView);
        customView = null;
        web.setVisibility(View.VISIBLE);
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_VISIBLE);
        if (customCallback != null) customCallback.onCustomViewHidden();
        customCallback = null;
    }

    // Không tạm dừng trang khi tắt màn hình để vẫn nhận được báo đến lượt
    @Override protected void onPause() { super.onPause(); }
    @Override protected void onResume() { super.onResume(); web.onResume(); web.resumeTimers(); }
    @Override protected void onDestroy() { KeepAliveService.stop(this); web.destroy(); super.onDestroy(); }
}
