package com.qprobe.net;

import android.app.Activity;
import android.os.Bundle;
import android.util.Log;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.Socket;
import java.net.URI;
import java.net.URL;
import java.util.List;

/**
 * Quest connectivity probe: writes results to logcat under tag QuestNetProbe.
 * Launch:  adb shell am start -n com.qprobe.net/.Main
 * Read:    adb shell logcat -d -s QuestNetProbe
 */
public class Main extends Activity {
    private static final String TAG = "QuestNetProbe";
    private static final String TARGET = "https://www.google.com/generate_204";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        final Main self = this;
        new Thread(new Runnable() {
            @Override
            public void run() {
                self.run();
            }
        }).start();
    }

    private void run() {
        log("START android=" + android.os.Build.VERSION.RELEASE + " sdk=" + android.os.Build.VERSION.SDK_INT);

        // 1) what does the default ProxySelector say (system proxy / VPN)?
        try {
            List<Proxy> ps = ProxySelector.getDefault().select(new URI(TARGET));
            log("PROXY_SELECTOR " + ps);
        } catch (Throwable t) {
            log("PROXY_SELECTOR FAIL " + t);
        }

        // 2) HttpURLConnection — honours the platform proxy settings
        try {
            HttpURLConnection c = (HttpURLConnection) new URL(TARGET).openConnection();
            c.setConnectTimeout(15000);
            c.setReadTimeout(15000);
            int code = c.getResponseCode();
            InputStream is = (code < 400) ? c.getInputStream() : c.getErrorStream();
            int n = 0;
            if (is != null) {
                byte[] buf = new byte[256];
                int r;
                while ((r = is.read(buf)) > 0 && n < 1024) n += r;
            }
            log("HTTP_URL_CONN code=" + code + " bytes=" + n);
        } catch (Throwable t) {
            log("HTTP_URL_CONN FAIL " + t);
        }

        // 3) raw socket to a Google IP: bypasses any HTTP proxy, goes through TUN if present
        try {
            Socket s = new Socket();
            s.connect(new InetSocketAddress("142.250.73.110", 443), 8000);
            log("RAW_SOCKET 142.250.73.110:443 CONNECTED");
            s.close();
        } catch (Throwable t) {
            log("RAW_SOCKET FAIL " + t);
        }

        // 4) DNS
        try {
            log("DNS www.google.com -> " + InetAddress.getByName("www.google.com").getHostAddress());
        } catch (Throwable t) {
            log("DNS FAIL " + t);
        }
        try {
            log("DNS www.baidu.com -> " + InetAddress.getByName("www.baidu.com").getHostAddress());
        } catch (Throwable t) {
            log("DNS baidu FAIL " + t);
        }

        log("END");
        finish();
    }

    private void log(String msg) {
        Log.i(TAG, msg);
    }
}
