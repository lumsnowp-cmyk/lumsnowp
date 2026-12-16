# 定位模拟器（REA 自研版）

一个从零手写、可直接安装运行的 Android 模拟定位 App。它是对 `模拟定位助手 v2.1.1`（包名 `com.xmstudio.locationmock`）逆向分析后的**独立重写实现**：不包含原包任何代码、资源或签名，也不需要登录、会员、网络接口。

- 包名：`com.rea.mockloc`
- 版本：1.9.2（versionCode 18）
- 体积：166,912 B（约 163 KB；新增椭圆曲线验签与收藏中心）
- minSdk 21 / targetSdk 33 / compileSdk 35
- 语言：Java（纯原生 Framework API + 一个 WebView 地图页，无 AndroidX、无 Kotlin、无第三方 SDK）
- 签名：自签 `CN=FakeLocationRebuild`（证书 SHA-256 `1ee23b9082e9f6d908291e79ffd0a94568b298274a1bee5deb48163ab78a1b64`，与第一轮重打包包同证书）
- 成品：`dist/定位模拟器-1.9.2.apk`（166,912 B，SHA-256 `E3386428853D5B4960E30DED5408EA7214DEF655926EAA72FB19C09257057688`，验证见 `docs/验证记录.txt` 第十九节）
- **授权协议 1.9.2 起为 ML2 非对称签名（P-256）**：APK 内只有公钥，逆向也拿不到签发能力；旧 88 位密钥全部失效，需用新版管理端重新签发（见第 1.5 节）
- 独立交付包（只含当前版 APK、安装脚本、说明、校验值、整套 zip）：`E:\C盘搬家\用户文件夹\Desktop\定位模拟器-APK安装包\`

## 1. 能做什么

| 功能 | 说明 |
| --- | --- |
| **路线模拟** | 在地图上依次点途经点（可拖动、撤销、清空）→ 选 **汽车 / 步行 / 自行车**（默认 40 / 5 / 15 km/h，可改）→ **「沿道路」默认勾选**（OSRM 公共服务按驾车/步行/骑行沿真实路网规划，失败自动重试一次，仍失败退回直线）→ 结束方式 **循环 / 往返 / 单次** → 按真实时间沿折线匀速推进，注入的 Location 自带 **speed 与 bearing**；规划完成后自动打开地图预览页：绿色折线是真实路网，蓝色圆点每 0.5 s 跟随当前注入位置，状态栏/悬浮窗/通知显示百分比与剩余距离；主界面「查看路线」按钮可随时回到预览；运行中重新点「开始路线模拟」可**热切换**路线 |
| **地图选址** | 内嵌 Leaflet + 多图层瓦片（免 Key）。**默认「智能街道 / 智能卫星」：国内（含港澳台）自动用高德，海外自动切 OSM.de / Esri，地图中心跨国境时自动换源并在 GCJ-02↔WGS84 间换算已选点，不需要手动猜坐标系**；另保留手动层：高德标准 / 高德卫星 / Esri 街道 / Esri 卫星 / Esri 浅灰 / OSM。所有瓦片经本地缓存层（看过的区域断网可看），「离线包」可按 10–13 / 12–15 / 14–17 级预下载当前视野——**1.6.0 起菜单直接显示"需下载 Y 张（已保存 X 张）"，只下载缺失瓦片，已保存的直接跳过，全部已保存时点一下就结束**；「实际位置」按钮：模拟停止时现场定位、模拟运行中回放开始模拟前记录的真实位置，在地图上画蓝点 + 精度圈并居中（不动图钉）；点地图/拖图钉即可回填坐标；运行中从地图改点会**直接热更新**注入 |
| 坐标注入 | 通过 `LocationManager.addTestProvider` 注册 `gps` / `network` 测试 Provider，按设定间隔持续 `setTestProviderLocation` |
| 坐标系换算 | 输入可选 `GCJ-02（高德/腾讯）`、`WGS84（GPS 原始）`、`BD-09（百度）`，内部统一反算为 WGS84 后注入 |
| 小数位截断 | 完整 / 13 位 … 4 位（与原版一致，用 `BigDecimal` 向下截断） |
| 随机半径 | 不开启 / 50 / 100 / 300 / 500 米，每轮在圆内随机抖动 |
| 刷新间隔 | 100 / 150 / 250 / 350 / 450 / 1000 ms |
| 前台服务 | 常驻通知显示"正在模拟定位 x,y"，通知栏带「停止」按钮，避免被系统回收 |
| 悬浮窗 | 可拖动的浮窗，实时显示注入坐标，自带「停止 / 关闭」；默认贴右下角，不挡输入区 |
| 收藏点位 | 「收藏当前点」保存经纬度/海拔/坐标系，点击载入；**长按可改备注或删除**（1.3.1 新增改备注，备注里不能含 `\|`） |
| 粘贴坐标 | 从剪贴板提取两个数字，按 `>90` 自动判断经纬顺序（高德/百度分享文本可直接粘） |
| 快速跳转 | 「模拟位置设置」直达开发者选项；「悬浮窗权限」直达授权页 |
| 参数热更新 | 运行中修改坐标后再点「开始模拟」，下一轮注入立即生效，无需先停止 |

## 1.1 v1.7.0 改进（按底层代码 / 交互界面 / 后期方向三部分）

**底层代码**

- **服务状态单一数据源**：新增 `MockState` 不可变状态快照（running / mode / 坐标 / 进度 / ETA / 实时速度），`MockService` 是唯一发布者，Activity 只订阅、不再轮询 `Binder.isRunning()` 自行推断，消除 1.3.1 曾出现的服务提前解绑竞态。
- **坐标转换统一入口**：`Coord.convert(lat, lng, from, to)` 取代调用方各自拼 `toWgs84` / `fromWgs84`，避免重复或漏转；JVM 回归覆盖三坐标系互转、幂等、海外不偏移。
- **瓦片缓存容量上限**：超过 8000 张按 LRU（文件最后访问时间）淘汰最旧 15%，避免缓存无限增长；`serve` 命中即刷新访问时间。
- **路由 Provider 抽象**：OSRM 逻辑抽到 `OsrmRouteProvider`，返回结构化 `RouteResult{lats,lngs,source,error}`；以后接离线路由只需替换实现，不改 Activity。
- **构建脚本兼容 PowerShell 5.1**：不再依赖 `utf8NoBOM` 与 .NET ZipArchive 的隐式加载。

**交互界面**

- **首次使用引导**：首次启动弹三步配置说明（开发者选项选模拟位置应用 / 权限 / 悬浮窗），并附合规提示；只弹一次。
- **状态栏紧凑 + 可展开**：状态栏只显示关键信息，点击展开详情区（进度 / 剩余 / ETA / 实时速度 / 注入坐标）。
- **坐标系常驻提示**：「当前注入：GCJ-02（高德）→ WGS84」，随输入坐标系 Spinner 实时更新。
- **收藏搜索**：新增搜索框，按备注或坐标过滤；点击/长按索引映射回原始数据，不会错位。
- **删除二次确认**：长按删除收藏改为确认弹窗，避免误删。
- **深色模式**：新增 `values-night` / `drawable-night`，跟随系统深色主题。

**后期方向**

- **运动学真实度**：场景模板「城市驾驶 / 骑行」启用起步 3 秒加速 + 临近折点 25 m 内平滑减速；写入 Location 的 speed 随实时速度变化。
- **场景模板**：标准（匀速）/ 城市驾驶（32 km/h 循环）/ 日常步行（5 km/h 单次）/ 骑行（15 km/h 往返），选择即预设速度与循环方式。
- **GPX / KML 路线文件**：支持导入 GPX `trkpt/wpt` 与 KML `coordinates`（WGS84），导出 GPX 1.1 到 `Download/rea-mockloc-route.gpx`。

## 1.2 v1.8.0 离线路由方案 1 + 2

- **方案 1 · 路线结果缓存**：新增 `RouteCache`（本地文件缓存，键 = 服务器 + 模式 + 途经点序列的 SHA-256）+ `CachedRouteProvider`（装饰器）。同一路线再次规划时**零流量命中**，预览标题显示「·沿道路（缓存）」，断网也能出真实路网路线。缓存上限 200 条、LRU 淘汰、损坏条目自动清理；主界面显示「路线缓存：N 条 · X MB」，可一键清空。
- **方案 2 · 可配置路由服务**：场景模板卡新增「路由服务」输入框，留空 = 公共 OSRM，可填自建 OSRM 地址（自动补全 `route/v1/`）；地址参与缓存键，切换服务不会混用旧结果；输入含非法scheme时拒绝保存。

> 边界：缓存只对**完全相同**的途经点序列命中（坐标保留 6 位小数参与哈希），选点位置差一点就会重新联网；它解决「重复路线 / 断网复用」，不解决「断网规划全新路线」——后者需要方案 3（本地路由引擎）。

## 1.3 v1.9.0 密钥授权（安装后首屏必须填密钥）

**启动链路**：`AndroidManifest` 的 LAUNCHER 改为 `.LicenseActivity`；`MainActivity.onCreate / onResume` 与 `MockService.onStartCommand` 各加一道 `License.isActivated()` 门禁，未授权 / 过期 / 被停用一律回到激活页，任何入口都绕不过去。已授权时 `LicenseActivity` 无感直达主界面，不会每次都要求填密钥。

**首屏交互**：深色渐变 + 玻璃卡片、锁图标呼吸动画、卡片错落入场、按钮涟漪与按压回弹、错误抖动、成功打勾动画；显示本机 16 位设备码（可复制）、密钥输入框（可粘贴）、可选的在线核验地址；激活成功后自动进入主界面。

**密钥协议**（与桌面授权端 `license_core.py` 严格一致）：

- payload `ML1|<dev16>|<dur5>|<kind1>|<seq8>`（37 B），`sig = HMAC-SHA256(master, payload)[:16]`，密钥 = `ML` + Crockford Base32(payload) + Base32(sig)，共 88 字符，展示时每 4 位一组。
- 设备码 = SHA-256(ANDROID_ID + 硬件指纹) 前 10 字节 Base32；`*`×16 为通用密钥。
- 有效期从**首次激活**开始计时（`dur` 为小时数，0 = 长期）；本地激活记录带 HMAC 签名且 `seen` 时间单调推进，防篡改 / 防回拨。
- 可选在线核验：APK 高级设置填管理台地址后，激活 / 启动时请求 `/check`，服务端明确拒绝（停用、删除、到期、设备不匹配）才拦截；网络不通按本地结果放行，绝不误锁。

**新增文件**：`LicenseCodec.java`（纯 Java 协议，可 JVM 回归）、`License.java`（设备码 / 激活记录 / 在线核验）、`LicenseActivity.java`、`res/layout/activity_license.xml`、`res/drawable/` 下授权页专用背景与图标、`jvmtest/LicenseInteropTest.java`、`jvmtest/LicenseFileTest.java`、`install-apk.bat`。

**配套桌面端**：`E:\工具软件\新建文件夹\定位模拟器授权管理端\`，桌面入口「定位模拟器 · 密钥授权管理.exe」，详见该目录 `使用说明.md`。

## 1.4 v1.9.1 L1 防逆向加固（密钥协议不变）

**为什么要做**：1.9.0 的 `LicenseCodec.secret()` 用三段字符串拼接，会被 javac / d8 常量折叠成
完整明文，dex 里一搜就能拿到主密钥；类名全部未混淆，且没有运行时签名校验，改 dex 重签名即可绕过首屏。
客户端校验不可能做到绝对防破解，这一层的目标是把破解成本从「五分钟」抬到「要动汇编 + 动态调试」。

| 措施 | 实现 | 效果 |
| --- | --- | --- |
| R8 标识符混淆 | `build-apk.ps1` 第 4 步由 `d8` 换成 `java -cp d8.jar com.android.tools.r8.R8`，规则 `app/proguard-rules.pro`（`-dontshrink -dontoptimize`，只混淆不裁剪） | dex 共 126 个类，仅 4 个 Manifest 组件类与 5 个 WebView JS 方法保名，其余变成 A / B / C |
| 密钥材料加密存放 | `LicenseCodec.secret()` 与 `Fingerprint` 的期望指纹改为 byte[] 异或 + 位置因子、运行时还原 | dex 字符串池里已搜不到主密钥与证书指纹明文 |
| 签名证书自校验 | `Integrity.java` 取 `GET_SIGNATURES` 的 SHA-256 与 dex 内加密的期望值比对 | 改 dex 后换证书重签即失效 |
| classes.dex 完整性 | 构建期把 dex 的 SHA-256 加密写入 `assets/integrity.dat`，运行时复算比对 | 只改 dex 也失效；同步改 assets 仍需重签，仍被上一道挡住 |
| 多点门禁 | `License.current` / `LicenseActivity` / `MockService` 各校验一次，失败禁用激活并给中文提示 | 单点 patch 不足以绕过 |
| 构建期自洽 | 签名后复算 APK 内 dex 与 integrity.dat；`Fingerprint.java` 由脚本按当前 keystore 动态生成 | 换 keystore 不会把正版挡在门外 |

**没做的**（继续加固的优先级）：非对称签名（HMAC → ECDSA，根治伪造密钥，是唯一「即使完全逆向也造不出密钥」的一层）、
JNI/native 下沉（本机无 NDK）、商业加固壳、在线强制短期令牌。

**兼容性**：密钥协议、`master.key`、设备码、88 位密钥格式、桌面授权管理端全部未变；已签发密钥继续可用，
管理端无需升级。新包可用 `adb install -r` 覆盖 1.9.0（同证书），已激活记录保留。

**新增文件**：`Fingerprint.java`（纯 Java，JVM 可测）、`Integrity.java`（Android 自校验）、
`app/proguard-rules.pro`、`jvmtest/FingerprintTest.java`、`jvmtest/verify_apk_hardening.py`。

## 1.5 v1.9.2 非对称授权（ML2）+ 收藏中心与交互修正

**A · 授权从 HMAC 升级为 ECDSA P-256（根治「逆向即伪造」）**

| 项 | 旧（ML1） | 新（ML2） |
| --- | --- | --- |
| 密钥材料 | 客户端内置对称主密钥，签发与校验共用 | 客户端只内置 **公钥**（X.509 SPKI 91 字节，异或打散）；私钥只在管理端 |
| 密钥格式 | `ML-` + 88 位（20 位载荷 + 16 位 HMAC） | `ML` + 165 位（60 位载荷 Base32 + 103 位 ECDSA 签名 Base32） |
| 载荷 | dev/dur/kind/seq（20 字节） | `ML2\|dev16\|dur5\|kind1\|seq8`（37 字节） |
| 签名 | HMAC-SHA256 截 16 字节 | ECDSA-P256-SHA256，原始 r‖s 64 字节，Java 侧手工拼 DER 后 `SHA256withECDSA` 验签 |
| 逆向后果 | 搜到主密钥即可无限自行签发 | dex 里没有私钥，**改 dex 也造不出可用密钥**（只剩「改校验逻辑」这条路，需动态调试） |
| 兼容 | — | Android 5.0+ 全支持（选 P-256 而不是 Ed25519 的原因） |

- 新增 `ec_p256.py`（纯 Python 椭圆曲线实现，无第三方依赖，`python ec_p256.py` 自检）、`gen_keys.py`（密钥生成/读取）、`license_priv.py`（私钥标量打散存放）、`license_pub.json`（公钥 x/y/SPKI）。
- `license_core.py` 改为 ML2：`issue_key` / `parse_key` / `VerifyServer` 全部走签名；`KEY_LEN=165`，`pretty_key` 每 4 位加 `-`。
- Java `LicenseCodec` 重写：内置打散公钥、Base32 编解码、原始签名转 DER、`parseKey(raw)` 直接验签；本地激活记录的防篡改密钥改为独立的 `recordKey()`（与签发能力无关）。
- JVM 回归 `jvmtest/LicenseMl2Test.java`（由 `run.ps1` 用管理端 Python 现场签发一把真密钥）验证：长度/前缀/验签/篡改拒绝/设备匹配/SPKI 稳定，16 项全 PASS。
- **注意**：ML2 后旧 88 位密钥全部失效（协议不兼容），需要新版管理端重新签发并在手机上重新激活一次。

**B · 五项功能与 UI 改动**

1. **地图页「☆ 收藏」**：选点模式下底部多一个收藏按钮，把当前图钉坐标（按当前图层坐标系）存进收藏，弹窗可填备注。
2. **回到主界面**：`确定选址`/`确定路线` 后本来就直接回主界面；本次去掉了「开始路线模拟」成功后**自动跳地图预览**的行为，改为留在主界面并在状态栏显示「已开始路线模拟：… N 个折点路线」。
3. **单次路线停在终点**：`MockService` 新增 `routeFinished`，到达终点后不再 `removeProviders()` 停服，而是把速度置 0、持续在终点注入，状态显示「已到达终点（定位保持在终点）」；只有用户手动「停止」才会摘掉测试 Provider。
4. **路线收藏 + 收藏入口上移**：路线可命名收藏（模式/速度/循环/沿道路/坐标系/全部途经点一起存），与位置收藏共用一个「收藏」对话框（两个页签 + 搜索 + 长按改备注/删除）；入口从页面底部卡片移到**主界面右上角**，按钮上实时显示收藏总数。
5. **排版与交互**：根布局改成「固定标题栏 + 可滚动内容」，标题栏左侧应用名、右侧收藏入口；收藏列表改为双行卡片式（名称 + 坐标/模式摘要）；空列表给出对应引导文案。

**新增文件**：`res/layout/dialog_favorites.xml`、`jvmtest/LicenseMl2Test.java`、`src/ec_p256.py`、`src/gen_keys.py`、`src/license_priv.py`、`src/license_pub.json`。

## 1.6 v1.9.3 在线更新（GitHub Release / 自建清单）

**链路**：启动静默检查（6 小时节流）或点主界面底部「v1.9.3 · 检查更新」→ 取清单 → 有新版本弹窗 → 用户点「立即更新」→ 后台下载 + 进度 → 校验 → 交给系统安装器覆盖安装。

- 默认更新源写死在 `UpdateManager.DEFAULT_SOURCE`（当前为 `lumsnowp-cmyk/lumsnoowp`）；`mockloc_update` 里的手工值优先。**长按版本行**可改：
  1. `owner/repo` → 走 GitHub Release API（`/releases/latest`），自动挑带版本号的 `.apk` 资源；
  2. `https://…/update.json` → 自建清单（字段：`versionName` / `versionCode` / `url` / `notes` / `size`）。
- 「跳过此版本」写入 `skip_version`，该版本不再自动提示但可手动检查；「以后再说」只关弹窗。
- **安全边界**：下载完先用 `getPackageArchiveInfo` 校验「包名相同 + 签名证书相同 + versionCode 高于当前」，三项任一不过直接删包报错，不进安装器。
- Android 8+ 首次更新会引导到「安装未知应用」开关（`REQUEST_INSTALL_PACKAGES` + `canRequestPackageInstalls`），开一次长期有效。
- 新增 `ApkFileProvider`（手写最小 ContentProvider，只暴露 `cacheDir/update` 下一个文件，路径做穿越校验），因为本项目不引 androidx 的 FileProvider。
- `res/xml/network_security_config.xml`：默认仍禁明文 HTTP（与 targetSdk 33 默认一致），只给 `127.0.0.1` / `localhost` 开口，用于 `adb reverse` 本地清单自测。
- R8 keep 规则补 `ApkFileProvider`（Manifest 按类名实例化，混淆后 `ClassNotFoundException` 会让App 一启动就崩）。

**版本号说明**：1.9.3 的 `versionCode` 定为 **20**（跳过 19），这样自测时顶到 20 的测试包可以直接被正式包覆盖回落，不用卸载（卸载会丢 mock 位置授权与激活状态）。

## 1.7 v1.9.4 在线更新端到端打通（GitHub Releases）

- `DEFAULT_SOURCE` 定为 `lumsnowp-cmyk/lumsnowp`（public / main）。
- 新增 `UpdateManager.explain404()`：`/releases/latest` 返回 404 时先探 `/repos/{repo}`，能通再探 `/releases?per_page=1`，据此区分「仓库不存在或私有」与「仓库在但没发 Release（需要在 GitHub 上传 APK）」，后者给中文明确提示。
- 仓库从 0 commit 起步：先落 README 首个提交，再用 REST API 建 `v1.9.3`、`v1.9.4` 两个 Release 并挂上 APK（web 端上传二进制在本机 Chrome for Android 上不可用，附件选择器只提供相机/媒体）。
- 真机端到端验证：1.9.3(vc20) → 检查更新 → 弹窗「最新 v1.9.4（GitHub）/ 171 KB」→ 下载 → 校验 → ColorOS 安装器 → 安装成功 → vc21 / 1.9.4；激活、收藏、`MOCK_LOCATION` appop、坐标注入与悬浮窗全部保持。
- 限制：仓库必须保持 Public；最后一步安装必须用户点系统安装器；国内直连下载约 2–5 KB/s。

## 2. 目录结构

```
定位模拟器-自研版/
├─ app/
│  ├─ build.gradle                  # Gradle（Android Studio 可选构建）
│  ├─ keystore/rea-mockloc.jks      # 自签证书（storepass/keypass 均为 123456）
│  └─ src/main/
│     ├─ AndroidManifest.xml        # 不写 package，package 由 namespace / 构建脚本注入
│     ├─ assets/                    # 地图页：map.html + leaflet.js/css（本地打包，不走 CDN）
│     ├─ java/com/rea/mockloc/
│     │  ├─ MainActivity.java       # 参数面板、权限、收藏（搜索/改备注/确认删除）、订阅 MockState、场景模板、GPX 导入导出、按 crs 处理地图回传坐标
│     │  ├─ MapActivity.java        # 地图页：WebView + JS Bridge；图层表 LAYERS[]（单一真源）与 CRS 换算；pick / route / preview；离线包菜单（只下缺失瓦片）与下载线程；「实际位置」按钮
│     │  ├─ Geo.java                # 中国大陆 / 海南 / 台湾 / 香港 / 澳门 边界多边形，inChina / inHkmt 判定，polygonsJson() 下发给 JS
│     │  ├─ TileCache.java          # 瓦片缓存层：shouldInterceptRequest → 文件缓存 → 后台线程联网落盘；同坐标系源互为备援；高德空白占位过滤；isCached 供离线包跳过已保存瓦片
│     │  ├─ RealLocation.java       # 真实定位：模拟停止时现场要一次 gps/network/passive 定位（超时退最近已知），模拟开始前把真实位置记入 Prefs（1.6.0）
│     │  ├─ MockService.java        # 前台服务、测试 Provider、注入循环、路线推进（speed/bearing + 运动学）、悬浮窗、通知、MockState 唯一发布者
│     │  ├─ MockState.java          # 不可变状态快照（running/mode/坐标/进度/ETA/实时速度），服务与 UI 之间的唯一状态通道（1.7.0）
│     │  ├─ RouteProvider.java      # 路线规划抽象接口 + RouteResult（1.7.0）
│     │  ├─ OsrmRouteProvider.java  # OSRM 实现：URL 拼接、8 s 超时、失败重试一次（1.7.0）
│     │  ├─ GpxRoute.java           # GPX/KML 解析与 GPX 导出（1.7.0）
│     │  ├─ RouteCache.java          # 路线规划结果缓存：SHA-256 键 + LRU + 损坏清理（1.8.0）
│     │  ├─ CachedRouteProvider.java # 缓存装饰器：命中零流量，未命中委托并回写（1.8.0）
│     │  ├─ OsrmRouteProvider.java   # OSRM 实现：支持自定义服务器地址（1.8.0）
│     │  ├─ Coord.java              # WGS84/GCJ-02/BD-09 互转（convert 统一入口）、随机抖动、截断
│     │  └─ Prefs.java              # SharedPreferences 存取输入、收藏、上次图层（map_layer_v15）与最近真实定位（real_loc_v16）
│     └─ res/                       # 布局（activity_main 卡片式 / activity_map）、样式（styles.xml）、圆角按钮与卡片 drawable、图标、文案
├─ docs/
│  ├─ 地图选址-标准图-1.2.1.png
│  ├─ 地图选址-卫星图-1.2.1.png
│  ├─ 路线选点-1.3.0.png
│  ├─ 路线运行-1.3.0.png
│  ├─ 路线预览-1.3.1.png
│  ├─ 收藏备注-1.3.1.png
│  ├─ 图层菜单-1.4.0.png
│  ├─ 全球图层-Esri卫星-巴黎-1.4.0.png
│  ├─ 全球图层-Esri街道-巴黎-1.4.0.png
│  ├─ 全球路线预览-巴黎-1.4.0.png
│  ├─ 智能街道-荆州高德-1.5.0.png
│  ├─ 智能街道-巴黎OSM-1.5.0.png
│  ├─ 智能卫星-香港Esri-1.5.0.png
│  ├─ 智能卫星-深圳高德-1.5.0.png
│  ├─ 真机-图层菜单-1.5.0.png
│  ├─ 真机-智能卫星-香港Esri-1.5.0.png
│  ├─ 真机-智能卫星-深圳高德-1.5.0.png
│  ├─ 真机-离线包-荆州-1.5.0.png
│  ├─ 真机-离线断网-荆州-1.5.0.png
│  ├─ 真机-主界面-1.6.0.png
│  ├─ 真机-地图页-1.6.0.png
│  ├─ 真机-实际位置-1.6.0.png
│  ├─ 真机-实际位置-模拟运行中-1.6.0.png
│  ├─ 真机-离线包-只下缺失-1.6.0.png
│  ├─ 真机-离线包-已全部保存-1.6.0.png
│  └─ 验证记录.txt
├─ dist/定位模拟器-1.9.1.apk        # 当前成品（历史 1.2.1~1.9.0 同目录保留）
├─ jvmtest/run.ps1 + RunTests.java  # JVM 回归（27 项：Coord 互转/幂等、MockState、GPX/KML 导入导出）
├─ build-apk.ps1                    # 一键构建（aapt2 + javac + R8 混淆 + integrity.dat + zipalign + apksigner）
├─ build.gradle / settings.gradle / gradle.properties
└─ README.md
```

## 3. 构建

### 方式 A：命令行（推荐，已实测）

依赖：Android SDK（build-tools 35.0.0、platform android-35）、JDK 17+。

```powershell
pwsh -NoProfile -ExecutionPolicy Bypass -File .\build-apk.ps1
# 自定义工作目录/输出目录：
pwsh -NoProfile -ExecutionPolicy Bypass -File .\build-apk.ps1 -WorkDir D:\REA\work\mockloc-build -OutDir .\dist
```

脚本做的事：把 `app/src/main` 复制到纯 ASCII 临时目录（aapt2 无法处理中文路径）→ 在临时 Manifest 注入 `package="com.rea.mockloc"` → `aapt2 compile/link`（`-A assets` 带上地图页资源）→ `javac` → `d8` → 用 `System.IO.Compression` 把 `classes.dex` 塞回 APK → `zipalign -p 4` → `apksigner`（v1+v2）。证书缺失时会用 keytool 自动生成。

### 方式 B：Android Studio / Gradle

用 Android Studio 打开本目录即可（AGP 8.7.3、namespace 写法）。首次构建需联网拉取 AGP。签名配置已写在 `app/build.gradle`。

## 4. 安装与首次配置（关键）

1. 安装 APK：`adb install -r dist\定位模拟器-1.9.1.apk`，或用桌面独立交付包里的「一键安装到手机.bat」（OPPO/ColorOS 会弹"涉及敏感权限"，点「继续安装」）。
2. 打开 App，**首屏是「授权验证」页**：复制 16 位设备码 → 桌面授权管理端签发密钥 → 粘贴激活（详见 1.3 节）。激活后进入主界面，按系统弹窗授予**位置信息**（选"使用时允许"）和**通知**权限。
3. 点「模拟位置设置」进入开发者选项，找到 **「选择模拟位置信息应用」**，选中 **定位模拟器**。
   - 这是 Android 的硬性要求：没有在开发者选项里被选中，`addTestProvider` 一定抛 `SecurityException`。
   - ColorOS 上 `adb shell appops set ... android:mock_location allow` 和 `pm grant` 都会被拒（shell 无 `MANAGE_APP_OPS_MODES` / `GRANT_RUNTIME_PERMISSIONS`），只能手动选。
4. 需要悬浮窗时点「悬浮窗权限」，在系统页面允许"显示在其他应用上层"（ColorOS 路径：设置 → 应用 → 特殊应用权限 → 悬浮窗）。
5. 回到 App 填坐标（或点「地图选址」在地图上点一下 → 「确定选址」自动回填）→ 选坐标系 → 点「开始模拟」。状态区显示 `运行中 · 注入 39.907299, 116.391259` 即成功。
6. 地图选址页（1.6.0 起顶部为两行工具栏：标题 + 「图层：xxx」「离线包」「回到图钉」「实际位置」四个按钮）：点地图放图钉 / 拖动图钉，「图层：xxx」按钮弹出 8 个图层，**前两项是默认的智能层**：
   - **智能街道（默认）**：地图中心在中国大陆/海南/台湾 → 高德标准图（GCJ-02）；在香港/澳门/海外 → OSM.de（WGS84，失败自动退 Esri 街道）。把地图拖过国境线会自动换源，已放的图钉/途经点同步换算坐标，不会跳位。
   - **智能卫星**：大陆 → 高德卫星 + 路名（GCJ-02）；港澳台/海外 → Esri 影像 + 地名（WGS84）。港澳台不用高德卫星是因为高德在港澳台的"路名层"实际是一张不透明街道图，会盖住影像（探测记录见 `docs/验证记录.txt` 第十三节）。
   - 手动层仍保留：高德标准 / 高德卫星 / Esri 街道 / Esri 卫星 / Esri 浅灰 / OSM，坐标系与 1.4.0 一致。「回到图钉」一键回中，选择会记住。
   - **实际位置**（1.6.0）：点一下 → 模拟未运行时现场向 gps / network / passive 要一次定位（最长等 6 秒，拿不到就用系统最近一次记录的位置），按当前图层的坐标系换算后在地图上画蓝点 + 精度圈并居中，底部显示 `实际位置 lat, lng（±精度 m）`；它**不移动图钉、不改选址结果**。模拟运行中系统只会返回注入的假坐标，此时改为回放「开始模拟前」自动记录的真实位置并提示"显示开始模拟前记录的实际位置"。
   - **离线包**（1.6.0 改为只下缺失瓦片）：菜单每档直接显示 `需下载 Y 张（已保存 X 张）≈ 体积`，已全部保存的档显示 `已全部保存（N 张），无需下载`，点它只弹提示、不启动下载；需下载的后台只拉缺失瓦片，进度 `离线包 14–17 级：d / Y 张`，完成 Toast `新下载 ok / Y 张，跳过已保存 X 张`。同一范围连点两次，第二次零流量。超过 20000 张会拒绝，先放大地图。「清空缓存」一键删除。所有瓦片请求都先走本地缓存，看过的区域天然离线可用。
   - 运行中直接从地图改点并确定，注入坐标**立即切换**，不用回主界面再点开始。瓦片全部免 Key；首次查看某区域需要联网。
   - 国内选址用高德；海外选址（出国、境外路线测试）切到 Esri 系列即可，巴黎/纽约/东京都有完整街道与卫星图。
7. 路线模拟（1.3.x）：主界面绿色区块 → 「① 在地图上依次点途经点」→ 地图上按顺序点出起点/途经/终点（可拖动微调，「撤销」「清空」）→「确定路线」→ 选 汽车/步行/自行车（速度框自动填 40/5/15 km/h，可改）→ 结束方式 循环/往返/单次 →「沿道路」**默认已勾选**（联网请求 OSRM，按模式对应驾车/步行/骑行路网；失败自动重试一次，仍失败按直线连点并在状态栏说明）→ 「② 开始路线模拟」。
   - 规划完成后会**自动打开地图预览页**：绿色折线 = 真实路网路线（起/终标记），蓝色圆点 = 每 0.5 s 刷新的当前注入位置，「回到当前位置」可追着看；返回主界面后区块里多出「查看路线：汽车·沿道路」按钮，随时点开。
   - 状态栏显示 `汽车·沿道路 循环 · 40 km/h · 37% · 剩余 1.2 km · 23.1312, 113.2570`，悬浮窗同步显示百分比与当前坐标，通知栏每 3 秒刷新一次。
   - 坐标处理：地图选点按**当前图层**的坐标系回传并带上 `crs` 标记（高德=GCJ-02，Esri/OSM=WGS84），注入前统一反算为 WGS84；沿道路时先用 WGS84 请求 OSRM（全球路网，海外同样可用），返回折线直接注入，画回地图时按当前图层换算。
   - 途经点顺序即行进顺序；「循环」到终点后回到起点，「往返」到终点后原路折返，「单次」到终点后自动停止并移除测试 Provider。
   - 刷新间隔（100~1000 ms）同样控制路线位置更新频率；速度按真实流逝时间累计，切后台也不丢进度。
   - 驾车模式会遵守 OSM 标注的单行/禁转，所以路网路线可能绕行而不是两点间最短直线，这是正常的。
8. 收藏备注（1.3.1）：在「收藏位置」列表里**长按**某条 → 「修改备注」输入新名字（如"公司楼下"）→ 保存；坐标/海拔/坐标系保持不变，重启后仍保留。

> 注意：注入的是 WGS84。国内地图/微信读到的是 GCJ-02，所以填高德坐标（GCJ-02）时 App 会先反算成 WGS84 再注入，地图上才会落在同一点。地图页返回的坐标按**当前实际生效的底图源**处理（智能层由地图中心所在区域决定子源）：高德源 → 输入坐标系自动切到 GCJ-02；OSM/Esri 源 → 自动切到 WGS84（坐标本身不再偏移）。

## 5. 实现要点（对应逆向结论）

- **测试 Provider**：`gps` 用 `addTestProvider("gps", false, true, true, true, true, true, true, 3, 2)`，`network` 用 `(false, false, false, true, true, false, false, 2, 2)`——比原版多声明了 `supportsBearing/supportsSpeed`，这样路线模式写入的航向与速度才会被系统接受；每轮对两个 Provider 都 `setTestProviderLocation`，与原版 `l2.q.c()/e()` 的行为一致。
- **反检测字段**：`extras = {satellites=7, locationType=7, LM-YXD=1}`；定点模式 `bearing=0/speed=0`，路线模式写入线段航向与设定速度；`elapsedRealtimeNanos` 每轮刷新；Android 10+ `setElapsedRealtimeUncertaintyNanos(0)`；Android 12+ `Location.setMock(false)`（系统仍会在 dumpsys 标记 mock provider，这是系统层行为，App 无法抹掉）。
- **路线推进**：`MockService.startRoute()` 把 WGS84 折线预计算成累计距离表 `routeCum[]`，每轮 tick 用 `SystemClock.elapsedRealtime()` 的真实间隔 `dt` 推进 `routePos += speed × dt`，再在折线上线性插值出 lat/lng 与航向；循环/往返用取模映射，单次到终点补发最后一帧后 `stopSelf`。
- **沿道路规划**：`https://router.project-osrm.org/route/v1/{driving|foot|bike}/{lng,lat;...}?overview=full&geometries=geojson&steps=false`，取 `routes[0].geometry.coordinates`；8 秒超时，失败等 1.5 秒重试一次，仍失败回退直线连点并在状态栏说明原因。
- **路线预览页**：`MapActivity` 以 `mode=preview` 打开，把 WGS84 折线按当前图层换算（高德→GCJ-02，全球图层原样）后交给 JS `setPreviewPath()` 画绿线并 `fitBounds`；同时 `bindService` 拿 `LocalBinder`，每 0.5 s 读 `getLatitude()/getLongitude()` 调 `setCurrent()` 移动蓝点。主界面轮询在"刚点开始 / OSRM 还在规划"期间不会提前解绑（`pendingStart`/`routePlanning` 守卫），否则规划完成时 Binder 已被释放会导致启动失败。
- **地图图层与坐标系**（1.5.0）：`MapActivity.LAYERS[]` 是图层唯一真源。每层 `Layer{auto, cn, abroad, hkmt}` 由若干子源 `Sub{crs, max, url, labelUrl, attribution, fallback}` 组成；`subAt(中心点)` 决定当前生效的子源：智能层先看 `Geo.inHkmt()` → 用 `hkmt` 子源，否则 `inChina ? cn : abroad`。`layerSpecJson()` + `Geo.polygonsJson()` 把同一套规则和多边形下发给 `map.html`，JS 侧 `regionOf()/subFor()` 算出区域（cn / hkmt / abroad）后调 `Android.onRegion(r, crs)`，Java 侧 `applyRegionGcj()/setCrs()` 把图钉与途经点在 GCJ-02↔WGS84 间换算后重新下发，所以跨国境时点位不会跳。手动层仍为 高德标准 / 高德卫星 / Esri 街道 / Esri 卫星 / Esri 浅灰 / OSM，图层下标存 `Prefs.map_layer_v15`。Esri 瓦片模板 `https://server.arcgisonline.com/ArcGIS/rest/services/{服务}/MapServer/tile/{z}/{y}/{x}`（`services.` 子域在国内不可达），World_Street_Map / World_Imagery 到 19 级，Light_Gray 到 16 级；OSM 走 `https://tile.openstreetmap.de/{z}/{x}/{y}.png`，失败自动退 Esri 街道。
- **区域判定**（`Geo.java`）：中国大陆（含海南）/ 台湾 / 香港 / 澳门 四组多边形，香港北界沿深圳河（22.52–22.57）单独圈出，排除蛇口、南山、宝安；`inChina()` 决定"用不用高德 + GCJ-02"，`inHkmt()` 决定"卫星层是否改用 Esri"。
- **瓦片缓存**（`TileCache.java`）：`WebViewClient.shouldInterceptRequest` → `serve()`。命中缓存直接回文件；未命中**立即返回一根管道**（`PipedInputStream`，不阻塞 WebView 线程），后台线程按瓦片键加锁去重 → 联网下载（失败走备援源）→ 落盘 → 写入管道。MIME 按键名（Esri 影像 = jpeg，其余 png）。高德海外无数据区返回固定空白占位图（路网 179 B / 路名 192 B / 卫星 4235 B，CRC32 固定），一律拒绝缓存以便触发备援；但大陆 style=8 路名层在无标注处本来就是 <300 B 的全透明图，以及 1.6.0 起大陆内标准街道图在高级别空地的 <300 B 近空白格，都是真实内容，按瓦片中心点反算经纬度判在中国境内后照常缓存（否则离线包永远缺这些格、每次都显示"还差几张"）。`isCached(url)` 只查文件不联网，供离线包跳过已保存瓦片。
- **离线包**（`MapActivity.showPackDialog/countMissing/startPack`，1.6.0 重写为"只下缺失"）：点「离线包」按钮时页面通过 `reportBounds → onBounds` 回传当前视野（W/S/E/N + 中心点），Java 据此选定当前子源并弹菜单：10–13 / 12–15 / 14–17 级三档，`tileRange()` 按 Web Mercator 算出各级瓦片范围，四周各多包"半个视野 + 1 张"，这样离线后在当前视野内缩小一级、轻拖或 Leaflet 预取外圈都不会露灰。`countMissing()` 逐张用 `TileCache.isCached()` 比对（底图或标注层任一缺失即算未保存），菜单直接显示"需下载 Y 张（已保存 X 张）"；总数超过 20000 拒绝。后台线程只对未保存的瓦片调 `TileCache.fetchToCache()`，已保存的 `skipped++` 直接 continue、不计入进度；全部已保存时菜单项显示"已全部保存，无需下载"，点它只弹 Toast 不开线程。进度写在地图页底部，完成后 Toast `新下载 ok / Y 张，跳过已保存 X 张`；「清空离线缓存」直接删 `files/tiles`。
- **实际位置**（`RealLocation.java` + `MapActivity.locateReal/showRealLocation`，1.6.0）：`MockService.isMockRunning()`（进程级静态标志，随 startLoop/stopMockInternal 翻转）决定走哪条路。模拟停止：`LocationManager.requestSingleUpdate` 对 gps / network / passive 各注册一次（主线程 Looper），任一先到即 `removeUpdates` 全部并回调；6 秒没到就退回 `getLastKnownLocation` 里时间最新的；拿到即写入 `Prefs.real_loc_v16`（lat|lng|acc|time）。模拟运行中：不向系统要位置（拿到的一定是假的），直接读 Prefs 回放，Toast 说明"显示开始模拟前记录的实际位置（N 分钟前）"；`MainActivity.startServiceAndBind()` 在服务未运行时先 `rememberLastKnown()` 把真实位置存下来。Java 把 WGS84 按当前图层 CRS 换算后调 JS `locateMe(lat,lng,acc,pan)`：蓝点（divIcon）+ 精度圈（`L.circle`）+ `setView(≥16 级)`；跨国境换源时 `pushPoints()` 会用新 CRS 重画蓝点但 `pan=false`，不把用户拖走的视野拉回来。
- **坐标系**：GCJ-02→WGS84 用 4 次迭代反算（北京点误差 <1 cm）；BD-09 走 BD→GCJ→WGS。
- **与原版的差异**：去掉登录/会员/网络请求/高德 SDK/广告位/更新检查；保留参数面板、注入、悬浮窗、通知、收藏；新增"运行中热更新坐标"和"停止即移除测试 Provider"。

## 6. 实测记录（OPPO PHM110 / Android 15）

- `MockService: first shot 39.9072988,116.3912589`（输入 GCJ-02 `39.9087,116.3975`，与独立 Python 复算一致）
- `dumpsys location`：`gps provider [mock]`、`network provider [mock]`、`identity=10410/com.rea.mockloc`、`last mock location=... mock {Bundle[{LM-YXD=1, satellites=7, locationType=7}]}`
- 广州 `23.1291,113.2644`（GCJ-02）→ 注入 `23.131778, 113.259073`，热更新即时生效
- 地图选址（1.2.1）：打开地图 → 悬浮窗自动隐藏（避免盖住「确定选址」）→ 点图得 GCJ-02 `23.124933,113.260610` → 确定 → 主界面立即显示 `运行中 · 注入 23.127614, 113.255285`，`dumpsys location` 同步变化；回到主界面悬浮窗恢复
- 点「停止」后：`provider [mock]` 数量归 0，服务退出，前台通知消失
- 卸载/重装、停止再启动、悬浮窗停止按钮均验证通过
- 坐标单元测试：北京/上海/广州 GCJ→WGS、WGS→GCJ→WGS、GCJ→BD→GCJ 全部 PASS（最大偏差 4.6 cm）
- 路线模拟（1.3.0，广州人民公园周边 3 个途经点）：
  - 地图选点：依次点 3 下得编号标记 + 折线，底部 `3 点 · 891 m`；「确定路线」回主界面显示 `路线：已选 3 个点 · 直线约 0.9 km`
  - 直线 + 汽车 40 km/h + 循环：`dumpsys location` 的 `last mock location` 出现 `vel=11.111111 bear=37.55`，6 秒后 `bear=201.09`（已拐到 2→3 段），状态栏 `汽车 循环 · 40 km/h · 9% · 剩余 809 m`
  - 勾「沿道路」后在运行中重新点开始：OSRM 在手机网络下约 1 秒返回，状态栏变为 `汽车·沿道路 循环 · 40 km/h · 2% · 剩余 3.1 km`（同样的 3 个点，沿路网 3.1 km vs 直线 0.9 km），路线热切换成功
  - 切「步行」：速度框自动变 5；选「单次」并把速度临时改成 500 km/h 跑完 890 m：4 秒时 `81%`，10 秒时状态栏 `路线已完成：步行 890 m`，服务自行停止、`gps provider: ProviderRequest[OFF]`、`last location=null`
  - 运行中点「停止」：ServiceRecord 消失、状态栏「已停止」、测试 Provider 全部移除
- 1.3.1 真机复测（同一组 3 个途经点）：
  - 「沿道路」默认已勾选（dump `checked=true`）；点「开始路线模拟」→ OSRM 约 1 秒返回 → 自动打开预览页，标题「汽车·沿道路」，绿色折线沿东风西路—解放北路一带的真实街道绕行（遵守单行），蓝点从「起」出发沿绿线移动，底部 `当前位置 23.133396, 113.259141`
  - 返回主界面：状态栏 `汽车·沿道路 循环 · 40 km/h · 47% · 剩余 889 m`，出现「查看路线：汽车·沿道路」按钮
  - 修复：主界面轮询在规划期间误把服务解绑，导致 `applyRoute` 时 Binder 为空、服务没启动（预览页一直"等待位置…"）→ 加 `routePlanning` 守卫；预览页绑定改为 `BIND_AUTO_CREATE` 后 `onServiceConnected` 正常回调
  - 收藏改备注：长按「点 1 · 23.128385,113.260589」→ 弹「修改备注 / 删除此收藏 / 取消」→ 改成 `Office-1` 保存 → 列表显示 `Office-1`，`force-stop` 重启后仍为 `Office-1`
- 1.4.0 全球图层真机测试（同一台手机、手机网络）：
  - 「图层」菜单 6 项正常弹出；荆州本地切 **Esri 卫星**：影像正常加载（沙市机场一带清晰可见，地名标注为中文）；切 **Esri 街道**：国内只有主干道，16 级显示 Esri 自家的 "Map data not yet available" 占位瓦片（国内详细度不如高德，属数据源限制）
  - 主界面输入巴黎 `48.8584, 2.2945`（WGS84）→ 打开地图：**Esri 卫星** 影像落在战神广场/军事学校，地名标注 `Jardin du Champ de Mars`、`Stade Émile Anthoine`；切 **Esri 街道** 后街道名齐全（Avenue de Suffren、Port de la Bourdonnais…），图钉不跳动（同为 WGS84）；切回高德后图钉坐标不变（境外不做 GCJ 偏移，符合预期）
  - 地图上另点一处 → 确定选址 → 主界面 `48.859787, 2.295628`，输入坐标系自动切到 **WGS84**，状态栏 `已从地图选取：…（WGS84）`
  - 路线：Esri 街道图层下点 2 个途经点（塞纳河两岸）→ 确定路线 → 状态栏 `已选取路线：2 个途经点（WGS84）` → 开始路线模拟（汽车·沿道路）→ OSRM 返回跨耶拿桥与阿尔玛桥的路网 → 预览页绿线严丝合缝压在 Esri 街道上（证明预览没有多做 GCJ 转换），蓝点从「起」沿绿线移动，底部 `当前位置 48.862466, 2.294233`
  - 预览页运行中切 **Esri 浅灰**：底图换成浅灰 + 路名，绿线/蓝点位置不变；切 **OSM**（官方源）：底图灰屏（国内不可达），绿线/蓝点照常；改为 openstreetmap.de 镜像后重新安装，OSM 标准图在手机上正常加载
  - 卸载重装后图层选择保留（`Prefs.map_layer`）
- 1.5.0 智能图层 / 缓存 / 离线包（同一台手机；本轮解锁后 Wi-Fi 可见屏幕测试，早先一轮锁屏后台探针走手机网络）：
  - 电脑浏览器 JS 测试页（`maptest.html`，内联 map.html 真实脚本）：荆州 → cn/gcj 高德；巴黎、首尔 → abroad/wgs OSM.de；香港、澳门、台北 → hkmt/wgs Esri；深圳 → cn/gcj；26 个边界点 `inHkmt` 判定全部与预期一致
  - 电脑 JVM 回归（真实 `TileCache.java` / `Geo.java` + android 替身类，48 项 ALL PASS）：含"serve 立即返回管道、jpeg MIME、管道送达 18 267 B、缓存命中 png、海外三张占位图拒绝、大陆空路名层照常缓存、清空缓存"
  - 真机：打开地图默认「图层：智能街道」→ 荆州沙市机场一带高德标准图；菜单 8 项（智能街道 / 智能卫星 在最前）；切「智能卫星」→ 高德卫星 + 路名（`logcat: region=cn crs=gcj`）
  - 真机香港：主界面输入 `22.3193, 114.1694` → 地图落在旺角，**Esri 影像 + 繁体地名**（`region=hkmt crs=wgs`， attribution `Tiles © Esri`）；缩小到 12 级向北拖过深圳河 → 底图自动换成高德卫星 + 路网（`region=cn crs=gcj`，`region crs -> gcj`），图钉坐标同步换算成 GCJ-02
  - 真机离线包：「离线包（当前视野）」→ 14–17 级 225 张 ≈ 5.5 MB → 底部 `离线包 14–17 级：125 / 225 张` → 缓存 324 → 551 张（13.5 MB）；`svc wifi/data disable` 断网后在 14–16 级之间缩放、拖动，底图完整无灰格，logcat **0 条**瓦片错误
  - 真机早先一轮（锁屏后台探针）：巴黎 L0 `region=abroad crs=wgs` + OSM.de 瓦片落盘、离线包 ok=2/2；断网后打开巴黎 14 级无任何 IO 错误
- 1.6.0 离线包只下缺失 / 实际位置 / 新排版（同一台手机，Wi-Fi，解锁亮屏）：
  - 电脑 JVM 回归 **50 项 ALL PASS**（新增 `rejectTiny` 对大陆标准街道图近空白格返回 false、对巴黎返回 true）
  - 真机离线包：定位到荆州碧桂园一带后打开菜单 → `10–13 级：已全部保存（100 张），无需下载`、`12–15 级：已全部保存（105 张）`、`14–17 级：需下载 45 张（已保存 194 张）≈ 1.1 MB`（低级别早被以前的离线包覆盖，只剩高级别缺）→ 选 14–17 → `logcat: offline pack 离线包 14–17 级 ok=41/45 skipped=194 of 239 in 3s`，缓存 6,019 → 6,060 张；再开菜单 → `需下载 4 张（已保存 235 张）`（那 4 张是 <300 B 的大陆空白格，旧规则把它们当海外占位拒掉了 → 已修）
  - 修复后回图钉处重测：菜单 `14–17 级：需下载 190 张（已保存 60 张）` → `ok=190/190 skipped=60 of 250 in 14s` → 再开菜单 `14–17 级：已全部保存（250 张），无需下载` → 再点它：**logcat 0 条新 offline pack 记录**，只弹 Toast，不启动下载线程
  - 真机实际位置：地图页点「实际位置」→ 4 秒内拿到定位（`LocationManagerService: network/passive/gps provider added registration … removed registration`）→ 地图居中到 `实际位置 30.321448, 112.274828（±179 m）`，蓝点 + 精度圈落在荆州碧桂园中央公园一带，图钉原地不动
  - 真机实际位置（运行态）：主界面「开始模拟」后进地图页点「实际位置」→ 不向系统发定位请求（logcat 0 条 provider registration）→ Toast `模拟运行中：显示开始模拟前记录的实际位置（0 分钟前）`，蓝点落在开始模拟前记下的 `30.322127, 112.275182（±15 m）`；停止后服务消失
  - 新排版截图：`docs/真机-主界面-1.6.0.png`（浅灰底 + 四张白色圆角卡片：① 位置 / ② 模拟参数（含开始·停止·状态条）/ 路线模拟 / 工具 / 收藏）、`docs/真机-地图页-1.6.0.png`（两行工具栏 + 底部坐标/确定选址）、`docs/真机-实际位置-1.6.0.png`、`docs/真机-实际位置-模拟运行中-1.6.0.png`、`docs/真机-离线包-只下缺失-1.6.0.png`、`docs/真机-离线包-已全部保存-1.6.0.png`

详见 `docs/验证记录.txt`。

## 7. 已知边界

- 地图页只做"选点/选途经点"：没有 POI 搜索/地理编码（高德 Web 服务 API 需要 Key，故意不接入）、没有按目标 App 自动切坐标系。
- 路线模拟是**匀速直线插值**（沿道路时沿 OSRM 折线），不模拟加减速、等红灯、随机停顿；海拔固定用输入框的值。「沿道路」依赖 OSRM 公共服务（有速率限制、偶尔不稳定），不可用时自动退回直线。
- 地图瓦片依赖联网，但 1.5.0 起所有看过的瓦片都会进本地缓存，并可在地图页按**当前视野**预下载离线包（10–17 级分档，单次上限 20000 张；1.6.0 起只下缺失瓦片）。离线包只覆盖下载时的视野（含半视野余量），不是全球离线——全球离线瓦片是 TB 级数据，不在本 App 范围内；没缓存的区域断网时为灰底，但手输坐标与注入功能不受影响。Esri 街道图在国内只到主干道、放大后会出现 "Map data not yet available"，国内请用高德/智能层；OSM 走德国社区镜像 `tile.openstreetmap.de`，适合轻度个人使用。
- 「实际位置」在模拟运行中只能显示开始模拟前记录的那一次真实位置（Android 在模拟运行时向本 App 自己的定位请求返回的也是注入坐标，这是系统行为，无法绕过）；模拟停止后点它会重新现场定位。室内拿不到 GPS 时用 network 定位，精度可达上百米，蓝点外的淡蓝圈就是精度范围。
- 手动选「高德卫星」图层时，港澳台会显示成一张街道图（高德在港澳台的路名层是不透明整图，属数据源问题），这是智能卫星层在港澳台改用 Esri 的原因；要港澳台卫星请用「智能卫星」或「Esri 卫星」。Esri 影像单张 0.7–4 s，比高德慢。
- 悬浮窗依赖系统授权；未授权时只注入、不显示浮窗，不影响功能。
- Android 12+ 部分 App 会通过 `Location.isMock()` 或 `AppOps` 自行识别模拟位置；本 App 已做 `setMock(false)` 与常见 extras 伪装，但不能保证绕过所有检测。
- 仅供个人测试、开发调试使用；请勿用于打卡作弊、诈骗或其他违反平台规则与法律的场景。

## 8. 与第一轮逆向产物的关系

逆向报告、jadx 源码、apktool 工程、两个"行为不变的重打包包"仍在 `..\模拟定位助手-逆向\`。本目录是**全新实现**，不依赖那些产物，也不需要原包。原包只用于确认"无加固壳、R8 混淆"以及提取注入参数与服务结构。

## 1.8 v1.9.5 地图风格主界面 + 内置离线包（2026-12-02）

- 主界面重做为设计稿的地图风格：整屏地图底图（WebView+Leaflet，复用 map.html 与 TileCache）+ 左上角「定位模拟器」白色悬浮标签 + 右侧放大/缩小/图层按钮 + 左下角比例尺（按缩放级别与纬度实时换算）+ 底部三栏（定位和模拟参数 / 模拟路线 / 收藏夹，点击切换、再点收起为纯地图）。
- 点地图或拖动蓝色箭头图标即可选注入位置（JS onPick → 输入框，坐标系自动对齐当前图层）；运行中地图上显示带方向箭头的蓝色当前位置图标（heartBeat 每秒刷新），停止后隐藏。
- 收藏中心从弹窗改为底部面板（复用 dialog_favorites 布局），底部栏「收藏夹」实时显示总数；主题换为 MainTheme（NoActionBar），状态条与比例尺悬浮在地图上。
- 荆州区域离线瓦片打包进 APK assets/tiles（市域 z10-11 + 城区 z12-15，共 1138 张 / 5.6 MB，由 D:\REA\work\build-tiles.ps1 生成，index.txt 做成员索引）；TileCache 三级查找：文件缓存 → APK 内置包 → 联网（含备援源），isCached 同步识别内置包（离线包对话框会把内置范围显示为已保存）。
- 版本 versionCode=22 / versionName=1.9.5；APK 从 175 KB 增至 6.35 MB（增量即瓦片包）。
## 1.9 v1.9.6 界面迭代：拖动手柄 / 一键离线包 / 图标拆分（2026-12-03）

- 底部面板上边缘新增可拖动「——」手柄：上拖面板变高（最高约 72% 屏高），下拖过矮松手即收起只剩底部三栏；面板高度动态化（panelBox + OnTouchListener）。「定位模拟器」标签去掉内置蓝点。
- 参数面板「① 位置」下新增「离线地图包」卡片：显示本机缓存张数/MB，点「一键下载当前视野离线包（10–15 级）」直接按当前视野下载缺失瓦片（复刻 MapActivity tileRange/countMissing/startPack，JS reportBounds → Bridge.onBounds），已完整/视野过大均有提示，不弹菜单。
- 收藏夹：去掉「路线收藏」页签（数据保留），搜索框提示改「经纬度填写搜索」，底部「收藏夹 N」只统计位置收藏。
- 右侧控件：缩放按钮组下新增独立蓝色圆形定位按钮（点击回中注入点 centerOnMarker）；图层按钮换 Material layers 矢量图标；地图定位标记改纯圆形无箭头（map.html home-dot）。
- 版本 versionCode=23 / versionName=1.9.6；真机 OPPO PHM110 全项通过（手柄拖动、一键下载补 14 张缺失瓦片后提示完整、收藏文案、回中），无崩溃。APK 6,358,512 字节，SHA-256 286E1B83…1A。

## 1.10 v1.9.7 界面改版：四栏重排 / 实际位置按钮 / 行驶路线显示（2026-12-03）

- 底部栏目拆分：「定位和模拟参数」拆为【定位】与【模拟参数】两栏，底部现为四栏（定位/模拟路线/收藏夹/模拟参数）。「开始模拟」「停止」「收藏当前点」移入定位页①位置卡片；「离线地图包」移入模拟参数页。
- 拖动手柄「——」加粗加宽（36dp 高、56×8dp 灰条），收合/展开时调 mapResize() 同步刷新地图容器。
- 右侧新增「实际当前位置」按钮（十字准星 ic_my_location）替代原定位回中按钮：停止时现场 GPS 定位显示蓝点+精度圈（locateReal 复刻），运行中回放开始前记录的真实位置；室内无 GPS 有明确提示。
- 路线面板：点「模拟路线」默认最大化；选点按钮文案改「在地图添加起点终点途径点」并配绿色路线图标（ic_route_add）；路线模拟开始后面板自动收起，主界面整屏显示行驶路线折线（绿色 polyline + 起/终标记 + 当前蓝点，setPreviewPath 前置 invalidateSize，收面板 1.5s 后按整条路线重 fit），停止模拟即清除折线。
- 悬浮窗贴边吸附：拖动全程 clamp 在屏幕范围内，松手自动吸附最近左/右边缘（Y 方向限制不出屏）。
- 删除主界面左上角 Leaflet 默认缩放控件（mode !== 'home' 时才启用），修复被「定位模拟器」标签遮挡；地图页右侧 +/− 保留。
- 版本 versionCode=24 / versionName=1.9.7；真机 OPPO PHM110 全项验证通过（四栏切换、实际位置提示、悬浮窗吸附、路线面板最大化+折线整屏显示 200m 视野）。APK 6,362,760 字节，SHA-256 D8C0E618…DEC8。
## 1.11 v1.9.8 悬浮窗美化 + 路线收藏回到收藏夹（2026-12-03）

- 悬浮窗重排版：深色半透明圆角背景（约 85% 不透明 + 1dp 白描边），三层结构——绿点+模式标题（粗体，路线模式显示「汽车·沿道路 N%」）→ 坐标独立行 → 路线模式绿色进度条（定点自动隐藏）；「停止」红色胶囊、「关闭」半透明白胶囊。
- 收藏夹恢复「路线收藏」页签（1.9.6 起仅藏 UI、数据一直在）：「收藏这条路线」进入收藏夹，页签「位置收藏 N / 路线收藏 N」，底部入口角标统计两者总数；点击路线载入全部参数，长按改备注/删除。
- 顺手修复：拖动手柄（全宽 36dp、z 序最上）吞掉收藏夹页签上半部分点击——手柄只在灰条热区（中心 ±45dp）内拦截拖动，热区外触摸放行下层；收藏夹页签行下移 40dp 完全避开手柄区。
- 版本 versionCode=25 / versionName=1.9.8；真机 OPPO PHM110 验证通过（悬浮窗定点/路线两种形态、进度条、页签切换与路线收藏列表显示）。APK 6,363,073 字节，SHA-256 5F8D80D3…1CD。

## 1.12 v1.9.9 循环改成来回循环 + 往返折返次数（2026-12-03）

- 「循环（回到起点）」重做为真正的**起点⇄终点来回循环**，下拉文案缩短为「循环（来回走）」「往返（折返 N 次）」「单次（到终点停）」，路线信息行追加模式后缀（· 无限循环 / · 往返 N 次 / · 单次）。
- **修复「往返只走到终点就不动」**：旧 `advanceRoute()` 把 `routePos` 压回 `[0, routeTotal]` 后再叠加位移，到达终点后每帧被弹回终点附近。改为单调递增的 `routeTraveled` 作为唯一推进量，用三角波映射折线位置：`p = traveled % (2*total)`，`reverse = p > total`，`pos = reverse ? 2*total-p : p`；往返模式用 `legCount = floor(traveled/total)`、`rounds = legCount/2` 判定结束。
- **新增折返次数**：往返模式专属步进器「− N + 次」（1~99），语义为**完整来回趟数**（N 趟 = 2N 个单程，走完停在**起点**），悬浮窗轮次显示「第 2/5 次 · 去程」，`remainingMeters()` 按 `foldTarget*2*routeTotal - traveled` 折算。
- 收藏路线记录扩展为 `name|mode|speed|loop|snap|crs|pts|fold`（第 8 段为 1.9.9 新增，旧记录缺该段按 3 次兜底），收藏夹副标题追加「· 折返 N 次」，载入后次数原样恢复。
- 版本 versionCode=26 / versionName=1.9.9；真机验证：循环连跑 4 趟以上持续折返、往返 2 趟 200 km/h 约 30 秒走完回起点、单次稳定停终点、次数 3→5 联动正常。APK 6,367,244 字节，SHA-256 B5A7FAE6…6A1E。

## 1.13 v1.9.10 界面体验六项修正（2026-12-03）

- 悬浮窗顶部加 44dp 半透明拖动条（`floatGrip`），整卡空白处也可拖动，松手贴左/右边缘吸附；`addView` 后按真实窗口宽度校正一次 x，避免 `WRAP_CONTENT` 变宽后右侧探出屏幕（`FLAG_LAYOUT_NO_LIMITS` 下原窗口 629px > 预设 570px）。
- 「导出 GPX」提示由完整绝对路径改为「已导出 GPX：Download/rea-mockloc-route.gpx」，不再被状态栏胶囊截断。
- 坐标系选项缩短为「GCJ-02（高德）」「WGS84（GPS）」「BD-09（百度）」，修复模拟参数页 `ParamSpinner`（weight 1.4）显示不全。
- 「导出 GPX / 导入 GPX/KML」从「场景模板与路线文件」卡底部上移至路线卡「收藏这条路线」下方，默认高度即首屏可见；原位置删除，第二张卡改名「场景模板与路由服务」。
- 场景模板 Spinner 改 `spinnerMode="dialog"` + `prompt="@string/prompt_scene"`，修复下拉列表从面板底部向下展开时探出屏幕、末尾项被底部栏遮挡。
- 场景模板说明文案回归纯运动学描述（「标准：匀速推进，不模拟加减速」），不再与循环模式提示的「起点 ⇄ 终点一直来回」重复。
- 版本 versionCode=27 / versionName=1.9.10；真机验证：循环/往返 1 次（停起点）/单次（停终点）三模式回归通过，拖动条贴边吸附生效，模板弹窗选「骑行」联动速度 15 + 往返模式 + 次数条。APK 6,367,320 字节，SHA-256 A9BDA0B5…73A9。


## 1.14 v1.9.11 三套地图图标分离 / 收藏载入根因修复 / 授权管理器接通（2026-12-03）

- **图标体系重做**（`assets/map.html`）：目标点（注入位置/收藏点）改为橙色水滴图钉 `#FF6D00`、26×26、`iconAnchor [13,26]`、`zIndexOffset 300`、可拖动；模拟位置改为蓝色 `#2F7BE8` 圆点 20px + 白心 + `simPulse` 呼吸光环 + 右侧永久 tooltip「模拟位置」；实际位置改为绿色 `#00A870` 圆点 + 同步变绿的精度圈 + 右侧永久 tooltip「实际位置」。主屏（`mode==='home'`）左下新增三色 `#legend` 图例。
- **「三个点分不清」根因**：`setMarkerAt(lat,lng)` 原先只判断 `mode === 'pick'`，主屏 home 模式调用是空操作，从收藏夹载入后主屏图钉不移动、留着上一个位置的旧图钉，叠加模拟点与实际点即成三个几乎相同的蓝点。现改为 `mode === 'pick' || mode === 'home'`。
- 新增 `resetOverlays()`（init 清掉残留 realDot/realRing/currentDot）、`hideMarker()`、`syncOverlap()`（`latLngToContainerPoint` 算像素距离，<26px 时图钉 `setOpacity(0.25)` 淡出而非隐藏），`zoomend` 亦调用。
- `MainActivity`：新增 `coordSync` 字段；`setupMainMap()` 给 `etLat`/`etLng` 挂 `TextWatcher`；新增 `pushMarkerFromInputs(boolean center)`（输入框坐标 → WGS84 → 按 `mapGcj` 换算 → `setMarkerAt`，center 时 `centerOnMarker()`）；`loadPointRecord` 末尾改 `pushMarkerFromInputs(true)`，载入收藏自动平移到收藏点；`MainMapBridge.onPick` 用 `coordSync` 包裹 `setText` 防互相触发。
- **授权管理器与 App 打通**：桌面原管理器为 1.0.0（ML1，88 位），APK 自 1.9.2 起为 ML2 非对称协议（165 位）。管理端 1.9.11 重建：`license_core.py` 增 `parse_legacy88()`（88/84 位 → `b32decode` → 校验 `ML1|dev16|dur5|kind1|seq8`）；`admin_app.py` 增 `do_upgrade88()` 与 `upgrade88` 接口（读回设备码/时长/类型 → `issue_key` 重签 → 写库 → 旧 key `active=0` → 审计「升级旧密钥」），版本 1.9.11、窗口标题带版本；`ui.html` 头部加「协议 ML2 · 密钥 165 位」pill、工具栏加「⇧ 升级旧密钥」弹窗，改完以原 `_UI_MASK` 异或 + `zlib` 重新加密回 `ui.bin`。App 端 `LicenseCodec.parseKey` 对 88 位密钥给专属提示，`activity_license.xml` hint 改为「ML- 开头 165 位」。
- **附带修复**：`UpdateManager` 增 `compareVer/cleanVer/num`，`isNewer` 无 versionCode 时逐段比大小（原先只比"是否相同"，导致 1.9.11 高于远端 1.9.10 仍弹更新）。
- 互通性回归：Python 签发 → Java 验签 16 项全 PASS（验签、设备码绑定、篡改拒绝、大小写/空格容错、有效期换算）；4 条历史 88 位密钥批量升级为 165 位。
- 版本 versionCode=28 / versionName=1.9.11；真机（OPPO PHM110 / Android 15）验证：冷启动仅橙钉 + 图例、收藏载入平移跟随、三点同屏标签互不混淆、停止模拟蓝点即消、路线模拟起终点与悬浮窗进度正常。APK 6,371,416 字节，SHA-256 C554F844…840A。

## 1.15 v1.9.12 收藏载入后地图跟随 / 模拟与路线同步 / 悬浮窗不再挡底栏（2026-12-03）

- **根因**：「放图钉」与「移动视野」是两条独立 JS 调用（`setMarkerAt` + `centerOnMarker`），面板切换会让 WebView 尺寸变化，Leaflet 仍按旧尺寸投影，视觉上视野没动。新增 `focusPoint(lat,lng,z)`：`invalidateSize` + 放图钉 + `setView(animate:false)` 一次完成，并在 180ms 后补一次 `setView` 保证点落在屏幕中间；`mapResize()` 由单次改为立即 + 80ms + 240ms 三次测量。
- **坐标被反写**：`loadPointRecord` 的 `setText` 原先未屏蔽 watcher，两次 setText 之间（经度已换、纬度仍旧）会推错误图钉，地图回传又把坐标与坐标系写回输入框。现改为 `coordSync = true` 包裹整段回填；新增 `selfPick` 计数，程序自己移动图钉引发的 `onPick` 直接忽略（不改坐标、不改坐标系、不改状态条）。
- **模拟中载入收藏**：`loadPointRecord` 末尾在 `lastRunning` 时显式 `doStart()` 热更新注入点，不再依赖 `onPick` 推断；`doStart()` 成功后调 `ensureVisible(lat,lng)`，蓝点不在视野内才居中。
- **路线收藏**：`loadRouteRecord` 末尾 `setPreview(routePointsWgs84())`，主屏地图画出折线 + 起/终标记并 `fitBounds`，同时出现「查看路线」。
- **WebView 回收**：`onPageFinished` 去掉 `if (mapReady) return`，每次加载都重新 `init`；`init` 开头 `map.remove()` 并清空 marker/realDot/realRing/currentDot，避免地图空白与后续 JS 空操作。
- **悬浮窗**：默认 y 由 `screenH - 300` 改为 `screenH - bottomReserve - 300`（`bottomReserve = max(260, 13% 屏高)`），`ACTION_MOVE` / `ACTION_UP` / 首帧校正均按该底界夹紧，底部四栏不再被遮挡（此前模拟中点「收藏夹」会误触卡片「停止」）。
- 版本 versionCode=29 / versionName=1.9.12；真机（OPPO PHM110 / Android 15）验证：点实际位置后载入收藏跳转正确、20km 远距跳转正确、定点模拟中点收藏蓝点居中且注入热更新不中断、路线收藏载入显示折线与起终点并自动缩放、路线模拟 1/4 回 66% 正常、底栏四栏可点。APK 6,371,416 字节，SHA-256 E94E163E…1F79。

## 1.16 v1.9.13 位置面板四栏加常显标签（2026-12-03）

- 现象：面板第一行纬度/经度、第二行「30」「1」原来只有 `hint`，框内有值后提示消失，看不出是什么。
- 改动：`activity_main.xml` 在两行输入框上方各加一行 10sp `#9CA3AF` 标签——「纬度 Latitude」「经度 Longitude」「海拔 米 Altitude」「定位精度 米 Accuracy」，与输入框同 weight、同 start 边距对齐。
- 说明：海拔 = 注入的 `altitude`（米，默认 30）；定位精度 = 注入的 `accuracy` 水平精度半径（米，默认 1，越大越"不准"）。两者都参与 `startMock` 参数，改完立即生效。
- 版本 versionCode=30 / versionName=1.9.13；真机确认标签显示正常、按钮未越界。APK 6,371,416 字节，SHA-256 136323E6…30BE。

## 1.17 v1.9.14 内置离线包终于能在真机读到 / 内置图后台自动追新 / 长按强制刷新当前视野（2026-12-03）

- **问题**：用户问「国内地图是否是最新的，不是能更新吗」。实测内置包与线上高德同名瓦片逐字节 SHA-256 完全一致（z15/26613/13492、z15/26610/13490、z14/13306/6746、z13/6653/3373 四张），底图本身没过期；但排查中发现两个结构性缺陷。
- **缺陷一（严重，属历史一直存在）**：aapt2 在 Windows 上遍历 assets 子目录时把 zip 条目名写成反斜杠（`assets/tiles\amap-rd-15-26613-13492.png`），而 Android 的 `AssetManager` 只认正斜杠，于是 `getAssets().open("tiles/xxx.png")` 在真机上一律抛异常——安装包内置的 1138 张荆州瓦片（5.66 MB）、`index.txt`、`meta.txt` 全部从未被读到过，「内置离线包」实际形同不存在，兜底全靠联网与文件缓存。修法：`build-apk.ps1` 新增 `[2.5/7]` 步骤 `Repair-AssetSeparators`，aapt2 link 之后重建 zip，把所有含反斜杠的条目名改回 `/`（本次修正 1140 个），`resources.arsc` 仍保持 STORED 供 zipalign/安装器 mmap；`TileCache` 另加 `openAsset()` 正/反斜杠双路兜底。
- **缺陷二**：`serve()` 的优先级是「文件缓存 → 内置包 → 联网」，且 `isCached()` 把内置包也算作已缓存，`startPack` 直接 `skipped++` 跳过，导致内置覆盖区无法通过 App 内按钮更新。修法：命中内置包时立即返回内置图（秒开、无网可用），同时后台 `refreshFromNet()` 静默拉一份线上版本写进文件缓存，下次进入该区域自动命中文件缓存换成新图；同一张瓦片用 `REFRESHING` 集合去重，失败静默不影响显示。
- **新增「强制刷新当前视野」**：长按「下载离线包」按钮弹确认框（`forceFetchToCache()` 先删旧文件再走 `fetchToCache`，不被 `isCached()` 短路），完成后文案为「刷新完成：重下 x / y 张，失败 z 张，用时 n s」。
- **信息区改为两行**：`tvOfflineInfo` 显示内置包自述（新文件 `assets/tiles/meta.txt`：`layer=高德路网 / area=荆州城区 / zoom=z10–15 / count=1138 张 / date=抓取于 2026-12-02`）与本机缓存张数/体积，并提示「有网时自动追新，长按「下载离线包」可强制刷新当前视野」。
- 版本 versionCode=31 / versionName=1.9.14；真机（OPPO PHM110 / Android 15）验证：信息区显示「内置包：高德路网 · 荆州城区 · z10–15 · 1138 张 · 抓取于 2026-12-02」；长按弹「刷新当前视野地图」；开始刷新 → 进度「25 / 182 张」→「刷新完成：重下 182 / 182 张，失败 0 张，用时 13 s」；本机缓存 7846 张 62.1 MB → 7900 张 62.5 MB。APK 6,318,235 字节（重建 zip 后体积下降），SHA-256 0F8333B7C3216694E29B1E0BBF4A01C74103E2F43D474287F6240130A88984F0。

## 1.18 v1.9.15 路线按道路行驶方向走（去/回程分开规划不逆行）/ 接入高德路径规划 / 悬浮窗可收起贴边（2026-12-16）

- **回程逆行根因**：旧实现只给去程 A→B 规划一条折线，回程把它倒过来走（三角波 `routeReverse`），单行道与不可掉头路口必然逆行。现 `MainActivity.planRoadRoute()` 在「沿道路」且循环/往返时，先规划去程，再把途经点倒序用同一 provider 规划回程（B→…→A），拼成 `fwd + ret[1..]` 一条闭环折线，并把去程长度 `splitMeters` 传给服务；`MockService` 新增 `routeClosed/routeSplit`，`advanceRoute()` 闭环分支 `routePos = routeTraveled % routeTotal` 始终正向推进，`legCount = floor(traveled/total)*2 + (routePos>=split?1:0)`，往返目标 `foldTarget*routeTotal`，走完停起点；新增 `isReturnLeg()` 统一去/回判定（悬浮窗、状态文案、剩余里程）。回程规划失败退回单折线三角波。
- **高德路径规划**：新增 `AmapRouteProvider`（implements RouteProvider）：驾车 `v3/direction/driving`（waypoints 一次规划，extensions=base&strategy=0）、步行 `v3/direction/walking`、骑行 `v4/direction/bicycling`（后两者不支持途经点，逐段规划拼接）；输入输出 WGS84，内部 WGS84↔GCJ-02 换算；解析 `paths[0].steps[].polyline`。Key 优先 `Prefs.loadAmapKey()`（`amap_key_v19`），否则读 `assets/amap_key.txt`（不入库）。规划链路：高德 → OSRM → 直线连点，全部走 `CachedRouteProvider` 缓存（tag=amap / base）。
- **悬浮窗收起贴边**：`floating_panel.xml` 根改 FrameLayout(floatRoot){floatCard(原卡片) + floatTab(30dp×68dp 竖把手, 绿点+‹/›)}，新增 `bg_float_tab.xml`；松手贴最近边并 `collapseOverlay()`，点把手 `expandOverlay()`，把手可上下拖；`OnLayoutChangeListener` 按 `overlaySide` 把窗口贴回 0 或 screenW-vw。
- 版本 versionCode=32 / versionName=1.9.15；真机（OPPO PHM110 / Android 15）验证：往返 5 次去/回两次独立规划入库（45 点 / 41 点）、去程→回程→去程正常；循环 去程 0%→回程 66%→去程 2% 持续；往返 1 次自然走完「往返 1 次已完成（定位保持在起点）」，悬浮窗「· 已结束」；悬浮窗拖边收起/点开、点「停止」正常。APK 6,326,567 字节，SHA-256 763E3144…BF97A。
## 1.19 v1.9.16 授权密钥换新（旧密钥全部作废）/ 授权页清理 / 管理台 1.9.13（2026-12-16）

- **换钥**：ECDSA P-256 密钥对整体轮换。新私钥仅打进授权管理台 exe（license_priv.py），新公钥写入 LicenseCodec.PUB_ENC（91 字节 DER SPKI，与 license_pub.json 逐字节一致）；旧私钥签发的密钥在新 APK 上验签失败——「签名校验失败：密钥不是本授权端签发」。授权库 10 条旧密钥已清空（先备份到 ackups\license_20261216_142637.db）。
- **公钥内嵌安全**：公钥只验签不能签发；私钥只在管理台 exe 里，不进 APK。
- **授权页**：删掉底部「本应用仅用于开发调试与个人测试」字样，只保留版本号；在线核验保持 1.9.15 的**可选**语义（地址留空=纯离线；填了才核对；仅当授权端明确 valid=false 才拒绝，网络不通按本地放行）——未发布的强制在线门禁（startOnlineGate / MainActivity.onResume 节流核验）全部撤销。
- **授权管理台 1.9.13**：① 工具栏新增「⚠ 清空旧密钥」（二次确认 → clear_all：先自动备份 → DELETE 全表 → 审计「清空旧密钥」）；② 在线核验随程序启动自动开启（main() 里 VERIFY.start()，日志记地址）；③ 关窗提醒（pywebview closing 事件：核验运行中第一次点 × 取消关闭并 toast 提示，6 秒内再点才退出）；④ 界面 APK 版本 pill 改 v1.9.16、去掉「⇧ 升级旧密钥」按钮。
- 版本 versionCode=33 / versionName=1.9.16；真机（OPPO PHM110 / Android 15）验证：旧密钥被拒、新密钥离线激活成功（「年卡授权已激活 · 有效期至 2027-12-16 15:00」）、冷启动直接进主界面、授权页底部只剩「定位模拟器 · 1.9.16」；管理台 1.9.13 冒烟：启动自动开核验 8787、签发→清空→库 0 条+备份+审计正常。APK 6,326,567 字节，SHA-256 304FD3AE…4C009D。