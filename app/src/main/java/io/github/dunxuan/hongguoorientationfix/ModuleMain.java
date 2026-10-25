package io.github.dunxuan.hongguoorientationfix;

import android.app.Activity;
import android.content.pm.ActivityInfo;
import android.util.Log;
import android.view.OrientationEventListener;

import androidx.annotation.NonNull;
import androidx.annotation.RequiresApi;

import java.lang.ref.WeakReference;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;

import io.github.libxposed.api.XposedModule;

/**
 * 红果要翻转（HONGGUO Flip）—— 修复红果免费短剧（com.phoenix.read）横屏播放
 * 锁定单一横屏方向、无法随设备自动左右翻转的问题。
 *
 * <p>根因（真机 LSPosed + 系统日志实锤）：系统"自动旋转"锁定（USER_ROTATION_LOCKED）时，
 * Android 对 SENSOR_LANDSCAPE / USER_* 等"传感器类"方向模式一律不启用旋转传感器监听，
 * 屏幕方向永远保持进入时的方向 —— 因此原版 App 的 userLandscape 声明与任何改写为
 * SENSOR_LANDSCAPE 的尝试都无法左右翻转。
 *
 * <p>修复（零副作用，不修改任何系统设置）：
 * <ol>
 *   <li>ShortSeriesLandActivity 生命周期内注册 {@link OrientationEventListener}，
 *       传感器检测到设备顶部朝左/朝右时，直接下发固定方向请求
 *       LANDSCAPE(0) / REVERSE_LANDSCAPE(8) —— 固定方向请求不受旋转锁限制；</li>
 *   <li>横屏页内放行固定横屏请求（由监听器管理），其余位置的 0/8
 *       改写为 SENSOR_LANDSCAPE(6)；</li>
 *   <li>全量调用追踪日志（tag: HongguoFlip），便于诊断。</li>
 * </ol>
 *
 * <p>诊断：{@code adb logcat -s HongguoFlip}
 */
public class ModuleMain extends XposedModule {
    static final String TAG = "HongguoFlip";

    private static final String TARGET = "com.phoenix.read";
    private static final String SDK_OPERATOR =
            "com.ss.android.videoshop.fullscreen.FullScreenOperator";
    private static final String LAND_ACTIVITY =
            "com.dragon.read.component.shortvideo.impl.fullscreen.ShortSeriesLandActivity";

    /** 横屏页方向监听器（弱持有，onDestroy 时注销）。 */
    private static final Map<Activity, OrientationEventListener> LISTENERS =
            Collections.synchronizedMap(new WeakHashMap<Activity, OrientationEventListener>());

    private volatile boolean frameworkHooked = false;
    private volatile boolean sdkHooked = false;
    private volatile boolean landHooked = false;

    // ------------------------------------------------------------------
    // 生命周期
    // ------------------------------------------------------------------

    @Override
    public void onModuleLoaded(@NonNull ModuleLoadedParam param) {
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
    @RequiresApi(29)
    public void onPackageLoaded(@NonNull PackageLoadedParam param) {
        if (!param.isFirstPackage() || !TARGET.equals(param.getPackageName())) {
            return;
        }
        say("onPackageLoaded pkg=" + param.getPackageName());
        installFrameworkHook();
        installSdkHooks(param.getDefaultClassLoader());
        installLandHooks(param.getDefaultClassLoader());
    }

    @Override
    public void onPackageReady(@NonNull PackageReadyParam param) {
        // 兜底：个别实现/系统版本只保证 onPackageReady，或上述安装失败时重试
        if (!param.isFirstPackage() || !TARGET.equals(param.getPackageName())) {
            return;
        }
        ClassLoader cl = param.getClassLoader();
        installFrameworkHook();
        installSdkHooks(cl);
        installLandHooks(cl);
    }

    // ------------------------------------------------------------------
    // Hook 安装
    // ------------------------------------------------------------------

    /**
     * 拦截所有 Activity.setRequestedOrientation：横屏页放行（由监听器管理），
     * 其余固定横屏（0/8）改写为 SENSOR_LANDSCAPE(6)。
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
                Object thiz = chain.getThisObject();
                String who = name(thiz);
                boolean isLand = who.endsWith(".fullscreen.ShortSeriesLandActivity");
                say("setRequestedOrientation(" + v + ") @" + who
                        + (isLand ? " [pass-through]" : "") + " | " + stack());
                if (!isLand
                        && (v == ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
                                || v == ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE)) {
                    say("  >> rewrite -> SENSOR_LANDSCAPE(6)");
                    return chain.proceed(new Object[]{
                            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE});
                }
                return chain.proceed();
            });
            frameworkHooked = true;
            say("framework hook OK: Activity.setRequestedOrientation");
        } catch (Throwable t) {
            say("framework hook FAIL: " + t);
        }
    }

    /** SDK 漏斗 requestOrientation：记录 + 改写；getTargetOrientation：记录决策值。 */
    private synchronized void installSdkHooks(ClassLoader appLoader) {
        if (sdkHooked || appLoader == null) {
            return;
        }
        try {
            Class<?> cls = Class.forName(SDK_OPERATOR, false, appLoader);

            Method funnel = cls.getDeclaredMethod("requestOrientation", int.class);
            try {
                deoptimize(funnel);
            } catch (Throwable ignored) {
            }
            hook(funnel).intercept(chain -> {
                Object raw = chain.getArg(0);
                int v = (raw instanceof Integer) ? (Integer) raw : -999;
                say("SDK requestOrientation(" + v + ") @" + name(chain.getThisObject()));
                if (v == ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
                        || v == ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE) {
                    say("  >> rewrite -> SENSOR_LANDSCAPE(6)");
                    return chain.proceed(new Object[]{
                            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE});
                }
                return chain.proceed();
            });
            say("sdk hook OK: requestOrientation");

            Method decide = cls.getDeclaredMethod("getTargetOrientation", boolean.class);
            try {
                deoptimize(decide);
            } catch (Throwable ignored) {
            }
            hook(decide).intercept(chain -> {
                Object r = chain.proceed();
                say("SDK getTargetOrientation(enter=" + chain.getArg(0) + ") => " + r);
                return r;
            });
            say("sdk hook OK: getTargetOrientation");
            sdkHooked = true;
        } catch (Throwable t) {
            say("sdk hook FAIL: " + t);
        }
    }

    /**
     * 横屏页核心修复：生命周期挂钩。
     * <ul>
     *   <li>onCreate：强制初始 SENSOR_LANDSCAPE + 注册方向监听器；</li>
     *   <li>onStart：确保监听器在位；</li>
     *   <li>onDestroy：注销监听器。</li>
     * </ul>
     * 监听器在传感器报告"顶部朝左/朝右"时下发固定方向请求（不受旋转锁限制），
     * 从而在系统自动旋转关闭的情况下也能左右翻转。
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
                    say("land onCreate -> SENSOR_LANDSCAPE(6) + attach listener @ "
                            + act.getClass().getSimpleName());
                    try {
                        act.setRequestedOrientation(
                                ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
                    } catch (Throwable t) {
                        say("land set(6) FAIL: " + t);
                    }
                    attachListener(act);
                }
                return r;
            });
            say("land hook OK: onCreate");

            Method onStart = land.getDeclaredMethod("onStart");
            hook(onStart).intercept(chain -> {
                Object r = chain.proceed();
                Object a = chain.getThisObject();
                if (a instanceof Activity) {
                    attachListener((Activity) a);
                }
                return r;
            });
            say("land hook OK: onStart");

            Method onDestroy = land.getDeclaredMethod("onDestroy");
            hook(onDestroy).intercept(chain -> {
                Object a = chain.getThisObject();
                if (a instanceof Activity) {
                    detachListener((Activity) a);
                }
                return chain.proceed();
            });
            say("land hook OK: onDestroy");

            landHooked = true;
        } catch (Throwable t) {
            say("land hook FAIL: " + t);
        }
    }

    // ------------------------------------------------------------------
    // 方向监听器（与系统旋转锁无关的自持传感器监听）
    // ------------------------------------------------------------------

    /**
     * 为横屏页注册方向监听：顶部朝左（270±45）→ LANDSCAPE(0)，
     * 顶部朝右（90±45）→ REVERSE_LANDSCAPE(8)；竖屏区间不动作。
     */
    private void attachListener(final Activity act) {
        if (LISTENERS.containsKey(act)) {
            return;
        }
        try {
            final WeakReference<Activity> ref = new WeakReference<>(act);
            OrientationEventListener listener = new OrientationEventListener(act) {
                @Override
                public void onOrientationChanged(int angle) {
                    if (angle == ORIENTATION_UNKNOWN) {
                        return;
                    }
                    Activity a = ref.get();
                    if (a == null) {
                        return;
                    }
                    try {
                        // 角度 = 设备顶部相对自然方向的顺时针角度：
                        //   90±45：顶部朝右 = 向右横屏 = ROTATION_270 = REVERSE_LANDSCAPE(8)
                        //  270±45：顶部朝左 = 向左横屏 = ROTATION_90  = LANDSCAPE(0)
                        int cur = a.getRequestedOrientation();
                        if (angle >= 45 && angle <= 135) {
                            if (cur != ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE) {
                                say("listener: device top-right -> REVERSE_LANDSCAPE(8) cur=" + cur);
                                a.setRequestedOrientation(
                                        ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE);
                            }
                        } else if (angle >= 225 && angle <= 315) {
                            if (cur != ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE) {
                                say("listener: device top-left -> LANDSCAPE(0) cur=" + cur);
                                a.setRequestedOrientation(
                                        ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE);
                            }
                        }
                    } catch (Throwable t) {
                        say("listener err: " + t);
                    }
                }
            };
            if (listener.canDetectOrientation()) {
                listener.enable();
                LISTENERS.put(act, listener);
                say("listener attached @" + act.getClass().getSimpleName());
            } else {
                say("listener FAIL: no orientation sensor");
            }
        } catch (Throwable t) {
            say("listener attach FAIL: " + t);
        }
    }

    private void detachListener(Activity act) {
        OrientationEventListener l = LISTENERS.remove(act);
        if (l != null) {
            try {
                l.disable();
            } catch (Throwable ignored) {
            }
            say("listener detached @" + act.getClass().getSimpleName());
        }
    }

    // ------------------------------------------------------------------
    // 工具
    // ------------------------------------------------------------------

    private static String name(Object o) {
        return o == null ? "null" : o.getClass().getName();
    }

    /** 取调用栈前5帧（跳过本模块与 libxposed 框架帧）。 */
    private static String stack() {
        try {
            StackTraceElement[] st = new Throwable().getStackTrace();
            StringBuilder sb = new StringBuilder();
            int n = 0;
            for (int i = 1; i < st.length && n < 5; i++) {
                String cn = st[i].getClassName();
                if (cn.startsWith("io.github.libxposed")
                        || cn.startsWith("io.github.dunxuan.hongguoorientationfix")) {
                    continue;
                }
                int dot = cn.lastIndexOf('.');
                String shortn = dot >= 0 ? cn.substring(dot + 1) : cn;
                sb.append(shortn).append('.').append(st[i].getMethodName())
                        .append(':').append(st[i].getLineNumber()).append(" <- ");
                n++;
            }
            return sb.length() == 0 ? "(no frames)" : sb.toString();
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
