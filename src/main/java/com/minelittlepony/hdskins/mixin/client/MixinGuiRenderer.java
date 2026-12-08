package com.minelittlepony.hdskins.mixin.client;

import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.minelittlepony.hdskins.client.gui.PanoramaRegistry;
import com.minelittlepony.hdskins.client.gui.RenderStateKeys;

import net.minecraft.client.gui.render.GuiRenderer;
import net.minecraft.client.renderer.CubeMap;
import net.minecraft.client.renderer.state.gui.GuiRenderState;
import net.minecraft.client.renderer.texture.TextureManager;
import net.minecraft.resources.Identifier;

@Mixin(GuiRenderer.class)
abstract class MixinGuiRenderer {
    @Shadow
    private @Final GuiRenderState renderState;

    @ModifyExpressionValue(method = "render", at = @At(value = "FIELD", target = "net/minecraft/client/gui/render/GuiRenderer.cubeMap:Lnet/minecraft/client/renderer/CubeMap;"))
    private CubeMap redirectCubeMap(final CubeMap original) {
        if (renderState.panoramaRenderState != null) {
            Identifier texture = renderState.panoramaRenderState.getData(RenderStateKeys.PANORAMA_TEXTURE_KEY);
            if (texture != null) {
                CubeMap replacement = PanoramaRegistry.INSTANCE.get(texture);
                if (replacement != null) {
                    return replacement;
                }
            }
        }
        return original;
    }

    @Inject(method = "close", at = @At("TAIL"))
    private void onClose(CallbackInfo info) {
        PanoramaRegistry.INSTANCE.close();
    }

    @Inject(method = "registerPanoramaTextures", at = @At("TAIL"))
    private void onRegisterPanoramaTextures(final TextureManager textureManager, CallbackInfo info) {
        PanoramaRegistry.INSTANCE.registerTextures(textureManager);
    }
}
