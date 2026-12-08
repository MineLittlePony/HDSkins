package com.minelittlepony.hdskins.client.resources;

import java.io.IOException;
import java.io.InputStream;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.BiFunction;
import java.util.function.Supplier;

import org.jetbrains.annotations.Nullable;
import com.minelittlepony.hdskins.client.HDSkins;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice.MappedView;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.ExternalTextureProvider;
import net.minecraft.client.renderer.texture.MissingTextureAtlasSprite;
import net.minecraft.client.renderer.texture.TextureHandle;
import net.minecraft.client.renderer.texture.TextureResources;
import net.minecraft.resources.Identifier;

public class TextureLoader {
    private static final Minecraft CLIENT = Minecraft.getInstance();

    public static CompletableFuture<Identifier> uploadTexture(Identifier textureId, NativeImage image) {
        return CompletableFuture.supplyAsync(() -> {
            CLIENT.getTextureManager().registerProvider(textureId, new ExternalTextureProvider(createCopyableTextureResource(textureId::toString, image)));
            return textureId;
        }, CLIENT);
    }

    private ExecutorService executor = Executors.newSingleThreadExecutor();

    private final BiFunction<NativeImage, Exclusion, NativeImage> filter;

    private final String id;

    public TextureLoader(String id, BiFunction<NativeImage, Exclusion, NativeImage> filter) {
        this.id = id;
        this.filter = filter;
    }

    public void stop() {
        executor.shutdownNow();
        executor = Executors.newSingleThreadExecutor();
    }

    public CompletableFuture<Identifier> loadAsync(Identifier imageId) {
        return loadAsync(imageId, Exclusion.NULL);
    }

    public CompletableFuture<Identifier> loadAsync(Identifier imageId, Exclusion exclusion) {
        return getImage(imageId)
            .thenApplyAsync(loaded -> loaded
                    .flatMap(image -> Optional.ofNullable(filter.apply(image, exclusion))
                    .filter(i -> i != null && i != image)), executor)
            .thenComposeAsync(updated -> updated
                    .map(image -> uploadTexture(imageId.withPath(p -> "dynamic/" + id + "/" + p), image))
                    .orElseGet(() -> CompletableFuture.completedFuture(imageId)), CLIENT)
            .exceptionally(t -> {
                HDSkins.LOGGER.warn("Errored while processing {}. Using original.", imageId, t);
                return imageId;
            });
    }

    @Nullable
    private CompletableFuture<Optional<NativeImage>> getImage(Identifier id) {
        return CompletableFuture.supplyAsync(() -> CLIENT.getResourceManager().getResource(id), CLIENT).thenComposeAsync(res -> res.map(resource -> {
                return CompletableFuture.<Optional<NativeImage>>supplyAsync(() -> {
                    try (InputStream in = resource.open()) {
                        return Optional.of(NativeImage.read(in));
                    } catch (IOException e) {
                        HDSkins.LOGGER.warn("Errored while reading image file ({}): {}.", id, e);
                    }
                    return Optional.empty();
                }, executor);
            }).orElseGet(() -> {
                TextureHandle handle = CLIENT.getTextureManager().getTexture(id);

                if (!handle.equals(CLIENT.getTextureManager().getTexture(MissingTextureAtlasSprite.getLocation()))) {
                    return readGpuTexture(handle.textureView(), handle.sampler());
                }

                return CompletableFuture.completedFuture(Optional.empty());
            }), CLIENT);
    }

    public static TextureResources createCopyableTextureResource(Supplier<String> label, NativeImage image) {
        // TextureResources.from2dImage doesn't allow copying
        GpuDevice device = RenderSystem.getDevice();
        GpuTexture texture = device.createTexture(label,
                GpuTexture.USAGE_COPY_DST | GpuTexture.USAGE_COPY_SRC | GpuTexture.USAGE_TEXTURE_BINDING,
                GpuFormat.RGBA8_UNORM, image.getWidth(), image.getHeight(), 1, 1);
        GpuTextureView textureView = device.createTextureView(texture);
        image.writeToGpuTexture(device.createCommandEncoder(), texture);
        return new TextureResources(texture, textureView, RenderSystem.getSamplerCache().getRepeat(FilterMode.NEAREST));
    }

    private static CompletableFuture<Optional<NativeImage>> readGpuTexture(GpuTextureView textureView, GpuSampler sampler) {
        GpuTexture texture = textureView.texture();
        final int span = texture.getFormat().blockSize();
        final int width  = texture.getWidth(0);
        final int height = texture.getHeight(0);

        final GpuBuffer gpuBuffer = RenderSystem.getDevice().createBuffer(() -> "Texture Retrieval buffer", 9, width * height * span);
        final CompletableFuture<Optional<NativeImage>> future = new CompletableFuture<>();
        final var encoder = RenderSystem.getDevice().createCommandEncoder();
        if ((texture.usage() & GpuTexture.USAGE_COPY_SRC) == 0) {
            // Oh no! The Image doesn't have usage type copy. Whatever shall we doooo....
            // TODO: This doesn't really work (The images come out blank :/) but it's an uncommon edge case. Technically the only images that
            //       reach here which aren't caught by reading the resource are ones created by us and we can just make them readable at that stage.
            /*var copyableTextureCopy = RenderSystem.getDevice().createTexture("Copy of copied texture", GpuTexture.USAGE_COPY_DST | GpuTexture.USAGE_COPY_SRC | GpuTexture.USAGE_RENDER_ATTACHMENT, texture.getFormat(), width, height, 1, 1);
            try (var pass = encoder.createRenderPass(() -> "Texture Copy Pass", RenderPassLayouts.COLOR_ONLY, RenderSystem.getDevice().createTextureView(copyableTextureCopy), Optional.of(new Vector4f(0, 0, 0, 0)))) {
                pass.setPipeline(
                    RenderSystem.getCompiledPipeline(RenderPipelines.PANORAMA, pass.activeSubpass())
                );
                RenderSystem.bindDefaultUniforms(pass);
                pass.setUniform("DynamicTransforms", RenderSystem.getDynamicUniforms().writeTransform(new Matrix4f(RenderSystem.getModelViewStack())));
                pass.setUniform("Sampler0", textureView, sampler);

                try (var bytesBuffer = ByteBufferBuilder.exactlySized(4 * DefaultVertexFormat.POSITION_TEX_COLOR.getVertexSize())) {
                    BufferBuilder builder = new BufferBuilder(bytesBuffer, PrimitiveTopology.QUADS, DefaultVertexFormat.POSITION_TEX_COLOR);
                    builder.addVertex(0, 0, 0).setUv(1, 1).setColor(CommonColors.WHITE);
                    builder.addVertex(width, 0, 0).setUv(0, 1).setColor(CommonColors.WHITE);
                    builder.addVertex(width, 0, height).setUv(0, 0).setColor(CommonColors.WHITE);
                    builder.addVertex(0, 0, height).setUv(1, 0).setColor(CommonColors.WHITE);

                    try (MeshData meshData = builder.buildOrThrow()) {
                        try (GpuBuffer vertexBuffer = RenderSystem.getDevice().createBuffer(() -> "Unit Vertex Buffer", 40, meshData.vertexBuffer())) {
                            pass.setVertexBuffer(0, vertexBuffer.slice());
                            pass.draw(3, 1, 0, 0);
                        }
                    }
                }
            }

            texture = copyableTextureCopy;*/
            future.complete(Optional.empty());
            return future;
        }

        encoder.copyTextureToBuffer(texture, gpuBuffer, 0, 0);

        RenderSystem.queueFencedTask(() -> {
            try (MappedView readView = gpuBuffer.map(true, false)) {
                var data = readView.data();
                NativeImage image = new NativeImage(width, height, false);
                for (int x = 0; x < width; x++) {
                    for (int y = 0; y < height; y++) {
                        int index = (x + y * width) * span;
                        image.setPixelABGR(x, y, data.getInt(index));
                    }
                }

                future.complete(Optional.of(image));
            } catch (Throwable t) {
                future.completeExceptionally(t);
            } finally {
                gpuBuffer.close();
            }
        });

        return future;
    }

    public interface Exclusion {
        Exclusion NULL = (_, _) -> false;

        boolean includes(int x, int y);
    }
}
