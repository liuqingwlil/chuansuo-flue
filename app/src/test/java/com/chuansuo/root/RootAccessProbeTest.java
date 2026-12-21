package com.chuansuo.root;

import static com.chuansuo.root.RootAccessProbe.Result.DENIED;
import static com.chuansuo.root.RootAccessProbe.Result.ERROR;
import static com.chuansuo.root.RootAccessProbe.Result.GRANTED;
import static com.chuansuo.root.RootAccessProbe.Result.TIMEOUT;
import static com.chuansuo.root.RootAccessProbe.Result.UNAVAILABLE;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;

public class RootAccessProbeTest {
    @Test
    public void requiresSuccessfulExitAndRootUid() {
        for (String uid : new String[]{"0", "0\n", "0\r\n"}) {
            assertEquals(GRANTED, RootAccessProbe.check(() -> new FakeProcess(0, uid)));
        }
        assertEquals(DENIED, RootAccessProbe.check(() -> new FakeProcess(1, "0\n")));
        assertEquals(DENIED, RootAccessProbe.check(() -> new FakeProcess(0, "10001\n")));
    }

    @Test
    public void malformedOrExcessiveOutputNeverGrantsAccess() {
        for (String value : new String[]{"", "00", "root", "0\n1", "0\n\n", "0\u0000", "0\n01234567890"}) {
            assertEquals(ERROR, RootAccessProbe.check(() -> new FakeProcess(0, value)));
        }
    }

    @Test
    public void separatesMissingOrBlockedExecutableFromUserDenial() {
        assertEquals(UNAVAILABLE, RootAccessProbe.check(() -> { throw new IOException(); }));
        assertEquals(UNAVAILABLE, RootAccessProbe.check(() -> { throw new SecurityException(); }));
        assertEquals(DENIED, RootAccessProbe.check(() -> new FakeProcess(1, "")));
    }

    @Test
    public void timedOutProbeIsDestroyed() {
        FakeProcess process = new FakeProcess(0, "0");
        process.timeout = true;
        assertEquals(TIMEOUT, RootAccessProbe.check(() -> process));
        assertTrue(process.destroyed);
    }

    @Test
    public void interruptedProbeIsDestroyedAndWillNotStartAgain() {
        FakeProcess process = new FakeProcess(0, "0");
        process.interrupt = true;
        try {
            assertEquals(ERROR, RootAccessProbe.check(() -> process));
            assertTrue(process.destroyed);
            assertTrue(Thread.currentThread().isInterrupted());
            assertEquals(ERROR, RootAccessProbe.check(() -> { throw new AssertionError(); }));
        } finally {
            Thread.interrupted();
        }
    }

    private static class FakeProcess extends Process {
        final int exit;
        final InputStream output;
        boolean timeout;
        boolean interrupt;
        boolean destroyed;

        FakeProcess(int exit, String output) {
            this.exit = exit;
            this.output = new ByteArrayInputStream(output.getBytes(StandardCharsets.US_ASCII));
        }

        @Override public boolean waitFor(long timeout, TimeUnit unit) throws InterruptedException {
            assertEquals(20, unit.toSeconds(timeout));
            if (interrupt) throw new InterruptedException();
            return !this.timeout;
        }

        @Override public int waitFor() { throw new AssertionError("Unbounded wait"); }
        @Override public boolean isAlive() { return !destroyed && (timeout || interrupt); }
        @Override public void destroy() { destroyed = true; }
        @Override public int exitValue() { return exit; }
        @Override public InputStream getInputStream() { return output; }
        @Override public InputStream getErrorStream() { return new ByteArrayInputStream(new byte[0]); }
        @Override public OutputStream getOutputStream() { return new ByteArrayOutputStream(); }
    }
}
