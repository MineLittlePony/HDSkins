package com.minelittlepony.hdskins.client.profile;

import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Collectors;

import com.google.common.cache.LoadingCache;
import com.minelittlepony.hdskins.HDSkinsServer;
import com.minelittlepony.hdskins.Memoize;
import com.minelittlepony.hdskins.client.HDSkins;
import com.minelittlepony.hdskins.client.PlayerSkinLayers;
import com.minelittlepony.hdskins.client.SkinCacheClearCallback;
import com.minelittlepony.hdskins.client.VanillaModels;
import com.minelittlepony.hdskins.profile.ProfileUtils;
import com.minelittlepony.hdskins.profile.SkinType;
import com.mojang.authlib.GameProfile;
import net.minecraft.client.Minecraft;
import net.minecraft.core.ClientAsset;
import net.minecraft.resources.Identifier;
import net.minecraft.util.Util;

public class SkinLoader {
    private final FileStore fileStore = new FileStore();

    private final LoadingCache<GameProfile, CompletableFuture<ProvidedSkins>> cache = Memoize.createAsyncLoadingCache(Memoize.DEFAULT_DURATION, profile -> {
        var skins = HDSkins.getInstance().getConfig().skinBatching.get() > 0
                ? HDSkinsServer.getInstance().fillProfile(profile)
                : CompletableFuture.supplyAsync(() -> HDSkinsServer.getInstance().getServers().fillProfile(profile), Util.nonCriticalIoPool());

        return skins.thenComposeAsync(textures -> {
            Map<SkinType, CompletableFuture<ClientAsset.Texture>> tasks = textures.entrySet().stream().collect(Collectors.toMap(
                    Map.Entry::getKey,
                    entry -> fileStore.get(entry.getKey(), entry.getValue()).thenApply(id -> new ClientAsset.ResourceTexture(id, id))
            ));

            return CompletableFuture.allOf(tasks.values().stream().toArray(CompletableFuture[]::new)).thenApply(_ -> {
                return new ProvidedSkins(
                        System.currentTimeMillis(),
                        Optional.ofNullable(textures.get(SkinType.SKIN)).map(skin -> VanillaModels.of(skin.getMetadata("model"))),
                        tasks.keySet().stream().map(SkinType::getId).collect(Collectors.toSet()),
                        tasks.entrySet().stream().collect(Collectors.toMap(Map.Entry::getKey, entry -> entry.getValue().join()))
                );
            });
        }, Minecraft.getInstance());
    });

    public DynamicSkinTextures get(GameProfile profile) {
        return new DynamicSkinTextures() {
            private ProvidedSkins get() {
                return load(profile).getNow(ProvidedSkins.EMPTY);
            }

            @Override
            public Set<Identifier> getProvidedSkinTypes() {
                return get().getProvidedSkinTypes();
            }

            @Override
            public Optional<ClientAsset.Texture> getSkin(SkinType type) {
                return get().getSkin(type);
            }

            @Override
            public Optional<String> getModel() {
                return get().getModel();
            }

            @Override
            public boolean isNewer(long age) {
                return get().isNewer(age);
            }
        };
    }

    public CompletableFuture<ProvidedSkins> load(GameProfile profile) {
        if (ProfileUtils.isOfflineProfile(profile)) {
            return ProvidedSkins.EMPTY_FUTURE;
        }
        return cache.getUnchecked(profile);
    }

    public void clear() {
        HDSkins.LOGGER.info("Clearing local player skin cache");
        cache.invalidateAll();
        HDSkinsServer.getInstance().clearCaches();
        PlayerSkinLayers.invalidateCaches();

        fileStore.clear();
        SkinCacheClearCallback.EVENT.invoker().onSkinCacheCleared();
    }

    public record ProvidedSkins (long timestamp, Optional<String> model, Set<Identifier> providedSkinTypes, Map<SkinType, ClientAsset.Texture> skins) implements DynamicSkinTextures {
        public static final ProvidedSkins EMPTY = new ProvidedSkins(-1, Optional.empty(), Set.of(), Map.of());
        public static final CompletableFuture<ProvidedSkins> EMPTY_FUTURE = CompletableFuture.completedFuture(EMPTY);

        @Override
        public Set<Identifier> getProvidedSkinTypes() {
            return providedSkinTypes;
        }

        @Override
        public Optional<ClientAsset.Texture> getSkin(SkinType type) {
            return Optional.ofNullable(skins.get(type));
        }

        @Override
        public Optional<String> getModel() {
            return model;
        }

        @Override
        public boolean isNewer(long age) {
            return timestamp >= age;
        }
    }
}
