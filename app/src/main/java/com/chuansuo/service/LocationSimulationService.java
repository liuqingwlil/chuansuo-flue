package com.chuansuo.service;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.location.Criteria;
import android.location.Location;
import android.location.LocationManager;
import android.location.provider.ProviderProperties;
import android.os.Binder;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Looper;
import android.os.Process;
import android.os.SystemClock;
import android.provider.Settings;
import android.widget.Toast;

import androidx.annotation.MainThread;
import androidx.core.app.NotificationCompat;
import androidx.lifecycle.Observer;

import com.chuansuo.app.LibraryActivity;
import com.chuansuo.app.MainActivity;
import com.chuansuo.app.R;
import com.chuansuo.database.LibraryRepository;
import com.chuansuo.joystick.JoyStick;
import com.chuansuo.model.Coordinate;
import com.chuansuo.model.LibraryItem;
import com.chuansuo.root.DeveloperOptionsSession;
import com.chuansuo.root.RootModeManager;
import com.chuansuo.simulation.RoutePlayer;
import com.chuansuo.simulation.SimulationEngine;
import com.chuansuo.utils.AppUtils;
import com.elvishew.xlog.XLog;

import java.io.IOException;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongConsumer;

/**
 * 管理模拟定位会话、位置发布和停止后的测试定位源清理。
 * 开发：YH（命名重构与注释整理）
 */
public class LocationSimulationService extends Service {
    public static final double DEFAULT_ALT = 55.0;

    public enum State {
        IDLE, STARTING, RUNNING, DEGRADED, STOPPING, CLEANUP_FAILED, FAILED;

        boolean isRunning() {
            return this == RUNNING || this == DEGRADED;
        }
    }

    private static final class Status {
        final long requestId;
        final State state;
        final Coordinate position;
        final String detail;
        final RoutePlayback route;

        Status(long requestId, State state, Coordinate position, String detail) {
            this(requestId, state, position, detail, null);
        }

        Status(long requestId, State state, Coordinate position, String detail, RoutePlayback route) {
            this.requestId = requestId;
            this.state = state;
            this.position = position;
            this.detail = detail;
            this.route = route;
        }
    }

    public static final class RoutePlayback {
        public final long requestId;
        public final Coordinate position;
        public final RoutePlayer.Playback playback;
        private final float speed;

        private RoutePlayback(long requestId, SimulationEngine.Sample sample) {
            this.requestId = requestId;
            position = sample.position;
            playback = sample.route;
            speed = sample.speed;
        }
    }

    private static final String EXTRA_REQUEST_ID = "request_id";
    private static final String EXTRA_ROUTE_ID = "route_id";
    private static final String EXTRA_SPEED = "speed";
    private static final String EXTRA_LONGITUDE = "LNG_VALUE";
    private static final String EXTRA_LATITUDE = "LAT_VALUE";
    private static final String EXTRA_ALTITUDE = "ALT_VALUE";
    public static final String ACTION_ROUTE = "com.chuansuo.START_ROUTE";
    public static final String ACTION_TOGGLE = "com.chuansuo.TOGGLE_ROUTE";
    public static final String ACTION_STOP = "com.chuansuo.STOP_SIMULATION";
    public static final String ACTION_SPEED = "com.chuansuo.ROUTE_SPEED";
    private static final String ACTION_SHOW_JOYSTICK = "com.chuansuo.SHOW_JOYSTICK";
    private static final String ACTION_HIDE_JOYSTICK = "com.chuansuo.HIDE_JOYSTICK";
    private static final int NOTIFICATION_ID = 1;
    private static final String NOTIFICATION_CHANNEL = "location_simulation";
    private static final long UPDATE_INTERVAL_MILLIS = 100;
    private static final String MOCK_PERMISSION_FAILURE =
            "模拟定位权限不可用，请在开发者选项中选择穿梭并检查定位权限";
    private static final String ROOT_RESTORE_FAILURE =
            "开发者选项原状态恢复失败，请检查 Root 授权后重试停止";
    private static final String ROOT_PREPARE_FAILURE =
            "无法切换开发者选项状态，请检查 Root 授权后重试";
    // 模拟位置使用固定的水平精度，单位为米。该值由服务生成。
    private static final float SIMULATED_HORIZONTAL_ACCURACY_METERS = 5f;

    private static final AtomicLong requestSequence = new AtomicLong();
    private static final Handler cleanupResultHandler = new Handler(Looper.getMainLooper());
    private static volatile Status published = new Status(0, State.IDLE, null, "");
    private static volatile LocationSimulationService active;
    // 服务在同一进程中重建时仍需记住上次未清理的定位源。
    private static LocationPublisher<Frame> publisher;
    private static DeveloperOptionsSession developerOptions;

    // 服务实例共用一个工作队列，确保上一次的清理先于下一次注册执行。
    private static final class LocationWorker {
        static final Handler handler = createHandler();

        private static Handler createHandler() {
            HandlerThread thread = new HandlerThread("LocationSimulationWorker", Process.THREAD_PRIORITY_FOREGROUND);
            thread.start();
            return new Handler(thread.getLooper());
        }
    }

    private final SimulationEngine engine = new SimulationEngine();
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final SimulationBinder binder = new SimulationBinder();
    private final Runnable nextFrame = () -> publishFrame(null);
    private NotificationManager notificationManager;
    private JoyStick joystick;
    private boolean foreground;
    private boolean firstOverlayShown;
    private long serviceRequestId;
    private long publishingRequestId;
    private long lastNotification;
    private volatile String routeName = "";
    private RootModeManager rootModes;
    private volatile boolean closeDeveloperOptions;
    private final Observer<RootModeManager.State> rootModeObserver = this::onRootModeChanged;

    /** 主界面或服务首次创建时，恢复上次进程中断前保存的状态。 */
    @MainThread
    public static void recoverDeveloperOptions(Context context) {
        if (developerOptions != null) return;
        developerOptions = new DeveloperOptionsSession(context.getApplicationContext());
        LocationWorker.handler.post(() -> {
            if (restoreDeveloperOptions()) return;
            cleanupResultHandler.post(() -> {
                // 若已有启动请求，由它在同一队列里重试恢复并报告结果。
                if (active == null && (state() == State.IDLE || state() == State.FAILED)) {
                    published = new Status(requestId(), State.CLEANUP_FAILED, null, ROOT_RESTORE_FAILURE);
                }
            });
        });
    }

    private static boolean restoreDeveloperOptions() {
        try {
            developerOptions.restore();
            return true;
        } catch (IOException | RuntimeException failure) {
            XLog.w("Developer options restore failed: " + failure.getClass().getSimpleName());
            return false;
        }
    }

    private void onRootModeChanged(RootModeManager.State state) {
        // 重新验证期间保持当前会话，等授权结果返回再应用变更。
        if (state.checking) return;
        if (state.needsMockCleanup() && isCurrent(serviceRequestId)) {
            endSession(serviceRequestId, State.FAILED, getString(R.string.root_marker_disable_failed));
        }
        if (state.isVerified() && !state.isMockMarkerHidden() && isCurrent(serviceRequestId)) {
            endSession(serviceRequestId, State.FAILED, getString(R.string.root_marker_required));
        }
        boolean close = state.isVerified() && state.closeDeveloperOptions;
        if (closeDeveloperOptions == close) return;
        closeDeveloperOptions = close;
        long request = serviceRequestId;
        if (!isCurrent(request)) return;
        // 与启动、停止共用队列。用户连续切换时，只应用当前会话最后的选择。
        LocationWorker.handler.post(() -> {
            if (!isCurrent(request) || close != closeDeveloperOptions) return;
            try {
                developerOptions.prepare(close);
            } catch (IOException | RuntimeException failure) {
                XLog.w("Developer options change failed: " + failure.getClass().getSimpleName());
                ui.post(() -> {
                    if (close == closeDeveloperOptions) {
                        endSession(request, State.FAILED, close ? ROOT_PREPARE_FAILURE : ROOT_RESTORE_FAILURE);
                    }
                });
            }
        });
    }

    private static final class Frame {
        final SimulationEngine.Sample sample;
        final long timeMillis;
        final long elapsedRealtimeNanos;

        Frame(SimulationEngine.Sample sample, long timeMillis, long elapsedRealtimeNanos) {
            this.sample = sample;
            this.timeMillis = timeMillis;
            this.elapsedRealtimeNanos = elapsedRealtimeNanos;
        }
    }

    public static State state() {
        return published.state;
    }

    public static long requestId() {
        return published.requestId;
    }

    public static String lastFailureReason() {
        return published.detail;
    }

    public static boolean isRunning() {
        return state().isRunning();
    }

    public static boolean hasActiveRoute() {
        return activeRoute() != null;
    }

    public static boolean isActiveRoutePaused() {
        RoutePlayer route = activeRoute();
        return route != null && route.state() == RoutePlayer.State.PAUSED;
    }

    public static boolean isActiveRouteFinished() {
        RoutePlayer route = activeRoute();
        return route != null && route.state() == RoutePlayer.State.FINISHED;
    }

    public static RoutePlayback routePlayback() {
        return published.route;
    }

    public static void seekRouteProgress(long request, double progress) {
        LocationSimulationService service = active;
        if (service != null && Double.isFinite(progress) && progress >= 0 && progress <= 1) {
            service.seekRoute(request, now -> service.engine.seekRouteProgress(progress, now));
        }
    }

    public static void seekRouteNode(long request, int index) {
        LocationSimulationService service = active;
        if (service != null) service.seekRoute(request, now -> service.engine.seekRouteNode(index, now));
    }

    public static Coordinate currentPosition() {
        return published.position;
    }

    private static RoutePlayer activeRoute() {
        LocationSimulationService service = active;
        return service == null || !isRunning() ? null : service.engine.route();
    }

    public static String status() {
        Status current = published;
        switch (current.state) {
            case STARTING: return "模拟定位正在启动";
            case STOPPING: return "正在停止模拟定位并恢复会话状态";
            case CLEANUP_FAILED:
            case FAILED: return current.detail;
            case IDLE: return "模拟服务未启动";
            default: break;
        }
        LocationSimulationService service = active;
        if (service == null) return "模拟服务未启动";
        RoutePlayback route = current.route;
        String message;
        if (route == null) {
            message = service.engine.mode() == SimulationEngine.Mode.JOYSTICK
                    ? "摇杆移动运行中" : "固定位置模拟运行中";
        } else {
            RoutePlayer.State state = route.playback.state;
            String phase = state == RoutePlayer.State.RUNNING ? "移动中"
                    : state == RoutePlayer.State.PAUSED ? "已暂停" : "已到达终点";
            message = String.format(Locale.CHINA, "%s · %s · %.1f%% · %.1f 米/秒",
                    service.routeName, phase, route.playback.progress * 100, route.speed);
        }
        return current.state == State.DEGRADED ? message + " · " + current.detail : message;
    }

    private static boolean checkPermissions(Context context) {
        State state = state();
        if (state == State.STOPPING || state == State.CLEANUP_FAILED) {
            Toast.makeText(context, status(), Toast.LENGTH_LONG).show();
            return false;
        }
        if (context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            Toast.makeText(context, "请先授予精确定位权限", Toast.LENGTH_LONG).show();
            return false;
        }
        if (!isRunning() && !AppUtils.isLocationEnabled(context)) {
            AppUtils.showEnableGpsDialog(context);
            return false;
        }
        if (!AppUtils.isAllowMockLocation(context)) {
            AppUtils.showEnableMockLocationDialog(context);
            return false;
        }
        return true;
    }

    public static void startRoute(Context context, long id) {
        if (checkPermissions(context)) {
            start(context, new Intent(context, LocationSimulationService.class)
                    .setAction(ACTION_ROUTE).putExtra(EXTRA_ROUTE_ID, id));
        }
    }

    public static boolean startPlace(Context context, Coordinate point) {
        return checkPermissions(context) && start(context, placeIntent(context, point));
    }

    private static Intent placeIntent(Context context, Coordinate point) {
        return new Intent(context, LocationSimulationService.class)
                .putExtra(EXTRA_LONGITUDE, point.longitude)
                .putExtra(EXTRA_LATITUDE, point.latitude)
                .putExtra(EXTRA_ALTITUDE, point.altitude);
    }

    private static boolean start(Context context, Intent intent) {
        long request = requestSequence.incrementAndGet();
        try {
            context.startForegroundService(intent.putExtra(EXTRA_REQUEST_ID, request));
            published = new Status(request, State.STARTING, null, "");
            return true;
        } catch (RuntimeException e) {
            String message = "无法启动模拟定位，请从穿梭界面重试";
            if (!isRunning() && state() != State.STARTING) {
                published = new Status(request, State.FAILED, null, message);
            }
            Toast.makeText(context, message, Toast.LENGTH_LONG).show();
            XLog.w("Simulation service start failed: " + e.getClass().getSimpleName());
            return false;
        }
    }

    public static void control(Context context, String action, double speed) {
        Status status = published;
        boolean stop = ACTION_STOP.equals(action);
        if (stop && status.state == State.STOPPING) return;
        boolean canStop = status.state == State.STARTING || status.state == State.CLEANUP_FAILED;
        if (!status.state.isRunning() && !(stop && canStop)) {
            Toast.makeText(context, "模拟服务尚未启动", Toast.LENGTH_SHORT).show();
            return;
        }
        if (!stop && !hasActiveRoute()) {
            Toast.makeText(context, "当前没有运行中的线路", Toast.LENGTH_SHORT).show();
            return;
        }
        context.startService(new Intent(context, LocationSimulationService.class).setAction(action)
                .putExtra(EXTRA_REQUEST_ID, status.requestId).putExtra(EXTRA_SPEED, speed));
    }

    @Override
    public IBinder onBind(Intent intent) {
        return binder;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        notificationManager = getSystemService(NotificationManager.class);
        notificationManager.createNotificationChannel(new NotificationChannel(NOTIFICATION_CHANNEL,
                "模拟定位", NotificationManager.IMPORTANCE_DEFAULT));
        if (publisher == null) {
            publisher = new LocationPublisher<>(new AndroidLocationBackend(getApplicationContext()));
        }
        active = this;
        recoverDeveloperOptions(this);
        rootModes = RootModeManager.get(this);
        rootModes.state().observeForever(rootModeObserver);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null) {
            endSession(serviceRequestId, State.IDLE, "");
            return START_NOT_STICKY;
        }
        String action = intent.getAction();
        long request = intent.getLongExtra(EXTRA_REQUEST_ID, 0);
        if (request != 0 && request != requestId()) return START_NOT_STICKY;

        if (ACTION_STOP.equals(action)) {
            endSession(requestId(), State.IDLE, "");
        } else if (ACTION_TOGGLE.equals(action) || ACTION_SPEED.equals(action)) {
            changeRoute(action, intent.getDoubleExtra(EXTRA_SPEED, 1.2), requestId());
        } else if (ACTION_SHOW_JOYSTICK.equals(action) || ACTION_HIDE_JOYSTICK.equals(action)) {
            binder.setJoystickVisible(ACTION_SHOW_JOYSTICK.equals(action));
        } else if (state() != State.STOPPING && state() != State.CLEANUP_FAILED) {
            if (request == 0) {
                request = requestSequence.incrementAndGet();
                published = new Status(request, State.STARTING, null, "");
            }
            beginSession(intent, request);
        }
        return START_NOT_STICKY;
    }

    private void beginSession(Intent intent, long request) {
        serviceRequestId = request;
        try {
            updateNotification();
        } catch (RuntimeException e) {
            XLog.w("Simulation foreground notification failed: " + e.getClass().getSimpleName());
            endSession(request, State.FAILED, "无法启动模拟定位通知，请检查系统限制后重试");
            return;
        }
        if (joystick != null) joystick.stopMovement();
        RootModeManager.State mode = rootModes.state().getValue();
        if (mode.needsMockCleanup()) {
            endSession(request, State.FAILED, getString(R.string.root_marker_disable_failed));
            return;
        }
        if (mode.rootSelected && !mode.isVerified()) {
            endSession(request, State.FAILED, "请先在设置中验证 Root 授权，再开始模拟定位");
            return;
        }
        if (mode.rootSelected && !mode.isMockMarkerHidden()) {
            endSession(request, State.FAILED, getString(R.string.root_marker_required));
            return;
        }
        LocationWorker.handler.post(() -> applyStart(intent, request));
    }

    private void applyStart(Intent intent, long request) {
        if (!isCurrent(request)) return;
        LocationWorker.handler.removeCallbacks(nextFrame);
        try {
            if (ACTION_ROUTE.equals(intent.getAction())) {
                try (LibraryRepository db = new LibraryRepository(this)) {
                    LibraryItem route = db.get(intent.getLongExtra(EXTRA_ROUTE_ID, 0));
                    if (route == null || !route.route) throw new IllegalArgumentException("线路不存在");
                    route.validate();
                    routeName = route.name;
                    engine.startRoute(new RoutePlayer(route.points, route.speed, route.loop, SystemClock.elapsedRealtime()));
                }
            } else {
                engine.setPosition(new Coordinate(intent.getDoubleExtra(EXTRA_LONGITUDE, Double.NaN),
                        intent.getDoubleExtra(EXTRA_LATITUDE, Double.NaN), intent.getDoubleExtra(EXTRA_ALTITUDE, Double.NaN)));
            }
            developerOptions.prepare(closeDeveloperOptions);
            if (!isCurrent(request)) return;
            publisher.prepare(() -> isCurrent(request));
            publishingRequestId = request;
            publishFrame(null);
        } catch (IOException e) {
            XLog.w("Developer options preparation failed: " + e.getClass().getSimpleName());
            failSession(request, ROOT_PREPARE_FAILURE);
        } catch (IllegalArgumentException e) {
            ui.post(() -> endSession(request, State.FAILED, e.getMessage()));
        } catch (RuntimeException e) {
            XLog.w("Simulation initialization failed: " + e.getClass().getSimpleName());
            ui.post(() -> endSession(request, State.FAILED, "初始化模拟定位失败，请重试"));
        }
    }

    private void changeRoute(String action, double speed, long request) {
        if (!isRunning()) return;
        long now = SystemClock.elapsedRealtime();
        LocationWorker.handler.post(() -> {
            if (!isCurrent(request)) return;
            RoutePlayer route = engine.route();
            if (route == null) return;
            if (ACTION_TOGGLE.equals(action)) {
                if (route.state() == RoutePlayer.State.PAUSED) engine.resume(now);
                else engine.pause(now);
            } else {
                try {
                    engine.setRouteSpeed(speed, now);
                } catch (IllegalArgumentException e) {
                    ui.post(() -> Toast.makeText(this, e.getMessage(), Toast.LENGTH_LONG).show());
                }
            }
        });
    }

    private boolean isCurrent(long request) {
        Status status = published;
        return active == this && request == status.requestId
                && (status.state == State.STARTING || status.state.isRunning());
    }

    private void seekRoute(long request, LongConsumer seek) {
        LocationWorker.handler.post(() -> {
            if (!isCurrent(request) || publishingRequestId != request || engine.route() == null) return;
            LocationWorker.handler.removeCallbacks(nextFrame);
            publishFrame(seek);
        });
    }

    private void publishFrame(LongConsumer seek) {
        long request = publishingRequestId;
        if (!isCurrent(request)) return;
        Frame frame;
        LocationPublisher.Result result;
        try {
            if (!hasPublicationPermissions()) {
                failSession(request, MOCK_PERMISSION_FAILURE);
                return;
            }
            if (!AppUtils.isLocationEnabled(this)) {
                failSession(request, "系统定位服务已关闭，请重新开启后再试");
                return;
            }
            long elapsedNanos = SystemClock.elapsedRealtimeNanos();
            long elapsedMillis = elapsedNanos / 1_000_000L;
            if (seek != null) seek.accept(elapsedMillis);
            frame = new Frame(engine.sample(elapsedMillis), System.currentTimeMillis(), elapsedNanos);
            result = publisher.send(frame, () -> isCurrent(request));
            if (!isCurrent(request)) return;
            // 发布期间模拟定位授权若被撤销，Android 可能丢弃该次更新。
            if (!AppUtils.isAllowMockLocation(this) || (!result.sent() && result.permissionDenied)) {
                failSession(request, MOCK_PERMISSION_FAILURE);
                return;
            }
            if (!result.sent()) {
                failSession(request, "GPS 和网络定位均无法发送模拟位置，请检查系统定位服务后重试");
                return;
            }
        } catch (RuntimeException e) {
            XLog.w("Simulation frame rejected: " + e.getClass().getSimpleName());
            failSession(request, "发送模拟位置失败，请重试");
            return;
        }
        ui.post(() -> acceptFrame(request, frame.sample, result));
        LocationWorker.handler.postDelayed(nextFrame, UPDATE_INTERVAL_MILLIS);
    }

    private boolean hasPublicationPermissions() {
        return checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
                && AppUtils.isAllowMockLocation(this);
    }

    private void failSession(long request, String reason) {
        ui.post(() -> endSession(request, State.FAILED, reason));
    }

    private void acceptFrame(long request, SimulationEngine.Sample sample, LocationPublisher.Result result) {
        if (!isCurrent(request)) return;
        Status previous = published;
        State state = result.gps && result.network ? State.RUNNING : State.DEGRADED;
        String detail = state == State.RUNNING ? ""
                : result.gps ? "仅 GPS 模拟可用" : "仅网络定位模拟可用";
        Coordinate position = sample.position;
        RoutePlayback route = sample.route == null ? null : new RoutePlayback(request, sample);
        published = new Status(request, state, position, detail, route);
        if (previous.state == State.STARTING) {
            if (!firstOverlayShown && Settings.canDrawOverlays(this)) {
                firstOverlayShown = true;
                showJoystick(position);
            } else if (joystick != null) {
                updateJoystickPosition(position);
            }
        }
        long now = SystemClock.elapsedRealtime();
        if (previous.state != state || !previous.detail.equals(detail) || now - lastNotification >= 1000) {
            lastNotification = now;
            updateNotification();
        }
    }

    private void endSession(long request, State state, String detail) {
        boolean retry = active == this && request == requestId() && state() == State.CLEANUP_FAILED;
        if (!isCurrent(request) && !retry) return;
        beginCleanup(request, state, detail == null ? "无法启动模拟定位" : detail);
        if (joystick != null) {
            joystick.stopMovement();
            joystick.hide();
        }
        firstOverlayShown = false;
        if (foreground) updateNotification();
    }

    private void beginCleanup(long request, State finalState, String detail) {
        published = new Status(request, State.STOPPING, null, "");
        LocationWorker.handler.removeCallbacks(nextFrame);
        LocationWorker.handler.post(() -> {
            boolean removed = publisher.close();
            boolean restored = restoreDeveloperOptions();
            cleanupResultHandler.post(() -> finishCleanup(request, finalState, detail, removed, restored));
        });
    }

    private void finishCleanup(long request, State finalState, String detail, boolean removed, boolean restored) {
        if (request != requestId() || state() != State.STOPPING) return;
        if (!removed || !restored) {
            String message = restored ? "" : ROOT_RESTORE_FAILURE;
            if (!removed) {
                String providerFailure = AppUtils.isAllowMockLocation(this)
                        ? "测试定位源清理未完成，请重试停止"
                        : "请恢复穿梭的模拟定位授权后重试停止";
                message = message.isEmpty() ? "停止失败，" + providerFailure : message + "；" + providerFailure;
            }
            published = new Status(request, State.CLEANUP_FAILED, null, message);
            if (active == this && foreground) updateNotification();
            Toast.makeText(this, message, Toast.LENGTH_LONG).show();
            return;
        }
        published = new Status(request, finalState, null, detail);
        if (active == this) {
            if (foreground) {
                stopForeground(STOP_FOREGROUND_REMOVE);
                foreground = false;
            }
            stopSelf();
        }
        Toast.makeText(this, finalState == State.IDLE ? "已停止模拟定位" : detail, Toast.LENGTH_LONG).show();
    }

    @Override
    public void onDestroy() {
        if (rootModes != null) rootModes.state().removeObserver(rootModeObserver);
        if (active == this) {
            if (serviceRequestId == requestId() && (state() == State.STARTING || isRunning())) {
                beginCleanup(requestId(), State.FAILED, "模拟定位服务已中断，请重新启动");
            }
            active = null;
        }
        ui.removeCallbacksAndMessages(null);
        LocationWorker.handler.removeCallbacks(nextFrame);
        if (joystick != null) joystick.destroy();
        if (foreground) stopForeground(STOP_FOREGROUND_REMOVE);
        super.onDestroy();
    }

    private void updateNotification() {
        boolean routeActive = hasActiveRoute();
        Intent clickIntent = new Intent(this, routeActive ? LibraryActivity.class : MainActivity.class);
        PendingIntent click = PendingIntent.getActivity(this, 1, clickIntent, PendingIntent.FLAG_IMMUTABLE);
        NotificationCompat.Builder builder = new NotificationCompat.Builder(this, NOTIFICATION_CHANNEL)
                .setContentTitle(getString(R.string.app_name))
                .setContentText(status())
                .setContentIntent(click)
                .setSmallIcon(R.drawable.ic_simulation_notification)
                .setOnlyAlertOnce(true)
                .setOngoing(true);
        if (isRunning()) {
            boolean joystickVisible = binder.isJoystickVisible();
            PendingIntent joystickAction = Settings.canDrawOverlays(this)
                    ? notificationAction(joystickVisible ? ACTION_HIDE_JOYSTICK : ACTION_SHOW_JOYSTICK, 2)
                    : PendingIntent.getActivity(this, 5, AppUtils.overlaySettingsIntent(this), PendingIntent.FLAG_IMMUTABLE);
            builder.addAction(R.drawable.ic_joystick, joystickVisible ? "隐藏摇杆" : "显示摇杆", joystickAction);
        }
        if (routeActive && !isActiveRouteFinished()) {
            boolean paused = isActiveRoutePaused();
            builder.addAction(paused ? R.drawable.ic_play : R.drawable.ic_pause,
                    paused ? "继续" : "暂停", notificationAction(ACTION_TOGGLE, 3));
        }
        if (state() != State.STOPPING) {
            String label = state() == State.CLEANUP_FAILED ? "重试停止" : "停止";
            builder.addAction(R.drawable.ic_stop, label, notificationAction(ACTION_STOP, 4));
        }
        if (!foreground) {
            startForeground(NOTIFICATION_ID, builder.build());
            foreground = true;
        } else {
            try {
                notificationManager.notify(NOTIFICATION_ID, builder.build());
            } catch (RuntimeException e) {
                XLog.w("Simulation notification update failed: " + e.getClass().getSimpleName());
            }
        }
    }

    private PendingIntent notificationAction(String action, int code) {
        Intent intent = new Intent(this, LocationSimulationService.class).setAction(action).putExtra(EXTRA_REQUEST_ID, requestId());
        return PendingIntent.getService(this, code, intent, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    private void initJoystick() {
        joystick = new JoyStick(this);
        joystick.setPositionSupplier(LocationSimulationService::currentPosition);
        joystick.setListener(new JoyStick.JoyStickClickListener() {
            @Override
            public void onMoveInfo(boolean continuous, double speed, double bearing) {
                long request = requestId();
                long now = SystemClock.elapsedRealtime();
                LocationWorker.handler.post(() -> {
                    if (isCurrent(request)) engine.setJoystickInput(continuous, speed, bearing, now);
                });
            }

            @Override
            public void onPositionInfo(double longitude, double latitude, double altitude) {
                try {
                    binder.setPosition(longitude, latitude, altitude);
                } catch (IllegalArgumentException e) {
                    Toast.makeText(LocationSimulationService.this, e.getMessage(), Toast.LENGTH_SHORT).show();
                }
            }
        });
    }

    private void showJoystick(Coordinate position) {
        try {
            if (joystick == null) initJoystick();
            if (position != null) updateJoystickPosition(position);
            joystick.show();
        } catch (RuntimeException e) {
            XLog.w("Joystick overlay failed: " + e.getClass().getSimpleName());
            Toast.makeText(this, "无法打开摇杆悬浮窗", Toast.LENGTH_SHORT).show();
        }
    }

    private void updateJoystickPosition(Coordinate position) {
        try {
            joystick.setCurrentPosition(position.longitude, position.latitude, position.altitude);
        } catch (RuntimeException e) {
            XLog.w("Joystick map update failed: " + e.getClass().getSimpleName());
        }
    }

    /** 供应用页面控制模拟位置和摇杆悬浮窗。 */
    public class SimulationBinder extends Binder {
        public boolean isJoystickVisible() {
            return isRunning() && joystick != null && joystick.isControlVisible();
        }

        public void setJoystickVisible(boolean visible) {
            setJoystickVisible(LocationSimulationService.this, visible);
        }

        public void setJoystickVisible(Context context, boolean visible) {
            if (!isRunning()) return;
            if (visible) {
                if (!Settings.canDrawOverlays(LocationSimulationService.this)) {
                    AppUtils.showEnableFloatWindowDialog(context);
                    return;
                }
                showJoystick(currentPosition());
            } else if (joystick != null) {
                joystick.hide();
            }
            updateNotification();
        }

        public void setPosition(double longitude, double latitude, double altitude) {
            if (!isRunning()) return;
            Coordinate point = new Coordinate(longitude, latitude, altitude);
            long request = requestSequence.incrementAndGet();
            published = new Status(request, State.STARTING, null, "");
            beginSession(placeIntent(LocationSimulationService.this, point), request);
        }
    }

    private static class AndroidLocationBackend implements LocationPublisher.Backend<Frame> {
        private final Context context;
        private final LocationManager locationManager;

        AndroidLocationBackend(Context context) {
            this.context = context;
            locationManager = context.getSystemService(LocationManager.class);
        }

        @Override
        @SuppressLint("WrongConstant")
        public void register(LocationPublisher.Provider provider) {
            requireMockPermission();
            boolean gps = provider == LocationPublisher.Provider.GPS;
            String name = providerName(provider);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                locationManager.addTestProvider(name, new ProviderProperties.Builder()
                        .setHasNetworkRequirement(!gps)
                        .setHasSatelliteRequirement(gps)
                        .setHasCellRequirement(!gps)
                        .setHasAltitudeSupport(true)
                        .setHasSpeedSupport(true)
                        .setHasBearingSupport(true)
                        .setPowerUsage(gps ? ProviderProperties.POWER_USAGE_HIGH : ProviderProperties.POWER_USAGE_LOW)
                        .setAccuracy(gps ? ProviderProperties.ACCURACY_FINE : ProviderProperties.ACCURACY_COARSE)
                        .build());
            } else {
                locationManager.addTestProvider(name, !gps, gps, !gps, false, true, true, true,
                        gps ? Criteria.POWER_HIGH : Criteria.POWER_LOW,
                        gps ? Criteria.ACCURACY_FINE : Criteria.ACCURACY_COARSE);
            }
        }

        @Override
        public void enable(LocationPublisher.Provider provider) {
            requireMockPermission();
            String name = providerName(provider);
            locationManager.setTestProviderEnabled(name, true);
            if (!locationManager.isProviderEnabled(name)) {
                throw new IllegalStateException("Mock provider unavailable");
            }
        }

        @Override
        public void send(LocationPublisher.Provider provider, Frame frame) {
            String name = providerName(provider);
            Coordinate point = frame.sample.position;
            Location location = new Location(name);
            location.setLatitude(point.latitude);
            location.setLongitude(point.longitude);
            location.setAltitude(point.altitude);
            location.setAccuracy(SIMULATED_HORIZONTAL_ACCURACY_METERS);
            location.setTime(frame.timeMillis);
            location.setElapsedRealtimeNanos(frame.elapsedRealtimeNanos);
            location.setSpeed(frame.sample.speed);
            if (frame.sample.speed > 0) location.setBearing(frame.sample.bearing);
            locationManager.setTestProviderLocation(name, location);
        }

        @Override
        public void remove(LocationPublisher.Provider provider) {
            requireMockPermission();
            locationManager.removeTestProvider(providerName(provider));
            requireMockPermission();
        }

        private void requireMockPermission() {
            if (!AppUtils.isAllowMockLocation(context)) throw new SecurityException("Mock location app op denied");
        }

        @Override
        public void reportFailure(LocationPublisher.Provider provider, String operation, RuntimeException failure) {
            XLog.w("Simulation " + provider + " " + operation + " failed: " + failure.getClass().getSimpleName());
        }
    }

    private static String providerName(LocationPublisher.Provider provider) {
        return provider == LocationPublisher.Provider.GPS ? LocationManager.GPS_PROVIDER : LocationManager.NETWORK_PROVIDER;
    }
}
