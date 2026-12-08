package com.chuansuo.app;

import android.app.Application;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;

import com.chuansuo.database.DataBaseHistoryLocation;
import com.elvishew.xlog.LogLevel;
import com.elvishew.xlog.XLog;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28, application = Application.class)
public class HistoryLocationDatabaseTest {
    private static final String DEFAULT_NAME = "地图位置";
    private SQLiteDatabase database;

    @Before public void setUp() {
        XLog.init(LogLevel.NONE);
        database = SQLiteDatabase.create(null);
        try (DataBaseHistoryLocation helper = new DataBaseHistoryLocation(RuntimeEnvironment.getApplication())) {
            helper.onCreate(database);
        }
    }

    @After public void tearDown() {
        database.close();
    }

    @Test public void addressFillsAnUnchangedPlaceholderOnce() {
        long rowId = DataBaseHistoryLocation.saveHistoryLocation(database, location(DEFAULT_NAME));

        assertTrue(DataBaseHistoryLocation.fillHistoryLocationName(database, rowId, DEFAULT_NAME, "附近道路"));
        assertFalse(DataBaseHistoryLocation.fillHistoryLocationName(database, rowId, DEFAULT_NAME, "稍后返回的地址"));
        assertEquals("附近道路", nameOf(rowId));
    }

    @Test public void addressDoesNotOverwriteAManualRename() {
        long rowId = DataBaseHistoryLocation.saveHistoryLocation(database, location(DEFAULT_NAME));
        DataBaseHistoryLocation.updateHistoryLocation(database, Long.toString(rowId), "自定义名称");

        assertFalse(DataBaseHistoryLocation.fillHistoryLocationName(database, rowId, DEFAULT_NAME, "迟到的地址"));
        assertEquals("自定义名称", nameOf(rowId));
    }

    @Test public void addressDoesNotFollowSameCoordinatesToAReplacementRecord() {
        long original = DataBaseHistoryLocation.saveHistoryLocation(database, location(DEFAULT_NAME));
        long replacement = DataBaseHistoryLocation.saveHistoryLocation(database, location(DEFAULT_NAME));

        assertTrue(original > 0 && replacement > 0);
        assertNotEquals(original, replacement);
        assertFalse(DataBaseHistoryLocation.fillHistoryLocationName(database, original, DEFAULT_NAME, "原记录的地址"));
        assertEquals(DEFAULT_NAME, nameOf(replacement));
    }

    @Test public void failedSameCoordinateInsertKeepsTheExistingRecord() {
        long original = DataBaseHistoryLocation.saveHistoryLocation(database, location("原名称"));
        ContentValues invalid = location(DEFAULT_NAME);
        invalid.remove(DataBaseHistoryLocation.DB_COLUMN_LATITUDE_CUSTOM);

        assertEquals(-1, DataBaseHistoryLocation.saveHistoryLocation(database, invalid));
        assertEquals("原名称", nameOf(original));
    }

    private String nameOf(long rowId) {
        try (Cursor row = database.query(DataBaseHistoryLocation.TABLE_NAME,
                new String[]{DataBaseHistoryLocation.DB_COLUMN_LOCATION}, DataBaseHistoryLocation.DB_COLUMN_ID + " = ?",
                new String[]{Long.toString(rowId)}, null, null, null)) {
            assertTrue(row.moveToFirst());
            return row.getString(0);
        }
    }

    private static ContentValues location(String name) {
        ContentValues values = new ContentValues();
        values.put(DataBaseHistoryLocation.DB_COLUMN_LOCATION, name);
        values.put(DataBaseHistoryLocation.DB_COLUMN_LONGITUDE_WGS84, "116.397");
        values.put(DataBaseHistoryLocation.DB_COLUMN_LATITUDE_WGS84, "39.908");
        values.put(DataBaseHistoryLocation.DB_COLUMN_TIMESTAMP, 1800000000L);
        values.put(DataBaseHistoryLocation.DB_COLUMN_LONGITUDE_CUSTOM, "116.409");
        values.put(DataBaseHistoryLocation.DB_COLUMN_LATITUDE_CUSTOM, "39.916");
        return values;
    }
}
