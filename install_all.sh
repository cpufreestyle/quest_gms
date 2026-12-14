#!/bin/bash
set -e

export PATH="/opt/homebrew/bin:/opt/homebrew/sbin:/usr/local/bin:$PATH"

echo "=== [1/4] 检查 Java 编译环境 (OpenJDK) ==="
if ! javac -version >/dev/null 2>&1; then
    if [ -x "/opt/homebrew/opt/openjdk@17/bin/javac" ]; then
        export PATH="/opt/homebrew/opt/openjdk@17/bin:$PATH"
    elif [ -x "/opt/homebrew/opt/openjdk/bin/javac" ]; then
        export PATH="/opt/homebrew/opt/openjdk/bin:$PATH"
    else
        echo "正在通过 Homebrew 安装 OpenJDK 17..."
        HOMEBREW_NO_AUTO_UPDATE=1 brew install openjdk@17
        export PATH="/opt/homebrew/opt/openjdk@17/bin:$PATH"
    fi
fi
javac -version

echo "=== [2/4] 编译并签名 Quest 3 专属 AI 客户端 (QuestLiveAI.apk) ==="
sh /Users/a1-6/quest_gms/quest_live_ai/build_apk.sh

echo "=== [3/4] 检测 Quest 3 连接并安装 APK ==="
DEVICE="2G0YC1ZF990FRH"
if ! adb devices | grep -q "$DEVICE"; then
    echo "尝试无线连接 Quest 3 (192.168.1.76:5555)..."
    adb connect 192.168.1.76:5555 || true
fi

if adb devices | grep -q "$DEVICE"; then
    TARGET="-s $DEVICE"
elif adb devices | grep -q "192.168.1.76:5555"; then
    TARGET="-s 192.168.1.76:5555"
else
    echo "⚠️ 未检测到 Quest 3 连接，请将 Quest 3 插上 Mac USB 数据线后重试。"
    exit 1
fi

adb $TARGET install -r /Users/a1-6/quest_gms/quest_live_ai/QuestLiveAI.apk

echo "=== [4/4] 在 Quest 3 中启动 Quest AI 助手 ==="
adb $TARGET shell am start -n com.quest.liveai/.MainActivity
echo "🎉 全部完成！请戴上 Quest 3 头显查看【Quest AI 助手 (Gemini/阶跃)】窗口！"
