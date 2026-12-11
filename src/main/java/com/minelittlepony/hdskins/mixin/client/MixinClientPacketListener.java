package com.minelittlepony.hdskins.mixin.client;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.minelittlepony.hdskins.client.HDSkins;

import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.protocol.game.ClientboundPlayerInfoUpdatePacket;

@Mixin(ClientPacketListener.class)
abstract class MixinClientPacketListener {
    @Inject(method = "handlePlayerInfoUpdate", at = @At("TAIL"))
    public void onHandlePlayerInfoUpdate(ClientboundPlayerInfoUpdatePacket packet, CallbackInfo info) {
        if (packet.actions().contains(ClientboundPlayerInfoUpdatePacket.Action.UPDATE_HAT)) {
            packet.entries().forEach(entry -> {
                HDSkins.getInstance().getProfileRepository().invalidatePlayerSkins(entry.profileId());
            });
        }
    }
}
