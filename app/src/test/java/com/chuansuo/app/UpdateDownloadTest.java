package com.chuansuo.app;

import android.app.Application;
import android.app.DownloadManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.os.ParcelFileDescriptor;

import androidx.core.content.FileProvider;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.shadow.api.Shadow;
import org.robolectric.shadows.ShadowDownloadManager;
import org.robolectric.util.ReflectionHelpers;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.nio.file.Files;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28, application = Application.class, shadows = UpdateDownloadTest.TestDownloadManager.class)
public class UpdateDownloadTest {
    private static final String TAG = "v1.2.0";
    private Context context;
    private UpdateDownload download;
    private TestDownloadManager manager;
    private ReleaseUpdate.Asset asset;

    @Before
    public void setup() {
        context = RuntimeEnvironment.getApplication();
        // Robolectric 每个测试分配不同的缓存目录，同名 authority 不能复用上一个测试的目录映射。
        Map<String, ?> paths = ReflectionHelpers.getStaticField(FileProvider.class, "sCache");
        paths.remove(context.getPackageName() + ".fileProvider");
        manager = Shadow.extract(context.getSystemService(DownloadManager.class));
        download = new UpdateDownload(context);
        asset = new ReleaseUpdate.Asset(ReleaseUpdate.standardDownloadUrl(TAG, ProjectIdentity.homeUrl()), 4);
    }

    @Test
    public void resumesProgressWithoutCreatingDuplicateSystemDownloads() {
        assertEquals(UpdateDownload.State.IDLE, download.status(TAG).state);
        assertEquals(UpdateDownload.State.WAITING, download.start(TAG, asset).state);
        ShadowDownloadManager.ShadowRequest request = currentRequest();
        request.setStatus(DownloadManager.STATUS_RUNNING);
        request.setTotalSize(4);
        request.setBytesSoFar(2);

        UpdateDownload reopened = new UpdateDownload(context);
        assertEquals(TAG, reopened.restore("1.0.1").tag);
        assertEquals(UpdateDownload.State.DOWNLOADING, reopened.status(TAG).state);
        assertEquals(50, reopened.status(TAG).percent);
        assertEquals(50, reopened.start(TAG, asset).percent);
        assertEquals(1, manager.getRequestCount());
    }

    @Test
    public void failedDownloadCanBeRetriedAndInstalledVersionIsCleanedUp() {
        download.start(TAG, asset);
        long failedId = currentId();
        currentRequest().setStatus(DownloadManager.STATUS_FAILED);
        assertEquals(UpdateDownload.State.FAILED, download.status(TAG).state);

        assertEquals(UpdateDownload.State.WAITING, download.start(TAG, asset).state);
        assertNull(manager.getRequest(failedId));
        assertEquals(1, manager.getRequestCount());
        assertNull(download.restore("1.2.0"));
        assertEquals(0, manager.getRequestCount());
    }

    @Test
    @SuppressWarnings("deprecation")
    public void completedApkUsesReadOnlyContentUriForSystemInstaller() throws IOException {
        completeDownloadWithPackage(context.getPackageName());
        assertEquals(UpdateDownload.State.READY, download.status(TAG).state);

        Intent installer = download.prepareInstall(TAG);
        assertNotNull(installer);
        assertEquals(Intent.ACTION_INSTALL_PACKAGE, installer.getAction());
        assertEquals("content", installer.getData().getScheme());
        assertEquals(context.getPackageName() + ".fileProvider", installer.getData().getAuthority());
        assertEquals("application/vnd.android.package-archive", installer.getType());
        assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION, installer.getFlags());
    }

    @Test
    public void differentPackageIsDiscardedAndCanBeRetried() throws IOException {
        completeDownloadWithPackage("com.example.other");
        assertNull(download.prepareInstall(TAG));
        assertEquals(0, manager.getRequestCount());
        assertEquals(UpdateDownload.State.FAILED, download.status(TAG).state);
        assertEquals(UpdateDownload.State.WAITING, download.start(TAG, asset).state);
    }

    @SuppressWarnings("deprecation")
    private void completeDownloadWithPackage(String packageName) throws IOException {
        download.start(TAG, asset);
        ShadowDownloadManager.ShadowRequest request = currentRequest();
        File source = new File(request.getDestination().getPath());
        Files.createDirectories(source.getParentFile().toPath());
        Files.write(source.toPath(), new byte[4]);
        request.setStatus(DownloadManager.STATUS_SUCCESSFUL);

        File staged = new File(context.getCacheDir(), "update-apk/" + currentId() + ".apk");
        PackageInfo archive = new PackageInfo();
        archive.packageName = packageName;
        archive.versionName = "1.2.0";
        archive.versionCode = BuildConfig.VERSION_CODE + 1;
        shadowOf(context.getPackageManager()).setPackageArchiveInfo(staged.getPath(), archive);
    }

    private long currentId() {
        long id = context.getSharedPreferences("update_download", Context.MODE_PRIVATE).getLong("id", -1);
        assertTrue(id >= 0);
        return id;
    }

    private ShadowDownloadManager.ShadowRequest currentRequest() {
        return Shadow.extract(manager.getRequest(currentId()));
    }

    @Implements(DownloadManager.class)
    public static class TestDownloadManager extends ShadowDownloadManager {
        @Implementation
        protected ParcelFileDescriptor openDownloadedFile(long id) throws FileNotFoundException {
            ShadowRequest request = Shadow.extract(getRequest(id));
            File data = new File(request.getDestination().getPath());
            return ParcelFileDescriptor.open(data, ParcelFileDescriptor.MODE_READ_ONLY);
        }
    }
}
