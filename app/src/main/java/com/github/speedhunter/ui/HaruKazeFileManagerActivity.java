package com.github.speedhunter.ui;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.provider.OpenableColumns;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.github.speedhunter.R;
import com.github.speedhunter.harukaze.HaruKazeClient;
import com.github.speedhunter.harukaze.HaruLinkHub;
import com.github.speedhunter.harukaze.HaruLinkPrefs;
import com.github.speedhunter.harukaze.HktpFileBackend;
import com.github.speedhunter.harukaze.RemoteFileBackend;
import com.github.speedhunter.harukaze.RemoteFileItem;
import com.github.speedhunter.harukaze.SafeUploadPolicy;
import com.github.speedhunter.harukaze.SshFileBackend;
import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.button.MaterialButtonToggleGroup;
import com.google.android.material.chip.Chip;
import com.google.android.material.chip.ChipGroup;
import com.google.android.material.color.MaterialColors;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.progressindicator.CircularProgressIndicator;
import com.google.android.material.progressindicator.LinearProgressIndicator;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 现代 Material 3 统一仪表文件管理器：
 *   - 默认「10088 公开通道」（对齐 hkd 0.9.2 / HaruLink 1.2.4，零 SSH 依赖）；
 *   - 可切换「SSH 全路径」（复用 HaruLinkHub 活动会话，支持 chmod 与 userdata/**、/tmp/** 原子上传）。
 */
public final class HaruKazeFileManagerActivity extends AppCompatActivity {

    public static final String EXTRA_HOST = "host";
    public static final String EXTRA_CHANNEL = "channel";
    public static final String EXTRA_DIR = "dir";

    private static final String[] CHMOD_MODES = {"777", "755", "644", "600"};

    private final ExecutorService bg = Executors.newSingleThreadExecutor();
    private final AtomicBoolean transferCancel = new AtomicBoolean(false);
    private final FileAdapter adapter = new FileAdapter();

    private String host;
    private RemoteFileBackend backend;
    private String currentDir;
    private String pendingDownloadAbs;
    private boolean switchingChannel;
    private boolean busyTransfer;

    private TextView tvSubtitle;
    private MaterialButtonToggleGroup tgChannel;
    private MaterialButton btnUp;
    private HorizontalScrollView hsvCrumbs;
    private LinearLayout boxCrumbs;
    private View cardProgress;
    private TextView tvProgressLabel;
    private LinearProgressIndicator pbTransfer;
    private TextView tvEmpty;
    private CircularProgressIndicator pbLoading;
    private TextView tvStatus;
    private View btnMkdir;
    private View btnUpload;

    private final ActivityResultLauncher<String[]> pickUpload = registerForActivityResult(
            new ActivityResultContracts.OpenDocument(), this::onUploadPicked);
    private final ActivityResultLauncher<String> pickDownloadDest = registerForActivityResult(
            new ActivityResultContracts.CreateDocument("*/*"), this::onDownloadDestPicked);

    public static Intent createIntent(Context ctx, String host, String channel, String dir) {
        Intent i = new Intent(ctx, HaruKazeFileManagerActivity.class);
        if (host != null && !host.trim().isEmpty()) i.putExtra(EXTRA_HOST, host.trim());
        if (channel != null) i.putExtra(EXTRA_CHANNEL, channel);
        if (dir != null) i.putExtra(EXTRA_DIR, dir);
        return i;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        EdgeToEdge.applyWindow(this);
        setContentView(R.layout.activity_harukaze_files);
        BackGestureCompat.install(this);

        View root = findViewById(R.id.root_hk_files);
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
        String extraChannel = getIntent().getStringExtra(EXTRA_CHANNEL);
        boolean wantSsh = RemoteFileBackend.ID_SSH.equals(extraChannel);
        if (wantSsh && HaruLinkHub.activeSsh() == null) {
            wantSsh = false;
            toast("SSH 未连接，已切回 10088 公开通道");
        }
        backend = wantSsh ? new SshFileBackend() : new HktpFileBackend(this, host);
        String extraDir = getIntent().getStringExtra(EXTRA_DIR);
        currentDir = normalizeDir(extraDir == null || extraDir.trim().isEmpty()
                ? backend.rootDir() : extraDir);

        tvSubtitle = findViewById(R.id.tv_fm_subtitle);
        tgChannel = findViewById(R.id.tg_fm_channel);
        btnUp = findViewById(R.id.btn_fm_up);
        hsvCrumbs = findViewById(R.id.hsv_fm_crumbs);
        boxCrumbs = findViewById(R.id.box_fm_crumbs);
        cardProgress = findViewById(R.id.card_fm_progress);
        tvProgressLabel = findViewById(R.id.tv_fm_progress_label);
        pbTransfer = findViewById(R.id.pb_fm_transfer);
        tvEmpty = findViewById(R.id.tv_fm_empty);
        pbLoading = findViewById(R.id.pb_fm_loading);
        tvStatus = findViewById(R.id.tv_fm_status);
        btnMkdir = findViewById(R.id.btn_fm_mkdir);
        btnUpload = findViewById(R.id.btn_fm_upload);

        RecyclerView rv = findViewById(R.id.rv_fm_list);
        rv.setLayoutManager(new LinearLayoutManager(this));
        rv.setAdapter(adapter);

        findViewById(R.id.btn_back).setOnClickListener(v -> finish());
        findViewById(R.id.btn_fm_refresh).setOnClickListener(v -> loadCurrentDir());
        findViewById(R.id.btn_fm_jump).setOnClickListener(v -> showJumpDialog());
        btnUp.setOnClickListener(v -> goUp());
        btnMkdir.setOnClickListener(v -> showMkdirDialog());
        btnUpload.setOnClickListener(v -> {
            if (busyTransfer) {
                toast("当前有传输任务正在进行");
                return;
            }
            pickUpload.launch(new String[]{"*/*"});
        });
        findViewById(R.id.btn_fm_cancel_transfer).setOnClickListener(v -> {
            transferCancel.set(true);
            setStatus("正在取消传输…");
        });

        switchingChannel = true;
        tgChannel.check(wantSsh ? R.id.btn_fm_ch_ssh : R.id.btn_fm_ch_10088);
        switchingChannel = false;

        tgChannel.addOnButtonCheckedListener((group, checkedId, isChecked) -> {
            if (switchingChannel || !isChecked) return;
            if (checkedId == R.id.btn_fm_ch_ssh) {
                if (HaruLinkHub.activeSsh() == null) {
                    toast("SSH 未连接，请先在 HaruKaze 页面点击「连接 SSH」");
                    switchingChannel = true;
                    tgChannel.check(R.id.btn_fm_ch_10088);
                    switchingChannel = false;
                    return;
                }
                backend = new SshFileBackend();
            } else {
                backend = new HktpFileBackend(this, host);
            }
            currentDir = backend.rootDir();
            updateHeader();
            loadCurrentDir();
        });

        updateHeader();
        loadCurrentDir();
    }

    private void updateHeader() {
        tvSubtitle.setText(host + " · " + backend.channelTitle());
        renderBreadcrumbs();
        btnUp.setEnabled(!isAtRoot());
    }

    private boolean isAtRoot() {
        if (backend.supportsArbitraryPath()) return "/".equals(currentDir);
        return normalizeDir(currentDir).equals(normalizeDir(backend.rootDir()));
    }

    private String normalizeDir(String dir) {
        if (dir == null || dir.trim().isEmpty()) return backend.rootDir();
        String d = dir.trim().replace('\\', '/');
        if (!backend.supportsArbitraryPath()) {
            try {
                String rel = HaruKazeClient.normalizeRemoteDir(d);
                return HaruKazeClient.absPath(rel);
            } catch (IOException ignored) {
                return backend.rootDir();
            }
        }
        if (!d.startsWith("/")) d = "/" + d;
        while (d.length() > 1 && d.endsWith("/")) d = d.substring(0, d.length() - 1);
        return d.equals("/") ? "/" : d + "/";
    }

    private void renderBreadcrumbs() {
        boxCrumbs.removeAllViews();
        String root = backend.supportsArbitraryPath() ? "/" : backend.rootDir();
        if (backend.supportsArbitraryPath()) {
            addCrumb("/", "/");
            String trimmed = currentDir.startsWith("/") ? currentDir.substring(1) : currentDir;
            String[] parts = trimmed.split("/");
            StringBuilder acc = new StringBuilder("/");
            for (String p : parts) {
                if (p.isEmpty()) continue;
                acc.append(p).append('/');
                addCrumb(p, acc.toString());
            }
        } else {
            addCrumb("harukaze", root);
            String rel = "";
            try { rel = HaruKazeClient.normalizeRemoteDir(currentDir); } catch (IOException ignored) { }
            if (!rel.isEmpty()) {
                String[] parts = rel.split("/");
                StringBuilder acc = new StringBuilder();
                for (String p : parts) {
                    if (p.isEmpty()) continue;
                    if (acc.length() > 0) acc.append('/');
                    acc.append(p);
                    addCrumb(p, HaruKazeClient.absPath(acc.toString()));
                }
            }
        }
        hsvCrumbs.post(() -> hsvCrumbs.fullScroll(View.FOCUS_RIGHT));
    }

    private void addCrumb(String label, String targetDir) {
        if (boxCrumbs.getChildCount() > 0) {
            TextView sep = new TextView(this);
            sep.setText("›");
            sep.setTextColor(MaterialColors.getColor(sep,
                    com.google.android.material.R.attr.colorOnSurfaceVariant));
            sep.setPadding(4, 0, 4, 0);
            boxCrumbs.addView(sep);
        }
        MaterialButton btn = new MaterialButton(this, null,
                com.google.android.material.R.attr.borderlessButtonStyle);
        btn.setText(label);
        btn.setAllCaps(false);
        btn.setTextSize(12f);
        btn.setMinWidth(0);
        btn.setMinimumWidth(0);
        btn.setMinHeight(0);
        btn.setMinimumHeight(0);
        btn.setPadding(12, 8, 12, 8);
        btn.setOnClickListener(v -> {
            currentDir = normalizeDir(targetDir);
            updateHeader();
            loadCurrentDir();
        });
        boxCrumbs.addView(btn);
    }

    private void goUp() {
        if (isAtRoot()) return;
        String d = currentDir;
        while (d.length() > 1 && d.endsWith("/")) d = d.substring(0, d.length() - 1);
        int idx = d.lastIndexOf('/');
        String parent = idx <= 0 ? "/" : d.substring(0, idx + 1);
        if (!backend.supportsArbitraryPath() && !parent.startsWith(backend.rootDir())) {
            parent = backend.rootDir();
        }
        currentDir = normalizeDir(parent);
        updateHeader();
        loadCurrentDir();
    }

    private void loadCurrentDir() {
        final RemoteFileBackend active = backend;
        final String dir = currentDir;
        pbLoading.setVisibility(View.VISIBLE);
        tvEmpty.setVisibility(View.GONE);
        setStatus("正在读取 " + dir + " …");
        bg.execute(() -> {
            try {
                List<RemoteFileItem> items = active.list(dir, this::postStatus);
                runOnUiThread(() -> {
                    pbLoading.setVisibility(View.GONE);
                    adapter.submit(items);
                    tvEmpty.setVisibility(items.isEmpty() ? View.VISIBLE : View.GONE);
                    tvEmpty.setText("空目录\n" + dir);
                    setStatus(items.size() + " 项 · " + dir);
                });
            } catch (IOException e) {
                runOnUiThread(() -> {
                    pbLoading.setVisibility(View.GONE);
                    adapter.submit(new ArrayList<>());
                    tvEmpty.setVisibility(View.VISIBLE);
                    tvEmpty.setText("读取失败\n" + e.getMessage());
                    setStatus("✖ " + e.getMessage());
                });
            }
        });
    }

    private void showJumpDialog() {
        TextInputLayout til = createDialogInput("绝对目录路径", currentDir);
        TextInputEditText et = (TextInputEditText) til.getEditText();
        new MaterialAlertDialogBuilder(this)
                .setTitle("跳转路径")
                .setView(wrapDialogPadding(til))
                .setMessage(backend.supportsArbitraryPath()
                        ? "输入仪表上任意绝对目录路径（如 /media/flash/userdata/ 或 /tmp/）"
                        : "10088 公开通道限定在 " + HaruKazeClient.HARUKAZE_ROOT_ABS + " 内")
                .setPositiveButton("跳转", (d, w) -> {
                    String raw = et == null || et.getText() == null ? "" : et.getText().toString().trim();
                    if (raw.isEmpty()) return;
                    if (!backend.supportsArbitraryPath()) {
                        try {
                            currentDir = HaruKazeClient.absPath(HaruKazeClient.normalizeRemoteDir(raw));
                        } catch (IOException e) {
                            toast(e.getMessage());
                            return;
                        }
                    } else {
                        currentDir = normalizeDir(raw);
                    }
                    updateHeader();
                    loadCurrentDir();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void showMkdirDialog() {
        TextInputLayout til = createDialogInput("新文件夹名称", "");
        TextInputEditText et = (TextInputEditText) til.getEditText();
        new MaterialAlertDialogBuilder(this)
                .setTitle("新建文件夹")
                .setView(wrapDialogPadding(til))
                .setPositiveButton("创建", (d, w) -> {
                    String name = et == null || et.getText() == null ? "" : et.getText().toString().trim();
                    if (name.isEmpty() || name.contains("/") || name.contains("\\") || "..".equals(name)) {
                        toast("文件夹名称不合法");
                        return;
                    }
                    String target = joinPath(currentDir, name);
                    final RemoteFileBackend active = backend;
                    bg.execute(() -> {
                        try {
                            active.mkdir(target, this::postStatus);
                            runOnUiThread(() -> {
                                toast("已创建 " + name);
                                loadCurrentDir();
                            });
                        } catch (IOException e) {
                            runOnUiThread(() -> {
                                setStatus("✖ " + e.getMessage());
                                toast("创建失败：" + e.getMessage());
                            });
                        }
                    });
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void onUploadPicked(Uri uri) {
        if (uri == null || busyTransfer) return;
        String rawName = queryDisplayName(uri);
        String safeName = SafeUploadPolicy.sanitizeFileName(rawName);
        long declaredSize = querySize(uri);
        final RemoteFileBackend active = backend;
        final String dir = currentDir;

        busyTransfer = true;
        transferCancel.set(false);
        showProgress("准备上传 " + safeName + " …", 0);

        bg.execute(() -> {
            File staged = null;
            InputStream in = null;
            try {
                long size = declaredSize;
                if (size <= 0) {
                    staged = File.createTempFile("fm-stage-", ".tmp", getCacheDir());
                    try (InputStream src = getContentResolver().openInputStream(uri);
                         OutputStream out = new FileOutputStream(staged)) {
                        if (src == null) throw new IOException("无法读取所选文件");
                        byte[] buf = new byte[32768];
                        int n;
                        long tot = 0;
                        while ((n = src.read(buf)) > 0) {
                            if (transferCancel.get()) throw new IOException("上传已取消");
                            out.write(buf, 0, n);
                            tot += n;
                        }
                        size = tot;
                    }
                    in = new FileInputStream(staged);
                } else {
                    in = getContentResolver().openInputStream(uri);
                    if (in == null) throw new IOException("无法读取所选文件");
                }
                final long totalSize = size;
                long sent = active.upload(dir, safeName, in, totalSize, staged,
                        (done, total) -> updateProgress("上传 " + safeName, done, total > 0 ? total : totalSize),
                        transferCancel::get, this::postStatus);
                runOnUiThread(() -> {
                    finishProgress();
                    toast("上传完成：" + safeName + "（" + formatSize(sent) + "）");
                    loadCurrentDir();
                });
            } catch (IOException e) {
                runOnUiThread(() -> {
                    finishProgress();
                    setStatus("✖ 上传失败：" + e.getMessage());
                    toast("上传失败：" + e.getMessage());
                });
            } finally {
                if (in != null) try { in.close(); } catch (IOException ignored) { }
                if (staged != null) try { staged.delete(); } catch (Throwable ignored) { }
            }
        });
    }

    private void onDownloadDestPicked(Uri destUri) {
        String abs = pendingDownloadAbs;
        pendingDownloadAbs = null;
        if (destUri == null || abs == null || busyTransfer) return;

        String name = SafeUploadPolicy.basename(abs);
        final RemoteFileBackend active = backend;
        busyTransfer = true;
        transferCancel.set(false);
        showProgress("正在导出 " + name + " …", 0);

        bg.execute(() -> {
            try (OutputStream out = getContentResolver().openOutputStream(destUri)) {
                if (out == null) throw new IOException("无法写入目标文件");
                long got = active.download(abs, out,
                        (done, total) -> updateProgress("下载 " + name, done, total),
                        this::postStatus);
                runOnUiThread(() -> {
                    finishProgress();
                    toast("已下载 " + name + "（" + formatSize(got) + "）");
                    setStatus("✓ 已导出 " + name + "（" + formatSize(got) + "）");
                });
            } catch (IOException e) {
                runOnUiThread(() -> {
                    finishProgress();
                    setStatus("✖ 下载失败：" + e.getMessage());
                    toast("下载失败：" + e.getMessage());
                });
            }
        });
    }

    private void showItemSheet(RemoteFileItem item) {
        String abs = joinPath(currentDir, item.name);
        BottomSheetDialog sheet = new BottomSheetDialog(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundResource(R.drawable.bg_sheet_surface);
        int pad = dp(20);
        root.setPadding(pad, dp(12), pad, dp(24));

        View handle = new View(this);
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(dp(36), dp(4));
        hlp.gravity = android.view.Gravity.CENTER_HORIZONTAL;
        hlp.bottomMargin = dp(16);
        handle.setLayoutParams(hlp);
        handle.setBackgroundResource(R.drawable.bg_drag_handle);
        root.addView(handle);

        TextView title = new TextView(this);
        title.setText(item.name);
        title.setTypeface(android.graphics.Typeface.MONOSPACE, android.graphics.Typeface.BOLD);
        title.setTextSize(16f);
        title.setTextColor(MaterialColors.getColor(title,
                com.google.android.material.R.attr.colorOnSurface));
        root.addView(title);

        TextView pathTv = new TextView(this);
        pathTv.setText(abs + (item.dir ? "/" : "  ·  " + formatSize(item.sizeBytes))
                + (item.modeOctal == null ? "" : "  ·  mode " + item.modeOctal)
                + (item.deleteProtected ? "  ·  受保护" : ""));
        pathTv.setTypeface(android.graphics.Typeface.MONOSPACE);
        pathTv.setTextSize(11.5f);
        pathTv.setTextColor(MaterialColors.getColor(pathTv,
                com.google.android.material.R.attr.colorOnSurfaceVariant));
        pathTv.setPadding(0, dp(4), 0, dp(14));
        root.addView(pathTv);

        if (item.dir) {
            addSheetButton(root, "进入目录", R.drawable.ic_folder, true, () -> {
                sheet.dismiss();
                currentDir = normalizeDir(abs + "/");
                updateHeader();
                loadCurrentDir();
            });
        } else {
            addSheetButton(root, "下载到本地", R.drawable.ic_download, true, () -> {
                sheet.dismiss();
                pendingDownloadAbs = abs;
                pickDownloadDest.launch(item.name);
            });
        }

        addSheetButton(root, "复制绝对路径", R.drawable.ic_copy, true, () -> {
            sheet.dismiss();
            ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("path", abs));
            toast("已复制：" + abs);
        });

        if (backend.supportsChmod()) {
            TextView lbl = new TextView(this);
            lbl.setText("一键授权（chmod）");
            lbl.setTextSize(12f);
            lbl.setTextColor(MaterialColors.getColor(lbl,
                    com.google.android.material.R.attr.colorOnSurfaceVariant));
            lbl.setPadding(0, dp(10), 0, dp(4));
            root.addView(lbl);

            ChipGroup cg = new ChipGroup(this);
            for (String mode : CHMOD_MODES) {
                Chip chip = new Chip(this);
                chip.setText(mode);
                chip.setOnClickListener(v -> {
                    sheet.dismiss();
                    runChmod(abs, mode);
                });
                cg.addView(chip);
            }
            root.addView(cg);
        }

        MaterialButton del = new MaterialButton(this, null,
                com.google.android.material.R.attr.materialButtonOutlinedStyle);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dlp.topMargin = dp(10);
        del.setLayoutParams(dlp);
        del.setText(item.deleteProtected ? "受保护核心路径（不可删除）" : (item.dir ? "删除目录" : "删除文件"));
        del.setIconResource(R.drawable.ic_delete_log);
        del.setEnabled(!item.deleteProtected);
        if (!item.deleteProtected) {
            int err = MaterialColors.getColor(del, com.google.android.material.R.attr.colorError);
            del.setTextColor(err);
            del.setIconTint(android.content.res.ColorStateList.valueOf(err));
        }
        del.setOnClickListener(v -> {
            sheet.dismiss();
            confirmDelete(item, abs);
        });
        root.addView(del);

        sheet.setContentView(root);
        sheet.show();
    }

    private void addSheetButton(LinearLayout parent, String text, int iconRes,
                                boolean enabled, Runnable action) {
        MaterialButton b = new MaterialButton(this, null,
                com.google.android.material.R.attr.materialButtonStyle);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(6);
        b.setLayoutParams(lp);
        b.setText(text);
        b.setIconResource(iconRes);
        int bg = MaterialColors.getColor(b, com.google.android.material.R.attr.colorSecondaryContainer);
        int fg = MaterialColors.getColor(b, com.google.android.material.R.attr.colorOnSecondaryContainer);
        b.setBackgroundTintList(android.content.res.ColorStateList.valueOf(bg));
        b.setTextColor(fg);
        b.setIconTint(android.content.res.ColorStateList.valueOf(fg));
        b.setEnabled(enabled);
        b.setOnClickListener(v -> action.run());
        parent.addView(b);
    }

    private void runChmod(String abs, String mode) {
        final RemoteFileBackend active = backend;
        bg.execute(() -> {
            try {
                String actual = active.chmod(abs, mode, this::postStatus);
                runOnUiThread(() -> {
                    toast("chmod " + mode + " 完成（回读 " + actual + "）");
                    loadCurrentDir();
                });
            } catch (IOException e) {
                runOnUiThread(() -> {
                    setStatus("✖ chmod 失败：" + e.getMessage());
                    toast("chmod 失败：" + e.getMessage());
                });
            }
        });
    }

    private void confirmDelete(RemoteFileItem item, String abs) {
        new MaterialAlertDialogBuilder(this)
                .setTitle(item.dir ? "确认删除目录？" : "确认删除文件？")
                .setMessage("将永久删除车端路径：\n" + abs
                        + (item.dir ? "\n（含其下所有子文件与子目录）" : ""))
                .setPositiveButton("确认删除", (d, w) -> {
                    final RemoteFileBackend active = backend;
                    bg.execute(() -> {
                        try {
                            active.delete(abs, item.dir, this::postStatus);
                            runOnUiThread(() -> {
                                toast("已删除 " + item.name);
                                loadCurrentDir();
                            });
                        } catch (IOException e) {
                            runOnUiThread(() -> {
                                setStatus("✖ 删除失败：" + e.getMessage());
                                toast("删除失败：" + e.getMessage());
                            });
                        }
                    });
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private String joinPath(String dir, String name) {
        String d = dir.endsWith("/") ? dir : dir + "/";
        return d + name;
    }

    private void showProgress(String label, int pct) {
        cardProgress.setVisibility(View.VISIBLE);
        tvProgressLabel.setText(label);
        pbTransfer.setIndeterminate(false);
        pbTransfer.setProgress(pct);
    }

    private void updateProgress(String label, long done, long total) {
        runOnUiThread(() -> {
            cardProgress.setVisibility(View.VISIBLE);
            if (total > 0) {
                int pct = (int) Math.min(100, (done * 100) / total);
                pbTransfer.setIndeterminate(false);
                pbTransfer.setProgress(pct);
                tvProgressLabel.setText(label + "  " + pct + "% (" + formatSize(done) + " / " + formatSize(total) + ")");
            } else {
                pbTransfer.setIndeterminate(true);
                tvProgressLabel.setText(label + "  " + formatSize(done));
            }
        });
    }

    private void finishProgress() {
        busyTransfer = false;
        cardProgress.setVisibility(View.GONE);
    }

    private void postStatus(String msg) {
        runOnUiThread(() -> setStatus(msg));
    }

    private void setStatus(String msg) {
        tvStatus.setText(msg);
    }

    private String queryDisplayName(Uri uri) {
        try (Cursor c = getContentResolver().query(uri,
                new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                String n = c.getString(0);
                if (n != null && !n.isEmpty()) return n;
            }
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

    private TextInputLayout createDialogInput(String hint, String initial) {
        TextInputLayout til = new TextInputLayout(this, null,
                com.google.android.material.R.attr.textInputOutlinedStyle);
        til.setHint(hint);
        TextInputEditText et = new TextInputEditText(til.getContext());
        et.setSingleLine(true);
        et.setTypeface(android.graphics.Typeface.MONOSPACE);
        et.setText(initial);
        if (initial != null) et.setSelection(initial.length());
        til.addView(et);
        return til;
    }

    private View wrapDialogPadding(View child) {
        FrameLayout f = new FrameLayout(this);
        f.setPadding(dp(20), dp(12), dp(20), dp(4));
        f.addView(child);
        return f;
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private static String formatSize(long bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024) return String.format(Locale.ROOT, "%.1f KiB", bytes / 1024.0);
        return String.format(Locale.ROOT, "%.2f MiB", bytes / (1024.0 * 1024.0));
    }

    private void toast(String msg) {
        Toast.makeText(this, msg, Toast.LENGTH_LONG).show();
    }

    @Override
    protected void onDestroy() {
        transferCancel.set(true);
        bg.shutdownNow();
        super.onDestroy();
    }

    private final class FileAdapter extends RecyclerView.Adapter<FileVH> {
        private final List<RemoteFileItem> items = new ArrayList<>();

        void submit(List<RemoteFileItem> next) {
            items.clear();
            items.addAll(next);
            notifyDataSetChanged();
        }

        @NonNull
        @Override
        public FileVH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            View v = LayoutInflater.from(parent.getContext())
                    .inflate(R.layout.item_remote_file, parent, false);
            return new FileVH(v);
        }

        @Override
        public void onBindViewHolder(@NonNull FileVH h, int position) {
            RemoteFileItem item = items.get(position);
            h.name.setText(item.dir ? item.name + "/" : item.name);
            StringBuilder meta = new StringBuilder();
            meta.append(item.dir ? "目录" : formatSize(item.sizeBytes));
            if (item.modeOctal != null && !item.modeOctal.isEmpty()) {
                meta.append("  ·  ").append(item.modeOctal);
            }
            if (item.deleteProtected) {
                meta.append("  ·  受保护");
            }
            h.meta.setText(meta.toString());

            h.icon.setImageResource(item.dir ? R.drawable.ic_folder : R.drawable.ic_file_doc);
            int bgAttr = item.dir
                    ? com.google.android.material.R.attr.colorPrimaryContainer
                    : com.google.android.material.R.attr.colorSecondaryContainer;
            int fgAttr = item.dir
                    ? com.google.android.material.R.attr.colorOnPrimaryContainer
                    : com.google.android.material.R.attr.colorOnSecondaryContainer;
            h.iconBox.getBackground().mutate().setTint(MaterialColors.getColor(h.iconBox, bgAttr));
            h.icon.setImageTintList(android.content.res.ColorStateList.valueOf(
                    MaterialColors.getColor(h.icon, fgAttr)));

            h.itemView.setOnClickListener(v -> {
                if (item.dir) {
                    currentDir = normalizeDir(joinPath(currentDir, item.name) + "/");
                    updateHeader();
                    loadCurrentDir();
                } else {
                    showItemSheet(item);
                }
            });
            h.more.setOnClickListener(v -> showItemSheet(item));
        }

        @Override
        public int getItemCount() {
            return items.size();
        }
    }

    private static final class FileVH extends RecyclerView.ViewHolder {
        final FrameLayout iconBox;
        final ImageView icon;
        final TextView name;
        final TextView meta;
        final ImageButton more;

        FileVH(View v) {
            super(v);
            iconBox = v.findViewById(R.id.fm_icon_box);
            icon = v.findViewById(R.id.fm_icon);
            name = v.findViewById(R.id.fm_name);
            meta = v.findViewById(R.id.fm_meta);
            more = v.findViewById(R.id.fm_more);
        }
    }
}
