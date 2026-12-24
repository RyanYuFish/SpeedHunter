package com.github.speedhunter.ui;

import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AppCompatActivity;

import com.github.speedhunter.R;
import com.github.speedhunter.harukaze.HaruKazeAuthStore;
import com.github.speedhunter.harukaze.HaruLinkPrefs;
import com.github.speedhunter.harukaze.SshLink;
import com.google.android.material.chip.Chip;
import com.google.android.material.textfield.TextInputEditText;

import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * HaruKaze 与私人车辆 SSH 独立配置页：
 *   ① 10088 公开通道密钥槽（默认公版密钥开箱即连，可导入自定义公私钥覆盖或恢复默认）；
 *   ② 私人 SSH 配置（默认端口 22 / 快捷 443 / 自定义 1..65535 + 用户名 + 任意无口令 Ed25519 私钥）；
 *   ③ 备份导出 SAF 目录。
 */
public final class HaruKazeSettingsActivity extends AppCompatActivity {

    private final ExecutorService bg = Executors.newSingleThreadExecutor();
    private boolean updatingPortChips;

    private TextView tvHktpStatus;
    private Chip chipPort22;
    private Chip chipPort443;
    private TextInputEditText etSshPort;
    private TextInputEditText etSshUser;
    private TextView tvSshKey;
    private TextView tvSafStatus;

    private final ActivityResultLauncher<String[]> pickHktpPub = registerForActivityResult(
            new ActivityResultContracts.OpenDocument(), this::onHktpPubPicked);
    private final ActivityResultLauncher<String[]> pickHktpPriv = registerForActivityResult(
            new ActivityResultContracts.OpenDocument(), this::onHktpPrivPicked);
    private final ActivityResultLauncher<String[]> pickSshKey = registerForActivityResult(
            new ActivityResultContracts.OpenDocument(), this::onSshKeyPicked);
    private final ActivityResultLauncher<Uri> pickSafDir = registerForActivityResult(
            new ActivityResultContracts.OpenDocumentTree(), this::onSafDirPicked);

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        EdgeToEdge.applyWindow(this);
        setContentView(R.layout.activity_harukaze_settings);
        EdgeToEdge.apply(findViewById(R.id.root_hk_settings));
        BackGestureCompat.install(this);

        findViewById(R.id.btn_back).setOnClickListener(v -> finish());

        tvHktpStatus = findViewById(R.id.tv_set_hktp_status);
        chipPort22 = findViewById(R.id.chip_port_22);
        chipPort443 = findViewById(R.id.chip_port_443);
        etSshPort = findViewById(R.id.et_set_ssh_port);
        etSshUser = findViewById(R.id.et_set_ssh_user);
        tvSshKey = findViewById(R.id.tv_set_ssh_key);
        tvSafStatus = findViewById(R.id.tv_set_saf_status);

        findViewById(R.id.btn_set_hktp_pub).setOnClickListener(v ->
                pickHktpPub.launch(new String[]{"*/*"}));
        findViewById(R.id.btn_set_hktp_priv).setOnClickListener(v ->
                pickHktpPriv.launch(new String[]{"*/*"}));
        findViewById(R.id.btn_set_hktp_reset).setOnClickListener(v -> {
            HaruKazeAuthStore.clear(this);
            toast("已恢复 10088 公版默认密钥");
            refreshState();
        });

        chipPort22.setOnCheckedChangeListener((btn, checked) -> {
            if (!updatingPortChips && checked) etSshPort.setText("22");
        });
        chipPort443.setOnCheckedChangeListener((btn, checked) -> {
            if (!updatingPortChips && checked) etSshPort.setText("443");
        });

        etSshPort.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { }
            @Override public void afterTextChanged(android.text.Editable s) {
                if (updatingPortChips) return;
                String v = s == null ? "" : s.toString().trim();
                syncPortChips(v);
            }
        });

        findViewById(R.id.btn_set_ssh_save).setOnClickListener(v -> saveSshParams());
        findViewById(R.id.btn_set_ssh_import).setOnClickListener(v ->
                pickSshKey.launch(new String[]{"*/*"}));
        findViewById(R.id.btn_set_ssh_clear).setOnClickListener(v -> {
            HaruLinkPrefs.clearSshKey(this);
            toast("已移除 SSH 私钥");
            refreshState();
        });

        findViewById(R.id.btn_set_saf_pick).setOnClickListener(v -> pickSafDir.launch(null));
        findViewById(R.id.btn_set_saf_clear).setOnClickListener(v -> {
            HaruLinkPrefs.setSafDir(this, null);
            toast("已清除备份导出目录");
            refreshState();
        });

        int port = HaruLinkPrefs.sshPort(this);
        etSshPort.setText(String.valueOf(port));
        etSshUser.setText(HaruLinkPrefs.sshUser(this));
        syncPortChips(String.valueOf(port));
        refreshState();
    }

    private void syncPortChips(String portStr) {
        updatingPortChips = true;
        try {
            chipPort22.setChecked("22".equals(portStr));
            chipPort443.setChecked("443".equals(portStr));
        } finally {
            updatingPortChips = false;
        }
    }

    private void saveSshParams() {
        String rawPort = etSshPort.getText() == null ? "" : etSshPort.getText().toString().trim();
        String user = etSshUser.getText() == null ? "" : etSshUser.getText().toString().trim();
        int port;
        try {
            port = Integer.parseInt(rawPort);
        } catch (NumberFormatException e) {
            toast("请输入合法端口（1–65535）");
            return;
        }
        if (port < 1 || port > 65535) {
            toast("端口须在 1–65535 之间");
            return;
        }
        HaruLinkPrefs.setSshPort(this, port);
        HaruLinkPrefs.setSshUser(this, user);
        syncPortChips(String.valueOf(port));
        toast("已保存：" + HaruLinkPrefs.sshUser(this) + "@" + HaruLinkPrefs.host(this) + ":" + port);
    }

    private void onHktpPubPicked(Uri uri) {
        if (uri == null) return;
        takePersistableRead(uri);
        bg.execute(() -> {
            try {
                HaruKazeAuthStore.savePublicKeyUri(this, uri);
                runOnUiThread(() -> {
                    toast("已导入自定义 10088 公钥，请继续导入对应私钥");
                    refreshState();
                });
            } catch (IOException e) {
                runOnUiThread(() -> toast("导入公钥失败：" + e.getMessage()));
            }
        });
    }

    private void onHktpPrivPicked(Uri uri) {
        if (uri == null) return;
        takePersistableRead(uri);
        bg.execute(() -> {
            try {
                HaruKazeAuthStore.saveKeyUri(this, uri);
                runOnUiThread(() -> {
                    toast("已导入自定义 10088 私钥（已校验与当前公钥匹配）");
                    refreshState();
                });
            } catch (IOException e) {
                runOnUiThread(() -> toast("导入私钥失败：" + e.getMessage()));
            }
        });
    }

    private void onSshKeyPicked(Uri uri) {
        if (uri == null) return;
        bg.execute(() -> {
            try {
                SshLink.KeySummary sum = HaruLinkPrefs.importSshKey(this, uri);
                runOnUiThread(() -> {
                    toast("SSH 私钥已导入：" + sum.type);
                    refreshState();
                });
            } catch (IOException e) {
                runOnUiThread(() -> toast("导入 SSH 私钥失败：" + e.getMessage()));
            }
        });
    }

    private void onSafDirPicked(Uri uri) {
        if (uri == null) return;
        try {
            getContentResolver().takePersistableUriPermission(uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        } catch (SecurityException ignored) { }
        HaruLinkPrefs.setSafDir(this, uri);
        toast("已设置备份导出目录");
        refreshState();
    }

    private void takePersistableRead(Uri uri) {
        try {
            getContentResolver().takePersistableUriPermission(uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } catch (SecurityException ignored) { }
    }

    private void refreshState() {
        if (HaruKazeAuthStore.isUsingDefaultKey(this)) {
            tvHktpStatus.setText("当前：公版默认密钥（开箱即连 hkd 公开固件）");
        } else {
            String pub = HaruKazeAuthStore.hasPublicKey(this) ? "已导入" : "默认公版";
            String priv = HaruKazeAuthStore.hasPrivateKey(this) ? "已导入" : "未导入";
            tvHktpStatus.setText("当前：自定义模式 · 公钥 " + pub + " / 私钥 " + priv);
        }

        if (HaruLinkPrefs.hasSshKey(this)) {
            String fp = HaruLinkPrefs.sshKeyFingerprint(this);
            tvSshKey.setText("SSH 私钥：已就绪（0600 私有存储）\n"
                    + (fp.isEmpty() ? "ssh-ed25519" : fp));
        } else {
            tvSshKey.setText("SSH 私钥：未导入（任意无口令 OpenSSH ssh-ed25519）");
        }

        Uri saf = HaruLinkPrefs.safDir(this);
        tvSafStatus.setText(saf == null ? "未选择" : saf.toString());
    }

    private void toast(String msg) {
        Toast.makeText(this, msg, Toast.LENGTH_LONG).show();
    }

    @Override
    protected void onDestroy() {
        bg.shutdownNow();
        super.onDestroy();
    }
}
