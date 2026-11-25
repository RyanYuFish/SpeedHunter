package com.github.speedhunter.ui;

import android.os.Bundle;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;

import com.github.speedhunter.R;
import com.github.speedhunter.core.HookLog;
import com.github.speedhunter.ota.OtaOfficialPusher;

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
 *   <li>仅推包 —— 开=只送包不刷写（默认开，安全侧）；关=传完触发刷写（不可逆，
 *       此时推送页按钮文案变「推送与刷写」）；</li>
 *   <li>免按键 OTA（m03003 起 = 纯通道选择器）—— 开=推送按钮走 10950 官方协议，
 *       关=走 10086 OTA Update 窗口。<b>不启动任何守候、不需要先选包</b>；整链
 *       （建组 → 连上 → 推送）只在推送页按钮被点击后才触发（对齐官方 App 时序）。</li>
 * </ul></p>
 *
 * <p><b>开关拨「关」时</b>会顺手 {@link OtaOfficialPusher#cancelWatch()}：若有一场
 * 按钮触发的守候还在等车机，就退出等待；已进入传包/心跳阶段则不打断，等回调结束。</p>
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
            toast(on ? "仅推包：只送包，不触发刷写" : "传完将触发刷写（不可逆）—— 推送按钮变为「推送与刷写」");
        });

        // m03003：免按键开关 = 通道选择器，只决定推送按钮走哪条协议；
        // 不启动守候、不需要选包 —— 触发整链的唯一入口是推送页按钮点击。
        swOfficial.setOnCheckedChangeListener((b, on) -> {
            if (!b.isPressed()) {
                return;
            }
            OtaSettings.setOfficialChannel(this, on);
            if (on) {
                toast("免按键通道已选：推送按钮将走 10950 官方协议（回推送页点按钮触发）");
            } else {
                // 若有一场按钮触发的守候还在等车机，顺手退出等待；传包/心跳阶段不打断。
                OtaOfficialPusher.cancelWatch();
                toast("已切回默认 10086 通道（等车机进 OTA Update 窗口）");
            }
            HookLog.log(HookLog.OTA + " official channel " + (on ? "ON" : "OFF")
                    + " (settings page; click-triggered only)");
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        swDowngrade.setChecked(OtaSettings.allowDowngrade(this));
        swPushOnly.setChecked(OtaSettings.pushOnly(this));
        // m03003：开关即偏好（通道选择器），不再反映守候服务的运行态。
        swOfficial.setChecked(OtaSettings.officialChannel(this));
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_LONG).show();
    }
}
