package com.github.speedhunter.ui;

import android.os.Bundle;
import android.view.View;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;

import com.github.speedhunter.R;
import com.github.speedhunter.core.HookLog;
import com.github.speedhunter.mirror.MirrorPortCleaner;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.materialswitch.MaterialSwitch;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** 投屏设置二级页：档位与流畅模式；默认 60fps；ROOT 会话占用清理。 */
public final class MirrorSettingsActivity extends AppCompatActivity {
    private static final int[] FPS = new int[]{60, 30, 20, 15, 10};
    private Spinner spinner;
    private MaterialSwitch swSmooth;
    private TextView tvPortOwnerStatus;
    private MaterialButton btnForceStop, btnRefreshPorts;
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private boolean ready;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_mirror_settings);
        BackGestureCompat.install(this);
        EdgeToEdge.setup(this, findViewById(R.id.root_mirror_settings));
        findViewById(R.id.btn_back).setOnClickListener(v -> finish());

        spinner = findViewById(R.id.spinner_mirror_quality);
        spinner.setAdapter(new ArrayAdapter<>(this,
                android.R.layout.simple_spinner_dropdown_item,
                new String[]{"25.x 高刷：60fps / 3200kbps（默认）", "兼容：30fps / 2000kbps",
                        "流畅：20fps / 1200kbps", "平衡：15fps / 800kbps", "低负载：10fps / 500kbps"}));
        spinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(AdapterView<?> parent, View view, int pos, long id) {
                if (ready) saveQuality(pos);
            }
            @Override public void onNothingSelected(AdapterView<?> parent) { }
        });

        swSmooth = findViewById(R.id.sw_smooth);
        swSmooth.setOnCheckedChangeListener((b, on) -> {
            if (!b.isPressed()) return;
            getSharedPreferences("mirror", MODE_PRIVATE).edit().putBoolean("smooth", on).apply();
            Toast.makeText(this, on ? "连续帧模式" : "关键帧兼容模式（更低负载）", Toast.LENGTH_SHORT).show();
            HookLog.log(HookLog.MIRROR + " settings smooth=" + on);
        });

        findViewById(R.id.btn_reset_mirror_default).setOnClickListener(v -> {
            spinner.setSelection(0);
            swSmooth.setChecked(true);
            getSharedPreferences("mirror", MODE_PRIVATE).edit()
                    .putInt("quality", 0).putBoolean("qualityV2", true).putBoolean("smooth", true).apply();
            Toast.makeText(this, "已恢复默认 60fps / 3200kbps 连续帧", Toast.LENGTH_SHORT).show();
        });

        tvPortOwnerStatus = findViewById(R.id.tv_port_owner_status);
        btnForceStop = findViewById(R.id.btn_force_stop_sessions);
        btnRefreshPorts = findViewById(R.id.btn_refresh_port_owners);
        btnRefreshPorts.setOnClickListener(v -> refreshPortOwners());
        btnForceStop.setOnClickListener(v -> {
            btnForceStop.setEnabled(false);
            tvPortOwnerStatus.setText("正在终止占用 10920/10921/10922 的进程…");
            io.execute(() -> {
                MirrorPortCleaner.Result result = MirrorPortCleaner.forceStopSessions();
                runOnUiThread(() -> {
                    Toast.makeText(this, result.cleaned ? "已释放投屏端口" : "清理未完全成功", Toast.LENGTH_SHORT).show();
                    tvPortOwnerStatus.setText(describe(result));
                    btnForceStop.setEnabled(result.root);
                    HookLog.log(HookLog.MIRROR + " settings force-stop root=" + result.root
                            + " owners=" + result.owners.size() + " busyAfter=" + result.busyAfter.size());
                });
            });
        });
    }

    @Override
    protected void onDestroy() {
        io.shutdownNow();
        super.onDestroy();
    }

    private void refreshPortOwners() {
        tvPortOwnerStatus.setText("正在检测 ROOT 权限与投屏端口占用…");
        btnForceStop.setEnabled(false);
        io.execute(() -> {
            boolean root = MirrorPortCleaner.hasRoot();
            java.util.List<String> busy = MirrorPortCleaner.busyPorts();
            java.util.List<String> owners = root ? MirrorPortCleaner.findOwners() : java.util.Collections.emptyList();
            runOnUiThread(() -> {
                StringBuilder sb = new StringBuilder();
                sb.append(root ? "✔ 已检测到 ROOT 权限" : "✘ 未检测到 ROOT 权限（按钮不可用）");
                sb.append("\n端口 10920/10921/10922：")
                        .append(busy.isEmpty() ? "空闲" : "被占用 · " + join(busy));
                if (!owners.isEmpty()) {
                    sb.append("\n占用者：\n");
                    for (String o : owners) sb.append("· ").append(o).append('\n');
                } else sb.append("\n未识别到具体占用进程（无 ROOT 时无法读取进程名）");
                tvPortOwnerStatus.setText(sb.toString());
                btnForceStop.setEnabled(root);
            });
        });
    }

    private static String join(java.util.List<String> items) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < items.size(); i++) {
            if (i > 0) sb.append("、");
            sb.append(items.get(i));
        }
        return sb.toString();
    }

    private static String describe(MirrorPortCleaner.Result r) {
        StringBuilder sb = new StringBuilder(r.message);
        if (!r.busyBefore.isEmpty()) sb.append("\n清理前：").append(String.join("、", r.busyBefore));
        if (!r.owners.isEmpty()) {
            sb.append("\n已识别占用者：");
            for (String o : r.owners) sb.append("\n· ").append(o);
        }
        return sb.toString();
    }

    @Override
    protected void onResume() {
        super.onResume();
        ready = false;
        spinner.setSelection(loadQuality(this), false);
        swSmooth.setChecked(getSharedPreferences("mirror", MODE_PRIVATE).getBoolean("smooth", true));
        ready = true;
        refreshPortOwners();
    }

    static int loadQuality(android.content.Context c) {
        android.content.SharedPreferences sp = c.getSharedPreferences("mirror", android.content.Context.MODE_PRIVATE);
        int saved;
        if (!sp.getBoolean("qualityV2", false)) {
            saved = sp.contains("quality") ? Math.min(4, sp.getInt("quality", 0) + 1) : 0;
            sp.edit().putInt("quality", saved).putBoolean("qualityV2", true).apply();
        } else {
            saved = sp.getInt("quality", 0);
        }
        return Math.max(0, Math.min(4, saved));
    }

    static int fpsOf(int quality) {
        int q = Math.max(0, Math.min(FPS.length - 1, quality));
        return FPS[q];
    }

    private void saveQuality(int pos) {
        getSharedPreferences("mirror", MODE_PRIVATE).edit()
                .putInt("quality", Math.max(0, Math.min(4, pos))).putBoolean("qualityV2", true).apply();
        HookLog.log(HookLog.MIRROR + " settings fps=" + fpsOf(pos));
    }
}
