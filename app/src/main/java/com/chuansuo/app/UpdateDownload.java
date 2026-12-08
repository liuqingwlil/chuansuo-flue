package com.chuansuo.app;

import android.app.DownloadManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.database.Cursor;
import android.net.Uri;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;

import androidx.core.content.pm.PackageInfoCompat;

import com.chuansuo.utils.ShareUtils;
import com.elvishew.xlog.XLog;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** 跟踪系统下载任务，校验 APK 后交给系统安装器。开发：YH */
final class UpdateDownload {
    private static final Executor IO = Executors.newSingleThreadExecutor();
    private static final String APK_MIME_TYPE = "application/vnd.android.package-archive";
    private static final String CACHE_DIRECTORY = "update-apk";
    private static final long NO_DOWNLOAD = -1;

    enum State { IDLE, WAITING, DOWNLOADING, FAILED, READY }

    static final class Progress {
        final State state;
        final int percent;

        Progress(State state, int percent) {
            this.state = state;
            this.percent = percent;
        }

        static Progress of(State state) {
            return new Progress(state, -1);
        }
    }

    static final class Job {
        final String tag;
        final ReleaseUpdate.Asset asset;
        private final long id;

        private Job(String tag, ReleaseUpdate.Asset asset, long id) {
            this.tag = tag;
            this.asset = asset;
            this.id = id;
        }
    }

    private final Context context;
    private final DownloadManager manager;
    private final SharedPreferences preferences;
    private final Handler ui = new Handler(Looper.getMainLooper());

    UpdateDownload(Context context) {
        this.context = context.getApplicationContext();
        manager = this.context.getSystemService(DownloadManager.class);
        preferences = this.context.getSharedPreferences("update_download", Context.MODE_PRIVATE);
    }

    <T> void run(Supplier<T> operation, Consumer<T> result) {
        IO.execute(() -> {
            T value = operation.get();
            ui.post(() -> result.accept(value));
        });
    }

    Job restore(String installedVersion) {
        Job job = readJob();
        if (job != null && ReleaseUpdate.compareVersions(job.tag, installedVersion) <= 0) {
            discard(job);
            return null;
        }
        return job;
    }

    Progress status(String tag) {
        Job job = readJob();
        return job == null || !job.tag.equals(tag) ? Progress.of(State.IDLE) : status(job);
    }

    void forget(String tag) {
        IO.execute(() -> {
            Job job = readJob();
            if (job != null && job.tag.equals(tag)) discard(job);
        });
    }

    Progress start(String tag, ReleaseUpdate.Asset asset) {
        Job previous = readJob();
        if (previous != null && previous.tag.equals(tag)) {
            Progress current = status(previous);
            if (current.state != State.FAILED) return current;
        }
        if (previous != null) discard(previous);

        long id = NO_DOWNLOAD;
        try {
            if (manager != null) {
                DownloadManager.Request request = new DownloadManager.Request(Uri.parse(asset.downloadUrl))
                        .setMimeType(APK_MIME_TYPE)
                        .setNotificationVisibility(DownloadManager.Request.VISIBILITY_HIDDEN)
                        .setDestinationInExternalFilesDir(context, Environment.DIRECTORY_DOWNLOADS,
                                "update-" + UUID.randomUUID() + ".apk");
                id = manager.enqueue(request);
            }
        } catch (IllegalArgumentException | IllegalStateException | SecurityException e) {
            XLog.w("Could not start the update download", e);
        }
        preferences.edit().putString("tag", tag).putLong("size", asset.sizeBytes).putLong("id", id).apply();
        return Progress.of(id >= 0 ? State.WAITING : State.FAILED);
    }

    private Job readJob() {
        String tag = preferences.getString("tag", "");
        String url = ReleaseUpdate.standardDownloadUrl(tag, ProjectIdentity.homeUrl());
        if (url.isEmpty()) return null;
        return new Job(tag, new ReleaseUpdate.Asset(url, preferences.getLong("size", 0)),
                preferences.getLong("id", NO_DOWNLOAD));
    }

    private Progress status(Job job) {
        if (manager == null || job.id < 0) return Progress.of(State.FAILED);
        try (Cursor row = manager.query(new DownloadManager.Query().setFilterById(job.id))) {
            if (!matches(job, row)) return Progress.of(State.FAILED);
            switch (row.getInt(row.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))) {
                case DownloadManager.STATUS_SUCCESSFUL:
                    return Progress.of(State.READY);
                case DownloadManager.STATUS_RUNNING:
                    long downloaded = row.getLong(row.getColumnIndexOrThrow(
                            DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR));
                    long total = row.getLong(row.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES));
                    if (total <= 0) total = job.asset.sizeBytes;
                    int percent = total > 0 ? (int) Math.max(0, Math.min(99, 100.0 * downloaded / total)) : -1;
                    return new Progress(State.DOWNLOADING, percent);
                case DownloadManager.STATUS_PENDING:
                case DownloadManager.STATUS_PAUSED:
                    return Progress.of(State.WAITING);
                default:
                    return Progress.of(State.FAILED);
            }
        } catch (IllegalArgumentException | IllegalStateException | SecurityException e) {
            XLog.w("Could not read the update download", e);
            return Progress.of(State.FAILED);
        }
    }

    private boolean matches(Job job, Cursor row) {
        return row != null && row.moveToFirst() && job.asset.downloadUrl.equals(
                row.getString(row.getColumnIndexOrThrow(DownloadManager.COLUMN_URI)));
    }

    Intent prepareInstall(String tag) {
        Job job = readJob();
        if (job == null || !job.tag.equals(tag) || status(job).state != State.READY) return null;
        File apk = cachedApk(job);
        try {
            // 先写入应用内部缓存，校验后只把该文件的只读 URI 交给安装器。
            Files.createDirectories(apk.getParentFile().toPath());
            try (InputStream source = new ParcelFileDescriptor.AutoCloseInputStream(manager.openDownloadedFile(job.id))) {
                Files.copy(source, apk.toPath(), StandardCopyOption.REPLACE_EXISTING);
            }
            PackageInfo info = context.getPackageManager().getPackageArchiveInfo(apk.getPath(), 0);
            if (info != null && context.getPackageName().equals(info.packageName) && info.versionName != null
                    && ReleaseUpdate.compareVersions(job.tag, info.versionName) == 0
                    && PackageInfoCompat.getLongVersionCode(info) > BuildConfig.VERSION_CODE
                    && (job.asset.sizeBytes <= 0 || apk.length() == job.asset.sizeBytes)) {
                return installerIntent(ShareUtils.getUriFromFile(context, apk));
            }
        } catch (IOException | IllegalArgumentException | IllegalStateException | SecurityException e) {
            XLog.w("Could not prepare the update package", e);
        }
        discard(job);
        preferences.edit().putString("tag", job.tag).putLong("size", job.asset.sizeBytes).apply();
        return null;
    }

    @SuppressWarnings("deprecation") // 直接打开系统的 APK 安装确认页。
    static Intent installerIntent(Uri apk) {
        return new Intent(Intent.ACTION_INSTALL_PACKAGE)
                .setDataAndType(apk, APK_MIME_TYPE)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
    }

    private File cachedApk(Job job) {
        return new File(new File(context.getCacheDir(), CACHE_DIRECTORY), job.id + ".apk");
    }

    private void discard(Job job) {
        if (manager != null && job.id >= 0) {
            try (Cursor row = manager.query(new DownloadManager.Query().setFilterById(job.id))) {
                if (matches(job, row)) manager.remove(job.id);
            } catch (IllegalArgumentException | IllegalStateException | SecurityException e) {
                XLog.w("Could not remove the old update download", e);
            }
            try {
                Files.deleteIfExists(cachedApk(job).toPath());
            } catch (IOException e) {
                XLog.w("Could not remove the cached update package", e);
            }
        }
        preferences.edit().clear().apply();
    }
}
