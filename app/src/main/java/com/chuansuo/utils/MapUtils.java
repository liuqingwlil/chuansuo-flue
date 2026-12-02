package com.chuansuo.utils;

/** Numerical conversions for explicitly identified coordinate systems. */
public final class MapUtils {
    private static final double A = 6378245.0;
    private static final double EE = 0.00669342162296594323;
    private static final double X_PI = Math.PI * 3000.0 / 180.0;
    private static final double CONVERGENCE_DEGREES = 1e-10;

    private MapUtils() {}

    public static double[] bd2wgs(double longitude, double latitude) {
        double[] gcj = bd09ToGcj02(longitude, latitude);
        double[] estimate = gcj02ToWgs84(gcj[0], gcj[1]);
        for (int attempt = 0; attempt < 8; attempt++) {
            double[] projected = wgs2bd09(estimate[0], estimate[1]);
            if (refine(estimate, projected, longitude, latitude)) break;
        }
        return estimate;
    }

    public static double[] wgs2bd09(double longitude, double latitude) {
        double[] gcj = wgsToGcj02(longitude, latitude);
        double lng = gcj[0];
        double lat = gcj[1];
        double radius = Math.hypot(lng, lat) + 0.00002 * Math.sin(lat * X_PI);
        double angle = Math.atan2(lat, lng) + 0.000003 * Math.cos(lng * X_PI);
        return new double[]{radius * Math.cos(angle) + 0.0065, radius * Math.sin(angle) + 0.006};
    }

    private static double[] bd09ToGcj02(double longitude, double latitude) {
        double x = longitude - 0.0065;
        double y = latitude - 0.006;
        double radius = Math.hypot(x, y) - 0.00002 * Math.sin(y * X_PI);
        double angle = Math.atan2(y, x) - 0.000003 * Math.cos(x * X_PI);
        return new double[]{radius * Math.cos(angle), radius * Math.sin(angle)};
    }

    static double[] gcj02ToWgs84(double longitude, double latitude) {
        double[] estimate = {longitude, latitude};
        for (int attempt = 0; attempt < 8; attempt++) {
            double[] projected = wgsToGcj02(estimate[0], estimate[1]);
            if (refine(estimate, projected, longitude, latitude)) break;
        }
        return estimate;
    }

    private static boolean refine(double[] estimate, double[] projected, double longitude, double latitude) {
        double errorLng = projected[0] - longitude;
        double errorLat = projected[1] - latitude;
        estimate[0] -= errorLng;
        estimate[1] -= errorLat;
        return Math.max(Math.abs(errorLng), Math.abs(errorLat)) <= CONVERGENCE_DEGREES;
    }

    private static double[] wgsToGcj02(double longitude, double latitude) {
        double dLat = transformLat(longitude - 105.0, latitude - 35.0);
        double dLng = transformLon(longitude - 105.0, latitude - 35.0);
        double radians = Math.toRadians(latitude);
        double sin = Math.sin(radians);
        double magic = 1 - EE * sin * sin;
        double sqrtMagic = Math.sqrt(magic);
        dLat = Math.toDegrees(dLat / (A * (1 - EE) / (magic * sqrtMagic)));
        dLng = Math.toDegrees(dLng / (A / sqrtMagic * Math.cos(radians)));
        return new double[]{longitude + dLng, latitude + dLat};
    }

    private static double transformLat(double x, double y) {
        double result = -100.0 + 2.0 * x + 3.0 * y + 0.2 * y * y
                + 0.1 * x * y + 0.2 * Math.sqrt(Math.abs(x));
        result += (20.0 * Math.sin(6.0 * x * Math.PI) + 20.0 * Math.sin(2.0 * x * Math.PI)) * 2.0 / 3.0;
        result += (20.0 * Math.sin(y * Math.PI) + 40.0 * Math.sin(y / 3.0 * Math.PI)) * 2.0 / 3.0;
        result += (160.0 * Math.sin(y / 12.0 * Math.PI) + 320.0 * Math.sin(y * Math.PI / 30.0)) * 2.0 / 3.0;
        return result;
    }

    private static double transformLon(double x, double y) {
        double result = 300.0 + x + 2.0 * y + 0.1 * x * x
                + 0.1 * x * y + 0.1 * Math.sqrt(Math.abs(x));
        result += (20.0 * Math.sin(6.0 * x * Math.PI) + 20.0 * Math.sin(2.0 * x * Math.PI)) * 2.0 / 3.0;
        result += (20.0 * Math.sin(x * Math.PI) + 40.0 * Math.sin(x / 3.0 * Math.PI)) * 2.0 / 3.0;
        result += (150.0 * Math.sin(x / 12.0 * Math.PI) + 300.0 * Math.sin(x / 30.0 * Math.PI)) * 2.0 / 3.0;
        return result;
    }
}
