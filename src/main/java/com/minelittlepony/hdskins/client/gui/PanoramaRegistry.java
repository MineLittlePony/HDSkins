package com.minelittlepony.hdskins.client.gui;

import java.util.HashMap;
import java.util.Map;
import java.util.function.Supplier;

import org.jetbrains.annotations.Nullable;

import com.google.common.base.Suppliers;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.CubeMap;
import net.minecraft.client.renderer.texture.TextureManager;
import net.minecraft.resources.Identifier;

public final class PanoramaRegistry {
    public static final PanoramaRegistry INSTANCE = new PanoramaRegistry();
    private final Map<Identifier, Supplier<CubeMap>> cubeMaps = new HashMap<>();

    private PanoramaRegistry() {}

    public void register(Identifier panoramaTexture) {
        cubeMaps.computeIfAbsent(panoramaTexture, t -> Suppliers.memoize(() -> new CubeMap(t)));
    }

    @Nullable
    public CubeMap get(Identifier panoramaTexture) {
        return cubeMaps.get(panoramaTexture).get();
    }

    public void registerTextures(TextureManager manager) {
        cubeMaps.values().forEach(map -> {
            map.get().registerTextures(Minecraft.getInstance().getTextureManager());
        });
    }

    public void close() {
        cubeMaps.values().forEach(map -> map.get().close());
    }
}
