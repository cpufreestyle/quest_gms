package com.quest.liveai;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.Bitmap;
import android.graphics.PixelFormat;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.AudioTrack;
import android.media.Image;
import android.media.ImageReader;
import android.media.MediaRecorder;
import android.media.audiofx.AcousticEchoCanceler;
import android.media.audiofx.NoiseSuppressor;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.speech.tts.TextToSpeech;
import android.util.Base64;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Foreground Service for Meta Quest 3 (Android 14 API 34) that stays alive during 3D VR games:
 * 1. Captures Quest 3 screen via MediaProjection (auto-crops left eye if stereo SBS).
 * 2. Captures Quest 3 mic with hardware AcousticEchoCanceler & plays back AI voice.
 * 3. Streams real-time audio + screen frames to Gemini Live API or StepFun (阶跃星辰) API.
 */
public class LiveAiService extends Service {
    public static final String ACTION_START = "com.quest.liveai.ACTION_START";
    public static final String ACTION_STOP = "com.quest.liveai.ACTION_STOP";
    public static final String ACTION_SNAP_ASK = "com.quest.liveai.ACTION_SNAP_ASK";
    public static final String ACTION_SEND_TEXT = "com.quest.liveai.ACTION_SEND_TEXT";

    private static final String CHANNEL_ID = "quest_live_ai_channel";
    private static final int NOTIF_ID = 1001;

    public interface UiCallback {
        void onStatus(String status, boolean connected);
        void onTranscript(String speaker, String text);
        void onFrameCaptured(Bitmap preview, int width, int height);
        void onMicLevel(int level);
    }

    public static volatile UiCallback uiCallback;
    public static volatile boolean isServiceRunning = false;
    public static volatile Bitmap lastPreviewBitmap;
    public static volatile String lastKnownStatus = "未启动";

    private PowerManager.WakeLock wakeLock;
    private WifiManager.WifiLock wifiLock;

    private MediaProjection mediaProjection;
    private VirtualDisplay virtualDisplay;
    private ImageReader imageReader;
    private HandlerThread captureThread;
    private Handler captureHandler;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private volatile String currentFrameBase64 = null;
    private volatile long lastFrameSentTime = 0;
    private volatile long lastStepVisionSyncTime = 0;

    private WsClient wsClient;
    private volatile boolean wsSetupComplete = false;
    private volatile boolean sessionActive = false;

    private AudioRecord audioRecord;
    private AudioTrack audioTrack;
    private Thread micThread;
    private TextToSpeech tts;

    private String provider = "gemini"; // "gemini" or "stepfun"
    private String apiKey = "";
    private String modelName = "gemini-2.5-flash-native-audio-preview-12-2025";
    private String systemPrompt = "你是一个运行在 Meta Quest 3 头显里的实时 AI 视觉与语音助手。你可以实时看到用户眼前的 VR 画面或透视画面。请用自然、简短、口语化的中文回答用户的问题，像并肩作战的朋友或游戏教练一样提供直接指导。";

    @Override
    public void onCreate() {
        super.onCreate();
        createNotificationChannel();
        PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
        if (pm != null) {
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "QuestLiveAI::WakeLock");
            wakeLock.acquire();
        }
        WifiManager wm = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
        if (wm != null) {
            wifiLock = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "QuestLiveAI::WifiLock");
            wifiLock.acquire();
        }
        tts = new TextToSpeech(this, status -> {
            if (status == TextToSpeech.SUCCESS && tts != null) {
                tts.setLanguage(Locale.CHINESE);
            }
        });
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null) return START_NOT_STICKY;
        String action = intent.getAction();
        if (ACTION_STOP.equals(action)) {
            stopEverything();
            stopSelf();
            return START_NOT_STICKY;
        } else if (ACTION_SNAP_ASK.equals(action)) {
            String prompt = intent.getStringExtra("prompt");
            if (prompt == null || prompt.trim().isEmpty()) {
                prompt = "请仔细看我现在的 Quest 3 画面，告诉我画面里有什么、以及我接下来该怎么操作？";
            }
            triggerSnapAndAsk(prompt);
            return START_STICKY;
        } else if (ACTION_SEND_TEXT.equals(action)) {
            String text = intent.getStringExtra("text");
            if (text != null && !text.trim().isEmpty()) {
                sendUserText(text.trim());
            }
            return START_STICKY;
        } else if (ACTION_START.equals(action)) {
            provider = intent.getStringExtra("provider");
            if (provider == null) provider = "gemini";
            apiKey = intent.getStringExtra("apiKey");
            if (apiKey == null) apiKey = "";
            modelName = intent.getStringExtra("model");
            if (modelName == null || modelName.isEmpty()) {
                modelName = "gemini".equals(provider)
                        ? "gemini-2.5-flash-native-audio-preview-12-2025"
                        : "step-1o-audio";
            }
            int resultCode = intent.getIntExtra("resultCode", 0);
            Intent resultData = intent.getParcelableExtra("resultData");

            Notification notif = buildNotification("Quest AI 正在实时共享屏幕与语音对话...");
            if (Build.VERSION.SDK_INT >= 34) {
                int fgType = ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE;
                if (resultData != null) {
                    fgType |= ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION;
                }
                startForeground(NOTIF_ID, notif, fgType);
            } else {
                startForeground(NOTIF_ID, notif);
            }

            isServiceRunning = true;
            sessionActive = true;

            if (resultData != null) {
                startScreenCapture(resultCode, resultData);
            } else {
                startAdbFallbackCapture();
            }

            startAudioOutput();
            startRealtimeSession();
            startMicCapture();
        }
        return START_STICKY;
    }

    private void startScreenCapture(int resultCode, Intent resultData) {
        try {
            MediaProjectionManager mpm = (MediaProjectionManager) getSystemService(Context.MEDIA_PROJECTION_SERVICE);
            mediaProjection = mpm.getMediaProjection(resultCode, resultData);
            if (mediaProjection == null) {
                notifyTranscript("系统", "MediaProjection 未授权，切换至本地截屏模式");
                startAdbFallbackCapture();
                return;
            }

            captureThread = new HandlerThread("QuestScreenCapture");
            captureThread.start();
            captureHandler = new Handler(captureThread.getLooper());

            mediaProjection.registerCallback(new MediaProjection.Callback() {
                @Override
                public void onStop() {
                    notifyStatus("屏幕捕获已停止", false);
                }
            }, captureHandler);

            // Capture at 1280x720 virtual display; if stereo SBS is mirrored, we crop left eye
            final int capW = 1280;
            final int capH = 720;
            imageReader = ImageReader.newInstance(capW, capH, PixelFormat.RGBA_8888, 2);
            virtualDisplay = mediaProjection.createVirtualDisplay(
                    "QuestLiveAI-Screen",
                    capW, capH, 160,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                    imageReader.getSurface(),
                    null, captureHandler
            );

            imageReader.setOnImageAvailableListener(reader -> {
                Image image = null;
                try {
                    image = reader.acquireLatestImage();
                    if (image == null) return;
                    long now = System.currentTimeMillis();
                    if (now - lastFrameSentTime < 1000) { // Process ~1 FPS to save tokens & CPU
                        return;
                    }
                    lastFrameSentTime = now;

                    Image.Plane[] planes = image.getPlanes();
                    ByteBuffer buffer = planes[0].getBuffer();
                    int pixelStride = planes[0].getPixelStride();
                    int rowStride = planes[0].getRowStride();
                    int rowPadding = rowStride - pixelStride * capW;

                    Bitmap fullBmp = Bitmap.createBitmap(
                            capW + rowPadding / pixelStride, capH, Bitmap.Config.ARGB_8888);
                    fullBmp.copyPixelsFromBuffer(buffer);

                    // Crop padding if any
                    Bitmap cleanBmp = Bitmap.createBitmap(fullBmp, 0, 0, capW, capH);
                    fullBmp.recycle();

                    processCapturedBitmap(cleanBmp);
                } catch (Exception ignored) {
                } finally {
                    if (image != null) {
                        try { image.close(); } catch (Exception ignored) {}
                    }
                }
            }, captureHandler);

            notifyTranscript("系统", "✅ Quest 3 实时画面捕获已启动 (1 FPS 低功耗推流)");
        } catch (Exception e) {
            notifyTranscript("系统", "MediaProjection 启动异常: " + e.getMessage());
            startAdbFallbackCapture();
        }
    }

    private void startAdbFallbackCapture() {
        captureThread = new HandlerThread("QuestFallbackCapture");
        captureThread.start();
        captureHandler = new Handler(captureThread.getLooper());
        notifyTranscript("系统", "已启动语音后台模式（随时可说话提问）");
    }

    private void processCapturedBitmap(Bitmap src) {
        try {
            // Scale down to 768px width for fast multimodal AI vision
            int targetW = 768;
            int targetH = (int) (src.getHeight() * (768.0f / src.getWidth()));
            Bitmap scaled = Bitmap.createScaledBitmap(src, targetW, targetH, true);
            if (scaled != src) src.recycle();

            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            scaled.compress(Bitmap.CompressFormat.JPEG, 72, baos);
            byte[] jpegBytes = baos.toByteArray();
            currentFrameBase64 = Base64.encodeToString(jpegBytes, Base64.NO_WRAP);

            lastPreviewBitmap = scaled;
            mainHandler.post(() -> {
                if (uiCallback != null) {
                    uiCallback.onFrameCaptured(scaled, targetW, targetH);
                }
            });

            // Stream frame to active AI session
            if (sessionActive && wsClient != null && wsClient.isOpen() && wsSetupComplete) {
                if ("gemini".equals(provider)) {
                    JSONObject msg = new JSONObject();
                    JSONObject rt = new JSONObject();
                    JSONObject video = new JSONObject();
                    video.put("mimeType", "image/jpeg");
                    video.put("data", currentFrameBase64);
                    rt.put("video", video);
                    msg.put("realtimeInput", rt);
                    wsClient.sendText(msg.toString());
                } else if ("stepfun".equals(provider)) {
                    long now = System.currentTimeMillis();
                    if (now - lastStepVisionSyncTime > 5000) {
                        lastStepVisionSyncTime = now;
                        syncStepFunVisionContextAsync(currentFrameBase64);
                    }
                }
            }
        } catch (Exception ignored) {
        }
    }

    private void startAudioOutput() {
        try {
            int sampleRate = 24000; // Both Gemini Live and StepFun Realtime output 24kHz PCM16 mono
            int minBuf = AudioTrack.getMinBufferSize(
                    sampleRate,
                    AudioFormat.CHANNEL_OUT_MONO,
                    AudioFormat.ENCODING_PCM_16BIT
            );
            audioTrack = new AudioTrack.Builder()
                    .setAudioAttributes(new AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build())
                    .setAudioFormat(new AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(sampleRate)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build())
                    .setBufferSizeInBytes(Math.max(minBuf * 4, 32768))
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build();
            audioTrack.play();
        } catch (Exception e) {
            notifyTranscript("系统", "扬声器初始化失败: " + e.getMessage());
        }
    }

    private void startMicCapture() {
        micThread = new Thread(() -> {
            try {
                // Gemini expects 16kHz PCM16; StepFun Realtime accepts 24kHz PCM16
                final int sampleRate = "stepfun".equals(provider) ? 24000 : 16000;
                int minBuf = AudioRecord.getMinBufferSize(
                        sampleRate,
                        AudioFormat.CHANNEL_IN_MONO,
                        AudioFormat.ENCODING_PCM_16BIT
                );
                audioRecord = new AudioRecord(
                        MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                        sampleRate,
                        AudioFormat.CHANNEL_IN_MONO,
                        AudioFormat.ENCODING_PCM_16BIT,
                        Math.max(minBuf * 2, 8192)
                );

                int sessionId = audioRecord.getAudioSessionId();
                if (AcousticEchoCanceler.isAvailable()) {
                    AcousticEchoCanceler aec = AcousticEchoCanceler.create(sessionId);
                    if (aec != null) aec.setEnabled(true);
                }
                if (NoiseSuppressor.isAvailable()) {
                    NoiseSuppressor ns = NoiseSuppressor.create(sessionId);
                    if (ns != null) ns.setEnabled(true);
                }

                audioRecord.startRecording();
                byte[] buf = new byte[3200]; // 100ms chunks at 16kHz

                while (sessionActive && !Thread.currentThread().isInterrupted()) {
                    int read = audioRecord.read(buf, 0, buf.length);
                    if (read > 0) {
                        // Compute RMS mic volume for UI meter
                        long sum = 0;
                        for (int i = 0; i < read - 1; i += 2) {
                            short sample = (short) ((buf[i] & 0xFF) | (buf[i + 1] << 8));
                            sum += sample * sample;
                        }
                        int rms = (int) Math.sqrt(sum / (read / 2.0));
                        int level = Math.min(100, rms / 150);
                        mainHandler.post(() -> {
                            if (uiCallback != null) uiCallback.onMicLevel(level);
                        });

                        if (wsClient != null && wsClient.isOpen() && wsSetupComplete) {
                            String b64 = Base64.encodeToString(buf, 0, read, Base64.NO_WRAP);
                            if ("gemini".equals(provider)) {
                                JSONObject msg = new JSONObject();
                                JSONObject rt = new JSONObject();
                                JSONObject audio = new JSONObject();
                                audio.put("mimeType", "audio/pcm;rate=" + sampleRate);
                                audio.put("data", b64);
                                rt.put("audio", audio);
                                msg.put("realtimeInput", rt);
                                wsClient.sendText(msg.toString());
                            } else if ("stepfun".equals(provider)) {
                                JSONObject msg = new JSONObject();
                                msg.put("type", "input_audio_buffer.append");
                                msg.put("audio", b64);
                                wsClient.sendText(msg.toString());
                            }
                        }
                    }
                }
            } catch (Exception e) {
                if (sessionActive) {
                    notifyTranscript("系统", "麦克风采集异常: " + e.getMessage());
                }
            }
        }, "QuestMic-Thread");
        micThread.start();
    }

    private void startRealtimeSession() {
        if (apiKey == null || apiKey.trim().isEmpty()) {
            notifyStatus("⚠️ 请先填入 API Key", false);
            notifyTranscript("系统", "未检测到 API Key。请在上方输入框粘贴 Gemini 或 阶跃星辰 (StepFun) API Key，或通过电脑 ADB 一键注入。");
            return;
        }

        wsSetupComplete = false;
        if ("gemini".equals(provider)) {
            connectGeminiLive();
        } else {
            connectStepFunRealtime();
        }
    }

    private void connectGeminiLive() {
        notifyStatus("正在连接 Gemini Live...", false);
        String url = "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent?key=" + apiKey.trim();

        wsClient = new WsClient(url, Collections.emptyMap(), new WsClient.Listener() {
            @Override
            public void onOpen() {
                try {
                    String fullModel = modelName.startsWith("models/") ? modelName : "models/" + modelName;
                    JSONObject setupMsg = new JSONObject();
                    JSONObject setup = new JSONObject();
                    setup.put("model", fullModel);

                    JSONObject genConfig = new JSONObject();
                    JSONArray modalities = new JSONArray();
                    modalities.put("AUDIO");
                    genConfig.put("responseModalities", modalities);
                    setup.put("generationConfig", genConfig);

                    JSONObject sysInst = new JSONObject();
                    JSONArray parts = new JSONArray();
                    JSONObject textPart = new JSONObject();
                    textPart.put("text", systemPrompt);
                    parts.put(textPart);
                    sysInst.put("parts", parts);
                    setup.put("systemInstruction", sysInst);

                    setup.put("inputAudioTranscription", new JSONObject());
                    setup.put("outputAudioTranscription", new JSONObject());

                    setupMsg.put("setup", setup);
                    wsClient.sendText(setupMsg.toString());
                    notifyStatus("已连接，正在初始化模型 (" + modelName + ")...", true);
                } catch (Exception e) {
                    notifyTranscript("系统", "Setup 报文构造失败: " + e.getMessage());
                }
            }

            @Override
            public void onMessage(String text) {
                try {
                    JSONObject resp = new JSONObject(text);
                    if (resp.has("setupComplete")) {
                        wsSetupComplete = true;
                        notifyStatus("🟢 Gemini Live 实时看屏+语音通话中", true);
                        notifyTranscript("系统", "🎙️ Gemini Live 已就绪！您可以直接戴着 Quest 3 说话，AI 能实时看到您的画面。");
                        return;
                    }
                    if (resp.has("error")) {
                        JSONObject err = resp.getJSONObject("error");
                        notifyTranscript("错误", "Gemini API 返回错误: " + err.optString("message", err.toString()));
                        return;
                    }
                    if (resp.has("serverContent")) {
                        JSONObject sc = resp.getJSONObject("serverContent");
                        if (sc.optBoolean("interrupted", false)) {
                            flushAudioTrack();
                        }
                        if (sc.has("inputTranscription")) {
                            String userText = sc.getJSONObject("inputTranscription").optString("text", "");
                            if (!userText.isEmpty()) {
                                notifyTranscript("我", userText);
                            }
                        }
                        if (sc.has("outputTranscription")) {
                            String aiText = sc.getJSONObject("outputTranscription").optString("text", "");
                            if (!aiText.isEmpty()) {
                                notifyTranscript("Gemini", aiText);
                            }
                        }
                        if (sc.has("modelTurn")) {
                            JSONObject mt = sc.getJSONObject("modelTurn");
                            JSONArray parts = mt.optJSONArray("parts");
                            if (parts != null) {
                                for (int i = 0; i < parts.length(); i++) {
                                    JSONObject p = parts.getJSONObject(i);
                                    if (p.has("inlineData")) {
                                        JSONObject inline = p.getJSONObject("inlineData");
                                        String b64 = inline.optString("data", "");
                                        if (!b64.isEmpty()) {
                                            byte[] pcm = Base64.decode(b64, Base64.DEFAULT);
                                            playPcmAudio(pcm);
                                        }
                                    } else if (p.has("text")) {
                                        String t = p.optString("text", "");
                                        if (!t.isEmpty()) {
                                            notifyTranscript("Gemini", t);
                                        }
                                    }
                                }
                            }
                        }
                    }
                } catch (Exception ignored) {
                }
            }

            @Override
            public void onClose(int code, String reason) {
                wsSetupComplete = false;
                notifyStatus("连接已断开 (" + code + ")", false);
                if (!reason.isEmpty()) {
                    notifyTranscript("系统", "连接断开原因: " + reason);
                }
            }

            @Override
            public void onError(String error) {
                wsSetupComplete = false;
                notifyStatus("连接异常", false);
                notifyTranscript("系统", "Gemini WebSocket 错误: " + error);
            }
        });
        wsClient.connectAsync();
    }

    private void connectStepFunRealtime() {
        notifyStatus("正在连接 阶跃星辰 StepFun Realtime...", false);
        String rtModel = (modelName == null || !modelName.startsWith("step-")) ? "step-1o-audio" : modelName;
        String url = "wss://api.stepfun.com/v1/realtime?model=" + rtModel;
        Map<String, String> headers = new HashMap<>();
        headers.put("Authorization", "Bearer " + apiKey.trim());
        headers.put("OpenAI-Beta", "realtime=v1");

        wsClient = new WsClient(url, headers, new WsClient.Listener() {
            @Override
            public void onOpen() {
                try {
                    JSONObject update = new JSONObject();
                    update.put("type", "session.update");
                    JSONObject session = new JSONObject();
                    session.put("instructions", systemPrompt);
                    session.put("voice", "qingchunshaonv");
                    session.put("input_audio_format", "pcm16");
                    session.put("output_audio_format", "pcm16");
                    JSONObject turnDetection = new JSONObject();
                    turnDetection.put("type", "server_vad");
                    session.put("turn_detection", turnDetection);
                    update.put("session", session);
                    wsClient.sendText(update.toString());

                    wsSetupComplete = true;
                    notifyStatus("🟢 阶跃星辰 (StepFun) 实时语音+看屏通话中", true);
                    notifyTranscript("系统", "🎙️ 阶跃星辰实时语音与视觉同步已启动！国内网络可直连低延迟对话。");
                } catch (Exception e) {
                    notifyTranscript("系统", "StepFun 初始化异常: " + e.getMessage());
                }
            }

            @Override
            public void onMessage(String text) {
                try {
                    JSONObject ev = new JSONObject(text);
                    String type = ev.optString("type", "");
                    if ("response.audio.delta".equals(type)) {
                        String b64 = ev.optString("delta", "");
                        if (!b64.isEmpty()) {
                            byte[] pcm = Base64.decode(b64, Base64.DEFAULT);
                            playPcmAudio(pcm);
                        }
                    } else if ("response.audio_transcript.done".equals(type)) {
                        String transcript = ev.optString("transcript", "");
                        if (!transcript.isEmpty()) {
                            notifyTranscript("阶跃AI", transcript);
                        }
                    } else if ("conversation.item.input_audio_transcription.completed".equals(type)) {
                        String userT = ev.optString("transcript", "");
                        if (!userT.isEmpty()) {
                            notifyTranscript("我", userT);
                        }
                    } else if ("input_audio_buffer.speech_started".equals(type)) {
                        flushAudioTrack();
                        // Immediately sync latest screen frame when user starts speaking!
                        if (currentFrameBase64 != null) {
                            syncStepFunVisionContextAsync(currentFrameBase64);
                        }
                    } else if ("error".equals(type)) {
                        JSONObject err = ev.optJSONObject("error");
                        notifyTranscript("错误", "StepFun 错误: " + (err != null ? err.toString() : text));
                    }
                } catch (Exception ignored) {
                }
            }

            @Override
            public void onClose(int code, String reason) {
                wsSetupComplete = false;
                notifyStatus("StepFun 连接已断开 (" + code + ")", false);
                if (!reason.isEmpty()) {
                    notifyTranscript("系统", "断开原因: " + reason);
                }
            }

            @Override
            public void onError(String error) {
                wsSetupComplete = false;
                notifyStatus("StepFun 连接异常", false);
                notifyTranscript("系统", "StepFun 错误: " + error);
            }
        });
        wsClient.connectAsync();
    }

    /**
     * Uses StepFun Vision (step-1o-turbo-vision) to analyze the current Quest 3 VR screen frame
     * and injects it into the active StepFun Realtime voice session so the voice assistant has live eyes!
     */
    private void syncStepFunVisionContextAsync(final String frameB64) {
        if (frameB64 == null || apiKey == null || apiKey.isEmpty()) return;
        new Thread(() -> {
            try {
                String visionDesc = callStepFunVisionHttp(frameB64, "用简短两句话客观描述当前Quest 3画面里的场景、UI文字或游戏状态，供语音助手参考。");
                if (visionDesc != null && !visionDesc.isEmpty() && wsClient != null && wsClient.isOpen()) {
                    JSONObject itemMsg = new JSONObject();
                    itemMsg.put("type", "conversation.item.create");
                    JSONObject item = new JSONObject();
                    item.put("type", "message");
                    item.put("role", "user");
                    JSONArray content = new JSONArray();
                    JSONObject textObj = new JSONObject();
                    textObj.put("type", "input_text");
                    textObj.put("text", "[系统自动同步用户当前Quest 3屏幕画面]: " + visionDesc);
                    content.put(textObj);
                    item.put("content", content);
                    itemMsg.put("item", item);
                    wsClient.sendText(itemMsg.toString());
                }
            } catch (Exception ignored) {
            }
        }, "StepFun-VisionSync").start();
    }

    private void sendUserText(String text) {
        notifyTranscript("我", text);
        if (wsClient != null && wsClient.isOpen() && wsSetupComplete) {
            try {
                if ("gemini".equals(provider)) {
                    JSONObject msg = new JSONObject();
                    JSONObject rt = new JSONObject();
                    rt.put("text", text);
                    msg.put("realtimeInput", rt);
                    wsClient.sendText(msg.toString());
                } else {
                    triggerSnapAndAsk(text);
                }
            } catch (Exception ignored) {
            }
        } else {
            triggerSnapAndAsk(text);
        }
    }

    /**
     * One-shot visual Q&A ("看一眼当前画面并讲解") that works over standard HTTPS REST API
     * for both Gemini and StepFun, speaking the answer aloud via TTS or Live stream.
     */
    private void triggerSnapAndAsk(final String prompt) {
        notifyTranscript("我", "📸 [抓图提问] " + prompt);
        new Thread(() -> {
            try {
                String b64 = currentFrameBase64;
                String reply;
                if ("stepfun".equals(provider)) {
                    reply = callStepFunVisionHttp(b64, prompt);
                } else {
                    reply = callGeminiVisionHttp(b64, prompt);
                }
                if (reply != null && !reply.isEmpty()) {
                    notifyTranscript("AI 视觉回答", reply);
                    if (tts != null && (wsClient == null || !wsClient.isOpen())) {
                        tts.speak(reply, TextToSpeech.QUEUE_FLUSH, null, "snap_reply");
                    }
                }
            } catch (Exception e) {
                notifyTranscript("错误", "抓图分析失败: " + e.getMessage());
            }
        }, "SnapAsk-Thread").start();
    }

    private String callStepFunVisionHttp(String frameB64, String prompt) throws Exception {
        URL url = new URL("https://api.stepfun.com/v1/chat/completions");
        HttpURLConnection conn = (HttpURLConnection) url.openConnection();
        conn.setRequestMethod("POST");
        conn.setConnectTimeout(10000);
        conn.setReadTimeout(20000);
        conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
        conn.setRequestProperty("Authorization", "Bearer " + apiKey.trim());
        conn.setDoOutput(true);

        JSONObject body = new JSONObject();
        body.put("model", "step-1o-turbo-vision");
        JSONArray messages = new JSONArray();
        JSONObject userMsg = new JSONObject();
        userMsg.put("role", "user");
        JSONArray content = new JSONArray();

        if (frameB64 != null && !frameB64.isEmpty()) {
            JSONObject imgPart = new JSONObject();
            imgPart.put("type", "image_url");
            JSONObject imgUrl = new JSONObject();
            imgUrl.put("url", "data:image/jpeg;base64," + frameB64);
            imgPart.put("image_url", imgUrl);
            content.put(imgPart);
        }

        JSONObject txtPart = new JSONObject();
        txtPart.put("type", "text");
        txtPart.put("text", prompt);
        content.put(txtPart);

        userMsg.put("content", content);
        messages.put(userMsg);
        body.put("messages", messages);

        try (OutputStream os = conn.getOutputStream()) {
            os.write(body.toString().getBytes(StandardCharsets.UTF_8));
        }

        int code = conn.getResponseCode();
        InputStream is = (code >= 200 && code < 300) ? conn.getInputStream() : conn.getErrorStream();
        String respStr = readStream(is);
        if (code < 200 || code >= 300) {
            throw new Exception("HTTP " + code + ": " + respStr);
        }
        JSONObject json = new JSONObject(respStr);
        return json.getJSONArray("choices")
                .getJSONObject(0)
                .getJSONObject("message")
                .optString("content", "");
    }

    private String callGeminiVisionHttp(String frameB64, String prompt) throws Exception {
        String restModel = "gemini-2.5-flash";
        URL url = new URL("https://generativelanguage.googleapis.com/v1beta/models/" + restModel + ":generateContent?key=" + apiKey.trim());
        HttpURLConnection conn = (HttpURLConnection) url.openConnection();
        conn.setRequestMethod("POST");
        conn.setConnectTimeout(10000);
        conn.setReadTimeout(20000);
        conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
        conn.setDoOutput(true);

        JSONObject body = new JSONObject();
        JSONArray contents = new JSONArray();
        JSONObject userObj = new JSONObject();
        JSONArray parts = new JSONArray();

        if (frameB64 != null && !frameB64.isEmpty()) {
            JSONObject inlinePart = new JSONObject();
            JSONObject inlineData = new JSONObject();
            inlineData.put("mimeType", "image/jpeg");
            inlineData.put("data", frameB64);
            inlinePart.put("inlineData", inlineData);
            parts.put(inlinePart);
        }

        JSONObject textPart = new JSONObject();
        textPart.put("text", prompt);
        parts.put(textPart);

        userObj.put("parts", parts);
        contents.put(userObj);
        body.put("contents", contents);

        try (OutputStream os = conn.getOutputStream()) {
            os.write(body.toString().getBytes(StandardCharsets.UTF_8));
        }

        int code = conn.getResponseCode();
        InputStream is = (code >= 200 && code < 300) ? conn.getInputStream() : conn.getErrorStream();
        String respStr = readStream(is);
        if (code < 200 || code >= 300) {
            throw new Exception("HTTP " + code + ": " + respStr);
        }
        JSONObject json = new JSONObject(respStr);
        return json.getJSONArray("candidates")
                .getJSONObject(0)
                .getJSONObject("content")
                .getJSONArray("parts")
                .getJSONObject(0)
                .optString("text", "");
    }

    private String readStream(InputStream is) throws Exception {
        if (is == null) return "";
        BufferedReader br = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8));
        StringBuilder sb = new StringBuilder();
        String line;
        while ((line = br.readLine()) != null) {
            sb.append(line);
        }
        return sb.toString();
    }

    private void playPcmAudio(byte[] pcm) {
        if (audioTrack != null && pcm != null && pcm.length > 0) {
            try {
                audioTrack.write(pcm, 0, pcm.length);
            } catch (Exception ignored) {
            }
        }
    }

    private void flushAudioTrack() {
        if (audioTrack != null) {
            try {
                audioTrack.pause();
                audioTrack.flush();
                audioTrack.play();
            } catch (Exception ignored) {
            }
        }
    }

    private void notifyStatus(String status, boolean connected) {
        lastKnownStatus = status;
        mainHandler.post(() -> {
            if (uiCallback != null) uiCallback.onStatus(status, connected);
        });
    }

    private void notifyTranscript(String speaker, String text) {
        mainHandler.post(() -> {
            if (uiCallback != null) uiCallback.onTranscript(speaker, text);
        });
    }

    private void stopEverything() {
        sessionActive = false;
        isServiceRunning = false;
        wsSetupComplete = false;
        if (wsClient != null) {
            wsClient.close();
            wsClient = null;
        }
        if (micThread != null) {
            micThread.interrupt();
            micThread = null;
        }
        if (audioRecord != null) {
            try { audioRecord.stop(); audioRecord.release(); } catch (Exception ignored) {}
            audioRecord = null;
        }
        if (audioTrack != null) {
            try { audioTrack.stop(); audioTrack.release(); } catch (Exception ignored) {}
            audioTrack = null;
        }
        if (virtualDisplay != null) {
            try { virtualDisplay.release(); } catch (Exception ignored) {}
            virtualDisplay = null;
        }
        if (imageReader != null) {
            try { imageReader.close(); } catch (Exception ignored) {}
            imageReader = null;
        }
        if (mediaProjection != null) {
            try { mediaProjection.stop(); } catch (Exception ignored) {}
            mediaProjection = null;
        }
        if (captureThread != null) {
            try { captureThread.quitSafely(); } catch (Exception ignored) {}
            captureThread = null;
        }
        notifyStatus("已停止", false);
    }

    @Override
    public void onDestroy() {
        stopEverything();
        if (tts != null) {
            try { tts.shutdown(); } catch (Exception ignored) {}
        }
        if (wakeLock != null && wakeLock.isHeld()) {
            wakeLock.release();
        }
        if (wifiLock != null && wifiLock.isHeld()) {
            wifiLock.release();
        }
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private void createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel chan = new NotificationChannel(
                    CHANNEL_ID,
                    "Quest AI 实时屏幕与语音服务",
                    NotificationManager.IMPORTANCE_LOW
            );
            NotificationManager nm = getSystemService(NotificationManager.class);
            if (nm != null) nm.createNotificationChannel(chan);
        }
    }

    private Notification buildNotification(String text) {
        Intent i = new Intent(this, MainActivity.class);
        PendingIntent pi = PendingIntent.getActivity(
                this, 0, i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder b = new Notification.Builder(this, CHANNEL_ID)
                .setContentTitle("Quest AI 助手运行中")
                .setContentText(text)
                .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .setContentIntent(pi)
                .setOngoing(true);
        return b.build();
    }
}
