package io.github.dunxuan.hongguoorientationfix;

import android.app.Activity;
import android.content.pm.ActivityInfo;
import android.util.Log;

import java.lang.reflect.Method;

import io.github.libxposed.api.XposedModule;
import io.github.libxposed.api.XposedModuleInterface.ModuleLoadedParam;
import io.github.libxposed.api.XposedModuleInterface.PackageLoadedParam;
import io.github.libxposed.api.XposedModuleInterface.PackageReadyParam;

/**
 * 红果要翻转（HONGGUO Flip）—— 修复红果免费短剧（com.phoenix.read）横屏播放
 * 锁定单一横屏方向、无法随设备左右翻转的问题。
 *
 * <h2>根因（真机三组对照实验，2026-12-02，Redmi Note 12 Turbo / Android 15）</h2>
 *
 * <p>红果横屏页 {@code ShortSeriesLandActivity} 的 manifest 声明是
 * {@code android:screenOrientation="userLandscape"}（{@code 11}）。系统
 * {@code USER_ROTATION_LOCKED}（自动旋转关闭）时，<b>{@code USER_*} 家族
 * 受旋转锁限制、不启用传感器</b>，所以画面永远停在进入时的那一侧。
 *
 * <p>三组实测（均在锁定态、{@code accelerometer_rotation=0}）：
 *
 * <table>
 *   <tr><th>方向值</th><th>能否左右翻</th></tr>
 *   <tr><td>{@code 11} USER_LANDSCAPE（红果原生）</td><td>❌ 不转</td></tr>
 *   <tr><td>{@code 6} SENSOR_LANDSCAPE</td><td>✅ 能转</td></tr>
 *   <tr><td>{@code 0}/{@code 8} 固定方向</td><td>✅ 能转</td></tr>
 * </table>
 *
 * <p>关键：{@code SENSOR_*} 家族<b>不受</b>旋转锁限制。抖音
 * {@code LandscapeFeedActivity} 正是靠 manifest 的 {@code sensorLandscape(6)}
 * 在锁定态下正常翻转（实测 {@code mRotation} 1↔3 而开关关闭）。
 *
 * <h2>修复</h2>
 *
 * <p>只需一件事：<b>把横屏页的方向从 {@code 11} 改成 {@code 6}</b>，
 * 旋转判定与执行全部交给系统——与抖音同一条路径，因此旋转动画、
 * 手感完全一致，且没有 App 层注入带来的额外延迟。
 *
 * <ol>
 *   <li>{@code onCreate} 主动下发一次 {@code SENSOR_LANDSCAPE(6)}，
 *       覆盖 manifest 推导出来的 {@code 11}；</li>
 *   <li>hook {@code Activity.setRequestedOrientation}，横屏页后续任何
 *       {@code 0}/{@code 8}/{@code 11} 请求一律改写回 {@code 6}，
 *       防止播放器 SDK 把方向钉死在某一侧；</li>
 *   <li>非横屏页的固定横屏请求 {@code 0}/{@code 8} 改写为 {@code 6}，
 *       避免其它页面被锁死在单一方向。</li>
 * </ol>
 *
 * <p>零副作用：不注册传感器、不修改任何系统设置、不影响其他 App。
 *
 * <p>诊断：{@code adb logcat -s HongguoFlip}
 */
public class ModuleMain extends XposedModule {
    static final String TAG = "HongguoFlip";

    private static final String TARGET = "com.phoenix.read";
    private static final String LAND_ACTIVITY =
            "com.dragon.read.component.shortvideo.impl.fullscreen.ShortSeriesLandActivity";

    /**
     * 诊断开关：开启后日志附带调用栈。正式版保持 {@code false}——
     * 每次方向请求都打栈，日志噪音很大。
     */
    private static final boolean DEBUG = false;

    private volatile boolean frameworkHooked = false;
    private volatile boolean landHooked = false;

    // ------------------------------------------------------------------
    // 生命周期
    // ------------------------------------------------------------------

    @Override
    public void onModuleLoaded(ModuleLoadedParam param) {
        String fw;
        try {
            fw = "framework=" + getFrameworkName() + "/" + getFrameworkVersion()
                    + " api=" + getApiVersion();
        } catch (Throwable t) {
            fw = "framework-info-err=" + t;
        }
        say("onModuleLoaded process=" + param.getProcessName()
                + " sys=" + param.isSystemServer() + " " + fw);
        if (param.isSystemServer()) {
            return;
        }
        // 框架类 hook 不依赖 App ClassLoader，模块载入即安装
        installFrameworkHook();
    }

    @Override
    public void onPackageLoaded(PackageLoadedParam param) {
        if (!param.isFirstPackage() || !TARGET.equals(param.getPackageName())) {
            return;
        }
        say("onPackageLoaded pkg=" + param.getPackageName());
        installFrameworkHook();
        installLandHooks(param.getDefaultClassLoader());
    }

    @Override
    public void onPackageReady(PackageReadyParam param) {
        // 兜底：个别实现/系统版本只保证 onPackageReady，或上述安装失败时重试
        if (!param.isFirstPackage() || !TARGET.equals(param.getPackageName())) {
            return;
        }
        installFrameworkHook();
        installLandHooks(param.getClassLoader());
    }

    // ------------------------------------------------------------------
    // Hook 安装
    // ------------------------------------------------------------------

    /**
     * 拦截 {@code Activity.setRequestedOrientation}，把方向归一到
     * {@code SENSOR_LANDSCAPE(6)}：
     *
     * <ul>
     *   <li>横屏页的 {@code 0}/{@code 8}/{@code 11} → {@code 6}：
     *       必须保持 sensor，否则被钉死在单一侧就翻不动了；</li>
     *   <li>非横屏页的固定横屏 {@code 0}/{@code 8} → {@code 6}：
     *       避免其它页面锁死在某个方向。</li>
     * </ul>
     *
     * <p>{@code 6} 本身在锁定态下可正常旋转（见类注释的三组实测），
     * 所以归一之后旋转完全由系统接管。
     */
    private synchronized void installFrameworkHook() {
        if (frameworkHooked) {
            return;
        }
        try {
            Method target = Activity.class.getDeclaredMethod("setRequestedOrientation", int.class);
            try {
                deoptimize(target);
            } catch (Throwable ignored) {
            }
            hook(target).intercept(chain -> {
                Object raw = chain.getArg(0);
                int v = (raw instanceof Integer) ? (Integer) raw : -999;
                String who = name(chain.getThisObject());
                boolean isLand = who.endsWith(".fullscreen.ShortSeriesLandActivity");

                boolean rewrite;
                if (isLand) {
                    // 横屏页：任何非 sensor 的横屏请求都拉回 6
                    rewrite = v == ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
                            || v == ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE
                            || v == ActivityInfo.SCREEN_ORIENTATION_USER_LANDSCAPE;
                } else {
                    // 其它页面：固定横屏改 sensor，避免锁死单一侧
                    rewrite = v == ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
                            || v == ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE;
                }

                if (rewrite) {
                    say("setRequestedOrientation(" + v + ") @" + who
                            + (isLand ? " [land]" : "")
                            + " -> SENSOR_LANDSCAPE(6)" + withStack());
                    return chain.proceed(new Object[]{
                            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE});
                }
                say("setRequestedOrientation(" + v + ") @" + who
                        + (isLand ? " [land passthrough]" : "") + withStack());
                return chain.proceed();
            });
            frameworkHooked = true;
            say("framework hook OK: Activity.setRequestedOrientation");
        } catch (Throwable t) {
            say("framework hook FAIL: " + t);
        }
    }

    /**
     * 横屏页 onCreate：主动下发一次 {@code 6}。
     *
     * <p>manifest 的 {@code userLandscape(11)} 是系统在创建 Activity 时直接
     * 套用的，<b>不经过</b> {@code setRequestedOrientation}，所以上面的 hook
     * 拦不到它——必须在 onCreate 里显式覆盖一次，否则方向停在 11、锁定态下不转。
     */
    private synchronized void installLandHooks(ClassLoader appLoader) {
        if (landHooked || appLoader == null) {
            return;
        }
        try {
            Class<?> land = Class.forName(LAND_ACTIVITY, false, appLoader);

            Method onCreate = land.getDeclaredMethod("onCreate", android.os.Bundle.class);
            hook(onCreate).intercept(chain -> {
                Object r = chain.proceed();
                Object a = chain.getThisObject();
                if (a instanceof Activity) {
                    Activity act = (Activity) a;
                    try {
                        int before = act.getRequestedOrientation();
                        act.setRequestedOrientation(
                                ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
                        say("land onCreate: " + before
                                + " -> SENSOR_LANDSCAPE(6) @ "
                                + act.getClass().getSimpleName());
                    } catch (Throwable t) {
                        say("land onCreate set(6) FAIL: " + t);
                    }
                }
                return r;
            });
            say("land hook OK: onCreate");

            landHooked = true;
        } catch (Throwable t) {
            say("land hook FAIL: " + t);
        }
    }

    // ------------------------------------------------------------------
    // 工具
    // ------------------------------------------------------------------

    private static String name(Object o) {
        return o == null ? "null" : o.getClass().getName();
    }

    /** {@code DEBUG} 关闭时返回空串，日志保持单行干净；开启时返回 {@code " | <栈>"}。 */
    private static String withStack() {
        if (!DEBUG) {
            return "";
        }
        String s = stack();
        return s.isEmpty() ? "" : " | " + s;
    }

    /**
     * 取调用栈（跳过本模块与 libxposed 框架帧）。
     *
     * <p>两处坑：
     * <ul>
     *   <li>深度只给 5 帧会正好停在 {@code AbsActivity.finish}，抓不到真正的调用者；</li>
     *   <li>本模块经 R8 混淆后包名被剥掉（类变成 {@code a}/{@code l2}/{@code n}），
     *       按包名前缀跳过失效，hook 框架帧 {@code intercept}/{@code proceed}
     *       会白白吃掉预算 —— 所以按方法名跳过。</li>
     * </ul>
     */
    private static String stack() {
        try {
            StackTraceElement[] st = new Throwable().getStackTrace();
            StringBuilder sb = new StringBuilder();
            int n = 0;
            for (int i = 1; i < st.length && n < 25; i++) {
                String cn = st[i].getClassName();
                String mn = st[i].getMethodName();
                if (cn.startsWith("io.github.libxposed")
                        || cn.startsWith("io.github.dunxuan.hongguoorientationfix")
                        || "intercept".equals(mn)
                        || "proceed".equals(mn)) {
                    continue;
                }
                int dot = cn.lastIndexOf('.');
                String shortn = dot >= 0 ? cn.substring(dot + 1) : cn;
                sb.append(shortn).append('.').append(mn)
                        .append(':').append(st[i].getLineNumber()).append(" <- ");
                n++;
            }
            return sb.length() == 0 ? "" : sb.toString();
        } catch (Throwable t) {
            return "(stack err " + t + ")";
        }
    }

    /** 同时输出到 logcat 与 LSPosed 框架日志，便于诊断。 */
    private void say(String msg) {
        Log.i(TAG, msg);
        try {
            log(Log.INFO, TAG, msg);
        } catch (Throwable ignored) {
        }
    }
}
