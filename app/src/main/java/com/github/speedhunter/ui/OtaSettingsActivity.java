package com.github.speedhunter.ui;

import android.os.Bundle;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;

import com.github.speedhunter.R;
import com.github.speedhunter.core.HookLog;
import com.github.speedhunter.ota.OtaOfficialPusher;
import com.github.speedhunter.ota.OtaPushService;

import java.io.File;

/**
 * 「OTA 推送设置」二级页 —— 三个开关的家（m02767：从页内卡片改成独立 Activity）。
 *
 * <p><b>结构与 TuneActivity / CustomKeyActivity 同款</b>：btn_back + PageTitle + CardBlock；
 * 预测式返回手势靠 manifest 的 enableOnBackInvokedCallback + 显式返回键，
 * 本页<b>不注册</b>任何 OnBackPressedCallback（BackGestureCompat 结论：注册消费型回调
 * 会令系统返回动画不播）。</p>
 *
 * <p><b>三个开关的语义</b>（落 {@link OtaSettings}，推送页实时读）：
 * <ul>
 *   <li>允许降级 —— 车机版本高于包内版本时仍推（默认关）；</li>
 *   <li>仅推包 —— 开=只送包不刷写（默认开，安全侧）；关=传完触发刷写（不可逆）；</li>
 *   <li>免按键 OTA —— 开=前台服务守候 10950，连上即按官方序列推送；关=取消守候。
 *       打开前校验推送页选过包且六项检查已过（结果由推送页持久化进来）。</li>
 * </ul></p>
 *
 * <p><b>守候中跑哪去了</b>：推送交给 {@link OtaPushService} 前台服务，退回推送页照样跑；
 * 日志回到推送页的 log 区（fragment 在 onResume 里重新挂 sink）。</p>
 */
public final class OtaSettingsActivity extends AppCompatActivity {

    private com.google.android.material.materialswitch.MaterialSwitch swDowngrade;
    private com.google.android.material.materialswitch.MaterialSwitch swPushOnly;
    private com.google.android.material.materialswitch.MaterialSwitch swOfficial;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_ota_settings);
        BackGestureCompat.install(this);
        EdgeToEdge.setup(this, findViewById(R.id.root_ota_settings));

        swDowngrade = findViewById(R.id.sw_downgrade);
        swPushOnly = findViewById(R.id.sw_pushonly);
        swOfficial = findViewById(R.id.sw_official_push);

        findViewById(R.id.btn_back).setOnClickListener(v -> finish());

        swDowngrade.setOnCheckedChangeListener((b, on) -> {
            if (!b.isPressed()) {
                return; // 代码 setChecked 的状态同步不触发业务
            }
            OtaSettings.setAllowDowngrade(this, on);
            toast(on ? "允许降级：刷完即回退到包内版本" : "允许降级已关");
        });

        swPushOnly.setOnCheckedChangeListener((b, on) -> {
            if (!b.isPressed()) {
                return;
            }
            OtaSettings.setPushOnly(this, on);
            toast(on ? "仅推包：只送包，不触发刷写" : "传完将触发刷写（不可逆）");
        });

        // 免按键开关 = 守候的开始/取消，不是单纯的状态位
        swOfficial.setOnCheckedChangeListener((b, on) -> {
            if (!b.isPressed()) {
                return;
            }
            if (on) {
                tryStartOfficialWatch();
            } else {
                stopOfficialWatch();
            }
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        swDowngrade.setChecked(OtaSettings.allowDowngrade(this));
        swPushOnly.setChecked(OtaSettings.pushOnly(this));
        // 实际状态以服务为准（守候可能已在推送页启动/被回调结束）
        swOfficial.setChecked(OtaPushService.isProbeRunning());
    }

    /** 开关拨到「开」：校验持久化的包（选过 + 六项过 + 文件还在），通过即进守候。 */
    private void tryStartOfficialWatch() {
        final String path = OtaSettings.pickedPath(this);
        if (path == null) {
            revertOfficial("先回推送页选包并跑完六项检查，再回来开这个开关");
            return;
        }
        if (!OtaSettings.pickedOk(this)) {
            revertOfficial("上次的包没过六项检查 —— 回推送页换包或先修包");
            return;
        }
        final File f = new File(path);
        if (!f.isFile()) {
            revertOfficial("缓存的包已不在（清缓存/重启会失效）—— 回推送页重新选包");
            return;
        }
        if (OtaPushService.isProbeRunning()) {
            toast("守候已在进行");
            return;
        }
        final boolean autoFlash = OtaSettings.autoFlash(this);
        OtaPushService.startOfficialWatchPush(this, path,
                OtaSettings.allowDowngrade(this), autoFlash);
        toast("免按键守候已开启：连上 10950 即自动推送（退回推送页看日志）");
        HookLog.log(HookLog.OTA + " official watch started from settings page: "
                + f.getName() + " flash=" + autoFlash);
    }

    /** 开关拨回「关」：取消守候（已进入传包/心跳阶段则本次不可打断，等回调结束）。 */
    private void stopOfficialWatch() {
        OtaOfficialPusher.cancelWatch();
        OtaPushService.stop(this);
        toast("免按键守候已取消（若已在传包/心跳阶段则等本轮回调结束）");
    }

    private void revertOfficial(String why) {
        swOfficial.setChecked(false);
        toast(why);
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_LONG).show();
    }
}