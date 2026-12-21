package com.chuansuo.root;

import org.junit.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.*;

public class DeveloperOptionsSessionTest {
    @Test public void normalModeDoesNotReadOrWriteSystemSettings() throws Exception {
        Fixture fixture = new Fixture("1");
        fixture.session.prepare(false);
        fixture.session.prepare(false);
        fixture.session.restore();

        assertEquals(0, fixture.settings.reads);
        assertTrue(fixture.settings.writes.isEmpty());
        assertEquals(0, fixture.journal.saves);
        assertNull(fixture.journal.saved);
    }

    @Test public void enabledStateIsSavedBeforeClosingAndRestoredOnStop() throws Exception {
        Fixture fixture = new Fixture("1");
        fixture.session.prepare(true);

        assertEquals("0", fixture.settings.value);
        assertEquals("1", fixture.journal.saved);
        assertTrue(fixture.events.indexOf("save:1") < fixture.events.indexOf("write:0"));

        fixture.session.restore();
        assertEquals("1", fixture.settings.value);
        assertNull(fixture.journal.saved);
        assertEquals(Arrays.asList("0", "1"), fixture.settings.writes);
    }

    @Test public void initiallyDisabledStateRemainsDisabledWithoutUnnecessaryWrites() throws Exception {
        Fixture fixture = new Fixture("0");
        fixture.session.prepare(true);
        fixture.session.restore();

        assertEquals("0", fixture.settings.value);
        assertTrue(fixture.settings.writes.isEmpty());
        assertNull(fixture.journal.saved);
    }

    @Test public void absentSettingIsRemovedAgainAfterStopping() throws Exception {
        Fixture fixture = new Fixture(null);
        fixture.session.prepare(true);
        assertEquals("0", fixture.settings.value);
        assertNotNull(fixture.journal.saved);

        fixture.session.restore();
        assertNull(fixture.settings.value);
        assertNull(fixture.journal.saved);
        assertEquals(Arrays.asList("0", null), fixture.settings.writes);
    }

    @Test public void changingSimulationTargetsDoesNotReplaceTheOriginalState() throws Exception {
        Fixture fixture = new Fixture("1");
        fixture.session.prepare(true);
        fixture.session.prepare(true);
        fixture.session.prepare(true);

        assertEquals(1, fixture.journal.saves);
        assertEquals("1", fixture.journal.saved);
        assertEquals(Arrays.asList("0"), fixture.settings.writes);

        fixture.session.restore();
        assertEquals("1", fixture.settings.value);
    }

    @Test public void failedBackupPreventsSystemMutationAndCanBeRetried() throws Exception {
        Fixture fixture = new Fixture("1");
        fixture.journal.failSave = true;
        assertThrows(IOException.class, () -> fixture.session.prepare(true));
        assertEquals("1", fixture.settings.value);
        assertTrue(fixture.settings.writes.isEmpty());
        assertNull(fixture.journal.saved);

        fixture.journal.failSave = false;
        fixture.session.prepare(true);
        fixture.session.restore();
        assertEquals("1", fixture.settings.value);
    }

    @Test public void unexpectedOriginalValueIsNeverOverwritten() {
        Fixture fixture = new Fixture("invalid");
        assertThrows(IOException.class, () -> fixture.session.prepare(true));

        assertTrue(fixture.settings.writes.isEmpty());
        assertEquals(0, fixture.journal.saves);
        assertNull(fixture.journal.saved);
    }

    @Test public void failedReadbackKeepsTheBackupUntilCleanupSucceeds() throws Exception {
        Fixture fixture = new Fixture("1");
        fixture.settings.ignoreNextWrite = true;
        assertThrows(IOException.class, () -> fixture.session.prepare(true));

        assertEquals("1", fixture.settings.value);
        assertEquals("1", fixture.journal.saved);
        fixture.session.restore();
        assertEquals("1", fixture.settings.value);
        assertNull(fixture.journal.saved);
    }

    @Test public void writeFailureKeepsTheBackupWhetherOrNotTheWriteTookEffect() throws Exception {
        for (boolean changedBeforeFailure : new boolean[]{false, true}) {
            Fixture fixture = new Fixture("1");
            fixture.settings.failNextWrite = true;
            fixture.settings.changeBeforeFailure = changedBeforeFailure;
            assertThrows(IOException.class, () -> fixture.session.prepare(true));

            assertEquals(changedBeforeFailure ? "0" : "1", fixture.settings.value);
            assertEquals("1", fixture.journal.saved);
            fixture.session.restore();
            assertEquals("1", fixture.settings.value);
            assertNull(fixture.journal.saved);
        }
    }

    @Test public void failedRestoreRetainsTheOriginalValueForRetry() throws Exception {
        Fixture fixture = new Fixture("1");
        fixture.session.prepare(true);
        fixture.settings.failNextWrite = true;

        assertThrows(IOException.class, fixture.session::restore);
        assertEquals("0", fixture.settings.value);
        assertEquals("1", fixture.journal.saved);

        fixture.session.restore();
        assertEquals("1", fixture.settings.value);
        assertNull(fixture.journal.saved);
    }

    @Test public void failedJournalRemovalCanBeRetriedWithoutChangingRestoredSettings() throws Exception {
        Fixture fixture = new Fixture("1");
        fixture.session.prepare(true);
        fixture.journal.failClear = true;

        assertThrows(IOException.class, fixture.session::restore);
        assertEquals("1", fixture.settings.value);
        assertEquals("1", fixture.journal.saved);

        fixture.journal.failClear = false;
        fixture.session.restore();
        assertNull(fixture.journal.saved);
        assertEquals(Arrays.asList("0", "1"), fixture.settings.writes);
    }

    @Test public void recreatedSessionRestoresThePreviousBackupBeforeStartingAgain() throws Exception {
        Fixture fixture = new Fixture("1");
        fixture.session.prepare(true);
        DeveloperOptionsSession recreated = new DeveloperOptionsSession(fixture.settings, fixture.journal);

        recreated.prepare(true);
        assertEquals(Arrays.asList("0", "1", "0"), fixture.settings.writes);
        assertEquals("1", fixture.journal.saved);
        assertEquals(2, fixture.journal.saves);

        recreated.restore();
        assertEquals("1", fixture.settings.value);
        assertNull(fixture.journal.saved);
    }

    @Test public void normalModeStillRecoversAnUnfinishedRootSession() throws Exception {
        Fixture fixture = new Fixture("1");
        fixture.session.prepare(true);
        DeveloperOptionsSession recreated = new DeveloperOptionsSession(fixture.settings, fixture.journal);

        recreated.prepare(false);
        assertEquals("1", fixture.settings.value);
        assertNull(fixture.journal.saved);
        assertEquals(1, fixture.journal.saves);

        int readsAfterRecovery = fixture.settings.reads;
        recreated.prepare(false);
        assertEquals(readsAfterRecovery, fixture.settings.reads);
    }

    @Test public void unfinishedRecoveryMustSucceedBeforeANewSessionCanStart() throws Exception {
        Fixture fixture = new Fixture("1");
        fixture.session.prepare(true);
        DeveloperOptionsSession recreated = new DeveloperOptionsSession(fixture.settings, fixture.journal);
        fixture.settings.failNextWrite = true;

        assertThrows(IOException.class, () -> recreated.prepare(true));
        assertEquals("1", fixture.journal.saved);
        assertEquals(1, fixture.journal.saves);
        assertEquals("0", fixture.settings.value);

        recreated.prepare(true);
        recreated.restore();
        assertEquals("1", fixture.settings.value);
        assertNull(fixture.journal.saved);
    }

    @Test public void corruptBackupIsRetainedWithoutWritingAnUnexpectedSetting() {
        Fixture fixture = new Fixture("0");
        fixture.journal.saved = "invalid";

        assertThrows(IOException.class, fixture.session::restore);
        assertThrows(IOException.class, () -> fixture.session.prepare(true));
        assertTrue(fixture.settings.writes.isEmpty());
        assertEquals("invalid", fixture.journal.saved);
        assertEquals(0, fixture.journal.saves);
    }

    private static final class Fixture {
        final List<String> events = new ArrayList<>();
        final FakeSettings settings;
        final FakeJournal journal = new FakeJournal(events);
        final DeveloperOptionsSession session;

        Fixture(String original) {
            settings = new FakeSettings(original, events);
            session = new DeveloperOptionsSession(settings, journal);
        }
    }

    private static final class FakeSettings implements DeveloperOptionsSession.SettingsAccess {
        final List<String> events;
        final List<String> writes = new ArrayList<>();
        String value;
        int reads;
        boolean ignoreNextWrite;
        boolean failNextWrite;
        boolean changeBeforeFailure;

        FakeSettings(String value, List<String> events) {
            this.value = value;
            this.events = events;
        }

        @Override public String read() {
            reads++;
            return value;
        }

        @Override public void write(String requested) throws IOException {
            events.add("write:" + requested);
            writes.add(requested);
            if (failNextWrite) {
                failNextWrite = false;
                if (changeBeforeFailure) value = requested;
                throw new IOException("Root write failed");
            }
            if (ignoreNextWrite) {
                ignoreNextWrite = false;
                return;
            }
            value = requested;
        }
    }

    private static final class FakeJournal implements DeveloperOptionsSession.Journal {
        final List<String> events;
        String saved;
        int saves;
        boolean failSave;
        boolean failClear;

        FakeJournal(List<String> events) { this.events = events; }

        @Override public String load() { return saved; }

        @Override public void save(String value) throws IOException {
            if (failSave) throw new IOException("Backup unavailable");
            events.add("save:" + value);
            saves++;
            saved = value;
        }

        @Override public void clear() throws IOException {
            if (failClear) throw new IOException("Backup cannot be removed");
            saved = null;
        }
    }
}
