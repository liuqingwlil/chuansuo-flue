package com.chuansuo.root;

import android.app.Application;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.io.File;
import java.io.IOException;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(application = Application.class, sdk = 28)
public class DeveloperOptionsJournalTest {
    @Rule public TemporaryFolder folder = new TemporaryFolder();

    @Test public void savedStateAndDeletionSurviveJournalRecreation() throws Exception {
        File path = new File(folder.getRoot(), "developer-options-state");
        DeveloperOptionsSession.FileJournal journal = new DeveloperOptionsSession.FileJournal(path);
        assertNull(journal.load());

        for (String original : new String[]{"1", "0", "absent"}) {
            journal.save(original);
            journal = new DeveloperOptionsSession.FileJournal(path);
            assertEquals(original, journal.load());
        }

        journal.clear();
        assertNull(new DeveloperOptionsSession.FileJournal(path).load());
        assertFalse(path.exists());
    }

    @Test public void inaccessibleBackupPathFailsInsteadOfPretendingToPersist() throws Exception {
        File nonDirectory = folder.newFile("not-a-directory");
        DeveloperOptionsSession.FileJournal journal = new DeveloperOptionsSession.FileJournal(
                new File(nonDirectory, "developer-options-state"));

        assertThrows(IOException.class, () -> journal.save("1"));
        assertTrue(nonDirectory.isFile());
    }
}
