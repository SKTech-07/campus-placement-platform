package edu.campus.placement.service.storage;

import java.io.*;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.List;
import java.util.regex.Pattern;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

@Service
@ConditionalOnProperty(name="storage.type", havingValue="local", matchIfMissing=true)
public class LocalStorageService implements StorageService {
    private static final Pattern KEY = Pattern.compile(
            "resumes/[1-9][0-9]*/[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}[.]pdf");
    private final Path root;

    public LocalStorageService(@Value("${storage.local.path:${user.home}/.campus-placement/storage}") String folder)
            throws IOException {
        if (folder.isBlank()) throw new IllegalArgumentException("Storage path is required");
        root = Files.createDirectories(Path.of(folder).toAbsolutePath().normalize()).toRealPath();
    }

    private Path resolve(String key) throws IOException {
        if (!KEY.matcher(key).matches()) throw new IllegalArgumentException("Invalid resume key");
        Path path = root.resolve(key).normalize();
        if (!path.startsWith(root)) throw new IOException("Invalid storage path");
        for (Path part = path; !part.equals(root); part = part.getParent()) {
            if (Files.isSymbolicLink(part)) throw new IOException("Storage links are forbidden");
        }
        return path;
    }

    @Override public void store(String key, InputStream content, long size, String contentType) throws IOException {
        Path file = resolve(key);
        Files.createDirectories(file.getParent());
        boolean created = false;
        try (var output = Files.newOutputStream(file, StandardOpenOption.CREATE_NEW, NOFOLLOW_LINKS)) {
            created = true;
            if (content.transferTo(output) != size) throw new IOException("Incomplete storage write");
        } catch (IOException | RuntimeException failure) {
            if (created) {
                try { delete(key); }
                catch (IOException | RuntimeException cleanup) {
                    LoggerFactory.getLogger(getClass()).warn("ORPHANED_RESUME_FILE key={}", key);
                }
            }
            throw failure;
        }
    }

    @Override public InputStream load(String key) throws IOException {
        return Files.newInputStream(resolve(key), NOFOLLOW_LINKS);
    }

    @Override public void delete(String key) throws IOException {
        Files.deleteIfExists(resolve(key));
    }

    @Override public boolean exists(String key) throws IOException {
        return Files.isRegularFile(resolve(key), NOFOLLOW_LINKS);
    }

    @Override public List<StoredKey> listKeys(String prefix) throws IOException {
        if (!"resumes/".equals(prefix)) throw new IllegalArgumentException("Invalid prefix");
        Path start = root.resolve(prefix);
        if (!Files.isDirectory(start, NOFOLLOW_LINKS)) return List.of();
        var keys = new java.util.ArrayList<StoredKey>();
        Files.walkFileTree(start, java.util.Set.of(), 2, new SimpleFileVisitor<>() {
            @Override public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                String key = root.relativize(file).toString().replace(File.separatorChar,'/');
                if (attrs.isRegularFile() && KEY.matcher(key).matches())
                    keys.add(new StoredKey(key, attrs.lastModifiedTime().toInstant()));
                return FileVisitResult.CONTINUE;
            }
        });
        return keys;
    }
}
