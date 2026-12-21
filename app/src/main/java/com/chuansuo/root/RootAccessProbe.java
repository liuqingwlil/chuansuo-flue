package com.chuansuo.root;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;

/** 仅在用户主动申请或复查授权时，从工作线程执行一次只读身份检查。 */
public final class RootAccessProbe {
    public enum Result { GRANTED, DENIED, UNAVAILABLE, TIMEOUT, ERROR }

    private RootAccessProbe() {}

    public static Result check() {
        return check(() -> new ProcessBuilder("su", "-c", "/system/bin/id -u").start());
    }

    interface Starter {
        Process start() throws IOException;
    }

    static Result check(Starter starter) {
        if (Thread.currentThread().isInterrupted()) return Result.ERROR;
        Process process;
        try {
            process = starter.start();
        } catch (IOException | SecurityException unavailable) {
            return Result.UNAVAILABLE;
        }

        try (DataInputStream output = new DataInputStream(process.getInputStream());
             InputStream errors = process.getErrorStream()) {
            process.getOutputStream().close();
            if (!process.waitFor(20, TimeUnit.SECONDS)) return Result.TIMEOUT;
            if (process.exitValue() != 0) return Result.DENIED;

            // 进程结束后只取已就绪的数据，避免等待其他进程继承的管道关闭。
            int size = output.available();
            if (size < 1 || size > 12) return Result.ERROR;
            byte[] data = new byte[size];
            output.readFully(data);
            String uid = new String(data, StandardCharsets.US_ASCII);
            if (uid.matches("0(\\r?\\n)?")) return Result.GRANTED;
            if (uid.matches("[1-9][0-9]{0,9}(\\r?\\n)?")) return Result.DENIED;
            return Result.ERROR;
        } catch (InterruptedException cancelled) {
            Thread.currentThread().interrupt();
            return Result.ERROR;
        } catch (IOException failure) {
            return Result.ERROR;
        } finally {
            if (process.isAlive()) process.destroyForcibly();
        }
    }
}
