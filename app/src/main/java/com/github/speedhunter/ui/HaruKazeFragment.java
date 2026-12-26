package com.github.speedhunter.ui;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.net.wifi.p2p.WifiP2pDevice;
import android.net.wifi.p2p.WifiP2pGroup;
import android.net.wifi.p2p.WifiP2pInfo;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;
import android.view.LayoutInflater;
import android.view.View;
import android.view.WindowManager;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;

import com.github.speedhunter.R;
import com.github.speedhunter.harukaze.AdbClient;
import com.github.speedhunter.harukaze.DumpEngine;
import com.github.speedhunter.harukaze.HaruKazeAuthKey;
import com.github.speedhunter.harukaze.HaruKazeAuthStore;
import com.github.speedhunter.harukaze.HaruKazeClient;
import com.github.speedhunter.harukaze.HaruLinkHub;
import com.github.speedhunter.harukaze.HaruLinkKeeperService;
import com.github.speedhunter.harukaze.HaruLinkPrefs;
import com.github.speedhunter.harukaze.RemoteFileBackend;
import com.github.speedhunter.harukaze.RideLogEngine;
import com.github.speedhunter.harukaze.ShellLink;
import com.github.speedhunter.harukaze.SshLink;
import com.github.speedhunter.ota.CarNet;
import com.github.speedhunter.ota.CarP2p;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.chip.Chip;
import com.google.android.material.chip.ChipGroup;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.progressindicator.LinearProgressIndicator;
import com.google.android.material.tabs.TabLayout;
import com.google.android.material.textfield.TextInputEditText;

import org.apache.commons.compress.archivers.sevenz.SevenZOutputFile;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.FileWriter;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * HaruKaze 主 Tab：
 *   ① 车辆连接（Wi-Fi Direct 扫描 + 手动指定 IP，共用保链服务）；
 *   ② HaruKaze 应用生态（10088 公开渠道 HKTP/1，默认公版 Ed25519 密钥开箱即连）；
 *   ③ 私人车辆维护（SSH 默认端口 22 / 可配 443，终端、全路径文件管理、探测、DUMP、骑行日志）；
 *   ④ 持久化运行日志（LogPane RecyclerView + 2 MiB 轮转文件）。
 */
public final class HaruKazeFragment extends BaseTabFragment {

    private static final long MAX_LOG_BYTES = 2L * 1024L * 1024L;
    private static final String CMD_WIFI_UP =
            "ifconfig wlan0 up; sleep 2; wpa_supplicant -iwlan0 -c/etc/wpa_supplicant.conf -B; "
                    + "sleep 6; udhcpc -i wlan0 -n -q; ifconfig wlan0 | grep 'inet addr'";

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService bg = Executors.newSingleThreadExecutor();
    private final List<WifiP2pDevice> lastPeers = new ArrayList<>();

    private P2pAccess p2pAccess;
    private CarP2p p2p;
    private Runnable stopKeeper;
    private boolean p2pConnected;
    private String groupOwner;
    private String connectedPeerMac;
    private boolean updatingHostChips;
    private boolean taskBusy;

    private FileWriter logWriter;
    private LogPane logPane;

    // Hero
    private TextView tvHostChip;
    private TextView tvKeyChip;
    private TextView tvVersion;
    private TextView tvSshStatus;
    private LinearProgressIndicator pbStorage;
    private TextView tvStorage;

    // Link
    private View boxP2p;
    private View boxManual;
    private MaterialButton btnP2pScan;
    private MaterialButton btnP2pDisc;
    private LinearLayout boxPeers;
    private TextView tvP2pStatus;
    private Chip chipHost0;
    private Chip chipHost49;
    private TextInputEditText etHost;

    // 10088
    private View boxHkpProgress;
    private LinearProgressIndicator pbHkp;
    private TextView tvHkpPct;
    private LinearLayout boxApps;
    private TextView tvAppsEmpty;
    private ChipGroup cgInbox;
    private TextView tvInboxEmpty;

    // SSH
    private TextView tvSshSummary;
    private MaterialButton btnSshToggle;
    private View boxDumpProgress;
    private LinearProgressIndicator pbDump;
    private TextView tvDumpPct;
    private TextView tvSafDir;

    private final ActivityResultLauncher<String[]> pickHkp = registerForActivityResult(
            new ActivityResultContracts.OpenDocument(), this::onHkpPicked);
    private final ActivityResultLauncher<Uri> pickSafDir = registerForActivityResult(
            new ActivityResultContracts.OpenDocumentTree(), this::onSafDirPicked);
    private final ActivityResultLauncher<String> pickExportLog = registerForActivityResult(
            new ActivityResultContracts.CreateDocument("text/plain"), this::writeLogToUri);

    @Override
    protected int getLayoutId() {
        return R.layout.activity_harukaze;
    }

    @Override
    public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        p2pAccess = new P2pAccess(this, msg -> {
            log(msg);
            if (tvP2pStatus != null) tvP2pStatus.setText(msg);
        });
    }

    @Override
    public void onViewCreated(View root, Bundle savedInstanceState) {
        super.onViewCreated(root, savedInstanceState);
        EdgeToEdge.applyTop(root);

        tvHostChip = root.findViewById(R.id.tv_hk_host_chip);
        tvKeyChip = root.findViewById(R.id.tv_hk_key_chip);
        tvVersion = root.findViewById(R.id.tv_hk_version);
        tvSshStatus = root.findViewById(R.id.tv_hk_ssh_status);
        pbStorage = root.findViewById(R.id.pb_hk_storage);
        tvStorage = root.findViewById(R.id.tv_hk_storage);

        boxP2p = root.findViewById(R.id.box_hk_p2p);
        boxManual = root.findViewById(R.id.box_hk_manual);
        btnP2pScan = root.findViewById(R.id.btn_hk_p2p_scan);
        btnP2pDisc = root.findViewById(R.id.btn_hk_p2p_disc);
        boxPeers = root.findViewById(R.id.box_hk_peers);
        tvP2pStatus = root.findViewById(R.id.tv_hk_p2p_status);
        chipHost0 = root.findViewById(R.id.chip_hk_host_0);
        chipHost49 = root.findViewById(R.id.chip_hk_host_49);
        etHost = root.findViewById(R.id.et_hk_host);

        boxHkpProgress = root.findViewById(R.id.box_hk_hkp_progress);
        pbHkp = root.findViewById(R.id.pb_hk_hkp);
        tvHkpPct = root.findViewById(R.id.tv_hk_hkp_pct);
        boxApps = root.findViewById(R.id.box_hk_apps);
        tvAppsEmpty = root.findViewById(R.id.tv_hk_apps_empty);
        cgInbox = root.findViewById(R.id.cg_hk_inbox);
        tvInboxEmpty = root.findViewById(R.id.tv_hk_inbox_empty);

        tvSshSummary = root.findViewById(R.id.tv_hk_ssh_summary);
        btnSshToggle = root.findViewById(R.id.btn_hk_ssh_toggle);
        boxDumpProgress = root.findViewById(R.id.box_hk_dump_progress);
        pbDump = root.findViewById(R.id.pb_hk_dump);
        tvDumpPct = root.findViewById(R.id.tv_hk_dump_pct);
        tvSafDir = root.findViewById(R.id.tv_hk_saf_dir);

        logPane = LogPane.attach(root, R.id.rv_hk_log, 800,
                "HaruKaze 就绪（10088 公版密钥开箱即连；私人 SSH 维护端口可在设置中切换 22/443）。");

        HaruLinkHub.terminalLog = s -> {
            String trimmed = s == null ? "" : s.trim();
            if (!trimmed.isEmpty()) writeLogFile("[TERM] " + trimmed);
        };

        // 顶栏
        root.findViewById(R.id.btn_hk_settings).setOnClickListener(v ->
                startActivity(new Intent(requireContext(), HaruKazeSettingsActivity.class)));
        root.findViewById(R.id.btn_hk_export_log).setOnClickListener(v -> {
            String ts = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(new Date());
            pickExportLog.launch("speedhunter-harukaze-" + ts + ".txt");
        });
        root.findViewById(R.id.btn_hk_clear_log).setOnClickListener(v -> clearLogs());
        root.findViewById(R.id.btn_hk_refresh).setOnClickListener(v -> refreshHktpStatus());
        root.findViewById(R.id.btn_hk_copy_log).setOnClickListener(v -> copyLog());

        // 连接方式 Tab
        TabLayout tab = root.findViewById(R.id.tab_hk_link);
        tab.addOnTabSelectedListener(new TabLayout.OnTabSelectedListener() {
            @Override public void onTabSelected(TabLayout.Tab t) {
                boolean p2pTab = t.getPosition() == 0;
                boxP2p.setVisibility(p2pTab ? View.VISIBLE : View.GONE);
                boxManual.setVisibility(p2pTab ? View.GONE : View.VISIBLE);
            }
            @Override public void onTabUnselected(TabLayout.Tab t) { }
            @Override public void onTabReselected(TabLayout.Tab t) { }
        });

        String initialHost = HaruLinkPrefs.host(requireContext());
        etHost.setText(initialHost);
        syncHostChips(initialHost);
        chipHost0.setOnCheckedChangeListener((b, checked) -> {
            if (!updatingHostChips && checked) applyHost("192.168.0.1");
        });
        chipHost49.setOnCheckedChangeListener((b, checked) -> {
            if (!updatingHostChips && checked) applyHost("192.168.49.1");
        });
        etHost.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { }
            @Override public void afterTextChanged(android.text.Editable s) {
                if (updatingHostChips || !isAdded()) return;
                String h = s == null ? "" : s.toString().trim();
                if (!h.isEmpty()) {
                    HaruLinkPrefs.setHost(requireContext(), h);
                    tvHostChip.setText(h);
                    syncHostChips(h);
                    refreshSshSummary();
                }
            }
        });
        root.findViewById(R.id.btn_hk_open_wifi).setOnClickListener(v ->
                CarNet.openSystemWifiSettings(requireActivity()));

        btnP2pScan.setOnClickListener(v -> p2pAccess.run(() -> {
            initP2p();
            if (p2p == null) return;
            if (p2p.isScanning()) {
                p2p.stopScan();
            } else {
                p2p.scan();
            }
            updateP2pButtons();
        }));
        btnP2pDisc.setOnClickListener(v -> {
            if (p2p != null) p2p.disconnect();
            updateP2pButtons();
        });

        // 10088 应用生态
        root.findViewById(R.id.btn_hk_push_hkp).setOnClickListener(v ->
                pickHkp.launch(new String[]{"*/*"}));
        root.findViewById(R.id.btn_hk_files_10088).setOnClickListener(v ->
                startActivity(HaruKazeFileManagerActivity.createIntent(
                        requireContext(), currentHost(), RemoteFileBackend.ID_HKTP,
                        HaruKazeClient.HARUKAZE_ROOT_ABS)));
        root.findViewById(R.id.btn_hk_tail_log).setOnClickListener(v -> pullHktpTailLog());

        // SSH 维护
        root.findViewById(R.id.btn_hk_ssh_cfg).setOnClickListener(v ->
                startActivity(new Intent(requireContext(), HaruKazeSettingsActivity.class)));
        btnSshToggle.setOnClickListener(v -> toggleSsh());
        root.findViewById(R.id.btn_hk_terminal).setOnClickListener(v ->
                startActivity(HaruKazeTerminalActivity.createIntent(requireContext(), currentHost())));
        root.findViewById(R.id.btn_hk_files_ssh).setOnClickListener(v -> {
            if (HaruLinkHub.activeSsh() == null) {
                toast("请先点击「连接 SSH」");
                return;
            }
            startActivity(HaruKazeFileManagerActivity.createIntent(
                    requireContext(), currentHost(), RemoteFileBackend.ID_SSH,
                    "/media/flash/userdata/"));
        });
        root.findViewById(R.id.btn_hk_probe).setOnClickListener(v -> runBg(this::probePartitions));
        root.findViewById(R.id.btn_hk_dump_all).setOnClickListener(v -> runBg(this::dumpAllPartitions));
        root.findViewById(R.id.btn_hk_ride_log).setOnClickListener(v -> runBg(this::extractRideLog));
        root.findViewById(R.id.btn_hk_wifi_up).setOnClickListener(v -> runBg(() -> execQuick(CMD_WIFI_UP, "开启仪表 Wi-Fi")));
        root.findViewById(R.id.btn_hk_saf_dir).setOnClickListener(v -> pickSafDir.launch(null));

        refreshUiState();
    }

    @Override
    public void onResume() {
        super.onResume();
        if (p2pAccess != null) p2pAccess.onResume();
        refreshUiState();
    }

    @Override
    public void onPageShown() {
        super.onPageShown();
        initP2p();
        if (p2p != null) {
            try { p2p.refreshGroup(); } catch (Throwable ignored) { }
        }
        refreshUiState();
    }

    private void refreshUiState() {
        if (!isAdded() || getView() == null) return;
        Context ctx = requireContext();
        String h = currentHost();
        tvHostChip.setText(h);
        tvKeyChip.setText(HaruKazeAuthStore.isUsingDefaultKey(ctx) ? "公版默认" : "自定义密钥");
        refreshSshSummary();
        Uri saf = HaruLinkPrefs.safDir(ctx);
        tvSafDir.setText(saf == null
                ? "备份导出目录：未选择（DUMP / 骑行日志需先选一次）"
                : "备份导出目录：" + DocumentsContract.getTreeDocumentId(saf));
        updateP2pButtons();
    }

    private void refreshSshSummary() {
        if (!isAdded()) return;
        Context ctx = requireContext();
        String user = HaruLinkPrefs.sshUser(ctx);
        int port = HaruLinkPrefs.sshPort(ctx);
        boolean hasKey = HaruLinkPrefs.hasSshKey(ctx);
        boolean connected = HaruLinkHub.activeSsh() != null;
        tvSshSummary.setText(user + "@" + currentHost() + ":" + port
                + (hasKey ? " · 已导入私钥" : " · 未导入私钥"));
        btnSshToggle.setText(connected ? "断开 SSH" : "连接 SSH");
        tvSshStatus.setText(connected
                ? "SSH 已连接 " + HaruLinkHub.sshInfo
                : "SSH 未连接（:" + port + "）· 10088 公版渠道随时可用");
    }

    private String currentHost() {
        if (etHost != null && etHost.getText() != null) {
            String h = etHost.getText().toString().trim();
            if (!h.isEmpty()) return h;
        }
        return isAdded() ? HaruLinkPrefs.host(requireContext()) : HaruLinkPrefs.DEFAULT_HOST;
    }

    private void applyHost(String h) {
        updatingHostChips = true;
        try {
            etHost.setText(h);
            tvHostChip.setText(h);
            if (isAdded()) HaruLinkPrefs.setHost(requireContext(), h);
            refreshSshSummary();
        } finally {
            updatingHostChips = false;
        }
    }

    private void syncHostChips(String h) {
        updatingHostChips = true;
        try {
            chipHost0.setChecked("192.168.0.1".equals(h));
            chipHost49.setChecked("192.168.49.1".equals(h));
        } finally {
            updatingHostChips = false;
        }
    }

    // ==================== P2P ====================

    private void initP2p() {
        if (p2p != null || !isAdded()) return;
        try {
            p2p = new CarP2p(requireContext(), main, new CarP2p.Listener() {
                @Override public void onLine(String s) {
                    log(s);
                    main.post(() -> {
                        if (isAdded() && tvP2pStatus != null) tvP2pStatus.setText(s);
                    });
                }

                @Override public void onPeers(List<WifiP2pDevice> list) {
                    main.post(() -> renderPeers(list));
                }

                @Override public void onGroup(WifiP2pInfo info, WifiP2pGroup group) {
                    main.post(() -> {
                        if (!isAdded()) return;
                        if (!info.groupFormed) {
                            p2pConnected = false;
                            connectedPeerMac = null;
                            if (groupOwner != null) {
                                groupOwner = null;
                                log("P2P 组已断开（缓存组主地址已清空）。");
                            }
                            renderPeers(lastPeers);
                            updateP2pButtons();
                            if (stopKeeper == null) {
                                stopKeeper = () -> {
                                    if (isAdded()) {
                                        requireContext().stopService(new Intent(
                                                requireContext(), HaruLinkKeeperService.class));
                                    }
                                };
                            }
                            main.removeCallbacks(stopKeeper);
                            main.postDelayed(stopKeeper, 15000);
                            return;
                        }
                        String go = info.groupOwnerAddress == null
                                ? null : info.groupOwnerAddress.getHostAddress();
                        boolean same = p2pConnected && groupOwner != null && groupOwner.equals(go);
                        p2pConnected = true;
                        connectedPeerMac = group != null && group.getOwner() != null
                                ? group.getOwner().deviceAddress : null;
                        if (!same && go != null) {
                            groupOwner = go;
                            applyHost(go);
                            syncHostChips(go);
                            log("✓ P2P 已建组：组主 " + go + "，已回填地址并启动保链。");
                        }
                        renderPeers(lastPeers);
                        updateP2pButtons();
                        if (stopKeeper != null) main.removeCallbacks(stopKeeper);
                        HaruLinkKeeperService.ensure(requireContext());
                    });
                }
            });
        } catch (Exception e) {
            log("✖ P2P 初始化失败：" + e.getMessage());
        }
    }

    private void renderPeers(List<WifiP2pDevice> list) {
        if (!isAdded() || boxPeers == null) return;
        List<WifiP2pDevice> snap = list == null ? new ArrayList<>() : new ArrayList<>(list);
        lastPeers.clear();
        lastPeers.addAll(snap);
        boxPeers.removeAllViews();
        LayoutInflater inf = LayoutInflater.from(requireContext());
        for (WifiP2pDevice d : snap) {
            View row = inf.inflate(R.layout.view_peer_row, boxPeers, false);
            TextView name = row.findViewById(R.id.peer_name);
            TextView mac = row.findViewById(R.id.peer_mac);
            TextView state = row.findViewById(R.id.peer_state);
            MaterialButton btn = row.findViewById(R.id.peer_connect);

            String devName = d.deviceName == null || d.deviceName.isEmpty() ? "(未命名设备)" : d.deviceName;
            name.setText(CarP2p.isCarName(devName) ? "★ " + devName : devName);
            mac.setText(d.deviceAddress == null ? "" : d.deviceAddress);
            boolean connected = p2pConnected && d.deviceAddress != null
                    && d.deviceAddress.equalsIgnoreCase(connectedPeerMac);
            state.setText(connected ? "已建组连接" : peerStateLabel(d.status));
            btn.setText(connected ? "已连接" : "连接");
            btn.setEnabled(!connected);
            View.OnClickListener connectClick = v -> {
                if (p2p != null && !connected) p2p.connect(d);
            };
            row.setOnClickListener(connectClick);
            btn.setOnClickListener(connectClick);
            boxPeers.addView(row);
        }
    }

    private static String peerStateLabel(int s) {
        switch (s) {
            case WifiP2pDevice.CONNECTED: return "已连接";
            case WifiP2pDevice.INVITED: return "邀请中";
            case WifiP2pDevice.FAILED: return "失败";
            case WifiP2pDevice.AVAILABLE: return "可用";
            case WifiP2pDevice.UNAVAILABLE: return "不可用";
            default: return "状态 " + s;
        }
    }

    private void updateP2pButtons() {
        if (btnP2pScan != null) {
            btnP2pScan.setText(p2p != null && p2p.isScanning() ? "停止扫描" : "扫描仪表");
        }
        if (btnP2pDisc != null) {
            btnP2pDisc.setEnabled(p2p != null && (p2pConnected || p2p.isConnecting()));
        }
    }

    // ==================== 10088 公开通道 ====================

    private void refreshHktpStatus() {
        final String host = currentHost();
        final Context app = requireContext().getApplicationContext();
        runBg(() -> {
            log("══ 查询 HaruKaze 状态（" + host + ":10088）══");
            HaruKazeAuthKey.Key key = null;
            try {
                key = HaruKazeAuthStore.load(app);
                HaruKazeClient.Status st = HaruKazeClient.queryStatus(
                        host, HaruKazeClient.DEFAULT_PORT,
                        HaruKazeAuthStore.signer(app, key), this::log);
                main.post(() -> renderHktpStatus(st));
            } catch (Exception e) {
                log("✖ 查询 10088 状态失败：" + e.getMessage());
            } finally {
                if (key != null) key.destroy();
            }
        });
    }

    private void renderHktpStatus(HaruKazeClient.Status st) {
        if (!isAdded()) return;
        tvVersion.setText(!st.runtimeVersion.isEmpty()
                ? ("Runtime v" + st.runtimeVersion)
                : ("HKTP v" + st.version));
        if (st.totalBytes > 0) {
            int pct = (int) Math.min(100, (st.usedBytes * 100L) / st.totalBytes);
            pbStorage.setProgress(pct);
            tvStorage.setText(String.format(Locale.ROOT,
                    "userdata %.1f / %.1f MiB（可用 %.1f MiB · %d%%）",
                    st.usedBytes / 1048576.0, st.totalBytes / 1048576.0,
                    st.availBytes / 1048576.0, pct));
        } else {
            pbStorage.setProgress(0);
            tvStorage.setText("userdata 存储：未上报");
        }

        // 已安装应用
        boxApps.removeAllViews();
        if (st.apps == null || st.apps.isEmpty()) {
            tvAppsEmpty.setText("车端暂无已安装应用");
            boxApps.addView(tvAppsEmpty);
        } else {
            for (HaruKazeClient.InstalledApp app : st.apps) {
                View card = buildInstalledAppRow(app);
                boxApps.addView(card);
            }
        }

        // 收件箱 .hkp
        cgInbox.removeAllViews();
        if (st.inboxFiles == null || st.inboxFiles.isEmpty()) {
            tvInboxEmpty.setVisibility(View.VISIBLE);
        } else {
            tvInboxEmpty.setVisibility(View.GONE);
            for (String f : st.inboxFiles) {
                Chip chip = new Chip(requireContext());
                chip.setText(f);
                chip.setOnClickListener(v ->
                        startActivity(HaruKazeFileManagerActivity.createIntent(
                                requireContext(), currentHost(), RemoteFileBackend.ID_HKTP,
                                HaruKazeClient.HARUKAZE_ROOT_ABS + "inbox/")));
                cgInbox.addView(chip);
            }
        }
        String verSummary = !st.runtimeVersion.isEmpty()
                ? ("Runtime v" + st.runtimeVersion + " · HKTP/1 v" + st.version)
                : ("HKTP/1 v" + st.version + "（未上报 Runtime 版本）");
        log("✓ 状态更新：HaruKaze " + verSummary + " · 应用 " + st.apps.size()
                + " · 收件箱 " + st.inboxFiles.size());
    }

    private View buildInstalledAppRow(HaruKazeClient.InstalledApp app) {
        LinearLayout row = new LinearLayout(requireContext());
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(android.view.Gravity.CENTER_VERTICAL);
        row.setBackgroundResource(R.drawable.bg_peer);
        int p = dp(12);
        row.setPadding(p, dp(10), dp(8), dp(10));
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        rlp.topMargin = dp(6);
        row.setLayoutParams(rlp);

        LinearLayout texts = new LinearLayout(requireContext());
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.setLayoutParams(new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        TextView title = new TextView(requireContext());
        title.setText(app.name + "  v" + app.version);
        title.setTextSize(13.5f);
        title.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        title.setTextColor(com.google.android.material.color.MaterialColors.getColor(
                title, com.google.android.material.R.attr.colorOnSurface));
        texts.addView(title);

        TextView sub = new TextView(requireContext());
        sub.setText(app.id + " · " + app.category);
        sub.setTypeface(android.graphics.Typeface.MONOSPACE);
        sub.setTextSize(11f);
        sub.setTextColor(com.google.android.material.color.MaterialColors.getColor(
                sub, com.google.android.material.R.attr.colorOnSurfaceVariant));
        texts.addView(sub);
        row.addView(texts);

        MaterialButton un = new MaterialButton(requireContext(), null,
                com.google.android.material.R.attr.materialButtonOutlinedStyle);
        un.setText("卸载");
        un.setMinWidth(0);
        un.setMinimumWidth(0);
        un.setOnClickListener(v -> confirmUninstall(app));
        row.addView(un);
        return row;
    }

    private void confirmUninstall(HaruKazeClient.InstalledApp app) {
        new MaterialAlertDialogBuilder(requireContext())
                .setTitle("卸载 " + app.name + "？")
                .setMessage("将通过 10088 公开通道卸载应用 ID：" + app.id + "（v" + app.version + "）。")
                .setPositiveButton("卸载", (d, w) -> {
                    final String host = currentHost();
                    final Context ctx = requireContext().getApplicationContext();
                    runBg(() -> {
                        HaruKazeAuthKey.Key key = null;
                        try {
                            key = HaruKazeAuthStore.load(ctx);
                            HaruKazeClient.uninstallApp(host, HaruKazeClient.DEFAULT_PORT,
                                    app.id, HaruKazeAuthStore.signer(ctx, key), this::log);
                            refreshHktpStatus();
                        } catch (Exception e) {
                            log("✖ 卸载失败：" + e.getMessage());
                        } finally {
                            if (key != null) key.destroy();
                        }
                    });
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void onHkpPicked(Uri uri) {
        if (uri == null || !isAdded()) return;
        final String host = currentHost();
        final Context app = requireContext().getApplicationContext();
        final String name = queryDisplayName(uri);
        runBg(() -> {
            File tmp = null;
            HaruKazeAuthKey.Key key = null;
            try {
                tmp = File.createTempFile("hkp-push-", ".hkp", app.getCacheDir());
                try (InputStream in = app.getContentResolver().openInputStream(uri);
                     OutputStream out = new FileOutputStream(tmp)) {
                    if (in == null) throw new IOException("无法读取所选 .hkp 文件");
                    byte[] buf = new byte[32768];
                    long total = 0;
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        total += n;
                        if (total > HaruKazeClient.MAX_HKP_BYTES) {
                            throw new IOException(".hkp 超过 8 MiB 上限");
                        }
                        out.write(buf, 0, n);
                    }
                }
                main.post(() -> {
                    if (!isAdded()) return;
                    boxHkpProgress.setVisibility(View.VISIBLE);
                    pbHkp.setProgress(0);
                    tvHkpPct.setText("0%");
                });
                key = HaruKazeAuthStore.load(app);
                HaruKazeClient.InstallResult res = HaruKazeClient.pushHkp(
                        host, HaruKazeClient.DEFAULT_PORT, tmp, name, true,
                        HaruKazeAuthStore.signer(app, key),
                        (sent, total) -> main.post(() -> {
                            if (!isAdded()) return;
                            int pct = total > 0 ? (int) Math.min(100, sent * 100 / total) : 0;
                            pbHkp.setProgress(pct);
                            tvHkpPct.setText(pct + "%  (" + (sent / 1024) + "/" + (total / 1024) + " KiB)");
                        }),
                        this::log);
                log("✓ .hkp 推送完成：" + res.fileName
                        + (res.installed ? "（已安装）" : "（已放入收件箱）")
                        + (res.detail.isEmpty() ? "" : " · " + res.detail));
                refreshHktpStatus();
            } catch (Exception e) {
                log("✖ 推送 .hkp 失败：" + e.getMessage());
            } finally {
                if (key != null) key.destroy();
                if (tmp != null) try { tmp.delete(); } catch (Throwable ignored) { }
                main.post(() -> {
                    if (isAdded()) boxHkpProgress.setVisibility(View.GONE);
                });
            }
        });
    }

    private void pullHktpTailLog() {
        final String host = currentHost();
        final Context app = requireContext().getApplicationContext();
        runBg(() -> {
            log("══ 拉取 10088 车端尾日志 ══");
            HaruKazeAuthKey.Key key = null;
            try {
                key = HaruKazeAuthStore.load(app);
                HaruKazeClient.LogTail tail = HaruKazeClient.fetchLogTail(
                        host, HaruKazeClient.DEFAULT_PORT, 32768,
                        HaruKazeAuthStore.signer(app, key));
                String text = new String(tail.bytes, StandardCharsets.UTF_8);
                log("✓ 日志快照：" + tail.bytes.length + " B（总大小 " + tail.size + " B）");
                for (String line : text.split("\\r?\\n")) {
                    if (!line.trim().isEmpty()) log("  " + line);
                }
            } catch (Exception e) {
                log("✖ 拉取尾日志失败：" + e.getMessage());
            } finally {
                if (key != null) key.destroy();
            }
        });
    }

    // ==================== 私人车辆 SSH / ADB ====================

    private void toggleSsh() {
        if (HaruLinkHub.activeSsh() != null) {
            HaruLinkHub.closeSsh();
            log("SSH 会话已断开。");
            refreshSshSummary();
            return;
        }
        final Context app = requireContext().getApplicationContext();
        final String host = currentHost();
        final int port = HaruLinkPrefs.sshPort(app);
        final String user = HaruLinkPrefs.sshUser(app);
        final File keyFile = HaruLinkPrefs.sshKeyFile(app);

        runBg(() -> {
            if (!HaruLinkPrefs.hasSshKey(app)) {
                log("✖ 尚未导入 SSH 私钥：请点击「设置」导入任意无口令 OpenSSH Ed25519 私钥。");
                return;
            }
            try {
                SshLink.validateEd25519Key(keyFile.getAbsolutePath());
            } catch (Exception e) {
                log("✖ SSH 私钥校验失败：" + e.getMessage());
                return;
            }
            if (!AdbClient.probe(host, port, 2000)) {
                log("✖ " + host + ":" + port + " 不可达（请检查 P2P/热点、端口设置与仪表 SSH 服务）。");
                return;
            }
            log("══ SSH " + user + "@" + host + ":" + port + " ══");
            HaruLinkHub.closeSsh();
            SshLink ssh = new SshLink();
            try {
                ssh.connect(host, port, user, keyFile.getAbsolutePath(), null, this::log);
                HaruLinkHub.ssh = ssh;
                HaruLinkHub.sshInfo = user + "@" + host + ":" + port + " · " + ssh.getFingerprint();
                log("✓ SSH 已连接（" + user + "@" + host + ":" + port + "）。");
            } catch (Exception e) {
                ssh.close();
                log("✖ SSH 连接失败：" + e.getMessage());
                if (String.valueOf(e).toLowerCase(Locale.ROOT).contains("auth")) {
                    log("  · 若目标是 AE7 Pro 且已刷 v1.1，请升级 v1.2 修复 /etc/shells。");
                }
            }
            main.post(this::refreshSshSummary);
        });
    }

    private void execQuick(String command, String label) {
        ShellLink link = HaruLinkHub.active();
        if (link != null) {
            log("══ " + label + "（SSH）══");
            try {
                String out = link.shell(command);
                if (!out.trim().isEmpty()) log(out.trim());
                log("✓ 完成。");
            } catch (Exception e) {
                log("✖ " + e.getMessage());
            }
            return;
        }
        String host = currentHost();
        log("══ " + label + "（临时 ADB " + host + ":5555）══");
        if (!AdbClient.probe(host, 5555, 2000)) {
            log("✖ SSH 未连接且 ADB 5555 不可达。");
            return;
        }
        try (AdbClient adb = new AdbClient(host, 5555, 30000)) {
            adb.handshake();
            String out = adb.shell(command);
            if (!out.trim().isEmpty()) log(out.trim());
            log("✓ 完成。");
        } catch (Exception e) {
            log("✖ " + e.getMessage());
        }
    }

    private void probePartitions() {
        ShellLink active = HaruLinkHub.active();
        if (active != null) {
            log("══ 只读探测分区（SSH）══");
            try {
                DumpEngine.Probe pr = DumpEngine.probe(active, this::log);
                log(pr.hasBlockNodes() ? "✓ 发现块设备节点，可执行全分区 DUMP。" : "⚠ 未发现 /dev/blockrom* / /dev/mtd*。");
            } catch (Exception e) {
                log("✖ 探测失败：" + e.getMessage());
            }
            return;
        }
        String host = currentHost();
        log("══ 只读探测分区（ADB " + host + ":5555）══");
        if (!AdbClient.probe(host, 5555, 2000)) {
            log("✖ 5555 不可达；无 SSH 固件需先进入 OTA Update 窗口。");
            return;
        }
        try (AdbClient adb = new AdbClient(host, 5555, 15000)) {
            adb.handshake();
            DumpEngine.Probe pr = DumpEngine.probe(adb, this::log);
            log(pr.hasBlockNodes() ? "✓ 发现块设备节点，可执行全分区 DUMP。" : "⚠ 未发现块设备节点。");
        } catch (Exception e) {
            log("✖ 探测失败：" + e.getMessage());
        }
    }

    private void dumpAllPartitions() {
        if (HaruLinkHub.active() != null) {
            run7zDump(HaruLinkHub.active(), "SSH");
            return;
        }
        String host = currentHost();
        log("══ DUMP " + host + ":5555 ══");
        if (!AdbClient.probe(host, 5555, 2000)) {
            log("✖ SSH 未连接且 ADB 5555 不可达。");
            return;
        }
        try (AdbClient adb = new AdbClient(host, 5555, 60000)) {
            adb.handshake();
            run7zDump(adb, "ADB");
        } catch (Exception e) {
            log("✖ dump 失败：" + e.getMessage());
        }
    }

    private void run7zDump(ShellLink link, String mode) {
        final Context app = requireContext().getApplicationContext();
        final Uri dir = HaruLinkPrefs.safDir(app);
        if (dir == null) {
            log("✖ 请先点击「保存文件夹」选择 SAF 导出目录。");
            return;
        }
        final String ts = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(new Date());
        final File tmpDir = new File(app.getCacheDir(), "dump7z");
        if (!tmpDir.exists() && !tmpDir.mkdirs()) {
            log("✖ 缓存目录创建失败：" + tmpDir);
            return;
        }
        final File archive = new File(tmpDir, "dump-" + ts + ".7z");
        final StringBuilder dlog = new StringBuilder();
        DumpEngine.Log dual = s -> { log(s); dlog.append(s).append('\n'); };
        main.post(() -> {
            if (!isAdded()) return;
            requireActivity().getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            boxDumpProgress.setVisibility(View.VISIBLE);
            pbDump.setProgress(0);
            tvDumpPct.setText("准备探测…");
        });
        try {
            DumpEngine.Probe probe = DumpEngine.probe(link, dual);
            DumpEngine.DevicePlan plan = DumpEngine.planDevices(probe, dual);
            if (plan.devs.isEmpty()) throw new IOException("未发现可备份的块设备分区");
            Map<String, String> mtdNames = DumpEngine.parseProcMtd(link.shell("cat /proc/mtd 2>/dev/null"));
            DumpEngine.OutFactory out = new DumpEngine.OutFactory() {
                @Override public OutputStream open(String name) throws IOException {
                    File f = new File(tmpDir, name);
                    if (f.exists() && !f.delete()) throw new IOException("临时文件无法覆盖：" + f);
                    return new FileOutputStream(f);
                }
                @Override public void delete(String name) { new File(tmpDir, name).delete(); }
                @Override public String description() { return tmpDir.getAbsolutePath(); }
            };
            SevenZOutputFile zos = new SevenZOutputFile(archive);
            long got = 0;
            long want = plan.totalKiB * 1024L;
            int ok = 0;
            final long[] base = {0};
            try {
                for (String dev : plan.devs) {
                    long expect = (plan.sizeKiB.getOrDefault(dev, 0L)) * 1024L;
                    String entry = DumpEngine.archiveName(dev, mtdNames);
                    dual.line("── [" + (ok + 1) + "/" + plan.devs.size() + "] " + entry
                            + "（" + (expect / 1048576L) + " MiB）──");
                    reportDumpProgress(app, base[0], want, entry);
                    DumpEngine.PartResult r = DumpEngine.dumpPartition(link, dev, expect, out, dual,
                            b -> reportDumpProgress(app, base[0] + b, want, entry));
                    DumpEngine.addSevenZEntry(zos, entry, new File(tmpDir, r.name), r.bytes, dual);
                    ok++;
                    got += r.bytes;
                    base[0] += r.bytes;
                }
                File logTmp = new File(tmpDir, "dump-log.txt");
                try (OutputStream los = new FileOutputStream(logTmp)) {
                    los.write(dlog.toString().getBytes(StandardCharsets.UTF_8));
                }
                DumpEngine.addSevenZEntry(zos, "dump-log.txt", logTmp, logTmp.length(), dual);
            } finally {
                try { zos.close(); } catch (Exception ignored) { }
            }
            String outName = "vehicle-dump-" + mode.toLowerCase(Locale.ROOT) + "-" + ts + ".7z";
            copyToSafTree(app, dir, archive, outName);
            archive.delete();
            log("✓ 全分区 DUMP 已导出：" + outName + "（" + ok + "/" + plan.devs.size()
                    + " · " + (got / 1048576L) + " MiB）");
        } catch (Exception e) {
            log("✖ DUMP 失败：" + e.getMessage());
            if (archive.exists()) {
                log("  · 7z 临时档保留在缓存：" + archive.getAbsolutePath());
            }
        } finally {
            HaruLinkKeeperService.progressEnd(app);
            main.post(() -> {
                if (!isAdded()) return;
                requireActivity().getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                boxDumpProgress.setVisibility(View.GONE);
            });
        }
    }

    private void extractRideLog() {
        SshLink ssh = HaruLinkHub.activeSsh();
        if (ssh == null) {
            log("✖ 提取骑行日志需先「连接 SSH」。");
            return;
        }
        final Context app = requireContext().getApplicationContext();
        final Uri dir = HaruLinkPrefs.safDir(app);
        if (dir == null) {
            log("✖ 请先点击「保存文件夹」选择 SAF 导出目录。");
            return;
        }
        final String ts = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(new Date());
        final File tmpDir = new File(app.getCacheDir(), "ride7z");
        main.post(() -> {
            if (isAdded()) requireActivity().getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        });
        try {
            RideLogEngine.Result r = RideLogEngine.pull(ssh, tmpDir, "SpeedHunter", currentHost(), this::log);
            String outName = "ride-log-" + ts + ".7z";
            copyToSafTree(app, dir, r.archive, outName);
            r.archive.delete();
            log("✓ 骑行日志已写入：" + outName + "（" + r.gzFiles + " 个 .gz · 命中 " + r.matchedLines + " 行）");
        } catch (Exception e) {
            log("✖ 提取骑行日志失败：" + e.getMessage());
            File z = new File(tmpDir, "ride-log.7z");
            if (z.exists()) log("  · 完整 7z 仍在缓存：" + z.getAbsolutePath());
        } finally {
            main.post(() -> {
                if (isAdded()) requireActivity().getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            });
        }
    }

    private void copyToSafTree(Context app, Uri treeUri, File src, String fileName) throws IOException {
        Uri dirDoc = DocumentsContract.buildDocumentUriUsingTree(
                treeUri, DocumentsContract.getTreeDocumentId(treeUri));
        Uri doc = DocumentsContract.createDocument(app.getContentResolver(), dirDoc,
                "application/x-7z-compressed", fileName);
        if (doc == null) throw new IOException("在 SAF 目录创建文件失败（请重选文件夹）");
        try (OutputStream os = app.getContentResolver().openOutputStream(doc, "w");
             InputStream in = new FileInputStream(src)) {
            if (os == null) throw new IOException("openOutputStream 返回 null");
            byte[] buf = new byte[1024 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) os.write(buf, 0, n);
        }
    }

    private void reportDumpProgress(Context app, long cur, long total, String label) {
        HaruLinkKeeperService.progress(app, cur, total, label);
        main.post(() -> {
            if (!isAdded()) return;
            int pct = total > 0 ? (int) Math.min(100, cur * 100L / total) : 0;
            pbDump.setProgress(pct);
            tvDumpPct.setText(String.format(Locale.ROOT, "%s · %d%% (%.1f / %.1f MiB)",
                    label, pct, cur / 1048576.0, total / 1048576.0));
        });
    }

    private void onSafDirPicked(Uri uri) {
        if (uri == null || !isAdded()) return;
        try {
            requireContext().getContentResolver().takePersistableUriPermission(uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        } catch (SecurityException ignored) { }
        HaruLinkPrefs.setSafDir(requireContext(), uri);
        refreshUiState();
        log("✓ 已设置备份导出目录：" + DocumentsContract.getTreeDocumentId(uri));
    }

    // ==================== 日志与工具 ====================

    private void runBg(Runnable task) {
        if (taskBusy) {
            toast("后台任务进行中，请稍候");
            return;
        }
        taskBusy = true;
        bg.execute(() -> {
            try {
                task.run();
            } finally {
                taskBusy = false;
            }
        });
    }

    private void log(String line) {
        String ts = new SimpleDateFormat("HH:mm:ss", Locale.ROOT).format(new Date());
        String formatted = "[" + ts + "] " + line;
        if (logPane != null) logPane.append(formatted);
        writeLogFile(formatted);
    }

    private synchronized void writeLogFile(String line) {
        if (!isAdded()) return;
        try {
            File dir = new File(requireContext().getFilesDir(), "harukaze_logs");
            if (!dir.exists() && !dir.mkdirs()) return;
            File cur = new File(dir, "session.log");
            if (cur.length() > MAX_LOG_BYTES) {
                if (logWriter != null) { logWriter.close(); logWriter = null; }
                File prev = new File(dir, "session.1.log");
                if (prev.exists()) prev.delete();
                cur.renameTo(prev);
            }
            if (logWriter == null) logWriter = new FileWriter(cur, true);
            logWriter.write(line);
            logWriter.write('\n');
            logWriter.flush();
        } catch (Exception ignored) { }
    }

    private synchronized void clearLogs() {
        try {
            if (logWriter != null) { logWriter.close(); logWriter = null; }
            if (isAdded()) {
                File dir = new File(requireContext().getFilesDir(), "harukaze_logs");
                File[] files = dir.listFiles();
                if (files != null) for (File f : files) f.delete();
            }
        } catch (Exception ignored) { }
        if (logPane != null) logPane.clear();
        log("日志已清空。");
    }

    private void copyLog() {
        if (logPane == null || !isAdded()) return;
        ClipboardManager cm = (ClipboardManager) requireContext().getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("harukaze_log", logPane.text()));
        toast("日志已复制到剪贴板");
    }

    private void writeLogToUri(Uri uri) {
        if (uri == null || !isAdded()) return;
        try (OutputStream os = requireContext().getContentResolver().openOutputStream(uri, "w")) {
            if (os == null) throw new IOException("openOutputStream 返回 null");
            String header = "===== SpeedHunter HaruKaze 日志导出 =====\n"
                    + "时间: " + new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT).format(new Date()) + "\n"
                    + "车机: " + currentHost() + "\n"
                    + "SSH: " + (HaruLinkHub.activeSsh() != null ? HaruLinkHub.sshInfo : "未连接") + "\n"
                    + "========================================\n\n";
            os.write(header.getBytes(StandardCharsets.UTF_8));
            if (logPane != null) os.write(logPane.text().getBytes(StandardCharsets.UTF_8));
            log("✓ 日志已导出。");
        } catch (Exception e) {
            log("✖ 日志导出失败：" + e.getMessage());
        }
    }

    private String queryDisplayName(Uri uri) {
        try (Cursor c = requireContext().getContentResolver().query(uri,
                new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst() && c.getString(0) != null) return c.getString(0);
        } catch (Exception ignored) { }
        return "app.hkp";
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private void toast(String msg) {
        if (isAdded()) Toast.makeText(requireContext(), msg, Toast.LENGTH_SHORT).show();
    }

    @Override
    public void onDestroyView() {
        HaruLinkHub.terminalLog = null;
        if (stopKeeper != null) main.removeCallbacks(stopKeeper);
        if (p2p != null) {
            p2p.close();
            p2p = null;
        }
        synchronized (this) {
            if (logWriter != null) {
                try { logWriter.close(); } catch (IOException ignored) { }
                logWriter = null;
            }
        }
        super.onDestroyView();
    }

    @Override
    public void onDestroy() {
        if (p2pAccess != null) p2pAccess.close();
        bg.shutdownNow();
        super.onDestroy();
    }
}
