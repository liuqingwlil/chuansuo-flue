package com.chuansuo.root;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import android.app.Application;
import android.provider.Settings;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28, application = Application.class)
public class RootDeveloperSettingsTest {
    @Test public void readsTheSystemValueIncludingAnAbsentSetting() throws Exception {
        Application context = RuntimeEnvironment.getApplication();
        RootDeveloperSettings settings = new RootDeveloperSettings(context);
        for (String value : Arrays.asList(null, "0", "1")) {
            Settings.Global.putString(context.getContentResolver(),
                    Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, value);
            assertEquals(value, settings.read());
        }
    }

    @Test public void writesOnlyTheRequestedDeveloperOption() throws Exception {
        List<String> commands = new ArrayList<>();
        for (String value : Arrays.asList("0", "1", null)) {
            FakeProcess process = new FakeProcess(0, value == null ? "Deleted 1 rows\n" : "");
            backend(command -> {
                commands.add(command);
                return process;
            }).write(value);
            assertTrue(process.inputClosed);
            assertTrue(process.outputClosed);
            assertTrue(process.errorsClosed);
            assertFalse(process.destroyed);
        }
        assertEquals(Arrays.asList(
                "exec /system/bin/settings put global development_settings_enabled 0",
                "exec /system/bin/settings put global development_settings_enabled 1",
                "exec /system/bin/settings delete global development_settings_enabled"), commands);
    }

    @Test public void invalidValuesNeverStartACommand() {
        for (String value : new String[]{"", "2", "-1", "01", "1\n", "0; id", "$(id)"}) {
            assertThrows(IOException.class, () -> backend(command -> {
                throw new AssertionError("Unexpected Root invocation");
            }).write(value));
        }
    }

    @Test public void deniedOrMissingRootIsReportedAsFailure() {
        FakeProcess process = new FakeProcess(1, "permission denied");
        assertThrows(IOException.class, () -> backend(command -> process).write("0"));
        assertTrue(process.inputClosed);
        assertTrue(process.outputClosed);
        assertTrue(process.errorsClosed);
        assertThrows(IOException.class, () -> backend(command -> {
            throw new IOException("su missing");
        }).write("0"));
        assertThrows(IOException.class, () -> backend(command -> {
            throw new SecurityException("su blocked");
        }).write("0"));
    }

    @Test public void timeoutBlocksReadsAndWritesUntilTheCommandActuallyExits() throws Exception {
        FakeProcess process = new FakeProcess(0, "");
        process.timeout = true;
        List<String> commands = new ArrayList<>();
        RootDeveloperSettings settings = backend(command -> {
            commands.add(command);
            return commands.size() == 1 ? process : new FakeProcess(0, "");
        });
        assertThrows(IOException.class, () -> settings.write("0"));
        assertFalse(process.destroyed);
        assertTrue(process.inputClosed);
        assertFalse(process.outputClosed);
        assertFalse(process.errorsClosed);
        assertThrows(IOException.class, settings::read);
        assertThrows(IOException.class, () -> settings.write("1"));
        assertEquals(1, commands.size());
        process.complete();
        settings.read();
        assertTrue(process.outputClosed);
        assertTrue(process.errorsClosed);
        settings.write("1");
        assertEquals(Arrays.asList(
                "exec /system/bin/settings put global development_settings_enabled 0",
                "exec /system/bin/settings put global development_settings_enabled 1"), commands);
    }

    @Test public void cancellationPreservesInterruptAndRetainsPendingCommand() throws Exception {
        FakeProcess process = new FakeProcess(0, "");
        process.interrupt = true;
        RootDeveloperSettings settings = backend(command -> process);
        try {
            assertThrows(IOException.class, () -> settings.write("0"));
            assertTrue(Thread.currentThread().isInterrupted());
            assertFalse(process.destroyed);
            assertTrue(process.inputClosed);
            assertFalse(process.outputClosed);
            assertFalse(process.errorsClosed);
            assertThrows(IOException.class, settings::read);
            assertThrows(IOException.class, () -> backend(command -> {
                throw new AssertionError("Interrupted thread started a new command");
            }).write("1"));
        } finally {
            Thread.interrupted();
        }
        assertThrows(IOException.class, settings::read);
        assertThrows(IOException.class, () -> settings.write("1"));
        process.complete();
        settings.read();
        assertTrue(process.outputClosed);
        assertTrue(process.errorsClosed);
    }

    @Test public void excessiveOutputIsRejectedWithoutUnboundedRead() {
        FakeProcess process = new FakeProcess(0, new String(new char[4097]).replace('\0', 'x'));
        assertThrows(IOException.class, () -> backend(command -> process).write("0"));
        assertEquals(0, process.bytesRead);
        assertTrue(process.outputClosed);
    }

    @Test public void successfulCommandDoesNotWaitForInheritedPipeToClose() throws Exception {
        FakeProcess process = new FakeProcess(0, "Deleted 1 rows\n");
        backend(command -> process).write(null);
        assertEquals("Deleted 1 rows\n".length(), process.bytesRead);
    }

    @Test public void pendingCommandPreservesJournalUntilItsLateWriteCanBeRestored() throws Exception {
        Application context = RuntimeEnvironment.getApplication();
        Settings.Global.putString(context.getContentResolver(), Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, "1");
        FakeProcess delayed = new FakeProcess(0, "");
        delayed.timeout = true;
        List<String> commands = new ArrayList<>();
        RootDeveloperSettings backend = backend(command -> {
            commands.add(command);
            if (commands.size() == 1) return delayed;
            assertEquals("exec /system/bin/settings put global development_settings_enabled 1", command);
            Settings.Global.putString(context.getContentResolver(), Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, "1");
            return new FakeProcess(0, "");
        });
        MemoryJournal journal = new MemoryJournal();
        DeveloperOptionsSession session = new DeveloperOptionsSession(new DeveloperOptionsSession.SettingsAccess() {
            @Override public String read() throws IOException { return backend.read(); }
            @Override public void write(String value) throws IOException { backend.write(value); }
        }, journal);

        assertThrows(IOException.class, () -> session.prepare(true));
        // 系统值仍为原来的 1，也不能认为已经恢复并清除记录。
        assertEquals("1", Settings.Global.getString(context.getContentResolver(), Settings.Global.DEVELOPMENT_SETTINGS_ENABLED));
        assertThrows(IOException.class, session::restore);
        assertEquals("1", journal.value);
        assertEquals(1, commands.size());
        assertFalse(delayed.destroyed);

        Settings.Global.putString(context.getContentResolver(), Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, "0");
        delayed.complete();
        session.restore();
        assertEquals("1", backend.read());
        assertNull(journal.value);
        assertEquals(2, commands.size());
        assertTrue(delayed.outputClosed);
        assertTrue(delayed.errorsClosed);
    }

    private RootDeveloperSettings backend(RootDeveloperSettings.Starter starter) {
        return new RootDeveloperSettings(RuntimeEnvironment.getApplication(), starter);
    }

    private static final class MemoryJournal implements DeveloperOptionsSession.Journal {
        String value;
        @Override public String load() { return value; }
        @Override public void save(String value) { this.value = value; }
        @Override public void clear() { value = null; }
    }

    private static final class FakeProcess extends Process {
        final int exit;
        final InputStream output;
        boolean timeout;
        boolean interrupt;
        boolean destroyed;
        boolean inputClosed;
        boolean outputClosed;
        boolean errorsClosed;
        boolean completed;
        int bytesRead;

        FakeProcess(int exit, String text) {
            this.exit = exit;
            output = new ByteArrayInputStream(text.getBytes(StandardCharsets.US_ASCII)) {
                @Override public synchronized int read(byte[] bytes, int offset, int length) {
                    if (available() == 0 && length > 0) {
                        throw new AssertionError("Waiting for pipe EOF");
                    }
                    int read = super.read(bytes, offset, length);
                    if (read > 0) bytesRead += read;
                    return read;
                }

                @Override public void close() { outputClosed = true; }
            };
        }

        @Override public boolean waitFor(long timeout, TimeUnit unit) throws InterruptedException {
            assertEquals(20, unit.toSeconds(timeout));
            if (interrupt) throw new InterruptedException();
            return !this.timeout;
        }

        @Override public int waitFor() { throw new AssertionError("Unbounded wait"); }
        void complete() { completed = true; }
        @Override public boolean isAlive() { return !destroyed && !completed && (timeout || interrupt); }
        @Override public void destroy() { destroyed = true; }
        @Override public int exitValue() { return exit; }
        @Override public InputStream getInputStream() { return output; }
        @Override public InputStream getErrorStream() {
            return new ByteArrayInputStream(new byte[0]) {
                @Override public void close() { errorsClosed = true; }
            };
        }
        @Override public OutputStream getOutputStream() {
            return new ByteArrayOutputStream() {
                @Override public void close() { inputClosed = true; }
            };
        }
    }
}
