package com.rea.mockloc;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.util.Log;
import android.view.View;
import android.webkit.JavascriptInterface;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 地图页：WebView + Leaflet + 多图层瓦片（高德 GCJ-02 / Esri·OSM WGS84，均免 Key）。
 *
 * 三种模式：
 *   MODE_PICK    单点选址 —— 点击/拖动图钉，「确定选址」回传一个坐标 + crs（gcj|wgs，随当前图层）
 *   MODE_ROUTE   路线选点 —— 依次点击添加途经点（编号标记 + 折线），「确定路线」回传点列 + crs
 *   MODE_PREVIEW 路线预览 —— 画出路网折线（按图层 CRS 换算），并每 0.5 s 读取服务当前注入位置画一个移动圆点
 *
 * 坐标规则：所有回传 / 预览坐标都按「当前图层」的坐标系（layerGcj）处理，由 MainActivity 据 crs 字段转成 WGS84。
 */
public class MapActivity extends Activity {

    public static final String EXTRA_MODE = "mode";
    public static final String MODE_PICK = "pick";
    public static final String MODE_ROUTE = "route";
    public static final String MODE_PREVIEW = "preview";

    // ------------------------------------------------------------ 图层定义（单一真源，init 时下发给 map.html）
    private static final String ESRI = "https://server.arcgisonline.com/ArcGIS/rest/services/";
    private static final String U_AMAP_STD = "https://webrd0{s}.is.autonavi.com/appmaptile?lang=zh_cn&size=1&scale=1&style=8&x={x}&y={y}&z={z}";
    private static final String U_AMAP_SAT = "https://webst0{s}.is.autonavi.com/appmaptile?style=6&x={x}&y={y}&z={z}";
    private static final String U_AMAP_LBL = "https://webst0{s}.is.autonavi.com/appmaptile?style=8&x={x}&y={y}&z={z}";
    private static final String U_ESRI_STREET = ESRI + "World_Street_Map/MapServer/tile/{z}/{y}/{x}";
    private static final String U_ESRI_IMG = ESRI + "World_Imagery/MapServer/tile/{z}/{y}/{x}";
    private static final String U_ESRI_LBL = ESRI + "Reference/World_Boundaries_and_Places/MapServer/tile/{z}/{y}/{x}";
    private static final String U_ESRI_GRAY = ESRI + "Canvas/World_Light_Gray_Base/MapServer/tile/{z}/{y}/{x}";
    private static final String U_ESRI_GRAY_LBL = ESRI + "Canvas/World_Light_Gray_Reference/MapServer/tile/{z}/{y}/{x}";
    private static final String U_OSM_DE = "https://tile.openstreetmap.de/{z}/{x}/{y}.png";

    /** 一套瓦片源：坐标系 + 模板 + 标注层 */
    static final class Sub {
        final String crs;
        final int max;
        final String url;
        final String sub;
        final String labelUrl;
        final String labelSub;
        final int labelMax;
        final String attr;
        final String fallback;

        Sub(String crs, int max, String url, String sub, String labelUrl, String labelSub, int labelMax,
            String attr, String fallback) {
            this.crs = crs;
            this.max = max;
            this.url = url;
            this.sub = sub;
            this.labelUrl = labelUrl;
            this.labelSub = labelSub;
            this.labelMax = labelMax;
            this.attr = attr;
            this.fallback = fallback;
        }

        boolean gcj() {
            return "gcj".equals(crs);
        }
    }

    static final Sub SUB_AMAP_STD = new Sub("gcj", 18, U_AMAP_STD, "1234", null, null, 0, "&copy; 高德", null);
    static final Sub SUB_AMAP_SAT = new Sub("gcj", 18, U_AMAP_SAT, "1234", U_AMAP_LBL, "1234", 18, "&copy; 高德", null);
    static final Sub SUB_ESRI_STREET = new Sub("wgs", 19, U_ESRI_STREET, "", null, null, 0, "Tiles &copy; Esri", U_OSM_DE);
    static final Sub SUB_ESRI_IMG = new Sub("wgs", 19, U_ESRI_IMG, "", U_ESRI_LBL, "", 19, "Tiles &copy; Esri", null);
    static final Sub SUB_ESRI_GRAY = new Sub("wgs", 16, U_ESRI_GRAY, "", U_ESRI_GRAY_LBL, "", 16, "Tiles &copy; Esri", null);
    static final Sub SUB_OSM_DE = new Sub("wgs", 19, U_OSM_DE, "", null, null, 0,
            "&copy; <a href=\"https://www.openstreetmap.org/copyright\">OpenStreetMap</a> contributors", U_ESRI_STREET);

    /** 图层：auto=true 时按境内外在 cn / abroad 间自动切换；hkmt 非空时在港澳台优先用它（如卫星层） */
    static final class Layer {
        final String name;
        final String shortName;
        final boolean auto;
        final Sub fixed;
        final Sub cn;
        final Sub abroad;
        final Sub hkmt;

        Layer(String name, String shortName, boolean auto, Sub fixed, Sub cn, Sub abroad) {
            this(name, shortName, auto, fixed, cn, abroad, null);
        }

        Layer(String name, String shortName, boolean auto, Sub fixed, Sub cn, Sub abroad, Sub hkmt) {
            this.name = name;
            this.shortName = shortName;
            this.auto = auto;
            this.fixed = fixed;
            this.cn = cn;
            this.abroad = abroad;
            this.hkmt = hkmt;
        }

        /** 该图层在某个中心点下实际使用的子源（坐标是显示坐标，判境内外的精度足够） */
        Sub subAt(double centerLat, double centerLng) {
            if (!auto) {
                return fixed;
            }
            if (hkmt != null && Geo.inHkmt(centerLat, centerLng)) {
                return hkmt;
            }
            return Geo.inChina(centerLat, centerLng) ? cn : abroad;
        }
    }

    static final Layer[] LAYERS = {
            new Layer("智能街道（国内高德 / 海外 OSM·Esri，自动切换）", "智能街道", true, null, SUB_AMAP_STD, SUB_OSM_DE),
            new Layer("智能卫星（国内高德卫星 / 港澳台及海外 Esri 卫星，自动切换）", "智能卫星", true, null,
                    SUB_AMAP_SAT, SUB_ESRI_IMG, SUB_ESRI_IMG),
            new Layer("高德标准（国内，GCJ-02）", "高德", false, SUB_AMAP_STD, null, null),
            new Layer("高德卫星 + 路名（国内，GCJ-02）", "高德卫星", false, SUB_AMAP_SAT, null, null),
            new Layer("Esri 街道（全球，WGS84）", "Esri街道", false, SUB_ESRI_STREET, null, null),
            new Layer("Esri 卫星 + 地名（全球，WGS84）", "Esri卫星", false, SUB_ESRI_IMG, null, null),
            new Layer("Esri 浅灰（全球，WGS84）", "Esri浅灰", false, SUB_ESRI_GRAY, null, null),
            new Layer("OSM 标准地图（全球，openstreetmap.de 镜像）", "OSM", false, SUB_OSM_DE, null, null),
    };

    /** 主界面打开地图前可查：该图层在某个 WGS84 位置下是否为 GCJ-02（决定地图中心要不要偏移） */
    public static boolean layerIsGcjAt(android.content.Context c, double wgsLat, double wgsLng) {
        int i = Prefs.getInt(c, Prefs.KEY_MAP_LAYER, 0);
        if (i < 0 || i >= LAYERS.length) {
            i = 0;
        }
        return LAYERS[i].subAt(wgsLat, wgsLng).gcj();
    }

    /** 下发给 map.html 的图层表 JSON（主屏地图复用，保持包内可见） */
    static String layerSpecJson() {
        try {
            JSONArray arr = new JSONArray();
            for (Layer l : LAYERS) {
                JSONObject o = new JSONObject();
                o.put("auto", l.auto);
                if (l.auto) {
                    o.put("cn", subJson(l.cn));
                    o.put("abroad", subJson(l.abroad));
                    if (l.hkmt != null) {
                        o.put("hkmt", subJson(l.hkmt));
                    }
                } else {
                    o.put("crs", l.fixed.crs);
                    o.put("max", l.fixed.max);
                    o.put("url", l.fixed.url);
                    o.put("sub", l.fixed.sub);
                    o.put("attr", l.fixed.attr);
                    if (l.fixed.fallback != null) {
                        o.put("fallback", l.fixed.fallback);
                    }
                    if (l.fixed.labelUrl != null) {
                        o.put("labels", labelJson(l.fixed));
                    }
                }
                arr.put(o);
            }
            return arr.toString();
        } catch (Throwable t) {
            return "[]";
        }
    }

    private static JSONObject subJson(Sub s) throws org.json.JSONException {
        JSONObject o = new JSONObject();
        o.put("crs", s.crs);
        o.put("max", s.max);
        o.put("url", s.url);
        o.put("sub", s.sub);
        o.put("attr", s.attr);
        if (s.fallback != null) {
            o.put("fallback", s.fallback);
        }
        if (s.labelUrl != null) {
            o.put("labels", labelJson(s));
        }
        return o;
    }

    private static JSONObject labelJson(Sub s) throws org.json.JSONException {
        JSONObject o = new JSONObject();
        o.put("url", s.labelUrl);
        o.put("sub", s.labelSub);
        o.put("max", s.labelMax);
        return o;
    }

    private WebView webView;
    private TextView tvCoords;
    private TextView tvTitle;
    private Button btnLayer;
    private Button btnPack;
    private Button btnLocate;
    private static final int REQ_LOC = 2001;

    /** 「实际位置」按钮拿到的真实坐标（WGS84，与图层无关）；跨区域换源后用它重画蓝点 */
    private double realWgsLat, realWgsLng;
    private float realAcc;

    private String mode = MODE_PICK;
    private double lat = 39.9087;
    private double lng = 116.3975;
    private boolean pageReady = false;
    private int layer = 0;
    /** 当前实际显示坐标是否为 GCJ-02（智能层由地图中心决定） */
    private boolean layerGcj = true;
    /** 当前图层实际在用的子源（离线包按它下载） */
    private Sub activeSub = SUB_AMAP_STD;

    /** 离线包：最近一次上报的视野范围（显示坐标）与中心 */
    private double bW, bS, bE, bN, cLat, cLng;
    private static volatile Thread packThread;

    /** 路线模式的途经点（GCJ-02），元素为 {lat, lng} */
    private final List<double[]> routePoints = new ArrayList<double[]>();

    /** 预览模式：待画出的路网折线（GCJ-02） */
    private double[] pathLats;
    private double[] pathLngs;
    private String previewLabel;

    /** 预览模式：绑定服务读取实时位置 */
    private MockService.LocalBinder svcBinder;
    private boolean svcBound;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private boolean tracking;

    private final ServiceConnection conn = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName name, IBinder service) {
            svcBinder = (MockService.LocalBinder) service;
            Log.d("MapActivity", "preview service connected");
        }

        @Override
        public void onServiceDisconnected(ComponentName name) {
            svcBinder = null;
        }
    };

    private final Runnable tracker = new Runnable() {
        @Override
        public void run() {
            if (!tracking) {
                return;
            }
            MockService.LocalBinder b = svcBinder;
            if (b != null && pageReady) {
                boolean running = b.isRunning();
                double la = b.getLatitude();
                double ln = b.getLongitude();
                boolean hasPos = running || Math.abs(la) > 1e-6 || Math.abs(ln) > 1e-6;
                if (hasPos) {
                    double[] g = toDisplay(la, ln);
                    webView.loadUrl(String.format(Locale.US, "javascript:setCurrent(%.6f,%.6f)", g[0], g[1]));
                    tvCoords.setText(String.format(Locale.US, "%s %.6f, %.6f",
                            running ? "当前位置" : "已停止于", g[0], g[1]));
                }
            }
            ui.postDelayed(this, 500);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_map);

        mode = getIntent().getStringExtra(EXTRA_MODE);
        if (mode == null) {
            mode = MODE_PICK;
        }
        lat = getIntent().getDoubleExtra("lat", lat);
        lng = Coord.normLng(getIntent().getDoubleExtra("lng", lng)); // 1.9.18：经度归一

        tvCoords = (TextView) findViewById(R.id.tvMapCoords);
        tvTitle = (TextView) findViewById(R.id.tvMapTitle);
        btnLayer = (Button) findViewById(R.id.btnMapLayer);
        btnPack = (Button) findViewById(R.id.btnMapPack);
        webView = (WebView) findViewById(R.id.webMap);

        layer = Prefs.getInt(this, Prefs.KEY_MAP_LAYER, 0);
        if (layer < 0 || layer >= LAYERS.length) {
            layer = 0;
        }
        // 初始坐标系按"地图中心"预判（与 JS 的 inChina 同一套多边形），JS 初始化后还会通过 onRegion 再确认一次
        activeSub = LAYERS[layer].subAt(lat, lng);
        layerGcj = activeSub.gcj();
        btnLayer.setText("图层：" + LAYERS[layer].shortName);

        boolean routeMode = MODE_ROUTE.equals(mode);
        boolean previewMode = MODE_PREVIEW.equals(mode);
        Button undo = (Button) findViewById(R.id.btnMapUndo);
        Button clear = (Button) findViewById(R.id.btnMapClear);
        Button confirm = (Button) findViewById(R.id.btnMapConfirm);
        Button center = (Button) findViewById(R.id.btnMapCenter);
        undo.setVisibility(routeMode ? View.VISIBLE : View.GONE);
        clear.setVisibility(routeMode ? View.VISIBLE : View.GONE);
        center.setVisibility(routeMode ? View.GONE : View.VISIBLE);
        confirm.setVisibility(previewMode ? View.GONE : View.VISIBLE);
        confirm.setText(routeMode ? "确定路线" : "确定选址");
        center.setText(previewMode ? "回到当前位置" : "回到图钉");
        if (routeMode) {
            tvTitle.setText("路线：在地图上依次点击途经点");
            tvCoords.setText("尚未选点");
        } else if (previewMode) {
            pathLats = getIntent().getDoubleArrayExtra("pathLats");
            pathLngs = getIntent().getDoubleArrayExtra("pathLngs");
            previewLabel = getIntent().getStringExtra("label");
            tvTitle.setText(previewLabel == null ? "已规划路线" : previewLabel);
            tvCoords.setText("等待位置…");
        }

        WebSettings s = webView.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setAllowFileAccess(true);
        s.setSupportZoom(false);
        s.setBuiltInZoomControls(false);
        s.setDisplayZoomControls(false);
        s.setLoadWithOverviewMode(true);
        s.setUseWideViewPort(true);
        // 全球瓦片服务（Esri / OSM）要求请求带可识别的 UA，顺便声明用途
        s.setUserAgentString(TileCache.UA);

        webView.addJavascriptInterface(new Bridge(), "Android");
        webView.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageFinished(WebView view, String url) {
                if (!pageReady) {
                    pageReady = true;
                    // 图层表 + 中国边界多边形随页面一起下发（Java 为单一真源）
                    view.loadUrl(String.format(Locale.US, "javascript:init(%f,%f,'%s',%d,%s,%s)",
                            lat, lng, mode, layer, jsString(layerSpecJson()), jsString(Geo.polygonsJson())));
                    if (MODE_PREVIEW.equals(mode)) {
                        drawPreviewPath();
                    }
                }
            }

            /** 所有瓦片请求走本地缓存层：先查缓存、再联网落盘，同坐标系源互为备援 */
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                if (request == null || request.getUrl() == null) {
                    return null;
                }
                String u = request.getUrl().toString();
                if (!(u.startsWith("https://") || u.startsWith("http://"))) {
                    return null;
                }
                return TileCache.serve(MapActivity.this, u);
            }
        });
        webView.loadUrl("file:///android_asset/map.html");
        if (!routeMode && !previewMode) {
            updateCoords();
        }
        sendOverlayAction(MockService.ACTION_OVERLAY_OFF); // 悬浮窗别盖住地图页的底部按钮

        undo.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                webView.loadUrl("javascript:undoRoutePoint()");
            }
        });
        clear.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                webView.loadUrl("javascript:clearRoute()");
            }
        });
        Button fav = (Button) findViewById(R.id.btnMapFav);
        fav.setVisibility(routeMode || previewMode ? View.GONE : View.VISIBLE);
        fav.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                saveFavoritePoint();
            }
        });
        confirm.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                confirmSelection();
            }
        });
        center.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                webView.loadUrl("javascript:" + (MODE_PREVIEW.equals(mode) ? "centerOnCurrent()" : "centerOnMarker()"));
            }
        });
        btnLayer.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                String[] names = new String[LAYERS.length];
                for (int i = 0; i < LAYERS.length; i++) {
                    names[i] = LAYERS[i].name;
                }
                new android.app.AlertDialog.Builder(MapActivity.this)
                        .setTitle("选择地图图层")
                        .setItems(names, new android.content.DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(android.content.DialogInterface d, int which) {
                                applyLayer(which);
                            }
                        })
                        .show();
            }
        });
        btnPack.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                // 先向页面要当前视野，再弹出离线包菜单（onBounds 回调里显示）
                webView.loadUrl("javascript:reportBounds()");
            }
        });
        btnLocate = (Button) findViewById(R.id.btnMapLocate);
        btnLocate.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                locateReal();
            }
        });

        if (previewMode) {
            // 服务此时通常已在跑；用 AUTO_CREATE 保证一定能连上（服务没跑时会创建一个空实例，解绑即销毁）
            svcBound = bindService(new Intent(this, MockService.class), conn, BIND_AUTO_CREATE);
            Log.d("MapActivity", "preview bindService=" + svcBound);
            tracking = true;
            ui.post(tracker);
        }
    }

    /** 把 WGS84 路网折线按当前图层的坐标系换算后交给 JS 画出，并自动缩放到整条路线 */
    private void drawPreviewPath() {
        if (pathLats == null || pathLngs == null || pathLats.length < 2) {
            return;
        }
        JSONArray arr = new JSONArray();
        try {
            for (int i = 0; i < pathLats.length; i++) {
                double[] g = toDisplay(pathLats[i], pathLngs[i]);
                JSONArray p = new JSONArray();
                p.put(g[0]);
                p.put(g[1]);
                arr.put(p);
            }
        } catch (Throwable ignore) {
            return;
        }
        webView.loadUrl("javascript:setPreviewPath(" + arr.toString() + ")");
    }

    private void confirmSelection() {
        Intent data = new Intent();
        if (MODE_ROUTE.equals(mode)) {
            if (routePoints.size() < 2) {
                Toast.makeText(this, "路线至少需要 2 个途经点", Toast.LENGTH_SHORT).show();
                return;
            }
            int n = routePoints.size();
            double[] lats = new double[n];
            double[] lngs = new double[n];
            for (int i = 0; i < n; i++) {
                lats[i] = routePoints.get(i)[0];
                lngs[i] = routePoints.get(i)[1];
            }
            data.putExtra("lats", lats);
            data.putExtra("lngs", lngs);
        } else {
            data.putExtra("lat", lat);
            data.putExtra("lng", lng);
        }
        data.putExtra("crs", layerGcj ? "gcj" : "wgs");
        setResult(RESULT_OK, data);
        finish();
    }

    /** 图钉当前位置存入收藏（1.9.2）：可填备注，坐标按当前图层坐标系记录 */
    private void saveFavoritePoint() {
        final String def = String.format(Locale.US, "地图点 %.4f,%.4f", lat, lng);
        final android.widget.LinearLayout wrap = new android.widget.LinearLayout(this);
        wrap.setOrientation(android.widget.LinearLayout.VERTICAL);
        wrap.setPadding(60, 30, 60, 0);
        final android.widget.EditText input = new android.widget.EditText(this);
        input.setHint("备注，如：公司楼下 / 家");
        input.setText(def);
        input.setSingleLine(true);
        input.setSelection(input.getText().length());
        wrap.addView(input);
        new android.app.AlertDialog.Builder(this)
                .setTitle("收藏这个位置")
                .setMessage(String.format(Locale.US, "%.6f, %.6f（%s）", lat, lng, layerGcj ? "GCJ-02" : "WGS84"))
                .setView(wrap)
                .setPositiveButton("保存", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int which) {
                        String name = input.getText().toString().replace('|', ' ').trim();
                        if (name.length() == 0) {
                            name = def;
                        }
                        java.util.List<String> list = Prefs.loadPoints(MapActivity.this);
                        String alt = "30";
                        String[] last = Prefs.loadLastInput(MapActivity.this);
                        if (last != null && last.length >= 3 && last[2].length() > 0) {
                            alt = last[2];
                        }
                        list.add(name + "|" + lng + "|" + lat + "|" + alt + "|" + (layerGcj ? 0 : 1));
                        Prefs.savePoints(MapActivity.this, list);
                        Toast.makeText(MapActivity.this, "已收藏：" + name, Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }


    private double[] toDisplay(double wgsLat, double wgsLng) {
        return layerGcj ? Coord.fromWgs84(wgsLat, wgsLng, Coord.GCJ02) : new double[]{wgsLat, wgsLng};
    }

    /** 把字符串变成可嵌进 javascript: 调用的 JS 字面量（单引号包裹，转义反斜杠与单引号） */
    static String jsString(String s) {
        return "'" + s.replace("\\", "\\\\").replace("'", "\\'").replace("\n", " ") + "'";
    }

    /** 切换图层：已选的点要在两种坐标系之间换算后重绘，否则图钉会偏几百米 */
    private void applyLayer(int which) {
        if (which == layer || !pageReady) {
            return;
        }
        layer = which;
        activeSub = LAYERS[layer].subAt(cLat != 0 ? cLat : lat, cLng != 0 ? cLng : lng);
        Prefs.saveInt(this, Prefs.KEY_MAP_LAYER, which);
        btnLayer.setText("图层：" + LAYERS[layer].shortName);
        setCrs(activeSub.gcj());
        webView.loadUrl("javascript:setLayer(" + which + ")");
        pushPoints();
    }

    /** 智能层随地图中心跨境（JS onRegion 通知）：坐标系变了就把已选的点换算过去 */
    private void applyRegionGcj(boolean gcj) {
        if (!pageReady || gcj == layerGcj) {
            return;
        }
        Log.d("MapActivity", "region crs -> " + (gcj ? "gcj" : "wgs"));
        setCrs(gcj);
        pushPoints();
    }

    /** 把图钉 / 途经点从当前坐标系换到目标坐标系（仅 GCJ-02 ↔ WGS84） */
    private void setCrs(boolean toGcj) {
        if (toGcj == layerGcj) {
            return;
        }
        boolean fromGcj = layerGcj;
        if (MODE_ROUTE.equals(mode)) {
            for (double[] p : routePoints) {
                double[] c = fromGcj ? Coord.toWgs84(p[0], p[1], Coord.GCJ02) : Coord.fromWgs84(p[0], p[1], Coord.GCJ02);
                p[0] = c[0];
                p[1] = c[1];
            }
        } else if (!MODE_PREVIEW.equals(mode)) {
            double[] c = fromGcj ? Coord.toWgs84(lat, lng, Coord.GCJ02) : Coord.fromWgs84(lat, lng, Coord.GCJ02);
            lat = c[0];
            lng = c[1];
        }
        layerGcj = toGcj;
    }

    /** 坐标系 / 图层变化后，把 Java 侧的点重新下发给页面重绘 */
    private void pushPoints() {
        if (MODE_ROUTE.equals(mode)) {
            JSONArray arr = new JSONArray();
            try {
                for (double[] p : routePoints) {
                    JSONArray q = new JSONArray();
                    q.put(p[0]);
                    q.put(p[1]);
                    arr.put(q);
                }
            } catch (Throwable ignore) {
                // 忽略
            }
            webView.loadUrl("javascript:setRoutePoints(" + arr.toString() + ")");
            updateRouteInfo();
        } else if (MODE_PREVIEW.equals(mode)) {
            drawPreviewPath();
        } else {
            updateCoords();
            webView.loadUrl(String.format(Locale.US, "javascript:setMarkerAt(%.6f,%.6f)", lat, lng));
        }
        // 坐标系变了，蓝点也要按新坐标系重画（不重新居中，避免把用户拖走的视野拉回来）
        if (realWgsLat != 0 || realWgsLng != 0) {
            showRealLocation(realWgsLat, realWgsLng, realAcc, false);
        }
    }

    // ------------------------------------------------------------ 离线包
    /** 页面回报视野后弹出：按当前图层把视野内"尚未保存"的瓦片拉到本地缓存（已保存的直接跳过） */
    private void showPackDialog() {
        if (packThread != null && packThread.isAlive()) {
            Toast.makeText(this, "离线包正在下载，请等它完成", Toast.LENGTH_SHORT).show();
            return;
        }
        final int maxZ = activeSub.max;
        int[][] ranges = {{10, 13}, {12, 15}, {14, 17}};
        String[] items = new String[ranges.length + 1];
        final int[] totals = new int[ranges.length];
        final int[] missing = new int[ranges.length];
        for (int i = 0; i < ranges.length; i++) {
            int zMin = ranges[i][0], zMax = Math.min(ranges[i][1], maxZ);
            int[] m = countMissing(zMin, zMax);
            totals[i] = m[0];
            missing[i] = m[1];
            String lvl = String.format(Locale.US, "%d–%d 级%s", zMin, zMax,
                    zMax < ranges[i][1] ? "（此图层最高 " + maxZ + " 级）" : "");
            if (m[0] == 0) {
                items[i] = lvl + "：当前视野没有瓦片";
            } else if (m[1] == 0) {
                items[i] = lvl + "：已全部保存（" + fmt(m[0]) + " 张），无需下载";
            } else if (m[0] > 20000) {
                items[i] = lvl + "：范围太大（超过 " + fmt(20000) + " 张），请放大地图";
            } else {
                items[i] = String.format(Locale.US, "%s：需下载 %s 张（已保存 %s 张）≈ %s",
                        lvl, fmt(m[1]), fmt(m[0] - m[1]), sizeText(m[1]));
            }
        }
        items[ranges.length] = String.format(Locale.US, "清空离线缓存（%s，%s 张）", sizeText(TileCache.count(this)), fmt(TileCache.count(this)));
        new android.app.AlertDialog.Builder(this)
                .setTitle("离线地图包 · 当前视野「" + LAYERS[layer].shortName + "」")
                .setItems(items, new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int which) {
                        if (which >= ranges.length) {
                            int n = TileCache.count(MapActivity.this);
                            TileCache.clear(MapActivity.this);
                            Toast.makeText(MapActivity.this, "已清空离线缓存：" + n + " 张", Toast.LENGTH_SHORT).show();
                            return;
                        }
                        if (totals[which] == 0) {
                            Toast.makeText(MapActivity.this, "当前视野在此级别下没有瓦片", Toast.LENGTH_SHORT).show();
                            return;
                        }
                        if (totals[which] > 20000) {
                            Toast.makeText(MapActivity.this, "范围太大，请放大地图或降低级别", Toast.LENGTH_LONG).show();
                            return;
                        }
                        if (missing[which] == 0) {
                            Toast.makeText(MapActivity.this, "该范围已全部保存，无需下载", Toast.LENGTH_SHORT).show();
                            return;
                        }
                        int zMax = Math.min(ranges[which][1], maxZ);
                        startPack(ranges[which][0], zMax, totals[which], missing[which]);
                    }
                })
                .show();
    }

    private static String fmt(int n) {
        return String.format(Locale.US, "%,d", n);
    }

    private static String sizeText(int tiles) {
        double mb = tiles * 25.0 / 1024.0;
        return String.format(Locale.US, mb >= 100 ? "%.0f MB" : "%.1f MB", mb);
    }

    private static String sizeText(long bytes) {
        double mb = bytes / 1048576.0;
        return String.format(Locale.US, mb >= 100 ? "%.0f MB" : "%.1f MB", mb);
    }

    /** 视野在 zMin..zMax 各级的瓦片数：返回 {总数, 其中尚未保存的张数}。
     *  底图或标注层任一缺失即算"未保存"；总数超过 20000 直接返回 {20001, 20001}（调用方按范围太大处理）。 */
    private int[] countMissing(int zMin, int zMax) {
        Sub sub = activeSub;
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

    /** 返回 {xMin, yMin, xMax, yMax}（显示坐标 → 瓦片号；GCJ 偏移对离线范围可忽略）。
     *  四周各多包"半个视野 + 1 张"：这样离线后在当前视野内任意缩小一级、轻微拖动或 Leaflet 预取视野外一圈时都不会露灰。 */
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

    /** 后台线程逐张拉取"尚未保存"的瓦片（已保存的跳过、不计入进度），进度写到地图页底部。
     *  expected = 需下载张数（与菜单显示一致），全部已保存时线程立即结束。 */
    private void startPack(final int zMin, final int zMax, final int total, final int expected) {
        final Sub sub = activeSub;
        final Context ctx = getApplicationContext();
        final int[][] ranges = new int[zMax - zMin + 1][];
        for (int z = zMin; z <= zMax; z++) {
            ranges[z - zMin] = tileRange(z);
        }
        final String label = String.format(Locale.US, "离线包 %d–%d 级", zMin, zMax);
        Runnable r = new Runnable() {
            @Override
            public void run() {
                int done = 0, ok = 0, skipped = 0;
                long t0 = System.currentTimeMillis();
                int subIdx = 0;
                for (int z = zMin; z <= zMax; z++) {
                    int[] r = ranges[z - zMin];
                    for (int x = r[0]; x <= r[2]; x++) {
                        for (int y = r[1]; y <= r[3]; y++) {
                            String url = TileCache.fill(sub.url, z, x, y, sub.sub, subIdx++);
                            String lbl = sub.labelUrl == null ? null
                                    : TileCache.fill(sub.labelUrl, z, x, y, sub.labelSub, subIdx++);
                            // 已保存的（底图 + 标注都在）直接跳过，不联网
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
                                ui.post(new Runnable() {
                                    @Override
                                    public void run() {
                                        tvCoords.setText(String.format(Locale.US, "%s：%s / %s 张", label, fmt(d), fmt(expected)));
                                    }
                                });
                            }
                        }
                    }
                }
                final int okF = ok, doneF = done, skipF = skipped;
                final long secs = (System.currentTimeMillis() - t0) / 1000;
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        if (isFinishing()) {
                            return;
                        }
                        String msg = doneF == 0
                                ? label + "：该范围已全部保存，无需下载"
                                : String.format(Locale.US, "%s完成：新下载 %d / %d 张，跳过已保存 %d 张，用时 %d s",
                                label, okF, doneF, skipF, secs);
                        Toast.makeText(MapActivity.this, msg, doneF == 0 ? Toast.LENGTH_SHORT : Toast.LENGTH_LONG).show();
                        if (MODE_ROUTE.equals(mode)) {
                            updateRouteInfo();
                        } else if (!MODE_PREVIEW.equals(mode)) {
                            updateCoords();
                        }
                    }
                });
                Log.d("MapActivity", "offline pack " + label + " ok=" + ok + "/" + done + " skipped=" + skipped
                        + " of " + total + " in " + secs + "s");
            }
        };
        packThread = new Thread(r, "offline-pack");
        packThread.start();
        tvCoords.setText(label + "：" + fmt(expected) + " 张待下载，准备中…");
    }

    private void updateCoords() {
        tvCoords.setText(String.format(Locale.US, "%.6f, %.6f", lat, lng));
    }

    // ------------------------------------------------------------ 实际位置
    /** 「实际位置」：模拟停止时现场定位；模拟运行中系统只会给假坐标，改为回放开始模拟前记录的真实位置 */
    private void locateReal() {
        if (!pageReady) {
            return;
        }
        if (MockService.isMockRunning()) {
            double[] r = Prefs.loadRealLocation(this);
            if (r == null) {
                Toast.makeText(this, "模拟运行中，系统返回的是模拟位置，且没有记录过真实位置", Toast.LENGTH_LONG).show();
                return;
            }
            showRealLocation(r[0], r[1], (float) r[2], true);
            long mins = Math.max(0, (System.currentTimeMillis() - (long) r[3]) / 60000);
            Toast.makeText(this, "模拟运行中：显示开始模拟前记录的实际位置（" + mins + " 分钟前）", Toast.LENGTH_LONG).show();
            return;
        }
        if (!RealLocation.hasPermission(this)) {
            requestPermissions(new String[]{android.Manifest.permission.ACCESS_FINE_LOCATION,
                    android.Manifest.permission.ACCESS_COARSE_LOCATION}, REQ_LOC);
            return;
        }
        tvCoords.setText("正在获取实际位置…");
        RealLocation.request(this, 6000, new RealLocation.Callback() {
            @Override
            public void onLocation(android.location.Location loc) {
                if (isFinishing()) {
                    return;
                }
                if (loc == null) {
                    Toast.makeText(MapActivity.this, "未获取到实际位置：请打开定位（GPS）后到开阔处重试", Toast.LENGTH_LONG).show();
                    if (!MODE_PREVIEW.equals(mode)) {
                        updateCoords();
                    }
                    return;
                }
                Prefs.saveRealLocation(MapActivity.this, loc.getLatitude(), loc.getLongitude(), loc.getAccuracy(), loc.getTime());
                showRealLocation(loc.getLatitude(), loc.getLongitude(), loc.getAccuracy(), true);
                Toast.makeText(MapActivity.this, loc.getTime() < System.currentTimeMillis() - 120000
                        ? "使用系统最近一次记录的实际位置" : "已定位到实际位置", Toast.LENGTH_SHORT).show();
            }
        });
    }

    /** WGS84 → 当前图层坐标后交给 JS 画蓝点并居中（不动图钉，不改选址结果） */
    private void showRealLocation(double wgsLat, double wgsLng, float acc, boolean pan) {
        realWgsLat = wgsLat;
        realWgsLng = wgsLng;
        realAcc = acc;
        double[] g = toDisplay(wgsLat, wgsLng);
        webView.loadUrl(String.format(Locale.US, "javascript:locateMe(%.6f,%.6f,%.0f,%s)",
                g[0], g[1], acc <= 0 ? 20 : acc, pan ? "true" : "false"));
        if (pan && !MODE_PREVIEW.equals(mode)) {
            tvCoords.setText(String.format(Locale.US, "实际位置 %.6f, %.6f（±%.0f m）", g[0], g[1], acc <= 0 ? 20 : acc));
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_LOC) {
            if (grantResults.length > 0 && grantResults[0] == android.content.pm.PackageManager.PERMISSION_GRANTED) {
                locateReal();
            } else {
                Toast.makeText(this, "需要定位权限才能获取实际位置", Toast.LENGTH_LONG).show();
            }
        }
    }

    /** JS -> Native：单点模式每次点击 / 拖动结束回调（坐标为当前图层坐标系：高德=GCJ-02，全球=WGS84） */
    private final class Bridge {
        /** JS 侧图层已切换的通知；图层真源在 Java（applyLayer），这里只记录日志 */
        @JavascriptInterface
        public void onLayer(final String i) {
            Log.d("MapActivity", "layer now " + i);
        }

        /** 智能层按地图中心判定出的区域与坐标系（cn/abroad + gcj/wgs）；坐标系变化时换算已选点 */
        @JavascriptInterface
        public void onRegion(final String region, final String crs) {
            Log.d("MapActivity", "region=" + region + " crs=" + crs);
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    applyRegionGcj("gcj".equals(crs));
                }
            });
        }

        /** reportBounds() 回传视野：W,S,E,N + 中心；随后弹离线包菜单 */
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
                        activeSub = LAYERS[layer].subAt(cLat, cLng);
                    } catch (Throwable ignore) {
                        return;
                    }
                    showPackDialog();
                }
            });
        }

        @JavascriptInterface
        public void onPick(final String la, final String ln) {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    try {
                        lat = Double.parseDouble(la);
                        lng = Coord.normLng(Double.parseDouble(ln));
                        updateCoords();
                    } catch (Throwable ignore) {
                        // 忽略非法值
                    }
                }
            });
        }

        /** 路线模式：点列整体回传，形如 [[lat,lng],[lat,lng],...] */
        @JavascriptInterface
        public void onRoute(final String json) {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    routePoints.clear();
                    try {
                        JSONArray arr = new JSONArray(json);
                        for (int i = 0; i < arr.length(); i++) {
                            JSONArray p = arr.getJSONArray(i);
                            routePoints.add(new double[]{p.getDouble(0), Coord.normLng(p.getDouble(1))});
                        }
                    } catch (Throwable ignore) {
                        // 忽略
                    }
                    updateRouteInfo();
                }
            });
        }
    }

    private void updateRouteInfo() {
        int n = routePoints.size();
        if (n == 0) {
            tvCoords.setText("尚未选点");
            return;
        }
        double meters = 0;
        for (int i = 1; i < n; i++) {
            meters += distanceMeters(routePoints.get(i - 1)[0], routePoints.get(i - 1)[1],
                    routePoints.get(i)[0], routePoints.get(i)[1]);
        }
        tvCoords.setText(String.format(Locale.US, "%d 点 · %s", n, meters >= 1000
                ? String.format(Locale.US, "%.1f km", meters / 1000.0)
                : String.format(Locale.US, "%.0f m", meters)));
        tvTitle.setText(String.format(Locale.US, "路线：依次点击途经点（已选 %d）", n));
    }

    /** Haversine 距离（米） */
    static double distanceMeters(double lat1, double lng1, double lat2, double lng2) {
        double r = 6371000.0;
        double dLat = Math.toRadians(lat2 - lat1);
        double dLng = Math.toRadians(lng2 - lng1);
        double a = Math.sin(dLat / 2) * Math.sin(dLat / 2)
                + Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2))
                * Math.sin(dLng / 2) * Math.sin(dLng / 2);
        return 2 * r * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a));
    }

    @Override
    public void onBackPressed() {
        setResult(RESULT_CANCELED);
        super.onBackPressed();
    }

    @Override
    protected void onDestroy() {
        tracking = false;
        ui.removeCallbacks(tracker);
        if (svcBound) {
            try {
                unbindService(conn);
            } catch (Throwable ignore) {
                // 忽略
            }
            svcBound = false;
        }
        svcBinder = null;
        sendOverlayAction(MockService.ACTION_OVERLAY_ON); // 回到主界面时恢复悬浮窗
        if (webView != null) {
            webView.loadUrl("about:blank");
            webView.destroy();
            webView = null;
        }
        super.onDestroy();
    }

    /** 服务未运行时它收到这个 action 会自行 stopSelf，不会留下空通知 */
    private void sendOverlayAction(String action) {
        try {
            startService(new Intent(this, MockService.class).setAction(action));
        } catch (Throwable ignore) {
            // 后台启动受限等极端情况：忽略，不影响地图功能
        }
    }
}
