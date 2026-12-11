package com.minelittlepony.hdskins.client;

import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

import com.minelittlepony.hdskins.Memoize;
import com.minelittlepony.hdskins.client.profile.DynamicSkinTextures;
import com.minelittlepony.hdskins.profile.SkinType;
import com.mojang.authlib.GameProfile;

import net.minecraft.core.ClientAsset;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.player.PlayerSkin;

public record PlayerSkinLayers (
        Layer vanilla,
        Layer hd,
        Layer combined
) {
    private static final AtomicLong TIMESTAMP = new AtomicLong(System.currentTimeMillis());

    public static void invalidateCaches() {
        TIMESTAMP.set(System.currentTimeMillis());
    }

    public boolean isNewer(long age) {
        return vanilla.dynamic().isNewer(age) || hd.dynamic().isNewer(age) || combined.dynamic().isNewer(age);
    }

    public static PlayerSkinLayers of(GameProfile profile, Supplier<PlayerSkin> vanillaSkins) {
        var vanilla = new Layer(new DynamicSkinTextures.Vanilla(vanillaSkins), Memoize.withForcedExpiration(vanillaSkins, TIMESTAMP));
        var hd = new Layer(new DynamicSkinTextures.Union(
                HDSkins.getInstance().getResourceManager().getSkinTextures(profile),
                new DynamicSkinTextures.Memoize(() -> HDSkins.getInstance().getProfileRepository().getNow(profile))
        ));
        var combined = new Layer(new DynamicSkinTextures.Union(hd.dynamic(), vanilla.dynamic()));
        return new PlayerSkinLayers(vanilla, hd, combined);
    }

    public record Layer (DynamicSkinTextures dynamic, Memoize<PlayerSkin> resolved) {
        public Layer(DynamicSkinTextures dynamic) {
            this(dynamic, Memoize.withExpirationPredicate(() -> DynamicSkinTextures.toSkinTextures(dynamic), dynamic::isNewer));
        }

        public Set<Identifier> getProvidedSkinTypes() {
            return dynamic().getProvidedSkinTypes();
        }

        public Optional<ClientAsset.Texture> getSkin(SkinType type) {
            return dynamic().getSkin(type);
        }

        public Optional<String> getModel() {
            return dynamic().getModel();
        }

        public PlayerSkin getSkinTextures() {
            return resolved().get();
        }
    }
}
