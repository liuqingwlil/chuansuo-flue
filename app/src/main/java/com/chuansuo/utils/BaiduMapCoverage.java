package com.chuansuo.utils;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.StringTokenizer;

/** Offline land coverage for interpreting SDK map points that carry no coordinate-system tag. */
final class BaiduMapCoverage {
    private BaiduMapCoverage() {}

    static boolean contains(double longitude, double latitude) {
        if (!mayContainMapPoint(longitude, latitude)) return false;
        for (Ring ring : Boundary.RINGS) {
            if (ring.contains(longitude, latitude)) return true;
        }
        return false;
    }

    static boolean mayContainMapPoint(double longitude, double latitude) {
        // Broad numerical guard with room for the map offset. Individual rings decide coverage.
        return longitude >= 72 && longitude <= 136 && latitude >= 3 && latitude <= 54;
    }

    private static final class Boundary {
        private static final List<Ring> RINGS = readRings();

        private static List<Ring> readRings() {
            InputStream stream = BaiduMapCoverage.class.getResourceAsStream("/com/chuansuo/utils/baidu_map_coverage.txt");
            if (stream == null) throw new IllegalStateException("缺少地图坐标转换区域数据");
            List<Ring> rings = new ArrayList<>();
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(stream, StandardCharsets.US_ASCII))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    if (!line.isEmpty() && line.charAt(0) != '#') rings.add(new Ring(line));
                }
            } catch (IOException e) {
                throw new IllegalStateException("无法读取地图坐标转换区域数据", e);
            }
            return rings;
        }
    }

    private static final class Ring {
        private final double[] longitudes;
        private final double[] latitudes;
        private final double west;
        private final double east;
        private final double south;
        private final double north;

        private Ring(String line) {
            StringTokenizer fields = new StringTokenizer(line);
            longitudes = new double[fields.countTokens()];
            latitudes = new double[longitudes.length];
            double minimumLng = Double.POSITIVE_INFINITY;
            double maximumLng = Double.NEGATIVE_INFINITY;
            double minimumLat = Double.POSITIVE_INFINITY;
            double maximumLat = Double.NEGATIVE_INFINITY;
            for (int point = 0; point < longitudes.length; point++) {
                String field = fields.nextToken();
                int comma = field.indexOf(',');
                double lng = Double.parseDouble(field.substring(0, comma));
                double lat = Double.parseDouble(field.substring(comma + 1));
                longitudes[point] = lng;
                latitudes[point] = lat;
                minimumLng = Math.min(minimumLng, lng);
                maximumLng = Math.max(maximumLng, lng);
                minimumLat = Math.min(minimumLat, lat);
                maximumLat = Math.max(maximumLat, lat);
            }
            west = minimumLng;
            east = maximumLng;
            south = minimumLat;
            north = maximumLat;
        }

        private boolean contains(double longitude, double latitude) {
            if (longitude < west || longitude > east || latitude < south || latitude > north) return false;
            boolean inside = false;
            for (int current = 0, previous = longitudes.length - 1;
                 current < longitudes.length; previous = current++) {
                double startLat = latitudes[previous];
                double endLat = latitudes[current];
                if ((startLat > latitude) == (endLat > latitude)) continue;
                double startLng = longitudes[previous];
                double endLng = longitudes[current];
                double crossing = startLng + (latitude - startLat) * (endLng - startLng) / (endLat - startLat);
                if (longitude < crossing) inside = !inside;
            }
            return inside;
        }
    }
}
