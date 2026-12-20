package com.rea.mockloc;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.provider.Settings;
import android.text.InputType;
import android.text.TextUtils;
import android.view.MotionEvent;
import android.view.View;
import android.webkit.JavascriptInterface;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class MainActivity extends Activity {

    private static final int REQ_PERM = 1001;
    private static final int REQ_MAP = 1002;
    private static final int REQ_ROUTE = 1003;
    private static final int REQ_IMPORT_GPX = 1004;
    private static final int REQ_LOC_MAIN = 1005;
    private static final int REQ_EXPORT_GPX = 1007;

    /** 场景模板：匀速 / 城市驾驶 / 日常步行 / 骑行（1.7.0） */
    private static final String[] SCENES = {"标准（匀速）", "城市驾驶", "日常步行", "骑行"};
    /** 每个模板：{速度 km/h, 循环模式, 运动学开关} */
    private static final int[][] SCENE_PARAMS = {
            {40, MockService.LOOP_CYCLE, 0},
            {32, MockService.LOOP_CYCLE, 1},
            {5, MockService.LOOP_ONCE, 0},
            {15, MockService.LOOP_PINGPONG, 1}
    };

    private static final String[] ROUTE_MODE_NAMES = {"汽车", "步行", "自行车"};
    private static final String[] ROUTE_SPEED_DEFAULTS = {"40", "5", "15"};

    private EditText etLat;
    private EditText etLng;
    private EditText etAlt;
    private EditText etAcc;
    private Spinner spCoord;
    private Spinner spDecimals;
    private Spinner spRadius;
    private Spinner spInterval;
    private TextView tvStatus;

    // ---- 2.0 地图主屏 ----
    private WebView webMap;
    private boolean mapReady;
    /** 主屏地图当前显示坐标系是否为 GCJ-02（智能图层按中心点变化） */
    private boolean mapGcj = true;
    private TextView tvMapStatus;
    private TextView tvScale;
    /** 当前展开的功能面板：0 定位 / 1 路线 / 2 收藏夹 / 3 模拟参数 / -1 收起 */
    private int openPanel = 0;

    private static final double[] SCALE_STEPS = {10, 20, 50, 100, 200, 500, 1000, 2000, 5000, 10000, 20000, 50000};

    // ---- 面板拖动手柄 ----
    private View panelBox;
    private int defaultPanelH;

    // ---- 主屏一键离线包 ----
    private double bW, bS, bE, bN, cLat, cLng;
    private MapLayers.Sub activeSub;
    private static volatile Thread packThread;
    /** 1.9.14：下一次 onBounds 回调用"刷新"模式（覆盖旧图，含内置瓦片） */
    private boolean forcePack = false;
    // ---- 1.9.22：当前视野离线覆盖提示（只读统计，后台线程算；过期结果按 covSeq 丢弃） ----
    private TextView tvOfflineCoverage;
    private java.util.concurrent.ExecutorService covExec;
    private int covSeq = 0;
    private final Runnable covTask = new Runnable() {
        @Override
        public void run() {
            computeOfflineCoverage();
        }
    };

    /** 1.9.3 在线更新入口与弹窗 */
    private TextView tvUpdate;
    private AlertDialog updateDlg;
    private boolean updateCheckedThisRun;

    private TextView tvRouteInfo;
    private Spinner spRouteMode;
    private Spinner spRouteLoop;
    private EditText etSpeed;
    private CheckBox cbSnapRoad;
    private String filtered = "";

    /** 路线途经点（坐标系见 routeGcj），元素 {lat, lng} */
    private final List<double[]> routePoints = new ArrayList<double[]>();
    /** routePoints 是否为 GCJ-02（高德图层选的）；false = WGS84（全球图层选的） */
    private boolean routeGcj = true;
    /** 1.9.24：当前路线是否来自 GPX/KML 导入（仅用于草稿 file 标记 / 起点终点精简显示；1.9.27 起长轨迹也一律沿道路规划） */
    private boolean routeFromFile = false;
    /** 1.9.27：长轨迹沿道路规划前的关键锚点上限（驾车每段 18 点分批、每批 16 个途经点；步行/骑行逐段请求，控制在 13 点内） */
    private static final int ROUTE_ANCHORS_DRIVE = 48;
    private static final int ROUTE_ANCHORS_WALK_BIKE = 13;
    private boolean pendingRouteStart = false;
    /** OSRM 规划进行中：期间服务尚未 running，轮询不能提前解绑 */
    private boolean routePlanning = false;
    /** 最近一条已规划路线（WGS84），供地图预览页绘制 */
    private double[] previewLats;
    private double[] previewLngs;
    private String previewLabel;

    private final int[] decimalsValues = {0, 13, 12, 11, 10, 9, 8, 7, 6, 5, 4};
    private final int[] radiusValues = {0, 50, 100, 300, 500};
    private final long[] intervalValues = {100, 150, 250, 350, 450, 1000};

    private MockService.LocalBinder binder;
    private boolean bound = false;
    private boolean pendingStart = false;

    private final List<String> points = new ArrayList<>();

    // ---- 收藏中心（1.9.2）：位置收藏 + 路线收藏同一个对话框 ----
    private static final int FAV_TAB_POINTS = 0;
    private static final int FAV_TAB_ROUTES = 1;
    private final List<String> routes = new ArrayList<>();
    private final List<String> visibleRoutes = new ArrayList<>();
    private ListView lvFav;
    private EditText etFavSearch;
    private Button btnFavTabPoints;
    private Button btnFavTabRoutes;
    private TextView tvFavHint;
    private int favTab = FAV_TAB_POINTS;
    private final List<String> favVisible = new ArrayList<>();
    private ArrayAdapter<String> favAdapter;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private boolean lastRunning = false;
    /** 程序化回填坐标时抑制输入框 watcher，避免地图回传与输入框互相触发 */
    private boolean coordSync = false;
    /** 1.9.12：程序自己挪图钉时（载入收藏 / 输入框改坐标）产生的 onPick 回传要忽略，
     *  否则会反写输入框、改坐标系、把状态条改成"已选点"，甚至误触发热更新 */
    private int selfPick = 0;

    // ============================================================ 1.9.19 新界面
    private static final int SEG_LOCATE = 0;
    private static final int SEG_ROUTE = 1;
    private static final int TAB_LOCATE = 0;
    private static final int TAB_LOG = 1;
    private static final int TAB_SETTINGS = 2;
    private static final int SHEET_NONE = 0;
    private static final int SHEET_MANUAL = 1;
    private static final int SHEET_SEARCH = 2;
    private static final int SHEET_ROUTE_MORE = 3;
    private static final int SHEET_FAV = 4;
    private static final int REQ_PERM_GRANT = 1006;

    private int segIndex = SEG_LOCATE;
    private int tabIndex = TAB_LOCATE;
    private int sheetOpen = SHEET_NONE;
    /** 1.9.23：Android 9 及以下走 ACTION_CREATE_DOCUMENT 时暂存待写入的 GPX 内容 */
    private String pendingExportGpx;
    /** 卡片是否收起（只留地名 + 主按钮） */
    private boolean locCollapsed, routeCollapsed;
    /** 轻提示 / 胶囊瞬时文案 */
    private String flashText;
    private long flashAt;
    private boolean flashWarn;
    /** 运行开始时间戳（胶囊/选点卡计时用） */
    private long runStartWall;
    private boolean runModeRoute;
    /** 1.9.25：主屏地图是否处于「路线模拟运行中」（运行中禁用点地图加点，避免双击放大误加点/清掉预览线） */
    private boolean mapRouteRunning;
    private MockState lastState;
    /** 注入日志（最新在前，最多 50 条） */
    private final List<String> injectLogs = new ArrayList<String>();
    private boolean logDirty = true;
    private long lastLogAt;
    /** 标签：当前警示条类型 1 未选模拟位置应用 / 2 未授定位权限 */
    private int warnType = 0;
    /** 逆地理编码状态 */
    private String geoKey = "";
    private String geoTitle = "";
    private String geoSub = "";
    private boolean geoLoading = false;
    private boolean geoFailed = false;
    private int geoSeq = 0;
    /** 最近搜索（name|lat,lng|addr，GCJ-02） */
    private final List<String> recentSearches = new ArrayList<String>();
    private int searchSeq = 0;
    private boolean searchSuppress = false;
    private double[] clipboardCoord;
    private final Runnable searchDebounce = new Runnable() {
        @Override
        public void run() {
            doSearch(etSearch == null ? "" : etSearch.getText().toString());
        }
    };

    private View topOverlay, fabCol, cardHost, cardLocate, cardRoute, statusCapsule, viewStatusDot;
    private View searchPill, btnFavFab, locateDetails, routeDetails, warnStrip, chipFav, btnFav;
    private ImageView ivFav;
    private View handleLocate, handleRoute, routeNodesBox, btnRouteMore, chipRouteFolds;
    private View tabLocate, tabLog, tabSettings;
    private View pageLog, pageSettings, sheetHost, scrim, sheetManual, sheetSearch, sheetRouteMore, sheetFav;
    private View btnFavClose, btnManualClose, btnRouteMoreClose, btnSearchCancel, btnManualPaste, btnManualOk;
    private View searchRecentBox, searchResultsBox, chipClipboard, searchPillPaste;
    private TextView tvToast, tvSearchStatus;
    private TextView tvCapsule, tvLocTitle, tvLocSub, chipCoord, chipAlt, chipAcc, tvWarn, btnWarnAction;
    private TextView btnPrimary, btnPrimaryRoute, segLocate, segRoute, btnPasteTxt, btnManual, btnPaste2;
    private TextView tvRouteTitle, tvRouteSub, chipRouteMode, chipRouteSnap, chipRouteLoop, chipRouteAdd;
    private TextView btnRouteViewLink, btnRouteFavLink, btnRouteUndo, btnRouteClear, btnLayerTxt;
    private TextView tvTabLocate, tvTabLog, tvTabSettings, tvFavBadge, tvFavTitle, tvManualCrs, tvSearchHint;
    private TextView tvLogState, tvLogMode, tvLogCoord, tvLogDetail, btnLogStop, btnClearLog, tvLogEmpty, tvAbout;
    private ImageView ivTabLocate, ivTabLog, ivTabSettings;
    private LinearLayout lvLogBox;
    private EditText etSearch;
    private View btnRealLoc, btnLayer;

    private final ServiceConnection conn = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName name, IBinder service) {
            binder = (MockService.LocalBinder) service;
            bound = true;
            binder.setListener(new MockService.Listener() {
                @Override
                public void onState(final MockState state) {
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            applyState(state);
                        }
                    });
                }
            });
            if (pendingStart) {
                pendingStart = false;
                if (pendingRouteStart) {
                    pendingRouteStart = false;
                    doStartRoute();
                } else {
                    doStart();
                }
            }
        }

        @Override
        public void onServiceDisconnected(ComponentName name) {
            binder = null;
            bound = false;
        }
    };

    /** 服务状态唯一真源：Activity 只消费服务发布的快照，不再轮询 Binder.isRunning() 自行推断 */
    private void applyState(MockState state) {
        if (state == null) {
            return;
        }
        boolean wasRunning = lastRunning;
        lastRunning = state.running;
        lastState = state;
        if (state.running) {
            if (!wasRunning || runStartWall == 0) {
                runStartWall = System.currentTimeMillis();
                runModeRoute = (state.mode == MockState.MODE_ROUTE);
            }
            if (state.updatedAt != lastLogAt) {
                lastLogAt = state.updatedAt;
                addInjectLog(state);
            }
            flashText = null;
        } else {
            runStartWall = 0;
            String msg = state.compactText();
            if (!TextUtils.isEmpty(msg) && !"未运行".equals(msg) && !"已停止".equals(msg) && !"已请求停止".equals(msg)) {
                boolean warn = msg.contains("缺少") || msg.contains("失败") || msg.contains("需") || msg.contains("请");
                flashStatus(msg, warn);
                if (warn) {
                    showHint(msg);
                }
            }
        }
        // 1.9.25：路线模拟运行中，地图点按/双击只做缩放，不再往途经点草稿里加点
        boolean routeRunNow = state.running && state.mode == MockState.MODE_ROUTE;
        if (routeRunNow != mapRouteRunning) {
            mapRouteRunning = routeRunNow;
            if (mapReady && webMap != null) {
                webMap.evaluateJavascript("setRouteRunning(" + (mapRouteRunning ? "true" : "false") + ")", null);
            }
        }
        refreshCapsule();
        refreshLocCard();
        refreshPrimary();
        refreshLogPage();
        if (!state.running && wasRunning) {
            // 1.9.21：悬窗/通知栏直接停掉时（不经过 stopMock）也要同步路线显示、清掉定位段半透明虚线
            onRunStoppedOnMap();
        } else if (state.running && !wasRunning && runModeRoute && segIndex != SEG_ROUTE) {
            showGhostRouteOnMap();
        }
        if (!state.running && !pendingStart && !routePlanning) {
            releaseBinder();
        }
    }

    /** 页面回到前台时主动取一次快照（后台期间可能被通知栏停掉，listener 已解绑） */
    private void syncStateFromBinder() {
        if (binder != null) {
            applyState(binder.getState());
        }
    }

    private final Runnable heartBeat = new Runnable() {
        @Override
        public void run() {
            // 运行中刷新地图上的当前位置蓝点（路线模拟时坐标在推进）+ 选点卡计时
            updateRunningDot();
            if (lastRunning) {
                refreshLocCard();
            }
            ui.postDelayed(this, 1000);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        // v1.9.0 授权门禁：未激活一律回到首屏激活页，防止从最近任务/外部入口绕过
        if (!License.isActivated(this)) {
            Intent lic = new Intent(this, LicenseActivity.class);
            lic.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(lic);
            finish();
            return;
        }
        setContentView(R.layout.activity_main);

        bindViews();
        setupSpinners();
        restoreInput();
        loadRouteDraftPoints(); // 1.9.20：上回点的途经点草稿接着用（被系统回收后重进不丢）
        setupMainMap();
        setupFavorites();
        setupOfflinePack();
        setupUpdate();
        spCoord.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                updateCoordHint();
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {
            }
        });

        ((Button) findViewById(R.id.btnOverlay)).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openOverlaySetting();
            }
        });
        ((Button) findViewById(R.id.btnDev)).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openDeveloperSettings();
            }
        });
        // 1.9.20：老版蓝顶选点页（MapActivity）已移除，选点/选途经点都直接在主屏全屏地图上完成

        // ---- 路线模拟 ----
        tvRouteInfo = (TextView) findViewById(R.id.tvRouteInfo);
        spRouteMode = (Spinner) findViewById(R.id.spRouteMode);
        spRouteLoop = (Spinner) findViewById(R.id.spRouteLoop);
        etSpeed = (EditText) findViewById(R.id.etSpeed);
        cbSnapRoad = (CheckBox) findViewById(R.id.cbSnapRoad);
        bind(spRouteMode, ROUTE_MODE_NAMES);
        bind(spRouteLoop, new String[]{"循环（来回走）", "往返（折返 N 次）", "单次（到终点停）"});
        // 1.9.21：记住上次选的出行方式 / 循环方式 / 连点方式 / 速度（以前每次重开都回到 汽车·40·直线·循环）
        int savedRouteMode = Prefs.getInt(this, "route_mode_v1921", 0);
        if (savedRouteMode >= 0 && savedRouteMode < ROUTE_MODE_NAMES.length) {
            spRouteMode.setSelection(savedRouteMode);
        }
        int savedRouteLoop = Prefs.getInt(this, "route_loop_v1921", 0);
        if (savedRouteLoop >= 0 && savedRouteLoop <= 2) {
            spRouteLoop.setSelection(savedRouteLoop);
        }
        String savedSpeed = Prefs.getString(this, "route_speed_v1921", null);
        if (savedSpeed != null && savedSpeed.trim().length() > 0) {
            etSpeed.setText(savedSpeed.trim());
        } else {
            etSpeed.setText(ROUTE_SPEED_DEFAULTS[Math.max(0, Math.min(ROUTE_SPEED_DEFAULTS.length - 1, savedRouteMode))]);
        }
        // 1.9.27：所有路线（手动 / 收藏 / 导入 GPX·KML 长轨迹）一律沿真实路网行驶；开关固定勾选，不再记忆关闭状态
        cbSnapRoad.setChecked(true);
        cbSnapRoad.setEnabled(false);
        // 1.9.9：折返次数仅在「往返」模式显示
        spRouteLoop.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                updateLoopUi(position);
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {
            }
        });
        updateLoopUi(spRouteLoop.getSelectedItemPosition());
        // 1.9.15：勾选「沿道路」时提示去/回程分别规划（不逆行）
        cbSnapRoad.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(android.widget.CompoundButton buttonView, boolean isChecked) {
                // 1.9.25：切换「沿道路 / 直线连点」立即落盘（以前只在 onPause 才存，强杀/崩溃会回到旧状态）
                // 1.9.27：固定沿道路规划，三个旧 key 一律写 1（保留 key 兼容旧版本回滚）
                Prefs.saveInt(MainActivity.this, "route_snap_v1927", 1);
                Prefs.saveInt(MainActivity.this, "route_snap_v1926", 1);
                Prefs.saveInt(MainActivity.this, "route_snap_v1925", 1);
                Prefs.saveInt(MainActivity.this, "route_snap_v1921", 1);
                updateLoopUi(spRouteLoop.getSelectedItemPosition());
            }
        });

        // 1.9.9：折返次数步进器 + 输入联动
        Button btnMinus = (Button) findViewById(R.id.btnFoldMinus);
        Button btnPlus = (Button) findViewById(R.id.btnFoldPlus);
        if (btnMinus != null) {
            btnMinus.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    stepFoldCount(-1);
                }
            });
        }
        if (btnPlus != null) {
            btnPlus.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    stepFoldCount(1);
                }
            });
        }
        EditText etFold = (EditText) findViewById(R.id.etLoopCount);
        if (etFold != null) {
            etFold.addTextChangedListener(new android.text.TextWatcher() {
                @Override
                public void beforeTextChanged(CharSequence s, int st, int c, int a) {
                }

                @Override
                public void onTextChanged(CharSequence s, int st, int b, int c) {
                }

                @Override
                public void afterTextChanged(android.text.Editable s) {
                    TextView hint = (TextView) findViewById(R.id.tvLoopHint);
                    if (hint != null && spRouteLoop.getSelectedItemPosition() == MockService.LOOP_PINGPONG) {
                        int n = readFoldCount();
                        hint.setText("往返：起点 ⇄ 终点来回走 " + n + " 趟（共 " + (n * 2)
                                + " 个单程），走完停在起点");
                    }
                }
            });
        }
        spRouteMode.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            private boolean first = true;

            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                if (first) {
                    first = false;
                    return;
                }
                etSpeed.setText(ROUTE_SPEED_DEFAULTS[position]);
                updateRouteEta();
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {
            }
        });
        // 1.9.19：速度输入变化时同步路线卡片上的 chips
        etSpeed.addTextChangedListener(new android.text.TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int st, int c, int a) {
            }

            @Override
            public void onTextChanged(CharSequence s, int st, int b, int c) {
            }

            @Override
            public void afterTextChanged(android.text.Editable s) {
                refreshRouteChips();
            }
        });
        updateRouteInfo();

        // ---- 场景模板 / GPX 导入导出 / 首次引导 ----
        bind((Spinner) findViewById(R.id.spScene), SCENES);
        ((Spinner) findViewById(R.id.spScene)).setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            private boolean first = true; // 1.9.21：跳过 Spinner 初次布局的自动回调，免得覆盖已记住的速度/循环设置

            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                if (first) {
                    first = false;
                    return;
                }
                applyScene(position);
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {
            }
        });
        ((Button) findViewById(R.id.btnGpxExport)).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                exportGpx();
            }
        });
        ((Button) findViewById(R.id.btnGpxImport)).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                importRouteFile();
            }
        });
        EditText etServer = (EditText) findViewById(R.id.etRouteServer);
        String savedServer = Prefs.loadRouteServer(this);
        etServer.setText(savedServer == null ? "" : savedServer);
        ((Button) findViewById(R.id.btnRouteServerApply)).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                applyRouteServerSetting();
            }
        });
        ((Button) findViewById(R.id.btnClearRouteCache)).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                RouteCache.clear(routeCacheDir());
                updateRouteCacheInfo();
                setStatus("路线缓存已清空");
            }
        });
        updateRouteCacheInfo();

        // ---- 1.9.19 新交互：顶部三件套 / 选点卡 / 路线卡 / 3 tab / 底部弹层 ----
        recentSearches.clear();
        recentSearches.addAll(Prefs.loadRecentSearch(this));
        setupNewUi();

        showFirstRunGuideIfNeeded();

        if (getIntent() != null && MockService.ACTION_STOP.equals(getIntent().getAction())) {
            stopMock();
        }
    }

    // ------------------------------------------------------------ 1.9.3 在线更新

    private void setupUpdate() {
        tvUpdate = (TextView) findViewById(R.id.tvUpdate);
        if (tvUpdate != null) {
            tvUpdate.setText("v" + UpdateManager.versionName(this) + " · 检查更新");
            tvUpdate.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    checkUpdate(true);
                }
            });
            tvUpdate.setOnLongClickListener(new View.OnLongClickListener() {
                @Override
                public boolean onLongClick(View v) {
                    editUpdateSource();
                    return true;
                }
            });
        }
    }

    /** manual=false 表示启动后的静默检查，失败不打扰用户 */
    private void checkUpdate(final boolean manual) {
        if (TextUtils.isEmpty(UpdateManager.source(this))) {
            if (manual) {
                editUpdateSource();
            }
            return;
        }
        if (manual) {
            Toast.makeText(this, "正在检查更新…", Toast.LENGTH_SHORT).show();
        }
        UpdateManager.check(this, new UpdateManager.Listener() {
            @Override
            public void onDone(UpdateManager.Info info, String error) {
                if (isFinishing() || isDestroyed()) {
                    return;
                }
                if (error != null) {
                    if (manual) {
                        toastLong("检查失败：" + error);
                    }
                    return;
                }
                if (info == null) {
                    if (manual) {
                        Toast.makeText(MainActivity.this,
                                "已是最新版本 v" + UpdateManager.versionName(MainActivity.this),
                                Toast.LENGTH_SHORT).show();
                    }
                    return;
                }
                if (!manual && TextUtils.equals(UpdateManager.skipVersion(MainActivity.this), info.versionName)) {
                    return;
                }
                showUpdateDialog(info);
            }

            @Override
            public void onProgress(int percent, long done, long total) {
            }

            @Override
            public void onApkReady(File apk) {
            }
        });
    }

    private void showUpdateDialog(final UpdateManager.Info info) {
        String notes = info.notes == null ? "" : info.notes.trim();
        if (notes.length() > 600) {
            notes = notes.substring(0, 600) + "…";
        }
        StringBuilder sb = new StringBuilder();
        sb.append("当前版本：v").append(UpdateManager.versionName(this));
        sb.append("\n最新版本：v").append(info.versionName);
        if (!TextUtils.isEmpty(info.source)) {
            sb.append("（").append(info.source).append("）");
        }
        if (info.size > 0) {
            sb.append("\n安装包大小：").append(UpdateManager.formatSize(info.size));
        }
        if (!TextUtils.isEmpty(notes)) {
            sb.append("\n\n更新内容：\n").append(notes);
        }
        dismissUpdateDialog();
        updateDlg = new AlertDialog.Builder(this)
                .setTitle("发现新版本")
                .setMessage(sb.toString())
                .setNegativeButton("以后再说", null)
                .setPositiveButton("立即更新", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        if (TextUtils.equals(UpdateManager.skipVersion(MainActivity.this), info.versionName)) {
                            UpdateManager.skipVersion(MainActivity.this, "");
                        }
                        startDownload(info);
                    }
                })
                .setNeutralButton("跳过此版本", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        UpdateManager.skipVersion(MainActivity.this, info.versionName);
                        toastShort("已跳过 v" + info.versionName + "，下个版本再提示");
                    }
                })
                .show();
    }

    private void dismissUpdateDialog() {
        if (updateDlg != null && updateDlg.isShowing()) {
            try {
                updateDlg.dismiss();
            } catch (Throwable ignore) {
            }
        }
        updateDlg = null;
    }

    private void startDownload(final UpdateManager.Info info) {
        final AlertDialog dlg = new AlertDialog.Builder(this)
                .setTitle("正在下载更新")
                .setMessage("0%")
                .setCancelable(false)
                .setNegativeButton("取消下载", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        d.dismiss();
                    }
                })
                .create();
        dlg.show();

        UpdateManager.download(this, info, new UpdateManager.Listener() {
            @Override
            public void onDone(UpdateManager.Info i, String error) {
                try {
                    dlg.dismiss();
                } catch (Throwable ignore) {
                }
                if (error != null) {
                    toastLong("下载或校验失败：" + error);
                }
            }

            @Override
            public void onProgress(int percent, long done, long total) {
                if (!dlg.isShowing()) {
                    return;
                }
                StringBuilder sb = new StringBuilder();
                if (percent >= 0) {
                    sb.append(percent).append("%");
                } else {
                    sb.append(UpdateManager.formatSize(done));
                }
                if (total > 0) {
                    sb.append("  ").append(UpdateManager.formatSize(done))
                            .append(" / ").append(UpdateManager.formatSize(total));
                }
                dlg.setMessage(sb.toString());
            }

            @Override
            public void onApkReady(File apk) {
                try {
                    dlg.dismiss();
                } catch (Throwable ignore) {
                }
                if (isFinishing() || isDestroyed()) {
                    return;
                }
                if (!UpdateManager.canInstall(MainActivity.this)) {
                    new AlertDialog.Builder(MainActivity.this)
                            .setTitle("需要一次安装授权")
                            .setMessage("系统要求先允许「定位模拟器」安装应用，才可以把新版本装上去。\n"
                                    + "点「去授权」打开设置，找到本应用打开开关，回来再点检查更新即可。")
                            .setNegativeButton("取消", null)
                            .setPositiveButton("去授权", new DialogInterface.OnClickListener() {
                                @Override
                                public void onClick(DialogInterface d, int which) {
                                    UpdateManager.openInstallPermission(MainActivity.this);
                                }
                            })
                            .show();
                    return;
                }
                UpdateManager.install(MainActivity.this, apk);
            }
        });
    }

    /** 长按版本行：设置更新源（owner/repo 走 GitHub Releases，URL 走自建清单） */
    private void editUpdateSource() {
        final EditText et = new EditText(this);
        et.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        et.setSingleLine(true);
        et.setHint("owner/repo 或 https://…/update.json");
        et.setText(UpdateManager.source(this));
        new AlertDialog.Builder(this)
                .setTitle("更新源")
                .setMessage("填 GitHub 仓库（owner/repo）走 Releases 最新版，\n或填一个 update.json 的完整地址。")
                .setView(et)
                .setNegativeButton("取消", null)
                .setNeutralButton("清空", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        UpdateManager.setSource(MainActivity.this, "");
                        toastShort("已清空更新源，在线更新关闭");
                    }
                })
                .setPositiveButton("保存", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        String s = et.getText().toString().trim();
                        UpdateManager.setSource(MainActivity.this, s);
                        if (TextUtils.isEmpty(s)) {
                            toastShort("已清空更新源，在线更新关闭");
                        } else {
                            toastShort("更新源已保存，点「检查更新」试试");
                        }
                    }
                })
                .show();
    }

    private void toastShort(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }

    private void toastLong(String s) {
        Toast.makeText(this, s, Toast.LENGTH_LONG).show();
    }

    @Override
    protected void onResume() {
        super.onResume();
        // 后台期间授权可能过期或被授权端停用，回到前台再验一次
        if (!License.isActivated(this)) {
            Intent lic = new Intent(this, LicenseActivity.class);
            lic.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(lic);
            finish();
            return;
        }
        updateOverlayButtonVisible();
        syncStateFromBinder();
        ui.post(heartBeat);
        // 从地图页收藏了位置 / 路线后回到主界面：刷新收藏计数与已打开的收藏弹窗
        points.clear();
        points.addAll(Prefs.loadPoints(this));
        routes.clear();
        routes.addAll(Prefs.loadRoutes(this));
        updateFavEntry();
        refreshFavHeart();
        refreshWarn();
        refreshLocCard();
        if (sheetOpen == SHEET_FAV) {
            refreshFavList();
        }
        // 1.9.3：每次进前台最多静默检查一次（6 小时内不重复），且只在配置了更新源时进行
        if (!updateCheckedThisRun) {
            updateCheckedThisRun = true;
            if (UpdateManager.dueForCheck(this) && !TextUtils.isEmpty(UpdateManager.source(this))) {
                checkUpdate(false);
            }
        }
        // 1.9.22：回到前台刷新一次「当前视野离线覆盖」（期间可能在后台下过离线包）
        // 1.9.23：先让地图按当前容器尺寸重报一次真实 bounds，再算覆盖，避免拿旧视野报「已预载」
        if (mapReady && webMap != null) {
            webMap.loadUrl("javascript:reportViewBounds()");
        }
        scheduleOfflineCoverageCheck(900);
    }

    @Override
    protected void onPause() {
        super.onPause();
        saveRouteUiPrefs();
        ui.removeCallbacks(heartBeat);
    }

    /** 1.9.21：记下路线卡上的出行方式 / 速度 / 循环方式 / 沿道路开关 */
    private void saveRouteUiPrefs() {
        try {
            if (spRouteMode == null || spRouteLoop == null || etSpeed == null || cbSnapRoad == null) {
                return;
            }
            Prefs.saveInt(this, "route_mode_v1921", spRouteMode.getSelectedItemPosition());
            Prefs.saveInt(this, "route_loop_v1921", spRouteLoop.getSelectedItemPosition());
            Prefs.saveInt(this, "route_snap_v1921", 1);
            Prefs.saveInt(this, "route_snap_v1925", 1);
            Prefs.saveInt(this, "route_snap_v1926", 1);
            Prefs.saveInt(this, "route_snap_v1927", 1);
            String v = etSpeed.getText() == null ? "" : etSpeed.getText().toString().trim();
            if (v.length() > 0) {
                Prefs.saveString(this, "route_speed_v1921", v);
            }
        } catch (Throwable ignore) {
            // 忽略
        }
    }

    @Override
    protected void onDestroy() {
        covSeq++;
        ui.removeCallbacks(covTask);
        if (covExec != null) {
            covExec.shutdownNow();
            covExec = null;
        }
        releaseBinder();
        if (webMap != null) {
            webMap.loadUrl("about:blank");
            webMap.destroy();
            webMap = null;
        }
        super.onDestroy();
    }

    /** 解绑并清空 Binder 引用，避免服务被停掉后继续持有失效实例 */
    private void releaseBinder() {
        try {
            if (binder != null) {
                binder.setListener(null);
            }
            if (bound) {
                unbindService(conn);
            }
        } catch (Throwable ignore) {
            // 忽略
        }
        bound = false;
        binder = null;
    }

    // ------------------------------------------------------------- 初始化

    private void setupSpinners() {
        String[] coords = {"GCJ-02（高德）", "WGS84（GPS）", "BD-09（百度）"};
        String[] decimals = {"完整", "13 位", "12 位", "11 位", "10 位", "9 位", "8 位", "7 位", "6 位", "5 位", "4 位"};
        String[] radius = {"不开启", "50 米", "100 米", "300 米", "500 米"};
        String[] interval = {"100 ms", "150 ms", "250 ms", "350 ms", "450 ms", "1 s"};

        bind(spCoord, coords);
        bind(spDecimals, decimals);
        bind(spRadius, radius);
        bind(spInterval, interval);
    }

    private void bind(Spinner spinner, String[] data) {
        ArrayAdapter<String> adapter = new ArrayAdapter<>(
                this, android.R.layout.simple_spinner_item, data);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spinner.setAdapter(adapter);
    }

    private void restoreInput() {
        String[] last = Prefs.loadLastInput(this);
        if (last != null) {
            etLat.setText(last[0]);
            etLng.setText(last[1]);
            etAlt.setText(last[2]);
            try {
                int c = Integer.parseInt(last[3]);
                if (c >= 0 && c < 3) {
                    spCoord.setSelection(c);
                }
            } catch (Throwable ignore) {
                // 忽略
            }
            return;
        }
        etLat.setText("39.9087");
        etLng.setText("116.3975");
        etAlt.setText("30");
        etAcc.setText("1");
        spCoord.setSelection(0);
    }

    // ------------------------------------------------------------- 收藏中心（1.9.2 → 2.0 面板化）

    /** 载入收藏数据并把收藏中心布局绑定到底部「收藏夹」面板 */
    private void setupFavorites() {
        points.clear();
        points.addAll(Prefs.loadPoints(this));
        routes.clear();
        routes.addAll(Prefs.loadRoutes(this));
        bindFavViews();
        updateFavEntry();
    }

    private void bindFavViews() {
        View body = findViewById(R.id.panelFav);
        lvFav = (ListView) body.findViewById(R.id.lvFav);
        etFavSearch = (EditText) body.findViewById(R.id.etFavSearch);
        btnFavTabPoints = (Button) body.findViewById(R.id.btnFavTabPoints);
        btnFavTabRoutes = (Button) body.findViewById(R.id.btnFavTabRoutes);
        // 1.9.8：恢复「路线收藏」页签，「收藏这条路线」的路线收藏回到收藏夹
        btnFavTabRoutes.setVisibility(View.VISIBLE);
        tvFavHint = (TextView) body.findViewById(R.id.tvFavHint);

        favAdapter = new ArrayAdapter<String>(this, android.R.layout.simple_list_item_1, favVisible) {
            @Override
            public View getView(int position, View convertView, android.view.ViewGroup parent) {
                LinearLayout row = new LinearLayout(MainActivity.this);
                row.setOrientation(LinearLayout.VERTICAL);
                row.setPadding(6, 14, 6, 14);
                TextView title = new TextView(MainActivity.this);
                title.setTextColor(0xFF1F2937);
                title.setTextSize(15);
                TextView sub = new TextView(MainActivity.this);
                sub.setTextColor(0xFF9CA3AF);
                sub.setTextSize(11);
                sub.setPadding(0, 2, 0, 0);
                String rec = getItem(position);
                title.setText(favName(rec) == null ? "" : favName(rec));
                sub.setText(favSub(rec) == null ? "" : favSub(rec));
                row.addView(title);
                row.addView(sub);
                return row;
            }
        };
        lvFav.setAdapter(favAdapter);

        btnFavTabPoints.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                favTab = FAV_TAB_POINTS;
                refreshFavList();
            }
        });
        btnFavTabRoutes.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                favTab = FAV_TAB_ROUTES;
                refreshFavList();
            }
        });
        etFavSearch.addTextChangedListener(new android.text.TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                filtered = s == null ? "" : s.toString().trim();
                refreshFavList();
            }

            @Override
            public void afterTextChanged(android.text.Editable s) {
            }
        });
        lvFav.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
                if (position < 0 || position >= favVisible.size()) {
                    return;
                }
                String rec = favVisible.get(position);
                if (favTab == FAV_TAB_POINTS) {
                    loadPointRecord(rec);
                } else {
                    loadRouteRecord(rec);
                }
            }
        });
        lvFav.setOnItemLongClickListener(new AdapterView.OnItemLongClickListener() {
            @Override
            public boolean onItemLongClick(AdapterView<?> parent, View view, int position, long id) {
                if (position < 0 || position >= favVisible.size()) {
                    return true;
                }
                showFavActions(favVisible.get(position));
                return true;
            }
        });

        favTab = FAV_TAB_POINTS;
        filtered = "";
        refreshFavList();
    }

    /** 收藏夹入口：打开收藏夹底部弹层 */
    private void openFavorites() {
        openSheet(SHEET_FAV);
    }

    /** 收藏列表刷新：按当前页签与搜索词过滤，同时更新页签高亮与提示文案 */
    private void refreshFavList() {
        if (favAdapter == null) {
            return;
        }
        List<String> src = favTab == FAV_TAB_POINTS ? points : routes;
        favVisible.clear();
        String f = filtered == null ? "" : filtered.toLowerCase(java.util.Locale.US);
        for (String rec : src) {
            if (f.isEmpty() || rec.toLowerCase(java.util.Locale.US).contains(f)) {
                favVisible.add(rec);
            }
        }
        favAdapter.notifyDataSetChanged();
        if (btnFavTabPoints != null && btnFavTabRoutes != null) {
            boolean onPoints = favTab == FAV_TAB_POINTS;
            btnFavTabPoints.setBackgroundResource(onPoints ? R.drawable.bg_btn_primary : R.drawable.bg_btn_secondary);
            btnFavTabPoints.setTextColor(onPoints ? 0xFFFFFFFF : 0xFF1565C0);
            btnFavTabRoutes.setBackgroundResource(onPoints ? R.drawable.bg_btn_secondary : R.drawable.bg_btn_primary);
            btnFavTabRoutes.setTextColor(onPoints ? 0xFF1565C0 : 0xFFFFFFFF);
            btnFavTabPoints.setText("位置收藏 " + points.size());
            btnFavTabRoutes.setText("路线收藏 " + routes.size());
        }
        if (tvFavHint != null) {
            if (favVisible.isEmpty()) {
                tvFavHint.setText(favTab == FAV_TAB_POINTS
                        ? "还没有位置收藏：在地图页点「收藏」或主界面点「存点」"
                        : "还没有路线收藏：选好路线后点「收藏这条路线」");
            } else {
                tvFavHint.setText("点击载入 · 长按改备注 / 删除");
            }
        }
    }

    private String favName(String rec) {
        if (rec == null) {
            return "";
        }
        int cut = rec.indexOf('|');
        return cut > 0 ? rec.substring(0, cut) : rec;
    }

    /** 列表第二行：位置显示坐标，路线显示模式/点数/速度 */
    private String favSub(String rec) {
        if (rec == null) {
            return "";
        }
        String[] p = rec.split("\\|", -1);
        if (favTab == FAV_TAB_POINTS) {
            if (p.length >= 5) {
                String[] crs = {"GCJ-02", "WGS84", "BD-09"};
                int ci = (int) parseDouble(p[4], 0);
                return p[2] + ", " + p[1] + "  ·  " + crs[Math.max(0, Math.min(2, ci))];
            }
            return "";
        }
        if (p.length < 7) {
            return "";
        }
        int mode = (int) parseDouble(p[1], 0);
        int count = p[6].isEmpty() ? 0 : p[6].split(";").length;
        int loop = (int) parseDouble(p[3], 0);
        String tail = "";
        if (loop == MockService.LOOP_PINGPONG) {
            String fold = p.length >= 8 ? p[7] : "3";
            tail = "  ·  折返 " + fold + " 次";
        } else if (loop == MockService.LOOP_ONCE) {
            tail = "  ·  单次";
        }
        return ROUTE_MODE_NAMES[Math.max(0, Math.min(2, mode))] + "  ·  " + count + " 个点  ·  "
                + p[2] + " km/h  ·  " + ((int) parseDouble(p[4], 0) == 1 ? "沿道路" : "直线") + tail;
    }

    /** 位置记录 → 主界面输入框 */
    private void loadPointRecord(String rec) {
        String[] p = rec.split("\\|");
        if (p.length < 5) {
            return;
        }
        // 1.9.12：整段回填都要屏蔽 watcher。原来只 setText 不屏蔽，
        // 两次 setText 之间（经度已换、纬度还是旧的）会推一个错误图钉，
        // 还会让地图回调把坐标按错误坐标系反写回去。
        coordSync = true;
        etLng.setText(p[1]);
        etLat.setText(p[2]);
        etAlt.setText(p[3]);
        try {
            int c = Integer.parseInt(p[4]);
            if (c >= 0 && c < 3) {
                spCoord.setSelection(c);
            }
        } catch (Throwable ignore) {
            // 忽略
        }
        coordSync = false;
        updateCoordHint();
        setStatus("已载入位置：" + p[0]);
        resetGeoState();
        refreshLocCard();
        reverseGeocode(false);
        closeSheet();
        setSegment(SEG_LOCATE);
        // 1.9.11：载入后把图钉挪到收藏点并把视野带过去，避免地图上留着旧位置的点
        if (mapReady && webMap != null) {
            pushMarkerFromInputs(true);
        }
        // 1.9.12：模拟运行中载入收藏，直接把注入点热更新过去（不再依赖 onPick 猜测）
        if (lastRunning && binder != null) {
            doStart();
        }
    }

    /** 路线记录 → 主界面路线参数（name|mode|speed|loop|snap|crs|pts[|fold]） */
    private void loadRouteRecord(String rec) {
        String[] p = rec.split("\\|", -1);
        if (p.length < 7) {
            return;
        }
        routePoints.clear();
        routeFromFile = false;
        String[] pts = p[6].split(";");
        for (String s : pts) {
            String[] ll = s.split(",");
            if (ll.length >= 2) {
                routePoints.add(new double[]{parseDouble(ll[0], 0), parseDouble(ll[1], 0)});
            }
        }
        routeGcj = !"wgs".equals(p[5]);
        spRouteMode.setSelection(Math.max(0, Math.min(2, (int) parseDouble(p[1], 0))));
        etSpeed.setText(p[2]);
        spRouteLoop.setSelection(Math.max(0, Math.min(2, (int) parseDouble(p[3], 0))));
        // 1.9.9：旧记录没有第 8 段，缺省按 3 次
        if (p.length >= 8) {
            EditText fc = (EditText) findViewById(R.id.etLoopCount);
            if (fc != null) {
                fc.setText(String.valueOf(Math.max(1, (int) parseDouble(p[7], 3))));
            }
        }
        updateLoopUi(spRouteLoop.getSelectedItemPosition());
        cbSnapRoad.setChecked(true); // 1.9.27：固定沿道路规划，旧收藏里的直线偏好不再生效
        saveRouteDraft(); // 1.9.20：载入的收藏路线也当成当前草稿
        updateRouteInfo();
        setStatus("已载入路线：" + p[0] + "（" + routePoints.size() + " 个点）");
        // 1.9.12：载入路线收藏后，把这条折线画到主屏地图并缩放到整条路线，
        // 否则地图还停在上一处，用户看不到刚点开的路线
        double[][] w = routePointsWgs84();
        if (w[0].length >= 2) {
            setPreview(w[0], w[1], p[0]);
        } else {
            invalidatePreview();
            syncMainMapRouteView();
        }
        closeSheet();
        setSegment(SEG_ROUTE);
        refreshRouteChips();
    }

    /** 长按收藏项：改备注 / 删除 */
    private void showFavActions(final String record) {
        final String name = favName(record);
        new android.app.AlertDialog.Builder(this)
                .setTitle(name)
                .setItems(new String[]{"修改备注", "删除此收藏"}, new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface dialog, int which) {
                        if (which == 0) {
                            renameFav(record);
                        } else {
                            new android.app.AlertDialog.Builder(MainActivity.this)
                                    .setTitle("确认删除")
                                    .setMessage("确定删除「" + name + "」？此操作不可撤销。")
                                    .setPositiveButton("删除", new android.content.DialogInterface.OnClickListener() {
                                        @Override
                                        public void onClick(android.content.DialogInterface d, int w) {
                                            List<String> src = favTab == FAV_TAB_POINTS ? points : routes;
                                            if (src.remove(record)) {
                                                persistFavs();
                                                refreshFavList();
                                                setStatus("已删除 " + name);
                                            }
                                        }
                                    })
                                    .setNegativeButton("取消", null)
                                    .show();
                        }
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    /** 修改备注：只替换第一段名称，坐标/路线数据原样保留 */
    private void renameFav(final String record) {
        final String oldName = favName(record);
        final LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setPadding(60, 30, 60, 0);
        final EditText input = new EditText(this);
        input.setHint("备注，如：公司楼下 / 家 / 上班路线");
        input.setText(oldName);
        input.setSingleLine(true);
        input.setSelection(input.getText().length());
        wrap.addView(input);
        new android.app.AlertDialog.Builder(this)
                .setTitle("修改备注")
                .setView(wrap)
                .setPositiveButton("保存", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int which) {
                        String name = input.getText().toString().replace('|', ' ').trim();
                        if (name.length() == 0) {
                            name = oldName;
                        }
                        List<String> src = favTab == FAV_TAB_POINTS ? points : routes;
                        int idx = src.indexOf(record);
                        if (idx >= 0) {
                            int cut = record.indexOf('|');
                            String tail = cut >= 0 ? record.substring(cut) : "";
                            src.set(idx, name + tail);
                            persistFavs();
                            refreshFavList();
                            setStatus("已改备注：" + name);
                        }
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void persistFavs() {
        if (favTab == FAV_TAB_POINTS) {
            Prefs.savePoints(this, points);
        } else {
            Prefs.saveRoutes(this, routes);
        }
        updateFavEntry();
        refreshFavHeart();
    }

    /** 收藏当前路线：name|mode|speed|loop|snap|crs|pts */
    private void saveRouteFavorite() {
        if (routePoints.size() < 2) {
            setStatus("直接点地图上的位置添加途经点，至少 2 个才能收藏");
            return;
        }
        final double[] a = routePoints.get(0);
        final double[] b = routePoints.get(routePoints.size() - 1);
        final String def = "路线 " + (routes.size() + 1) + " · "
                + String.format(java.util.Locale.US, "%.3f,%.3f→%.3f,%.3f", a[0], a[1], b[0], b[1]);
        final LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setPadding(60, 30, 60, 0);
        final EditText input = new EditText(this);
        input.setHint("路线备注，如：上班路线");
        input.setText(def);
        input.setSingleLine(true);
        input.setSelection(input.getText().length());
        wrap.addView(input);
        new android.app.AlertDialog.Builder(this)
                .setTitle("收藏这条路线")
                .setView(wrap)
                .setPositiveButton("保存", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int which) {
                        String name = input.getText().toString().replace('|', ' ').trim();
                        if (name.length() == 0) {
                            name = def;
                        }
                        StringBuilder pts = new StringBuilder();
                        for (int i = 0; i < routePoints.size(); i++) {
                            if (i > 0) {
                                pts.append(';');
                            }
                            pts.append(String.format(java.util.Locale.US, "%.7f,%.7f",
                                    routePoints.get(i)[0], routePoints.get(i)[1]));
                        }
                        String speed = etSpeed.getText().toString();
                        if (speed.length() == 0) {
                            speed = "40";
                        }
                        String rec = name + "|" + spRouteMode.getSelectedItemPosition() + "|" + speed
                                + "|" + spRouteLoop.getSelectedItemPosition() + "|" + (cbSnapRoad.isChecked() ? 1 : 0)
                                + "|" + (routeGcj ? "gcj" : "wgs") + "|" + pts
                                + "|" + readFoldCount();
                        routes.add(rec);
                        Prefs.saveRoutes(MainActivity.this, routes);
                        updateFavEntry();
                        setStatus("已收藏路线：" + name);
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void refreshVisiblePoints() {
        if (sheetOpen == SHEET_FAV) {
            refreshFavList();
        }
    }

    private int indexOfRecord(String record) {
        return points.indexOf(record);
    }

    private void updateOverlayButtonVisible() {
        Button overlay = (Button) findViewById(R.id.btnOverlay);
        boolean can = Build.VERSION.SDK_INT < 23 || Settings.canDrawOverlays(this);
        overlay.setText(can ? "悬浮窗已授权" : "悬浮窗权限");
    }

    // ------------------------------------------------------------- 启停

    private void requestThenStart() {
        if (!readInputs()) {
            return;
        }
        if (Build.VERSION.SDK_INT >= 23
                && checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            pendingStart = true;
            requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION}, REQ_PERM);
            return;
        }
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_PERM + 1);
        }
        startServiceAndBind();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_PERM) {
            boolean granted = grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED;
            if (pendingStart && granted) {
                pendingStart = false;
                startServiceAndBind();
            } else {
                pendingStart = false;
                pendingRouteStart = false;
                setStatus("需要定位权限才能注册测试 Provider");
            }
        } else if (requestCode == REQ_LOC_MAIN) {
            if (grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                locateRealMain();
            } else {
                setStatus("需要定位权限才能获取实际位置");
            }
        }
        if (requestCode == REQ_PERM || requestCode == REQ_LOC_MAIN || requestCode == REQ_PERM_GRANT) {
            refreshWarn();
            refreshPrimary();
        }
    }

    private void startServiceAndBind() {
        if (binder == null || !binder.isRunning()) {
            // 开始模拟前记下真实位置：运行中系统只给假坐标，地图页「实际位置」靠它回放
            RealLocation.rememberLastKnown(this);
        }
        Intent intent = new Intent(this, MockService.class);
        if (Build.VERSION.SDK_INT >= 26) {
            startForegroundService(intent);
        } else {
            startService(intent);
        }
        if (!bound) {
            // 首次进入还没连上服务，连上后由 onServiceConnected 触发启动
            pendingStart = true;
            bindService(intent, conn, Context.BIND_AUTO_CREATE);
        } else if (pendingRouteStart) {
            pendingRouteStart = false;
            doStartRoute();
        } else {
            doStart();
        }
    }

    // ------------------------------------------------------------- 路线模拟

    private void requestThenStartRoute() {
        if (routePlanning) {
            setStatus("正在沿道路规划，请稍候…");
            return;
        }
        if (routePoints.size() < 2) {
            String msg = routePoints.size() == 1 ? "还差 1 个途经点，再点一下地图" : "直接点地图上的位置添加途经点，至少 2 个才能开始";
            setStatus(msg);
            showHint(msg);
            return;
        }
        if (Build.VERSION.SDK_INT >= 23
                && checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            pendingStart = true;
            pendingRouteStart = true;
            requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION}, REQ_PERM);
            return;
        }
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_PERM + 1);
        }
        pendingRouteStart = true;
        startServiceAndBind();
    }

    private void doStartRoute() {
        if (binder == null) {
            setStatus("服务未连接，请重试");
            return;
        }
        int mode = spRouteMode.getSelectedItemPosition();
        String modeName = ROUTE_MODE_NAMES[Math.max(0, Math.min(ROUTE_MODE_NAMES.length - 1, mode))];
        // 1.9.27：所有路线（手动 / 收藏 / 导入 GPX·KML 长轨迹）一律沿真实路网规划；
        // 不再有「长轨迹原样模拟」或手动切「直线连点」的旁路（两家路网都失败时由 planRoadRoute 提示原因并临时回退）。
        planRoadRoute(mode, modeName);
    }

    /** 记住最近一条路线（WGS84）并在主屏地图画出行驶路线 */
    private void setPreview(double[] lats, double[] lngs, String label) {
        previewLats = lats;
        previewLngs = lngs;
        previewLabel = label;
        if (btnRouteViewLink != null) {
            btnRouteViewLink.setVisibility(View.VISIBLE);
            btnRouteViewLink.setText("看全程路线 ⤢");
        }
        showRouteOnMainMap();
        refreshCapsule();
    }

    /** 规划结果作废（途经点被改动后调用） */
    private void invalidatePreview() {
        previewLats = null;
        previewLngs = null;
        previewLabel = null;
    }

    /** previewLats 转成当前图层显示坐标的 JS 数组字符串；没有可用预览时返回 null */
    private String previewDisplayJson() {
        if (previewLats == null || previewLngs == null || previewLats.length < 2) {
            return null;
        }
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < previewLats.length; i++) {
            double[] d = mapGcj ? Coord.fromWgs84(previewLats[i], previewLngs[i], Coord.GCJ02)
                    : new double[]{previewLats[i], previewLngs[i]};
            if (i > 0) {
                sb.append(',');
            }
            sb.append(String.format(java.util.Locale.US, "[%.6f,%.6f]", d[0], d[1]));
        }
        sb.append(']');
        return sb.toString();
    }

    /** 1.9.22：执行任意 JS。折线 JSON 可能很大（GPX 长轨迹 5000 点约 120KB），改用 evaluateJavascript 避免 URL 长度限制 */
    private void evalJs(String js) {
        if (js == null || webMap == null) {
            return;
        }
        try {
            webMap.evaluateJavascript(js, null);
        } catch (Throwable t) {
            webMap.loadUrl("javascript:" + js);
        }
    }

    /** 1.9.25：把顶部三件套下沿 ~ 底部卡片上沿的真实可见区域（dp）下发给地图，供 fitBounds 留白。
     *  原先写死 paddingTopLeft[30,200] / paddingBottomRight[86,390] 是 CSS px（约 dp），在 360×640dp 手机上
     *  只剩约 50dp 可视高度，短路线被缩到 13 级左右，粗蓝线看着像横穿街区、贴不上路。 */
    private void applyMapFitInsets() {
        if (!mapReady || webMap == null) {
            return;
        }
        View root = findViewById(R.id.rootMain);
        if (root == null || root.getHeight() <= 0) {
            return;
        }
        int h = root.getHeight();
        int w = root.getWidth();
        float d = getResources().getDisplayMetrics().density;
        int topPx = topOverlay != null ? topOverlay.getBottom() : 0;
        int bottomPx = 0;
        if (cardHost != null && cardHost.getVisibility() == View.VISIBLE) {
            bottomPx = Math.max(0, h - cardHost.getTop());
        }
        int rightPx = 0;
        if (fabCol != null && fabCol.getVisibility() == View.VISIBLE) {
            rightPx = Math.max(0, w - fabCol.getLeft());
        }
        int totalDp = Math.round(h / d);
        int top = Math.round(topPx / d) + 8;
        int bottom = Math.round(bottomPx / d) + 10;
        int right = Math.round(rightPx / d) + 8;
        int left = 14;
        int minGap = 120;
        if (top + bottom > totalDp - minGap) {
            int overflow = top + bottom - Math.max(0, totalDp - minGap);
            bottom = Math.max(0, bottom - overflow);
            if (top + bottom > totalDp - minGap) {
                top = Math.max(0, totalDp - minGap - bottom);
            }
        }
        webMap.evaluateJavascript(String.format(java.util.Locale.US,
                "setFitPadding(%d,%d,%d,%d)", top, right, bottom, left), null);
    }

    /** 主界面地图画行驶路线（WGS84 → 当前图层显示坐标后交给 setPreviewPath） */
    private void showRouteOnMainMap() {
        if (!mapReady || webMap == null) {
            return;
        }
        String json = previewDisplayJson();
        if (json == null) {
            return;
        }
        applyMapFitInsets();
        evalJs("setPreviewPath(" + json + ")");
    }

    /** 1.9.21：路线运行中切回「定位」段，地图上留一条半透明虚线示意路线还在跑 */
    private void showGhostRouteOnMap() {
        if (!mapReady || webMap == null) {
            return;
        }
        String json = previewDisplayJson();
        if (json == null) {
            return;
        }
        evalJs("setGhostPath(" + json + ")");
    }

    private void clearGhostOnMap() {
        if (mapReady && webMap != null) {
            webMap.loadUrl("javascript:clearGhostPath()");
        }
    }

    /** 1.9.21：运行中→停止（含悬浮窗停止）后同步地图上的路线显示 */
    private void onRunStoppedOnMap() {
        if (segIndex == SEG_ROUTE) {
            syncMainMapRouteView();
            if (mapReady && webMap != null && routePoints.size() >= 2) {
                webMap.loadUrl("javascript:(function(){try{fitRoute();}catch(e){}})()");
            }
        } else {
            clearRouteOnMainMap();
        }
    }

    /** 清除主界面地图上的行驶路线（模拟停止时） */
    private void clearRouteOnMainMap() {
        if (mapReady && webMap != null) {
            webMap.loadUrl("javascript:clearPreviewPath()");
        }
    }

    /** 主屏「看全程路线」：1.9.20 不再跳老地图页，直接把整条路线缩放进可见区域 */
    private void openPreview() {
        if (previewLats == null && routePoints.size() < 2) {
            setStatus("还没有可查看的路线");
            return;
        }
        if (segIndex != SEG_ROUTE) {
            setSegment(SEG_ROUTE);
        }
        if (mapReady && webMap != null) {
            webMap.loadUrl("javascript:fitRoute()");
        }
    }

    // ------------------------------------------------------------- 1.9.20 主屏地图路线编辑

    /** 途经点草稿：格式 gcj|wgs[;m|file];lat,lng;...（1.9.22 改存文件；1.9.24 旧草稿兼容；1.9.26 手动路线显式写 m 标记） */
    private void saveRouteDraft() {
        StringBuilder sb = new StringBuilder(routeGcj ? "gcj" : "wgs");
        if (routeFromFile) {
            sb.append(";file");
        } else if (!routePoints.isEmpty()) {
            sb.append(";m");
        }
        for (int i = 0; i < routePoints.size(); i++) {
            double[] p = routePoints.get(i);
            sb.append(';').append(String.format(java.util.Locale.US, "%.6f,%.6f", p[0], p[1]));
        }
        Prefs.saveRouteDraft(this, routePoints.isEmpty() ? "" : sb.toString());
    }

    /** 启动时恢复上回的途经点草稿（只恢复点，不恢复规划结果） */
    private void loadRouteDraftPoints() {
        routeFromFile = false;
        try {
            String s = Prefs.loadRouteDraft(this);
            if (TextUtils.isEmpty(s)) {
                return;
            }
            String[] parts = s.split(";");
            routeGcj = !"wgs".equals(parts[0]);
            int start = 1;
            boolean explicitFile = false;
            boolean explicitManual = false;
            if (parts.length > 1) {
                String tag = parts[1].trim();
                if ("file".equalsIgnoreCase(tag)) {
                    routeFromFile = true;
                    explicitFile = true;
                    start = 2;
                } else if ("m".equalsIgnoreCase(tag) || "manual".equalsIgnoreCase(tag)) {
                    routeFromFile = false;
                    explicitManual = true;
                    start = 2;
                }
            }
            routePoints.clear();
            for (int i = start; i < parts.length; i++) {
                String[] xy = parts[i].split(",");
                if (xy.length < 2) {
                    continue;
                }
                double la = Double.parseDouble(xy[0].trim());
                double ln = Coord.normLng(Double.parseDouble(xy[1].trim()));
                if (Math.abs(la) <= 90 && Math.abs(ln) <= 180) {
                    routePoints.add(new double[]{la, ln});
                }
            }
            if (routePoints.size() < 2) {
                routePoints.clear();
                routeFromFile = false;
            } else if (!explicitFile && !explicitManual) {
                // 1.9.26：手动路线草稿写 m、导入轨迹写 file；1.9.27 起两者都走沿道路规划，标记只用于恢复显示与精简节点
                routeFromFile = routePoints.size() > 200;
                saveRouteDraft();
            }
        } catch (Throwable t) {
            routePoints.clear();
            routeFromFile = false;
        }
    }

    /** 途经点 → 当前主屏地图显示坐标的 JS 数组（[[lat,lng],...]） */
    private String routeDraftDisplayJson() {
        double[][] wgs = routePointsWgs84();
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < wgs[0].length; i++) {
            double[] d = mapGcj ? Coord.fromWgs84(wgs[0][i], wgs[1][i], Coord.GCJ02)
                    : new double[]{wgs[0][i], wgs[1][i]};
            if (i > 0) {
                sb.append(',');
            }
            sb.append(String.format(java.util.Locale.US, "[%.6f,%.6f]", d[0], d[1]));
        }
        sb.append(']');
        return sb.toString();
    }

    /**
     * 把主屏地图同步成当前路线视图（1.9.20）：
     * 有规划结果 → 画行驶路线并缩放到可见区域；否则 → 清掉旧预览并把途经点草稿画出来。
     * 只在「模拟路线」段生效。
     */
    private void syncMainMapRouteView() {
        if (!mapReady || webMap == null) {
            return;
        }
        if (segIndex != SEG_ROUTE) {
            // 1.9.21：定位段里如果路线还在跑，就画半透明虚线；否则把残影清掉
            if (lastRunning && runModeRoute) {
                showGhostRouteOnMap();
            } else {
                clearGhostOnMap();
            }
            return;
        }
        if (previewLats != null && previewLats.length >= 2) {
            showRouteOnMainMap();
            return;
        }
        evalJs("clearPreviewPath();setRoutePoints(" + routeDraftDisplayJson() + ",true)");
    }

    /** 途经点是否与地图回传的一致（忽略自己下发的同步回传） */
    private boolean sameAsMapRoute(java.util.List<double[]> np) {
        if (np.size() != routePoints.size()) {
            return false;
        }
        for (int i = 0; i < np.size(); i++) {
            double[] p = routePoints.get(i);
            // routePoints 可能在别的坐标系（图层切换后），统一到当前地图显示坐标再比
            double[] w = routeGcj ? Coord.toWgs84(p[0], p[1], Coord.GCJ02) : p;
            double[] d = mapGcj ? Coord.fromWgs84(w[0], w[1], Coord.GCJ02) : w;
            if (Math.abs(d[0] - np.get(i)[0]) > 5e-6 || Math.abs(d[1] - np.get(i)[1]) > 5e-6) {
                return false;
            }
        }
        return true;
    }

    /** 「＋ 加点」：把地图当前中心加为途经点（1.9.24 起不限数量，误点用撤销） */
    private void addCenterPointToRoute() {
        if (lastRunning && runModeRoute) {
            setStatus("路线模拟运行中，先停止再改途经点");
            return;
        }
        if (!mapReady || webMap == null) {
            setStatus("地图还没准备好，稍后再点");
            return;
        }
        webMap.loadUrl("javascript:addCenterRoutePoint()");
    }

    /** 地图回传途经点（点地图加 / 撤销 / 清空），坐标为当前图层显示坐标；1.9.24 起圆点不可拖 */
    private void handleMainMapRoute(String json) {
        try {
            if (!mapReady) {
                return;
            }
            if (lastRunning && runModeRoute) {
                // 运行中不让改路线：把地图还原成当前途经点
                syncMainMapRouteView();
                return;
            }
            org.json.JSONArray arr = new org.json.JSONArray(json);
            java.util.List<double[]> np = new java.util.ArrayList<double[]>();
            for (int i = 0; i < arr.length(); i++) {
                org.json.JSONArray p = arr.optJSONArray(i);
                if (p == null || p.length() < 2) {
                    continue;
                }
                double la = p.getDouble(0);
                double ln = Coord.normLng(p.getDouble(1));
                if (Math.abs(la) <= 90 && Math.abs(ln) <= 180) {
                    np.add(new double[]{la, ln});
                }
            }
            if (sameAsMapRoute(np)) {
                return;
            }
            int old = routePoints.size();
            routePoints.clear();
            routePoints.addAll(np);
            routeGcj = mapGcj;
            if (np.size() == 0) {
                routeFromFile = false;
            }
            invalidatePreview();
            saveRouteDraft();
            updateRouteInfo();
            String msg;
            if (np.size() == 0) {
                msg = "已清空路线 · 直接点地图重新添加途经点";
            } else if (np.size() == old + 1) {
                msg = "已添加途经点 " + routeNum(np.size()) + " · 共 " + np.size() + " 个点"
                        + (np.size() < 2 ? "（至少 2 个才能开始）" : "");
            } else if (np.size() == old - 1) {
                msg = "已撤销上一点 · 剩 " + np.size() + " 个点";
            } else {
                msg = "已更新途经点 · 共 " + np.size() + " 个点";
            }
            refreshRouteChips();
            setStatus(msg);
        } catch (Throwable ignore) {
        }
    }

    private static String routeNum(int n) {
        String[] nums = {"①", "②", "③", "④", "⑤", "⑥", "⑦", "⑧"};
        return (n >= 1 && n <= nums.length) ? nums[n - 1] : String.valueOf(n);
    }

    /** 撤销最后一个途经点 */
    private void undoRoutePointOnMap() {
        if (lastRunning && runModeRoute) {
            setStatus("路线模拟运行中，先停止再改途经点");
            return;
        }
        if (routePoints.isEmpty()) {
            setStatus("还没有途经点 · 直接点地图添加");
            return;
        }
        if (!mapReady || webMap == null) {
            routePoints.remove(routePoints.size() - 1);
            if (routePoints.isEmpty()) {
                routeFromFile = false;
            }
            invalidatePreview();
            saveRouteDraft();
            updateRouteInfo();
            return;
        }
        if (previewLats != null) {
            // 已规划状态下：先移除 Java 侧最后一点，再让地图把草稿重新画出来
            routePoints.remove(routePoints.size() - 1);
            if (routePoints.isEmpty()) {
                routeFromFile = false;
            }
            invalidatePreview();
            saveRouteDraft();
            updateRouteInfo();
            syncMainMapRouteView();
            setStatus(routePoints.isEmpty() ? "已清空路线 · 直接点地图重新添加途经点"
                    : "已撤销上一点 · 剩 " + routePoints.size() + " 个点");
            return;
        }
        webMap.loadUrl("javascript:undoRoutePoint()");
    }

    /** 清空全部途经点 */
    private void clearRoutePointsOnMap() {
        if (lastRunning && runModeRoute) {
            setStatus("路线模拟运行中，先停止再改途经点");
            return;
        }
        if (routePoints.isEmpty() && previewLats == null) {
            setStatus("还没有途经点 · 直接点地图添加");
            return;
        }
        routePoints.clear();
        routeFromFile = false;
        invalidatePreview();
        saveRouteDraft();
        updateRouteInfo();
        if (mapReady && webMap != null) {
            webMap.loadUrl("javascript:clearPreviewPath();setRoutePoints([],true)");
        }
        setStatus("已清空路线 · 直接点地图重新添加途经点");
    }

    /** 途经点（GCJ-02 或 WGS84，见 routeGcj）→ WGS84 */
    private double[][] routePointsWgs84() {
        int n = routePoints.size();
        double[] lats = new double[n];
        double[] lngs = new double[n];
        for (int i = 0; i < n; i++) {
            double[] p = routePoints.get(i);
            double[] w = routeGcj ? Coord.toWgs84(p[0], p[1], Coord.GCJ02) : p;
            lats[i] = w[0];
            lngs[i] = w[1];
        }
        return new double[][]{lats, lngs};
    }

    /** 途经点 → WGS84 经纬度（OSRM 用 lng,lat 顺序） */
    private double[] routePointWgs84(double[] p) {
        return routeGcj ? Coord.toWgs84(p[0], p[1], Coord.GCJ02) : p;
    }

    /** 1.9.9：循环模式变化时切换折返次数输入与说明文案 */
    private void updateLoopUi(int loopPos) {
        View box = findViewById(R.id.boxFoldCount);
        TextView hint = (TextView) findViewById(R.id.tvLoopHint);
        if (box != null) {
            box.setVisibility(loopPos == MockService.LOOP_PINGPONG ? View.VISIBLE : View.GONE);
        }
        if (hint != null) {
            // 1.9.27：所有路线固定沿道路规划
            boolean road = true;
            if (loopPos == MockService.LOOP_PINGPONG) {
                int n = readFoldCount();
                if (road) {
                    hint.setText("往返：去程 A→B、回程 B→A 分别沿道路规划（不逆行），来回 " + n
                            + " 趟（共 " + (n * 2) + " 个单程），走完停在起点");
                } else {
                    hint.setText("往返：起点 ⇄ 终点来回走 " + n + " 趟（共 " + (n * 2)
                            + " 个单程），走完停在起点");
                }
            } else if (loopPos == MockService.LOOP_ONCE) {
                hint.setText("单次：从起点走到终点，到达后停在终点继续注入");
            } else {
                if (road) {
                    hint.setText("循环：去程与回程分别沿道路规划成闭环，一圈接一圈不停");
                } else {
                    hint.setText("循环：起点 ⇄ 终点一直来回走，不停");
                }
            }
        }
        updateRouteEta();
    }

    /** 折返次数：读输入框，非法值回落到 3 */
    private int readFoldCount() {
        EditText et = (EditText) findViewById(R.id.etLoopCount);
        if (et == null) {
            return 3;
        }
        try {
            int v = Integer.parseInt(et.getText().toString().trim());
            return Math.max(1, Math.min(999, v));
        } catch (Exception e) {
            return 3;
        }
    }

    /** 折返次数 ±1：限制 1~999，并同步说明文案 */
    private void stepFoldCount(int delta) {
        EditText et = (EditText) findViewById(R.id.etLoopCount);
        if (et == null) {
            return;
        }
        int v = Math.max(1, Math.min(999, readFoldCount() + delta));
        et.setText(String.valueOf(v));
        et.setSelection(et.getText().length());
        updateLoopUi(spRouteLoop.getSelectedItemPosition());
    }

    /** 按当前速度与循环模式估算整段行程耗时，显示在路线信息行 */
    private void updateRouteEta() {
        if (tvRouteInfo == null) {
            return;
        }
        updateRouteInfo();
    }

    private void applyRoute(double[] lats, double[] lngs, String modeName,
                            boolean closedLoop, double splitMeters) {
        if (binder == null) {
            setStatus("服务未连接，请重新点「开始路线模拟」");
            lastRunning = false;
            return;
        }
        float alt = (float) parseDouble(etAlt.getText().toString(), 30);
        float acc = (float) parseDouble(etAcc.getText().toString(), 1);
        double speed = parseDouble(etSpeed.getText().toString(), 40);
        if (speed <= 0) {
            speed = 40;
        }
        Spinner sc = (Spinner) findViewById(R.id.spScene);
        int scene = sc == null ? 0 : sc.getSelectedItemPosition();
        binder.setKinematics(SCENE_PARAMS[Math.max(0, Math.min(SCENE_PARAMS.length - 1, scene))][2] == 1);
        boolean ok = binder.startRoute(
                lats, lngs, alt, acc,
                decimalsValues[spDecimals.getSelectedItemPosition()],
                radiusValues[spRadius.getSelectedItemPosition()],
                intervalValues[spInterval.getSelectedItemPosition()],
                spRouteLoop.getSelectedItemPosition(),
                speed, modeName, readFoldCount(), closedLoop, splitMeters);
        if (ok) {
            lastRunning = true;
            runModeRoute = true;
            runStartWall = System.currentTimeMillis();
            // 1.9.19：新布局地图本来就是整屏，开始后刷新卡片/胶囊，等布局稳定后把路线 fit 进视野
            refreshPrimary();
            refreshCapsule();
            refreshRouteChips();
            ui.postDelayed(new Runnable() {
                @Override
                public void run() {
                    showRouteOnMainMap();
                }
            }, 1500);
        } else {
            lastRunning = false;
        }
    }

    /** 高德 Web 服务 Key（1.9.15）：优先 SharedPreferences，其次随包内置的 assets/amap_key.txt；
     *  都没有返回 null（此时沿道路规划直接走 OSRM） */
    private String amapKey() {
        String k = Prefs.loadAmapKey(this);
        if (k != null) {
            return k;
        }
        java.io.InputStream in = null;
        try {
            in = getAssets().open("amap_key.txt");
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[256];
            int len;
            while ((len = in.read(buf)) > 0) {
                bos.write(buf, 0, len);
            }
            k = new String(bos.toByteArray(), "UTF-8").trim();
            if (!k.isEmpty()) {
                Prefs.saveAmapKey(this, k);
                return k;
            }
        } catch (Throwable ignore) {
            // 没有内置 Key，交给 OSRM
        } finally {
            if (in != null) {
                try { in.close(); } catch (Throwable ignore) { }
            }
        }
        return null;
    }

    /**
     * 沿道路规划（1.9.15）：高德优先（有 Key 时），失败自动回退 OSRM，再失败回退直线连点。
     * 循环 / 往返模式下去程（A→途经点→B）和回程（B→途经点→A）分别请求路线，
     * 拼成一条闭环折线交给服务正向推进——回程不会沿去程折线倒放，不逆行。
     */
    private void planRoadRoute(final int mode, final String modeName) {
        routePlanning = true;
        final double[][] rawWgs = routePointsWgs84();
        // 1.9.27：长轨迹（最多 5000 点）先抽稀成关键锚点，再交给路网规划，避免逐点请求把接口撑爆。
        // 驾车最多 48 个锚点 → AmapRouteProvider 每 18 点一批（16 个途经点）分 3 批请求；
        // 步行/骑行高德不支持途经点，控制在 13 个锚点（最多 12 段）。
        final int maxAnchors = mode == 0 ? ROUTE_ANCHORS_DRIVE : ROUTE_ANCHORS_WALK_BIKE;
        final double[][] wgs = RouteSimplify.simplify(rawWgs[0], rawWgs[1], maxAnchors);
        final boolean simplified = wgs[0].length < rawWgs[0].length;
        if (simplified) {
            android.util.Log.d("RoutePlan", "simplify " + rawWgs[0].length + " -> " + wgs[0].length
                    + " anchors mode=" + mode);
        }
        setStatus(simplified
                ? "正在沿道路规划（" + modeName + "，长轨迹 " + rawWgs[0].length + " 点抽稀为 " + wgs[0].length + " 个关键点）…"
                : "正在沿道路规划（" + modeName + "）…");
        final int loop = spRouteLoop.getSelectedItemPosition();
        final boolean needLoop = loop != MockService.LOOP_ONCE;
        final boolean longTrack = rawWgs[0].length > 8 || routeFromFile;
        final String amapKey = amapKey();
        final String server = currentRouteServer();
        new Thread(new Runnable() {
            @Override
            public void run() {
                final RouteProvider.RouteResult fwd = planLeg(mode, wgs[0], wgs[1], amapKey, server, longTrack);
                final boolean fwdOk = fwd != null && fwd.ok();
                final double fwdSnap = fwdOk
                        ? RouteQuality.check(wgs[0], wgs[1], fwd.lats, fwd.lngs).maxSnap : 0;
                RouteProvider.RouteResult ret = null;
                double retSnap = 0;
                double[] outLat = null;
                double[] outLng = null;
                double split = 0;
                boolean closed = false;
                if (fwdOk && needLoop) {
                    // 回程：途经点倒序后重新规划，得到一条独立、合法的 B→A 路线
                    int n = wgs[0].length;
                    double[] rLat = new double[n];
                    double[] rLng = new double[n];
                    for (int i = 0; i < n; i++) {
                        rLat[i] = wgs[0][n - 1 - i];
                        rLng[i] = wgs[1][n - 1 - i];
                    }
                    final double fwdLen = polylineLength(fwd.lats, fwd.lngs);
                    ret = planLeg(mode, rLat, rLng, amapKey, server, longTrack);
                    if (ret != null && ret.ok()) {
                        double retLen = polylineLength(ret.lats, ret.lngs);
                        // 1.9.27：长轨迹抽稀后的锚点常落在同向车道/高速上，倒序逐点请求会被高德/OSRM 判成
                        // 一个个掉头口，回程绕出 4 倍以上（实测成都→重庆 344km 回程变 1406km）。
                        // 回程明显异常时改用 4 个 / 2 个关键锚点重新规划，仍是按道路走的合法回程。
                        if (retLen > fwdLen * 1.6 + 3000) {
                            android.util.Log.d("RoutePlan", String.format(java.util.Locale.US,
                                    "return detour %.0fm vs fwd %.0fm, replan with fewer anchors", retLen, fwdLen));
                            for (int k : new int[]{4, 2}) {
                                double[][] key = RouteSimplify.simplify(rawWgs[0], rawWgs[1], k);
                                int kn = key[0].length;
                                double[] kLat = new double[kn];
                                double[] kLng = new double[kn];
                                for (int i = 0; i < kn; i++) {
                                    kLat[i] = key[0][kn - 1 - i];
                                    kLng[i] = key[1][kn - 1 - i];
                                }
                                RouteProvider.RouteResult alt = planLeg(mode, kLat, kLng, amapKey, server, longTrack);
                                if (alt != null && alt.ok()) {
                                    double altLen = polylineLength(alt.lats, alt.lngs);
                                    android.util.Log.d("RoutePlan", String.format(java.util.Locale.US,
                                            "return replan anchors=%d len=%.0fm", kn, altLen));
                                    if (altLen <= fwdLen * 1.8 + 3000) {
                                        ret = alt;
                                        rLat = kLat;
                                        rLng = kLng;
                                        break;
                                    }
                                }
                            }
                        }
                    }
                    if (ret != null && ret.ok()) {
                        retSnap = RouteQuality.check(rLat, rLng, ret.lats, ret.lngs).maxSnap;
                        int a = fwd.lats.length;
                        int b = ret.lats.length;
                        outLat = new double[a + b - 1];
                        outLng = new double[a + b - 1];
                        System.arraycopy(fwd.lats, 0, outLat, 0, a);
                        System.arraycopy(fwd.lngs, 0, outLng, 0, a);
                        System.arraycopy(ret.lats, 1, outLat, a, b - 1);
                        System.arraycopy(ret.lngs, 1, outLng, a, b - 1);
                        closed = true;
                        split = fwdLen;
                    }
                }
                if (!closed && fwdOk) {
                    // 单次模式，或回程规划失败：退回单条折线（三角波折返）
                    outLat = fwd.lats;
                    outLng = fwd.lngs;
                }
                final double fMaxSnap = Math.max(fwdSnap, retSnap);
                final double[] fLat = outLat;
                final double[] fLng = outLng;
                final boolean fClosed = closed;
                final double fSplit = split;
                final RouteProvider.RouteResult fRet = ret;
                final String fErr = fwd == null ? "无返回结果" : fwd.error;
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        routePlanning = false;
                        String detail;
                        if (fLat != null && fLat.length >= 2) {
                            boolean hit = "cache".equals(fwd.source)
                                    && (!needLoop || (fRet != null && "cache".equals(fRet.source)));
                            String label = modeName + (hit ? "·沿道路（缓存）" : "·沿道路");
                            setPreview(fLat, fLng, label);
                            applyRoute(fLat, fLng, label, fClosed, fSplit);
                            detail = (hit ? "缓存命中的" : "已沿道路规划出的")
                                    + fLat.length + " 个折点路线"
                                    + (fClosed ? "（去程、回程分别规划，不逆行）" : "")
                                    + (simplified ? "（长轨迹 " + rawWgs[0].length + " 点抽稀为 " + wgs[0].length + " 个关键点）" : "")
                                    + (fMaxSnap > RouteQuality.NOTE_SNAP_METERS
                                    ? String.format(java.util.Locale.US, "（途经点最大吸附偏移约 %.0f m）", fMaxSnap) : "");
                            updateRouteCacheInfo();
                        } else {
                            // 两家路网都失败才临时回退：按原始途经点直线连点，并明确说明原因
                            setPreview(rawWgs[0], rawWgs[1], modeName + "·直线");
                            applyRoute(rawWgs[0], rawWgs[1], modeName + "·直线回退", false, 0);
                            String who = (amapKey != null && !amapKey.isEmpty()) ? "高德 / OSRM 均失败" : "OSRM";
                            detail = "沿道路规划失败（" + who + "：" + fErr + "），已临时按原轨迹直线连点";
                        }
                        // 1.9.2：开始路线模拟后不再自动跳到地图预览，直接留在主界面
                        setStatus((lastRunning ? "已开始路线模拟：" : "") + detail);
                    }
                });
            }
        }, "route-planner").start();
    }

    /** 单段路线规划：高德优先（有 Key），失败回退 OSRM；两种都把结果写进本机路线缓存。
     *  1.9.22：拿到折线后统一做 RouteQuality 质检（吸附过远 / 比直线还短 → 判失败），再回退下一家或改直线。 */
    private RouteProvider.RouteResult planLeg(int mode, double[] lats, double[] lngs,
                                              String amapKey, String server, boolean longTrack) {
        RouteProvider.RouteResult r = null;
        if (amapKey != null && !amapKey.isEmpty()) {
            AmapRouteProvider amap = new AmapRouteProvider(amapKey);
            CachedRouteProvider cp = new CachedRouteProvider(routeCacheDir(), amap, "amap");
            r = screenRoad(cp.plan(mode, lats, lngs), lats, lngs, longTrack);
            if (r == null || !r.ok()) {
                android.util.Log.d("RoutePlan", "amap leg failed: "
                        + (r == null ? "null" : r.error));
            }
        }
        if (r == null || !r.ok()) {
            OsrmRouteProvider osrm = new OsrmRouteProvider(server);
            CachedRouteProvider cp = new CachedRouteProvider(routeCacheDir(), osrm, osrm.getBase());
            RouteProvider.RouteResult r2 = screenRoad(cp.plan(mode, lats, lngs), lats, lngs, longTrack);
            if (r2 == null || !r2.ok()) {
                android.util.Log.d("RoutePlan", "osrm leg failed: "
                        + (r2 == null ? "null" : r2.error));
            }
            if (r2 != null && r2.ok()) {
                return r2;
            }
            // 两家都失败：把原因都带上（例如高德网络失败、OSRM 判为吸附异常），方便一眼看出为什么退回直线
            if (r != null && !r.ok() && r.error != null) {
                String e2 = (r2 == null || r2.error == null) ? "" : "；备选 " + r2.error;
                return new RouteProvider.RouteResult(null, null, r.source, r.error + e2);
            }
            if (r2 != null) {
                return r2;
            }
            if (r != null) {
                return r;
            }
            return new RouteProvider.RouteResult(null, null, "route", "无可用路线");
        }
        return r;
    }

    /** 1.9.22：沿道路质检。不合格时改成失败结果并保留原因，交给上层继续回退或按直线连点。 */
    private RouteProvider.RouteResult screenRoad(RouteProvider.RouteResult r,
                                                 double[] lats, double[] lngs, boolean longTrack) {
        if (r == null || !r.ok()) {
            return r;
        }
        double limit = longTrack ? RouteQuality.LONG_TRACK_MAX_SNAP_METERS : RouteQuality.MAX_SNAP_METERS;
        RouteQuality.Check ck = RouteQuality.check(lats, lngs, r.lats, r.lngs, limit);
        android.util.Log.d("RouteQuality", String.format(java.util.Locale.US,
                "source=%s route=%.0fm straight=%.0fm maxSnap=%.0fm(第%d点) limit=%.0fm longTrack=%s ok=%s %s",
                r.source, ck.routeLen, ck.straightLen, ck.maxSnap, ck.worstIndex + 1, limit,
                String.valueOf(longTrack), String.valueOf(ck.ok), ck.reason == null ? "" : ck.reason));
        if (ck.ok) {
            return r;
        }
        return new RouteProvider.RouteResult(null, null, r.source, "路网吸附异常：" + ck.reason);
    }

    /** 折线长度（米），用于闭环模式下确定去程/回程的分界点 */
    private static double polylineLength(double[] lats, double[] lngs) {
        double total = 0;
        for (int i = 1; i < lats.length; i++) {
            total += MapLayers.distanceMeters(lats[i - 1], lngs[i - 1], lats[i], lngs[i]);
        }
        return total;
    }

    private File routeCacheDir() {
        File d = new File(getFilesDir(), "routecache");
        if (!d.exists()) {
            d.mkdirs();
        }
        return d;
    }

    private String currentRouteServer() {
        String custom = Prefs.loadRouteServer(this);
        return custom == null ? OsrmRouteProvider.DEFAULT_BASE : custom;
    }

    private void updateRouteCacheInfo() {
        TextView tv = (TextView) findViewById(R.id.tvRouteCache);
        if (tv == null) {
            return;
        }
        File dir = routeCacheDir();
        tv.setText(String.format(java.util.Locale.US, "路线缓存：%d 条 · %.1f MB",
                RouteCache.count(dir), RouteCache.sizeBytes(dir) / (1024.0 * 1024.0)));
    }

    private void applyRouteServerSetting() {
        EditText et = (EditText) findViewById(R.id.etRouteServer);
        if (et == null) {
            return;
        }
        String url = et.getText().toString().trim();
        if (!url.isEmpty() && !url.startsWith("http://") && !url.startsWith("https://")) {
            setStatus("服务器地址需以 http:// 或 https:// 开头");
            return;
        }
        Prefs.saveRouteServer(this, url);
        setStatus(url.isEmpty() ? "已恢复默认 OSRM 公共服务" : "路由服务器已设为：" + url);
    }

    private void updateRouteInfo() {
        if (tvRouteInfo != null) {
            if (routePoints.size() == 0) {
                tvRouteInfo.setText("路线：未设置（直接点主屏地图加途经点，或点「＋ 加点」把地图中心加进去）");
            } else {
                double dist = 0;
                for (int i = 1; i < routePoints.size(); i++) {
                    dist += MapLayers.distanceMeters(routePoints.get(i - 1)[0], routePoints.get(i - 1)[1],
                            routePoints.get(i)[0], routePoints.get(i)[1]);
                }
                int loopPos = spRouteLoop == null ? 0 : spRouteLoop.getSelectedItemPosition();
                int folds = loopPos == MockService.LOOP_PINGPONG ? readFoldCount() : 0;
                String legs;
                if (loopPos == MockService.LOOP_PINGPONG) {
                    legs = String.format(java.util.Locale.US, " · 往返 %d 次", folds);
                } else if (loopPos == MockService.LOOP_ONCE) {
                    legs = " · 单次";
                } else {
                    legs = " · 无限循环";
                }
                // 1.9.23：短路线用米，避免 3 个相近点显示成「直线约 0.0 km」
                String distText = dist < 1000
                        ? String.format(java.util.Locale.US, "%.0f m", dist)
                        : String.format(java.util.Locale.US, "%.1f km", dist / 1000.0);
                tvRouteInfo.setText(String.format(java.util.Locale.US, "路线：%d 个点 · 直线约 %s%s",
                        routePoints.size(), distText, legs));
            }
        }
        // 1.9.19：卡片上的节点 chips / 参数 chips / 胶囊 / 主按钮同步
        refreshRouteChips();
    }

    private void doStart() {
        if (binder == null) {
            setStatus("服务未连接，请重试");
            return;
        }
        double lat = parseDouble(etLat.getText().toString(), 39.9087);
        double lng = Coord.normLng(parseDouble(etLng.getText().toString(), 116.3975));
        float alt = (float) parseDouble(etAlt.getText().toString(), 30);
        float acc = (float) parseDouble(etAcc.getText().toString(), 1);

        int coordPos = spCoord.getSelectedItemPosition();
        int coordType = toCoordType(coordPos);
        double[] wgs = Coord.toWgs84(lat, lng, coordType);

        boolean ok = binder.startMock(
                wgs[0], wgs[1], alt, acc,
                decimalsValues[spDecimals.getSelectedItemPosition()],
                radiusValues[spRadius.getSelectedItemPosition()],
                intervalValues[spInterval.getSelectedItemPosition()],
                coordType);

        if (ok) {
            lastRunning = true;
            runModeRoute = false;
            if (runStartWall == 0) {
                runStartWall = System.currentTimeMillis();
            }
            refreshPrimary();
            refreshLocCard();
            refreshCapsule();
            setStatus("运行中 · 注入坐标 "
                    + String.format(java.util.Locale.US, "%.6f, %.6f", wgs[0], wgs[1]));
            // 1.9.12：开始模拟后如果蓝点不在视野里（视野还停在别处），把地图带过去
            if (mapReady && webMap != null) {
                double[] d = mapGcj ? Coord.fromWgs84(wgs[0], wgs[1], Coord.GCJ02) : wgs;
                webMap.loadUrl(String.format(java.util.Locale.US,
                        "javascript:ensureVisible(%.6f,%.6f)", d[0], d[1]));
            }
        } else {
            lastRunning = false;
            refreshPrimary();
        }
    }

    /** Spinner 顺序（GCJ-02 / WGS84 / BD-09）映射到 Coord 常量 */
    private static int toCoordType(int spinnerPosition) {
        if (spinnerPosition == 0) {
            return Coord.GCJ02;
        }
        if (spinnerPosition == 2) {
            return Coord.BD09;
        }
        return Coord.WGS84;
    }

    private void stopMock() {
        MockService.LocalBinder b = binder;
        if (b != null) {
            b.stopMock();
            lastRunning = false;
            runStartWall = 0;
            releaseBinder();
            if (segIndex == SEG_ROUTE) {
                // 1.9.20：停在路线段时保留地图上的路线（停完还能看全程）；定位段则清掉预览折线
                syncMainMapRouteView();
                // 1.9.20：运行中地图一直跟着模拟位置走，停完顺手把全程缩回视野（避开顶部三件套和底部卡片）
                if (mapReady && webMap != null && routePoints.size() >= 2) {
                    webMap.loadUrl("javascript:(function(){try{fitRoute();}catch(e){}})()");
                }
            } else {
                clearRouteOnMainMap();
            }
            flashStatus("已停止 · 真实定位已恢复", false);
        } else {
            Intent intent = new Intent(this, MockService.class);
            intent.setAction(MockService.ACTION_STOP);
            startService(intent);
            flashStatus("已停止 · 真实定位已恢复", false);
        }
        refreshPrimary();
        refreshLocCard();
        refreshCapsule();
        refreshLogPage();
    }

    // ------------------------------------------------------------- 输入与收藏

    private boolean readInputs() {
        double lat = parseDouble(etLat.getText().toString(), Double.NaN);
        double lng = parseDouble(etLng.getText().toString(), Double.NaN);
        if (Double.isNaN(lat) || Double.isNaN(lng)) {
            setStatus("请填写有效的纬度/经度");
            return false;
        }
        // 1.9.18：经度越界（例如地图拖到世界副本得到 -245.836794）先归一到 [-180,180) 再校验，并回写输入框
        if (Math.abs(lng) > 180) {
            lng = Coord.normLng(lng);
            etLng.setText(String.format(java.util.Locale.US, "%.6f", lng));
        }
        if (Math.abs(lat) > 90 || Math.abs(lng) > 180) {
            setStatus("纬度需在 -90~90，经度需在 -180~180");
            return false;
        }
        Prefs.saveLastInput(this, etLat.getText().toString(), etLng.getText().toString(),
                etAlt.getText().toString(), spCoord.getSelectedItemPosition());
        return true;
    }

    /** 收藏角标与收藏夹标题（位置 + 路线总数） */
    private void updateFavEntry() {
        int total = points.size() + routes.size();
        if (tvFavBadge != null) {
            if (total > 0) {
                tvFavBadge.setVisibility(View.VISIBLE);
                tvFavBadge.setText(total > 99 ? "99+" : String.valueOf(total));
            } else {
                tvFavBadge.setVisibility(View.GONE);
            }
        }
        if (tvFavTitle != null) {
            tvFavTitle.setText("收藏夹 · 位置 " + points.size() + " · 路线 " + routes.size());
        }
    }

    /** 当前输入坐标对应的收藏记录（按 经度|纬度|坐标系 精确匹配），没有返回 null */
    private String findFavRecord() {
        String lng = etLng.getText().toString().trim();
        String lat = etLat.getText().toString().trim();
        String pos = String.valueOf(spCoord.getSelectedItemPosition());
        for (String r : points) {
            String[] p = r.split("\\|", -1);
            if (p.length >= 5 && p[1].equals(lng) && p[2].equals(lat) && p[4].equals(pos)) {
                return r;
            }
        }
        return null;
    }

    /** 心形状态：实心红=已收藏，同时控制「已收藏」绿 chip */
    private void refreshFavHeart() {
        if (ivFav == null) {
            return;
        }
        boolean fav = findFavRecord() != null;
        ivFav.setImageResource(fav ? R.drawable.ui_ic_heart_on : R.drawable.ui_ic_heart);
        ivFav.setColorFilter(fav ? 0xFFDC2626 : 0xFF64748B);
        if (chipFav != null) {
            chipFav.setVisibility(fav ? View.VISIBLE : View.GONE);
        }
    }

    /** 点卡片上的心形：未收藏→收藏；已收藏→取消收藏 */
    private void toggleFavCurrent() {
        if (!readInputs()) {
            return;
        }
        String rec = findFavRecord();
        if (rec != null) {
            points.remove(rec);
            Prefs.savePoints(this, points);
            refreshVisiblePoints();
            updateFavEntry();
            refreshFavHeart();
            setStatus("已取消收藏");
            return;
        }
        String name = "点 " + (points.size() + 1) + " · " + etLat.getText().toString() + "," + etLng.getText().toString();
        String record = name + "|" + etLng.getText().toString() + "|" + etLat.getText().toString()
                + "|" + etAlt.getText().toString() + "|" + spCoord.getSelectedItemPosition();
        points.add(record);
        Prefs.savePoints(this, points);
        refreshVisiblePoints();
        updateFavEntry();
        refreshFavHeart();
        setStatus("已收藏 · 长按心形可改备注");
    }

    /** 读剪贴板纯文本，没有返回 null */
    private String readClipboardText() {
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            ClipData clip = cm == null ? null : cm.getPrimaryClip();
            if (clip == null || clip.getItemCount() == 0) {
                return null;
            }
            CharSequence cs = clip.getItemAt(0).coerceToText(this);
            return cs == null ? null : cs.toString();
        } catch (Throwable t) {
            return null;
        }
    }

    /** 从一段文本里提取两个数字当作 纬度, 经度（|a|>90 的视为经度），经度自动归一到 [-180,180)。无效返回 null */
    private static double[] parseCoordPair(String text) {
        if (text == null) {
            return null;
        }
        Matcher m = Pattern.compile("-?\\d{1,3}(?:\\.\\d+)?").matcher(text);
        List<Double> found = new ArrayList<Double>();
        while (m.find() && found.size() < 2) {
            try {
                found.add(Double.parseDouble(m.group()));
            } catch (Throwable ignore) {
            }
        }
        if (found.size() < 2) {
            return null;
        }
        double a = found.get(0);
        double b = found.get(1);
        double lat;
        double lng;
        if (Math.abs(a) > 90 && Math.abs(b) <= 90) {
            lng = a;
            lat = b;
        } else {
            lat = a;
            lng = b;
        }
        lng = Coord.normLng(lng);
        if (Math.abs(lat) > 90 || Math.abs(lng) > 180) {
            return null;
        }
        return new double[]{lat, lng};
    }

    /** 把坐标写入输入框（按当前坐标系原样写入，不换算），并刷新图钉与卡片。返回是否有效 */
    private boolean setInputCoord(double lat, double lng, boolean center) {
        lng = Coord.normLng(lng);
        if (Double.isNaN(lat) || Double.isNaN(lng) || Math.abs(lat) > 90 || Math.abs(lng) > 180) {
            return false;
        }
        coordSync = true;
        etLat.setText(String.format(java.util.Locale.US, "%.6f", lat));
        etLng.setText(String.format(java.util.Locale.US, "%.6f", lng));
        coordSync = false;
        Prefs.saveLastInput(this, etLat.getText().toString(), etLng.getText().toString(),
                etAlt.getText().toString(), spCoord.getSelectedItemPosition());
        resetGeoState();
        refreshLocCard();
        if (mapReady && webMap != null) {
            pushMarkerFromInputs(center);
        }
        return true;
    }

    /** 顶部「#」与卡片上的「粘贴」：取剪贴板坐标直接选点并解析地名 */
    private void pasteCoordinate() {
        String text = readClipboardText();
        if (text == null) {
            setStatus("剪贴板为空");
            return;
        }
        double[] ll = parseCoordPair(text);
        if (ll == null) {
            setStatus("没识别到两个坐标数字");
            return;
        }
        setInputCoord(ll[0], ll[1], true);
        reverseGeocode(false);
        if (segIndex != SEG_LOCATE) {
            setSegment(SEG_LOCATE);
        }
        if (lastRunning && binder != null) {
            doStart();
        }
        setStatus(String.format(java.util.Locale.US, "已粘贴：%.6f, %.6f", ll[0], ll[1]));
    }

    // ------------------------------------------------------------- 地图选址（1.9.20：已合并进主屏全屏地图）

    @Override
    public void onBackPressed() {
        // 1.9.23：底部弹层打开时，返回键先关弹层，不直接退出 App
        if (sheetOpen != SHEET_NONE) {
            closeSheet();
            return;
        }
        super.onBackPressed();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_IMPORT_GPX) {
            if (resultCode == RESULT_OK && data != null) {
                handleImportResult(data);
            }
            return;
        }
        if (requestCode == REQ_EXPORT_GPX) {
            String content = pendingExportGpx;
            pendingExportGpx = null;
            if (resultCode != RESULT_OK || data == null || data.getData() == null || content == null) {
                return;
            }
            Uri uri = data.getData();
            try {
                java.io.OutputStream os = getContentResolver().openOutputStream(uri, "wt");
                if (os == null) {
                    throw new java.io.IOException("无法写入所选位置");
                }
                try {
                    os.write(content.getBytes("UTF-8"));
                    os.flush();
                } finally {
                    os.close();
                }
                String name = uri.getLastPathSegment();
                if (name == null || name.isEmpty()) {
                    name = "rea-mockloc-route.gpx";
                }
                setStatus("已导出 GPX 到所选位置");
                Toast.makeText(this, "已保存为 " + name, Toast.LENGTH_LONG).show();
            } catch (Throwable t) {
                setStatus("导出失败：" + exportError(t));
            }
            return;
        }
    }

    private void openOverlaySetting() {
        if (Build.VERSION.SDK_INT < 23 || Settings.canDrawOverlays(this)) {
            setStatus("悬浮窗权限已具备");
            return;
        }
        try {
            Intent intent = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:" + getPackageName()));
            startActivity(intent);
        } catch (Throwable t) {
            Toast.makeText(this, "无法打开悬浮窗设置", Toast.LENGTH_SHORT).show();
        }
    }

    private void openDeveloperSettings() {
        try {
            startActivity(new Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS));
        } catch (Throwable t) {
            try {
                startActivity(new Intent(Settings.ACTION_SETTINGS));
            } catch (Throwable ignore) {
                Toast.makeText(this, "请手动进入开发者选项", Toast.LENGTH_SHORT).show();
            }
        }
    }

    // ------------------------------------------------------------- 场景模板 / 文件 / 引导

    private void applyScene(int index) {
        applySceneSilently(index);
    }

    /** 应用场景模板：速度/循环预设 + 运动学开关；提示写在专属区域，不占用运行状态栏 */
    private void applySceneSilently(int index) {
        int i = Math.max(0, Math.min(SCENE_PARAMS.length - 1, index));
        etSpeed.setText(String.valueOf(SCENE_PARAMS[i][0]));
        spRouteLoop.setSelection(SCENE_PARAMS[i][1]);
        updateLoopUi(SCENE_PARAMS[i][1]);
        MockService.LocalBinder b = binder;
        if (b != null) {
            b.setKinematics(SCENE_PARAMS[i][2] == 1);
        }
        TextView hint = (TextView) findViewById(R.id.tvSceneHint);
        if (hint != null) {
            String[] notes = {
                    "标准：匀速推进，不模拟加减速",
                    "城市驾驶：起步 3 秒加速 + 转弯减速（32 km/h）",
                    "日常步行：低速匀速推进（5 km/h）",
                    "骑行：起步加速 + 转弯减速（15 km/h）"
            };
            hint.setText(notes[i]);
        }
        refreshRouteChips();
    }

    private void updateCoordHint() {
        TextView hint = (TextView) findViewById(R.id.tvCoordHint);
        if (hint == null) {
            return;
        }
        int crs = toCoordType(spCoord.getSelectedItemPosition());
        String t = "当前注入：" + Coord.crsName(crs) + " → WGS84"
                + (crs == Coord.WGS84 ? "（无需换算）" : "");
        hint.setText(t);
        if (tvManualCrs != null) {
            tvManualCrs.setText(t + " · 坐标系可在「设置」切换");
        }
    }

    private void showFirstRunGuideIfNeeded() {
        if (Prefs.getInt(this, "guide_v17", 0) == 1) {
            return;
        }
        Prefs.saveInt(this, "guide_v17", 1);
        new android.app.AlertDialog.Builder(this)
                .setTitle("首次使用：三步配置")
                .setMessage("1）开发者选项 → 选择模拟位置信息应用 → 选中「定位模拟器」（必须）。\n"
                        + "2）点「开始模拟」时授予定位与通知权限。\n"
                        + "3）需要悬浮窗时点「悬浮窗权限」授权。\n\n"
                        + "仅供开发调试与个人测试，请勿用于打卡作弊或违反平台规则的用途。")
                .setPositiveButton("去设置开发者选项", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int w) {
                        openDeveloperSettings();
                    }
                })
                .setNegativeButton("知道了", null)
                .show();
    }

    private static final String GPX_EXPORT_NAME = "rea-mockloc-route.gpx";

    private void exportGpx() {
        if (routePoints.size() < 2) {
            setStatus("请先选至少 2 个途经点，再导出 GPX");
            return;
        }
        double[][] wgs = routePointsWgs84();
        String content = GpxRoute.toGpx(wgs[0], wgs[1], "rea-mockloc-route");
        if (Build.VERSION.SDK_INT >= 29) {
            exportGpxToDownloads(content);
            return;
        }
        // 1.9.23：Android 9 及以下直接写公共 Download 目录需要存储权限（本应用没申请），改走系统「保存到」选择器
        try {
            pendingExportGpx = content;
            Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
            intent.addCategory(Intent.CATEGORY_OPENABLE);
            intent.setType("application/gpx+xml");
            intent.putExtra(Intent.EXTRA_TITLE, GPX_EXPORT_NAME);
            startActivityForResult(intent, REQ_EXPORT_GPX);
        } catch (Throwable t) {
            pendingExportGpx = null;
            setStatus("无法打开文件保存器");
        }
    }

    /** Android 10+：通过 MediaStore 写入系统「下载」目录，无需存储权限，也不再直接写文件路径 */
    private void exportGpxToDownloads(String content) {
        Uri uri = null;
        try {
            android.content.ContentResolver cr = getContentResolver();
            android.content.ContentValues cv = new android.content.ContentValues();
            cv.put(android.provider.MediaStore.Downloads.DISPLAY_NAME, GPX_EXPORT_NAME);
            cv.put(android.provider.MediaStore.Downloads.MIME_TYPE, "application/gpx+xml");
            cv.put(android.provider.MediaStore.Downloads.RELATIVE_PATH, android.os.Environment.DIRECTORY_DOWNLOADS + "/");
            cv.put(android.provider.MediaStore.Downloads.IS_PENDING, 1);
            uri = cr.insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
            if (uri == null) {
                throw new java.io.IOException("系统未返回保存位置");
            }
            java.io.OutputStream os = cr.openOutputStream(uri);
            if (os == null) {
                throw new java.io.IOException("无法写入系统下载目录");
            }
            try {
                os.write(content.getBytes("UTF-8"));
                os.flush();
            } finally {
                os.close();
            }
            cv.clear();
            cv.put(android.provider.MediaStore.Downloads.IS_PENDING, 0);
            cr.update(uri, cv, null, null);
            String shown = queryDisplayName(cr, uri, GPX_EXPORT_NAME);
            // 1.9.23：胶囊放短句，完整文件名用 Toast 展示（MediaStore 重名时可能自动追加序号）
            setStatus("已导出 GPX 到系统下载目录");
            Toast.makeText(this, "已保存为 Download/" + shown, Toast.LENGTH_LONG).show();
        } catch (Throwable t) {
            if (uri != null) {
                try {
                    getContentResolver().delete(uri, null, null);
                } catch (Throwable ignore) {
                    // 忽略清理失败
                }
            }
            setStatus("导出失败：" + exportError(t));
        }
    }

    private static String queryDisplayName(android.content.ContentResolver cr, Uri uri, String fallback) {
        android.database.Cursor c = null;
        try {
            c = cr.query(uri, new String[]{android.provider.OpenableColumns.DISPLAY_NAME}, null, null, null);
            if (c != null && c.moveToFirst()) {
                String s = c.getString(0);
                if (s != null && !s.isEmpty()) {
                    return s;
                }
            }
        } catch (Throwable ignore) {
            // 忽略
        } finally {
            if (c != null) {
                try {
                    c.close();
                } catch (Throwable ignore) {
                    // 忽略
                }
            }
        }
        return fallback;
    }

    private static String exportError(Throwable t) {
        String m = t.getMessage();
        return (m != null && !m.isEmpty()) ? m : t.getClass().getSimpleName();
    }

    private void importRouteFile() {
        try {
            Intent intent = new Intent(Intent.ACTION_GET_CONTENT);
            intent.setType("*/*");
            startActivityForResult(intent, REQ_IMPORT_GPX);
        } catch (Throwable t) {
            setStatus("无法打开文件选择器");
        }
    }

    private void handleImportResult(Intent data) {
        try {
            android.net.Uri uri = data.getData();
            if (uri == null) {
                return;
            }
            InputStream in = getContentResolver().openInputStream(uri);
            String text = GpxRoute.readAll(in);
            boolean[] truncated = new boolean[1];
            List<GpxRoute.Point> ps = GpxRoute.parse(text, truncated);
            if (ps.size() < 2) {
                setStatus("文件中没有解析到至少 2 个有效轨迹点");
                return;
            }
            routePoints.clear();
            for (GpxRoute.Point p : ps) {
                routePoints.add(new double[]{p.lat, p.lng});
            }
            routeGcj = false; // GPX/KML 按 WGS84 处理
            routeFromFile = true;
            invalidatePreview();
            saveRouteDraft(); // 1.9.22：GPX/KML 长轨迹也存草稿（写文件，最多 5000 点；1.9.24 加 file 标记）
            updateRouteInfo();
            closeSheet();
            setSegment(SEG_ROUTE);
            refreshRouteChips();
            setStatus("已导入 " + ps.size() + " 个轨迹点（WGS84）"
                    + (truncated[0] ? "；文件超过 5000 点，仅保留前 5000 点" : "")
                    + "，可开始路线模拟");
        } catch (Throwable t) {
            setStatus("导入失败：" + exportError(t));
        }
    }

    // ------------------------------------------------------------- 2.0 地图主屏

    /** 初始化整屏地图（复用 map.html / TileCache，home 模式：点地图或拖蓝点选注入位置） */
    private void setupMainMap() {
        webMap = (WebView) findViewById(R.id.webMainMap);
        WebSettings s = webMap.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setAllowFileAccess(true);
        s.setSupportZoom(false);
        s.setBuiltInZoomControls(false);
        s.setDisplayZoomControls(false);
        s.setLoadWithOverviewMode(true);
        s.setUseWideViewPort(true);
        s.setUserAgentString(TileCache.UA);
        webMap.addJavascriptInterface(new MainMapBridge(), "Android");
        webMap.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageFinished(WebView view, String url) {
                // 1.9.12：不再在第二次加载时直接 return。WebView 被系统回收重建后 JS 上下文已丢失，
                // 若跳过 init，地图会一片空白且所有 setMarkerAt/setCurrent 都变成空操作。
                // init 本身已做旧实例清理，重复调用是安全的。
                mapReady = true;
                double lat = parseDouble(etLat.getText().toString(), 39.9087);
                double lng = parseDouble(etLng.getText().toString(), 116.3975);
                int type = toCoordType(spCoord.getSelectedItemPosition());
                double[] w = Coord.toWgs84(lat, lng, type);
                mapGcj = MapLayers.layerIsGcjAt(MainActivity.this, w[0], w[1]);
                double[] d = mapGcj ? Coord.fromWgs84(w[0], w[1], Coord.GCJ02) : w;
                int layer = Prefs.getInt(MainActivity.this, Prefs.KEY_MAP_LAYER, 0);
                view.loadUrl(String.format(java.util.Locale.US, "javascript:init(%.6f,%.6f,'home',%d,%s,%s)",
                        d[0], d[1], layer,
                        MapLayers.jsString(MapLayers.layerSpecJson()),
                        MapLayers.jsString(Geo.polygonsJson())));
                // 1.9.25：WebView 重建后补发运行状态与地图可见区域留白
                view.evaluateJavascript("setRouteRunning(" + (mapRouteRunning ? "true" : "false") + ")", null);
                view.postDelayed(new Runnable() {
                    @Override
                    public void run() {
                        applyMapFitInsets();
                    }
                }, 150);
                // 1.9.20：如果当前就在「模拟路线」段（WebView 被回收重建也走这里），初始化完立刻切回路线编辑态并重画路线
                if (segIndex == SEG_ROUTE) {
                    view.loadUrl("javascript:setHomeRoute(true)");
                    syncMainMapRouteView();
                } else if (lastRunning && runModeRoute) {
                    // 1.9.21：WebView 重建时路线正在跑、人停在定位段 → 补画半透明虚线
                    showGhostRouteOnMap();
                }
            }

            /** 所有瓦片请求走本地缓存层（APK 内置离线包 → 文件缓存 → 联网） */
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                if (request == null || request.getUrl() == null) {
                    return null;
                }
                String u = request.getUrl().toString();
                if (!(u.startsWith("https://") || u.startsWith("http://"))) {
                    return null;
                }
                return TileCache.serve(MainActivity.this, u);
            }
        });
        webMap.loadUrl("file:///android_asset/map.html");

        // 1.9.19：缩放改用双指手势，右侧圆钮只保留 收藏 / 图层 / 实际位置
        btnLayer.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                String[] names = new String[MapLayers.LAYERS.length];
                for (int i = 0; i < names.length; i++) {
                    names[i] = MapLayers.LAYERS[i].name;
                }
                new AlertDialog.Builder(MainActivity.this)
                        .setTitle("选择地图图层")
                        .setItems(names, new DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(DialogInterface d, int which) {
                                applyMainLayer(which);
                            }
                        })
                        .show();
            }
        });

        // 1.9.11：手动改经纬度 / 粘贴坐标时，让地图图钉跟着走（原来只有点地图会动）
        android.text.TextWatcher coordWatcher = new android.text.TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int st, int c, int a) {
            }

            @Override
            public void onTextChanged(CharSequence s, int st, int b, int c) {
            }

            @Override
            public void afterTextChanged(android.text.Editable s) {
                if (!coordSync) {
                    pushMarkerFromInputs(false);
                }
            }
        };
        if (etLat != null) {
            etLat.addTextChangedListener(coordWatcher);
        }
        if (etLng != null) {
            etLng.addTextChangedListener(coordWatcher);
        }
    }

    /** 输入框坐标 → 地图图钉（center=true 时同时把视野移过去） */
    private void pushMarkerFromInputs(boolean center) {
        if (!mapReady || webMap == null || etLat == null || etLng == null) {
            return;
        }
        double la = parseDouble(etLat.getText().toString(), Double.NaN);
        double ln = parseDouble(etLng.getText().toString(), Double.NaN);
        if (Double.isNaN(la) || Double.isNaN(ln) || Math.abs(la) > 90 || Math.abs(ln) > 180) {
            return;
        }
        double[] w = Coord.toWgs84(la, ln, toCoordType(spCoord.getSelectedItemPosition()));
        double[] d = mapGcj ? Coord.fromWgs84(w[0], w[1], Coord.GCJ02) : w;
        selfPick++;
        if (center) {
            // 1.9.12：放图钉 + 视野归位合成一条 JS，并在布局稳定后由 JS 自己再补一次 setView
            webMap.loadUrl(String.format(java.util.Locale.US,
                    "javascript:focusPoint(%.6f,%.6f,0)", d[0], d[1]));
        } else {
            webMap.loadUrl(String.format(java.util.Locale.US,
                    "javascript:setMarkerAt(%.6f,%.6f)", d[0], d[1]));
        }
    }

    /** 主屏切图层：坐标系变化时把输入坐标与蓝点换算到新坐标系 */
    private void applyMainLayer(int which) {
        if (!mapReady || which < 0 || which >= MapLayers.LAYERS.length) {
            return;
        }
        double lat = parseDouble(etLat.getText().toString(), 39.9087);
        double lng = parseDouble(etLng.getText().toString(), 116.3975);
        int type = toCoordType(spCoord.getSelectedItemPosition());
        double[] w = Coord.toWgs84(lat, lng, type);
        boolean newGcj = MapLayers.LAYERS[which].subAt(w[0], w[1]).gcj();
        if (newGcj != mapGcj) {
            double[] d = newGcj ? Coord.fromWgs84(w[0], w[1], Coord.GCJ02) : w;
            etLat.setText(String.format(java.util.Locale.US, "%.6f", d[0]));
            etLng.setText(String.format(java.util.Locale.US, "%.6f", d[1]));
            spCoord.setSelection(newGcj ? 0 : 1);
            updateCoordHint();
            Prefs.saveLastInput(this, etLat.getText().toString(), etLng.getText().toString(),
                    etAlt.getText().toString(), spCoord.getSelectedItemPosition());
            webMap.loadUrl(String.format(java.util.Locale.US, "javascript:setMarkerAt(%.6f,%.6f)", d[0], d[1]));
        }
        mapGcj = newGcj;
        Prefs.saveInt(this, Prefs.KEY_MAP_LAYER, which);
        webMap.loadUrl("javascript:setLayer(" + which + ")");
        resetGeoState();
        refreshLocCard();
        reverseGeocode(false);
        syncMainMapRouteView(); // 1.9.20：图层坐标系可能变化，重画路线草稿或行驶路线
        scheduleOfflineCoverageCheck(700); // 1.9.22：换图层后瓦片源变了，重算离线覆盖
    }

    /** 智能图层跨境（JS onRegion）：坐标系变化时保持注入点不动，整体换算 */
    private void applyMainRegionGcj(boolean gcj) {
        if (!mapReady || gcj == mapGcj) {
            return;
        }
        double lat = parseDouble(etLat.getText().toString(), 39.9087);
        double lng = parseDouble(etLng.getText().toString(), 116.3975);
        int type = toCoordType(spCoord.getSelectedItemPosition());
        double[] w = Coord.toWgs84(lat, lng, type);
        double[] d = gcj ? Coord.fromWgs84(w[0], w[1], Coord.GCJ02) : w;
        etLat.setText(String.format(java.util.Locale.US, "%.6f", d[0]));
        etLng.setText(String.format(java.util.Locale.US, "%.6f", d[1]));
        spCoord.setSelection(gcj ? 0 : 1);
        updateCoordHint();
        mapGcj = gcj;
        webMap.loadUrl(String.format(java.util.Locale.US, "javascript:setMarkerAt(%.6f,%.6f)", d[0], d[1]));
        resetGeoState();
        refreshLocCard();
        reverseGeocode(false);
        syncMainMapRouteView(); // 1.9.20：坐标系变化，重画路线草稿或行驶路线
        scheduleOfflineCoverageCheck(700); // 1.9.22：国内/海外瓦片源切换后重算离线覆盖
    }

    /** 按缩放级别与纬度更新左下角比例尺（约 100 屏幕像素对应的距离） */
    private void updateScale(double zoom, double lat) {
        if (tvScale == null) {
            return;
        }
        double mpp = 156543.03392 * Math.cos(Math.toRadians(lat)) / Math.pow(2, zoom);
        double meters = mpp * 100;
        double pick = SCALE_STEPS[SCALE_STEPS.length - 1];
        for (double st : SCALE_STEPS) {
            if (st >= meters) {
                pick = st;
                break;
            }
        }
        tvScale.setText(pick >= 1000
                ? String.format(java.util.Locale.US, "%.1f km", pick / 1000.0)
                : String.format(java.util.Locale.US, "%d m", (int) pick));
    }

    /** 运行中在地图上画蓝色当前位置图标（带方向箭头），停止时隐藏 */
    private void updateRunningDot() {
        if (!mapReady || webMap == null) {
            return;
        }
        MockService.LocalBinder b = binder;
        if (b != null && b.isRunning()) {
            double la = b.getLatitude();
            double ln = b.getLongitude();
            if (Math.abs(la) > 1e-6 || Math.abs(ln) > 1e-6) {
                double[] g = mapGcj ? Coord.fromWgs84(la, ln, Coord.GCJ02) : new double[]{la, ln};
                webMap.loadUrl(String.format(java.util.Locale.US, "javascript:setCurrent(%.6f,%.6f)", g[0], g[1]));
            }
        } else {
            // 1.9.19：停止后只隐藏蓝点；已规划的预览路线保留在地图上，由 stopMock/换路线时显式清除
            webMap.loadUrl("javascript:hideCurrent()");
        }
    }

// ------------------------------------------------------------ 1.9.19 新界面逻辑

    /** 绑定新旧全部控件（只 findViewById，不设监听） */
    private void bindViews() {
        etLat = (EditText) findViewById(R.id.etLat);
        etLng = (EditText) findViewById(R.id.etLng);
        etAlt = (EditText) findViewById(R.id.etAlt);
        etAcc = (EditText) findViewById(R.id.etAcc);
        spCoord = (Spinner) findViewById(R.id.spCoord);
        spDecimals = (Spinner) findViewById(R.id.spDecimals);
        spRadius = (Spinner) findViewById(R.id.spRadius);
        spInterval = (Spinner) findViewById(R.id.spInterval);

        topOverlay = findViewById(R.id.topOverlay);
        fabCol = findViewById(R.id.fabCol);
        cardHost = findViewById(R.id.cardHost);
        cardLocate = findViewById(R.id.cardLocate);
        cardRoute = findViewById(R.id.cardRoute);
        statusCapsule = findViewById(R.id.statusCapsule);
        viewStatusDot = findViewById(R.id.viewStatusDot);
        tvCapsule = (TextView) findViewById(R.id.tvCapsule);
        searchPill = findViewById(R.id.searchPill);
        tvSearchHint = (TextView) findViewById(R.id.tvSearchHint);
        btnPasteTxt = (TextView) findViewById(R.id.btnPaste);
        segLocate = (TextView) findViewById(R.id.segLocate);
        segRoute = (TextView) findViewById(R.id.segRoute);
        btnFavFab = findViewById(R.id.btnFavFab);
        tvFavBadge = (TextView) findViewById(R.id.tvFavBadge);
        btnLayer = findViewById(R.id.btnLayer);
        btnRealLoc = findViewById(R.id.btnRealLoc);
        handleLocate = findViewById(R.id.handleLocate);
        handleRoute = findViewById(R.id.handleRoute);
        tvLocTitle = (TextView) findViewById(R.id.tvLocTitle);
        tvLocSub = (TextView) findViewById(R.id.tvLocSub);
        btnFav = findViewById(R.id.btnFav);
        ivFav = (ImageView) findViewById(R.id.ivFav);
        locateDetails = findViewById(R.id.locateDetails);
        chipCoord = (TextView) findViewById(R.id.chipCoord);
        chipAlt = (TextView) findViewById(R.id.chipAlt);
        chipAcc = (TextView) findViewById(R.id.chipAcc);
        chipFav = findViewById(R.id.chipFav);
        warnStrip = findViewById(R.id.warnStrip);
        tvWarn = (TextView) findViewById(R.id.tvWarn);
        btnWarnAction = (TextView) findViewById(R.id.btnWarnAction);
        btnManual = (TextView) findViewById(R.id.btnManual);
        btnPaste2 = (TextView) findViewById(R.id.btnPaste2);
        btnPrimary = (TextView) findViewById(R.id.btnPrimary);
        tvRouteTitle = (TextView) findViewById(R.id.tvRouteTitle);
        tvRouteSub = (TextView) findViewById(R.id.tvRouteSub);
        btnRouteMore = findViewById(R.id.btnRouteMore);
        routeDetails = findViewById(R.id.routeDetails);
        routeNodesBox = findViewById(R.id.routeNodesBox);
        chipRouteMode = (TextView) findViewById(R.id.chipRouteMode);
        chipRouteSnap = (TextView) findViewById(R.id.chipRouteSnap);
        chipRouteLoop = (TextView) findViewById(R.id.chipRouteLoop);
        chipRouteFolds = findViewById(R.id.chipRouteFolds);
        chipRouteAdd = (TextView) findViewById(R.id.chipRouteAdd);
        btnRouteViewLink = (TextView) findViewById(R.id.btnRouteViewLink);
        btnRouteFavLink = (TextView) findViewById(R.id.btnRouteFavLink);
        btnRouteUndo = (TextView) findViewById(R.id.btnRouteUndo);
        btnRouteClear = (TextView) findViewById(R.id.btnRouteClear);
        btnPrimaryRoute = (TextView) findViewById(R.id.btnPrimaryRoute);
        tabLocate = findViewById(R.id.tabLocate);
        tabLog = findViewById(R.id.tabLog);
        tabSettings = findViewById(R.id.tabSettings);
        ivTabLocate = (ImageView) findViewById(R.id.ivTabLocate);
        ivTabLog = (ImageView) findViewById(R.id.ivTabLog);
        ivTabSettings = (ImageView) findViewById(R.id.ivTabSettings);
        tvTabLocate = (TextView) findViewById(R.id.tvTabLocate);
        tvTabLog = (TextView) findViewById(R.id.tvTabLog);
        tvTabSettings = (TextView) findViewById(R.id.tvTabSettings);
        pageLog = findViewById(R.id.pageLog);
        pageSettings = findViewById(R.id.pageSettings);
        tvLogState = (TextView) findViewById(R.id.tvLogState);
        tvLogMode = (TextView) findViewById(R.id.tvLogMode);
        tvLogCoord = (TextView) findViewById(R.id.tvLogCoord);
        tvLogDetail = (TextView) findViewById(R.id.tvLogDetail);
        btnLogStop = (TextView) findViewById(R.id.btnLogStop);
        btnClearLog = (TextView) findViewById(R.id.btnClearLog);
        tvLogEmpty = (TextView) findViewById(R.id.tvLogEmpty);
        lvLogBox = (LinearLayout) findViewById(R.id.lvLogBox);
        tvAbout = (TextView) findViewById(R.id.tvAbout);
        tvToast = (TextView) findViewById(R.id.tvToast);
        tvOfflineCoverage = (TextView) findViewById(R.id.tvOfflineCoverage);
        sheetHost = findViewById(R.id.sheetHost);
        scrim = findViewById(R.id.scrim);
        sheetManual = findViewById(R.id.sheetManual);
        sheetSearch = findViewById(R.id.sheetSearch);
        sheetRouteMore = findViewById(R.id.sheetRouteMore);
        sheetFav = findViewById(R.id.sheetFav);
        btnManualClose = findViewById(R.id.btnManualClose);
        btnManualPaste = findViewById(R.id.btnManualPaste);
        btnManualOk = findViewById(R.id.btnManualOk);
        tvManualCrs = (TextView) findViewById(R.id.tvManualCrs);
        etSearch = (EditText) findViewById(R.id.etSearch);
        btnSearchCancel = findViewById(R.id.btnSearchCancel);
        chipClipboard = findViewById(R.id.chipClipboard);
        tvSearchStatus = (TextView) findViewById(R.id.tvSearchStatus);
        searchRecentBox = findViewById(R.id.searchRecentBox);
        searchResultsBox = findViewById(R.id.searchResultsBox);
        btnRouteMoreClose = findViewById(R.id.btnRouteMoreClose);
        tvFavTitle = (TextView) findViewById(R.id.tvFavTitle);
        btnFavClose = findViewById(R.id.btnFavClose);
    }

    /** 1.9.19 所有新交互入口（顶部搜索条/分段/胶囊、卡片心形/chips/主按钮、底部 3 tab、底部弹层） */
    private void setupNewUi() {
        searchPill.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openSheet(SHEET_SEARCH);
            }
        });
        btnPasteTxt.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                pasteCoordinate();
            }
        });
        btnPaste2.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                pasteCoordinate();
            }
        });
        segLocate.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                setSegment(SEG_LOCATE);
            }
        });
        segRoute.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                setSegment(SEG_ROUTE);
            }
        });
        statusCapsule.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                onCapsuleClick();
            }
        });
        btnFavFab.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openFavorites();
            }
        });
        btnRealLoc.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                locateRealMain();
            }
        });
        btnFav.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                toggleFavCurrent();
            }
        });
        btnFav.setOnLongClickListener(new View.OnLongClickListener() {
            @Override
            public boolean onLongClick(View v) {
                String rec = findFavRecord();
                if (rec != null) {
                    showFavActions(rec);
                } else {
                    showHint("先收藏才能改备注");
                }
                return true;
            }
        });
        chipCoord.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                copyCoord();
            }
        });
        View.OnClickListener manualClick = new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openManualSheet();
            }
        };
        chipAlt.setOnClickListener(manualClick);
        chipAcc.setOnClickListener(manualClick);
        btnManual.setOnClickListener(manualClick);
        btnPrimary.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                onPrimaryClick();
            }
        });
        btnPrimaryRoute.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                onPrimaryRouteClick();
            }
        });
        tvLocTitle.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (geoFailed) {
                    reverseGeocode(true);
                }
            }
        });
        tvLocSub.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (geoFailed) {
                    reverseGeocode(true);
                }
            }
        });
        btnWarnAction.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                onWarnAction();
            }
        });
        setupCardHandle(handleLocate, true);
        setupCardHandle(handleRoute, false);
        btnRouteMore.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openSheet(SHEET_ROUTE_MORE);
            }
        });
        btnRouteViewLink.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openPreview();
            }
        });
        btnRouteFavLink.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                saveRouteFavorite();
            }
        });
        btnRouteUndo.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                undoRoutePointOnMap();
            }
        });
        btnRouteClear.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                clearRoutePointsOnMap();
            }
        });
        chipRouteMode.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                pickRouteMode();
            }
        });
        chipRouteSnap.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                // 1.9.27：固定沿道路规划，不再切「直线连点」
                showHint("所有路线都按真实路网规划；高德 / OSRM 都失败时会提示原因并临时回退直线");
            }
        });
        chipRouteLoop.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                pickRouteLoop();
            }
        });
        chipRouteFolds.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                editFoldCount();
            }
        });
        chipRouteAdd.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                addCenterPointToRoute();
            }
        });
        View.OnClickListener closeClick = new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                closeSheet();
            }
        };
        scrim.setOnClickListener(closeClick);
        btnManualClose.setOnClickListener(closeClick);
        btnSearchCancel.setOnClickListener(closeClick);
        btnRouteMoreClose.setOnClickListener(closeClick);
        btnFavClose.setOnClickListener(closeClick);
        btnManualPaste.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                pasteToManualSheet();
            }
        });
        btnManualOk.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                commitManualInputs();
            }
        });
        chipClipboard.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                applyClipboardFromSearch();
            }
        });
        tabLocate.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                switchTab(TAB_LOCATE);
            }
        });
        tabLog.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                switchTab(TAB_LOG);
            }
        });
        tabSettings.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                switchTab(TAB_SETTINGS);
            }
        });
        etSearch.setOnEditorActionListener(new TextView.OnEditorActionListener() {
            @Override
            public boolean onEditorAction(TextView v, int actionId, android.view.KeyEvent event) {
                ui.removeCallbacks(searchDebounce);
                doSearch(etSearch.getText().toString());
                hideKeyboard();
                return true;
            }
        });
        etSearch.addTextChangedListener(new android.text.TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int a, int b, int c) {
            }

            @Override
            public void onTextChanged(CharSequence s, int a, int b, int c) {
            }

            @Override
            public void afterTextChanged(android.text.Editable s) {
                if (searchSuppress) {
                    return;
                }
                ui.removeCallbacks(searchDebounce);
                ui.postDelayed(searchDebounce, 450);
            }
        });
        btnClearLog.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                injectLogs.clear();
                logDirty = true;
                refreshLogPage();
                showHint("已清空注入记录");
            }
        });
        btnLogStop.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                stopMock();
            }
        });
        tvAbout.setText("定位模拟器 v" + UpdateManager.versionName(this) + " · "
                + (License.isActivated(this) ? "已激活" : "未激活"));

        setSegment(SEG_LOCATE);
        switchTab(TAB_LOCATE);
        updateFavEntry();
        updateCoordHint();
        refreshLocCard();
        refreshRouteChips();
        refreshWarn();
        refreshPrimary();
        refreshFavHeart();
        refreshLogPage();
        reverseGeocode(false);
    }

    // ---------------- 卡片折叠（把手点击切换，上下拖 16dp 收起/展开） ----------------

    private void setupCardHandle(final View handle, final boolean locateCard) {
        if (handle == null) {
            return;
        }
        handle.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                setCardCollapsed(locateCard, !(locateCard ? locCollapsed : routeCollapsed));
            }
        });
        handle.setOnTouchListener(new View.OnTouchListener() {
            float downY;
            float downX;
            boolean moved;

            @Override
            public boolean onTouch(View v, MotionEvent event) {
                switch (event.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        downY = event.getRawY();
                        downX = event.getRawX();
                        moved = false;
                        return false;
                    case MotionEvent.ACTION_MOVE:
                        if (!moved && Math.abs(event.getRawY() - downY) > dp(16)
                                && Math.abs(event.getRawY() - downY) > Math.abs(event.getRawX() - downX)) {
                            moved = true;
                            setCardCollapsed(locateCard, event.getRawY() < downY);
                        }
                        return moved;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        boolean was = moved;
                        moved = false;
                        return was;
                    default:
                        return false;
                }
            }
        });
    }

    private void setCardCollapsed(boolean locateCard, boolean collapsed) {
        if (locateCard) {
            locCollapsed = collapsed;
            if (locateDetails != null) {
                locateDetails.setVisibility(collapsed ? View.GONE : View.VISIBLE);
            }
        } else {
            routeCollapsed = collapsed;
            if (routeDetails != null) {
                routeDetails.setVisibility(collapsed ? View.GONE : View.VISIBLE);
            }
            if (btnRouteMore != null) {
                btnRouteMore.setVisibility(collapsed ? View.GONE : View.VISIBLE);
            }
        }
        // 1.9.25：卡片展开/收起后可见地图区域变了，重新下发留白并重排路线视野
        scheduleMapRefit();
    }

    /** 1.9.25：等布局稳定后重新计算地图留白；在路线段且未运行时把路线重新缩放到可见区域 */
    private void scheduleMapRefit() {
        if (!mapReady || webMap == null) {
            return;
        }
        webMap.postDelayed(new Runnable() {
            @Override
            public void run() {
                applyMapFitInsets();
                if (segIndex == SEG_ROUTE && !lastRunning
                        && (previewLats != null ? previewLats.length >= 2 : routePoints.size() >= 2)) {
                    webMap.loadUrl("javascript:(function(){try{fitRoute();}catch(e){}})()");
                }
            }
        }, 160);
    }

    // ---------------- 顶部三件套 / 分段 / 底部 tab ----------------

    private void setSegment(int seg) {
        int prev = segIndex;
        segIndex = seg == SEG_ROUTE ? SEG_ROUTE : SEG_LOCATE;
        boolean onL = segIndex == SEG_LOCATE;
        cardLocate.setVisibility(onL ? View.VISIBLE : View.GONE);
        cardRoute.setVisibility(onL ? View.GONE : View.VISIBLE);
        segLocate.setBackgroundResource(onL ? R.drawable.ui_bg_seg_on : 0);
        segRoute.setBackgroundResource(onL ? 0 : R.drawable.ui_bg_seg_on);
        segLocate.setTextColor(onL ? 0xFFFFFFFF : 0xFF475569);
        segRoute.setTextColor(onL ? 0xFF475569 : 0xFFFFFFFF);
        // 1.9.20：主屏地图跟着分段切换 —— 定位段=单点图钉；模拟路线段=隐藏图钉、直接点地图加途经点
        if (mapReady && webMap != null) {
            if (onL) {
                webMap.loadUrl("javascript:setHomeRoute(false)");
                if (prev == SEG_ROUTE) {
                    pushMarkerFromInputs(false); // 把单点图钉放回来
                }
                // 1.9.21：路线还在跑时，定位段地图上留半透明虚线路线（蓝点继续沿它移动）
                if (lastRunning && runModeRoute) {
                    showGhostRouteOnMap();
                }
            } else {
                webMap.loadUrl("javascript:setHomeRoute(true)");
                // 1.9.25：先按当前顶部三件套 / 底部卡片实际位置下发留白，再画线/缩放
                applyMapFitInsets();
                syncMainMapRouteView();
                // 1.9.20：切进路线段时把已有途经点/草稿缩到可见区域（避开顶部三件套和底部卡片）
                if (!lastRunning && (previewLats != null ? previewLats.length >= 2 : routePoints.size() >= 2)) {
                    webMap.postDelayed(new Runnable() {
                        @Override
                        public void run() {
                            applyMapFitInsets();
                            webMap.loadUrl("javascript:(function(){try{fitRoute();}catch(e){}})()");
                        }
                    }, 80);
                }
            }
        }
        refreshCapsule();
        refreshPrimary();
        if (!onL) {
            refreshRouteChips();
        }
    }

    private void switchTab(int idx) {
        tabIndex = idx;
        refreshTabBar();
        boolean home = idx == TAB_LOCATE;
        topOverlay.setVisibility(home ? View.VISIBLE : View.GONE);
        fabCol.setVisibility(home ? View.VISIBLE : View.GONE);
        cardHost.setVisibility(home ? View.VISIBLE : View.GONE);
        pageLog.setVisibility(idx == TAB_LOG ? View.VISIBLE : View.GONE);
        pageSettings.setVisibility(idx == TAB_SETTINGS ? View.VISIBLE : View.GONE);
        if (!home) {
            closeSheet();
        }
        if (idx == TAB_LOG) {
            refreshLogPage();
        }
        if (idx == TAB_SETTINGS) {
            updateOverlayButtonVisible();
            updateOfflineInfo();
            updateCoordHint();
        }
    }

    private void refreshTabBar() {
        int on = 0xFF2563EB;
        int off = 0xFF94A3B8;
        int c0 = tabIndex == TAB_LOCATE ? on : off;
        int c1 = tabIndex == TAB_LOG ? on : off;
        int c2 = tabIndex == TAB_SETTINGS ? on : off;
        ivTabLocate.setColorFilter(c0);
        ivTabLog.setColorFilter(c1);
        ivTabSettings.setColorFilter(c2);
        tvTabLocate.setTextColor(c0);
        tvTabLog.setTextColor(c1);
        tvTabSettings.setTextColor(c2);
    }

    private void onCapsuleClick() {
        if (lastRunning) {
            switchTab(TAB_LOG);
            return;
        }
        if (segIndex == SEG_ROUTE && tabIndex == TAB_LOCATE) {
            if (previewLats != null || routePoints.size() >= 2) {
                openPreview(); // 缩放看全程
            } else {
                showHint("直接点地图上的位置添加途经点，至少 2 个才能开始");
            }
            return;
        }
        if (tabIndex == TAB_LOCATE) {
            openSheet(SHEET_SEARCH);
        }
    }

    /** 底部弹层统一开关：manual / search / routeMore / fav */
    private void openSheet(int which) {
        sheetOpen = which;
        if (sheetHost == null) {
            return;
        }
        sheetHost.setVisibility(which == SHEET_NONE ? View.GONE : View.VISIBLE);
        sheetManual.setVisibility(which == SHEET_MANUAL ? View.VISIBLE : View.GONE);
        sheetSearch.setVisibility(which == SHEET_SEARCH ? View.VISIBLE : View.GONE);
        sheetRouteMore.setVisibility(which == SHEET_ROUTE_MORE ? View.VISIBLE : View.GONE);
        sheetFav.setVisibility(which == SHEET_FAV ? View.VISIBLE : View.GONE);
        if (which == SHEET_MANUAL) {
            refreshManualSheet();
        } else if (which == SHEET_SEARCH) {
            openSearchSheet();
        } else if (which == SHEET_FAV) {
            favTab = FAV_TAB_POINTS;
            filtered = "";
            refreshFavList();
            updateFavEntry();
        } else if (which == SHEET_ROUTE_MORE) {
            updateRouteInfo();
            updateRouteCacheInfo();
        }
    }

    private void closeSheet() {
        sheetOpen = SHEET_NONE;
        if (sheetHost != null) {
            sheetHost.setVisibility(View.GONE);
        }
        hideKeyboard();
    }

    private void hideKeyboard() {
        try {
            android.view.inputmethod.InputMethodManager imm =
                    (android.view.inputmethod.InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
            if (imm != null) {
                View f = getCurrentFocus();
                if (f != null) {
                    imm.hideSoftInputFromWindow(f.getWindowToken(), 0);
                }
                if (etSearch != null) {
                    imm.hideSoftInputFromWindow(etSearch.getWindowToken(), 0);
                    etSearch.clearFocus();
                }
            }
        } catch (Throwable ignore) {
        }
    }

    // ---------------- 状态胶囊 / 轻提示 / 主按钮 ----------------

    private final Runnable capsuleRevert = new Runnable() {
        @Override
        public void run() {
            refreshCapsule();
        }
    };

    private final Runnable hideHintRunnable = new Runnable() {
        @Override
        public void run() {
            if (tvToast != null) {
                tvToast.setVisibility(View.GONE);
            }
        }
    };

    /** 胶囊瞬时文案：显示 3 秒后自动回到当前状态的默认文案 */
    private void flashStatus(String text, boolean warn) {
        if (TextUtils.isEmpty(text)) {
            return;
        }
        if (android.os.Looper.myLooper() != android.os.Looper.getMainLooper()) {
            final String t = text;
            final boolean w = warn;
            ui.post(new Runnable() {
                @Override
                public void run() {
                    flashStatus(t, w);
                }
            });
            return;
        }
        flashText = text;
        flashAt = System.currentTimeMillis();
        flashWarn = warn;
        refreshCapsule();
        ui.removeCallbacks(capsuleRevert);
        ui.postDelayed(capsuleRevert, 3100);
    }

    /** 屏幕下方半透明轻提示（Toast 风格，可连续覆盖） */
    private void showHint(final String text) {
        if (TextUtils.isEmpty(text)) {
            return;
        }
        if (android.os.Looper.myLooper() != android.os.Looper.getMainLooper()) {
            ui.post(new Runnable() {
                @Override
                public void run() {
                    showHint(text);
                }
            });
            return;
        }
        if (tvToast == null) {
            return;
        }
        tvToast.setText(text);
        tvToast.setVisibility(View.VISIBLE);
        tvToast.setAlpha(0f);
        tvToast.animate().alpha(1f).setDuration(140).start();
        ui.removeCallbacks(hideHintRunnable);
        ui.postDelayed(hideHintRunnable, 2200);
    }

    private void refreshCapsule() {
        if (tvCapsule == null || viewStatusDot == null) {
            return;
        }
        int dot;
        String text;
        int color;
        boolean flashOn = !TextUtils.isEmpty(flashText) && (System.currentTimeMillis() - flashAt) < 3000;
        if (lastRunning && lastState != null) {
            dot = R.drawable.ui_bg_dot_green;
            color = 0xFF047857;
            if (lastState.mode == MockState.MODE_ROUTE) {
                text = String.format(java.util.Locale.US, "运行中 · %d%% · 剩余 %s",
                        lastState.progress, MockState.formatMeters(lastState.remainingMeters));
            } else {
                text = String.format(java.util.Locale.US, "运行中 · 注入 %.6f, %.6f", lastState.lat, lastState.lng);
            }
        } else if (flashOn) {
            dot = flashWarn ? R.drawable.ui_bg_dot_orange : R.drawable.ui_bg_dot_blue;
            color = flashWarn ? 0xFFB45309 : 0xFF1D4ED8;
            text = flashText;
        } else if (segIndex == SEG_ROUTE) {
            color = 0xFF1D4ED8;
            dot = R.drawable.ui_bg_dot_blue;
            if (previewLats != null && previewLngs != null && previewLats.length >= 2) {
                double km = polylineLength(previewLats, previewLngs) / 1000.0;
                double sp = parseDouble(etSpeed.getText().toString(), 40);
                if (sp <= 0) {
                    sp = 40;
                }
                long mins = Math.max(1, Math.round(km / sp * 60.0));
                text = String.format(java.util.Locale.US, "已规划 · %.1f km · 约 %d 分钟", km, mins);
            } else if (routePoints.size() >= 2) {
                text = "已选路线 · " + routePoints.size() + " 个点";
            } else if (routePoints.size() == 1) {
                dot = R.drawable.ui_bg_dot_orange;
                color = 0xFFB45309;
                text = "路线需至少 2 个点 · 再点地图加点";
            } else {
                dot = R.drawable.ui_bg_dot_gray;
                color = 0xFF475569;
                text = "未设置路线 · 直接点地图加途经点";
            }
        } else {
            double lat = parseDouble(etLat == null ? "" : etLat.getText().toString(), Double.NaN);
            double lng = parseDouble(etLng == null ? "" : etLng.getText().toString(), Double.NaN);
            if (!Double.isNaN(lat) && !Double.isNaN(lng) && Math.abs(lat) <= 90 && Math.abs(lng) <= 180) {
                dot = R.drawable.ui_bg_dot_blue;
                color = 0xFF1D4ED8;
                text = String.format(java.util.Locale.US, "已选点 · %.6f, %.6f", lat, lng);
            } else {
                dot = R.drawable.ui_bg_dot_gray;
                color = 0xFF475569;
                text = "就绪 · 点地图或搜索选点";
            }
        }
        tvCapsule.setText(text);
        tvCapsule.setTextColor(color);
        viewStatusDot.setBackgroundResource(dot);
    }

    private String geoKeyFor(double lat, double lng) {
        return String.format(java.util.Locale.US, "%.6f,%.6f@%d", lat, lng, spCoord.getSelectedItemPosition());
    }

    private static String coordsText(double lat, double lng) {
        return String.format(java.util.Locale.US, "%.6f, %.6f", lat, lng);
    }

    private String fmtNum(String s, String def) {
        try {
            double v = Double.parseDouble(s.trim());
            if (v == Math.rint(v)) {
                return String.valueOf((long) v);
            }
            return String.format(java.util.Locale.US, "%.1f", v);
        } catch (Throwable t) {
            return def;
        }
    }

    private static String fmtElapsed(long ms) {
        long sec = Math.max(0, ms / 1000);
        return String.format(java.util.Locale.US, "%02d:%02d:%02d", sec / 3600, (sec / 60) % 60, sec % 60);
    }

    private String intervalText() {
        int i = spInterval == null ? 2 : spInterval.getSelectedItemPosition();
        if (i < 0 || i >= intervalValues.length) {
            i = 2;
        }
        long ms = intervalValues[i];
        return ms >= 1000 ? String.format(java.util.Locale.US, "%d s/次", ms / 1000)
                : String.format(java.util.Locale.US, "%d ms/次", ms);
    }

    /** 选点卡片：标题（地名/状态）、副标题（地址或运行计时）、chips、心形 */
    private void refreshLocCard() {
        if (tvLocTitle == null) {
            return;
        }
        double lat = parseDouble(etLat.getText().toString(), Double.NaN);
        double lng = parseDouble(etLng.getText().toString(), Double.NaN);
        boolean valid = !Double.isNaN(lat) && !Double.isNaN(lng) && Math.abs(lat) <= 90 && Math.abs(lng) <= 180;
        if (valid) {
            String key = geoKeyFor(lat, lng);
            String title;
            if (key.equals(geoKey) && !TextUtils.isEmpty(geoTitle)) {
                title = geoTitle;
            } else if (geoLoading && key.equals(geoKey)) {
                title = "地名解析中…";
            } else if (geoFailed && key.equals(geoKey)) {
                title = "未解析地名 · 点击重试";
            } else {
                title = "已选位置";
            }
            tvLocTitle.setText(title);
            if (lastRunning && lastState != null) {
                tvLocSub.setText("● 运行中 " + fmtElapsed(System.currentTimeMillis() - runStartWall) + " · " + intervalText());
                tvLocSub.setTextColor(0xFF059669);
            } else {
                tvLocSub.setTextColor(0xFF64748B);
                boolean hasAddr = key.equals(geoKey) && !TextUtils.isEmpty(geoSub);
                tvLocSub.setText(hasAddr ? geoSub : coordsText(lat, lng));
            }
            chipCoord.setText(coordsText(lat, lng));
        } else {
            tvLocTitle.setText("选择位置");
            tvLocSub.setTextColor(0xFF64748B);
            tvLocSub.setText("点地图、搜索或粘贴坐标");
            chipCoord.setText("—");
        }
        chipAlt.setText("海拔 " + fmtNum(etAlt.getText().toString(), "30") + " m");
        chipAcc.setText("精度 " + fmtNum(etAcc.getText().toString(), "1") + " m");
        refreshFavHeart();
    }

    /** 主按钮：定位卡「开始定位 / 停止并恢复真实定位」+ 路线卡「开始路线模拟 / 停止」 */
    private void refreshPrimary() {
        if (btnPrimary == null) {
            return;
        }
        double lat = parseDouble(etLat.getText().toString(), Double.NaN);
        double lng = parseDouble(etLng.getText().toString(), Double.NaN);
        boolean valid = !Double.isNaN(lat) && !Double.isNaN(lng) && Math.abs(lat) <= 90 && Math.abs(lng) <= 180;
        if (lastRunning) {
            btnPrimary.setBackgroundResource(R.drawable.ui_bg_btn_danger);
            btnPrimary.setText("■ 停止并恢复真实定位");
            btnPrimary.setTextColor(0xFFFFFFFF);
            btnPrimary.setEnabled(true);
        } else if (valid) {
            btnPrimary.setBackgroundResource(R.drawable.ui_bg_btn_primary);
            btnPrimary.setText("▶ 开始定位");
            btnPrimary.setTextColor(0xFFFFFFFF);
            btnPrimary.setEnabled(true);
        } else {
            btnPrimary.setBackgroundResource(R.drawable.ui_bg_btn_primary);
            btnPrimary.setText("▶ 开始定位");
            btnPrimary.setTextColor(0xFF94A3B8);
            btnPrimary.setEnabled(false);
        }
        if (btnPrimaryRoute != null) {
            int rn = routePoints.size();
            if (lastRunning && runModeRoute) {
                btnPrimaryRoute.setBackgroundResource(R.drawable.ui_bg_btn_danger);
                btnPrimaryRoute.setText("■ 停止并恢复真实定位");
                btnPrimaryRoute.setTextColor(0xFFFFFFFF);
            } else if (rn >= 2) {
                btnPrimaryRoute.setBackgroundResource(R.drawable.ui_bg_btn_primary);
                btnPrimaryRoute.setText("▶ 开始路线模拟");
                btnPrimaryRoute.setTextColor(0xFFFFFFFF);
            } else {
                // 1.9.21：不足 2 个点时别用蓝色主按钮（点了没反应容易懵），换成灰色提示态并直接写清还差几个
                btnPrimaryRoute.setBackgroundResource(R.drawable.ui_bg_chip_slate);
                btnPrimaryRoute.setText(rn == 1 ? "还差 1 个途经点 · 再点一下地图" : "点地图加途经点（至少 2 个）");
                btnPrimaryRoute.setTextColor(0xFF64748B);
            }
            btnPrimaryRoute.setEnabled(true);
        }
    }

    private void onPrimaryClick() {
        if (lastRunning) {
            stopMock();
        } else {
            requestThenStart();
        }
    }

    private void onPrimaryRouteClick() {
        if (lastRunning && runModeRoute) {
            stopMock();
        } else {
            requestThenStartRoute();
        }
    }

    // ---------------- 路线卡片 chips ----------------

    private TextView makeChip(String text, int bgRes, int textColor) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(12f);
        tv.setTypeface(null, android.graphics.Typeface.BOLD);
        tv.setTextColor(textColor);
        tv.setBackgroundResource(bgRes);
        tv.setGravity(android.view.Gravity.CENTER);
        tv.setSingleLine(true);
        tv.setPadding(dp(10), 0, dp(10), 0);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, dp(28));
        lp.setMarginEnd(dp(6));
        tv.setLayoutParams(lp);
        return tv;
    }

    /** 路线卡片：节点 chips（动态）+ 参数 chips + 两个文字链接 + 主按钮 + 胶囊 */
    private void refreshRouteChips() {
        if (routeNodesBox == null || chipRouteMode == null) {
            return;
        }
        LinearLayout nodes = (LinearLayout) routeNodesBox;
        nodes.removeAllViews();
        int n = routePoints.size();
        String[] nums = {"①", "②", "③", "④", "⑤", "⑥", "⑦", "⑧"};
        if (n == 0) {
            // 1.9.20：不再有「去地图选途经点」的跳转，提示直接在主屏地图上点
            TextView c = makeChip("点地图加途经点（至少 2 个）", R.drawable.ui_bg_chip_blue, 0xFF1D4ED8);
            c.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    showHint("直接点地图上的位置添加途经点；点「＋ 加点」可把地图中心加进去");
                }
            });
            nodes.addView(c);
        } else if (routeFromFile && n > 8) {
            // 1.9.22：GPX/KML 长轨迹不逐个列前 6 个点（它们几乎重合），只给起、终和总点数
            // 1.9.24：手动加超过 8 个点仍可逐个滚动查看前 6 个 + 总点数
            double[] p0 = routePoints.get(0), p1 = routePoints.get(n - 1);
            nodes.addView(makeChip("起 " + String.format(java.util.Locale.US, "%.3f,%.3f", p0[0], p0[1]),
                    R.drawable.ui_bg_chip_blue, 0xFF1D4ED8));
            nodes.addView(makeChip("终 " + String.format(java.util.Locale.US, "%.3f,%.3f", p1[0], p1[1]),
                    R.drawable.ui_bg_chip_green, 0xFF059669));
            // 总点数已经写在顶部胶囊「已选路线 · N 个点」里，这里不再多放一个 chip（3 个会被裁掉）
        } else {
            int show = Math.min(n, 6);
            for (int i = 0; i < show; i++) {
                double[] p = routePoints.get(i);
                String role = i == 0 ? "起点" : (i == n - 1 ? "终点" : "途经");
                String num = i < nums.length ? nums[i] : String.valueOf(i + 1);
                String txt = num + " " + role + " " + String.format(java.util.Locale.US, "%.3f,%.3f", p[0], p[1]);
                int bg = i == 0 ? R.drawable.ui_bg_chip_blue
                        : (i == n - 1 ? R.drawable.ui_bg_chip_green : R.drawable.ui_bg_chip_slate);
                int col = i == 0 ? 0xFF1D4ED8 : (i == n - 1 ? 0xFF059669 : 0xFF475569);
                // 1.9.20：节点 chip 只做展示（1.9.24 起圆点不可拖，误点用「撤销」，重来用「清空」）
                nodes.addView(makeChip(txt, bg, col));
            }
            if (n > show) {
                nodes.addView(makeChip("… 共 " + n + " 点", R.drawable.ui_bg_chip_slate, 0xFF475569));
            }
        }

        int mode = spRouteMode == null ? 0 : spRouteMode.getSelectedItemPosition();
        String speed = etSpeed == null ? "40" : etSpeed.getText().toString().trim();
        if (speed.isEmpty()) {
            speed = "40";
        }
        chipRouteMode.setText(ROUTE_MODE_NAMES[Math.max(0, Math.min(2, mode))] + " · " + speed + " km/h");

        boolean longTrack = routeFromFile && n > 8;
        // 1.9.27：所有路线固定沿道路规划（含导入长轨迹），不再出现「轨迹原样」旁路
        chipRouteSnap.setText("✓ 沿道路");
        chipRouteSnap.setBackgroundResource(R.drawable.ui_bg_chip_blue);
        chipRouteSnap.setTextColor(0xFF1D4ED8);
        if (tvRouteSub != null) {
            tvRouteSub.setText(longTrack ? "长轨迹沿道路规划 · 自动抽稀关键点"
                    : "去程/回程分别沿道路规划 · 不逆行");
        }

        int loop = spRouteLoop == null ? 0 : spRouteLoop.getSelectedItemPosition();
        if (loop == MockService.LOOP_PINGPONG) {
            chipRouteLoop.setText("往返 ⇄");
            if (chipRouteFolds != null) {
                chipRouteFolds.setVisibility(View.VISIBLE);
                ((TextView) chipRouteFolds).setText("往返 " + readFoldCount() + " 趟");
            }
        } else if (loop == MockService.LOOP_ONCE) {
            chipRouteLoop.setText("单次 →");
            if (chipRouteFolds != null) {
                chipRouteFolds.setVisibility(View.GONE);
            }
        } else {
            chipRouteLoop.setText("循环 ⇄");
            if (chipRouteFolds != null) {
                chipRouteFolds.setVisibility(View.GONE);
            }
        }

        boolean hasPreview = previewLats != null && previewLats.length >= 2;
        if (btnRouteViewLink != null) {
            btnRouteViewLink.setText("看全程 ⤢");
            btnRouteViewLink.setTextColor((hasPreview || n >= 2) ? 0xFF2563EB : 0xFF94A3B8);
        }
        if (btnRouteFavLink != null) {
            btnRouteFavLink.setText("收藏路线");
            btnRouteFavLink.setTextColor(n >= 2 ? 0xFF2563EB : 0xFF94A3B8);
        }
        if (btnRouteUndo != null) {
            btnRouteUndo.setText("↶ 撤销");
            btnRouteUndo.setTextColor((n > 0 || hasPreview) ? 0xFF475569 : 0xFF94A3B8);
        }
        if (btnRouteClear != null) {
            btnRouteClear.setText("清空");
            btnRouteClear.setTextColor((n > 0 || hasPreview) ? 0xFF475569 : 0xFF94A3B8);
        }
        refreshPrimary();
        refreshCapsule();
    }

    private void pickRouteMode() {
        if (spRouteMode == null) {
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("出行方式（影响规划与默认速度）")
                .setSingleChoiceItems(ROUTE_MODE_NAMES, spRouteMode.getSelectedItemPosition(),
                        new DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(DialogInterface d, int which) {
                                spRouteMode.setSelection(which);
                                d.dismiss();
                                refreshRouteChips();
                            }
                        })
                .show();
    }

    private void pickRouteLoop() {
        if (spRouteLoop == null) {
            return;
        }
        String[] items = {"循环（走到终点后回起点继续）", "往返（折返 N 次）", "单次（到终点停）"};
        new AlertDialog.Builder(this)
                .setTitle("循环方式")
                .setSingleChoiceItems(items, spRouteLoop.getSelectedItemPosition(),
                        new DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(DialogInterface d, int which) {
                                spRouteLoop.setSelection(which);
                                d.dismiss();
                                updateLoopUi(which);
                                refreshRouteChips();
                            }
                        })
                .show();
    }

    private void editFoldCount() {
        final EditText et = new EditText(this);
        et.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        et.setText(String.valueOf(readFoldCount()));
        et.setSelection(et.getText().length());
        new AlertDialog.Builder(this)
                .setTitle("往返趟数（1–999）")
                .setView(et)
                .setPositiveButton("确定", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        try {
                            int v = Integer.parseInt(et.getText().toString().trim());
                            v = Math.max(1, Math.min(999, v));
                            EditText fc = (EditText) findViewById(R.id.etLoopCount);
                            if (fc != null) {
                                fc.setText(String.valueOf(v));
                            }
                        } catch (Throwable ignore) {
                        }
                        updateLoopUi(spRouteLoop == null ? 0 : spRouteLoop.getSelectedItemPosition());
                        refreshRouteChips();
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    // ---------------- 手动输入 / 剪贴板 / 复制坐标 ----------------

    private void openManualSheet() {
        openSheet(SHEET_MANUAL);
    }

    private void refreshManualSheet() {
        updateCoordHint();
    }

    /** 手动输入弹层里的「粘贴」：把剪贴板坐标填到四个输入框（经纬度），点「确定」才生效 */
    private void pasteToManualSheet() {
        double[] ll = parseCoordPair(readClipboardText());
        if (ll == null) {
            showHint("剪贴板里没有可识别的坐标");
            return;
        }
        coordSync = true;
        etLat.setText(String.format(java.util.Locale.US, "%.6f", ll[0]));
        etLng.setText(String.format(java.util.Locale.US, "%.6f", ll[1]));
        coordSync = false;
        showHint(String.format(java.util.Locale.US, "已粘贴：%.6f, %.6f", ll[0], ll[1]));
    }

    private void commitManualInputs() {
        if (!readInputs()) {
            return;
        }
        closeSheet();
        resetGeoState();
        if (segIndex != SEG_LOCATE) {
            setSegment(SEG_LOCATE);
        }
        refreshLocCard();
        reverseGeocode(false);
        if (mapReady && webMap != null) {
            pushMarkerFromInputs(true);
        }
        if (lastRunning && binder != null) {
            doStart();
        } else {
            flashStatus(String.format(java.util.Locale.US, "已应用 %.6f, %.6f",
                    parseDouble(etLat.getText().toString(), 0), parseDouble(etLng.getText().toString(), 0)), false);
        }
    }

    private void copyCoord() {
        double lat = parseDouble(etLat.getText().toString(), Double.NaN);
        double lng = parseDouble(etLng.getText().toString(), Double.NaN);
        if (Double.isNaN(lat) || Double.isNaN(lng)) {
            showHint("还没有选点");
            return;
        }
        String text = String.format(java.util.Locale.US, "%.6f, %.6f", lat, lng);
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText("coord", text));
            }
            setStatus("已复制坐标：" + text);
        } catch (Throwable t) {
            showHint("复制失败");
        }
    }

    // ---------------- 警告条：未选模拟位置应用 / 未授定位权限 ----------------

    /** AppOps MOCK_LOCATION 是否已授予本应用（即开发者选项里已选中本应用）。无法判断时返回 true，避免误报 */
    private boolean isMockAppSelected() {
        if (Build.VERSION.SDK_INT < 23) {
            return true;
        }
        try {
            android.app.AppOpsManager ao = (android.app.AppOpsManager) getSystemService(Context.APP_OPS_SERVICE);
            if (ao == null) {
                return true;
            }
            int mode;
            if (Build.VERSION.SDK_INT >= 29) {
                mode = ao.unsafeCheckOpNoThrow(android.app.AppOpsManager.OPSTR_MOCK_LOCATION,
                        android.os.Process.myUid(), getPackageName());
            } else {
                mode = ao.checkOpNoThrow(android.app.AppOpsManager.OPSTR_MOCK_LOCATION,
                        android.os.Process.myUid(), getPackageName());
            }
            return mode == android.app.AppOpsManager.MODE_ALLOWED;
        } catch (Throwable t) {
            return true;
        }
    }

    private boolean hasLocationPermission() {
        return Build.VERSION.SDK_INT < 23
                || checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }

    private void refreshWarn() {
        if (warnStrip == null) {
            return;
        }
        if (!isMockAppSelected()) {
            warnType = 1;
            warnStrip.setVisibility(View.VISIBLE);
            tvWarn.setText("未选中本应用为「模拟位置信息应用」，模拟不会生效");
            btnWarnAction.setText("去开启");
        } else if (!hasLocationPermission()) {
            warnType = 2;
            warnStrip.setVisibility(View.VISIBLE);
            tvWarn.setText("未授予定位权限，模拟与获取实际位置都需要它");
            btnWarnAction.setText("去授权");
        } else {
            warnType = 0;
            warnStrip.setVisibility(View.GONE);
        }
    }

    private void onWarnAction() {
        if (warnType == 1) {
            openDeveloperSettings();
        } else if (warnType == 2) {
            requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION}, REQ_PERM_GRANT);
        }
    }

    // ---------------- 实测与日志页 ----------------

    private void addInjectLog(MockState s) {
        String t = new java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US)
                .format(new java.util.Date(s.updatedAt > 0 ? s.updatedAt : System.currentTimeMillis()));
        String mode = s.mode == MockState.MODE_ROUTE
                ? String.format(java.util.Locale.US, "路线 %d%%", s.progress) : "定点";
        String core = String.format(java.util.Locale.US, "%s  %.6f, %.6f", mode, s.lat, s.lng);
        if (!injectLogs.isEmpty() && injectLogs.get(0).endsWith(core)) {
            return;
        }
        injectLogs.add(0, t + "  " + core);
        while (injectLogs.size() > 50) {
            injectLogs.remove(injectLogs.size() - 1);
        }
        logDirty = true;
    }

    private void refreshLogPage() {
        if (tvLogState == null) {
            return;
        }
        if (lastState != null && lastState.running) {
            tvLogState.setText("当前状态：运行中");
            tvLogState.setTextColor(0xFF059669);
            boolean route = lastState.mode == MockState.MODE_ROUTE;
            tvLogMode.setText("模式：" + (route ? "路线模拟" : "定点模拟")
                    + (route ? String.format(java.util.Locale.US, " · 速度 %.0f km/h", lastState.speedMps * 3.6)
                    : " · 保持坐标（" + intervalText() + "）"));
            tvLogCoord.setText(String.format(java.util.Locale.US, "注入坐标（WGS84 注入值）：%.6f, %.6f",
                    lastState.lat, lastState.lng));
            String extra;
            if (route) {
                extra = String.format(java.util.Locale.US, "进度 %d%% · 剩余 %s", lastState.progress,
                        MockState.formatMeters(lastState.remainingMeters));
                if (lastState.etaSeconds >= 0) {
                    extra = extra + " · 预计剩余 " + MockState.formatEta(lastState.etaSeconds);
                }
            } else {
                extra = "已运行：" + fmtElapsed(System.currentTimeMillis() - runStartWall);
            }
            tvLogDetail.setText(extra);
            btnLogStop.setVisibility(View.VISIBLE);
        } else {
            tvLogState.setText("当前状态：未运行（真实定位）");
            tvLogState.setTextColor(0xFF0F172A);
            tvLogMode.setText("模式：—");
            tvLogCoord.setText("注入坐标（WGS84 注入值）：—");
            tvLogDetail.setText("进度 / 剩余 / 速度：—");
            btnLogStop.setVisibility(View.GONE);
        }
        if (logDirty && lvLogBox != null) {
            logDirty = false;
            lvLogBox.removeAllViews();
            if (tvLogEmpty != null) {
                tvLogEmpty.setVisibility(injectLogs.isEmpty() ? View.VISIBLE : View.GONE);
            }
            for (int i = 0; i < injectLogs.size(); i++) {
                TextView row = new TextView(this);
                row.setText(injectLogs.get(i));
                row.setTextSize(12f);
                row.setTextColor(0xFF334155);
                row.setPadding(dp(2), dp(7), dp(2), dp(7));
                row.setSingleLine(true);
                lvLogBox.addView(row);
            }
        }
    }

    // ---------------- 逆地理编码（地名 · 地址） ----------------

    private void resetGeoState() {
        geoKey = "";
        geoTitle = "";
        geoSub = "";
        geoFailed = false;
        geoLoading = false;
        geoSeq++;
    }

    /** 坐标 → 高德逆地理（GCJ-02）。异步线程请求，结果回到主线程刷新选点卡标题与副标题 */
    private void reverseGeocode(final boolean force) {
        if (etLat == null || etLng == null) {
            return;
        }
        double lat = parseDouble(etLat.getText().toString(), Double.NaN);
        double lng = parseDouble(etLng.getText().toString(), Double.NaN);
        if (Double.isNaN(lat) || Double.isNaN(lng) || Math.abs(lat) > 90 || Math.abs(lng) > 180) {
            return;
        }
        final String key = geoKeyFor(lat, lng);
        if (!force && key.equals(geoKey) && (geoLoading || (!TextUtils.isEmpty(geoSub) && !geoFailed))) {
            return;
        }
        geoKey = key;
        geoLoading = true;
        geoFailed = false;
        geoTitle = "";
        geoSub = "";
        refreshLocCard();
        final String ak = amapKey();
        if (ak == null || ak.isEmpty()) {
            geoLoading = false;
            geoFailed = true;
            refreshLocCard();
            return;
        }
        final int type = toCoordType(spCoord.getSelectedItemPosition());
        final double[] wgs = Coord.toWgs84(lat, lng, type);
        final double[] gcj = Coord.fromWgs84(wgs[0], wgs[1], Coord.GCJ02);
        final int seq = ++geoSeq;
        new Thread(new Runnable() {
            @Override
            public void run() {
                String title = null;
                String addr = null;
                try {
                    GeoSearch.Place p = GeoSearch.regeo(ak, gcj[0], gcj[1]);
                    title = p.title;
                    addr = p.addr;
                } catch (Throwable t) {
                    title = null;
                }
                final String ft = title;
                final String fa = addr;
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        if (seq != geoSeq) {
                            return;
                        }
                        geoLoading = false;
                        if (!TextUtils.isEmpty(ft)) {
                            geoTitle = ft;
                            geoSub = fa == null ? "" : fa;
                            geoFailed = false;
                        } else {
                            geoTitle = "";
                            geoSub = "";
                            geoFailed = true;
                        }
                        refreshLocCard();
                    }
                });
            }
        }, "regeo").start();
    }

    // ---------------- 搜索弹层（坐标识别 / 最近搜索 / 高德 POI 提示） ----------------

    private void openSearchSheet() {
        searchSeq++;
        searchSuppress = true;
        etSearch.setText("");
        searchSuppress = false;
        searchResultsBox.setVisibility(View.GONE);
        tvSearchStatus.setText("输入地名搜索，或贴入「纬度, 经度」直接选点");
        updateClipboardChip();
        showRecentSearches();
        etSearch.requestFocus();
        etSearch.postDelayed(new Runnable() {
            @Override
            public void run() {
                try {
                    android.view.inputmethod.InputMethodManager imm =
                            (android.view.inputmethod.InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
                    if (imm != null) {
                        imm.showSoftInput(etSearch, 0);
                    }
                } catch (Throwable ignore) {
                }
            }
        }, 220);
    }

    private void updateClipboardChip() {
        String text = readClipboardText();
        clipboardCoord = parseCoordPair(text);
        if (chipClipboard instanceof TextView) {
            TextView chip = (TextView) chipClipboard;
            if (clipboardCoord != null) {
                chip.setText(String.format(java.util.Locale.US, "剪贴板坐标：%.4f, %.4f · 点此直接选点",
                        clipboardCoord[0], clipboardCoord[1]));
            } else {
                chip.setText("剪贴板里没有坐标");
            }
        }
    }

    /** 搜索弹层的「剪贴板坐标」chip：按当前输入坐标系解释并直接选点 */
    private void applyClipboardFromSearch() {
        if (clipboardCoord == null) {
            updateClipboardChip();
            if (clipboardCoord == null) {
                tvSearchStatus.setText("剪贴板里没有可识别的「纬度, 经度」");
                return;
            }
        }
        final double la = clipboardCoord[0];
        final double ln = clipboardCoord[1];
        applySearchCoord(la, ln, "坐标", "");
    }

    /** 线路搜索：坐标直搜 → 否则走高德 inputtips（450ms 防抖由 EtSearch watcher 触发） */
    private void doSearch(final String raw) {
        final String q = raw == null ? "" : raw.trim();
        final LinearLayout box = (LinearLayout) searchResultsBox;
        if (q.isEmpty()) {
            searchSeq++;
            box.removeAllViews();
            searchResultsBox.setVisibility(View.GONE);
            tvSearchStatus.setText("输入地名搜索，或贴入「纬度, 经度」直接选点");
            showRecentSearches();
            return;
        }
        final double[] ll = parseCoordPair(q);
        box.removeAllViews();
        searchRecentBox.setVisibility(View.GONE);
        searchResultsBox.setVisibility(View.VISIBLE);
        if (ll != null) {
            searchSeq++;
            tvSearchStatus.setText("识别为坐标：按「" + Coord.crsName(toCoordType(spCoord.getSelectedItemPosition()))
                    + "」解释，点下面一行直接选点");
            addRowTo(box, String.format(java.util.Locale.US, "%.6f, %.6f", ll[0], ll[1]), "直接选这个坐标点",
                    new Runnable() {
                        @Override
                        public void run() {
                            applySearchCoord(ll[0], ll[1], "坐标", "");
                        }
                    });
            return;
        }
        final String ak = amapKey();
        if (ak == null || ak.isEmpty()) {
            searchSeq++;
            tvSearchStatus.setText("未配置高德 Key：只能输入「纬度, 经度」坐标");
            return;
        }
        final int seq = ++searchSeq;
        tvSearchStatus.setText("正在搜索「" + q + "」…");
        final double[] center = currentCenterGcj();
        new Thread(new Runnable() {
            @Override
            public void run() {
                List<GeoSearch.Tip> tips = null;
                String err = null;
                try {
                    tips = GeoSearch.inputTips(ak, q, center[0], center[1]);
                } catch (Throwable t) {
                    err = t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage();
                }
                final List<GeoSearch.Tip> ft = tips;
                final String fe = err;
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        if (seq != searchSeq) {
                            return;
                        }
                        LinearLayout bx = (LinearLayout) searchResultsBox;
                        bx.removeAllViews();
                        if (ft == null) {
                            tvSearchStatus.setText("搜索失败：" + fe);
                            return;
                        }
                        if (ft.isEmpty()) {
                            tvSearchStatus.setText("没有找到「" + q + "」，换个关键词或直接输入坐标");
                            return;
                        }
                        tvSearchStatus.setText("找到 " + ft.size() + " 个结果 · 点一行应用（并记入最近搜索）");
                        for (int i = 0; i < ft.size(); i++) {
                            final GeoSearch.Tip tp = ft.get(i);
                            final String sub = tp.addr == null || tp.addr.isEmpty()
                                    ? String.format(java.util.Locale.US, "%.6f, %.6f", tp.lat, tp.lng) : tp.addr;
                            addRowTo(bx, tp.name, sub, new Runnable() {
                                @Override
                                public void run() {
                                    applyGcjPoint(tp.lat, tp.lng, tp.name, tp.addr, true);
                                }
                            });
                        }
                    }
                });
            }
        }, "geosearch").start();
    }

    /** 往指定竖向容器追加一行可点结果（标题 + 副标题 + 分隔线） */
    private void addRowTo(LinearLayout parent, String title, String sub, final Runnable onClick) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setPadding(dp(6), dp(10), dp(6), dp(10));
        row.setClickable(true);
        row.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                onClick.run();
            }
        });
        TextView t = new TextView(this);
        t.setText(title == null ? "" : title);
        t.setTextSize(14.5f);
        t.setTextColor(0xFF0F172A);
        t.setTypeface(null, android.graphics.Typeface.BOLD);
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        row.addView(t);
        if (!TextUtils.isEmpty(sub)) {
            TextView s = new TextView(this);
            s.setText(sub);
            s.setTextSize(12f);
            s.setTextColor(0xFF64748B);
            s.setMaxLines(2);
            s.setEllipsize(TextUtils.TruncateAt.END);
            row.addView(s);
        }
        View div = new View(this);
        div.setLayoutParams(new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1)));
        div.setBackgroundColor(0xFFEEF1F5);
        parent.addView(row);
        parent.addView(div);
    }

    private void showRecentSearches() {
        if (!(searchRecentBox instanceof LinearLayout)) {
            return;
        }
        LinearLayout box = (LinearLayout) searchRecentBox;
        box.removeAllViews();
        if (recentSearches.isEmpty()) {
            searchRecentBox.setVisibility(View.GONE);
            return;
        }
        searchRecentBox.setVisibility(View.VISIBLE);
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        TextView h = new TextView(this);
        h.setText("最近搜索");
        h.setTextSize(12f);
        h.setTextColor(0xFF64748B);
        h.setTypeface(null, android.graphics.Typeface.BOLD);
        head.addView(h, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        TextView clear = new TextView(this);
        clear.setText("清空");
        clear.setTextSize(12f);
        clear.setTextColor(0xFF2563EB);
        clear.setPadding(dp(8), 0, dp(4), dp(4));
        clear.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                recentSearches.clear();
                Prefs.saveRecentSearch(MainActivity.this, recentSearches);
                showRecentSearches();
            }
        });
        head.addView(clear);
        box.addView(head);
        for (int i = 0; i < recentSearches.size(); i++) {
            final String rec = recentSearches.get(i);
            String[] p = rec.split("\\|", -1);
            if (p.length < 3) {
                continue;
            }
            addRowTo(box, TextUtils.isEmpty(p[0]) ? "坐标" : p[0], p[2], new Runnable() {
                @Override
                public void run() {
                    applyRecent(rec);
                }
            });
        }
    }

    private void applyRecent(String rec) {
        String[] p = rec.split("\\|", -1);
        if (p.length < 3) {
            return;
        }
        String[] ll = p[1].split(",");
        if (ll.length < 2) {
            return;
        }
        double la = parseDouble(ll[0], Double.NaN);
        double ln = parseDouble(ll[1], Double.NaN);
        if (Double.isNaN(la) || Double.isNaN(ln)) {
            return;
        }
        applyGcjPoint(la, ln, TextUtils.isEmpty(p[0]) ? "坐标" : p[0], p[2], false);
    }

    private void addRecentSearch(String name, double gcjLat, double gcjLng, String addr) {
        String nm = name == null ? "" : name.replace('|', ' ').replace('\n', ' ').replace('\r', ' ').trim();
        String ad = addr == null ? "" : addr.replace('|', ' ').replace('\n', ' ').replace('\r', ' ').trim();
        String key = String.format(java.util.Locale.US, "%.6f,%.6f", gcjLat, gcjLng);
        for (int i = recentSearches.size() - 1; i >= 0; i--) {
            String[] p = recentSearches.get(i).split("\\|", -1);
            if (p.length >= 2 && p[1].equals(key)) {
                recentSearches.remove(i);
            }
        }
        recentSearches.add(0, nm + "|" + key + "|" + ad);
        while (recentSearches.size() > 8) {
            recentSearches.remove(recentSearches.size() - 1);
        }
        Prefs.saveRecentSearch(this, recentSearches);
    }

    /** 地图中心（当前显示坐标系）→ GCJ-02，给高德 inputtips 的 location 偏置用 */
    private double[] currentCenterGcj() {
        if (mapReady && webMap != null && !Double.isNaN(cLat) && !Double.isNaN(cLng)
                && (Math.abs(cLat) > 1e-9 || Math.abs(cLng) > 1e-9)) {
            if (mapGcj) {
                return new double[]{cLat, cLng};
            }
            double[] g = Coord.fromWgs84(cLat, cLng, Coord.GCJ02);
            return new double[]{g[0], g[1]};
        }
        double lat = parseDouble(etLat.getText().toString(), 39.9087);
        double lng = parseDouble(etLng.getText().toString(), 116.3975);
        double[] w = Coord.toWgs84(lat, lng, toCoordType(spCoord.getSelectedItemPosition()));
        double[] g = Coord.fromWgs84(w[0], w[1], Coord.GCJ02);
        return new double[]{g[0], g[1]};
    }

    /** 高德 POI（GCJ-02）→ 选点：按当前地图图层坐标系写入输入框，标题直接用 POI 名 */
    private void applyGcjPoint(double gcjLat, double gcjLng, String name, String addr, boolean saveRecent) {
        double[] wgs = Coord.toWgs84(gcjLat, gcjLng, Coord.GCJ02);
        double[] d = mapGcj ? Coord.fromWgs84(wgs[0], wgs[1], Coord.GCJ02) : wgs;
        coordSync = true;
        spCoord.setSelection(mapGcj ? 0 : 1);
        coordSync = false;
        updateCoordHint();
        if (!setInputCoord(d[0], d[1], true)) {
            return;
        }
        geoKey = geoKeyFor(d[0], d[1]);
        geoTitle = name == null ? "" : name;
        geoSub = addr == null ? "" : addr;
        geoFailed = false;
        geoLoading = false;
        if (TextUtils.isEmpty(geoSub)) {
            reverseGeocode(false);
        } else {
            refreshLocCard();
        }
        if (lastRunning && binder != null) {
            doStart();
        }
        if (saveRecent) {
            addRecentSearch(name, gcjLat, gcjLng, addr);
        }
        closeSheet();
        if (segIndex != SEG_LOCATE) {
            setSegment(SEG_LOCATE);
        }
        setStatus("已选点：" + (TextUtils.isEmpty(name) ? coordsText(d[0], d[1]) : name));
    }

    /** 坐标文本搜索命中：按当前输入坐标系解释，应用并解析地名 */
    private void applySearchCoord(double lat, double lng, String name, String addr) {
        if (!setInputCoord(lat, lng, true)) {
            setStatus("坐标超出范围");
            return;
        }
        reverseGeocode(false);
        if (lastRunning && binder != null) {
            doStart();
        }
        double[] wgs = Coord.toWgs84(lat, lng, toCoordType(spCoord.getSelectedItemPosition()));
        double[] gcj = Coord.fromWgs84(wgs[0], wgs[1], Coord.GCJ02);
        addRecentSearch(TextUtils.isEmpty(name) ? "坐标" : name, gcj[0], gcj[1], addr);
        closeSheet();
        if (segIndex != SEG_LOCATE) {
            setSegment(SEG_LOCATE);
        }
        setStatus("已选点：" + String.format(java.util.Locale.US, "%.6f, %.6f", lat, lng));
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    // ------------------------------------------------------------ 主屏「实际当前位置」
    // 复刻 MapLayers.locateReal：模拟停止时现场定位；运行中回放开模拟前记录的真实位置

    private void locateRealMain() {
        if (MockService.isMockRunning()) {
            double[] r = Prefs.loadRealLocation(this);
            if (r == null) {
                Toast.makeText(this, "模拟运行中，系统返回的是模拟位置，且没有记录过真实位置", Toast.LENGTH_LONG).show();
                return;
            }
            showRealLocationMain(r[0], r[1], (float) r[2], true);
            long mins = Math.max(0, (System.currentTimeMillis() - (long) r[3]) / 60000);
            setStatus("模拟运行中：显示开始模拟前记录的实际位置（" + mins + " 分钟前）");
            return;
        }
        if (!RealLocation.hasPermission(this)) {
            requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION}, REQ_LOC_MAIN);
            return;
        }
        setStatus("正在获取实际位置…");
        RealLocation.request(this, 6000, new RealLocation.Callback() {
            @Override
            public void onLocation(android.location.Location loc) {
                if (isFinishing()) {
                    return;
                }
                if (loc == null) {
                    setStatus("未获取到实际位置：请打开定位（GPS）后到开阔处重试");
                    return;
                }
                Prefs.saveRealLocation(MainActivity.this, loc.getLatitude(), loc.getLongitude(),
                        loc.getAccuracy(), loc.getTime());
                showRealLocationMain(loc.getLatitude(), loc.getLongitude(), loc.getAccuracy(), true);
            }
        });
    }

    /** WGS84 → 当前图层坐标后交给 JS 画实际位置蓝点并居中（不动注入点） */
    private void showRealLocationMain(double wgsLat, double wgsLng, float acc, boolean pan) {
        if (!mapReady || webMap == null) {
            return;
        }
        double[] d = mapGcj ? Coord.fromWgs84(wgsLat, wgsLng, Coord.GCJ02)
                : new double[]{wgsLat, wgsLng};
        webMap.loadUrl(String.format(java.util.Locale.US, "javascript:locateMe(%.6f,%.6f,%.0f,%s)",
                d[0], d[1], acc <= 0 ? 20 : acc, pan ? "true" : "false"));
        setStatus(String.format(java.util.Locale.US, "实际位置 %.6f, %.6f（±%.0f m）",
                d[0], d[1], acc <= 0 ? 20 : acc));
    }

    // ------------------------------------------------------------ 主屏一键离线包

    private void setupOfflinePack() {
        findViewById(R.id.btnOfflinePack).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (!mapReady) {
                    setStatus("地图还没准备好");
                    return;
                }
                if (packThread != null && packThread.isAlive()) {
                    setStatus("离线包正在下载中…");
                    return;
                }
                setStatus("正在获取当前视野…");
                webMap.loadUrl("javascript:reportBounds()");
            }
        });
        // 1.9.14：长按 = 刷新当前视野（覆盖旧图，包括安装包内置的荆州区域）
        findViewById(R.id.btnOfflinePack).setOnLongClickListener(new View.OnLongClickListener() {
            @Override
            public boolean onLongClick(View v) {
                if (!mapReady) {
                    setStatus("地图还没准备好");
                    return true;
                }
                if (packThread != null && packThread.isAlive()) {
                    setStatus("正在下载，请等这一轮结束");
                    return true;
                }
                new AlertDialog.Builder(MainActivity.this)
                        .setTitle("刷新当前视野地图")
                        .setMessage("会重新下载当前视野 10–15 级的瓦片，并覆盖本机已保存的旧图"
                                + "（包括安装包内置的荆州区域）。\n\n"
                                + "用途：高德底图更新后（新修的路、新建筑）让本机地图跟上。\n"
                                + "范围越大越慢，建议一次只刷一块区域；有网时地图也会在后台自动追新。")
                        .setPositiveButton("开始刷新", new DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(DialogInterface d, int w) {
                                setStatus("正在获取当前视野…");
                                webMap.loadUrl("javascript:reportBounds()");
                                forcePack = true;
                            }
                        })
                        .setNegativeButton("取消", null)
                        .show();
                return true;
            }
        });
        // 1.9.22：地图上的「离线覆盖 N% · 点此下载当前视野」胶囊，点击等同设置里的下载离线包
        if (tvOfflineCoverage != null) {
            tvOfflineCoverage.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (!mapReady) {
                        setStatus("地图还没准备好");
                        return;
                    }
                    if (packThread != null && packThread.isAlive()) {
                        setStatus("离线包正在下载中…");
                        return;
                    }
                    setStatus("正在获取当前视野…");
                    webMap.loadUrl("javascript:reportBounds()");
                }
            });
        }
        updateOfflineInfo();
    }

    // ------------------------------------------------------------ 1.9.22 当前视野离线覆盖（借鉴 OsmAnd / Locus 的离线覆盖指示）

    /** 防抖后重算当前视野的离线覆盖；delayMs<=0 立即算 */
    private void scheduleOfflineCoverageCheck(long delayMs) {
        if (tvOfflineCoverage == null) {
            return;
        }
        ui.removeCallbacks(covTask);
        if (delayMs <= 0) {
            ui.post(covTask);
        } else {
            ui.postDelayed(covTask, delayMs);
        }
    }

    /** UI 线程：取一份视野/图层的快照，交给单线程后台算（几千次瓦片 key 判断不卡界面） */
    private void computeOfflineCoverage() {
        if (tvOfflineCoverage == null || !mapReady) {
            return;
        }
        if (packThread != null && packThread.isAlive()) {
            tvOfflineCoverage.setText("离线包下载中…");
            tvOfflineCoverage.setTextColor(0xFF1D4ED8);
            return;
        }
        final double bw = bW, bs = bS, be = bE, bn = bN;
        if (Math.abs(be - bw) <= 0.0005 || Math.abs(bn - bs) <= 0.0005) {
            return; // 地图还没回报视野
        }
        int layer = Prefs.getInt(this, Prefs.KEY_MAP_LAYER, 0);
        if (layer < 0 || layer >= MapLayers.LAYERS.length) {
            layer = 0;
        }
        MapLayers.Sub sub = MapLayers.LAYERS[layer].subAt(cLat, cLng);
        if (sub == null) {
            return;
        }
        final MapLayers.Sub fsub = sub;
        final int zMin = 10;
        final int zMax = Math.min(15, sub.max);
        final int seq = ++covSeq;
        final android.content.Context app = getApplicationContext();
        if (covExec == null) {
            covExec = java.util.concurrent.Executors.newSingleThreadExecutor();
        }
        try {
            covExec.submit(new Runnable() {
                @Override
                public void run() {
                    java.util.Set<String> keys = TileCache.localKeySnapshot(app);
                    int total = 0, cached = 0, subIdx = 0;
                    boolean tooBig = false;
                    outer:
                    for (int z = zMin; z <= zMax; z++) {
                        int[] rg = tileRangeFor(z, bw, bs, be, bn);
                        for (int x = rg[0]; x <= rg[2]; x++) {
                            for (int y = rg[1]; y <= rg[3]; y++) {
                                String url = TileCache.fill(fsub.url, z, x, y, fsub.sub, subIdx++);
                                boolean baseOk = TileCache.isCachedFast(keys, url);
                                boolean labelOk = fsub.labelUrl == null
                                        || TileCache.isCachedFast(keys,
                                        TileCache.fill(fsub.labelUrl, z, x, y, fsub.labelSub, subIdx++));
                                total++;
                                if (baseOk && labelOk) {
                                    cached++;
                                }
                                if (total > 20000) {
                                    tooBig = true;
                                    break outer;
                                }
                            }
                        }
                    }
                    final boolean fBig = tooBig;
                    final int fTotal = total, fCached = cached;
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            if (seq != covSeq || isFinishing() || tvOfflineCoverage == null) {
                                return;
                            }
                            if (packThread != null && packThread.isAlive()) {
                                return; // 下载线程正在跑，等它结束再刷新
                            }
                            if (fBig) {
                                tvOfflineCoverage.setText("离线覆盖 · 视野过大，放大后查看");
                                tvOfflineCoverage.setTextColor(0xFF475569);
                            } else if (fTotal <= 0) {
                                tvOfflineCoverage.setText("离线覆盖 · 暂无数据");
                                tvOfflineCoverage.setTextColor(0xFF475569);
                            } else if (fCached >= fTotal) {
                                tvOfflineCoverage.setText("离线 ✓ 当前视野已预载（10–15 级）");
                                tvOfflineCoverage.setTextColor(0xFF059669);
                            } else {
                                int pct = (int) Math.round(fCached * 100.0 / fTotal);
                                tvOfflineCoverage.setText("离线覆盖 " + pct + "% · 点此下载当前视野");
                                tvOfflineCoverage.setTextColor(0xFF1D4ED8);
                            }
                        }
                    });
                }
            });
        } catch (Throwable ignore) {
            // 线程池已关闭（页面销毁中），忽略
        }
    }

    private void updateOfflineInfo() {
        TextView tv = (TextView) findViewById(R.id.tvOfflineInfo);
        if (tv == null) {
            return;
        }
        int n = TileCache.count(this);
        long bytes = TileCache.sizeBytes(this);
        String meta = TileCache.assetMeta(this);
        // 1.9.14：把内置包的区域/级别/张数/抓取日期写出来，用户能一眼判断底图有多旧
        tv.setText(meta == null
                ? String.format(java.util.Locale.US, "本机缓存 %d 张 · %.1f MB\n点下方按钮可下载当前视野缺失瓦片，长按可强制重下",
                n, bytes / 1048576.0)
                : String.format(java.util.Locale.US,
                "内置包：%s\n本机缓存：%d 张 · %.1f MB（有网时自动追新，长按下方按钮可强制刷新当前视野）",
                meta, n, bytes / 1048576.0));
    }

    /** onBounds 回调（一键下载入口）：按当前视野直接下 10–15 级，不弹菜单 */
    private void startOfflineFromBounds() {
        boolean force = forcePack;
        forcePack = false;
        int layer = Prefs.getInt(this, Prefs.KEY_MAP_LAYER, 0);
        if (layer < 0 || layer >= MapLayers.LAYERS.length) {
            layer = 0;
        }
        MapLayers.Sub sub = MapLayers.LAYERS[layer].subAt(cLat, cLng);
        if (sub == null) {
            setStatus("当前视野暂无匹配图层");
            return;
        }
        activeSub = sub;
        final int zMin = 10;
        final int zMax = Math.min(15, sub.max);
        if (Math.abs(bN - bS) <= 0.001 || Math.abs(bE - bW) <= 0.001) {
            setStatus("视野太小，请放大地图后再试");
            return;
        }
        int[] tc = countMissing(zMin, zMax);
        int total = tc[0], missing = tc[1];
        if (total > 20000) {
            setStatus("当前视野范围太大，请缩小地图后再试");
            return;
        }
        if (!force && missing == 0) {
            setStatus("当前视野离线包已完整，无需下载");
            return;
        }
        startPack(zMin, zMax, total, force ? total : missing, force);
    }

    /** 返回 {total, missing}，任一超过 20000 张返回 {20001, 20001}（复刻 MapActivity 逻辑） */
    private int[] countMissing(int zMin, int zMax) {
        MapLayers.Sub sub = activeSub;
        int total = 0, missing = 0, subIdx = 0;
        // 1.9.23：先取一次文件名快照再纯内存比对，避免点击下载时主线程对上万张瓦片逐个 stat/刷 mtime
        java.util.Set<String> keys = TileCache.localKeySnapshot(this);
        for (int z = zMin; z <= zMax; z++) {
            int[] r = tileRange(z);
            for (int x = r[0]; x <= r[2]; x++) {
                for (int y = r[1]; y <= r[3]; y++) {
                    String url = TileCache.fill(sub.url, z, x, y, sub.sub, subIdx++);
                    boolean baseOk = TileCache.isCachedFast(keys, url);
                    boolean labelOk = sub.labelUrl == null
                            || TileCache.isCachedFast(keys, TileCache.fill(sub.labelUrl, z, x, y, sub.labelSub, subIdx++));
                    total++;
                    if (!(baseOk && labelOk)) {
                        missing++;
                    }
                    if (total > 20000) {
                        return new int[]{20001, 20001};
                    }
                }
            }
        }
        return new int[]{total, missing};
    }

    /** 显示坐标 → 瓦片号范围（当前视野），四周各多包半张视野 + 1 张 */
    private int[] tileRange(int z) {
        return tileRangeFor(z, bW, bS, bE, bN);
    }

    /** 1.9.22：带视野参数的版本，后台线程算离线覆盖时用快照值，不读会变的字段 */
    private int[] tileRangeFor(int z, double bw, double bs, double be, double bn) {
        double n = Math.pow(2, z);
        int padX = (int) Math.ceil(((be - bw) / 360.0 * n) / 2.0) + 1;
        int padY = (int) Math.ceil((latToY(bs, n) - latToY(bn, n)) / 2.0) + 1;
        int x0 = (int) Math.floor((bw + 180.0) / 360.0 * n) - padX;
        int x1 = (int) Math.floor((be + 180.0) / 360.0 * n) + padX;
        x0 = Math.max(0, Math.min((int) n - 1, x0));
        x1 = Math.max(0, Math.min((int) n - 1, x1));
        int y0 = (int) Math.floor(latToY(bn, n)) - padY;
        int y1 = (int) Math.floor(latToY(bs, n)) + padY;
        y0 = Math.max(0, Math.min((int) n - 1, y0));
        y1 = Math.max(0, Math.min((int) n - 1, y1));
        return new int[]{x0, y0, x1, y1};
    }

    private static double latToY(double lat, double n) {
        double lr = Math.toRadians(Math.max(-85.05112878, Math.min(85.05112878, lat)));
        return (1.0 - Math.log(Math.tan(lr) + 1.0 / Math.cos(lr)) / Math.PI) / 2.0 * n;
    }

    /** 后台线程逐张拉取缺失瓦片，进度写地图状态条；force=true 时忽略已有文件整片重下 */
    private void startPack(final int zMin, final int zMax, final int total, final int expected, final boolean force) {
        final MapLayers.Sub sub = activeSub;
        final android.content.Context ctx = getApplicationContext();
        final int[][] ranges = new int[zMax - zMin + 1][];
        for (int z = zMin; z <= zMax; z++) {
            ranges[z - zMin] = tileRange(z);
        }
        final String label = String.format(java.util.Locale.US, "离线包 %d–%d 级", zMin, zMax);
        Runnable r = new Runnable() {
            @Override
            public void run() {
                int done = 0, ok = 0, skipped = 0;
                long t0 = System.currentTimeMillis();
                int subIdx = 0;
                for (int z = zMin; z <= zMax; z++) {
                    int[] rg = ranges[z - zMin];
                    for (int x = rg[0]; x <= rg[2]; x++) {
                        for (int y = rg[1]; y <= rg[3]; y++) {
                            String url = TileCache.fill(sub.url, z, x, y, sub.sub, subIdx++);
                            String lbl = sub.labelUrl == null ? null
                                    : TileCache.fill(sub.labelUrl, z, x, y, sub.labelSub, subIdx++);
                            if (force) {
                                // 刷新模式：不看缓存、不看内置，直接重下覆盖
                                if (TileCache.forceFetchToCache(ctx, url, sub.fallback)) {
                                    ok++;
                                }
                                if (lbl != null) {
                                    TileCache.forceFetchToCache(ctx, lbl, null);
                                }
                                done++;
                                if (done % 25 == 0) {
                                    final int d = done;
                                    runOnUiThread(new Runnable() {
                                        @Override
                                        public void run() {
                                            setStatus(String.format(java.util.Locale.US, "%s：%d / %d 张",
                                                    label, d, expected));
                                        }
                                    });
                                }
                                continue;
                            }
                            if (TileCache.isCached(ctx, url) && (lbl == null || TileCache.isCached(ctx, lbl))) {
                                skipped++;
                                continue;
                            }
                            if (TileCache.isCached(ctx, url) || TileCache.fetchToCache(ctx, url, sub.fallback)) {
                                ok++;
                            }
                            if (lbl != null) {
                                TileCache.fetchToCache(ctx, lbl, null);
                            }
                            done++;
                            if (done % 25 == 0) {
                                final int d = done;
                                runOnUiThread(new Runnable() {
                                    @Override
                                    public void run() {
                                        setStatus(String.format(java.util.Locale.US, "%s：%d / %d 张",
                                                label, d, expected));
                                    }
                                });
                            }
                        }
                    }
                }
                final int okF = ok, doneF = done, skipF = skipped;
                final long secs = (System.currentTimeMillis() - t0) / 1000;
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (isFinishing()) {
                            return;
                        }
                        String msg = doneF == 0
                                ? label + "：该范围已全部保存，无需下载"
                                : (force
                                ? String.format(java.util.Locale.US, "%s刷新完成：重下 %d / %d 张，失败 %d 张，用时 %d s",
                                label, okF, doneF, doneF - okF, secs)
                                : String.format(java.util.Locale.US, "%s完成：新下载 %d / %d 张，跳过已保存 %d 张，用时 %d s",
                                label, okF, doneF, skipF, secs));
                        setStatus(msg);
                        Toast.makeText(MainActivity.this, msg, doneF == 0 ? Toast.LENGTH_SHORT : Toast.LENGTH_LONG).show();
                        updateOfflineInfo();
                        scheduleOfflineCoverageCheck(300);
                    }
                });
            }
        };
        packThread = new Thread(r, "main-offline-pack");
        packThread.start();
        setStatus(label + "：" + expected + " 张待下载，准备中…");
        if (tvOfflineCoverage != null) {
            tvOfflineCoverage.setText("离线包下载中…");
            tvOfflineCoverage.setTextColor(0xFF1D4ED8);
        }
    }

    /** JS -> Native：主屏地图回调（坐标为当前图层坐标系：高德=GCJ-02，全球=WGS84） */
    private final class MainMapBridge {

        /** 点地图 / 拖动蓝点：更新注入坐标 */
        @JavascriptInterface
        public void onPick(final String la, final String ln) {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    try {
                        double lat = Double.parseDouble(la);
                        double lng = Coord.normLng(Double.parseDouble(ln));
                        // 1.9.12：这是程序自己移动图钉引发的回传（载入收藏 / 改输入框）。
                        // 输入框已经是用户要的坐标，再用显示坐标反写会改掉坐标系与精度，直接忽略。
                        if (selfPick > 0) {
                            selfPick--;
                            return;
                        }
                        // 1.9.20：「模拟路线」段里点地图由 onRoute 处理；这里顺手挡掉地图初始化 setMarker 的回传
                        if (segIndex == SEG_ROUTE) {
                            return;
                        }
                        coordSync = true;
                        etLat.setText(String.format(java.util.Locale.US, "%.6f", lat));
                        etLng.setText(String.format(java.util.Locale.US, "%.6f", lng));
                        coordSync = false;
                        spCoord.setSelection(mapGcj ? 0 : 1);
                        updateCoordHint();
                        Prefs.saveLastInput(MainActivity.this, etLat.getText().toString(),
                                etLng.getText().toString(), etAlt.getText().toString(),
                                spCoord.getSelectedItemPosition());
                        // 1.9.19：地图点选 → 卡片立刻切到「地名解析中…」再刷成「地名 · 地址」
                        resetGeoState();
                        if (segIndex != SEG_LOCATE) {
                            setSegment(SEG_LOCATE);
                        }
                        refreshLocCard();
                        reverseGeocode(false);
                        if (lastRunning && binder != null) {
                            doStart(); // 运行中改点：直接热更新注入坐标
                        } else {
                            flashStatus(String.format(java.util.Locale.US, "已选点 · %.6f, %.6f", lat, lng), false);
                        }
                    } catch (Throwable ignore) {
                        // 忽略非法值
                    }
                }
            });
        }

        /** 1.9.20：主屏「模拟路线」段——点地图加途经点 / 撤销 / 清空 后回传（当前图层显示坐标；1.9.24 起圆点不可拖） */
        @JavascriptInterface
        public void onRoute(final String json) {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    handleMainMapRoute(json);
                }
            });
        }

        /** 智能图层按地图中心判定的坐标系变化 */
        @JavascriptInterface
        public void onRegion(final String region, final String crs) {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    applyMainRegionGcj("gcj".equals(crs));
                }
            });
        }

        /** 缩放变化 → 左下角比例尺 */
        @JavascriptInterface
        public void onZoom(final String z, final String lat) {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    try {
                        updateScale(Double.parseDouble(z), Double.parseDouble(lat));
                    } catch (Throwable ignore) {
                        // 忽略
                    }
                }
            });
        }

        /** 当前视野回报：主屏一键下载离线包直接从此处开始 */
        @JavascriptInterface
        public void onBounds(final String w, final String s, final String e, final String n,
                             final String clat, final String clng) {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    try {
                        bW = Double.parseDouble(w);
                        bS = Double.parseDouble(s);
                        bE = Double.parseDouble(e);
                        bN = Double.parseDouble(n);
                        cLat = Double.parseDouble(clat);
                        cLng = Double.parseDouble(clng);
                        startOfflineFromBounds();
                    } catch (Throwable ignore) {
                        // 忽略非法值
                    }
                }
            });
        }

        /** 1.9.22：地图拖动/缩放后回传当前视野（只更新范围并防抖刷新离线覆盖提示，不触发下载） */
        @JavascriptInterface
        public void onViewMoved(final String w, final String s, final String e, final String n,
                                final String clat, final String clng) {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    try {
                        double fw = Double.parseDouble(w), fs = Double.parseDouble(s);
                        double fe = Double.parseDouble(e), fn = Double.parseDouble(n);
                        if (fe - fw <= 0 || fn - fs <= 0 || fe - fw > 360 || fn - fs > 180) {
                            return;
                        }
                        bW = fw;
                        bS = fs;
                        bE = fe;
                        bN = fn;
                        cLat = Double.parseDouble(clat);
                        cLng = Double.parseDouble(clng);
                        scheduleOfflineCoverageCheck(350);
                    } catch (Throwable ignore) {
                        // 忽略非法值
                    }
                }
            });
        }
    }

    // ------------------------------------------------------------- 工具

    /** 1.9.19：setStatus = 胶囊瞬时提示（3 秒）+ 屏幕下方轻提示。界面状态由 applyState/refresh* 驱动 */
    private void setStatus(String text) {
        if (TextUtils.isEmpty(text)) {
            return;
        }
        flashStatus(text, false);
        showHint(text);
    }

    private static double parseDouble(String s, double def) {
        try {
            return Double.parseDouble(s.trim());
        } catch (Throwable t) {
            return def;
        }
    }
}
