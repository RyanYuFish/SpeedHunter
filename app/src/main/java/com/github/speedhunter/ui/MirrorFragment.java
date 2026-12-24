package com.github.speedhunter.ui;

import android.Manifest;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.media.projection.MediaProjectionManager;
import android.net.Uri;
import android.net.wifi.p2p.WifiP2pDevice;
import android.net.wifi.p2p.WifiP2pGroup;
import android.net.wifi.p2p.WifiP2pInfo;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.core.content.ContextCompat;

import com.github.speedhunter.R;
import com.github.speedhunter.core.HookLog;
import com.github.speedhunter.core.Keys;
import com.github.speedhunter.mirror.StandaloneMirrorService;
import com.github.speedhunter.ota.CarP2p;
import com.github.speedhunter.ota.MirrorRequest;
import com.google.android.material.button.MaterialButton;
import com.journeyapps.barcodescanner.ScanContract;
import com.journeyapps.barcodescanner.ScanOptions;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** Standalone P2P / EC projection. Wi-Fi Direct scan is primary; QR is fallback. */
public final class MirrorFragment extends BaseTabFragment {

    @Override
    protected int getLayoutId() {
        return R.layout.activity_mirror;
    }

    private LogPane logPane;
    private TextView tvStatus, tvConnectionInfo, tvP2pStatus, tvSettingsSummary;
    private View scanButton;
    private boolean scanning;
    private EditText etUrl;
    private final Handler main = new Handler(Looper.getMainLooper());
    private String requestId;
    private boolean registered;
    private P2pAccess access;
    private CarP2p carP2p;
    private MaterialButton btnP2pScan, btnP2pDisconnect;
    private LinearLayout boxPeers;
    private List<WifiP2pDevice> lastPeers = new ArrayList<>();
    private WifiP2pDevice selectedP2p;
    private String connectedPeerMac, p2pGroupOwner;
    private boolean p2pConnected;

    private String pendingUrl;
    private boolean pendingUseP2p;
    private String pendingMac, pendingPeerName;
    private boolean pendingSmooth;
    private int pendingFps = 60;

    private final ActivityResultLauncher<Intent> capturePermission = registerForActivityResult(
            new ActivityResultContracts.StartActivityForResult(), result -> {
                if (result.getResultCode() != android.app.Activity.RESULT_OK
                        || result.getData() == null || (pendingUrl == null && !pendingUseP2p)) {
                    tvStatus.setText("已取消屏幕授权，未启动投屏");
                    pendingUseP2p = false;
                    return;
                }
                Intent start = new Intent(requireContext(), StandaloneMirrorService.class)
                        .setAction(StandaloneMirrorService.START)
                        .putExtra("targetFps", pendingFps)
                        .putExtra("smooth", pendingSmooth)
                        .putExtra("result", result.getResultCode())
                        .putExtra("consent", result.getData());
                if (pendingUrl != null) start.putExtra("url", pendingUrl);
                if (pendingUseP2p) start.putExtra("p2pConnected", true)
                        .putExtra("p2pMac", pendingMac)
                        .putExtra("peerName", pendingPeerName);
                pendingUrl = null; pendingUseP2p = false; pendingMac = null; pendingPeerName = null;
                try {
                    ContextCompat.startForegroundService(requireContext(), start);
                } catch (Exception e) {
                    append("启动失败：" + e.getMessage());
                }
            });

    private final ActivityResultLauncher<ScanOptions> qrScanner =
            registerForActivityResult(new ScanContract(), result -> {
                scanning = false;
                if (scanButton != null) scanButton.setEnabled(true);
                if (result.getContents() == null) {
                    append("已取消扫码，原连接信息已保留");
                    return;
                }
                try {
                    MirrorRequest qr = MirrorRequest.parse(result.getContents());
                    etUrl.setText(qr.url);
                    parseUrl();
                    tvStatus.setText("扫码成功；仅在 P2P 扫描不可用时才需要");
                } catch (IllegalArgumentException e) {
                    tvStatus.setText("不是有效的仪表投屏二维码");
                    append("扫码内容未通过投屏校验：" + e.getMessage() + "；原连接信息已保留");
                }
            });

    private final ActivityResultLauncher<String> cameraPermission =
            registerForActivityResult(new ActivityResultContracts.RequestPermission(), granted -> {
                if (granted) launchQrCamera();
                else {
                    scanning = false;
                    scanButton.setEnabled(true);
                    tvStatus.setText("相机权限未授予，仍可手动粘贴二维码 URL");
                    new com.google.android.material.dialog.MaterialAlertDialogBuilder(requireContext())
                            .setTitle("需要相机权限")
                            .setMessage("请在应用设置中允许相机权限后重试；也可以继续手动粘贴二维码 URL。")
                            .setPositiveButton("应用设置", (dialog, which) -> {
                                try {
                                    startActivity(new Intent(
                                            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                            Uri.fromParts("package",
                                                    requireContext().getPackageName(), null)));
                                } catch (Throwable e) {
                                    append("请在系统设置中给 SpeedHunter 授予相机权限");
                                }
                            }).setNegativeButton("取消", null).show();
                }
            });

    private final BroadcastReceiver receiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent it) {
            String perf = it.getStringExtra("perf");
            View root = getView();
            if (perf != null && root != null) {
                ((TextView) root.findViewById(R.id.tv_mirror_perf)).setText(perf);
            }
            String message = it.getStringExtra("message");
            if (message != null) {
                tvStatus.setText(message);
                append(message);
            }
        }
    };

    @Override
    public void onViewCreated(View root, Bundle savedInstanceState) {
        super.onViewCreated(root, savedInstanceState);
        access = new P2pAccess(requireActivity(), message -> {
            tvStatus.setText(message);
            append(message);
        });
        BackGestureCompat.install(requireActivity());
        EdgeToEdge.applyTop(root);

        logPane = LogPane.attach(root, R.id.tv_log, 1200, null);
        tvStatus = root.findViewById(R.id.tv_status);
        tvConnectionInfo = root.findViewById(R.id.tv_mirror_info);
        tvP2pStatus = root.findViewById(R.id.tv_mirror_p2p_status);
        tvSettingsSummary = root.findViewById(R.id.tv_mirror_settings_summary);
        etUrl = root.findViewById(R.id.et_mirror_url);
        scanButton = root.findViewById(R.id.btn_scan_mirror_qr);
        scanButton.setOnClickListener(v -> scanQr());
        requestId = savedInstanceState == null ? null : savedInstanceState.getString("requestId");
        if (requestId == null) {
            requestId = requireContext().getSharedPreferences("mirror", android.content.Context.MODE_PRIVATE)
                    .getString("requestId", null);
        }
        if (requestId == null) requestId = UUID.randomUUID().toString();

        btnP2pScan = root.findViewById(R.id.btn_mirror_p2p_scan);
        btnP2pDisconnect = root.findViewById(R.id.btn_mirror_p2p_disconnect);
        boxPeers = root.findViewById(R.id.box_mirror_peers);
        btnP2pScan.setOnClickListener(v -> {
            if (carP2p != null && carP2p.isScanning()) {
                carP2p.stopScan();
                tvP2pStatus.setText("已停止扫描");
                updateP2pButtons();
            } else requestP2pScan();
        });
        btnP2pDisconnect.setOnClickListener(v -> {
            if (carP2p == null) return;
            if (carP2p.isConnecting()) carP2p.stopConnect();
            else carP2p.disconnect();
            p2pConnected = false; p2pGroupOwner = null; connectedPeerMac = null;
            tvP2pStatus.setText("已请求断开 P2P 组");
            renderPeers(lastPeers);
            updateP2pButtons();
        });
        initCarP2p();

        root.findViewById(R.id.btn_mirror_settings).setOnClickListener(v ->
                startActivity(new Intent(requireContext(), MirrorSettingsActivity.class)));
        updateSettingsSummary();

        etUrl.setText(requireContext().getSharedPreferences("mirror", android.content.Context.MODE_PRIVATE)
                .getString("qrUrl", ""));
        try {
            showConnectionInfo(MirrorRequest.parse(etUrl.getText().toString()));
        } catch (IllegalArgumentException ignored) {
        }
        root.findViewById(R.id.btn_clear_log).setOnClickListener(v -> logPane.clear());
        root.findViewById(R.id.btn_parse_url).setOnClickListener(v -> parseUrl());
        root.findViewById(R.id.btn_start_mirror).setOnClickListener(v -> startMirror());
        root.findViewById(R.id.btn_stop_mirror)
                .setOnClickListener(v -> command(StandaloneMirrorService.STOP));
        root.findViewById(R.id.btn_mirror_test).setOnClickListener(
                v -> startActivity(new Intent(requireContext(),
                        com.github.speedhunter.mirror.MirrorTestActivity.class)));
    }

    @Override
    public void onStart() {
        super.onStart();
        IntentFilter filter = new IntentFilter(StandaloneMirrorService.STATE);
        ContextCompat.registerReceiver(requireContext(), receiver, filter,
                ContextCompat.RECEIVER_NOT_EXPORTED);
        registered = true;
        command(StandaloneMirrorService.QUERY);
    }

    @Override
    public void onStop() {
        if (registered) {
            try {
                requireContext().unregisterReceiver(receiver);
            } catch (Throwable ignored) {
            }
            registered = false;
        }
        main.removeCallbacksAndMessages(null);
        super.onStop();
    }

    @Override
    public void onSaveInstanceState(Bundle out) {
        out.putString("requestId", requestId);
        super.onSaveInstanceState(out);
    }

    @Override
    public void onPageShown() {
        if (access != null) access.onResume();
        updateSettingsSummary();
        if (carP2p == null) initCarP2p();
        if (carP2p != null) {
            try { carP2p.refreshGroup(); } catch (Throwable ignored) { }
        }
    }

    @Override
    public void onDestroy() {
        if (access != null) access.close();
        if (carP2p != null) carP2p.close();
        super.onDestroy();
    }

    private void updateSettingsSummary() {
        if (tvSettingsSummary == null) return;
        int q = MirrorSettingsActivity.loadQuality(requireContext());
        boolean smooth = requireContext().getSharedPreferences("mirror", android.content.Context.MODE_PRIVATE)
                .getBoolean("smooth", true);
        String[] kbps = new String[]{"3200", "2000", "1200", "800", "500"};
        tvSettingsSummary.setText("当前：" + MirrorSettingsActivity.fpsOf(q)
                + "fps / " + kbps[Math.max(0, Math.min(4, q))] + "kbps · "
                + (smooth ? "连续帧" : "关键帧兼容"));
    }

    private void requestP2pScan() {
        if (access == null) return;
        access.run(() -> {
            if (carP2p == null) initCarP2p();
            if (carP2p != null) {
                append("=== 扫描仪表 Wi-Fi Direct（与 OTA 推送同链路） ===");
                updateP2pButtons();
                tvP2pStatus.setText("扫描中，等待仪表发现结果…");
                carP2p.scan();
            }
        });
    }

    private void initCarP2p() {
        try {
            carP2p = new CarP2p(requireContext(), main, new CarP2p.Listener() {
                @Override public void onLine(String line) {
                    append("P2P：" + line);
                    if (!p2pConnected) tvP2pStatus.setText(line);
                }
                @Override public void onPeers(List<WifiP2pDevice> peers) { renderPeers(peers); }
                @Override public void onGroup(WifiP2pInfo info, WifiP2pGroup group) {
                    if (!info.groupFormed) {
                        p2pConnected = false; p2pGroupOwner = null; connectedPeerMac = null;
                        updateP2pButtons();
                        renderPeers(lastPeers);
                        return;
                    }
                    p2pGroupOwner = info.groupOwnerAddress == null
                            ? null : info.groupOwnerAddress.getHostAddress();
                    connectedPeerMac = group != null && group.getOwner() != null
                            ? group.getOwner().deviceAddress
                            : (selectedP2p == null ? null : selectedP2p.deviceAddress);
                    p2pConnected = true;
                    updateP2pButtons();
                    renderPeers(lastPeers);
                    String net = group == null || group.getNetworkName() == null
                            ? "" : "（" + group.getNetworkName() + "）";
                    tvP2pStatus.setText("✔ 已建组 " + net + " · 组主 " + p2pGroupOwner
                            + (info.isGroupOwner ? "（手机）" : "（仪表）")
                            + "；可直接开始投屏");
                    append("P2P：建组成功，组主 " + p2pGroupOwner
                            + (info.isGroupOwner ? "（手机）" : "（仪表）"));
                }
            });
        } catch (Throwable t) {
            carP2p = null;
            append("P2P 初始化失败：" + t.getMessage() + "；可用下方二维码备选");
        }
    }

    private void renderPeers(List<WifiP2pDevice> peers) {
        if (boxPeers == null) return;
        lastPeers = peers == null ? new ArrayList<>() : new ArrayList<>(peers);
        boxPeers.removeAllViews();
        if (lastPeers.isEmpty()) {
            if (carP2p == null || !carP2p.isConnecting()) {
                tvP2pStatus.setText(carP2p != null && carP2p.isScanning()
                        ? "扫描中，等待仪表发现结果…" : "未发现设备；请确认仪表停在投屏页");
            }
            updateP2pButtons();
            return;
        }
        boolean stillThere = false;
        if (selectedP2p != null && selectedP2p.deviceAddress != null) {
            for (WifiP2pDevice d : lastPeers)
                if (selectedP2p.deviceAddress.equalsIgnoreCase(d.deviceAddress)) { stillThere = true; break; }
        }
        if (!stillThere) {
            selectedP2p = null;
            for (WifiP2pDevice d : lastPeers) {
                if (CarP2p.isCarName(d.deviceName)) { selectedP2p = d; break; }
            }
            if (selectedP2p == null) selectedP2p = lastPeers.get(0);
        }
        final WifiP2pDevice target = selectedP2p;
        for (final WifiP2pDevice d : lastPeers) {
            View row = getLayoutInflater().inflate(R.layout.view_peer_row, boxPeers, false);
            ((TextView) row.findViewById(R.id.peer_name)).setText(
                    d.deviceName == null ? "(无名设备)" : d.deviceName);
            ((TextView) row.findViewById(R.id.peer_mac)).setText(
                    d.deviceAddress == null ? "MAC 未知" : d.deviceAddress);
            boolean isCar = CarP2p.isCarName(d.deviceName);
            ((TextView) row.findViewById(R.id.peer_state)).setText(isCar
                    ? "仪表设备 · 优先连接"
                    : (d.status == WifiP2pDevice.CONNECTED ? "已连接" : "可用"));
            final MaterialButton btn = row.findViewById(R.id.peer_connect);
            final boolean connectingThis = carP2p != null && carP2p.isConnecting() && d == target;
            final boolean connectedThis = p2pConnected && (connectedPeerMac == null
                    ? d == target : connectedPeerMac.equalsIgnoreCase(d.deviceAddress));
            btn.setText(connectedThis ? "断开" : connectingThis ? "停止连接"
                    : d == target ? "连接" : "选择");
            View.OnClickListener act = v -> {
                if (connectedThis) {
                    if (carP2p != null) carP2p.disconnect();
                    p2pConnected = false; p2pGroupOwner = null; connectedPeerMac = null;
                    tvP2pStatus.setText("已请求断开 P2P 组");
                    updateP2pButtons();
                    main.postDelayed(() -> renderPeers(lastPeers), 400);
                    return;
                }
                if (connectingThis) {
                    if (carP2p != null) carP2p.stopConnect();
                    tvP2pStatus.setText("已停止连接，可重新扫描后再连");
                    updateP2pButtons();
                    return;
                }
                selectedP2p = d;
                if (carP2p != null && access != null) access.run(() ->
                        carP2p.connect(d));
                main.postDelayed(MirrorFragment.this::updateP2pButtons, 300);
            };
            row.setOnClickListener(act);
            btn.setOnClickListener(act);
            boxPeers.addView(row);
        }
        tvP2pStatus.setText("发现 " + lastPeers.size() + " 台，已选 "
                + (target.deviceName == null ? target.deviceAddress : target.deviceName));
        updateP2pButtons();
    }

    private void updateP2pButtons() {
        if (btnP2pScan == null || btnP2pDisconnect == null) return;
        boolean scanningNow = carP2p != null && carP2p.isScanning();
        btnP2pScan.setText(scanningNow ? "停止扫描" : "扫描仪表");
        btnP2pDisconnect.setEnabled(carP2p != null
                && (carP2p.isConnecting() || scanningNow || p2pConnected));
    }

    private MirrorRequest parseUrl() {
        try {
            MirrorRequest qr = MirrorRequest.parse(etUrl.getText().toString());
            requireContext().getSharedPreferences("mirror", android.content.Context.MODE_PRIVATE)
                    .edit().putString("qrUrl", qr.url).apply();
            showConnectionInfo(qr);
            append("二维码校验通过：仅作 P2P 扫描失败时的备选");
            return qr;
        } catch (IllegalArgumentException e) {
            return null; // P2P primary path does not need a QR URL
        }
    }

    private void showConnectionInfo(MirrorRequest qr) {
        tvConnectionInfo.setText("P2P 设备：" + qr.name + "\n连接模式 action：" + qr.action
                + "\nSSID：" + (qr.ssid == null || qr.ssid.isEmpty() ? "未提供" : qr.ssid)
                + "\nP2P MAC：" + (qr.mac == null || qr.mac.isEmpty()
                        ? "未提供（按设备名匹配）" : qr.mac + "（优先精确匹配）")
                + "\n车型/序列号：" + (qr.modelId == null ? "未提供" : qr.modelId)
                + " / " + (qr.serial == null ? "未提供" : qr.serial)
                + "\n密码：" + (qr.hasPassword ? "已读取（不在此显示）" : "未提供"));
    }

    private void scanQr() {
        if (scanning) return;
        if (!requireContext().getPackageManager()
                .hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)) {
            append("设备没有可用相机，请手动粘贴二维码 URL");
            return;
        }
        scanning = true;
        scanButton.setEnabled(false);
        if (ContextCompat.checkSelfPermission(requireContext(), Manifest.permission.CAMERA)
                == PackageManager.PERMISSION_GRANTED) {
            launchQrCamera();
        } else cameraPermission.launch(Manifest.permission.CAMERA);
    }

    private void launchQrCamera() {
        ScanOptions options = new ScanOptions();
        options.setDesiredBarcodeFormats(ScanOptions.QR_CODE);
        options.setPrompt("请对准仪表投屏二维码（P2P 扫描不可用时使用）");
        options.setBeepEnabled(false);
        options.setBarcodeImageEnabled(false);
        options.setOrientationLocked(false);
        options.setCaptureActivity(MirrorCaptureActivity.class);
        try {
            qrScanner.launch(options);
        } catch (Throwable e) {
            scanning = false;
            scanButton.setEnabled(true);
            tvStatus.setText("无法打开相机，请检查权限或继续手动粘贴 URL");
        }
    }

    private void startMirror() {
        MirrorRequest qr = null;
        try { qr = MirrorRequest.parse(etUrl.getText().toString()); } catch (IllegalArgumentException ignored) { }
        if (!p2pConnected && qr == null) {
            tvStatus.setText("请先扫描并连接仪表，或使用下方二维码备选");
            append("尚无 P2P 组，也没有有效二维码 URL");
            return;
        }
        final MirrorRequest startQr = qr;
        access.run(() -> {
            int quality = MirrorSettingsActivity.loadQuality(requireContext());
            pendingFps = MirrorSettingsActivity.fpsOf(quality);
            pendingSmooth = requireContext().getSharedPreferences("mirror", android.content.Context.MODE_PRIVATE)
                    .getBoolean("smooth", true);
            pendingUrl = startQr == null ? null : startQr.url;
            pendingUseP2p = p2pConnected;
            pendingMac = connectedPeerMac;
            pendingPeerName = selectedP2p == null ? null : selectedP2p.deviceName;
            capturePermission.launch(requireContext()
                    .getSystemService(MediaProjectionManager.class).createScreenCaptureIntent());
        });
    }

    private void command(String action) {
        try {
            requireContext().startService(
                    new Intent(requireContext(), StandaloneMirrorService.class).setAction(action));
        } catch (Exception e) {
            append("操作失败：" + e.getMessage());
        }
    }

    private void append(String text) {
        HookLog.log(HookLog.MIRROR + " UI " + text);
        logPane.append(text);
    }
}
