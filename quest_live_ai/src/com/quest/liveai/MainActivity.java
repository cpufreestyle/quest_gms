package com.quest.liveai;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Bundle;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

/**
 * VR-optimized Main Panel for Meta Quest 3 (Horizon OS 2D Window).
 * Supports both Gemini Live API (Bidi WebSocket) and StepFun (阶跃星辰) Realtime + Vision API.
 */
public class MainActivity extends Activity implements LiveAiService.UiCallback {
    private static final int REQ_PERMS = 2001;
    private static final int REQ_MEDIA_PROJECTION = 2002;
    private static final String PREFS = "quest_live_ai_prefs";

    private SharedPreferences prefs;
    private String selectedProvider = "gemini"; // "gemini" or "stepfun"

    private Button btnTabGemini;
    private Button btnTabStepFun;
    private EditText editApiKey;
    private EditText editModel;
    private TextView txtStatus;
    private ProgressBar micBar;
    private ImageView imgPreview;
    private TextView txtPreviewInfo;
    private TextView txtTranscript;
    private ScrollView scrollTranscript;
    private EditText editPrompt;
    private Button btnStart;
    private Button btnStop;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        selectedProvider = prefs.getString("provider", "gemini");

        buildVrUi();
        handleAdbIntentInjection(getIntent());
        loadSavedSettingsToUi();
        requestRequiredPermissions();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleAdbIntentInjection(intent);
        loadSavedSettingsToUi();
    }

    /**
     * Allows injecting API keys & provider directly from Mac via ADB without typing in VR:
     * adb shell am start -n com.quest.liveai/.MainActivity --es gemini_key "AIza..." --es step_key "..." --es provider "gemini"
     */
    private void handleAdbIntentInjection(Intent intent) {
        if (intent == null) return;
        SharedPreferences.Editor ed = prefs.edit();
        boolean changed = false;
        if (intent.hasExtra("gemini_key")) {
            ed.putString("gemini_key", intent.getStringExtra("gemini_key"));
            changed = true;
        }
        if (intent.hasExtra("step_key")) {
            ed.putString("step_key", intent.getStringExtra("step_key"));
            changed = true;
        }
        if (intent.hasExtra("provider")) {
            selectedProvider = intent.getStringExtra("provider");
            ed.putString("provider", selectedProvider);
            changed = true;
        }
        if (intent.hasExtra("model")) {
            String m = intent.getStringExtra("model");
            ed.putString("model_" + selectedProvider, m);
            changed = true;
        }
        if (changed) {
            ed.apply();
            Toast.makeText(this, "✅ 已通过 ADB 自动导入 API Key 配置！", Toast.LENGTH_LONG).show();
        }
    }

    private void buildVrUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.parseColor("#10131A"));
        int pad = dp(16);
        root.setPadding(pad, pad, pad, pad);

        // Header bar
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);

        TextView title = new TextView(this);
        title.setText("🥽 Quest 3 实时 AI 视觉语音助手");
        title.setTextColor(Color.WHITE);
        title.setTextSize(20);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        header.addView(title, titleLp);

        txtStatus = new TextView(this);
        txtStatus.setText("⚪ 待机中");
        txtStatus.setTextColor(Color.parseColor("#4ADE80"));
        txtStatus.setTextSize(14);
        txtStatus.setTypeface(Typeface.DEFAULT_BOLD);
        header.addView(txtStatus);
        root.addView(header);

        // Provider Tabs (Gemini Pro Live vs StepFun 阶跃星辰)
        LinearLayout tabRow = new LinearLayout(this);
        tabRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams tabRowLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tabRowLp.topMargin = dp(10);

        btnTabGemini = createStyledButton("✨ Gemini Live (原生音视频流)", "#2563EB");
        btnTabStepFun = createStyledButton("🚀 阶跃星辰 StepFun (国内直连)", "#334155");

        btnTabGemini.setOnClickListener(v -> switchProvider("gemini"));
        btnTabStepFun.setOnClickListener(v -> switchProvider("stepfun"));

        LinearLayout.LayoutParams tabLp1 = new LinearLayout.LayoutParams(0, dp(44), 1f);
        tabLp1.rightMargin = dp(6);
        LinearLayout.LayoutParams tabLp2 = new LinearLayout.LayoutParams(0, dp(44), 1f);
        tabLp2.leftMargin = dp(6);
        tabRow.addView(btnTabGemini, tabLp1);
        tabRow.addView(btnTabStepFun, tabLp2);
        root.addView(tabRow, tabRowLp);

        // Config Card (API Key + Model)
        LinearLayout configCard = new LinearLayout(this);
        configCard.setOrientation(LinearLayout.HORIZONTAL);
        configCard.setGravity(Gravity.CENTER_VERTICAL);
        configCard.setBackground(makeRoundedBg("#1B202D", dp(10)));
        configCard.setPadding(dp(10), dp(8), dp(10), dp(8));
        LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cardLp.topMargin = dp(10);

        editApiKey = new EditText(this);
        editApiKey.setHint("粘贴 API Key (支持 ADB 一键注入)");
        editApiKey.setHintTextColor(Color.parseColor("#64748B"));
        editApiKey.setTextColor(Color.WHITE);
        editApiKey.setTextSize(13);
        editApiKey.setSingleLine(true);
        editApiKey.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        LinearLayout.LayoutParams keyLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.3f);
        configCard.addView(editApiKey, keyLp);

        editModel = new EditText(this);
        editModel.setHint("模型名称");
        editModel.setHintTextColor(Color.parseColor("#64748B"));
        editModel.setTextColor(Color.parseColor("#93C5FD"));
        editModel.setTextSize(13);
        editModel.setSingleLine(true);
        LinearLayout.LayoutParams modLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f);
        modLp.leftMargin = dp(8);
        configCard.addView(editModel, modLp);

        Button btnSave = createStyledButton("保存", "#475569");
        btnSave.setOnClickListener(v -> {
            saveCurrentSettingsFromUi();
            Toast.makeText(this, "设置已保存", Toast.LENGTH_SHORT).show();
        });
        LinearLayout.LayoutParams saveLp = new LinearLayout.LayoutParams(dp(68), dp(38));
        saveLp.leftMargin = dp(8);
        configCard.addView(btnSave, saveLp);
        root.addView(configCard, cardLp);

        // Main Action Row (Start Live / Snap & Ask / Stop)
        LinearLayout actionRow = new LinearLayout(this);
        actionRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams actRowLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        actRowLp.topMargin = dp(10);

        btnStart = createStyledButton("🎙️ 开启实时屏幕共享 + 语音对讲", "#16A34A");
        btnStart.setOnClickListener(v -> startLiveSessionFlow());

        Button btnSnap = createStyledButton("📸 看一眼当前画面", "#D97706");
        btnSnap.setOnClickListener(v -> {
            saveCurrentSettingsFromUi();
            Intent i = new Intent(this, LiveAiService.class);
            i.setAction(LiveAiService.ACTION_SNAP_ASK);
            String customQ = editPrompt.getText().toString().trim();
            if (!customQ.isEmpty()) {
                i.putExtra("prompt", customQ);
            }
            startService(i);
        });

        btnStop = createStyledButton("⏹ 停止", "#DC2626");
        btnStop.setOnClickListener(v -> {
            Intent i = new Intent(this, LiveAiService.class);
            i.setAction(LiveAiService.ACTION_STOP);
            startService(i);
        });

        LinearLayout.LayoutParams b1Lp = new LinearLayout.LayoutParams(0, dp(48), 1.6f);
        b1Lp.rightMargin = dp(6);
        LinearLayout.LayoutParams b2Lp = new LinearLayout.LayoutParams(0, dp(48), 1.0f);
        b2Lp.rightMargin = dp(6);
        LinearLayout.LayoutParams b3Lp = new LinearLayout.LayoutParams(dp(80), dp(48));

        actionRow.addView(btnStart, b1Lp);
        actionRow.addView(btnSnap, b2Lp);
        actionRow.addView(btnStop, b3Lp);
        root.addView(actionRow, actRowLp);

        // Middle Content Area: Left = Screen Preview & Mic Level, Right = Live Conversation Transcript
        LinearLayout middle = new LinearLayout(this);
        middle.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams midLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        midLp.topMargin = dp(10);

        // Left Column: Screen Preview
        LinearLayout leftCol = new LinearLayout(this);
        leftCol.setOrientation(LinearLayout.VERTICAL);
        leftCol.setBackground(makeRoundedBg("#1B202D", dp(10)));
        leftCol.setPadding(dp(10), dp(10), dp(10), dp(10));
        LinearLayout.LayoutParams leftLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.9f);
        leftLp.rightMargin = dp(8);

        txtPreviewInfo = new TextView(this);
        txtPreviewInfo.setText("📺 AI 实时看到的视野 (1 FPS)");
        txtPreviewInfo.setTextColor(Color.parseColor("#CBD5E1"));
        txtPreviewInfo.setTextSize(13);
        leftCol.addView(txtPreviewInfo);

        imgPreview = new ImageView(this);
        imgPreview.setBackgroundColor(Color.parseColor("#0B0E14"));
        imgPreview.setScaleType(ImageView.ScaleType.FIT_CENTER);
        LinearLayout.LayoutParams imgLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        imgLp.topMargin = dp(6);
        leftCol.addView(imgPreview, imgLp);

        TextView micLabel = new TextView(this);
        micLabel.setText("🎤 头显麦克风音量 (已启用硬件回声消除)");
        micLabel.setTextColor(Color.parseColor("#94A3B8"));
        micLabel.setTextSize(12);
        LinearLayout.LayoutParams micLblLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        micLblLp.topMargin = dp(6);
        leftCol.addView(micLabel, micLblLp);

        micBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        micBar.setMax(100);
        micBar.setProgress(0);
        leftCol.addView(micBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(10)));

        middle.addView(leftCol, leftLp);

        // Right Column: Conversation Log
        LinearLayout rightCol = new LinearLayout(this);
        rightCol.setOrientation(LinearLayout.VERTICAL);
        rightCol.setBackground(makeRoundedBg("#1B202D", dp(10)));
        rightCol.setPadding(dp(12), dp(10), dp(12), dp(10));
        LinearLayout.LayoutParams rightLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1.4f);

        TextView chatTitle = new TextView(this);
        chatTitle.setText("💬 实时语音字幕与 AI 回答记录（切入 3D VR 游戏后仍在后台保持通话）");
        chatTitle.setTextColor(Color.parseColor("#CBD5E1"));
        chatTitle.setTextSize(13);
        rightCol.addView(chatTitle);

        scrollTranscript = new ScrollView(this);
        LinearLayout.LayoutParams scLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        scLp.topMargin = dp(6);

        txtTranscript = new TextView(this);
        txtTranscript.setTextColor(Color.parseColor("#F1F5F9"));
        txtTranscript.setTextSize(14);
        txtTranscript.setLineSpacing(dp(3), 1.0f);
        txtTranscript.setText("👋 欢迎使用 Quest 3 专属 AI 助手！\n"
                + "• 点击上方【开启实时屏幕共享 + 语音对讲】，授权屏幕捕获后即可直接开口说话。\n"
                + "• 采用 Android 14 前台服务保活架构，即使您最小化本窗口或进入全屏 3D VR 游戏，AI 依然能继续听您说话并实时看画面。\n");
        scrollTranscript.addView(txtTranscript);
        rightCol.addView(scrollTranscript, scLp);

        // Bottom Quick Input inside Right Column
        LinearLayout inputRow = new LinearLayout(this);
        inputRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams inRowLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        inRowLp.topMargin = dp(6);

        editPrompt = new EditText(this);
        editPrompt.setHint("也可直接输入文字提问...");
        editPrompt.setHintTextColor(Color.parseColor("#64748B"));
        editPrompt.setTextColor(Color.WHITE);
        editPrompt.setTextSize(13);
        editPrompt.setSingleLine(true);
        LinearLayout.LayoutParams epLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        inputRow.addView(editPrompt, epLp);

        Button btnSend = createStyledButton("发送", "#2563EB");
        btnSend.setOnClickListener(v -> {
            String t = editPrompt.getText().toString().trim();
            if (!t.isEmpty()) {
                editPrompt.setText("");
                Intent i = new Intent(this, LiveAiService.class);
                i.setAction(LiveAiService.ACTION_SEND_TEXT);
                i.putExtra("text", t);
                startService(i);
            }
        });
        LinearLayout.LayoutParams sendLp = new LinearLayout.LayoutParams(dp(72), dp(38));
        sendLp.leftMargin = dp(6);
        inputRow.addView(btnSend, sendLp);
        rightCol.addView(inputRow, inRowLp);

        middle.addView(rightCol, rightLp);
        root.addView(middle, midLp);

        setContentView(root);
    }

    private void switchProvider(String provider) {
        saveCurrentSettingsFromUi();
        selectedProvider = provider;
        prefs.edit().putString("provider", provider).apply();
        loadSavedSettingsToUi();
    }

    private void loadSavedSettingsToUi() {
        if ("gemini".equals(selectedProvider)) {
            btnTabGemini.setBackground(makeRoundedBg("#2563EB", dp(8)));
            btnTabStepFun.setBackground(makeRoundedBg("#334155", dp(8)));
            editApiKey.setHint("填入 Gemini API Key (AIza...)");
            editApiKey.setText(prefs.getString("gemini_key", ""));
            String defaultMod = "gemini-2.5-flash-native-audio-preview-12-2025";
            editModel.setText(prefs.getString("model_gemini", defaultMod));
        } else {
            btnTabGemini.setBackground(makeRoundedBg("#334155", dp(8)));
            btnTabStepFun.setBackground(makeRoundedBg("#7C3AED", dp(8)));
            editApiKey.setHint("填入 阶跃星辰 StepFun API Key");
            editApiKey.setText(prefs.getString("step_key", ""));
            String defaultMod = "step-1o-audio";
            editModel.setText(prefs.getString("model_stepfun", defaultMod));
        }
    }

    private void saveCurrentSettingsFromUi() {
        SharedPreferences.Editor ed = prefs.edit();
        String k = editApiKey.getText().toString().trim();
        String m = editModel.getText().toString().trim();
        if ("gemini".equals(selectedProvider)) {
            ed.putString("gemini_key", k);
            if (!m.isEmpty()) ed.putString("model_gemini", m);
        } else {
            ed.putString("step_key", k);
            if (!m.isEmpty()) ed.putString("model_stepfun", m);
        }
        ed.putString("provider", selectedProvider);
        ed.apply();
    }

    private void startLiveSessionFlow() {
        saveCurrentSettingsFromUi();
        String key = editApiKey.getText().toString().trim();
        if (key.isEmpty()) {
            Toast.makeText(this, "请先输入 API Key（或让我通过电脑 ADB 帮您注入）", Toast.LENGTH_LONG).show();
            return;
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestRequiredPermissions();
            return;
        }
        MediaProjectionManager mpm = (MediaProjectionManager) getSystemService(Context.MEDIA_PROJECTION_SERVICE);
        if (mpm != null) {
            startActivityForResult(mpm.createScreenCaptureIntent(), REQ_MEDIA_PROJECTION);
        } else {
            launchService(0, null);
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_MEDIA_PROJECTION) {
            if (resultCode == RESULT_OK && data != null) {
                launchService(resultCode, data);
            } else {
                Toast.makeText(this, "未授予录屏权限，将仅启动实时语音模式", Toast.LENGTH_LONG).show();
                launchService(0, null);
            }
        }
    }

    private void launchService(int resultCode, Intent resultData) {
        Intent i = new Intent(this, LiveAiService.class);
        i.setAction(LiveAiService.ACTION_START);
        i.putExtra("provider", selectedProvider);
        i.putExtra("apiKey", editApiKey.getText().toString().trim());
        i.putExtra("model", editModel.getText().toString().trim());
        i.putExtra("resultCode", resultCode);
        i.putExtra("resultData", resultData);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(i);
        } else {
            startService(i);
        }
    }

    private void requestRequiredPermissions() {
        if (Build.VERSION.SDK_INT >= 33) {
            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{
                        Manifest.permission.RECORD_AUDIO,
                        Manifest.permission.POST_NOTIFICATIONS
                }, REQ_PERMS);
            }
        } else {
            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_PERMS);
            }
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        LiveAiService.uiCallback = this;
        txtStatus.setText(LiveAiService.lastKnownStatus);
        if (LiveAiService.lastPreviewBitmap != null && !LiveAiService.lastPreviewBitmap.isRecycled()) {
            imgPreview.setImageBitmap(LiveAiService.lastPreviewBitmap);
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        // Keep service running in background when user switches to VR game!
    }

    @Override
    protected void onDestroy() {
        if (LiveAiService.uiCallback == this) {
            LiveAiService.uiCallback = null;
        }
        super.onDestroy();
    }

    @Override
    public void onStatus(String status, boolean connected) {
        txtStatus.setText(status);
        txtStatus.setTextColor(connected ? Color.parseColor("#4ADE80") : Color.parseColor("#FBBF24"));
    }

    @Override
    public void onTranscript(String speaker, String text) {
        txtTranscript.append("\n【" + speaker + "】: " + text + "\n");
        scrollTranscript.post(() -> scrollTranscript.fullScroll(View.FOCUS_DOWN));
    }

    @Override
    public void onFrameCaptured(Bitmap preview, int width, int height) {
        if (preview != null && !preview.isRecycled()) {
            imgPreview.setImageBitmap(preview);
            txtPreviewInfo.setText("📺 AI 实时看到的视野 (" + width + "x" + height + " @ 1 FPS)");
        }
    }

    @Override
    public void onMicLevel(int level) {
        micBar.setProgress(level);
    }

    private Button createStyledButton(String text, String hexColor) {
        Button b = new Button(this);
        b.setText(text);
        b.setTextColor(Color.WHITE);
        b.setTextSize(13);
        b.setAllCaps(false);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setBackground(makeRoundedBg(hexColor, dp(8)));
        b.setPadding(dp(10), dp(4), dp(10), dp(4));
        return b;
    }

    private GradientDrawable makeRoundedBg(String hexColor, int radiusPx) {
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(Color.parseColor(hexColor));
        gd.setCornerRadius(radiusPx);
        return gd;
    }

    private int dp(int v) {
        float d = getResources().getDisplayMetrics().density;
        return (int) (v * d + 0.5f);
    }
}
