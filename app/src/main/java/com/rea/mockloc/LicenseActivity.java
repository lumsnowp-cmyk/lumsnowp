package com.rea.mockloc;

import android.animation.ObjectAnimator;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.View;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.OvershootInterpolator;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

/** 启动首屏：安装后第一件事就是填写授权密钥。已授权时无感直达主界面。 */
public class LicenseActivity extends Activity {

    private final Handler ui = new Handler(Looper.getMainLooper());
    private boolean finished = false;

    private View iconWrap;
    private View headWrap;
    private LinearLayout cardDevice;
    private LinearLayout cardKey;
    private View footerWrap;
    private TextView tvDevice;
    private TextView tvMessage;
    private TextView tvVersion;
    private EditText etKey;
    private Button btnCopyDevice;
    private Button btnPaste;
    private Button btnActivate;
    private TextView tvGetKey;
    private Button btnEnter;
    private ProgressBar progress;
    private View activeContent;
    private View successOverlay;
    private TextView tvSuccessInfo;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_license);
        bindViews();

        // v1.9.1 L1 加固：签名/完整性被破坏时给出明确提示并禁用激活，避免静默卡住
        int integrity = Integrity.status(this);
        if (integrity != Integrity.OK) {
            Toast.makeText(this, Integrity.statusText(integrity), Toast.LENGTH_LONG).show();
            btnActivate.setEnabled(false);
            btnPaste.setEnabled(false);
        }

        String dev = License.deviceCode(this);
        tvDevice.setText(LicenseCodec.prettyDev(dev));
        tvVersion.setText("定位模拟器 · " + versionName());

        // 已授权：直接进入主界面（不做任何闪烁）
        if (License.isActivated(this)) {
            goMain(false);
            return;
        }

        String blocked = License.blockedReason(this);
        if (!TextUtils.isEmpty(blocked)) {
            showMessage("授权已被授权端拒绝：" + blocked, true);
        }
        String extra = getIntent() == null ? null : getIntent().getStringExtra("reason");
        if (!TextUtils.isEmpty(extra)) {
            showMessage(extra, true);
        }
        setupAnimations();
        setupClicks(dev);
    }

    private String versionName() {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Exception e) {
            return "v1.9.1";
        }
    }

    private void bindViews() {
        activeContent = findViewById(R.id.licActiveContent);
        successOverlay = findViewById(R.id.licSuccessOverlay);
        iconWrap = findViewById(R.id.licIconWrap);
        headWrap = findViewById(R.id.licHeadWrap);
        cardDevice = (LinearLayout) findViewById(R.id.licCardDevice);
        cardKey = (LinearLayout) findViewById(R.id.licCardKey);
        footerWrap = findViewById(R.id.licFooter);
        tvDevice = (TextView) findViewById(R.id.tvDeviceCode);
        tvMessage = (TextView) findViewById(R.id.tvLicenseMessage);
        tvVersion = (TextView) findViewById(R.id.tvLicenseVersion);
        etKey = (EditText) findViewById(R.id.etLicenseKey);
        btnCopyDevice = (Button) findViewById(R.id.btnCopyDevice);
        btnPaste = (Button) findViewById(R.id.btnPasteKey);
        btnActivate = (Button) findViewById(R.id.btnActivate);
        tvGetKey = (TextView) findViewById(R.id.tvGetKey);
        btnEnter = (Button) findViewById(R.id.btnEnterApp);
        progress = (ProgressBar) findViewById(R.id.licProgress);
        tvSuccessInfo = (TextView) findViewById(R.id.tvSuccessInfo);
    }

    // ------------------------------------------------------------ 动效

    private void setupAnimations() {
        View[] cards = {iconWrap, headWrap, cardDevice, cardKey, footerWrap};
        for (int i = 0; i < cards.length; i++) {
            View v = cards[i];
            v.setAlpha(0f);
            v.setTranslationY(42f);
            v.animate().alpha(1f).translationY(0f)
                    .setStartDelay(70L + i * 95L)
                    .setDuration(460L)
                    .setInterpolator(new DecelerateInterpolator(1.4f))
                    .start();
        }
        ObjectAnimator breatheX = ObjectAnimator.ofFloat(iconWrap, "scaleX", 1f, 1.055f, 1f);
        breatheX.setDuration(2600L);
        breatheX.setRepeatCount(ValueAnimator.INFINITE);
        breatheX.start();
        ObjectAnimator breatheY = ObjectAnimator.ofFloat(iconWrap, "scaleY", 1f, 1.055f, 1f);
        breatheY.setDuration(2600L);
        breatheY.setRepeatCount(ValueAnimator.INFINITE);
        breatheY.start();
    }

    private void press(final View v) {
        v.animate().scaleX(0.955f).scaleY(0.955f).setDuration(90)
                .withEndAction(new Runnable() {
                    @Override
                    public void run() {
                        v.animate().scaleX(1f).scaleY(1f).setDuration(160)
                                .setInterpolator(new OvershootInterpolator(1.6f)).start();
                    }
                }).start();
    }

    private void shake(View v) {
        ObjectAnimator.ofFloat(v, "translationX", 0f, -14f, 13f, -9f, 8f, -4f, 3f, 0f)
                .setDuration(430).start();
    }

    // ------------------------------------------------------------ 交互

    private void setupClicks(final String dev) {
        btnCopyDevice.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                press(v);
                copyDevice(dev);
                btnCopyDevice.setText("已复制 ✓");
                ui.postDelayed(new Runnable() {
                    @Override
                    public void run() {
                        if (!finished) {
                            btnCopyDevice.setText("复制设备码");
                        }
                    }
                }, 1600);
                Toast.makeText(LicenseActivity.this, "设备码已复制，发给管理员获取密钥", Toast.LENGTH_SHORT).show();
            }
        });

        // 「获取授权密钥 ›」：一键复制设备码并提示下一步，收到密钥后粘贴激活
        tvGetKey.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                press(v);
                copyDevice(dev);
                Toast.makeText(LicenseActivity.this, "设备码已复制，发给管理员获取密钥", Toast.LENGTH_SHORT).show();
                showMessage("设备码已复制：" + LicenseCodec.prettyDev(dev)
                        + "\n把它发给管理员换取授权密钥 → 收到后点「粘贴密钥」→「激活并进入」", false);
            }
        });

        btnPaste.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                press(v);
                ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm != null && cm.getPrimaryClip() != null && cm.getPrimaryClip().getItemCount() > 0) {
                    CharSequence text = cm.getPrimaryClip().getItemAt(0).getText();
                    if (text != null) {
                        etKey.setText(text.toString().trim());
                        etKey.setSelection(etKey.getText().length());
                        showMessage("已粘贴，点「激活并进入」完成授权", false);
                    }
                } else {
                    showMessage("剪贴板里没有内容", true);
                }
            }
        });

        btnActivate.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                press(v);
                doActivate(dev);
            }
        });

        btnEnter.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                press(v);
                goMain(true);
            }
        });
    }

    /** 复制本机设备码到剪贴板（「复制设备码」与「获取授权密钥 ›」共用）。 */
    private void copyDevice(String dev) {
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText("device_code", dev));
        }
    }

    private void doActivate(final String dev) {
        final String raw = etKey.getText().toString();
        if (TextUtils.isEmpty(raw.trim())) {
            fail("请先填写授权密钥");
            return;
        }
        progress.setVisibility(View.VISIBLE);
        btnActivate.setEnabled(false);
        btnActivate.setText("正在核验…");
        showMessage("正在校验授权密钥…", false);

        new Thread(new Runnable() {
            @Override
            public void run() {
                // 1) 本地格式 / 设备码校验
                try {
                    LicenseCodec.KeyInfo info = LicenseCodec.parseKey(raw);
                    if (!info.matchesDevice(dev)) {
                        throw new IllegalArgumentException("该密钥绑定的是其他设备\n本机设备码：" + LicenseCodec.prettyDev(dev));
                    }
                } catch (final Exception e) {
                    postFail(e.getMessage() == null ? "密钥无效" : e.getMessage());
                    return;
                }
                // 2) 本地验签通过 → 写入本地激活记录（纯离线激活，不联网）
                try {
                    License.activate(LicenseActivity.this, raw);
                    final License.Activation a = License.current(LicenseActivity.this);
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            if (!finished) {
                                showSuccess(a, dev);
                            }
                        }
                    });
                } catch (final Exception e) {
                    postFail(e.getMessage() == null ? "激活失败" : e.getMessage());
                }
            }
        }, "license-activate").start();
    }

    private void postFail(final String msg) {
        ui.post(new Runnable() {
            @Override
            public void run() {
                if (!finished) {
                    fail(msg);
                }
            }
        });
    }

    private void fail(String msg) {
        progress.setVisibility(View.GONE);
        btnActivate.setEnabled(true);
        btnActivate.setText("激活并进入");
        showMessage(msg, true);
        shake(etKey);
    }

    private void showMessage(String msg, boolean error) {
        tvMessage.setText(msg);
        tvMessage.setTextColor(getResources().getColor(error ? R.color.lic_error : R.color.lic_hint));
        tvMessage.setAlpha(0f);
        tvMessage.animate().alpha(1f).setDuration(220).start();
    }

    private void showSuccess(License.Activation a, String dev) {
        progress.setVisibility(View.GONE);
        String type = a == null || a.info == null ? "授权" : LicenseCodec.kindName(a.info.kind) + "授权";
        String info = "设备码 " + LicenseCodec.prettyDev(dev) + "\n"
                + (a == null || a.isPermanent() ? "长期有效" : "有效期至 " + a.expiresText());
        tvSuccessInfo.setText(type + "已激活\n" + info);

        activeContent.animate().alpha(0f).translationY(-24f).setDuration(300).start();
        successOverlay.setVisibility(View.VISIBLE);
        successOverlay.setAlpha(0f);
        successOverlay.setScaleX(0.88f);
        successOverlay.setScaleY(0.88f);
        successOverlay.animate().alpha(1f).scaleX(1f).scaleY(1f)
                .setDuration(460).setInterpolator(new OvershootInterpolator(1.2f)).start();

        ui.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (!finished) {
                    goMain(true);
                }
            }
        }, 1800);
    }

    private void goMain(boolean animated) {
        if (finished) {
            return;
        }
        finished = true;
        Intent i = new Intent(this, MainActivity.class);
        i.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_NEW_TASK);
        startActivity(i);
        finish();
        if (!animated) {
            overridePendingTransition(0, 0);
        }
    }

    @Override
    protected void onDestroy() {
        finished = true;
        ui.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    @Override
    public void onBackPressed() {
        // 未授权时不允许返回绕过（按 Home 直接退到桌面）
        if (License.isActivated(this)) {
            goMain(false);
        } else {
            Intent home = new Intent(Intent.ACTION_MAIN);
            home.addCategory(Intent.CATEGORY_HOME);
            home.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(home);
        }
    }
}