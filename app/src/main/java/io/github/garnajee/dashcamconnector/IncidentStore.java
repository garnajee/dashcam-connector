package io.github.garnajee.dashcamconnector;

import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.function.BooleanSupplier;

final class IncidentStore {
    private static final String PENDING = ".pending-";
    private static final int PREFIX_LENGTH = 37;

    record Clip(Path path, String name, long size, long savedAt) {}

    interface Transfer {
        void writeTo(OutputStream output) throws IOException;
    }

    private final Path folder;
    private boolean initialized;

    IncidentStore(Path folder) {
        this.folder = folder;
    }

    List<Clip> list() throws IOException {
        initialize();
        List<Clip> clips = new ArrayList<>();
        try (var paths = Files.newDirectoryStream(folder)) {
            for (Path path : paths) {
                String filename = path.getFileName().toString();
                if (filename.length() > PREFIX_LENGTH && filename.charAt(PREFIX_LENGTH - 1) == '_'
                        && Files.isRegularFile(path)) {
                    clips.add(new Clip(path, filename.substring(PREFIX_LENGTH), Files.size(path),
                            Files.getLastModifiedTime(path).toMillis()));
                }
            }
        }
        clips.sort(Comparator.comparingLong(Clip::savedAt).reversed().thenComparing(Clip::name));
        return clips;
    }

    void save(String name, long expectedBytes, Transfer transfer, BooleanSupplier cancelled) throws IOException {
        if (cancelled.getAsBoolean()) throw new InterruptedIOException();
        initialize();
        Path pending = Files.createTempFile(folder, PENDING, ".part");
        try {
            try (FileOutputStream output = new FileOutputStream(pending.toFile())) {
                transfer.writeTo(output);
                if (cancelled.getAsBoolean()) throw new InterruptedIOException();
                long size = Files.size(pending);
                if (size == 0 || (expectedBytes > 0 && size != expectedBytes)) {
                    throw new DashcamClient.CameraException("incomplete_download");
                }
                output.getFD().sync();
            }
            if (cancelled.getAsBoolean()) throw new InterruptedIOException();
            Path destination = folder.resolve(UUID.randomUUID() + "_" + safeName(name));
            Files.move(pending, destination, StandardCopyOption.ATOMIC_MOVE);
        } finally {
            Files.deleteIfExists(pending);
        }
    }

    void delete(Clip clip) throws IOException {
        Files.deleteIfExists(clip.path());
    }

    private synchronized void initialize() throws IOException {
        if (initialized) return;
        Files.createDirectories(folder);
        try (var stale = Files.newDirectoryStream(folder, PENDING + "*.part")) {
            for (Path path : stale) Files.deleteIfExists(path);
        }
        initialized = true;
    }

    private static String safeName(String name) {
        String cleaned = name.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_").trim();
        if (cleaned.isEmpty() || cleaned.equals(".") || cleaned.equals("..")) return "video";
        int dot = cleaned.lastIndexOf('.');
        String extension = dot > 0 && cleaned.length() - dot <= 12 ? cleaned.substring(dot) : "";
        String base = extension.isEmpty() ? cleaned : cleaned.substring(0, dot);
        if (base.codePointCount(0, base.length()) > 40) base = base.substring(0, base.offsetByCodePoints(0, 40));
        return base + extension;
    }
}
