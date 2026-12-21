package com.chuansuo.root;

import android.content.Context;
import android.util.AtomicFile;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Objects;

/** 在定位工作队列中使用；先持久化原值，再修改开发者选项的对外状态。 */
public final class DeveloperOptionsSession {
    private static final String ABSENT = "absent";

    interface SettingsAccess {
        String read() throws IOException;
        void write(String value) throws IOException;
    }

    interface Journal {
        String load() throws IOException;
        void save(String value) throws IOException;
        void clear() throws IOException;
    }

    private final SettingsAccess settings;
    private final Journal journal;
    private boolean active;

    public DeveloperOptionsSession(Context context) {
        RootDeveloperSettings backend = new RootDeveloperSettings(context);
        settings = new SettingsAccess() {
            @Override public String read() throws IOException { return backend.read(); }
            @Override public void write(String value) throws IOException { backend.write(value); }
        };
        // 恢复记录只属于本机，不能随应用备份迁移到其他设备。
        journal = new FileJournal(new File(context.getNoBackupFilesDir(), "developer-options-state"));
    }

    DeveloperOptionsSession(SettingsAccess settings, Journal journal) {
        this.settings = settings;
        this.journal = journal;
    }

    public void prepare(boolean rootMode) throws IOException {
        if (!rootMode) {
            restore();
            return;
        }
        if (!active) {
            // 进程曾中断时，必须先恢复上一轮，不能把遗留的 0 保存为新的原值。
            restore();
            String original = settings.read();
            validate(original);
            journal.save(original == null ? ABSENT : original);
            active = true;
        }
        setAndVerify("0");
    }

    public void restore() throws IOException {
        String saved = journal.load();
        if (saved != null) {
            String original = ABSENT.equals(saved) ? null : saved;
            validate(original);
            setAndVerify(original);
            journal.clear();
        }
        active = false;
    }

    private void setAndVerify(String value) throws IOException {
        if (!Objects.equals(value, settings.read())) settings.write(value);
        if (!Objects.equals(value, settings.read())) {
            throw new IOException("Developer options value did not match after write");
        }
    }

    private static void validate(String value) throws IOException {
        if (value != null && !"0".equals(value) && !"1".equals(value)) {
            throw new IOException("Unexpected developer options value");
        }
    }

    static final class FileJournal implements Journal {
        private final AtomicFile file;

        FileJournal(File path) {
            file = new AtomicFile(path);
        }

        @Override public String load() throws IOException {
            try {
                return new String(file.readFully(), StandardCharsets.US_ASCII);
            } catch (FileNotFoundException missing) {
                if (file.getBaseFile().exists()) throw missing;
                return null;
            }
        }

        @Override public void save(String value) throws IOException {
            FileOutputStream output = file.startWrite();
            try {
                output.write(value.getBytes(StandardCharsets.US_ASCII));
                output.getFD().sync();
                file.finishWrite(output);
            } catch (IOException failure) {
                file.failWrite(output);
                throw failure;
            }
            if (!value.equals(load())) throw new IOException("Cannot persist developer options state");
        }

        @Override public void clear() throws IOException {
            file.delete();
            if (load() != null) throw new IOException("Cannot clear developer options state");
        }
    }
}
