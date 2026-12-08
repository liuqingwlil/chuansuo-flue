package com.chuansuo.app;

import android.app.Application;
import android.content.Intent;
import android.os.Bundle;
import android.os.Looper;
import android.os.Parcel;
import android.widget.EditText;
import android.widget.ListView;
import androidx.appcompat.app.AlertDialog;
import com.chuansuo.database.LibraryRepository;
import com.chuansuo.model.Coordinate;
import com.chuansuo.model.LibraryItem;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowDialog;
import java.util.ArrayList;
import java.util.List;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28, application = Application.class)
public class RouteEditorTest {
    public static class EditorWithoutNativeMap extends RouteActivity {
        @Override protected boolean shouldShowMap() { return false; }
    }
    @Before public void before() {
        RuntimeEnvironment.getApplication().deleteDatabase("Library.db");
        androidx.preference.PreferenceManager.getDefaultSharedPreferences(RuntimeEnvironment.getApplication())
                .edit().putString("setting_map_key", "configured-key-for-editor-test").commit();
    }
    @Test public void coordinateEditorSavesPlaceToRepository() {
        double longitude = -1.23456789e-11;
        double latitude = 39.908987654321;
        Intent intent = RouteActivity.newPlace(RuntimeEnvironment.getApplication(), "原地点", longitude, latitude, 55);
        try (ActivityController<EditorWithoutNativeMap> c = Robolectric.buildActivity(EditorWithoutNativeMap.class, intent).setup()) {
            RouteActivity a = c.get(); ((EditText) a.findViewById(R.id.route_name)).setText("测试收藏");
            a.findViewById(R.id.route_save).performClick();
            try (LibraryRepository db = new LibraryRepository(a)) {
                LibraryItem saved = db.list(false, -1, "").get(0);
                assertEquals("测试收藏", saved.name);
                assertEquals(longitude, saved.points.get(0).longitude, 0);
                assertEquals(latitude, saved.points.get(0).latitude, 0);
            }
        }
    }
    @Test public void invalidCoordinateDoesNotCloseInputDialogOrAddNode() {
        try (ActivityController<EditorWithoutNativeMap> c = Robolectric.buildActivity(EditorWithoutNativeMap.class).setup()) {
            RouteActivity a = c.get(); a.findViewById(R.id.route_add_point).performClick();
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            AlertDialog dialog = (AlertDialog) ShadowDialog.getLatestDialog();
            ((EditText) dialog.findViewById(R.id.point_latitude)).setText("91"); dialog.getButton(-1).performClick();
            assertTrue(dialog.isShowing());
            assertEquals(0, ((android.widget.ListView) a.findViewById(R.id.route_points)).getCount());
            ((EditText) dialog.findViewById(R.id.point_latitude)).setText("39"); dialog.getButton(-1).performClick();
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            assertFalse(dialog.isShowing());
            assertEquals(1, ((android.widget.ListView) a.findViewById(R.id.route_points)).getCount());
        }
    }
    @Test public void draftSurvivesActivityRecreation() {
        Intent intent = RouteActivity.newPlace(RuntimeEnvironment.getApplication(), "地点", 116, 39, 55);
        Bundle saved = new Bundle();
        try (ActivityController<EditorWithoutNativeMap> c = Robolectric.buildActivity(EditorWithoutNativeMap.class, intent).setup()) {
            ((EditText) c.get().findViewById(R.id.route_name)).setText("未保存草稿"); c.saveInstanceState(saved);
        }
        try (ActivityController<EditorWithoutNativeMap> c = Robolectric.buildActivity(EditorWithoutNativeMap.class, intent).setup(saved)) {
            assertEquals("未保存草稿", ((EditText) c.get().findViewById(R.id.route_name)).getText().toString());
        }
    }

    @Test public void maximumSizeRouteRestoresFromSmallParcelledState() {
        LibraryItem route = new LibraryItem("已保存线路", true);
        int pointCount = 10000;
        for (int i = 0; i < pointCount; i++) {
            route.points.add(new Coordinate(116.0 + i * 0.00003, 39.9 + i % 7 * 0.00001, 50 + i % 8,
                    1_700_000_000_000L + i * 1000L, i < pointCount / 2 ? 0 : 1,
                    "路线样本节点 " + i + "，用于检查草稿恢复时保留节点名称和来源元数据"));
        }
        Coordinate originalLast = route.points.get(pointCount - 1);
        Intent intent = openSavedRoute(route);
        Bundle state = new Bundle();
        double editedLongitude = 116.7654321;

        try (ActivityController<EditorWithoutNativeMap> controller = Robolectric.buildActivity(EditorWithoutNativeMap.class, intent).setup()) {
            RouteActivity activity = controller.get();
            ((EditText) activity.findViewById(R.id.route_name)).setText("未保存的长线路");
            ((EditText) activity.findViewById(R.id.route_speed)).setText("101.125");
            selectOption(openPointMenu(activity, pointCount - 1), "编辑坐标");
            AlertDialog pointEditor = latestDialog();
            ((EditText) pointEditor.findViewById(R.id.point_longitude)).setText(Double.toString(editedLongitude));
            pointEditor.getButton(-1).performClick();
            assertFalse(pointEditor.isShowing());
            controller.saveInstanceState(state);
        }

        assertNotNull("Saved state must reference the private draft", state.getString("draftId"));
        assertFalse("The draft JSON must stay out of the Bundle", state.containsKey("draft"));
        Bundle restoredState = roundTripSmallBundle(state);
        try (ActivityController<EditorWithoutNativeMap> controller = Robolectric.buildActivity(EditorWithoutNativeMap.class, intent).setup(restoredState)) {
            RouteActivity activity = controller.get();
            assertEquals("未保存的长线路", ((EditText) activity.findViewById(R.id.route_name)).getText().toString());
            assertEquals("101.125", ((EditText) activity.findViewById(R.id.route_speed)).getText().toString());
            ListView points = activity.findViewById(R.id.route_points);
            assertEquals(pointCount, points.getCount());
            Coordinate last = (Coordinate) points.getAdapter().getItem(pointCount - 1);
            assertEquals(editedLongitude, last.longitude, 0);
            assertEquals(originalLast.latitude, last.latitude, 0);
            assertEquals(originalLast.altitude, last.altitude, 0);
            assertEquals(originalLast.name, last.name);
            assertEquals(originalLast.timeMillis, last.timeMillis);
            assertEquals(originalLast.segment, last.segment);
        }
    }

    @Test public void movingBoundaryNodeUpdatesSegmentWithoutInterleavingRoute() {
        LibraryItem route = new LibraryItem("两段线路", true);
        route.points.add(new Coordinate(116.0, 39.0, 50, 1000L, 0, "甲"));
        route.points.add(new Coordinate(116.001, 39.0, 51, 2000L, 0, "乙"));
        route.points.add(new Coordinate(116.002, 39.0, 52, 3000L, 1, "丙"));
        route.points.add(new Coordinate(116.003, 39.0, 53, 4000L, 1, "丁"));
        Intent intent = openSavedRoute(route);

        try (ActivityController<EditorWithoutNativeMap> controller = Robolectric.buildActivity(EditorWithoutNativeMap.class, intent).setup()) {
            RouteActivity activity = controller.get();
            AlertDialog endOfFirstSegment = openPointMenu(activity, 1);
            List<String> firstOptions = options(endOfFirstSegment);
            assertTrue(firstOptions.contains("上移"));
            assertFalse(firstOptions.contains("下移"));
            assertTrue(firstOptions.contains("移入后一分段"));
            endOfFirstSegment.dismiss();

            AlertDialog startOfSecondSegment = openPointMenu(activity, 2);
            List<String> secondOptions = options(startOfSecondSegment);
            assertFalse(secondOptions.contains("上移"));
            assertTrue(secondOptions.contains("下移"));
            selectOption(startOfSecondSegment, "移入前一分段");
            activity.findViewById(R.id.route_save).performClick();

            try (LibraryRepository repository = new LibraryRepository(activity)) {
                LibraryItem saved = repository.get(route.id);
                assertEquals(4, saved.points.size());
                int[] expectedSegments = {0, 0, 0, 1};
                for (int i = 0; i < saved.points.size(); i++) {
                    Coordinate original = route.points.get(i);
                    Coordinate actual = saved.points.get(i);
                    assertEquals(original.name, actual.name);
                    assertEquals(original.longitude, actual.longitude, 0);
                    assertEquals(original.timeMillis, actual.timeMillis);
                    assertEquals(expectedSegments[i], actual.segment);
                }
                saved.validate();
            }
        }
    }

    private static Intent openSavedRoute(LibraryItem route) {
        Application app = RuntimeEnvironment.getApplication();
        try (LibraryRepository repository = new LibraryRepository(app)) {
            long id = repository.save(route);
            return new Intent(app, RouteActivity.class).putExtra("id", id);
        }
    }

    private static Bundle roundTripSmallBundle(Bundle state) {
        byte[] bytes;
        Parcel outbound = Parcel.obtain();
        try {
            outbound.writeBundle(state);
            assertTrue("Activity state must stay well below Android's Binder limit", outbound.dataSize() < 64 * 1024);
            bytes = outbound.marshall();
        } finally {
            outbound.recycle();
        }

        Parcel inbound = Parcel.obtain();
        try {
            inbound.unmarshall(bytes, 0, bytes.length);
            inbound.setDataPosition(0);
            return inbound.readBundle(RouteEditorTest.class.getClassLoader());
        } finally {
            inbound.recycle();
        }
    }

    private static AlertDialog openPointMenu(RouteActivity activity, int index) {
        ListView points = activity.findViewById(R.id.route_points);
        assertTrue(points.performItemClick(null, index, points.getItemIdAtPosition(index)));
        return latestDialog();
    }

    private static AlertDialog latestDialog() {
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        return (AlertDialog) ShadowDialog.getLatestDialog();
    }

    private static List<String> options(AlertDialog dialog) {
        ListView list = dialog.getListView();
        List<String> choices = new ArrayList<>();
        for (int i = 0; i < list.getCount(); i++) {
            choices.add(list.getAdapter().getItem(i).toString());
        }
        return choices;
    }

    private static void selectOption(AlertDialog dialog, String option) {
        int index = options(dialog).indexOf(option);
        assertTrue("Missing option " + option, index >= 0);
        ListView list = dialog.getListView();
        assertTrue(list.performItemClick(null, index, list.getItemIdAtPosition(index)));
    }
}
