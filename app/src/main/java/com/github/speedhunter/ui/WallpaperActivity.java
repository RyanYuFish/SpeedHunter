package com.github.speedhunter.ui;

import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.net.wifi.p2p.WifiP2pDevice;
import android.net.wifi.p2p.WifiP2pGroup;
import android.net.wifi.p2p.WifiP2pInfo;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.activity.result.ActivityResult;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AppCompatActivity;

import com.github.speedhunter.R;
import com.github.speedhunter.ota.CarNet;
import com.github.speedhunter.ota.CarP2p;
import com.github.speedhunter.ota.OtaSocketPusher;
import com.github.speedhunter.ota.WallpaperSocketPusher;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.progressindicator.LinearProgressIndicator;
import com.yalantis.ucrop.UCrop;

import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * 仪表壁纸推送二级页（自原底栏 Tab 迁入「应用」Tab 车模替换分区）。
 *
 * <p>① 连接：Wi-Fi Direct 扫描/连接（{@link CarP2p}）+ 系统 WLAN + 探测 10950；<br>
 * ② 裁切：uCrop，裁了哪张就推哪张；<br>
 * ③ 打包并推送，或直接选现成 ZIP。</p>
 */
public final class WallpaperActivity extends AppCompatActivity {

    private File staged;
    private File croppedSmall;
    private File croppedBig;
    private Uri pendingSrc;
    private boolean cropBigNext;
    private CarP2p p2p;
    private P2pAccess p2pAccess;
    private volatile boolean p2pConnected;
    private String connectedPeerMac;
    private WifiP2pDevice selectedP2p;
    private List<WifiP2pDevice> lastPeers = new ArrayList<>();

    private TextView fileLabel;
    private TextView linkStatus;
    private TextView progressText;
    private LogPane logPane;
    private LinearProgressIndicator progress;
    private MaterialButton send;
    private MaterialButton packPush;
    private MaterialButton btnP2pScan, btnP2pDisconnect;
    private LinearLayout peerList;
    private ImageView pvSmall;
    private ImageView pvBig;
    private final Handler main = new Handler(Looper.getMainLooper());

    private final ActivityResultLauncher<Intent> cropLauncher =
            registerForActivityResult(new ActivityResultContracts.StartActivityForResult(),
                    this::onCropResult);

    private final ActivityResultLauncher<String> pickZip = registerForActivityResult(
            new ActivityResultContracts.GetContent(), uri -> {
                if (uri != null) {
                    stageZip(uri);
                }
            });

    private final ActivityResultLauncher<String> pickImage = registerForActivityResult(
            new ActivityResultContracts.GetContent(), uri -> {
                if (uri != null) {
                    pendingSrc = uri;
                    startCrop();
                }
            });

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_wallpaper);
        BackGestureCompat.install(this);
        EdgeToEdge.setup(this, findViewById(R.id.wallpaper_root));

        findViewById(R.id.btn_back).setOnClickListener(v -> finish());

        fileLabel = findViewById(R.id.wallpaper_file);
        linkStatus = findViewById(R.id.wp_link_status);
        progressText = findViewById(R.id.wallpaper_progress_text);
        progress = findViewById(R.id.wallpaper_progress);
        logPane = LogPane.attach(findViewById(R.id.wallpaper_root), R.id.wallpaper_log, 600, null);
        send = findViewById(R.id.wallpaper_send);
        packPush = findViewById(R.id.wallpaper_pack_push);
        btnP2pScan = findViewById(R.id.wp_p2p_scan);
        btnP2pDisconnect = findViewById(R.id.wp_p2p_disconnect);
        peerList = findViewById(R.id.wp_peer_list);
        pvSmall = findViewById(R.id.wallpaper_preview_small);
        pvBig = findViewById(R.id.wallpaper_preview_big);

        findViewById(R.id.wallpaper_clear_log).setOnClickListener(v -> logPane.clear());

        p2pAccess = new P2pAccess(this, message -> {
            linkStatus.setText(message);
            append(message);
        });
        btnP2pScan.setOnClickListener(v -> {
            if (p2p != null && p2p.isScanning()) {
                p2p.stopScan();
                linkStatus.setText("已停止扫描");
                updateP2pButtons();
            } else {
                p2pScan();
            }
        });
        btnP2pDisconnect.setOnClickListener(v -> {
            if (p2p == null) return;
            if (p2p.isConnecting()) {
                p2p.stopConnect();
                linkStatus.setText("已停止连接，可重新扫描后再连");
            } else {
                p2p.disconnect();
                linkStatus.setText("已请求断开 P2P 组");
            }
            p2pConnected = false;
            connectedPeerMac = null;
            if (lastPeers != null) showPeers(lastPeers);
            updateP2pButtons();
        });
        findViewById(R.id.wp_probe).setOnClickListener(v -> probeLink());
        findViewById(R.id.wp_open_wifi).setOnClickListener(
                v -> CarNet.openSystemWifiSettings(this));

        findViewById(R.id.wallpaper_crop_big).setOnClickListener(v -> {
            cropBigNext = true;
            pickImage.launch("image/*");
        });
        findViewById(R.id.wallpaper_crop_small).setOnClickListener(v -> {
            cropBigNext = false;
            pickImage.launch("image/*");
        });
        packPush.setOnClickListener(v -> packAndPush());

        findViewById(R.id.wallpaper_pick).setOnClickListener(v -> pickZip.launch("application/zip"));
        send.setEnabled(false);
        send.setOnClickListener(v -> pushStaged());

        append("① Wi-Fi Direct 扫描连接仪表（跨车辆通用），或用系统 WLAN 直连");
        append("② 「选大图 / 选小图」裁切（定尺 1024×600 与 307×460）");
        append("③ 「打包并推送」—— 只裁了哪张就只推哪张");
        append("★ 车机 10950 是单客户端，官方 App 占用时连不上");
        append("结果以仪表屏幕为准（静默 ≠ 失败）");
        refreshState();
        updateP2pButtons();
        handleAuto(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleAuto(intent);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (p2pAccess != null) p2pAccess.onResume();
        ensureP2p();
        if (p2p != null) p2p.refreshGroup();
    }

    @Override
    protected void onDestroy() {
        if (p2p != null) {
            p2p.close();
            p2p = null;
        }
        if (p2pAccess != null) p2pAccess.close();
        super.onDestroy();
    }

    // ==================== ① Wi-Fi Direct ====================

    private void p2pScan() {
        if (p2pAccess == null) return;
        p2pAccess.run(this::scanNow);
    }

    /** 进入页面即建立监听，与其他页面共享系统 P2P 组状态。 */
    private void ensureP2p() {
        if (p2p == null) {
            try {
                p2p = new CarP2p(this, main, new CarP2p.Listener() {
                    @Override
                    public void onLine(String line) {
                        append(line);
                    }

                    @Override
                    public void onPeers(List<WifiP2pDevice> peers) {
                        showPeers(peers);
                    }

                    @Override
                    public void onGroup(WifiP2pInfo info, WifiP2pGroup group) {
                        String go = (info != null && info.groupOwnerAddress != null)
                                ? info.groupOwnerAddress.getHostAddress() : "?";
                        p2pConnected = info != null && info.groupFormed;
                        connectedPeerMac = p2pConnected && group != null && group.getOwner() != null
                                ? group.getOwner().deviceAddress
                                : (p2pConnected && selectedP2p != null ? selectedP2p.deviceAddress : null);
                        if (lastPeers != null) showPeers(lastPeers);
                        updateP2pButtons();
                        if (!p2pConnected) {
                            linkStatus.setText("P2P 已断开，可重新扫描连接");
                            return;
                        }
                        linkStatus.setText("P2P 已连接 · 组主 " + go);
                        append("P2P 已连接，组主 " + go);
                        new Thread(() -> {
                            String host = CarNet.resolveCarHost(WallpaperSocketPusher.PORT);
                            main.post(() -> {
                                linkStatus.setText("P2P 已连接\n组主：" + go + "\n车机地址：" + host);
                                append("车机地址探测：" + host);
                            });
                        }, "wp-go-probe").start();
                    }
                });
            } catch (Throwable t) {
                append("P2P 初始化失败：" + t.getMessage());
            }
        }
    }

    private void scanNow() {
        ensureP2p();
        if (p2p == null) return;
        linkStatus.setText("扫描中，等待仪表发现结果…");
        append("=== Wi-Fi Direct 扫描车机设备 ===");
        updateP2pButtons();
        p2p.scan();
    }

    private void showPeers(List<WifiP2pDevice> peers) {
        lastPeers = peers == null ? new ArrayList<>() : new ArrayList<>(peers);
        peerList.removeAllViews();
        if (peers == null || peers.isEmpty()) {
            linkStatus.setText(p2p != null && p2p.isConnecting()
                    ? "正在连接仪表，请稍候…（可点「停止连接」取消）"
                    : p2p != null && p2p.isScanning()
                    ? "扫描中，等待仪表发现结果…"
                    : "未发现设备；确认仪表处于 OTA Update，且手机定位与 WLAN 已开启。");
            updateP2pButtons();
            return;
        }
        boolean stillThere = false;
        if (selectedP2p != null && selectedP2p.deviceAddress != null) {
            for (WifiP2pDevice d : peers) {
                if (selectedP2p.deviceAddress.equalsIgnoreCase(d.deviceAddress)) {
                    stillThere = true;
                    break;
                }
            }
        }
        if (!stillThere) {
            selectedP2p = null;
            for (WifiP2pDevice d : peers) {
                if (CarP2p.isCarName(d.deviceName)) {
                    selectedP2p = d;
                    break;
                }
            }
            if (selectedP2p == null) selectedP2p = peers.get(0);
        }
        final WifiP2pDevice target = selectedP2p;
        for (final WifiP2pDevice d : peers) {
            View row = getLayoutInflater().inflate(R.layout.view_peer_row, peerList, false);
            ((TextView) row.findViewById(R.id.peer_name)).setText(
                    d.deviceName == null ? "(无名设备)" : d.deviceName);
            ((TextView) row.findViewById(R.id.peer_mac)).setText(
                    d.deviceAddress == null ? "MAC 未知" : d.deviceAddress);
            boolean isCar = CarP2p.isCarName(d.deviceName);
            ((TextView) row.findViewById(R.id.peer_state)).setText(
                    isCar ? "仪表设备 · 优先连接"
                            : (d.status == WifiP2pDevice.CONNECTED ? "已连接" : "可用"));
            final MaterialButton btn = row.findViewById(R.id.peer_connect);
            final boolean connectingThis = p2p != null && p2p.isConnecting() && d == target;
            final boolean connectedThis = p2pConnected && (connectedPeerMac == null
                    ? d == target : connectedPeerMac.equalsIgnoreCase(d.deviceAddress));
            btn.setText(connectedThis ? "断开" : connectingThis ? "停止连接"
                    : d == target ? "连接" : "选择");
            View.OnClickListener act = v -> {
                if (connectedThis) {
                    if (p2p != null) p2p.disconnect();
                    p2pConnected = false;
                    connectedPeerMac = null;
                    linkStatus.setText("已请求断开 P2P 组");
                    updateP2pButtons();
                    main.postDelayed(() -> { if (p2p != null) showPeers(lastPeers); }, 400);
                    return;
                }
                if (connectingThis) {
                    if (p2p != null) p2p.stopConnect();
                    linkStatus.setText("已停止连接，可重新扫描后再连");
                    updateP2pButtons();
                    return;
                }
                selectedP2p = d;
                append("连接 " + d.deviceName + " …");
                linkStatus.setText("已请求连接 "
                        + (d.deviceName == null ? d.deviceAddress : d.deviceName)
                        + "，等待系统建组…（按钮已变为「停止连接」）");
                if (p2p != null && p2pAccess != null) {
                    p2pAccess.run(() -> p2p.connect(d));
                }
                main.postDelayed(WallpaperActivity.this::updateP2pButtons, 300);
            };
            row.setOnClickListener(act);
            btn.setOnClickListener(act);
            peerList.addView(row);
        }
        linkStatus.setText("发现 " + peers.size() + " 台，已选 "
                + (target.deviceName == null ? target.deviceAddress : target.deviceName));
        updateP2pButtons();
    }

    private void updateP2pButtons() {
        if (btnP2pScan == null || btnP2pDisconnect == null) return;
        boolean scanning = p2p != null && p2p.isScanning();
        boolean connecting = p2p != null && p2p.isConnecting();
        btnP2pScan.setText(scanning ? "停止扫描" : "扫描仪表");
        btnP2pScan.setIconResource(scanning ? R.drawable.ic_clear : R.drawable.ic_search);
        btnP2pDisconnect.setText("停止连接");
        btnP2pDisconnect.setEnabled(p2pConnected || connecting || scanning);
    }

    private void probeLink() {
        append("探测车机:" + WallpaperSocketPusher.PORT + " …");
        linkStatus.setText("探测中…");
        new Thread(() -> {
            String host = CarNet.resolveCarHost(WallpaperSocketPusher.PORT);
            OtaSocketPusher.setResolvedCarHost(host);
            boolean ok = CarNet.portOpen(host, WallpaperSocketPusher.PORT, 2000, null);
            main.post(() -> linkStatus.setText(ok
                    ? "✔ " + host + ":" + WallpaperSocketPusher.PORT + " 已监听，可推送"
                    : "✖ " + host + ":" + WallpaperSocketPusher.PORT
                    + " 未监听（官方 App 占用？或未连接仪表）"));
        }, "wp-probe").start();
    }

    // ==================== ② 裁切（uCrop） ====================

    private void startCrop() {
        try {
            int w = cropBigNext ? WallpaperSocketPusher.BIG_W : WallpaperSocketPusher.SMALL_W;
            int h = cropBigNext ? WallpaperSocketPusher.BIG_H : WallpaperSocketPusher.SMALL_H;
            File dst = File.createTempFile(cropBigNext ? "wp2_" : "wp1_", ".png", getCacheDir());
            try (FileOutputStream fos = new FileOutputStream(dst)) {
                fos.flush();
            }
            UCrop.of(pendingSrc, Uri.fromFile(dst))
                    .withAspectRatio((float) w / h, 1f)
                    .withMaxResultSize(w, h)
                    .start(this, cropLauncher);
            linkStatus.setText("裁切中（" + w + "×" + h + "）…");
        } catch (Exception e) {
            linkStatus.setText("启动裁切失败：" + e);
        }
    }

    private void onCropResult(ActivityResult result) {
        Intent data = result.getData();
        if (result.getResultCode() == UCrop.RESULT_ERROR) {
            Throwable err = UCrop.getError(data);
            append("裁切失败：" + (err == null ? "未知错误" : err.getMessage()));
            return;
        }
        if (result.getResultCode() != RESULT_OK) {
            append("已取消裁切");
            return;
        }
        Uri out = UCrop.getOutput(data);
        if (out == null || out.getPath() == null) {
            append("裁切未返回图片（resultCode=" + result.getResultCode() + "）");
            return;
        }
        File f = new File(out.getPath());
        Bitmap bm = BitmapFactory.decodeFile(f.getAbsolutePath());
        if (bm == null) {
            append("裁切输出读取失败：" + out.getPath());
            return;
        }
        if (cropBigNext) {
            croppedBig = f;
            pvBig.setImageBitmap(bm);
        } else {
            croppedSmall = f;
            pvSmall.setImageBitmap(bm);
        }
        refreshState();
    }

    private void refreshState() {
        boolean hasSmall = croppedSmall != null;
        boolean hasBig = croppedBig != null;
        packPush.setEnabled(hasSmall || hasBig);
        if (!hasSmall && !hasBig) return;
        if (hasSmall && hasBig) {
            linkStatus.setText("小图 + 大图 就绪，可打包推送");
        } else if (hasSmall) {
            linkStatus.setText("只有小图，将只推 1.png");
        } else {
            linkStatus.setText("只有大图，将只推 2.png");
        }
    }

    // ==================== ③ 打包 / 推送 ====================

    private void packAndPush() {
        new Thread(() -> {
            try {
                File out = new File(getCacheDir(), "wallpaper.zip");
                WallpaperSocketPusher.pack(croppedSmall, croppedBig, out);
                main.post(() -> {
                    staged = out;
                    fileLabel.setText(out.getName() + "  " + out.length() / 1024 + " KB\n"
                            + WallpaperSocketPusher.describe(out));
                    pushStaged();
                });
            } catch (Exception e) {
                main.post(() -> append("打包失败：" + e));
            }
        }, "wp-pack").start();
    }

    private void stageZip(Uri uri) {
        new Thread(() -> {
            try {
                File f = OtaSocketPusher.copyFromUri(this, uri);
                String desc = WallpaperSocketPusher.describe(f);
                main.post(() -> {
                    staged = f;
                    fileLabel.setText(f.getName() + "  " + f.length() / 1024 + " KB"
                            + (desc.isEmpty() ? "" : "\n" + desc));
                    send.setEnabled(true);
                });
            } catch (Exception e) {
                main.post(() -> append("拷贝失败：" + e));
            }
        }, "wp-stage").start();
    }

    private void pushStaged() {
        final File zip = staged;
        if (zip == null) {
            append("还没选包");
            return;
        }
        String err = WallpaperSocketPusher.validate(zip);
        if (err != null) {
            append(err);
            return;
        }
        send.setEnabled(false);
        packPush.setEnabled(false);
        progress.setVisibility(View.VISIBLE);
        progress.setProgress(0);
        progressText.setText("推送中 0%");
        logPane.clear();
        new Thread(() -> {
            String host = CarNet.resolveCarHost(WallpaperSocketPusher.PORT);
            OtaSocketPusher.setResolvedCarHost(host);
            String num = WallpaperSocketPusher.describe(zip).contains("2.png") ? "2" : "1";
            append("推送 " + zip.getName() + " → " + host + ":" + WallpaperSocketPusher.PORT
                    + "（wallpaperNum=" + num + "）");
            WallpaperSocketPusher.push(zip, num, WallpaperSocketPusher.DEFAULT_DISPLAY_SET, false,
                    new WallpaperSocketPusher.Callback() {
                        @Override
                        public void onLog(String line) {
                            append(line);
                        }

                        @Override
                        public void onProgress(int percent) {
                            main.post(() -> {
                                progress.setProgress(Math.max(0, Math.min(100, percent)));
                                progressText.setText("推送中 " + percent + "%");
                            });
                        }

                        @Override
                        public void onDone(boolean ok, String message) {
                            main.post(() -> {
                                progress.setProgress(100);
                                progressText.setText(ok ? "✔ 100%" : "✖ 已中断");
                                send.setEnabled(true);
                                packPush.setEnabled(croppedSmall != null || croppedBig != null);
                                append((ok ? "[完成] " : "[失败] ") + message);
                            });
                        }
                    });
        }, "wp-push").start();
    }

    private void append(String line) {
        logPane.append(line);
    }

    // ==================== 远程驱动（无头实测） ====================

    private void handleAuto(Intent intent) {
        if (intent == null || !"push".equals(intent.getStringExtra("auto"))) {
            return;
        }
        String path = intent.getStringExtra("file");
        final String num = intent.getStringExtra("num");
        final boolean dry = intent.getBooleanExtra("dry", false);
        if (path == null) return;
        new Thread(() -> {
            File f = new File(path);
            if (!f.isFile()) {
                append("文件不存在：" + path);
                return;
            }
            main.post(() -> {
                staged = f;
                fileLabel.setText(f.getName() + "  " + f.length() / 1024 + " KB\n"
                        + WallpaperSocketPusher.describe(f));
                send.setEnabled(true);
            });
            WallpaperSocketPusher.push(f, num == null ? "1" : num,
                    WallpaperSocketPusher.DEFAULT_DISPLAY_SET, dry,
                    new WallpaperSocketPusher.Callback() {
                        @Override
                        public void onLog(String line) {
                            append(line);
                        }

                        @Override
                        public void onProgress(int percent) {
                            main.post(() -> {
                                progress.setVisibility(View.VISIBLE);
                                progress.setProgress(percent);
                                progressText.setText("推送中 " + percent + "%");
                            });
                        }

                        @Override
                        public void onDone(boolean ok, String message) {
                            append((ok ? "[完成] " : "[失败] ") + message);
                        }
                    });
        }, "wp-auto").start();
    }
}
