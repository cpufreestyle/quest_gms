# Quest GMS & Proxy Toolchain

Meta Quest 3 GMS / Gemini 自动化部署与代理测试工具链。

## 目录结构与核心脚本

| 文件 | 说明 |
|---|---|
| `fetch_apks.py` | 从 APKPure / APKMirror 拉取 Quest 适用的 Google 核心套件（GSF、GMS、Gemini） |
| `resolve_gms.py` | 自动抓取并解析 APKMirror GMS 最新 CDN 下载链接 |
| `resolve_apks.py` | 批量解析依赖 APK 下载直链 |
| `parallel_dl.py` | 多线程并发下载大体积 APK |
| `test_nodes.py` | 压测并根据 Gemini 前端资源可用率对节点进行可用性打分排级 |
| `build_config.py` | 读取节点测速与打分，动态生成高可靠的 `quest-google-v2.yaml` |
| `verify_gemini.py` | 使用无头 Chromium 验证代理链路上 Gemini Web App 完整渲染状态 |
| `quest-google.yaml` / `quest-google-v2.yaml` | 针对 Quest 3 定制的 mihomo / clash 分流配置 |
| `quest-lan.yaml` | Quest 3 局域网出口配置（本机隧道为主上游，免费日本节点备用） |
| `start_quest_proxy.sh` | 一键开关头显代理：`on` / `off` / `status` / `test` / `ensure` / `hosts` / `reload` |
| `start_quest_cast.sh` | 头显投屏（scrcpy）：`eye` / `full` / `rec` / `probe`，自动点亮面板 |
| `optimize_quest.sh` | 无 root 性能整理：`--check` / `--dexopt` / `--snappy`，含前后差值对比 |

## 头显空间归档（Mac 侧）

回收空间时一律「先备份再删」，逐文件计数 + 表观字节总数两边对上一致才动设备。
归档目录：`~/Downloads/quest_apk_archive/`（约 9.8GB）

| 内容 | 说明 |
|---|---|
| `ModData_beatsaber/` | 原 `/sdcard/ModData/com.beatgames.beatsaber`，4325 个文件 / 7,827,216,546 字节 |
| `豆包16.0.0_base.apk`、`豆包_4c6dd572.apk`(13.1.0) | 两版豆包都必崩，留包备查 |
| `_d9b54474.apk`(Edge 155)、`_ea15cf5a.apk`(Edge 158) | Edge 已 `disable-user`，包留着随时可装回 |
| 若干 `*.xapk` | Perplexity / Comet / APKPure 等已装版本的原始包 |

恢复 Beat Saber 的 mod（有些加载器按正版包名 `com.beatgames.beatsaber` 读路径，
但当前只装了 `com.vrzwk.beatsaber`，所以这份在设备上是无主状态才被回收的）：

```bash
adb -s <serial> push ~/Downloads/quest_apk_archive/ModData_beatsaber \
    /sdcard/ModData/com.beatgames.beatsaber
```
| `doubao_repro.sh` | 豆包 `com.larus.nova` 闪退复现：拉包 → 全量装 split → 抓崩溃栈 |
| `mihomo` | Darwin ARM64 兼容版 mihomo 内核二进制 |

## 路径说明

所有脚本均已升级为动态相对路径解析（`BASE_DIR = Path(__file__).resolve().parent`），无论在 Repo 目录下独立运行或通过符号链接执行均可正常工作。

## Quest 3 外网代理

链路：`Quest(192.168.1.76) --系统 HTTP 代理--> mihomo mixed 0.0.0.0:7890 --上游--> 外网`，
上游默认用 Mac 本机已通的隧道客户端（回环 `127.0.0.1:1082`，回环不进它的 TUN，不会形成套娃），
`quest-lan.yaml` 里另留了三个免费日本节点可切。

```bash
./start_quest_proxy.sh on      # 起网关 + 指头显代理 + 自检出口
./start_quest_proxy.sh status  # 上游、头显代理、时间、近期流量
./start_quest_proxy.sh test    # 从 Mac 侧走网关拉 Google / YouTube / jsdelivr
./start_quest_proxy.sh off     # 清除代理，回到直连
./start_quest_proxy.sh ensure  # 只把头显代理对齐到当前本机 IP（LaunchAgent 周期调用）
```

开机自启由两个 LaunchAgent 承担（`~/Library/LaunchAgents/`）：

| Label | 作用 |
|---|---|
| `com.questgms.mihomo` | 登录即起网关，异常退出由 launchd 拉起，日志写 `run/launchd.log` |
| `com.questgms.proxy-sync` | 每 5 分钟跑一次 `ensure`，本机 DHCP 换 IP 后自动纠正头显代理指向 |

`off` 会把 `run/proxy.state` 置为 `disabled`，`ensure` 随即让路，不会被定时任务改回去；
重新 `on` 恢复。卸载自启：

```bash
launchctl bootout "gui/$(id -u)/com.questgms.mihomo"
launchctl bootout "gui/$(id -u)/com.questgms.proxy-sync"
```

要点：

- `settings put global http_proxy` 只代理走系统网络栈的 TCP（浏览器、WebView、GMS），
  不覆盖 UDP / QUIC；不需要代理时用 `off` 清掉，否则 Mac 一休眠头显就整机没网。
- 头显必须开 `auto_time`（脚本会置 1）。系统时间停在过去的话，新签发的 Google 证书会被判
  「尚未生效」，表现是代理链路明明通了、页面却打不开。
- 不想接 ADB 的话，在头显里 设置 → Wi‑Fi → 当前网络 → 高级 → 代理 → 手动，
  主机名填 Mac 的局域网 IP、端口 `7890`。
- `external-controller` 只绑 `127.0.0.1:9090`，避免同网段设备随意改规则。

头显侧 `adb tcpip 5555` 只需在每次重启后执行一次；**系统升级会重启，升完得重新开一次无线 adb**。

## 系统升级「无法下载」

先分清是「没开始下」还是「下不动」。`com.oculus.updater` 的日志会直接说：

```
IdleUpdateManager: areIdleConditionsMet: false, conditions:
  UpdatePhase=WaitingToCheckForUpdates CheckPeriodElapsed=false Wifi=true Idle=true Battery=true ...
OSUpdateEventLogger: logOSUpdateConditionsNotMet
```

`Wifi` / `Battery` / `Idle` 都合格、只有 `CheckPeriodElapsed=false`，说明**还没到检查周期，
下载根本没被发起**，不是网络问题。这时走 设置 → 系统更新 里的手动检查。

另外两项要留意：

- 空间：`df /data` 当时是 107GB 用了 95%，剩 5.5GB，对 OTA 连下带解压偏紧。
  占空间的大头是 `/storage/emulated/0/Android/obb/` 里的游戏（十个就约 36GB）。
- 代理：`InstallJobControl` 有过 `DownloadConnectionInterrupted` 记录，而网关对大文件是额外一跳。
  下载期间建议先关代理，装完再开：

```bash
./start_quest_proxy.sh off    # 更新期间
./start_quest_proxy.sh on     # 更新完恢复
```

## 豆包在 Quest 3 上闪退

现象：`com.larus.nova` 10.4.0 可正常使用但强制升级；在 APKPure 里点「升级」之后点图标秒退，连启动页都不出。
头显无 root、Quest 固件的 dropbox 是空的（`dumpsys dropbox` 0 条），历史崩溃栈拿不到，只能重装复现。

根因是 **Quest OS 自己改了 `Looper$Observer` 的签名**，和标准 Android 二进制不兼容。
拉两边 `framework.jar` 用 `apkanalyzer dex code --class 'android.os.Looper$Observer'` 对照：

| 系统 | 接口声明 |
|---|---|
| Quest OS（API 34，Meta 分叉） | `messageDispatchStarting(Landroid/os/Message;)Ljava/lang/Object;` |
| 手机（API 37，AOSP / 三星） | `messageDispatchStarting()Ljava/lang/Object;` |

豆包里 ByteX 的 pthread observer 实现的是 AOSP 那个**无参**版本，头显框架在 `Looper.loopOnce`
里调的是**带 Message 参数**的版本，找不到实现就抛 `AbstractMethodError`，主线程和
`helios.*` / `TTNet-Log-Report` / `ConnectivityThread` / `bd_tracker_*` 一起死：

```
E/AndroidRuntime: java.lang.AbstractMethodError: abstract method
    "java.lang.Object android.os.Looper$Observer.messageDispatchStarting(android.os.Message)"
E/AndroidRuntime:     at android.os.Looper.loopOnce(Looper.java:211)
E/AndroidRuntime:     at com.ss.android.ugc.bytex.pthread.base.proxy.PthreadHandlerThreadV2.run(...)
```

实测记录：13.1.0（APKPure）与 16.0.0（从手机搬包，versionCode 16000040，单 base.apk 433MB、
纯 `arm64-v8a`）**崩的是同一条栈**。所以：

- **换版本解决不了**——手机上的 16.0.0 在 Android 16 上不崩，只说明它适配的是 AOSP 签名，
  头显这套非标准签名它一样对不上。
- 10.4.0 能用，是因为那个版本还没走到设 observer 的代码路径，不是它「更兼容」。
- 崩点在线程跑起来之后：装上后 `am start` 干等 60s 不崩，进到登录页、网络线程启动才崩，
  所以「装完看着活着」不等于修好了。

可行方向只剩两条：把包回退到 10.4.0 并挡住强制升级（见下），或者给 apk 补一个
`messageDispatchStarting(Message)` 桥接方法再重签名（`apktool` + `apksigner`，
风险是字节加固可能验签失败）。日常使用其实还有第三条最省事的路：头显浏览器里直接用豆包网页版。

```bash
./doubao_repro.sh --from-phone         # 从手机的正式版搬包到头显装（跨设备不用插线，走无线 adb）
./doubao_repro.sh --device             # 直接装头显 /sdcard/Download 里的包并抓栈（推荐）
./doubao_repro.sh --pull               # 拉回 PC 再 install-multiple 全量装并抓栈
```

设备一律**无线 adb 优先**：两个脚本的 `pick_dev()` 先挑 `model:Quest_3` 的 `IP:5555` 串口，
再做可达性探测，选不通就退回下一个；也可 `DEV=<串口>` / `PHONE=<串口>` 手工指定。
头显侧 `adb tcpip 5555` 只需在每次重启后执行一次。

工具：

```bash
./doubao_repro.sh --device             # 直接装头显 /sdcard/Download 里的包并抓栈（推荐）
./doubao_repro.sh --pull              # 拉回 PC 再 install-multiple 全量装并抓栈
./doubao_repro.sh --inspect a.apk     # 只看包名 / ABI / targetSdk / uses-feature
./doubao_repro.sh base.apk split1.apk split2.apk
```

退路（让 10.4.0 停在可用状态）：头显流量全走本机网关，所以可以先看清它请求了哪些域名，
再把升级检查接口整条 REJECT 掉，不改 apk、不破坏签名：

```bash
./start_quest_proxy.sh hosts          # 列头显命中过的字节系域名, 认出升级接口
# 在 quest-lan.yaml 的 rules 顶部加一行:  - DOMAIN,<升级接口域名>,REJECT
./start_quest_proxy.sh reload         # 热加载, 不用重启网关
```

## 头显投屏（scrcpy）

实测结论（scrcpy 5.0.1，无线 adb，1600x854 / 90Hz 正常出帧）：

- 摘下头显后 `mWakefulness=Asleep`、display `OFF`，此时任何采集都会失败；
  `adb shell input keyevent KEYCODE_WAKEUP` 可以远程点亮面板，脚本已内置。
- `screencap` 在 VR 合成器下**永远返回 0 字节**（醒着也一样），只有 scrcpy 这条路能出画面。
- 面板点亮但系统判定「没戴上」时，VR 壳层不渲染，抓出来是全黑加透镜边缘漏光——
  要看到真画面必须戴上，或者把头显**面朝下**放着骗过佩戴检测。
- 采集与投屏本身可以远程做，App 的授权弹窗（比如 Copilot 的共享屏幕）只能戴着头显点。

```bash
./start_quest_cast.sh probe   # 不开窗口, 录 4 秒验证链路
./start_quest_cast.sh         # 单眼 HD 实时投屏
./start_quest_cast.sh full    # 双眼完整画面
./start_quest_cast.sh rec     # 投屏同时录到 quest_cast.mp4
```
