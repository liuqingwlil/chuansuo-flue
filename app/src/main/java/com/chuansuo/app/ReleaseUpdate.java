package com.chuansuo.app;

import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.math.BigInteger;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

final class ReleaseUpdate {
    private static final Pattern VERSION = Pattern.compile("v?[0-9]+\\.[0-9]+\\.[0-9]+");
    private static final String AUTO_CHECK_DELAY_AT = "update_auto_check_delay_at";
    private static final String SKIPPED_VERSION = "update_skipped_version";
    static final long AUTO_CHECK_INTERVAL_MILLIS = TimeUnit.HOURS.toMillis(24);

    private ReleaseUpdate() { }

    static final class Asset {
        final String downloadUrl;
        final long sizeBytes;

        Asset(String downloadUrl, long sizeBytes) {
            this.downloadUrl = downloadUrl;
            this.sizeBytes = sizeBytes;
        }
    }

    static boolean shouldCheck(SharedPreferences preferences, boolean manual, long now) {
        if (manual) return true;
        long delayedAt = preferences.getLong(AUTO_CHECK_DELAY_AT, 0);
        return delayedAt <= 0 || now < delayedAt || now - delayedAt >= AUTO_CHECK_INTERVAL_MILLIS;
    }

    static void delayAutomaticCheck(SharedPreferences preferences, long now) {
        preferences.edit().putLong(AUTO_CHECK_DELAY_AT, now).apply();
    }

    static boolean shouldOfferVersion(SharedPreferences preferences, String tag, boolean manual) {
        if (manual) return true;
        String skipped = preferences.getString(SKIPPED_VERSION, "");
        return !VERSION.matcher(skipped).matches() || compareVersions(tag, skipped) != 0;
    }

    static void skipVersion(SharedPreferences preferences, String tag) {
        preferences.edit().putString(SKIPPED_VERSION, tag).apply();
    }

    static int compareVersions(String first, String second) {
        String[] left = versionParts(first);
        String[] right = versionParts(second);
        for (int i = 0; i < left.length; i++) {
            int order = new BigInteger(left[i]).compareTo(new BigInteger(right[i]));
            if (order != 0) return order;
        }
        return 0;
    }

    private static String[] versionParts(String tag) {
        if (!VERSION.matcher(tag).matches()) throw new IllegalArgumentException("Invalid release version");
        return tag.replaceFirst("^v", "").split("\\.");
    }

    static Asset standardAsset(JSONObject release, String repositoryUrl) {
        String tag = release.optString("tag_name");
        JSONArray assets = release.optJSONArray("assets");
        String downloadUrl = standardDownloadUrl(tag, repositoryUrl);
        if (downloadUrl.isEmpty() || assets == null) return null;

        String name = downloadUrl.substring(downloadUrl.lastIndexOf('/') + 1);
        for (int i = 0; i < assets.length(); i++) {
            JSONObject asset = assets.optJSONObject(i);
            if (asset != null && name.equals(asset.optString("name"))
                    && "uploaded".equals(asset.optString("state"))
                    && downloadUrl.equals(asset.optString("browser_download_url"))) {
                return new Asset(downloadUrl, Math.max(0, asset.optLong("size", 0)));
            }
        }
        return null;
    }

    static String standardDownloadUrl(String tag, String repositoryUrl) {
        if (!VERSION.matcher(tag).matches() || repositoryUrl.isEmpty()) return "";
        String version = tag.replaceFirst("^v", "");
        return repositoryUrl + "/releases/download/" + tag + "/ChuanSuo_"
                + version + "_arm64-v8a_release_signed.apk";
    }
}
