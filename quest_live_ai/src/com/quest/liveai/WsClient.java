package com.quest.liveai;

import android.util.Base64;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Map;
import javax.net.ssl.SNIHostName;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/**
 * Pure Java RFC-6455 WebSocket Client over TLS (SSLSocket) with zero external dependencies.
 * Thread-safe frame writing for concurrent audio + video streaming on Android 14 (Quest 3).
 */
public class WsClient {
    public interface Listener {
        void onOpen();
        void onMessage(String text);
        void onClose(int code, String reason);
        void onError(String error);
    }

    private final URI uri;
    private final Map<String, String> headers;
    private final Listener listener;
    private volatile boolean running = false;
    private Socket socket;
    private OutputStream out;
    private final Object writeLock = new Object();
    private final SecureRandom random = new SecureRandom();

    public WsClient(String url, Map<String, String> headers, Listener listener) {
        this.uri = URI.create(url);
        this.headers = headers;
        this.listener = listener;
    }

    public boolean isOpen() {
        return running && socket != null && !socket.isClosed();
    }

    public void connectAsync() {
        running = true;
        new Thread(this::runLoop, "WsClient-Thread").start();
    }

    private void runLoop() {
        try {
            String scheme = uri.getScheme();
            boolean ssl = "wss".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme);
            String host = uri.getHost();
            int port = uri.getPort();
            if (port == -1) {
                port = ssl ? 443 : 80;
            }
            String path = uri.getRawPath();
            if (path == null || path.isEmpty()) path = "/";
            if (uri.getRawQuery() != null && !uri.getRawQuery().isEmpty()) {
                path += "?" + uri.getRawQuery();
            }

            Socket rawSocket = new Socket();
            rawSocket.connect(new InetSocketAddress(host, port), 12000);
            rawSocket.setTcpNoDelay(true);
            rawSocket.setKeepAlive(true);

            if (ssl) {
                SSLSocketFactory factory = (SSLSocketFactory) SSLSocketFactory.getDefault();
                SSLSocket sslSocket = (SSLSocket) factory.createSocket(rawSocket, host, port, true);
                SSLParameters params = sslSocket.getSSLParameters();
                params.setServerNames(java.util.Collections.singletonList(new SNIHostName(host)));
                sslSocket.setSSLParameters(params);
                sslSocket.startHandshake();
                socket = sslSocket;
            } else {
                socket = rawSocket;
            }

            DataInputStream in = new DataInputStream(new BufferedInputStream(socket.getInputStream(), 65536));
            out = new BufferedOutputStream(socket.getOutputStream(), 65536);

            byte[] keyBytes = new byte[16];
            random.nextBytes(keyBytes);
            String wsKey = Base64.encodeToString(keyBytes, Base64.NO_WRAP);

            StringBuilder req = new StringBuilder();
            req.append("GET ").append(path).append(" HTTP/1.1\r\n");
            req.append("Host: ").append(host).append(port == 443 || port == 80 ? "" : ":" + port).append("\r\n");
            req.append("Upgrade: websocket\r\n");
            req.append("Connection: Upgrade\r\n");
            req.append("Sec-WebSocket-Key: ").append(wsKey).append("\r\n");
            req.append("Sec-WebSocket-Version: 13\r\n");
            if (headers != null) {
                for (Map.Entry<String, String> entry : headers.entrySet()) {
                    req.append(entry.getKey()).append(": ").append(entry.getValue()).append("\r\n");
                }
            }
            req.append("\r\n");

            synchronized (writeLock) {
                out.write(req.toString().getBytes(StandardCharsets.UTF_8));
                out.flush();
            }

            // Read HTTP 101 response headers
            String statusLine = readHttpLine(in);
            if (statusLine == null || !statusLine.contains("101")) {
                StringBuilder errBody = new StringBuilder();
                String line;
                while ((line = readHttpLine(in)) != null && !line.isEmpty()) {
                    errBody.append(line).append("\n");
                }
                throw new IOException("Handshake failed: " + statusLine + "\n" + errBody);
            }
            String line;
            while ((line = readHttpLine(in)) != null && !line.isEmpty()) {
                // consume headers
            }

            listener.onOpen();

            ByteArrayOutputStream fragBuffer = new ByteArrayOutputStream();
            int fragOpcode = 0;

            while (running) {
                int b0 = in.read();
                if (b0 == -1) break;
                int b1 = in.read();
                if (b1 == -1) break;

                boolean fin = (b0 & 0x80) != 0;
                int opcode = b0 & 0x0F;
                boolean masked = (b1 & 0x80) != 0;
                long payloadLen = b1 & 0x7F;

                if (payloadLen == 126) {
                    payloadLen = in.readUnsignedShort();
                } else if (payloadLen == 127) {
                    payloadLen = in.readLong();
                }

                byte[] maskKey = null;
                if (masked) {
                    maskKey = new byte[4];
                    in.readFully(maskKey);
                }

                if (payloadLen > 32 * 1024 * 1024) {
                    throw new IOException("Frame too large: " + payloadLen);
                }

                byte[] payload = new byte[(int) payloadLen];
                in.readFully(payload);

                if (masked && maskKey != null) {
                    for (int i = 0; i < payload.length; i++) {
                        payload[i] ^= maskKey[i % 4];
                    }
                }

                if (opcode == 0x8) { // Close
                    int code = 1000;
                    String reason = "";
                    if (payload.length >= 2) {
                        code = ((payload[0] & 0xFF) << 8) | (payload[1] & 0xFF);
                        if (payload.length > 2) {
                            reason = new String(payload, 2, payload.length - 2, StandardCharsets.UTF_8);
                        }
                    }
                    running = false;
                    listener.onClose(code, reason);
                    break;
                } else if (opcode == 0x9) { // Ping -> send Pong
                    sendFrame(0xA, payload);
                } else if (opcode == 0xA) { // Pong
                    // ignore
                } else if (opcode == 0x1 || opcode == 0x2) { // Text or Binary (Gemini sends JSON over Text or Binary!)
                    if (fin) {
                        String text = new String(payload, StandardCharsets.UTF_8);
                        listener.onMessage(text);
                    } else {
                        fragOpcode = opcode;
                        fragBuffer.reset();
                        fragBuffer.write(payload);
                    }
                } else if (opcode == 0x0) { // Continuation
                    fragBuffer.write(payload);
                    if (fin && (fragOpcode == 0x1 || fragOpcode == 0x2)) {
                        String text = new String(fragBuffer.toByteArray(), StandardCharsets.UTF_8);
                        fragBuffer.reset();
                        listener.onMessage(text);
                    }
                }
            }
        } catch (Exception e) {
            if (running) {
                listener.onError(e.getClass().getSimpleName() + ": " + e.getMessage());
            }
        } finally {
            closeQuietly();
        }
    }

    private String readHttpLine(DataInputStream in) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        int prev = -1;
        while (true) {
            int cur = in.read();
            if (cur == -1) {
                if (baos.size() == 0) return null;
                break;
            }
            if (prev == '\r' && cur == '\n') {
                byte[] bytes = baos.toByteArray();
                return new String(bytes, 0, bytes.length - 1, StandardCharsets.UTF_8);
            }
            baos.write(cur);
            prev = cur;
        }
        return new String(baos.toByteArray(), StandardCharsets.UTF_8);
    }

    public void sendText(String text) {
        if (!isOpen()) return;
        byte[] payload = text.getBytes(StandardCharsets.UTF_8);
        sendFrame(0x1, payload);
    }

    private void sendFrame(int opcode, byte[] payload) {
        if (!isOpen()) return;
        try {
            synchronized (writeLock) {
                out.write(0x80 | (opcode & 0x0F));
                int len = payload.length;
                if (len <= 125) {
                    out.write(0x80 | len);
                } else if (len <= 65535) {
                    out.write(0x80 | 126);
                    out.write((len >> 8) & 0xFF);
                    out.write(len & 0xFF);
                } else {
                    out.write(0x80 | 127);
                    long l = len;
                    for (int i = 7; i >= 0; i--) {
                        out.write((int) ((l >> (8 * i)) & 0xFF));
                    }
                }
                byte[] mask = new byte[4];
                random.nextBytes(mask);
                out.write(mask);
                byte[] masked = new byte[len];
                for (int i = 0; i < len; i++) {
                    masked[i] = (byte) (payload[i] ^ mask[i % 4]);
                }
                out.write(masked);
                out.flush();
            }
        } catch (Exception e) {
            if (running) {
                listener.onError("Write error: " + e.getMessage());
            }
        }
    }

    public void close() {
        running = false;
        closeQuietly();
    }

    private void closeQuietly() {
        try {
            if (socket != null) socket.close();
        } catch (Exception ignored) {
        }
    }
}
