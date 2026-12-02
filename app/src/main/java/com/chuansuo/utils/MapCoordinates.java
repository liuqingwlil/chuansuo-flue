package com.chuansuo.utils;

import com.baidu.location.BDLocation;
import com.baidu.mapapi.model.LatLng;
import com.chuansuo.model.Coordinate;

import java.math.BigDecimal;
import java.util.Locale;

/** Converts between stored WGS84 points and the coordinate systems used by the map SDK. */
public final class MapCoordinates {
    private MapCoordinates() {}

    public static LatLng toMap(Coordinate point) {
        if (!BaiduMapCoverage.contains(point.longitude, point.latitude)) {
            return new LatLng(point.latitude, point.longitude);
        }
        double[] bd = MapUtils.wgs2bd09(point.longitude, point.latitude);
        return new LatLng(bd[1], bd[0]);
    }

    public static Coordinate fromMap(LatLng point, double altitude) {
        return fromMap(point.longitude, point.latitude, altitude);
    }

    private static Coordinate fromMap(double longitude, double latitude, double altitude) {
        Coordinate raw = new Coordinate(longitude, latitude, altitude);
        if (BaiduMapCoverage.mayContainMapPoint(longitude, latitude)) {
            Coordinate bd = fromBaidu(longitude, latitude, altitude);
            if (BaiduMapCoverage.contains(bd.longitude, bd.latitude)) return bd;
        }
        return raw;
    }

    public static Coordinate fromBaidu(double longitude, double latitude, double altitude) {
        double[] wgs = MapUtils.bd2wgs(longitude, latitude);
        return new Coordinate(wgs[0], wgs[1], altitude);
    }

    public static Coordinate fromLocation(double longitude, double latitude, String coordinateType,
                                          int locationWhere, double altitude) {
        Coordinate raw = new Coordinate(longitude, latitude, altitude);
        String type = coordinateType == null ? "" : coordinateType.trim().toLowerCase(Locale.ROOT);
        switch (type) {
            case BDLocation.BDLOCATION_COOR_TYPE_WGS84:
                return raw;
            case BDLocation.BDLOCATION_COOR_TYPE_GCJ02:
                double[] wgs = MapUtils.gcj02ToWgs84(longitude, latitude);
                return new Coordinate(wgs[0], wgs[1], altitude);
            case BDLocation.BDLOCATION_COOR_TYPE_BD09LL:
            case "bd09ll":
                return fromBaidu(longitude, latitude, altitude);
            case "":
                if (locationWhere == BDLocation.LOCATION_WHERE_OUT_CN) {
                    return raw;
                }
                if (locationWhere == BDLocation.LOCATION_WHERE_IN_CN) {
                    return fromBaidu(longitude, latitude, altitude);
                }
                return fromMap(longitude, latitude, altitude);
            default:
                throw new IllegalArgumentException("不支持的定位坐标系");
        }
    }

    public static Coordinate fromStored(String wgsLongitude, String wgsLatitude,
                                        String mapLongitude, String mapLatitude, double altitude) {
        if (hasValue(wgsLongitude) && hasValue(wgsLatitude)) {
            try {
                return new Coordinate(Double.parseDouble(wgsLongitude), Double.parseDouble(wgsLatitude), altitude);
            } catch (IllegalArgumentException ignored) {
                // Older or incomplete rows may only contain a valid map position.
            }
        }
        if (!hasValue(mapLongitude) || !hasValue(mapLatitude)) {
            throw new IllegalArgumentException("历史坐标无效");
        }
        return fromMap(Double.parseDouble(mapLongitude), Double.parseDouble(mapLatitude), altitude);
    }

    public static String formatInput(double value) {
        return BigDecimal.valueOf(value).toPlainString();
    }

    private static boolean hasValue(String value) {
        return value != null && !value.trim().isEmpty();
    }
}
