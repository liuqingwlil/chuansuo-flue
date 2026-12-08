package com.chuansuo.app;

import android.app.Application;
import android.content.Context;
import android.graphics.Rect;
import android.text.TextUtils;
import android.view.ContextThemeWrapper;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.util.Collections;

import io.noties.markwon.Markwon;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28, application = Application.class)
public class UpdateDialogLayoutTest {
    @Test
    public void compactDialogKeepsActionsVisibleWhileLongReleaseNotesScroll() {
        Context context = new ContextThemeWrapper(RuntimeEnvironment.getApplication(), R.style.AppTheme);
        ViewGroup dialog = (ViewGroup) LayoutInflater.from(context).inflate(R.layout.update, null);
        ScrollView scroll = dialog.findViewById(R.id.update_scroll);
        TextView notes = dialog.findViewById(R.id.update_content);
        TextView later = dialog.findViewById(R.id.update_remind_later);
        TextView skip = dialog.findViewById(R.id.update_skip_version);
        TextView download = dialog.findViewById(R.id.update_agree);
        TextView newVersion = dialog.findViewById(R.id.update_tag);
        TextView currentVersion = dialog.findViewById(R.id.update_installed_version);
        TextView downloadSize = dialog.findViewById(R.id.update_package_size);
        ImageView emblem = dialog.findViewById(R.id.update_stars_emblem);

        newVersion.setText(context.getString(R.string.update_new_version, "v1.10.0"));
        currentVersion.setText("1.9.9");
        downloadSize.setText("23.8 MB");
        dialog.findViewById(R.id.update_release_name).setVisibility(View.GONE);
        StringBuilder releaseNotes = new StringBuilder("## 更新内容\n\n");
        for (int i = 0; i < 30; i++) {
            releaseNotes.append("- **路线编辑** 支持在地图上调整途经点。\n");
        }
        Markwon.create(context).setMarkdown(notes, releaseNotes.toString());

        float density = context.getResources().getDisplayMetrics().density;
        int width = Math.round(288 * density);
        int maxHeight = Math.round(340 * density);
        dialog.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(maxHeight, View.MeasureSpec.AT_MOST));
        dialog.layout(0, 0, dialog.getMeasuredWidth(), dialog.getMeasuredHeight());

        assertTrue(dialog.getHeight() <= maxHeight);
        assertTrue(scroll.getHeight() > 0);
        assertTrue(scroll.getChildAt(0).getHeight() > scroll.getHeight());
        assertNotNull(emblem.getDrawable());
        assertTrue(emblem.getWidth() > 0 && emblem.getHeight() > 0);

        Rect scrollBounds = boundsInDialog(dialog, scroll);
        assertTrue(boundsInDialog(dialog, newVersion).bottom <= scrollBounds.bottom);
        assertEquals(context.getString(R.string.update_remind_later), later.getText().toString());
        assertEquals(context.getString(R.string.update_skip_version), skip.getText().toString());
        Rect laterBounds = assertActionVisible(dialog, later, scrollBounds.bottom);
        Rect downloadBounds = assertActionVisible(dialog, download, scrollBounds.bottom);
        Rect skipBounds = assertActionVisible(dialog, skip, Math.max(laterBounds.bottom, downloadBounds.bottom));

        int summaryBottom = Math.max(boundsInDialog(dialog, currentVersion).bottom,
                boundsInDialog(dialog, downloadSize).bottom);
        scroll.scrollTo(0, Math.max(0, summaryBottom - scrollBounds.bottom));
        assertTrue(boundsInDialog(dialog, currentVersion).bottom <= scrollBounds.bottom);
        assertTrue(boundsInDialog(dialog, downloadSize).bottom <= scrollBounds.bottom);

        scroll.scrollTo(0, scroll.getChildAt(0).getHeight());

        assertTrue(scroll.getScrollY() > 0);
        assertEquals(laterBounds, boundsInDialog(dialog, later));
        assertEquals(downloadBounds, boundsInDialog(dialog, download));
        assertEquals(skipBounds, boundsInDialog(dialog, skip));
    }

    @Test
    public void compactDialogKeepsDownloadProgressAndPrimaryActionTogether() {
        Context context = new ContextThemeWrapper(RuntimeEnvironment.getApplication(), R.style.AppTheme);
        ViewGroup dialog = (ViewGroup) LayoutInflater.from(context).inflate(R.layout.update, null);
        ScrollView scroll = dialog.findViewById(R.id.update_scroll);
        TextView notes = dialog.findViewById(R.id.update_content);
        View status = dialog.findViewById(R.id.update_download_status_group);
        TextView statusText = dialog.findViewById(R.id.update_download_status);
        ProgressBar progress = dialog.findViewById(R.id.update_download_progress);
        TextView action = dialog.findViewById(R.id.update_agree);
        View skip = dialog.findViewById(R.id.update_skip_version);
        notes.setText(TextUtils.join("\n", Collections.nCopies(50, "更新说明")));
        status.setVisibility(View.VISIBLE);
        statusText.setText(context.getString(R.string.update_download_percent, 50));
        progress.setProgress(50);

        float density = context.getResources().getDisplayMetrics().density;
        dialog.measure(View.MeasureSpec.makeMeasureSpec(Math.round(288 * density), View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(Math.round(340 * density), View.MeasureSpec.AT_MOST));
        dialog.layout(0, 0, dialog.getMeasuredWidth(), dialog.getMeasuredHeight());

        Rect statusBounds = assertActionVisible(dialog, status, boundsInDialog(dialog, scroll).bottom);
        assertTrue(boundsInDialog(dialog, progress).bottom <= statusBounds.bottom);
        Rect actionBounds = assertActionVisible(dialog, action, statusBounds.bottom);
        assertActionVisible(dialog, skip, actionBounds.bottom);
        scroll.scrollTo(0, scroll.getChildAt(0).getHeight());
        assertTrue(scroll.getScrollY() > 0);
        assertEquals(statusBounds, boundsInDialog(dialog, status));
    }

    private static Rect assertActionVisible(ViewGroup dialog, View action, int contentBottom) {
        Rect bounds = boundsInDialog(dialog, action);
        assertEquals(View.VISIBLE, action.getVisibility());
        assertTrue(bounds.width() > 0 && bounds.height() > 0);
        assertTrue(bounds.left >= 0 && bounds.right <= dialog.getWidth());
        assertTrue(bounds.top >= contentBottom && bounds.bottom <= dialog.getHeight());
        return bounds;
    }

    private static Rect boundsInDialog(ViewGroup dialog, View descendant) {
        Rect bounds = new Rect(0, 0, descendant.getWidth(), descendant.getHeight());
        dialog.offsetDescendantRectToMyCoords(descendant, bounds);
        return bounds;
    }
}
