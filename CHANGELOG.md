# 定位模拟器 CHANGELOG（自研版）

本文件合并 1.9.21 / 1.9.22 / 1.9.23 / 1.9.24 / 1.9.25 / 1.9.26 / 1.9.27 / 1.9.28 八个版本的更新说明、完整校验值与回滚归档信息。早期版本见 1.9.20 及以前的历史记录。

## 1.9.28（versionCode 45，2026-12-20）

路线缓存新增 7 天有效期：过期自动重新请求路网并覆盖旧缓存；缓存格式/算法版本升到 2，旧缓存读取时自动作废。界面、路线逻辑、授权体系未改，可直接覆盖安装。

- **7 天过期**：`RouteCache` 新增 `TTL_MS = 7L * 24 * 60 * 60 * 1000`，缓存文件第 4 行写入保存时间 `savedAt`；`get` 时 `now - savedAt >= TTL_MS` 判过期，关闭文件后删除该缓存并返回 null，本次自动重新请求高德/OSRM，成功后写入新 `savedAt`。`lastModified` 仍只用于 LRU 命中刷新，不参与过期判断，避免越用越不过期。
- **时间异常保护**：`savedAt <= 0` 或系统时间回拨（`now < savedAt`）同样按过期处理；`isExpired(long savedAt, long now)` 包内可测；`put/get` 增加带 `now` 参数的包内重载供单测固定时间。
- **缓存版本作废旧文件**：`CACHE_VERSION = 2`，文件头由 `REA-ROUTE-1` 升为 `REA-ROUTE-2`；读到旧版本头或损坏文件直接删除并返回未命中，下次规划重新联网取最新路线；设置页「清除路线缓存」按钮保留。
- **版本与单测**：`AndroidManifest.xml` versionCode 45 / versionName 1.9.28；`GpxRoute` 导出 creator 改为 `REA MockLoc 1.9.28`。新增 `D:\REA\work\rc_test\com\rea\mockloc\TestRouteCache.java`：16 项全过（TTL 常量、未过期命中、满 7 天过期并删文件、命中刷新 lastModified 不延长 savedAt、时间回拨、旧头/损坏作废、过期后重写可命中、清理后 count=0）。GPX 边界单测同步 creator 后 13/13 通过。
- **Android 9 模拟器验证（AVD fl28 / API 28，已 root，1.9.28 覆盖安装）**：升级前保留 4 条 `REA-ROUTE-1` 旧缓存。首次规划 3 点路线：`RouteCache MISS → PUT`（points=50 / 93），`RouteQuality source=amap route=1632m / 3719m ok=true`，新文件头 `REA-ROUTE-2`、savedAt=当前毫秒。停止再启动同一路线：`RouteCache HIT → source=cache`（1632m / 3719m）。把两条缓存 savedAt 改为 8 天前再启动：重新 `MISS → PUT → source=amap` 并写回新 savedAt。把一条缓存头改回 `REA-ROUTE-1`：该条 `MISS → PUT` 恢复 v2/source=amap，另一条未改继续 `HIT/source=cache`。测完模拟器路线已停止。
- **OPPO PHM110 真机（Android 15）**：覆盖安装 1.9.28（vc45）成功，启动正常，原有草稿与界面保留（进入模拟路线显示「已选路线 · 5 个点」「✓ 沿道路」）；未在未 root 真机上改时间或拆缓存文件，完整过期流程以模拟器 + 单测验证。
- **已知取舍**：只是有效期不是自动后台刷新，只有再次开始路线模拟时才检查并重新请求；旧缓存没有 savedAt，升级后对应路线第一次启动会多一次联网请求，旧文件在被再次访问、清缓存或 LRU 淘汰时删除；7 天内同一起终点仍直接命中缓存；`savedAt` 为文件内显式记录，不依赖文件 mtime。

## 1.9.27（versionCode 44，2026-12-20）

按真机实测反馈「路线模拟不是按照城市道路走的」「模拟行驶还是改成以前按照道路行走，但是界面按照现在的」「所有的都按照路网行驶，用真机测」：所有路线来源一律先规划真实路网再沿路网行驶，取消「长轨迹原样模拟」旁路；界面保持 1.9.26 现版；修掉草稿直连蓝线叠在路网折线上导致看似斜穿街区的显示问题。授权体系与草稿格式兼容，可覆盖安装。

- **所有路线统一沿路网**：`MainActivity.doStartRoute` 删除 `routeFromFile && routePoints.size() > 8` 的「长轨迹原样模拟」旁路，手动、收藏、导入 GPX/KML 长轨迹全部走 `planRoadRoute`；`cbSnapRoad` 固定勾选并禁用切换，`refreshRouteChips` 固定显示「✓ 沿道路」与「长轨迹沿道路规划 · 自动抽稀关键点」「去程/回程分别沿道路规划 · 不逆行」；`saveRouteUiPrefs`/监听写 `route_snap_v1927/v1926/v1925/v1921=1`；收藏载入强制 `setChecked(true)`。
- **长轨迹抽稀与回程保护**：新增 `RouteSimplify.java`（误差最大线段优先分裂的 Douglas-Peucker 变体），驾车最多 48 个关键锚点、步行/骑行最多 13 个；`planLeg`/`screenRoad` 记录 `RoutePlan: simplify N -> K anchors`。`planRoadRoute` 对回程做异常保护：回程长度 > 去程×1.6+3000 m 时改用 `RouteSimplify.simplify(rawWgs, 4)` 再取 2 个关键锚点倒序重规划（`RoutePlan: return detour ...`），避免倒序高速锚点被当成掉头口绕出数倍里程。
- **路网请求分批与重试**：`AmapRouteProvider` 驾车每批最多 18 点/16 途经点、批间 300 ms、单批失败退避 700 ms 重试一次；`OsrmRouteProvider` 每批 ≤17 条腿（18 点），失败 1200 ms 重试一次，避免长轨迹一次性塞爆接口。
- **吸附质检区分长短路线**：`RouteQuality` 新增 `LONG_TRACK_MAX_SNAP_METERS=2000.0` 与 `check(..., double maxSnapLimit)`；`rawWgs[0].length > 8 || routeFromFile` 的长轨迹用 2000 m 上限，普通 ≤8 点手动/收藏仍用 200 m；>60 m 仍给「途经点最大吸附偏移约 X m」提示，两家失败仍回退直线并在状态里写明原因。
- **修复「斜穿街区」显示叠线**：`map.html` 新增 `hideDraftLine()`，`setPreviewPath` 调 `hideDraftLine(); clearGhostPath();`，`setGhostPath` 调 `hideDraftLine();`；规划成功画出路网折线时隐藏草稿直连线，保留编号圆点与起终标记，停止/清空后恢复草稿线。
- **版本与单测**：`AndroidManifest.xml` versionCode 44 / versionName 1.9.27；`GpxRoute` 导出 creator 改为 `REA MockLoc 1.9.27`。GPX 边界单测同步 creator 后 13/13 通过；`RouteQuality` 单测（中间点距折线 706 m）默认 200 m 判 false、长轨迹 2000 m 判 true；抽稀 JVM 小测 L 形 5000→4、圆环 3000→48、重复点 1000→2、3 点共线→2 通过。
- **真机验证（OPPO PHM110 / Android 15 / serial 995a270f）**：
  - 旧 19 点跨城草稿升级覆盖保留，显示「已选路线 · 19 个点」「✓ 沿道路」「去程/回程分别沿道路规划 · 不逆行」；开始后高德去程 `route=1044205m maxSnap=504m(第13点)`、回程 `route=1092076m maxSnap=504m(第7点)`，长轨迹 `limit=2000m longTrack=true ok=true`，运行「剩余 2136.2/2136.3 km」；放大检查草稿直连线已隐藏、蓝线贴 G75/G42 等道路。
  - 导入 3745 点成都→资阳→内江→重庆沿路 GPX：`simplify 3745 -> 48 anchors mode=0`；去程缓存 344,589 m、maxSnap 47 m；回程全量倒序 1,406,048 m 判异常（`return detour ... replan with fewer anchors`），4 锚点重规划 383,021 m、maxSnap 0 m；运行「剩余 727.2/727.3 km」，蓝线沿真实道路。
  - 该 3745 点路线保存为测试收藏，路线收藏页载入后回显「✓ 沿道路」，开始后同样 3745→48 抽稀、总运行 727.3 km；测完已删除测试收藏，收藏恢复位置 3 / 路线 0。
  - 清空后手动点 3 个途经点（成都东北→资阳→内江方向），开始后高德去程 205,937 m、回程 196,711 m、maxSnap 133 m（≤200 m 常规阈值），`longTrack=false ok=true`，运行「剩余 402.4/401.7 km」；放大蓝线贴 G76/G5013 道路，`dumpsys location` 确认模拟点坐标前移、bearing 由 50.6° 变为 29.9°。
- **已知取舍**：回程兜底只在倒序全量回程异常绕远时触发，兜底回程走 4/2 个关键锚点，不保证逐点复刻去程拐点，可能走不同高速走廊（仍为合法路网、不逆行）；长轨迹 2000 m 吸附上限仅限 >8 点或导入轨迹；乡村路网本身绕行仍在（RouteQuality 异常质检、>60m 提示、失败回退直线并写明原因保留）；本轮 OPPO 真机只复测汽车模式的旧 19 点草稿、3745 点 GPX、收藏、手动 3 点，步行/骑行与 >30 分钟长跑、后台查杀、深色/多语言/分屏未回归；离线覆盖 chip 仍统计当前视野 10–15 级。
- **草稿兼容**：草稿仍为 `files/route_draft.txt`（`gcj|wgs[;m|file];lat,lng;…`，上限 5000 点 / 8 MB），1.9.24–1.9.26 的旧草稿含无标记旧格式继续按 1.9.26 规则识别；区别只是启动时一律重新按路网规划，不再原样直连。测试后 OPPO 当前草稿为手动 3 点路线。

## 1.9.26（versionCode 43，2026-12-20）

按实测反馈「模拟行驶还是改成以前按照道路行走，但是界面按照现在的」：界面保持 1.9.25 现版，行驶视图恢复以前全程路线视角；修复旧手动多点草稿被误判成长轨迹的问题；升级后默认沿道路；授权体系不变，可覆盖安装。

- **恢复全程路线视角**：`map.html` 删除 1.9.25 的 `justStartedRoute` / `centerOnRouteDot` 自动 16 级缩放与边缘平移跟随；`setCurrent` 不再改地图视角；`fitRoute` 去掉运行中拦截与 `force` 参数；`setPreviewPath` 恢复始终 `fitBounds`（仍用动态留白、`animate:false`）。开始模拟后地图保持整条路线视野，蓝点沿高德 / OSRM 实际道路规划折线走；用户可自行双击放大，点「看全程」缩回整条路线；运行中单击不加点、双击只缩放的保护保留。主屏/路线卡/胶囊/按钮版式未改。
- **修复旧手动多点草稿误判**：`files/route_draft.txt` 增加显式标记 `m`（手动）/ `file`（导入），如 `gcj;m;lat,lng;…`、`wgs;file;lat,lng;…`。`loadRouteDraftPoints` 识别 `m`/`manual` 与 `file`；无标记旧草稿 9–200 点按手动路线恢复（`routeFromFile=false`，会正常沿道路规划），超过 200 点仍按导入长轨迹恢复，并回写规范标记。根因：1.9.24 起手动加点不限数量但手动草稿无标记，重启后被 1.9.24 兼容规则按「>8 点即导入轨迹」判成长轨迹原样模拟，直接直线连点不走路网（模拟器 10 点无标记旧草稿稳定复现）。
- **升级后默认沿道路**：新增偏好 `route_snap_v1926` 默认 1，覆盖升级后即使旧 `route_snap_v1925` / `route_snap_v1921` 为 0 也默认勾选「✓ 沿道路」；点 chip 立刻写盘并同步写 v1926/v1925/v1921，`saveRouteUiPrefs` 三个 key 同步写。1.9.25 动态留白、运行中防误加点、RouteQuality 质检全部保留。
- **版本**：`AndroidManifest.xml` versionCode 43 / versionName 1.9.26；`GpxRoute` 导出 creator 改为 `REA MockLoc 1.9.26`。GPX 边界单测同步 creator 后重跑 13/13 通过。
- **验证**：Android 9 模拟器（AVD fl28 / API 28，1.9.25→1.9.26 覆盖安装）原 10 点无标记旧草稿自动改写为 `gcj;m;…`，界面显示「已选路线 · 10 个点」「✓ 沿道路」；开始模拟走真实道路规划（剩余 31.5 km），保持全程路线视野；运行约 5 秒进度 0%→1%、剩余 31.3 km、蓝点沿折线前移且地图缩放/中心不变（`v1926_route.png`、`v1926_run1.png`、`v1926_run2.png`）。旧 v1921/v1925=0 且无 v1926 时 2 点手动草稿默认「✓ 沿道路」（`v1926_default2.png`）；显式 `gcj;file;` 10 点草稿仍「长轨迹原样模拟 · 轨迹原样」（`v1926_file10.png`）；停止后地图单击加点写入 `gcj;m;…`（3 点）。本轮只在 Android 9 模拟器复验，未连 OPPO 真机。
- **已知取舍**：显式导入长轨迹仍按原轨迹模拟、不重新规划（避免 5000 点逐段请求爆量）；无标记旧草稿超过 200 点按导入轨迹处理；「以前按照道路行走」指轨迹沿道路折线走，不再自动进入 1.9.25 的街道级跟随镜头；乡村路网绕行仍在（RouteQuality、>60m 提示、失败回退直线并写明原因不变）；离线覆盖 chip 仍统计 10–15 级。

## 1.9.25（versionCode 42，2026-12-20）

修复实测反馈「路线模拟不是按城市道路走」：默认启用沿道路、动态留白放大视野、运行中禁止地图误加点、起步进入街道级跟随视角；授权体系与草稿格式不变，可覆盖安装。

- **默认沿道路**：新增偏好 `route_snap_v1925` 默认 1；覆盖升级后旧 `route_snap_v1921=0` 且新 key 不存在时，切到「模拟路线」也自动勾选「✓ 沿道路」，无需先点 chip。`cbSnapRoad` 切换即写盘并同步写 `route_snap_v1925` / `route_snap_v1921`，`saveRouteUiPrefs` 两个 key 都写。
- **动态地图留白**：`MainActivity.applyMapFitInsets()` 按 `rootMain` 实际高度、`topOverlay` 下沿、`cardHost` 上沿、`fabCol` 左沿换算 dp 下发 JS `setFitPadding(top,right,bottom,left)`（保证至少 120dp 可视高度）；`showRouteOnMainMap`、`setSegment` 路线段、`onPageFinished` 都补发；卡片展开/收起后 160ms `scheduleMapRefit()` 重算，未运行时重新 `fitRoute`。取代旧的固定留白 `[30,200]/[86,390]`（在 360×640dp 上只剩约 50dp、路线被缩到约 13 级）。
- **运行中禁点地图加点、双击缩放可用**：`map.html` 增加 `routeRunning`、`pendingAdds`、`justStartedRoute`；Java `applyState` 按 `state.running && state.mode == MODE_ROUTE` 调 `setRouteRunning(true/false)`。运行中 home 地图单击 / 双击只缩放，不往草稿加点、不清预览蓝线；停止后恢复单击加点（延迟 320ms 生效，`dblclick` 取消 60m 内待加点）。
- **街道级跟随蓝点**：路线开始运行时 `centerOnRouteDot()` 先缩到 16 级街道视角，把蓝点放到顶部三件套下沿到底部卡片上沿的可见地图带中央（按 `FIT_PAD` 定位）；之后 `setCurrent` 发现蓝点走出可见区边缘（top+26/bottom-26/left 30/right w-78）才重新居中并保持当前缩放。运行中点「看全程」改调 `fitRoute(true)` 仍可缩放到整条路线且不被自动拉回；停止后恢复全程预览。
- **动画时序修复**：内置 Leaflet 1.1.1 的 `fitBounds` 默认带 250ms 动画，会在路线刚起步时把跟随的 16 级视角又拉回全程；`fitPadOptions()` 增加 `animate: false`，且 `fitRoute()` 在 `routeRunning` 时忽略自动调用（只有 `fitRoute(true)` 放行），`setPreviewPath()` 运行中不再 `fitBounds`。
- **版本**：`AndroidManifest.xml` versionCode 42 / versionName 1.9.25；`GpxRoute` 导出 creator 改为 `REA MockLoc 1.9.25`。GPX 边界单测同步 creator 后重跑 13/13 通过。
- **验证**：Android 9 模拟器（AVD fl28 / API 28，1.9.24→1.9.25 覆盖安装）免激活、旧 2 点草稿与设置保留；不点 chip 自动「✓ 沿道路」；短城区回环 `RouteQuality source=amap route=512m straight=462m maxSnap=8m ok=true`、回程 1330m/8m；远距城区 `source=amap route=5354m straight=4631m maxSnap=84m ok=true`、回程 5454m/84m；运行中双击地图草稿 md5 不变、地图放大、预览保留；停止后单击加点、撤销回原 2 点；跟随视角截图蓝点居中约 16 级、蓝线贴道路，运行中「看全程」显示整圈，停止回到全程预览与「开始路线模拟」；切 chip 两次 `route_snap_v1925` 立即写 0/1。
- **已知取舍**：快速在不同位置连续点两下可能被 WebView/Leaflet 识别成双击缩放，只加成一个点或取消第二个；密集加点请稍慢逐下点或用「＋ 加点」；运行中不能加点，先停止。本轮只在 Android 9 模拟器复验，未连 OPPO 真机；乡村路网绕行仍在（RouteQuality、>60m 提示、失败回退直线并写明原因不变）；离线覆盖 chip 仍统计 10–15 级。

## 1.9.24（versionCode 41，2026-12-20）

手动加点交互改版：不限数量、去掉圆点拖动、误点统一用「撤销」回退；授权体系不变，可覆盖安装。

- **手动加点不限数量**：删除 `MainActivity.addCenterPointToRoute` 与 `map.html addRoutePoint` 的 8 点拦截和 `onRouteFull` 回调；地图点选 / 「＋ 加点」可一直加。路线卡节点条前 6 个点 + 「共 N 点」横向滚动，顶部胶囊实时显示点数。
- **去掉圆点拖动**：`map.html redrawRoute` 的编号圆点全部 `interactive:false`，删掉 `draggable` / `dragend`；从圆点上滑动只平移地图，不改坐标。误点统一用「撤销」逐个退回（含「＋ 加点」、导入/收藏载入后的点），或「清空」重来。
- **绘制上限（性能取舍）**：地图上超过 200 个点时只画起/终标记与折线，点数据仍完整保留，可模拟、可撤销、可导出。
- **手动多点与导入长轨迹分流**：新增 `routeFromFile`，仅 GPX/KML 导入置真。`doStartRoute` 只在 `routeFromFile && routePoints.size() > 8` 时走「长轨迹原样模拟 · 不重新规划道路」；手动超过 8 点仍按「沿道路 / 直线连点」规划。实测手动 10 点切「沿道路」启动仍真实走高德路网：`RouteQuality source=amap route=5622m straight=1917m maxSnap=156m(第5/6点) ok=true`。
- **草稿格式**：`files/route_draft.txt` 改为 `坐标系[;file];lat,lng;…`（坐标系 `gcj` / `wgs`），导入轨迹带 `file` 标记，强杀/重启后仍保持长轨迹原样；手动路线不带标记。
- **旧草稿兼容**：1.9.23 及更早草稿没有 `file` 标记，但手动最多 8 个点，读到 >8 点的旧草稿自动判为导入轨迹（模拟无标记 10 点旧草稿升级后直接显示「长轨迹原样模拟」「轨迹原样」）；2–8 点普通旧草稿仍按手动路线恢复。长轨迹上限仍 5000 点 / 8 MB 读取上限不变。
- **其他**：`GpxRoute` 导出 creator 改为 `REA MockLoc 1.9.24`；GPX 边界单测同步 creator 后 13/13 通过。
- **验证**：Android 9（API 28）模拟器 1.9.23→1.9.24 覆盖升级免激活、旧 3 点草稿保留；手动点到 10 点、「＋ 加点」到 11、撤销回到 10 且草稿逐字节一致；圆点滑动不改草稿；手动 10 点切沿道路真实规划；强杀重开保留手动 10 点且不被误判为长轨迹；导入 10 点 GPX 带 `file` 标记并跨重启保持；无标记旧 10 点草稿按长轨迹恢复。OPPO PHM110（Android 15）覆盖升级免激活、收藏角标 3 / 旧 2 点草稿与沿道路设置保留，手动点到 9 点突破旧上限。

## 1.9.23（versionCode 40，2026-12-20）

审查修复版，授权体系、数据结构不变，可覆盖安装。

- **返回键 / 设置页 / 路线显示**：底部弹层打开时系统返回键只关弹层；设置页删除 1.9.20 遗留的「地图页」死按钮，离线地图说明文案与现状一致；短路线距离不足 1000 米显示为米；导出 GPX 后胶囊显示去向，Toast 显示完整文件名。
- **GPX / KML 兼容性**：按 GPX 1.1 同时支持 `trkpt / rtept / wpt`（trk 优先，全非法时回落 rte/wpt），属性顺序不限，单/双引号、命名空间前缀元素、UTF-8 BOM、CRLF 均可解析；非法坐标跳过；读取上限 8 MB。
- **点数边界**：≤5000 点全量导入；≥5001 点保留前 5000 点并提示「文件超过 5000 点，仅保留前 5000 点」，不是整份拒绝。KML 同样截断到 5000。13 项边界单测全过。
- **GPX 导出**：Android 10+ 走 `MediaStore.Downloads`（无需存储权限，重名自动序号）；Android 9 及以下走系统 `ACTION_CREATE_DOCUMENT` 保存页面。
- **离线覆盖口径统一**：地图容器 `resize`、fit 动画结束、从文件选择器返回前台都会先重报真实视野再统计；`countMissing` 走文件名快照内存比对。统计固定为当前视野 10–15 级、最多 20000 张；其他级不在 chip 统计内。
- **后台与规划稳定性**：前台服务启动失败时撤掉残留通知；两家路网失败且无返回时的空指针兜底；往返吸附偏移取去程/回程较大值；检查更新改整段 UTF-8 解码，中文说明不再乱码；两家路网都失败时回退直线并在胶囊/轻提示显示原因及「已按直线连点」。
- **验证补强**：OPPO PHM110（Android 15）真机覆盖安装；Android 11 模拟器完成 1.9.21→1.9.22→1.9.23 跨版本升级，激活/收藏/旧草稿保留；Android 9 模拟器完成 SAF 导出落盘；Android 11/9 模拟器分别验证「路线太短」「缺模拟位置权限」失败后服务与活动通知均清空。

## 1.9.22（versionCode 39，2026-12-20）

处理 1.9.21 列出的三项已知限制，授权体系、数据结构不变。

- **路网吸附质检 `RouteQuality.java`**：高德 / OSRM 返回折线后用输入途经点质检——任一点离折线 >200 m，或折线总长不足途经点直线距离的 95%，判异常并自动换下一家；两家都失败回退「直线连点」并写明原因。路线可用但最大吸附 >60 m 时副标题提示「途经点最大吸附偏移约 X m」。常量：`MAX_SNAP_METERS=200`、`MIN_LENGTH_RATIO=0.95`、`NOTE_SNAP_METERS=60`。
- **主屏离线覆盖 chip**：按当前视野统计 10–15 级已缓存比例，绿色「离线 ✓ 当前视野已预载（10–15 级）」/ 蓝色「离线覆盖 N% · 点此下载当前视野」；点一下只下载缺失瓦片，拖动缩放自动刷新（防抖 350–500 ms），超过 20000 张提示放大后查看。
- **GPX / KML 长轨迹草稿**：草稿从 SharedPreferences 改存 `filesDir/route_draft.txt`（先写 `.tmp` 再原子替换，旧键 `route_draft_v1920` 自动迁移），>8 点不再清空，最多 5000 点；长轨迹只画折线 + 起/终不可拖标记，启动时按原轨迹模拟不再请求路网；路线卡显示「长轨迹原样模拟 · 不重新规划道路」「轨迹原样」；大 JSON 走 `evaluateJavascript`。
- **口径**：导入 >8 点长轨迹后不可拖单点；手动加点上限仍为 8 个，可先「清空」再自己点。

## 1.9.21（versionCode 38，2026-12-20）

1.9.20 改版的细节补强，覆盖安装保留激活、收藏与设置。

- **定位段显示路线虚线**：路线运行中切回「定位」段，地图以半透明蓝色虚线显示整条路线，「模拟位置」蓝点沿线走；停止后自动清除。
- **路线主按钮提示态**：途经点不足 2 个时灰底灰字（0 点提示点地图加途经点，1 点提示还差 1 个），点击只提示不启动；满 2 点恢复「▶ 开始路线模拟」。
- **日志页标清 WGS84**：注入记录与当前状态坐标明确标注 WGS84；卡片/搜索使用 GCJ-02 的差异说明。
- **路线设置记忆**：出行方式 / 速度 / 循环 / 沿道路开关存 `Prefs`，重启恢复；修复首次场景回调覆盖已存设置。

## 校验值（合集目录规范包）

| 版本 | versionCode | APK 字节 | APK SHA-256 | ZIP 字节 | 更新说明字节 |
| --- | --- | --- | --- | --- | --- |
| 1.9.20 | 37 | 6,366,776 | `56D3DABA03D80AD17F681867B55E1138CA36E34AA474795E16BFFC60C246602B` | 6,202,079 | 2,652 |
| 1.9.21 | 38 | 6,366,776 | `F458E421C377A61897A01D2571DAB269F6704DD51B3B07E6FEAEB5E8739F70E4` | 6,203,283 | 2,791 |
| 1.9.22 | 39 | 6,374,968 | `EC7CCCB1903AEDEE69FBA96786CF68218F86503F449A0E5265680ADA5B415B94` | 6,209,184 | 3,819 |
| 1.9.23 | 40 | 6,374,968 | `6A6C2FCCD53F80DB2F3F13374F36529C852808DA3D5D8AAF060862733EACE5F4` | 6,212,979 | 6,995 |
| 1.9.24 | 41 | 6,374,968 | `763528A9735A048684A94F2FB4071D2BB8DE9B28689B04B1CE9183F5FCEE083B` | 6,211,940 | 5,709 |
| 1.9.25 | 42 | 6,379,064 | `61767D4C6069BD3C85B0239442FEAC33AC700616A9F4A10E8572963E63D2B929` | 6,214,535 | 7,197 |
| 1.9.26 | 43 | 6,379,064 | `9CAFFDDB1A7E02F4CE92F5B2A8B09E387EDB43AECFC04CB9F76A573A6346ABF6` | 6,214,222 | 5,860 |
| 1.9.27 | 44 | 6,379,064 | `5F89F84051AD7B6FF233C308FBFDC8A201BA0341F523DDD0494E51483D066F19` | 6,217,111 | 7,779 |
| 1.9.28 | 45 | 6,379,064 | `A343F890695FFF01FCE1C0551FFDC4AD52CF558F2BFAF6F21AC98B133F4455F4` | 6,215,772 | 4,982 |

- 签名证书 SHA-256（1.9.20–1.9.28 全部一致）：`1EE23B9082E9F6D908291E79FFD0A94568B298274A1BEE5DEB48163AB78A1B64`（DN `CN=FakeLocationRebuild`）。
- 1.9.23 ZIP SHA-256：`3424FAEB161482F26A0869D99F7995B41AE5BE790EB1641AA72186D5F90B0A0B`；1.9.23 更新说明 SHA-256：`C9FA37A4539F4959AE6C2E51DBF140BDFBF7FBF557FEF986E44B2A870333CA76`。
- 1.9.24 ZIP SHA-256：`D487F0B41C0FFAFDC61A5C32735D39ECB14D14479799EBA75CFB1DFA08D213E7`；1.9.24 更新说明 SHA-256：`61B9462E9F620BB696BC065671DC8771995F28E9C8C9D0CA1F79EC4C023FB945`。
- 1.9.25 ZIP SHA-256：`3479E68B01954F8143A2B6DA79642A18C776D3351BD4A6B4608AC76F81A4858E`；1.9.25 更新说明 SHA-256：`71F7062D2429791C72676D64DE89EFE9EF3271EAA27ECB4C4B7250EC4FFA12AF`。
- 1.9.26 ZIP SHA-256：`A4705649D01D94A93EA977231396D9B8CC624F481B664DEE75D1738B9A8546F4`；1.9.26 更新说明 SHA-256：`DC01027230B4037BD89BF7680D90A11B56D2780DFAAD0AFF88D91CDF729201F7`。
- 1.9.27 ZIP SHA-256：`5EC7B5C0026A37BAE27672FD1C7C076A21DE19B7B5A3E8AF264B7E77F3B52786`；1.9.27 更新说明 SHA-256：`4C7A10C59DA2B1754D4420FCA55DFEC55014C0E65CBC2D897C7331A05B3A87F3`。
- 1.9.28 ZIP SHA-256：`4B4EEB753B072AF64B1E3B557D2FBE224102C5029F03C47E8181F0AC7380D757`；1.9.28 更新说明 SHA-256：`77A5F5BC986FCA3CF2442B476A6BBD450C4E61D9ED070B12689C3BEC5879BEC8`。
- 1.9.27 APK 内 classes.dex SHA-256：`0C02660496FB9F888EE27D4C4D20B03987DF56383C9266B8077BBCDB74535F16`；1.9.28 APK 内 classes.dex SHA-256：`A438D42E62867BBC768AEF7364D08836D5B7200C328775E64E2F2CDA7E83BDA6`；校验构建日志均显示完整性自洽。
- 归档位置：`E:\C盘搬家\用户文件夹\Desktop\定位模拟器合集\`（1.9.20–1.9.28 的 APK、ZIP、更新说明均保留；上一版 1.9.27 回滚包为 `定位模拟器-1.9.27.apk`，SHA-256 `5F89F84051AD7B6FF233C308FBFDC8A201BA0341F523DDD0494E51483D066F19`）。
- 注意：工程 `dist\定位模拟器-1.9.21.apk` 曾遗留另一份 6,374,968 字节的未归档构建（SHA-256 `8D3E4D9B...`）；回滚请以上表合集目录里的 1.9.21 规范包（`F458E421...`）为准。
- GitHub Release 按用户要求只保留最新版（v1.9.28）；历史回滚包（含 1.9.25–1.9.27）在本地合集目录，不随 GitHub 删除。

## 回滚说明

1. 备份/导出需要的路线草稿与收藏；不同版本升级/降级都保留同一签名，`adb install -r -d` 理论可降级覆盖，但部分系统（如 ColorOS）会拦截版本降级（`INSTALL_FAILED_VERSION_DOWNGRADE`），此时只能卸载后装旧版，卸载会清掉本地收藏/草稿/激活状态。
2. 卸载后装回旧版需重新输入对应设备码的授权密钥（1.9.16 起 ML2 密钥体系未变，旧有效密钥仍可用）。
3. 历史包与校验值以桌面「定位模拟器合集」目录和上表为准。