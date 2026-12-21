package com.chuansuo.root.hook;

import android.content.Context;
import android.location.Location;
import android.location.LocationManager;
import android.os.Binder;
import android.os.Build;
import android.os.Bundle;
import android.os.Parcel;

import androidx.annotation.RequiresApi;

import com.chuansuo.root.MockLocationProtocol;
import com.chuansuo.root.RootCompatibility;

import java.lang.reflect.InvocationTargetException;
import java.util.ArrayList;
import java.util.List;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/** 仅加载到已适配设备的 system_server，应用自身不需要加载 Xposed API。 */
public final class MockLocationModule implements IXposedHookLoadPackage {
    private static boolean installed;

    @Override public void handleLoadPackage(XC_LoadPackage.LoadPackageParam load) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S
                || !"android".equals(load.packageName)
                || !("android".equals(load.processName) || "system_server".equals(load.processName))
                || RootCompatibility.current() != RootCompatibility.SUPPORTED) return;
        synchronized (MockLocationModule.class) {
            if (installed) return;
            install(load.classLoader);
        }
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private static void install(ClassLoader loader) {
        List<XC_MethodHook.Unhook> hooks = new ArrayList<>();
        MockLocationSessions sessions = new MockLocationSessions();
        try {
            Class<?> service = XposedHelpers.findClass(
                    "com.android.server.location.LocationManagerService", loader);
            hooks.add(XposedHelpers.findAndHookMethod(service, "setTestProviderLocation",
                    String.class, Location.class, String.class, String.class, new XC_MethodHook() {
                        @Override protected void beforeHookedMethod(MethodHookParam call) {
                            if (call.args[1] == null) return;
                            String provider = (String) call.args[0];
                            int uid = LocationManager.GPS_PROVIDER.equals(provider)
                                    || LocationManager.NETWORK_PROVIDER.equals(provider)
                                    ? Binder.getCallingUid() : -1;
                            call.args[1] = sessions.submitted(uid, (Location) call.args[1]);
                        }
                    }));
            hooks.add(XposedHelpers.findAndHookMethod(
                    "com.android.server.location.fudger.LocationFudger", loader,
                    "createCoarse", Location.class, new XC_MethodHook() {
                        @Override protected void afterHookedMethod(MethodHookParam call) {
                            if (call.hasThrowable() || call.getResult() == null || call.args[0] == null) return;
                            call.setResult(sessions.coarse((Location) call.args[0], (Location) call.getResult()));
                        }
                    }));
            hooks.add(XposedHelpers.findAndHookMethod(Location.class, "writeToParcel",
                    Parcel.class, int.class, new XC_MethodHook() {
                        @Override protected void beforeHookedMethod(MethodHookParam call) throws Throwable {
                            Location outgoing = sessions.outgoing((Location) call.thisObject);
                            if (outgoing == null) return;
                            try {
                                // 保留系统缓存实例；调用原方法避免复制副本再次进入本 Hook。
                                XposedBridge.invokeOriginalMethod(call.method, outgoing, call.args);
                                call.setResult(null);
                            } catch (InvocationTargetException failure) {
                                // Parcel 可能已写入部分数据，不能回退再次序列化原对象。
                                call.setThrowable(failure.getCause());
                            } catch (Throwable failure) {
                                call.setThrowable(failure);
                            }
                        }
                    }));
            // 最后注册控制入口：仅当全部路径可用时，才向应用回应已连接。
            hooks.add(XposedHelpers.findAndHookMethod(service, "sendExtraCommand",
                    String.class, String.class, Bundle.class, new XC_MethodHook() {
                        @Override protected void beforeHookedMethod(MethodHookParam call) {
                            if (!MockLocationProtocol.PROVIDER.equals(call.args[0])
                                    || !MockLocationProtocol.COMMAND.equals(call.args[1])) return;
                            Bundle extras = (Bundle) call.args[2];
                            if (extras == null) {
                                call.setResult(null);
                                return;
                            }
                            extras.remove(MockLocationProtocol.RESPONSE_VERSION);
                            int uid = Binder.getCallingUid();
                            Context context = (Context) XposedHelpers.getObjectField(call.thisObject, "mContext");
                            if (!ownsModule(context, uid)
                                    || extras.getInt(MockLocationProtocol.REQUEST_VERSION) != MockLocationProtocol.VERSION) {
                                extras.putBoolean(MockLocationProtocol.ENABLED, false);
                                call.setResult(null);
                                return;
                            }
                            boolean enabled = sessions.setEnabled(uid,
                                    extras.getBinder(MockLocationProtocol.TOKEN),
                                    extras.getBoolean(MockLocationProtocol.ENABLED));
                            extras.putInt(MockLocationProtocol.RESPONSE_VERSION, MockLocationProtocol.VERSION);
                            extras.putBoolean(MockLocationProtocol.ENABLED, enabled);
                            // 只通过响应 Parcel 验证去标记链路，不注册或更新任何系统定位源。
                            Location probe = sessions.submitted(uid,
                                    new Location(MockLocationProtocol.PROBE_PROVIDER));
                            probe.setMock(true);
                            extras.putParcelable(MockLocationProtocol.PROBE, probe);
                            call.setResult(null);
                        }
                    }));
            installed = true;
        } catch (Throwable unsupported) {
            for (int i = hooks.size() - 1; i >= 0; i--) {
                try {
                    hooks.get(i).unhook();
                } catch (Throwable ignored) {
                    // 控制入口最后安装，部分失败时不会声称功能已生效。
                }
            }
            XposedBridge.log("ChuanSuo mock marker module unavailable: " + unsupported.getClass().getSimpleName());
        }
    }

    private static boolean ownsModule(Context context, int uid) {
        String[] packages = context.getPackageManager().getPackagesForUid(uid);
        if (packages == null) return false;
        for (String name : packages) {
            if (MockLocationProtocol.PACKAGE_NAME.equals(name)) return true;
        }
        return false;
    }
}
