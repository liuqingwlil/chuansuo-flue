package com.chuansuo.root;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;

import androidx.annotation.MainThread;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import androidx.preference.PreferenceManager;

import java.util.function.Supplier;

/** 仅保存运行模式和本机功能偏好。每次启动后都需重新验证 Root 授权。 */
@MainThread
public final class RootModeManager {
    private static final String KEY = "setting_root_mode";
    private static final String CLOSE_DEVELOPER_OPTIONS = "setting_root_developer_options";
    private static RootModeManager instance;

    public static RootModeManager get(Context context) {
        if (instance == null) {
            instance = new RootModeManager(PreferenceManager.getDefaultSharedPreferences(
                    context.getApplicationContext()), RootCompatibility.current(), RootAccessProbe::check,
                    new RootMockLocationClient(context)::setEnabled);
        }
        return instance;
    }

    public static final class State {
        public final boolean rootSelected;
        public final boolean checking;
        public final RootAccessProbe.Result lastResult;
        public final boolean closeDeveloperOptions;
        public final RootMockLocationClient.Status mockStatus;

        private State(boolean rootSelected, boolean checking, RootAccessProbe.Result lastResult,
                      boolean closeDeveloperOptions, RootMockLocationClient.Status mockStatus) {
            this.rootSelected = rootSelected;
            this.checking = checking;
            this.lastResult = lastResult;
            this.closeDeveloperOptions = closeDeveloperOptions;
            this.mockStatus = mockStatus;
        }

        public boolean isVerified() {
            return rootSelected && !checking && lastResult == RootAccessProbe.Result.GRANTED;
        }

        public boolean isMockMarkerHidden() {
            return isVerified() && mockStatus == RootMockLocationClient.Status.ACTIVE;
        }

        public boolean needsMockCleanup() {
            return mockStatus == RootMockLocationClient.Status.DISABLE_FAILED;
        }
    }

    private final SharedPreferences preferences;
    private final Supplier<RootAccessProbe.Result> probe;
    private final RootMockLocationClient.Controller mockController;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final MutableLiveData<State> state;
    public final RootCompatibility compatibility;
    private Thread pending;

    RootModeManager(SharedPreferences preferences, RootCompatibility compatibility,
                    Supplier<RootAccessProbe.Result> probe) {
        this(preferences, compatibility, probe, enabled -> enabled
                ? RootMockLocationClient.Status.UNAVAILABLE : RootMockLocationClient.Status.INACTIVE);
    }

    RootModeManager(SharedPreferences preferences, RootCompatibility compatibility,
                    Supplier<RootAccessProbe.Result> probe, RootMockLocationClient.Controller mockController) {
        this.preferences = preferences;
        this.compatibility = compatibility;
        this.probe = probe;
        this.mockController = mockController;
        boolean selected = preferences.getBoolean(KEY, false);
        if (selected && compatibility != RootCompatibility.SUPPORTED) {
            preferences.edit().remove(KEY).apply();
            selected = false;
        }
        state = new MutableLiveData<>(new State(selected, false, null,
                preferences.getBoolean(CLOSE_DEVELOPER_OPTIONS, true), RootMockLocationClient.Status.INACTIVE));
    }

    public LiveData<State> state() {
        return state;
    }

    public void setCloseDeveloperOptions(boolean enabled) {
        State current = state.getValue();
        if (!current.isVerified() || enabled == current.closeDeveloperOptions) return;
        preferences.edit().putBoolean(CLOSE_DEVELOPER_OPTIONS, enabled).apply();
        state.setValue(new State(true, false, current.lastResult, enabled, current.mockStatus));
    }

    public void requestAccess() {
        if (pending != null || compatibility != RootCompatibility.SUPPORTED) return;
        if (state.getValue().needsMockCleanup()) {
            useNormalMode();
            return;
        }
        Thread worker = new Thread(() -> {
            Thread request = Thread.currentThread();
            try {
                RootAccessProbe.Result result = probe.get();
                main.post(() -> complete(request, result));
            } catch (RuntimeException error) {
                main.post(() -> complete(request, RootAccessProbe.Result.ERROR));
            }
        }, "RootAccessCheck");
        pending = worker;
        State current = state.getValue();
        state.setValue(new State(current.rootSelected, true, null, current.closeDeveloperOptions, current.mockStatus));
        worker.start();
    }

    private void complete(Thread request, RootAccessProbe.Result result) {
        // 已切回普通模式或发起了新请求时，旧结果不能重新打开 Root。
        if (pending != request) return;
        pending = null;
        boolean granted = result == RootAccessProbe.Result.GRANTED;
        RootMockLocationClient.Status mockStatus = mockController.setEnabled(granted);
        preferences.edit().putBoolean(KEY, granted).apply();
        state.setValue(new State(granted, false, result, state.getValue().closeDeveloperOptions, mockStatus));
    }

    public void useNormalMode() {
        if (pending != null) {
            pending.interrupt();
            pending = null;
        }
        preferences.edit().remove(KEY).apply();
        RootMockLocationClient.Status mockStatus = mockController.setEnabled(false);
        state.setValue(new State(false, false, null, state.getValue().closeDeveloperOptions, mockStatus));
    }
}
