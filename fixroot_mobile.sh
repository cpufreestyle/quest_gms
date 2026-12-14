#!/system/bin/sh
# 为中国移动 App 隐藏 Root（Magisk Zygisk + DenyList）
TARGET="com.greenpoint.android.mc10086.activity"

echo "== 启用 Zygisk =="
magisk --sqlite "INSERT OR REPLACE INTO settings (key, value) VALUES ('zygisk', 1);"

echo "== 启用 DenyList 强制 =="
magisk --denylist enable

echo "== 加入目标应用 =="
magisk --denylist add "$TARGET"

echo "== 当前设置 =="
magisk --sqlite "select * from settings;"
echo "== DenyList 状态 =="
magisk --denylist status
echo "== DenyList 列表 =="
magisk --denylist ls
