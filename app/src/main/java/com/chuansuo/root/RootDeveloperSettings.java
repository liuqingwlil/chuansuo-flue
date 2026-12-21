package com.chuansuo.root;

import android.content.Context;
import android.provider.Settings;

import java.io.Closeable;
import java.io.DataInputStream;
import java.io.IOException;
import java.util.concurrent.TimeUnit;

/** 只访问开发者选项的对外状态；所有操作必须在同一个工作队列中调用。 */
public final class RootDeveloperSettings {
    private static final int MAX_OUTPUT_BYTES = 4096;
    private final Context context;
    private final Starter starter;
    private Process pending;

    public RootDeveloperSettings(Context context) {
        this(context, command -> new ProcessBuilder("su", "-c", command)
                .redirectErrorStream(true).start());
    }

    RootDeveloperSettings(Context context, Starter starter) {
        this.context = context.getApplicationContext();
        this.starter = starter;
    }

    public String read() throws IOException {
        requirePreviousCommandFinished();
        try {
            return Settings.Global.getString(context.getContentResolver(),
                    Settings.Global.DEVELOPMENT_SETTINGS_ENABLED);
        } catch (RuntimeException failure) {
            throw new IOException("Unable to read developer options state", failure);
        }
    }

    interface Starter {
        Process start(String command) throws IOException;
    }

    public void write(String value) throws IOException {
        if (value != null && !"0".equals(value) && !"1".equals(value)) {
            throw new IOException("Invalid developer options state");
        }
        requirePreviousCommandFinished();
        if (Thread.currentThread().isInterrupted()) {
            throw new IOException("Root settings command interrupted");
        }
        // 不经设置页的总开关逻辑，且不写入 ADB、模拟定位或其他权限设置。
        // exec 减少中间 shell，但 su 管理器仍可能独立执行尚未完成的命令。
        String command = "exec /system/bin/settings " + (value == null
                ? "delete global development_settings_enabled"
                : "put global development_settings_enabled " + value);
        Process process;
        try {
            process = starter.start(command);
            pending = process;
        } catch (SecurityException denied) {
            throw new IOException("Unable to start Root settings command", denied);
        }

        try {
            process.getOutputStream().close();
            if (!process.waitFor(20, TimeUnit.SECONDS)) {
                throw new IOException("Root settings command timed out");
            }
            if (process.exitValue() != 0) {
                throw new IOException("Root settings command failed (exit " + process.exitValue() + ")");
            }
            // 仅消费已经就绪的有界输出，不等待可能由子进程继承的管道关闭。
            // settings 的部分错误可能仍返回 0，调用方还必须重新读取并核对设置。
            DataInputStream output = new DataInputStream(process.getInputStream());
            int available = output.available();
            if (available > MAX_OUTPUT_BYTES) {
                throw new IOException("Excessive Root settings command output");
            }
            output.readFully(new byte[available]);
        } catch (InterruptedException cancelled) {
            Thread.currentThread().interrupt();
            throw new IOException("Root settings command interrupted", cancelled);
        } finally {
            // 超时不代表写入已取消。保留进程和管道，直到确认它真正退出；
            // 否则恢复流程可能看到旧原值并清掉记录，随后又被迟到的写入覆盖。
            if (!process.isAlive()) releasePreviousCommand();
        }
    }

    private void requirePreviousCommandFinished() throws IOException {
        if (pending == null) return;
        if (pending.isAlive()) throw new IOException("Previous Root settings command is still pending");
        // 已超时命令的退出码不作为本次操作结果，后续必须重新读取系统值。
        releasePreviousCommand();
    }

    private void releasePreviousCommand() {
        Process process = pending;
        pending = null;
        closeQuietly(process.getOutputStream());
        closeQuietly(process.getInputStream());
        closeQuietly(process.getErrorStream());
    }

    private static void closeQuietly(Closeable stream) {
        try {
            stream.close();
        } catch (IOException ignored) {
            // 进程已经退出，关闭流失败不能使恢复流程跳过后续读取与补偿。
        }
    }
}
