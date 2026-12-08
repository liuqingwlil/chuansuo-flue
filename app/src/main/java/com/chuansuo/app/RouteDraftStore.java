package com.chuansuo.app;

import android.content.Context;
import android.util.AtomicFile;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;

/** 将编辑草稿原子保存到应用私有目录，供界面重建时按 ID 恢复。 */
final class RouteDraftStore {
    private static final Pattern DRAFT_ID = Pattern.compile("[0-9a-fA-F]{8}(?:-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}");

    private final File directory;

    RouteDraftStore(Context context) {
        // 草稿可能包含完整坐标和路线，不纳入系统备份。
        directory = new File(context.getNoBackupFilesDir(), "route-drafts");
    }

    String read(String id) throws IOException {
        return new String(draftFile(id).readFully(), StandardCharsets.UTF_8);
    }

    void write(String id, String json) throws IOException {
        AtomicFile file = draftFile(id);
        byte[] data = json.getBytes(StandardCharsets.UTF_8);
        FileOutputStream stream = file.startWrite();
        try {
            stream.write(data);
            file.finishWrite(stream);
        } catch (IOException | RuntimeException e) {
            file.failWrite(stream);
            throw e;
        }
    }

    void delete(String id) {
        if (isValidId(id)) {
            new AtomicFile(new File(directory, id + ".json")).delete();
        }
    }

    private AtomicFile draftFile(String id) throws IOException {
        if (!isValidId(id)) throw new IOException("线路草稿 ID 无效");
        return new AtomicFile(new File(directory, id + ".json"));
    }

    private static boolean isValidId(String id) {
        return id != null && DRAFT_ID.matcher(id).matches();
    }
}
