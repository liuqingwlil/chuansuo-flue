package com.chuansuo.app;

import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.InsetDrawable;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.format.Formatter;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.Button;
import android.widget.ProgressBar;
import android.widget.TextView;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;

import com.chuansuo.utils.AppUtils;

import org.json.JSONObject;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;

import io.noties.markwon.Markwon;

/** 更新弹窗只在前台刷新进度，实际下载由系统服务继续。开发：YH */
final class UpdatePrompt {
    private static final long REFRESH_MILLIS = 750;

    private final AppCompatActivity activity;
    private final String tag;
    private final ReleaseUpdate.Asset asset;
    private final UpdateDownload downloads;
    private final AlertDialog dialog;
    private final View statusGroup;
    private final TextView statusText;
    private final ProgressBar progressBar;
    private final Button later;
    private final Button skip;
    private final Button primary;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Runnable poll = this::refresh;
    private UpdateDownload.State state = UpdateDownload.State.IDLE;
    private boolean resumed;
    private boolean querying;
    private boolean working;
    private boolean closed;

    UpdatePrompt(AppCompatActivity activity, JSONObject release, String tag, ReleaseUpdate.Asset asset,
                 UpdateDownload downloads, Runnable remindLater, Runnable skipVersion, Runnable dismissed) {
        this.activity = activity;
        this.tag = tag;
        this.asset = asset;
        this.downloads = downloads;
        View content = activity.getLayoutInflater().inflate(R.layout.update, null);
        bindRelease(content, release);

        dialog = new AlertDialog.Builder(activity).setView(content).create();
        statusGroup = content.findViewById(R.id.update_download_status_group);
        statusText = content.findViewById(R.id.update_download_status);
        progressBar = content.findViewById(R.id.update_download_progress);
        later = content.findViewById(R.id.update_remind_later);
        skip = content.findViewById(R.id.update_skip_version);
        primary = content.findViewById(R.id.update_agree);
        View.OnFocusChangeListener underlineFocus = (view, focused) -> {
            Button button = (Button) view;
            int flags = button.getPaintFlags();
            button.setPaintFlags(focused ? flags | Paint.UNDERLINE_TEXT_FLAG : flags & ~Paint.UNDERLINE_TEXT_FLAG);
        };
        later.setOnFocusChangeListener(underlineFocus);
        skip.setOnFocusChangeListener(underlineFocus);
        primary.setOnFocusChangeListener(underlineFocus);
        primary.setEnabled(false);
        later.setEnabled(false);
        skip.setEnabled(false);
        later.setOnClickListener(v -> {
            if (state == UpdateDownload.State.IDLE) remindLater.run();
            dismiss();
        });
        skip.setOnClickListener(v -> {
            skipVersion.run();
            dismiss();
        });
        primary.setOnClickListener(v -> {
            if (state == UpdateDownload.State.READY) {
                install();
            } else {
                working = true;
                render(UpdateDownload.Progress.of(UpdateDownload.State.WAITING));
                downloads.run(() -> downloads.start(tag, asset), progress -> {
                    if (closed) return;
                    working = false;
                    render(progress);
                    scheduleRefresh();
                });
            }
        });
        dialog.setOnDismissListener(ignored -> {
            closed = true;
            ui.removeCallbacks(poll);
            dismissed.run();
        });
    }

    void show() {
        dialog.show();
        Window window = dialog.getWindow();
        if (window != null) {
            float density = activity.getResources().getDisplayMetrics().density;
            int screenWidth = activity.getResources().getConfiguration().screenWidthDp;
            int verticalInset = Math.round(12 * density);
            window.setBackgroundDrawable(new InsetDrawable(new ColorDrawable(Color.TRANSPARENT),
                    0, verticalInset, 0, verticalInset));
            window.setLayout(Math.round(Math.min(screenWidth - 32, 440) * density),
                    ViewGroup.LayoutParams.WRAP_CONTENT);
        }
    }

    void dismiss() {
        closed = true;
        ui.removeCallbacks(poll);
        dialog.dismiss();
    }

    void setResumed(boolean resumed) {
        this.resumed = resumed;
        ui.removeCallbacks(poll);
        if (resumed) refresh();
    }

    private void refresh() {
        if (closed || !resumed || working || querying) return;
        querying = true;
        downloads.run(() -> downloads.status(tag), progress -> {
            querying = false;
            if (closed || working) return;
            render(progress);
            scheduleRefresh();
        });
    }

    private void scheduleRefresh() {
        ui.removeCallbacks(poll);
        if (resumed && (state == UpdateDownload.State.WAITING || state == UpdateDownload.State.DOWNLOADING)) {
            ui.postDelayed(poll, REFRESH_MILLIS);
        }
    }

    private void render(UpdateDownload.Progress progress) {
        state = progress.state;
        boolean idle = state == UpdateDownload.State.IDLE;
        boolean transferring = state == UpdateDownload.State.WAITING || state == UpdateDownload.State.DOWNLOADING;
        statusGroup.setVisibility(idle ? View.GONE : View.VISIBLE);
        progressBar.setVisibility(transferring ? View.VISIBLE : View.GONE);
        later.setText(idle ? R.string.update_remind_later : R.string.update_close);
        later.setEnabled(true);
        skip.setEnabled(true);
        primary.setEnabled(!working && !transferring);
        primary.setText(R.string.update_download);
        switch (state) {
            case WAITING:
                primary.setText(R.string.update_downloading);
                statusText.setText(R.string.update_download_waiting);
                progressBar.setIndeterminate(true);
                break;
            case DOWNLOADING:
                primary.setText(R.string.update_downloading);
                progressBar.setIndeterminate(progress.percent < 0);
                if (progress.percent < 0) {
                    statusText.setText(R.string.update_downloading);
                } else {
                    progressBar.setProgress(progress.percent);
                    statusText.setText(activity.getString(R.string.update_download_percent, progress.percent));
                }
                break;
            case FAILED:
                statusText.setText(R.string.update_download_failed);
                primary.setText(R.string.update_retry);
                break;
            case READY:
                statusText.setText(R.string.update_download_ready);
                primary.setText(R.string.update_install);
                break;
            case IDLE:
                break;
        }
    }

    private void install() {
        if (!activity.getPackageManager().canRequestPackageInstalls()) {
            AppUtils.DisplayToast(activity, activity.getString(R.string.update_install_permission));
            launch(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.fromParts("package", activity.getPackageName(), null)));
            return;
        }
        working = true;
        primary.setEnabled(false);
        statusText.setText(R.string.update_install_preparing);
        downloads.run(() -> downloads.prepareInstall(tag), installer -> {
            if (closed) return;
            working = false;
            if (installer == null) {
                render(UpdateDownload.Progress.of(UpdateDownload.State.FAILED));
                statusText.setText(R.string.update_invalid_apk);
                return;
            }
            render(UpdateDownload.Progress.of(UpdateDownload.State.READY));
            if (resumed) launch(installer);
        });
    }

    private void launch(Intent intent) {
        try {
            activity.startActivity(intent);
        } catch (ActivityNotFoundException | SecurityException e) {
            AppUtils.DisplayToast(activity, activity.getString(R.string.update_install_unavailable));
        }
    }

    private void bindRelease(View content, JSONObject release) {
        float density = activity.getResources().getDisplayMetrics().density;
        ((TextView) content.findViewById(R.id.update_tag)).setText(activity.getString(R.string.update_new_version, tag));
        ((TextView) content.findViewById(R.id.update_installed_version)).setText(BuildConfig.VERSION_NAME);
        ((TextView) content.findViewById(R.id.update_package_size)).setText(asset.sizeBytes > 0
                ? Formatter.formatShortFileSize(activity, asset.sizeBytes) : activity.getString(R.string.update_size_unknown));

        if (release == null) {
            content.findViewById(R.id.update_release_name).setVisibility(View.GONE);
            content.findViewById(R.id.update_metadata).setVisibility(View.GONE);
            content.findViewById(R.id.update_release_divider).setVisibility(View.GONE);
            content.findViewById(R.id.update_notes_group).setVisibility(View.GONE);
            return;
        }

        String name = releaseField(release, "name").trim();
        TextView releaseName = content.findViewById(R.id.update_release_name);
        boolean showName = !name.isEmpty() && !name.equals(tag);
        releaseName.setText(name);
        releaseName.setVisibility(showName ? View.VISIBLE : View.GONE);
        if (showName) {
            View summary = content.findViewById(R.id.update_version_summary);
            ViewGroup.MarginLayoutParams margins = (ViewGroup.MarginLayoutParams) summary.getLayoutParams();
            margins.topMargin = Math.round(10 * density);
            summary.setLayoutParams(margins);
        }

        String time = formatTime(releaseField(release, "published_at").trim());
        String commit = releaseField(release, "target_commitish").trim();
        ((TextView) content.findViewById(R.id.update_time)).setText(time);
        ((TextView) content.findViewById(R.id.update_commit)).setText(commit);
        content.findViewById(R.id.update_time_group).setVisibility(time.isEmpty() ? View.GONE : View.VISIBLE);
        content.findViewById(R.id.update_commit_group).setVisibility(commit.isEmpty() ? View.GONE : View.VISIBLE);
        content.findViewById(R.id.update_metadata).setVisibility(time.isEmpty() && commit.isEmpty()
                ? View.GONE : View.VISIBLE);

        TextView notes = content.findViewById(R.id.update_content);
        String body = releaseField(release, "body");
        if (body.trim().isEmpty()) {
            notes.setText(R.string.update_notes_empty);
        } else {
            Markwon.create(activity).setMarkdown(notes, body);
        }
    }

    private static String releaseField(JSONObject release, String field) {
        return release.isNull(field) ? "" : release.optString(field);
    }

    private static String formatTime(String time) {
        if (time.isEmpty()) return time;
        try {
            return Instant.parse(time).atZone(ZoneId.systemDefault())
                    .format(DateTimeFormatter.ofPattern("yyyy.MM.dd HH:mm"));
        } catch (DateTimeParseException e) {
            return time;
        }
    }
}
