package edu.campus.placement.service.storage;

import java.io.*;
import java.time.Instant;
import java.util.List;

public interface StorageService {
    record StoredKey(String key, Instant lastModified) {}

    void store(String key, InputStream content, long size, String contentType) throws IOException;
    InputStream load(String key) throws IOException;
    void delete(String key) throws IOException;
    boolean exists(String key) throws IOException;
    List<StoredKey> listKeys(String prefix) throws IOException;
}
