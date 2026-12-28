package io.github.garnajee.dashcamconnector;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public final class IncidentStoreTest {
    @Rule public final TemporaryFolder temporary = new TemporaryFolder();

    @Test public void savesIndependentCopiesAndCanDeleteOne() throws Exception {
        Path folder = temporary.getRoot().toPath();
        IncidentStore store = new IncidentStore(folder);
        store.save("../front.mp4", 2, output -> output.write(new byte[]{1, 2}), () -> false);
        store.save("../front.mp4", 2, output -> output.write(new byte[]{3, 4}), () -> false);

        var clips = store.list();
        assertEquals(2, clips.size());
        assertNotEquals(clips.get(0).path(), clips.get(1).path());
        for (var clip : clips) {
            assertEquals(folder, clip.path().getParent());
            assertEquals(".._front.mp4", clip.name());
            assertEquals(2, clip.size());
        }
        byte[] retained = Files.readAllBytes(clips.get(1).path());
        store.delete(clips.get(0));

        assertEquals(1, store.list().size());
        assertArrayEquals(retained, Files.readAllBytes(store.list().get(0).path()));
    }

    @Test public void doesNotPublishATruncatedOrFailedCopy() throws Exception {
        Path folder = temporary.getRoot().toPath();
        IncidentStore store = new IncidentStore(folder);
        assertThrows(IOException.class, () -> store.save("clip.mp4", 4, output -> {
            output.write(1);
            throw new IOException("connection lost");
        }, () -> false));
        assertEquals("incomplete_download", assertThrows(DashcamClient.CameraException.class,
                () -> store.save("clip.mp4", 4, output -> output.write(1), () -> false)).code());
        assertTrue(store.list().isEmpty());
        try (var files = Files.list(folder)) {
            assertEquals(0, files.count());
        }
    }

    @Test public void removesInterruptedStagingAndPreservesEarlierCopies() throws Exception {
        Path folder = temporary.getRoot().toPath();
        Path interrupted = Files.write(folder.resolve(".pending-previous.part"), new byte[]{1});
        IncidentStore store = new IncidentStore(folder);
        store.save("first.mp4", 1, output -> output.write(1), () -> false);
        assertTrue(Files.notExists(interrupted));
        AtomicBoolean cancelled = new AtomicBoolean();
        assertThrows(InterruptedIOException.class, () -> store.save("second.mp4", 1, output -> {
            output.write(2);
            cancelled.set(true);
        }, cancelled::get));
        assertEquals("first.mp4", store.list().get(0).name());
        try (var files = Files.list(folder)) {
            assertEquals(1, files.count());
        }
    }
}
