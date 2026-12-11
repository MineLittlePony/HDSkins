package com.minelittlepony.hdskins.client.profile;

import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Map;
import java.util.function.Function;

import com.google.common.hash.Hashing;
import com.minelittlepony.common.util.GamePaths;
import com.minelittlepony.hdskins.client.HDSkins;
import com.mojang.datafixers.util.Function4;

import it.unimi.dsi.fastutil.objects.Object2ObjectOpenHashMap;

public final class DiskStorage<K, V, C> {
    private final Map<String, C> values = new Object2ObjectOpenHashMap<>();

    private final Function4<String, Path, K, V, C> store;
    private final Function<V, String> hashFunction;

    private final Path cachePath;

    public DiskStorage(String path, Function4<String, Path, K, V, C> store, Function<V, String> hashFunction) {
        this.store = store;
        this.hashFunction = hashFunction;
        this.cachePath = GamePaths.getAssetsDirectory().resolve(path);
    }

    public C getOrCompute(K key, V value) {
        final String hash = hashFunction.apply(value);
        C entry = values.get(hash);
        return entry == null ? computeAndStore(hash, key, value) : entry;
    }

    public C computeAndStore(K key, V value) {
        return computeAndStore(hashFunction.apply(value), key, value);
    }

    @SuppressWarnings("deprecation")
    private C computeAndStore(String hash, K key, V value) {
        C entry = store.apply(Hashing.sha1().hashUnencodedChars(hash).toString(), cachePath, key, value);
        values.put(hash, entry);
        return entry;
    }

    public void purge() {
        try {
            if (Files.exists(cachePath)) {
                Files.walkFileTree(cachePath, new SimpleFileVisitor<Path>() {
                    @Override
                    public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                        Files.delete(file);
                        return FileVisitResult.CONTINUE;
                    }

                    @Override
                    public FileVisitResult postVisitDirectory(Path dir, IOException exc) throws IOException {
                        Files.delete(dir);
                        return FileVisitResult.CONTINUE;
                    }
                });
            }
            values.clear();
        } catch (IOException e) {
            HDSkins.LOGGER.warn("Could not remove cache folder", e);
        }
    }
}
