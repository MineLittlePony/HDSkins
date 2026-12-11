package com.minelittlepony.hdskins.client.profile;

import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;

import com.google.common.cache.LoadingCache;
import com.minelittlepony.hdskins.HDSkinsServer;
import com.minelittlepony.hdskins.Memoize;
import com.minelittlepony.hdskins.client.HDSkins;
import com.minelittlepony.hdskins.client.PlayerSkinLayers;
import com.minelittlepony.hdskins.client.SkinCacheClearCallback;
import com.minelittlepony.hdskins.client.VanillaModels;
import com.minelittlepony.hdskins.client.resources.HDPlayerSkinTextureDownloader;
import com.minelittlepony.hdskins.profile.ProfileUtils;
import com.minelittlepony.hdskins.profile.SkinType;
import com.minelittlepony.hdskins.server.TexturePayload;
import com.minelittlepony.hdskins.util.net.MoreHttpResponses;
import com.mojang.authlib.GameProfile;
import com.mojang.authlib.minecraft.MinecraftProfileTexture;
import com.mojang.logging.LogUtils;

import net.minecraft.client.Minecraft;
import net.minecraft.client.Options;
import net.minecraft.client.player.LocalPlayerResolver;
import net.minecraft.core.ClientAsset;
import net.minecraft.resources.Identifier;
import net.minecraft.server.players.ProfileResolver;
import net.minecraft.util.FileUtil;
import net.minecraft.util.Util;
import net.minecraft.world.entity.player.PlayerModelPart;
import net.minecraft.world.item.component.ResolvableProfile;

public class SkinLoader {

    private static final Logger LOGGER = LogUtils.getLogger();

    private final ProfileResolver profileResolver = new LocalPlayerResolver(Minecraft.getInstance(), Minecraft.getInstance().services().profileResolver());
    private final DiskStorage<SkinType, MinecraftProfileTexture, CompletableFuture<ClientAsset.Texture>> offlineTextureStore = new DiskStorage<>("hd", (hash, rootPath, type, texture) -> {
        return HDPlayerSkinTextureDownloader.downloadAndRegisterTexture(
                HDSkins.id(type.getPathName() + "/" + hash),
                rootPath.resolve(type.getPathName()).resolve(hash.length() > 2 ? hash.substring(0, 2) : "xx").resolve(hash),
                texture.getUrl(),
                type
        ).thenApply(textureId -> new ClientAsset.ResourceTexture(textureId, textureId));
    }, MinecraftProfileTexture::getHash);

    private final DiskStorage<@Nullable Map<SkinType, MinecraftProfileTexture>, GameProfile, CompletableFuture<ProvidedSkins>> offlineProfileStore = new DiskStorage<>("hd/profile", (hash, rootPath, textures, profile) -> {
        Path cacheFile = rootPath.resolve(hash.length() > 2 ? hash.substring(0, 2) : "xx").resolve(hash);

        if (textures != null) {
            try {
                FileUtil.createDirectoriesSafe(cacheFile.getParent());
                try (var writer = new OutputStreamWriter(Files.newOutputStream(cacheFile, StandardOpenOption.CREATE))) {
                    MoreHttpResponses.GSON.toJson(new TexturePayload.Textures(textures), writer);
                }
            } catch (IOException e) {
                LOGGER.warn("Failed to cache profile {} in {}", profile.id(), cacheFile);
            }
        } else if (Files.isRegularFile(cacheFile)) {
            try (var reader = new InputStreamReader(Files.newInputStream(cacheFile))) {
                textures = MoreHttpResponses.GSON.fromJson(MoreHttpResponses.GSON.newJsonReader(reader), TexturePayload.Textures.class);
            } catch (IOException e) {
                LOGGER.warn("Failed read cached profile {} from {}", profile.id(), cacheFile);
            }
        }

        textures = textures == null ? Map.of() : textures;

        if (textures.isEmpty()) {
            return CompletableFuture.completedFuture(ProvidedSkins.EMPTY);
        }

        var tasks = textures.entrySet().stream().collect(Collectors.toMap(
                Map.Entry::getKey,
                entry -> offlineTextureStore.getOrCompute(entry.getKey(), entry.getValue())
        ));

        final var localTextures = textures;
        return CompletableFuture.allOf(tasks.values().stream().toArray(CompletableFuture[]::new)).thenApply(_ -> {
            return new ProvidedSkins(
                    System.currentTimeMillis(),
                    Optional.ofNullable(localTextures.get(SkinType.SKIN)).map(skin -> VanillaModels.of(skin.getMetadata("model"))),
                    tasks.keySet().stream().map(SkinType::getId).collect(Collectors.toSet()),
                    tasks.entrySet().stream().collect(Collectors.toMap(Map.Entry::getKey, entry -> entry.getValue().join()))
            );
        });
    }, profile -> String.valueOf(profile.id().hashCode()));

    private final LoadingCache<GameProfile, CompletableFuture<ProvidedSkins>> cache = Memoize.createAsyncLoadingCache(Memoize.DEFAULT_DURATION, profile -> {
        var skins = HDSkins.getInstance().getConfig().skinBatching.get() > 0
                ? HDSkinsServer.getInstance().fillProfile(profile)
                : CompletableFuture.supplyAsync(() -> HDSkinsServer.getInstance().getServers().fillProfile(profile), Util.nonCriticalIoPool().forName("fillHDSkinsProfile"));

        return skins.thenComposeAsync(textures -> offlineProfileStore.computeAndStore(textures, profile), Minecraft.getInstance());
    });

    public CompletableFuture<ProvidedSkins> load(GameProfile profile) {
        if (ProfileUtils.isOfflineProfile(profile)) {
            return ProvidedSkins.EMPTY_FUTURE;
        }

        return cache.getUnchecked(profile);
    }

    public ProvidedSkins getNow(GameProfile profile) {
        var future = load(profile);

        if (future.isCompletedExceptionally() || !future.isDone()) {
            future = offlineProfileStore.getOrCompute(null, profile);
        }

        return future.getNow(ProvidedSkins.EMPTY);
    }

    public void clear(boolean notify) {
        HDSkins.LOGGER.info("Clearing local player skin cache");
        cache.invalidateAll();
        HDSkinsServer.getInstance().clearCaches();
        PlayerSkinLayers.invalidateCaches();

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
