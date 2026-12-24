package com.github.speedhunter.ui;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.OpenableColumns;
import android.view.View;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;

import com.github.speedhunter.R;
import com.github.speedhunter.harukaze.AdbClient;
import com.github.speedhunter.harukaze.HaruLinkHub;
import com.github.speedhunter.harukaze.HaruLinkPrefs;
import com.github.speedhunter.harukaze.RemoteFileBackend;
import com.github.speedhunter.harukaze.SafeUploadEngine;
import com.github.speedhunter.harukaze.SafeUploadPolicy;
import com.github.speedhunter.harukaze.SshLink;
import com.google.android.material.chip.Chip;
import com.google.android.material.progressindicator.LinearProgressIndicator;
import com.google.android.material.textfield.TextInputEditText;
import com.jcraft.jsch.ChannelShell;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 现代深炭代码主题仪表终端：
 *   - 优先 SSH PTY（默认目录 /media/flash/userdata/），失败自动降级 SSH exec 行模式；
 *   - 未连接 SSH 时回退探测 ADB 5555（OTA 窗口）；
 *   - 所有 PTY 写入均在独立后台线程完成，避免主线程网络异常。
 */
public final class HaruKazeTerminalActivity extends AppCompatActivity {

    public static final String EXTRA_HOST = "host";

    private static final String DEFAULT_DIR = SafeUploadPolicy.USERDATA_PREFIX;
    private static final int MAX_OUTPUT_CHARS = 160 * 1024;
    private static final String CMD_STOP_LOG =
            "ps | grep -E 'Launcher|bt_util|WifiManager|Bluetooth' | awk '{print $1}' | xargs kill -STOP";
    private static final String CMD_RESUME_LOG =
            "ps | grep -E 'Launcher|bt_util|WifiManager|Bluetooth' | awk '{print $1}' | xargs kill -CONT";

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService bg = Executors.newSingleThreadExecutor();
    private final ExecutorService execBg = Executors.newSingleThreadExecutor();
    private final ExecutorService writeBg = Executors.newSingleThreadExecutor();
    private final ExecutorService uploadBg = Executors.newSingleThreadExecutor();
    private final List<String> history = new ArrayList<>();
    private int historyIdx = -1;

    private String host;
    private SshLink sshLink;
    private volatile ChannelShell channel;
    private volatile OutputStream chanOut;
    private volatile boolean shellReady;
    private volatile boolean cwdInjected;
    private AdbClient adb;
    private boolean modeSsh;
    private volatile boolean closed;
    private volatile AtomicBoolean uploadCancel;

    private TextView tvMode;
    private ScrollView svTerm;
    private TextView tvOutput;
    private Chip chipBottom;
    private View boxUpload;
    private LinearProgressIndicator pbUpload;
    private TextView tvUploadPct;
    private TextInputEditText etInput;

    private final ActivityResultLauncher<String[]> pickUpload = registerForActivityResult(
            new ActivityResultContracts.OpenDocument(), this::startSafeUpload);

    public static Intent createIntent(Context ctx, String host) {
        Intent i = new Intent(ctx, HaruKazeTerminalActivity.class);
        if (host != null && !host.trim().isEmpty()) i.putExtra(EXTRA_HOST, host.trim());
        return i;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        EdgeToEdge.applyWindow(this);
        WindowInsetsControllerCompat ctrl = WindowCompat.getInsetsController(
                getWindow(), getWindow().getDecorView());
        ctrl.setAppearanceLightStatusBars(false);
        ctrl.setAppearanceLightNavigationBars(false);
        getWindow().setNavigationBarColor(0xFF181B22);
        setContentView(R.layout.activity_harukaze_terminal);
        BackGestureCompat.install(this);

        View root = findViewById(R.id.root_hk_terminal);
        final int padTop = root.getPaddingTop();
        final int padBottom = root.getPaddingBottom();
        ViewCompat.setOnApplyWindowInsetsListener(root, (v, insets) -> {
            androidx.core.graphics.Insets bars = insets.getInsets(
                    WindowInsetsCompat.Type.systemBars()
                            | WindowInsetsCompat.Type.displayCutout()
                            | WindowInsetsCompat.Type.ime());
            v.setPadding(v.getPaddingLeft(), padTop + bars.top,
                    v.getPaddingRight(), padBottom + bars.bottom);
            return insets;
        });
        ViewCompat.requestApplyInsets(root);

        String extraHost = getIntent().getStringExtra(EXTRA_HOST);
        host = (extraHost == null || extraHost.trim().isEmpty())
                ? HaruLinkPrefs.host(this) : extraHost.trim();

        tvMode = findViewById(R.id.tv_term_mode);
        svTerm = findViewById(R.id.sv_term);
        tvOutput = findViewById(R.id.tv_term_output);
        chipBottom = findViewById(R.id.chip_term_bottom);
        boxUpload = findViewById(R.id.box_term_upload);
        pbUpload = findViewById(R.id.pb_term_upload);
        tvUploadPct = findViewById(R.id.tv_term_upload_pct);
        etInput = findViewById(R.id.et_term_input);

        findViewById(R.id.btn_term_back).setOnClickListener(v -> finish());
        findViewById(R.id.btn_term_files).setOnClickListener(v -> {
            String ch = modeSsh && sshLink != null && sshLink.isConnected()
                    ? RemoteFileBackend.ID_SSH : RemoteFileBackend.ID_HKTP;
            String dir = RemoteFileBackend.ID_SSH.equals(ch)
                    ? SafeUploadPolicy.USERDATA_PREFIX : null;
            startActivity(HaruKazeFileManagerActivity.createIntent(this, host, ch, dir));
        });
        findViewById(R.id.btn_term_more).setOnClickListener(this::showOverflow);
        findViewById(R.id.btn_term_upload).setOnClickListener(v -> {
            if (!modeSsh || sshLink == null || !sshLink.isConnected()) {
                toast("终端安全上传需先连接 SSH");
                return;
            }
            pickUpload.launch(new String[]{"*/*"});
        });
        findViewById(R.id.btn_term_upload_cancel).setOnClickListener(v -> {
            AtomicBoolean c = uploadCancel;
            if (c != null) c.set(true);
        });
        findViewById(R.id.btn_term_send).setOnClickListener(v -> sendLine());
        etInput.setOnEditorActionListener((v, actionId, ev) -> {
            sendLine();
            return true;
        });

        svTerm.getViewTreeObserver().addOnScrollChangedListener(this::updateBottomChip);
        chipBottom.setOnClickListener(v -> {
            svTerm.fullScroll(View.FOCUS_DOWN);
            chipBottom.setVisibility(View.GONE);
        });

        buildQuickKeys();

        sshLink = HaruLinkHub.activeSsh();
        modeSsh = sshLink != null;
        if (modeSsh) {
            updateModeLabel();
            appendOutput("── SpeedHunter 终端 · SSH PTY 请求中（" + sshLink.getHost()
                    + ":" + sshLink.getPort() + " · " + sshLink.getServerVersion() + "）──\n");
            appendOutput("  若 PTY 被拒绝将自动降级 SSH exec 行模式；菜单或 :probe 查看状态。\n");
            openSsh(sshLink);
        } else {
            updateModeLabel();
            openAdb(host);
        }
    }

    private void buildQuickKeys() {
        LinearLayout bar = findViewById(R.id.box_term_keys);
        addKeyChip(bar, "Ctrl-C", v -> writeRaw(new byte[]{0x03}));
        addKeyChip(bar, "Ctrl-D", v -> writeRaw(new byte[]{0x04}));
        addKeyChip(bar, "Tab", v -> writeRaw(new byte[]{'\t'}));
        addKeyChip(bar, "↑", v -> handleArrow(true));
        addKeyChip(bar, "↓", v -> handleArrow(false));
        addKeyChip(bar, "停止日志", v -> runCommand(CMD_STOP_LOG));
        addKeyChip(bar, "恢复日志", v -> runCommand(CMD_RESUME_LOG));
        addKeyChip(bar, "df -h", v -> runCommand("df -h"));
        addKeyChip(bar, "ls -la", v -> runCommand("ls -la"));
    }

    private void addKeyChip(LinearLayout bar, String label, View.OnClickListener click) {
        Chip chip = new Chip(this);
        chip.setText(label);
        chip.setTextSize(11.5f);
        chip.setEnsureMinTouchTargetSize(false);
        chip.setChipBackgroundColor(android.content.res.ColorStateList.valueOf(0xFF21262D));
        chip.setChipStrokeColor(android.content.res.ColorStateList.valueOf(0xFF30363D));
        chip.setChipStrokeWidth(1f);
        chip.setTextColor(0xFFC9D1D9);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.setMarginEnd(dp(6));
        chip.setLayoutParams(lp);
        chip.setOnClickListener(click);
        bar.addView(chip);
    }

    private void handleArrow(boolean up) {
        if (modeSsh && shellReady && chanOut != null) {
            writeRaw((up ? "\u001b[A" : "\u001b[B").getBytes(StandardCharsets.US_ASCII));
            return;
        }
        if (history.isEmpty()) return;
        if (up) {
            if (historyIdx < 0) historyIdx = history.size() - 1;
            else if (historyIdx > 0) historyIdx--;
        } else {
            if (historyIdx >= 0 && historyIdx < history.size() - 1) historyIdx++;
            else {
                historyIdx = -1;
                etInput.setText("");
                return;
            }
        }
        String h = history.get(historyIdx);
        etInput.setText(h);
        etInput.setSelection(h.length());
    }

    private void showOverflow(View anchor) {
        PopupMenu menu = new PopupMenu(this, anchor);
        menu.getMenu().add(0, 1, 0, "探测链路 (:probe)");
        menu.getMenu().add(0, 2, 1, "重试 PTY (:retry)");
        menu.getMenu().add(0, 3, 2, "复制全部输出");
        menu.getMenu().add(0, 4, 3, "清空屏幕");
        menu.getMenu().add(0, 5, 4, "断开 SSH");
        menu.setOnMenuItemClickListener(item -> {
            switch (item.getItemId()) {
                case 1: probe(); return true;
                case 2: retryPty(); return true;
                case 3:
                    ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                    if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("terminal", tvOutput.getText()));
                    toast("已复制终端输出");
                    return true;
                case 4:
                    tvOutput.setText("");
                    chipBottom.setVisibility(View.GONE);
                    return true;
                case 5:
                    HaruLinkHub.closeSsh();
                    shellReady = false;
                    chanOut = null;
                    updateModeLabel();
                    appendOutput("\n── SSH 会话已手动断开 ──\n");
                    return true;
                default: return false;
            }
        });
        menu.show();
    }

    private void openSsh(final SshLink ssh) {
        bg.execute(() -> {
            ChannelShell old = channel;
            if (old != null) {
                try { old.disconnect(); } catch (Throwable ignored) { }
                channel = null;
            }
            try {
                ChannelShell ch = ssh.openShell(80, 24);
                if (ch.isClosed()) throw new IOException("shell 通道打开后即关闭（PTY 可能被拒绝）");
                channel = ch;
                chanOut = ch.getOutputStream();
                shellReady = true;
                updateModeLabel();
                appendOutput("✓ SSH PTY 就绪（默认目录 " + DEFAULT_DIR + "）。\n");
                if (!cwdInjected) {
                    cwdInjected = true;
                    OutputStream out = chanOut;
                    if (out != null) {
                        out.write(("cd " + DEFAULT_DIR + "\n").getBytes(StandardCharsets.UTF_8));
                        out.flush();
                    }
                }
                InputStreamReader reader = new InputStreamReader(ch.getInputStream(), StandardCharsets.UTF_8);
                char[] buf = new char[2048];
                while (!closed) {
                    int n = reader.read(buf);
                    if (n < 0) break;
                    if (n > 0) appendOutput(new String(buf, 0, n));
                }
            } catch (Exception e) {
                shellReady = false;
                channel = null;
                chanOut = null;
                updateModeLabel();
                appendOutput("\n✖ SSH PTY 不可用：" + e + "\n");
                appendOutput("→ 自动降级 SSH exec 行模式；可点右上菜单「重试 PTY」。\n");
            }
            if (!closed) {
                updateModeLabel();
                appendOutput("\n── PTY 读取结束；当前通道：" + describeChannel() + " ──\n");
            }
        });
    }

    private void retryPty() {
        if (!modeSsh || sshLink == null) {
            appendOutput("(仅 SSH 模式支持 :retry)\n");
            return;
        }
        shellReady = false;
        chanOut = null;
        updateModeLabel();
        appendOutput("重试 SSH PTY…\n");
        openSsh(sshLink);
    }

    private void openAdb(String targetHost) {
        appendOutput("── SpeedHunter 终端 · ADB 行模式（" + targetHost + ":5555）──\n");
        bg.execute(() -> {
            try {
                adb = new AdbClient(targetHost, 5555, 20000);
                adb.handshake();
                updateModeLabel();
                appendOutput("✓ " + adb.getBanner() + "\n> ");
            } catch (Exception e) {
                updateModeLabel();
                appendOutput("✖ SSH 未连接且 ADB 5555 不可达（" + e.getMessage() + "）。\n"
                        + "请先回 HaruKaze 页面点击「连接 SSH」或等待仪表进入 OTA 窗口。\n");
            }
        });
    }

    private String describeChannel() {
        if (!modeSsh) return adb != null ? "ADB 5555" : "未连接";
        if (shellReady && chanOut != null) return "SSH PTY · :" + sshLink.getPort();
        return sshLink != null && sshLink.isConnected()
                ? "SSH exec 兼容模式 · :" + sshLink.getPort() : "SSH 已断开";
    }

    private void updateModeLabel() {
        main.post(() -> tvMode.setText(describeChannel()));
    }

    private void probe() {
        appendOutput("── 链路探测 ──\n");
        appendOutput("  模式: " + (modeSsh ? "SSH" : "ADB") + " / 通道: " + describeChannel() + "\n");
        appendOutput("  SSH session: " + (sshLink != null && sshLink.isConnected() ? "connected" : "disconnected") + "\n");
        appendOutput("  PTY: " + (shellReady ? "ready" : "unavailable") + "\n");
        if (!modeSsh || sshLink == null) return;
        final SshLink s = sshLink;
        execBg.execute(() -> {
            try {
                String out = s.shell("echo SH_EXEC_OK; id; echo SH_EXEC_DONE");
                appendOutput("  exec: " + out.trim().replace("\n", " | ") + "\n");
            } catch (Exception e) {
                appendOutput("  exec: ✖ " + e + "\n");
            }
        });
    }

    private void sendLine() {
        String cmd = etInput.getText() == null ? "" : etInput.getText().toString().trim();
        etInput.setText("");
        historyIdx = -1;
        if (":probe".equals(cmd)) { probe(); return; }
        if (":retry".equals(cmd)) { retryPty(); return; }
        if (":mode".equals(cmd)) { appendOutput("当前通道: " + describeChannel() + "\n"); return; }
        if (cmd.isEmpty()) {
            if (modeSsh && shellReady) writeRaw(new byte[]{'\n'});
            return;
        }
        if (history.isEmpty() || !cmd.equals(history.get(history.size() - 1))) {
            history.add(cmd);
            if (history.size() > 80) history.remove(0);
        }
        runCommand(cmd);
    }

    private void runCommand(String cmd) {
        if (modeSsh) {
            if (shellReady && chanOut != null) {
                final byte[] bytes = (cmd + "\n").getBytes(StandardCharsets.UTF_8);
                writeBg.execute(() -> ptyWrite(bytes, cmd));
                return;
            }
            execFallback(cmd, true);
            return;
        }
        if (adb != null) {
            appendOutput(cmd + "\n");
            final String full = "cd " + DEFAULT_DIR + " 2>/dev/null; " + cmd;
            execBg.execute(() -> {
                try {
                    appendOutput(adb.shell(full) + "\n> ");
                } catch (Exception e) {
                    appendOutput("✖ " + e + "\n> ");
                }
            });
            return;
        }
        appendOutput("✖ 无可用命令通道（SSH 未连、ADB 5555 不可达）。\n");
    }

    private void writeRaw(byte[] bytes) {
        if (modeSsh && shellReady && chanOut != null) {
            writeBg.execute(() -> ptyWrite(bytes, null));
        } else {
            appendOutput("(当前 " + describeChannel() + "：无 PTY，交互按键不可用)\n");
        }
    }

    private void ptyWrite(byte[] bytes, String fallbackCmd) {
        OutputStream out = chanOut;
        if (!shellReady || out == null) {
            if (fallbackCmd != null) execFallback(fallbackCmd, true);
            return;
        }
        try {
            out.write(bytes);
            out.flush();
        } catch (IOException e) {
            shellReady = false;
            chanOut = null;
            updateModeLabel();
            appendOutput("✖ PTY 写入失败，切 exec 行模式：" + e + "\n");
            if (fallbackCmd != null) execFallback(fallbackCmd, true);
        }
    }

    private void execFallback(String cmd, boolean echo) {
        final SshLink s = sshLink;
        if (s == null || !s.isConnected()) {
            appendOutput("✖ SSH 已断开，命令未发送。\n");
            return;
        }
        if (echo) appendOutput(cmd + "\n");
        final String full = "cd " + DEFAULT_DIR + " 2>/dev/null; " + cmd;
        execBg.execute(() -> {
            try {
                appendOutput(s.shell(full));
            } catch (Exception e) {
                appendOutput("✖ " + e + "\n");
            }
        });
    }

    private void startSafeUpload(Uri uri) {
        if (uri == null || sshLink == null || !sshLink.isConnected()) return;
        String safeName = SafeUploadPolicy.sanitizeFileName(queryDisplayName(uri));
        long size = querySize(uri);
        if (size <= 0) {
            toast("无法获取所选文件大小，请改用「文件管理」上传");
            return;
        }
        String target = DEFAULT_DIR + safeName;
        AtomicBoolean cancel = new AtomicBoolean(false);
        uploadCancel = cancel;
        main.post(() -> {
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            boxUpload.setVisibility(View.VISIBLE);
            pbUpload.setProgress(0);
            tvUploadPct.setText("0%");
        });
        uploadBg.execute(() -> {
            try (InputStream in = getContentResolver().openInputStream(uri)) {
                SafeUploadEngine.Result res = SafeUploadEngine.upload(
                        sshLink, in, size, target, false, true,
                        (sent, total) -> main.post(() -> {
                            int pct = total > 0 ? (int) Math.min(100, sent * 100 / total) : 0;
                            pbUpload.setProgress(pct);
                            tvUploadPct.setText(String.format(Locale.ROOT, "%d%%", pct));
                        }),
                        cancel::get,
                        line -> appendOutput(line + "\n"));
                appendOutput("✓ 安全上传完成：" + res.targetPath + "（" + res.bytes + " B）\n");
            } catch (Exception e) {
                appendOutput("✖ 上传失败：" + e.getMessage() + "\n");
            } finally {
                uploadCancel = null;
                main.post(() -> {
                    getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                    boxUpload.setVisibility(View.GONE);
                });
            }
        });
    }

    private void appendOutput(String s) {
        HaruLinkHub.terminal(s);
        main.post(() -> {
            boolean nearBottom = isNearBottom();
            tvOutput.append(s);
            if (tvOutput.length() > MAX_OUTPUT_CHARS) {
                CharSequence cs = tvOutput.getText();
                int cut = cs.length() - MAX_OUTPUT_CHARS;
                tvOutput.setText(cs.subSequence(cut, cs.length()));
            }
            if (nearBottom) {
                svTerm.post(() -> svTerm.fullScroll(View.FOCUS_DOWN));
                chipBottom.setVisibility(View.GONE);
            } else {
                chipBottom.setVisibility(View.VISIBLE);
            }
        });
    }

    private boolean isNearBottom() {
        View child = svTerm.getChildAt(0);
        if (child == null) return true;
        int diff = child.getBottom() - (svTerm.getHeight() + svTerm.getScrollY());
        return diff <= dp(72);
    }

    private void updateBottomChip() {
        chipBottom.setVisibility(isNearBottom() ? View.GONE : View.VISIBLE);
    }

    private String queryDisplayName(Uri uri) {
        try (Cursor c = getContentResolver().query(uri,
                new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst() && c.getString(0) != null) return c.getString(0);
        } catch (Exception ignored) { }
        return "upload.bin";
    }

    private long querySize(Uri uri) {
        try (Cursor c = getContentResolver().query(uri,
                new String[]{OpenableColumns.SIZE}, null, null, null)) {
            if (c != null && c.moveToFirst() && !c.isNull(0)) return c.getLong(0);
        } catch (Exception ignored) { }
        return -1L;
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private void toast(String msg) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
    }

    @Override
    protected void onDestroy() {
        closed = true;
        AtomicBoolean c = uploadCancel;
        if (c != null) c.set(true);
        ChannelShell ch = channel;
        if (ch != null) {
            new Thread(() -> { try { ch.disconnect(); } catch (Throwable ignored) { } }).start();
        }
        AdbClient a = adb;
        if (a != null) a.close();
        bg.shutdownNow();
        execBg.shutdownNow();
        writeBg.shutdownNow();
        uploadBg.shutdownNow();
        super.onDestroy();
    }
}
