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
    private MapActivity.Sub activeSub;
    private static volatile Thread packThread;
    /** 1.9.14：下一次 onBounds 回调用"刷新"模式（覆盖旧图，含内置瓦片） */
    private boolean forcePack = false;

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
        lastRunning = state.running;
        setStatus(state.compactText());
        TextView detail = (TextView) findViewById(R.id.tvStatusDetail);
        if (detail != null) {
            detail.setText(state.detailText());
            detail.setVisibility(state.running ? View.VISIBLE : View.GONE);
        }
        updateRunningDot();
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
            // 运行中刷新地图上的当前位置蓝点（路线模拟时坐标在推进）
            updateRunningDot();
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

        etLat = (EditText) findViewById(R.id.etLat);
        etLng = (EditText) findViewById(R.id.etLng);
        etAlt = (EditText) findViewById(R.id.etAlt);
        etAcc = (EditText) findViewById(R.id.etAcc);
        spCoord = (Spinner) findViewById(R.id.spCoord);
        spDecimals = (Spinner) findViewById(R.id.spDecimals);
        spRadius = (Spinner) findViewById(R.id.spRadius);
        spInterval = (Spinner) findViewById(R.id.spInterval);
        tvStatus = (TextView) findViewById(R.id.tvStatus);

        setupSpinners();
        restoreInput();
        setupMainMap();
        setupFavorites();
        setupTabs();
        setupDragHandle();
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

        ((Button) findViewById(R.id.btnStart)).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                requestThenStart();
            }
        });
        ((Button) findViewById(R.id.btnStop)).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                stopMock();
            }
        });
        ((Button) findViewById(R.id.btnPaste)).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                pasteCoordinate();
            }
        });
        ((Button) findViewById(R.id.btnSave)).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                saveCurrentPoint();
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
        ((Button) findViewById(R.id.btnMap)).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openMapPicker();
            }
        });

        // ---- 路线模拟 ----
        tvRouteInfo = (TextView) findViewById(R.id.tvRouteInfo);
        spRouteMode = (Spinner) findViewById(R.id.spRouteMode);
        spRouteLoop = (Spinner) findViewById(R.id.spRouteLoop);
        etSpeed = (EditText) findViewById(R.id.etSpeed);
        cbSnapRoad = (CheckBox) findViewById(R.id.cbSnapRoad);
        bind(spRouteMode, ROUTE_MODE_NAMES);
        bind(spRouteLoop, new String[]{"循环（来回走）", "往返（折返 N 次）", "单次（到终点停）"});
        etSpeed.setText(ROUTE_SPEED_DEFAULTS[0]);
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
        ((Button) findViewById(R.id.btnRoutePick)).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openMap(MapActivity.MODE_ROUTE, REQ_ROUTE);
            }
        });
        ((Button) findViewById(R.id.btnRouteStart)).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                requestThenStartRoute();
            }
        });
        ((Button) findViewById(R.id.btnRouteView)).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openPreview();
            }
        });
        updateRouteInfo();

        // ---- 场景模板 / GPX 导入导出 / 首次引导 ----
        bind((Spinner) findViewById(R.id.spScene), SCENES);
        ((Spinner) findViewById(R.id.spScene)).setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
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
        ((TextView) findViewById(R.id.tvStatus)).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                TextView detail = (TextView) findViewById(R.id.tvStatusDetail);
                if (detail != null) {
                    detail.setVisibility(detail.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE);
                }
            }
        });
        ((Button) findViewById(R.id.btnRouteFav)).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                saveRouteFavorite();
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
        if (openPanel == 2) {
            refreshFavList();
        }
        // 1.9.3：每次进前台最多静默检查一次（6 小时内不重复），且只在配置了更新源时进行
        if (!updateCheckedThisRun) {
            updateCheckedThisRun = true;
            if (UpdateManager.dueForCheck(this) && !TextUtils.isEmpty(UpdateManager.source(this))) {
                checkUpdate(false);
            }
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        ui.removeCallbacks(heartBeat);
    }

    @Override
    protected void onDestroy() {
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
                // 载入后回到参数页，直接看到坐标
                openPanel = 0;
                applyPanel();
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

    /** 收藏夹入口：切到底部「收藏夹」面板 */
    private void openFavorites() {
        togglePanel(2);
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
        cbSnapRoad.setChecked((int) parseDouble(p[4], 0) == 1);
        updateRouteInfo();
        setStatus("已载入路线：" + p[0] + "（" + routePoints.size() + " 个点）");
        // 1.9.12：载入路线收藏后，把这条折线画到主屏地图并缩放到整条路线，
        // 否则地图还停在上一处，用户看不到刚点开的路线
        double[][] w = routePointsWgs84();
        if (w[0].length >= 2) {
            setPreview(w[0], w[1], p[0]);
        }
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
    }

    /** 收藏当前路线：name|mode|speed|loop|snap|crs|pts */
    private void saveRouteFavorite() {
        if (routePoints.size() < 2) {
            setStatus("请先在地图上点至少 2 个途经点");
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
        if (openPanel == 2) {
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
        if (routePoints.size() < 2) {
            setStatus("请先在地图上依次点至少 2 个途经点");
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
        if (cbSnapRoad.isChecked()) {
            planRoadRoute(mode, modeName);
            return;
        }
        double[][] wgs = routePointsWgs84();
        setPreview(wgs[0], wgs[1], modeName + "·直线");
        applyRoute(wgs[0], wgs[1], modeName, false, 0);
    }

    /** 记住最近一条路线（WGS84），供「查看已规划路线」随时打开；同时在主界面地图画出行驶路线 */
    private void setPreview(double[] lats, double[] lngs, String label) {
        previewLats = lats;
        previewLngs = lngs;
        previewLabel = label;
        Button b = (Button) findViewById(R.id.btnRouteView);
        if (b != null) {
            b.setVisibility(View.VISIBLE);
            b.setText("查看路线：" + label);
        }
        showRouteOnMainMap();
    }

    /** 主界面地图画行驶路线（WGS84 → 当前图层显示坐标后交给 setPreviewPath） */
    private void showRouteOnMainMap() {
        if (!mapReady || webMap == null || previewLats == null || previewLats.length < 2) {
            return;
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
        webMap.loadUrl("javascript:setPreviewPath(" + sb + ")");
    }

    /** 清除主界面地图上的行驶路线（模拟停止时） */
    private void clearRouteOnMainMap() {
        if (mapReady && webMap != null) {
            webMap.loadUrl("javascript:clearPreviewPath()");
        }
    }

    private void openPreview() {
        if (previewLats == null || previewLats.length < 2) {
            setStatus("还没有可查看的路线");
            return;
        }
        openMap(MapActivity.MODE_PREVIEW, 0, previewLats, previewLngs, previewLabel);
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
            boolean road = cbSnapRoad != null && cbSnapRoad.isChecked();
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
            // 需求：路线模拟开始后主界面显示行驶路线图——收起面板露出整屏地图，
            // 等布局稳定后按整条路线 fit 视野（此时面板收起，容器尺寸正确）
            openPanel = -1;
            applyPanel();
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
        setStatus("正在沿道路规划（" + modeName + "）…");
        routePlanning = true;
        final double[][] wgs = routePointsWgs84();
        final int loop = spRouteLoop.getSelectedItemPosition();
        final boolean needLoop = loop != MockService.LOOP_ONCE;
        final String amapKey = amapKey();
        final String server = currentRouteServer();
        new Thread(new Runnable() {
            @Override
            public void run() {
                final RouteProvider.RouteResult fwd = planLeg(mode, wgs[0], wgs[1], amapKey, server);
                RouteProvider.RouteResult ret = null;
                double[] outLat = null;
                double[] outLng = null;
                double split = 0;
                boolean closed = false;
                if (fwd.ok() && needLoop) {
                    // 回程：途经点倒序后重新规划，得到一条独立、合法的 B→A 路线
                    int n = wgs[0].length;
                    double[] rLat = new double[n];
                    double[] rLng = new double[n];
                    for (int i = 0; i < n; i++) {
                        rLat[i] = wgs[0][n - 1 - i];
                        rLng[i] = wgs[1][n - 1 - i];
                    }
                    ret = planLeg(mode, rLat, rLng, amapKey, server);
                    if (ret.ok()) {
                        int a = fwd.lats.length;
                        int b = ret.lats.length;
                        outLat = new double[a + b - 1];
                        outLng = new double[a + b - 1];
                        System.arraycopy(fwd.lats, 0, outLat, 0, a);
                        System.arraycopy(fwd.lngs, 0, outLng, 0, a);
                        System.arraycopy(ret.lats, 1, outLat, a, b - 1);
                        System.arraycopy(ret.lngs, 1, outLng, a, b - 1);
                        closed = true;
                        split = polylineLength(fwd.lats, fwd.lngs);
                    }
                }
                if (!closed && fwd.ok()) {
                    // 单次模式，或回程规划失败：退回单条折线（三角波折返）
                    outLat = fwd.lats;
                    outLng = fwd.lngs;
                }
                final double[] fLat = outLat;
                final double[] fLng = outLng;
                final boolean fClosed = closed;
                final double fSplit = split;
                final RouteProvider.RouteResult fRet = ret;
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
                                    + (fClosed ? "（去程、回程分别规划，不逆行）" : "");
                            updateRouteCacheInfo();
                        } else {
                            setPreview(wgs[0], wgs[1], modeName + "·直线");
                            applyRoute(wgs[0], wgs[1], modeName + "·直线", false, 0);
                            String who = (amapKey != null && !amapKey.isEmpty()) ? "高德 / OSRM 均失败" : "OSRM";
                            detail = "沿道路规划失败（" + who + "：" + fwd.error + "），已按直线连点";
                        }
                        // 1.9.2：开始路线模拟后不再自动跳到地图预览，直接留在主界面
                        setStatus((lastRunning ? "已开始路线模拟：" : "") + detail);
                    }
                });
            }
        }, "route-planner").start();
    }

    /** 单段路线规划：高德优先（有 Key），失败回退 OSRM；两种都把结果写进本机路线缓存 */
    private RouteProvider.RouteResult planLeg(int mode, double[] lats, double[] lngs,
                                              String amapKey, String server) {
        RouteProvider.RouteResult r = null;
        if (amapKey != null && !amapKey.isEmpty()) {
            AmapRouteProvider amap = new AmapRouteProvider(amapKey);
            CachedRouteProvider cp = new CachedRouteProvider(routeCacheDir(), amap, "amap");
            r = cp.plan(mode, lats, lngs);
        }
        if (r == null || !r.ok()) {
            OsrmRouteProvider osrm = new OsrmRouteProvider(server);
            CachedRouteProvider cp = new CachedRouteProvider(routeCacheDir(), osrm, osrm.getBase());
            RouteProvider.RouteResult r2 = cp.plan(mode, lats, lngs);
            if (r2 != null && r2.ok()) {
                return r2;
            }
            if (r != null && !r.ok()) {
                return r; // 保留高德的失败原因
            }
            return r2;
        }
        return r;
    }

    /** 折线长度（米），用于闭环模式下确定去程/回程的分界点 */
    private static double polylineLength(double[] lats, double[] lngs) {
        double total = 0;
        for (int i = 1; i < lats.length; i++) {
            total += MapActivity.distanceMeters(lats[i - 1], lngs[i - 1], lats[i], lngs[i]);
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
        if (tvRouteInfo == null) {
            return;
        }
        if (routePoints.size() == 0) {
            tvRouteInfo.setText("路线：未设置（点上面按钮去地图选点）");
            return;
        }
        double dist = 0;
        for (int i = 1; i < routePoints.size(); i++) {
            dist += MapActivity.distanceMeters(routePoints.get(i - 1)[0], routePoints.get(i - 1)[1],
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
        tvRouteInfo.setText(String.format(java.util.Locale.US, "路线：%d 个点 · 直线约 %.1f km%s",
                routePoints.size(), dist / 1000.0, legs));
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
            releaseBinder();
            setStatus("已停止");
        } else {
            Intent intent = new Intent(this, MockService.class);
            intent.setAction(MockService.ACTION_STOP);
            startService(intent);
            setStatus("已请求停止");
        }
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

    private void saveCurrentPoint() {
        if (!readInputs()) {
            return;
        }
        String name = "点 " + (points.size() + 1) + " · " + etLat.getText().toString() + "," + etLng.getText().toString();
        String record = name + "|" + etLng.getText().toString() + "|" + etLat.getText().toString()
                + "|" + etAlt.getText().toString() + "|" + spCoord.getSelectedItemPosition();
        points.add(record);
        Prefs.savePoints(this, points);
        refreshVisiblePoints();
        updateFavEntry();
        setStatus("已收藏：" + name);
    }

    private void updateFavEntry() {
        TextView tab = (TextView) findViewById(R.id.tvTabFav);
        if (tab != null) {
            // 1.9.8：路线收藏回到收藏夹，入口角标统计位置+路线
            int total = points.size() + routes.size();
            tab.setText(total == 0 ? "收藏夹" : "收藏夹 " + total);
        }
    }

    private void pasteCoordinate() {
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            ClipData clip = cm.getPrimaryClip();
            if (clip == null || clip.getItemCount() == 0) {
                setStatus("剪贴板为空");
                return;
            }
            String text = String.valueOf(clip.getItemAt(0).coerceToText(this));
            Matcher m = Pattern.compile("-?\\d{1,3}(?:\\.\\d+)?").matcher(text);
            List<Double> found = new ArrayList<>();
            while (m.find() && found.size() < 2) {
                found.add(Double.parseDouble(m.group()));
            }
            if (found.size() < 2) {
                setStatus("没识别到两个坐标数字");
                return;
            }
            double a = found.get(0);
            double b = found.get(1);
            double lat;
            double lng;
            if (Math.abs(a) > 90 && Math.abs(b) <= 90) {
                lng = a;
                lat = b;
            } else if (Math.abs(b) > 90 && Math.abs(a) <= 90) {
                lat = a;
                lng = b;
            } else {
                lat = a;
                lng = b;
            }
            etLat.setText(String.valueOf(lat));
            etLng.setText(String.valueOf(lng));
            setStatus("已粘贴：" + lat + ", " + lng);
        } catch (Throwable t) {
            setStatus("粘贴失败：" + t.getClass().getSimpleName());
        }
    }

    // ------------------------------------------------------------- 地图选址

    /** 地图页用的是高德瓦片（GCJ-02），返回的坐标直接按 GCJ-02 解释 */
    private void openMapPicker() {
        openMap(MapActivity.MODE_PICK, REQ_MAP);
    }

    /** 以当前输入坐标为地图中心打开地图页（pick=选单点，route=选途经点，preview=看已规划路线） */
    private void openMap(String mode, int requestCode) {
        openMap(mode, requestCode, null, null, null);
    }

    private void openMap(String mode, int requestCode, double[] pathLats, double[] pathLngs, String label) {
        double lat = parseDouble(etLat.getText().toString(), 39.9087);
        double lng = parseDouble(etLng.getText().toString(), 116.3975);
        // 先统一成 WGS84，再按地图图层在该位置的坐标系换算成显示坐标（高德=GCJ-02，全球图层=WGS84）
        int coordType = toCoordType(spCoord.getSelectedItemPosition());
        double[] wgs = Coord.toWgs84(lat, lng, coordType);
        double[] show = MapActivity.layerIsGcjAt(this, wgs[0], wgs[1]) ? Coord.fromWgs84(wgs[0], wgs[1], Coord.GCJ02) : wgs;
        lat = show[0];
        lng = show[1];
        Intent intent = new Intent(this, MapActivity.class);
        intent.putExtra(MapActivity.EXTRA_MODE, mode);
        intent.putExtra("lat", lat);
        intent.putExtra("lng", lng);
        if (pathLats != null && pathLngs != null) {
            intent.putExtra("pathLats", pathLats);
            intent.putExtra("pathLngs", pathLngs);
            intent.putExtra("label", label);
        }
        if (requestCode == 0) {
            startActivity(intent);
        } else {
            startActivityForResult(intent, requestCode);
        }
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
        if (requestCode == REQ_ROUTE) {
            if (resultCode != RESULT_OK || data == null) {
                return;
            }
            double[] lats = data.getDoubleArrayExtra("lats");
            double[] lngs = data.getDoubleArrayExtra("lngs");
            if (lats == null || lngs == null || lats.length < 2) {
                return;
            }
            routePoints.clear();
            for (int i = 0; i < lats.length; i++) {
                routePoints.add(new double[]{lats[i], Coord.normLng(lngs[i])}); // 1.9.18：经度归一
            }
            routeGcj = "gcj".equals(data.getStringExtra("crs"));
            updateRouteInfo();
            setStatus("已选取路线：" + lats.length + " 个途经点（" + (routeGcj ? "GCJ-02" : "WGS84") + "），点「开始路线模拟」即可");
            return;
        }
        if (requestCode != REQ_MAP || resultCode != RESULT_OK || data == null) {
            return;
        }
        double lat = data.getDoubleExtra("lat", Double.NaN);
        double lng = data.getDoubleExtra("lng", Double.NaN);
        if (Double.isNaN(lat) || Double.isNaN(lng)) {
            return;
        }
        boolean gcj = "gcj".equals(data.getStringExtra("crs"));
        lng = Coord.normLng(lng); // 1.9.18：经度归一
        etLat.setText(String.format(java.util.Locale.US, "%.6f", lat));
        etLng.setText(String.format(java.util.Locale.US, "%.6f", lng));
        // 输入坐标系对齐地图图层的坐标系（高德=GCJ-02，Esri/OSM=WGS84）
        spCoord.setSelection(gcj ? 0 : 1);

        if (lastRunning && binder != null) {
            // 运行中从地图改点：直接热更新注入坐标
            doStart();
        } else {
            setStatus("已从地图选取：" + String.format(java.util.Locale.US, "%.6f, %.6f（%s）", lat, lng, gcj ? "GCJ-02" : "WGS84"));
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
    }

    private void updateCoordHint() {
        TextView hint = (TextView) findViewById(R.id.tvCoordHint);
        if (hint == null) {
            return;
        }
        int crs = toCoordType(spCoord.getSelectedItemPosition());
        hint.setText("当前注入：" + Coord.crsName(crs) + " → WGS84"
                + (crs == Coord.WGS84 ? "（无需换算）" : ""));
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

    private void exportGpx() {
        if (routePoints.size() < 2) {
            setStatus("请先选至少 2 个途经点，再导出 GPX");
            return;
        }
        double[][] wgs = routePointsWgs84();
        String content = GpxRoute.toGpx(wgs[0], wgs[1], "rea-mockloc-route");
        try {
            java.io.File dir = new java.io.File(android.os.Environment.getExternalStorageDirectory(), "Download");
            java.io.File out = new java.io.File(dir, "rea-mockloc-route.gpx");
            java.io.FileOutputStream fos = new java.io.FileOutputStream(out);
            fos.write(content.getBytes("UTF-8"));
            fos.close();
            setStatus("已导出 GPX：Download/rea-mockloc-route.gpx");
        } catch (Throwable t) {
            setStatus("导出失败：" + t.getClass().getSimpleName());
        }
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
            List<GpxRoute.Point> ps = GpxRoute.parse(text);
            if (ps.size() < 2) {
                setStatus("文件中没有解析到至少 2 个有效轨迹点");
                return;
            }
            routePoints.clear();
            for (GpxRoute.Point p : ps) {
                routePoints.add(new double[]{p.lat, p.lng});
            }
            routeGcj = false; // GPX/KML 按 WGS84 处理
            updateRouteInfo();
            setStatus("已导入 " + ps.size() + " 个轨迹点（WGS84），可开始路线模拟");
        } catch (Throwable t) {
            setStatus("导入失败：" + t.getClass().getSimpleName());
        }
    }

    // ------------------------------------------------------------- 2.0 地图主屏

    /** 初始化整屏地图（复用 map.html / TileCache，home 模式：点地图或拖蓝点选注入位置） */
    private void setupMainMap() {
        webMap = (WebView) findViewById(R.id.webMainMap);
        tvMapStatus = (TextView) findViewById(R.id.tvMapStatus);
        tvScale = (TextView) findViewById(R.id.tvScale);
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
                mapGcj = MapActivity.layerIsGcjAt(MainActivity.this, w[0], w[1]);
                double[] d = mapGcj ? Coord.fromWgs84(w[0], w[1], Coord.GCJ02) : w;
                int layer = Prefs.getInt(MainActivity.this, Prefs.KEY_MAP_LAYER, 0);
                view.loadUrl(String.format(java.util.Locale.US, "javascript:init(%.6f,%.6f,'home',%d,%s,%s)",
                        d[0], d[1], layer,
                        MapActivity.jsString(MapActivity.layerSpecJson()),
                        MapActivity.jsString(Geo.polygonsJson())));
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

        ((Button) findViewById(R.id.btnZoomIn)).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                webMap.loadUrl("javascript:mapZoomIn()");
            }
        });
        ((Button) findViewById(R.id.btnZoomOut)).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                webMap.loadUrl("javascript:mapZoomOut()");
            }
        });
        ((ImageView) findViewById(R.id.btnLayer)).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                String[] names = new String[MapActivity.LAYERS.length];
                for (int i = 0; i < names.length; i++) {
                    names[i] = MapActivity.LAYERS[i].name;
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
        // 实际当前位置（1.9.7：替换原「回到注入点」按钮）
        findViewById(R.id.btnRealLoc).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                locateRealMain();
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
        if (!mapReady || which < 0 || which >= MapActivity.LAYERS.length) {
            return;
        }
        double lat = parseDouble(etLat.getText().toString(), 39.9087);
        double lng = parseDouble(etLng.getText().toString(), 116.3975);
        int type = toCoordType(spCoord.getSelectedItemPosition());
        double[] w = Coord.toWgs84(lat, lng, type);
        boolean newGcj = MapActivity.LAYERS[which].subAt(w[0], w[1]).gcj();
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
        showRouteOnMainMap(); // 图层坐标系可能变化，重画行驶路线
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
        showRouteOnMainMap(); // 坐标系变化，重画行驶路线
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
            webMap.loadUrl("javascript:hideCurrent()");
            clearRouteOnMainMap();
        }
    }

    // ------------------------------------------------------------ 底部三栏

    private void setupTabs() {
        findViewById(R.id.tabParams).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                togglePanel(0);
            }
        });
        findViewById(R.id.tabRoute).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                togglePanel(1);
            }
        });
        findViewById(R.id.tabFav).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                togglePanel(2);
            }
        });
        findViewById(R.id.tabSim).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                togglePanel(3);
            }
        });
        applyPanel();
    }

    private void togglePanel(int idx) {
        openPanel = (openPanel == idx) ? -1 : idx;
        if (openPanel == 2) {
            favTab = FAV_TAB_POINTS;
            filtered = "";
            refreshFavList();
        }
        applyPanel();
        if (openPanel == 1) {
            // 需求：点「模拟路线」栏目默认整个面板最大化
            android.view.ViewGroup.LayoutParams lp = panelBox.getLayoutParams();
            lp.height = maxPanelH();
            panelBox.setLayoutParams(lp);
        } else if (openPanel != -1) {
            resetPanelHeight();
        }
    }

    private void applyPanel() {
        findViewById(R.id.panelLoc).setVisibility(openPanel == 0 ? View.VISIBLE : View.GONE);
        findViewById(R.id.panelRoute).setVisibility(openPanel == 1 ? View.VISIBLE : View.GONE);
        findViewById(R.id.panelFav).setVisibility(openPanel == 2 ? View.VISIBLE : View.GONE);
        findViewById(R.id.panelParams).setVisibility(openPanel == 3 ? View.VISIBLE : View.GONE);
        findViewById(R.id.panelBox).setVisibility(openPanel == -1 ? View.GONE : View.VISIBLE);
        int[][] tabs = {{R.id.tvTabParams, 0}, {R.id.tvTabRoute, 1}, {R.id.tvTabFav, 2}, {R.id.tvTabSim, 3}};
        for (int[] t : tabs) {
            TextView tv = (TextView) findViewById(t[0]);
            tv.setTextColor(openPanel == t[1] ? 0xFF2F7BE8 : 0xFF9CA3AF);
        }
        if (mapReady && webMap != null) {
            webMap.loadUrl("javascript:mapResize()");
        }
    }

    // ------------------------------------------------------------ 面板拖动手柄

    private void resetPanelHeight() {
        if (panelBox == null) {
            return;
        }
        android.view.ViewGroup.LayoutParams lp = panelBox.getLayoutParams();
        lp.height = defaultPanelH;
        panelBox.setLayoutParams(lp);
    }

    /** 面板最大高度：约 72% 屏高 */
    private int maxPanelH() {
        return (int) (panelBox.getRootView().getHeight() * 0.72f);
    }

    /** 面板顶部「——」手柄：上拖面板变高（最高约 72% 屏高），下拖收起（只剩底部栏目）。
     *  手柄 View 全宽 36dp 且 z 序最上，为不遮挡下方页签，只在灰条热区（中心 ±120dp）内拦截拖动，
     *  热区外的触摸直接放行给下层按钮。 */
    private void setupDragHandle() {
        panelBox = findViewById(R.id.panelBox);
        defaultPanelH = panelBox.getLayoutParams().height;
        View handle = findViewById(R.id.dragHandle);
        final float[] lastY = new float[1];
        final boolean[] inHot = new boolean[1];
        handle.setOnTouchListener(new View.OnTouchListener() {
            @Override
            public boolean onTouch(View v, MotionEvent event) {
                if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
                    float x = event.getX();
                    float half = dp(45); // 热区＝灰条（56dp）略加宽，方便起手拖动
                    float cx = v.getWidth() / 2f;
                    inHot[0] = Math.abs(x - cx) <= half;
                    if (!inHot[0]) {
                        return false; // 放行给下层（页签按钮等）
                    }
                    lastY[0] = event.getRawY();
                    return true;
                }
                if (!inHot[0]) {
                    return false;
                }
                switch (event.getActionMasked()) {
                    case MotionEvent.ACTION_MOVE:
                        float dy = event.getRawY() - lastY[0];
                        lastY[0] = event.getRawY();
                        android.view.ViewGroup.LayoutParams lp = panelBox.getLayoutParams();
                        int nh = (int) (panelBox.getHeight() - dy);
                        int maxH = maxPanelH();
                        if (nh > maxH) {
                            nh = maxH;
                        }
                        if (nh < dp(60)) {
                            nh = dp(60);
                        }
                        lp.height = nh;
                        panelBox.setLayoutParams(lp);
                        return true;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        if (panelBox.getHeight() < dp(120)) {
                            openPanel = -1;
                            applyPanel();
                        }
                        if (mapReady && webMap != null) {
                            webMap.loadUrl("javascript:mapResize()");
                        }
                        return true;
                    default:
                        return false;
                }
            }
        });
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    // ------------------------------------------------------------ 主屏「实际当前位置」
    // 复刻 MapActivity.locateReal：模拟停止时现场定位；运行中回放开模拟前记录的真实位置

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
        updateOfflineInfo();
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
                ? String.format(java.util.Locale.US, "本机缓存 %d 张 · %.1f MB\n长按「下载离线包」可刷新当前视野",
                n, bytes / 1048576.0)
                : String.format(java.util.Locale.US,
                "内置包：%s\n本机缓存：%d 张 · %.1f MB（有网时自动追新，长按「下载离线包」可强制刷新当前视野）",
                meta, n, bytes / 1048576.0));
    }

    /** onBounds 回调（一键下载入口）：按当前视野直接下 10–15 级，不弹菜单 */
    private void startOfflineFromBounds() {
        boolean force = forcePack;
        forcePack = false;
        int layer = Prefs.getInt(this, Prefs.KEY_MAP_LAYER, 0);
        if (layer < 0 || layer >= MapActivity.LAYERS.length) {
            layer = 0;
        }
        MapActivity.Sub sub = MapActivity.LAYERS[layer].subAt(cLat, cLng);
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
        MapActivity.Sub sub = activeSub;
        int total = 0, missing = 0, subIdx = 0;
        for (int z = zMin; z <= zMax; z++) {
            int[] r = tileRange(z);
            for (int x = r[0]; x <= r[2]; x++) {
                for (int y = r[1]; y <= r[3]; y++) {
                    String url = TileCache.fill(sub.url, z, x, y, sub.sub, subIdx++);
                    boolean baseOk = TileCache.isCached(this, url);
                    boolean labelOk = sub.labelUrl == null
                            || TileCache.isCached(this, TileCache.fill(sub.labelUrl, z, x, y, sub.labelSub, subIdx++));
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

    /** 显示坐标 → 瓦片号范围，四周各多包半张视野 + 1 张（复刻 MapActivity） */
    private int[] tileRange(int z) {
        double n = Math.pow(2, z);
        int padX = (int) Math.ceil(((bE - bW) / 360.0 * n) / 2.0) + 1;
        int padY = (int) Math.ceil((latToY(bS, n) - latToY(bN, n)) / 2.0) + 1;
        int x0 = (int) Math.floor((bW + 180.0) / 360.0 * n) - padX;
        int x1 = (int) Math.floor((bE + 180.0) / 360.0 * n) + padX;
        x0 = Math.max(0, Math.min((int) n - 1, x0));
        x1 = Math.max(0, Math.min((int) n - 1, x1));
        int y0 = (int) Math.floor(latToY(bN, n)) - padY;
        int y1 = (int) Math.floor(latToY(bS, n)) + padY;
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
        final MapActivity.Sub sub = activeSub;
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
                    }
                });
            }
        };
        packThread = new Thread(r, "main-offline-pack");
        packThread.start();
        setStatus(label + "：" + expected + " 张待下载，准备中…");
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
                        coordSync = true;
                        etLat.setText(String.format(java.util.Locale.US, "%.6f", lat));
                        etLng.setText(String.format(java.util.Locale.US, "%.6f", lng));
                        coordSync = false;
                        spCoord.setSelection(mapGcj ? 0 : 1);
                        updateCoordHint();
                        Prefs.saveLastInput(MainActivity.this, etLat.getText().toString(),
                                etLng.getText().toString(), etAlt.getText().toString(),
                                spCoord.getSelectedItemPosition());
                        if (lastRunning && binder != null) {
                            doStart(); // 运行中改点：直接热更新注入坐标
                        } else {
                            setStatus("已选点：" + lat + ", " + lng);
                        }
                    } catch (Throwable ignore) {
                        // 忽略非法值
                    }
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
    }

    // ------------------------------------------------------------- 工具

    private void setStatus(String text) {
        if (tvStatus != null && !TextUtils.isEmpty(text)) {
            tvStatus.setText(text);
        }
        if (tvMapStatus != null && !TextUtils.isEmpty(text)) {
            tvMapStatus.setText(text);
            tvMapStatus.setVisibility(View.VISIBLE);
        }
    }

    private static double parseDouble(String s, double def) {
        try {
            return Double.parseDouble(s.trim());
        } catch (Throwable t) {
            return def;
        }
    }
}
