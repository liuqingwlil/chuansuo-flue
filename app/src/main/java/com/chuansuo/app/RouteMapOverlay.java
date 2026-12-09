package com.chuansuo.app;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;

import com.baidu.mapapi.map.BaiduMap;
import com.baidu.mapapi.map.BitmapDescriptor;
import com.baidu.mapapi.map.BitmapDescriptorFactory;
import com.baidu.mapapi.map.MapStatusUpdateFactory;
import com.baidu.mapapi.map.Marker;
import com.baidu.mapapi.map.MarkerOptions;
import com.baidu.mapapi.map.Polyline;
import com.baidu.mapapi.map.PolylineOptions;
import com.baidu.mapapi.model.LatLng;
import com.baidu.mapapi.model.LatLngBounds;
import com.chuansuo.model.Coordinate;
import com.chuansuo.service.LocationSimulationService.RoutePlayback;
import com.chuansuo.utils.MapCoordinates;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** Draws the published route without changing the map's point selection or device location layer. */
final class RouteMapOverlay {
    private final BaiduMap map;
    private final int routeColor;
    private final int traveledColor;
    private final int padding;
    private final int controlsPadding;
    private final BitmapDescriptor positionIcon;
    private final List<Segment> segments = new ArrayList<>();
    private Marker positionMarker;
    private LatLngBounds bounds;
    private long requestId;
    private int reachedNode = -1;
    private boolean needsFit;

    RouteMapOverlay(Context context, BaiduMap map) {
        this.map = map;
        routeColor = context.getColor(R.color.map_route_remaining);
        traveledColor = context.getColor(R.color.colorPrimary);
        float density = context.getResources().getDisplayMetrics().density;
        padding = Math.round(24 * density);
        controlsPadding = Math.round(66 * density);
        int size = Math.round(20 * density);
        Bitmap bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        float center = size / 2f;
        Canvas canvas = new Canvas(bitmap);
        paint.setColor(context.getColor(R.color.ui_ink));
        canvas.drawCircle(center, center, center, paint);
        paint.setColor(context.getColor(R.color.ui_on_primary));
        canvas.drawCircle(center, center, 8 * density, paint);
        paint.setColor(traveledColor);
        canvas.drawCircle(center, center, 5.5f * density, paint);
        positionIcon = BitmapDescriptorFactory.fromBitmap(bitmap);
        bitmap.recycle();
    }

    void render(RoutePlayback route) {
        if (route == null) {
            clear();
            return;
        }
        LatLng position = MapCoordinates.toMap(route.position);
        if (requestId != route.requestId) {
            clear();
            requestId = route.requestId;
            drawRoute(route.playback.points);
            positionMarker = (Marker) map.addOverlay(new MarkerOptions().position(position)
                    .anchor(.5f, .5f).icon(positionIcon).zIndex(4));
            needsFit = true;
        } else {
            boolean positionChanged = !position.equals(positionMarker.getPosition());
            if (!positionChanged && reachedNode == route.playback.reachedNode) return;
            if (positionChanged) positionMarker.setPosition(position);
        }
        reachedNode = route.playback.reachedNode;
        for (Segment segment : segments) segment.updateTraveled(reachedNode, position);
    }

    void fitIfNeeded(int width, int height) {
        if (!needsFit || width <= padding + controlsPadding || height <= padding * 2) return;
        map.setMapStatus(MapStatusUpdateFactory.newLatLngBounds(bounds, padding, padding, controlsPadding, padding));
        needsFit = false;
    }

    private void drawRoute(List<Coordinate> points) {
        List<LatLng> mapPoints = new ArrayList<>(points.size());
        LatLngBounds.Builder builder = new LatLngBounds.Builder();
        for (Coordinate point : points) {
            LatLng mapPoint = MapCoordinates.toMap(point);
            mapPoints.add(mapPoint);
            builder.include(mapPoint);
        }
        int start = 0;
        for (int i = 1; i < points.size(); i++) {
            if (points.get(i).segment != points.get(i - 1).segment) {
                addSegment(mapPoints, start, i);
                start = i;
            }
        }
        addSegment(mapPoints, start, points.size());
        bounds = builder.build();
    }

    private void addSegment(List<LatLng> points, int start, int end) {
        if (end - start >= 2) segments.add(new Segment(start, points.subList(start, end)));
    }

    private Polyline addLine(List<LatLng> points, int color, int width, int zIndex) {
        return (Polyline) map.addOverlay(new PolylineOptions().points(points).color(color).width(width)
                .lineCapType(PolylineOptions.LineCapType.LineCapRound)
                .lineJoinType(PolylineOptions.LineJoinType.LineJoinRound)
                .isGeodesic(true).clickable(false).zIndex(zIndex));
    }

    private void clear() {
        if (positionMarker != null) positionMarker.remove();
        positionMarker = null;
        for (Segment segment : segments) {
            segment.full.remove();
            if (segment.traveled != null) segment.traveled.remove();
        }
        segments.clear();
        requestId = 0;
        reachedNode = -1;
        bounds = null;
        needsFit = false;
    }

    void destroy() {
        clear();
        positionIcon.recycle();
    }

    private final class Segment {
        final int start;
        final List<LatLng> points;
        final Polyline full;
        Polyline traveled;
        int drawnCount;
        LatLng drawnEnd;

        Segment(int start, List<LatLng> points) {
            this.start = start;
            this.points = points;
            full = addLine(points, routeColor, 8, 1);
        }

        void updateTraveled(int reached, LatLng position) {
            int count = Math.max(0, Math.min(points.size(), reached - start + 1));
            LatLng end = count > 0 && count < points.size() && !position.equals(points.get(count - 1))
                    ? position : null;
            if (count == drawnCount && Objects.equals(end, drawnEnd)) return;
            drawnCount = count;
            drawnEnd = end;
            if (count + (end == null ? 0 : 1) < 2) {
                if (traveled != null) traveled.setVisible(false);
                return;
            }
            List<LatLng> path = points.subList(0, count);
            if (end != null) {
                path = new ArrayList<>(path);
                path.add(end);
            }
            if (traveled == null) traveled = addLine(path, traveledColor, 11, 2);
            else {
                traveled.setPoints(path);
                if (!traveled.isVisible()) traveled.setVisible(true);
            }
        }
    }
}
