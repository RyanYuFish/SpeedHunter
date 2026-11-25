package com.github.speedhunter.ui;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * OTA 推送设置（{@link OtaSettingsActivity} 二级页与推送页 {@link OtaFragment} 的共享读写层）。
 *
 * <p>原先三个开关是推送页页内卡片（View 状态，仅存于本页存活期）；改为二级页后，
 * 开关在设置页、消费在推送页，中间隔着两个 Activity，状态必须落 SharedPreferences。
 * 推送页选包/六项检查的结果也一并持久化，免按键开关打开时据此校验能不能守候。</p>
 *
 * <p>用默认 SharedPreferences（与 TuneActivity 的 prefs() 同一个文件）。
 * 默认值取向：<b>安全侧</b>——仅推包默认开（刷写必须显式关掉这个开关才触发）、
 * 允许降级默认关、免按键默认关。</p>
 */
public final class OtaSettings {

    private static final String KEY_ALLOW_DOWNGRADE = "ota_allow_downgrade";
    private static final String KEY_PUSH_ONLY = "ota_push_only";
    /** 推送页最后选定的包（已拷到私有缓存，进程存活期内可直读）+ 六项检查结论。 */
    private static final String KEY_PICKED_PATH = "ota_picked_path";
    private static final String KEY_PICKED_OK = "ota_picked_ok";

    private OtaSettings() {
    }

    static SharedPreferences prefs(Context c) {
        return android.preference.PreferenceManager.getDefaultSharedPreferences(c);
    }

    /** 允许降级：车机版本高于包内版本时仍放行（AE7 回退场景），默认关。 */
    public static boolean allowDowngrade(Context c) {
        return prefs(c).getBoolean(KEY_ALLOW_DOWNGRADE, false);
    }

    static void setAllowDowngrade(Context c, boolean on) {
        prefs(c).edit().putBoolean(KEY_ALLOW_DOWNGRADE, on).apply();
    }

    /** 仅推包：开=只送包不刷写（默认）；关=传完触发刷写（不可逆）。 */
    public static boolean pushOnly(Context c) {
        return prefs(c).getBoolean(KEY_PUSH_ONLY, true);
    }

    static void setPushOnly(Context c, boolean on) {
        prefs(c).edit().putBoolean(KEY_PUSH_ONLY, on).apply();
    }

    /** 推送完自动触发刷写 = 「仅推包」开关的反相。 */
    public static boolean autoFlash(Context c) {
        return !pushOnly(c);
    }

    /**
     * 持久化推送页选定的包（六项检查结论一并记录）。
     *
     * <p>路径指向本 App 私有缓存里的拷贝，清缓存/重启后失效——所以只作
     * 「免按键开关能否打开」的软校验：路径读不到时设置页会要求回推送页重选。</p>
     */
    public static void persistPicked(Context c, String path, boolean pushable) {
        prefs(c).edit().putString(KEY_PICKED_PATH, path)
                .putBoolean(KEY_PICKED_OK, pushable).apply();
    }

    static String pickedPath(Context c) {
        return prefs(c).getString(KEY_PICKED_PATH, null);
    }

    static boolean pickedOk(Context c) {
        return prefs(c).getBoolean(KEY_PICKED_OK, false);
    }
}