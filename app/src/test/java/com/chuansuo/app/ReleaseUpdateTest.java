package com.chuansuo.app;

import android.app.Application;
import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28, application = Application.class)
public class ReleaseUpdateTest {
    private static final String REPOSITORY = "https://github.com/example/chuansuo";
    private static final String APK = "ChuanSuo_1.10.0_arm64-v8a_release_signed.apk";
    private static final String DOWNLOAD = REPOSITORY + "/releases/download/v1.10.0/" + APK;

    @Test
    public void versionsAreComparedNumericallyWithoutUsingTheTitle() {
        assertTrue(ReleaseUpdate.compareVersions("v1.10.0", "1.9.9") > 0);
        assertEquals(0, ReleaseUpdate.compareVersions("v1.0.0", "1.0.0"));
        assertTrue(ReleaseUpdate.compareVersions("v1.0.0", "1.0.1") < 0);
    }

    @Test
    public void selectsOnlyAnUploadedStandardApkForTheRelease() throws Exception {
        JSONArray assets = new JSONArray()
                .put(asset("source.zip", DOWNLOAD, "uploaded").put("size", 10))
                .put(asset(APK, DOWNLOAD, "new").put("size", 11))
                .put(asset(APK, "https://example.org/not-an-update.apk", "uploaded").put("size", 12));
        JSONObject release = new JSONObject().put("tag_name", "v1.10.0").put("assets", assets);
        assertNull(ReleaseUpdate.standardAsset(release, REPOSITORY));

        assets.put(asset(APK, DOWNLOAD, "uploaded").put("size", 23_797_189));
        ReleaseUpdate.Asset selected = ReleaseUpdate.standardAsset(release, REPOSITORY);
        assertNotNull(selected);
        assertEquals(DOWNLOAD, selected.downloadUrl);
        assertEquals(23_797_189L, selected.sizeBytes);
    }

    @Test
    public void apkWithMissingSizeRemainsAvailable() throws Exception {
        JSONObject release = new JSONObject().put("tag_name", "v1.10.0")
                .put("assets", new JSONArray().put(asset(APK, DOWNLOAD, "uploaded")));
        ReleaseUpdate.Asset selected = ReleaseUpdate.standardAsset(release, REPOSITORY);
        assertNotNull(selected);
        assertEquals(0L, selected.sizeBytes);
    }

    @Test
    public void automaticChecksWaitOneDayAndManualChecksRemainAvailable() {
        SharedPreferences preferences = preferences();
        long now = 1_800_000_000_000L;
        long day = ReleaseUpdate.AUTO_CHECK_INTERVAL_MILLIS;
        assertTrue(ReleaseUpdate.shouldCheck(preferences, false, now));

        ReleaseUpdate.delayAutomaticCheck(preferences, now);
        assertFalse(ReleaseUpdate.shouldCheck(preferences, false, now + day - 1));
        assertTrue(ReleaseUpdate.shouldCheck(preferences, true, now + 1));
        assertTrue(ReleaseUpdate.shouldCheck(preferences, false, now + day));
        assertTrue(ReleaseUpdate.shouldCheck(preferences, false, now - 1));

        long dismissedAt = now + 60_000;
        ReleaseUpdate.delayAutomaticCheck(preferences, dismissedAt);
        assertFalse(ReleaseUpdate.shouldCheck(preferences, false, now + day));
        assertTrue(ReleaseUpdate.shouldCheck(preferences, false, dismissedAt + day));
    }

    @Test
    public void manualCheckAndLaterVersionsBypassSkippedVersion() {
        SharedPreferences preferences = preferences();
        assertTrue(ReleaseUpdate.shouldOfferVersion(preferences, "v1.10.0", false));

        ReleaseUpdate.skipVersion(preferences, "v1.10.0");
        assertFalse(ReleaseUpdate.shouldOfferVersion(preferences, "1.10.0", false));
        assertTrue(ReleaseUpdate.shouldOfferVersion(preferences, "v1.10.0", true));
        assertTrue(ReleaseUpdate.shouldOfferVersion(preferences, "v1.10.1", false));
    }

    private static SharedPreferences preferences() {
        SharedPreferences preferences = RuntimeEnvironment.getApplication()
                .getSharedPreferences("release_update_test", Context.MODE_PRIVATE);
        preferences.edit().clear().commit();
        return preferences;
    }

    private JSONObject asset(String name, String url, String state) throws Exception {
        return new JSONObject().put("name", name).put("browser_download_url", url).put("state", state);
    }
}
