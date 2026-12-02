package com.chuansuo.app;

import com.baidu.location.BDLocation;
import com.baidu.mapapi.model.LatLng;
import com.chuansuo.model.Coordinate;
import com.chuansuo.utils.MapCoordinates;
import com.chuansuo.utils.MapUtils;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public class MapCoordinatesTest {
    @Test public void domesticMapPointsUseBaiduCoordinates() {
        assertBaiduProjection(new Coordinate(116.397, 39.908, 0));
        assertBaiduProjection(new Coordinate(121.4737, 31.2304, 0));
        assertBaiduProjection(new Coordinate(114.1694, 22.3193, 0));
        assertBaiduProjection(new Coordinate(113.5439, 22.1987, 0));
        assertBaiduProjection(new Coordinate(121.5654, 25.0330, 0));
    }

    @Test public void overseasMapPointsAreNotShiftedEvenInsideTheBoundingBox() {
        assertWgsProjection(new Coordinate(126.9780, 37.5665, 0)); // Seoul
        assertWgsProjection(new Coordinate(105.8342, 21.0278, 0)); // Hanoi
        assertWgsProjection(new Coordinate(85.3240, 27.7172, 0)); // Kathmandu
        assertWgsProjection(new Coordinate(139.6917, 35.6895, 0)); // Tokyo
        assertWgsProjection(new Coordinate(-74.006, 40.7128, 0)); // New York
        assertWgsProjection(new Coordinate(180, 85, 0));
    }

    @Test public void taggedWgs84LocationIsPreservedRegardlessOfTheRegion() {
        double longitude = 116.397123456789;
        double latitude = 39.908987654321;
        Coordinate point = MapCoordinates.fromLocation(longitude, latitude, "wgs84",
                BDLocation.LOCATION_WHERE_IN_CN, 24.5);
        assertEquals(longitude, point.longitude, 0);
        assertEquals(latitude, point.latitude, 0);
        assertEquals(24.5, point.altitude, 0);
    }

    @Test public void acceptsBothBaiduLocationSdkLongitudeLatitudeTags() {
        Coordinate expected = new Coordinate(121.4737, 31.2304, 0);
        double[] bd = MapUtils.wgs2bd09(expected.longitude, expected.latitude);
        for (String type : new String[]{"bd09", "bd09ll", null}) {
            Coordinate point = MapCoordinates.fromLocation(bd[0], bd[1], type,
                    BDLocation.LOCATION_WHERE_IN_CN, 7);
            assertTrue(expected.distanceTo(point) < 0.01);
            assertEquals(7, point.altitude, 0);
        }
    }

    @Test public void historyUsesFullStoredWgs84WithMapOnlyFallback() {
        Coordinate stored = MapCoordinates.fromStored("116.397123456789", "39.908987654321",
                "117.2", "38.7", 55);
        assertEquals(116.397123456789, stored.longitude, 0);
        assertEquals(39.908987654321, stored.latitude, 0);

        LatLng map = MapCoordinates.toMap(stored);
        Coordinate legacy = MapCoordinates.fromStored("", null, Double.toString(map.longitude),
                Double.toString(map.latitude), 55);
        assertTrue(stored.distanceTo(legacy) < 0.01);
    }

    @Test public void formatsSmallCoordinatesForDecimalOnlyInputWithoutRounding() {
        double number = -1.23456789e-11;
        String formatted = MapCoordinates.formatInput(number);
        assertEquals("-0.0000000000123456789", formatted);
        assertEquals(number, Double.parseDouble(formatted), 0);
    }

    @Test public void rejectsInvalidRawCoordinatesBeforeTheMapSdkCanNormalizeThem() {
        assertThrows(IllegalArgumentException.class, () -> MapCoordinates.fromStored("", "",
                "NaN", "40", 55));
        assertThrows(IllegalArgumentException.class, () -> MapCoordinates.fromLocation(
                0, Double.POSITIVE_INFINITY, null, BDLocation.LOCATION_WHERE_UNKNOW, 0));
    }

    private static void assertBaiduProjection(Coordinate point) {
        LatLng map = MapCoordinates.toMap(point);
        double[] expected = MapUtils.wgs2bd09(point.longitude, point.latitude);
        assertEquals(expected[0], map.longitude, 1e-10);
        assertEquals(expected[1], map.latitude, 1e-10);
        assertTrue(point.distanceTo(MapCoordinates.fromMap(map, point.altitude)) < 0.01);
    }

    private static void assertWgsProjection(Coordinate point) {
        LatLng map = MapCoordinates.toMap(point);
        assertEquals(point.longitude, map.longitude, 1e-10);
        assertEquals(point.latitude, map.latitude, 1e-10);
        assertTrue(point.distanceTo(MapCoordinates.fromMap(map, point.altitude)) < 0.01);
    }
}
