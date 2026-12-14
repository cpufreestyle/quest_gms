# 交接文档（HANDOVER）

> 最后更新：2026-12-14 · 状态：阶段性完成，两条主线均卡在需要人工点按的一步

---

## 一、设备与环境

| 设备 | 型号 / 序列号 | 系统 | 连接方式 |
|---|---|---|---|
| 小米手机 | `2510DRK44C`（annibale）/ `fe0084a2` | HyperOS（Android 17, 内核 `6.6.118-android15-8`） | 无线 ADB，端口随机（见下） |
| Meta Quest 3 | `Quest_3` / `2G0YC1ZF990FRH` | Horizon OS v85（Android 14 API 34） | USB（`2G0YC1ZF990FRH` 为另一台）|
| 三星 S25 Ultra | `SM-S9380` / `R5CY249VM4N` | 港版固件 | 无线 ADB `192.168.1.117:1847` |

* Mac 局域网 IP：`192.168.1.108`
* 小米无线调试端口**每次重启都会变**，用 mDNS 自动发现：

```bash
adb mdns services | grep fe0084a2          # 形如 192.168.1.254:38485
adb connect 192.168.1.254:38485
```

* 小米 root：**Magisk 30.7**，`su` 位于 `/product/bin/su -> ./magisk`
* 关键工具：`/opt/homebrew/bin/adb`、`scrcpy 5.0.1`、`tesseract`（含中文包，OCR 截图读界面）、`sips`（缩图）

---

## 二、主线 A：Quest 3 外网代理（Clash / mihomo）

### 已完成
* `quest-google.yaml` / `quest-google-v2.yaml`：针对 Google / Gemini 前端资源测速筛选的分流配置
* `build_config.py`：读 `node_ranking.json` 自动刷新可用节点
* `mihomo`：Darwin ARM64 内核
* `start_quest_proxy.sh`：`on/off/status/test/ensure/hosts/reload` 一键开关头显代理

### 两条可用通路
1. **头显独立跑 Clash Meta**（拔线可用）
   ```bash
   adb push quest-google-v2.yaml /sdcard/Download/quest-google-v2.yaml
   adb shell appops set com.github.metacubex.clash.meta ACTIVATE_VPN allow
   adb shell dumpsys deviceidle whitelist +com.github.metacubex.clash.meta
   ```
   头显内导入配置后必须：**IPv6 禁用**、**DNS = Fake-IP**、**Rule 模式**（Global 会断局域网 ADB）
2. **USB 反向代理共享 Mac 的 mihomo**（零头显设置）
   ```bash
   nohup ./mihomo -f quest-google-v2.yaml > mihomo.log 2>&1 &
   adb reverse tcp:7890 tcp:7890
   adb shell settings put global http_proxy 127.0.0.1:7890
   adb shell 'curl -I -s -x http://127.0.0.1:7890 https://www.google.com | head -1'   # 期望 HTTP/2 200
   # 收尾
   adb shell settings put global http_proxy :0
   ```

---

## 三、主线 B：Quest 3 原生 AI 实时视觉+语音客户端（`quest_live_ai/`）

**已编译签名完成**：`quest_live_ai/QuestLiveAI.apk`（32KB，零第三方依赖）

| 文件 | 作用 |
|---|---|
| `AndroidManifest.xml` | `mediaProjection\|microphone` 双前台服务，进 VR 游戏不杀后台 |
| `src/.../LiveAiService.java` | 1 FPS 截屏 + 16kHz 硬件回声消除（AEC/NS）采集；双引擎：Gemini Live (`BidiGenerateContent` WebSocket) / 阶跃星辰 (`step-1o-audio` + `step-1o-turbo-vision`) |
| `src/.../WsClient.java` | 原生 `SSLSocket` 手写 RFC-6455 WebSocket（并发音视频推流） |
| `src/.../MainActivity.java` | VR 2D 面板：引擎切换、AI 视野预览、麦克风电平、实时字幕；支持 ADB Intent 注入 API Key |
| `build_apk.sh` | `javac -source 8 -target 8` → `d8`(build-tools **36.0.0**) → `aapt2` → `zipalign` → `apksigner` |
| `install_all.sh` | 自动装 JDK → 编译 → 装 APK → 启动 |

### 构建要点（踩过的坑）
* `build-tools/34.0.0` 的 `d8` 会报 `NullPointerException ... String.length()`，**必须换 36.0.0**
* `javac` 用 `-source 11` 会告警，改 `-source 8 -target 8` 正常
* JDK：`/opt/homebrew/opt/openjdk@17/bin`

### 安装 & 免打字注入 Key
```bash
adb install -r quest_live_ai/QuestLiveAI.apk
adb shell am start -n com.quest.liveai/.MainActivity \
  --es gemini_key "AIza..." --es step_key "..." --es provider "gemini"
```

### 未完成
* 尚未在设备上实机验证语音/画面链路（API Key 未注入）
* 若 Gemini 报模型不存在，改用 `gemini-3.8-live`（旧 `gemini-2.5-flash-native-audio-*` 已迁移）

---

## 四、支线：中国移动 App 反 Root 检测（**当前卡点**）

目标 App：`com.greenpoint.android.mc10086.activity`（版本 12.5.9）
现象：**首页弹「设备已被ROOT，3s 后自动退出」**

### 已做并验证（全部无效）
| 措施 | 结果 |
|---|---|
| Zygisk 开启（`zygisk=1`，已确认 `libzygisk.so` 注入 zygote） | ✅ 生效 |
| DenyList 强制 + 主进程与 `:tools` 子进程都加入 | ✅ App 进程内 su 全部 HIDDEN |
| Shamiko v1.2.5（`zygisk_shamiko`），**黑名单模式与白名单模式都试** | ✅ 已加载，仍弹 |
| bootloader prop 伪装：`verifiedbootstate=green`、`flash.locked=1`、`vbmeta.device_state=locked`（`hide_bootloader.sh` 装进 `/data/adb/post-fs-data.d/`，重启保持） | ✅ 生效 |
| `ro.build.tags=release-keys`、`ro.build.type=user` | ✅ 本就正常 |
| 检查 14 条 su 路径 + `/system/bin/magisk`、`/system/xbin/magisk` 在 App 进程内可见性 | ✅ 全部 HIDDEN |
| `/proc/<pid>/maps` 无 zygisk/magisk/shamiko 痕迹；`mountinfo` 无 magisk | ✅ CLEAN |
| `pm disable` / `pm hide` Magisk App、`pm clear` 清 App 缓存、关闭 `adb_enabled` | ✅ 全部无效 |

### 反编译结论（真正的对手）
APK 里检出多个风控库：
* **`libZWRiskComm-v7_6_4r`（阿里/支付宝风控）** —— 检测 `Magisk binary %s exists`、`KernelSU`、`test-keys`、Xposed/dexposed、模拟器、inline hook、`ro.build.tags`
* **`libdatajar.so`** —— 检测 14 条 su 路径（`/system/bin/su`、`/system/xbin/su`、`/vendor/bin/su`、`/data/local/su` …）+ busybox
* `libAMapSDK_MAP_v7_7_0.so`、`libfntvcrash.so` 同样带 su 路径扫描

`/product` 是 **只读**，无法重命名 magisk 二进制（`mv` 报 Read-only file system）。
Magisk App 包名 `com.topjohnwu.magisk` 在 `pm list packages` 中仍可见（`pm hide` 不影响 shell 查询）。

### 下一步（唯一可能有效的两条）
1. **Magisk 内置「隐藏 Magisk 应用」**（设置 → 隐藏 Magisk 应用 → 输随机名）
   会把 Magisk 重打包成随机包名安装，彻底消除包名检测点。
   ⚠️ 需人工在手机上点按（**手机当时锁屏，ADB 无法越过锁屏密码**）
2. 若仍失败 → 该风控含**服务端上报**，本地藏不住：
   * 务实方案：用网页版 [www.10086.cn](https://www.10086.cn) 或微信「中国移动」小程序
   * 或彻底卸载 Magisk 恢复原厂 boot

### 恢复/回滚命令
```bash
# 恢复被测试改动的 prop 脚本（如需）
adb shell su -c 'rm -f /data/adb/post-fs-data.d/hide_bootloader.sh'
# 恢复 Shamiko 白名单模式
adb shell su -c 'mkdir -p /data/adb/shamiko && touch /data/adb/shamiko/whitelist'
# DenyList 现状
adb shell su -c 'magisk --denylist status; magisk --denylist ls'
```

---

## 五、脚本索引

| 脚本 | 说明 |
|---|---|
| `fixroot_mobile.sh` | 一键给指定包开 Zygisk + DenyList + 加入隐藏列表（改 `TARGET` 复用） |
| `hide_bootloader.sh` | bootloader 解锁状态 prop 伪装（post-fs-data.d 自启） |
| `hide_magisk_bin_test.sh` | 尝试重命名 `/product/bin/magisk` —— **已验证失败（只读）**，保留备查 |
| `install_all.sh` | 装 JDK + 编译 + 安装 + 启动 QuestLiveAI |
| `start_quest_cast.sh` | scrcpy 单眼投屏（`eye/full/rec/probe`） |
| `start_quest_proxy.sh` | 头显代理开关 |
| `optimize_quest.sh` | 无 root 性能整理 |
| `deploy_virtual_master.sh` | 虚拟机方案（**已废弃**：VM 内无法捕获宿主 VR 画面） |
| `doubao_repro.sh` | 豆包闪退复现（**已废弃**：Android 14 API 34 不兼容） |

---

## 六、已废弃路线（不要再走）

* **VM 方案**（VPhoneGaGa / Virtual Master / GBox / 双开空间）：宿主的 VR 合成画面在 guest 容器里不可见
* **头显内跑豆包**：`AbstractMethodError`（ByteX 插桩与 Android 14 不兼容）
* **头显内跑 Gemini App**：Horizon OS 拒绝安装声明 `com.google.android.c2dm.permission.SEND` 的包（GMS 装不了）；WebView 登录被 Google 拦截
* 早期结论：Quest 3 官方投屏 `oculus.com/casting` 仍是最稳的“给电脑端 AI 看画面”方案
