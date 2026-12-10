package com.minelittlepony.hdskins.client.profile;

import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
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
import net.minecraft.client.Options;
import net.minecraft.client.player.LocalPlayerResolver;
import net.minecraft.core.ClientAsset;
import net.minecraft.resources.Identifier;
import net.minecraft.server.players.ProfileResolver;
import net.minecraft.util.Util;
import net.minecraft.world.entity.player.PlayerModelPart;
import net.minecraft.world.item.component.ResolvableProfile;

public class SkinLoader {
    private final FileStore fileStore = new FileStore();
    private final ProfileResolver profileResolver = new LocalPlayerResolver(Minecraft.getInstance(), Minecraft.getInstance().services().profileResolver());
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

    public void clear(boolean notify) {
        HDSkins.LOGGER.info("Clearing local player skin cache");
        cache.invalidateAll();
        HDSkinsServer.getInstance().clearCaches();
        PlayerSkinLayers.invalidateCaches();

        fileStore.clear();
        SkinCacheClearCallback.EVENT.invoker().onSkinCacheCleared();

        if (notify && Minecraft.getInstance().player != null && !ProfileUtils.isOfflineProfile(Minecraft.getInstance().player.getGameProfile())) {
            HDSkins.LOGGER.info("Notifying other players of skin change");
            Options options = Minecraft.getInstance().options;
            boolean state = options.isModelPartEnabled(PlayerModelPart.HAT);
            options.setModelPart(PlayerModelPart.HAT, !state);
            options.broadcastOptions();
            CompletableFuture.delayedExecutor(30, TimeUnit.MILLISECONDS, Minecraft.getInstance()).execute(() -> {
                options.setModelPart(PlayerModelPart.HAT, state);
                options.broadcastOptions();
            });
        }
    }

    public void invalidatePlayerSkins(UUID playerId) {
        ResolvableProfile.createUnresolved(playerId).resolveProfile(profileResolver).thenAccept(profile -> {
            HDSkins.LOGGER.info("Player {} has changed their skin", profile.id());
            cache.invalidate(profile);
            HDSkinsServer.getInstance().invalidate(profile);
            fileStore.clear();
            SkinCacheClearCallback.EVENT.invoker().onSkinCacheCleared();
        });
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
