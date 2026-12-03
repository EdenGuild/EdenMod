package tel.eden.mod.util;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuSampler;
import java.nio.file.Path;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.TextureProvider;
import net.minecraft.client.renderer.texture.TextureResources;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.ResourceManager;

/**
 * Registers runtime-generated images (player heads, chat previews, map tiles) as textures. Minecraft 26.x
 * removed {@code DynamicTexture}; textures are now served by a {@link TextureProvider} per identifier.
 * The image is uploaded to the GPU straight away (as {@code DynamicTexture} did) and then closed, and the
 * GPU resources are released when the texture is released through the texture manager.
 */
public final class DynamicTextures {
	private DynamicTextures() {
	}

	/**
	 * Upload {@code image} and make it available under {@code id}. Takes ownership of the image: it is closed
	 * here, whether or not the upload succeeds. Must run on the render thread.
	 *
	 * @param clamp true to clamp texture edges (no wrap-around at tile borders), false to repeat
	 */
	public static void register(Identifier id, String label, NativeImage image, boolean clamp) {
		TextureResources resources;
		try {
			GpuSampler sampler = clamp ? RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST) : RenderSystem.getSamplerCache().getRepeat(FilterMode.NEAREST);
			resources = TextureResources.from2dImage(() -> label, image, sampler);
		} finally {
			image.close();
		}
		Minecraft.getInstance().getTextureManager().registerProvider(id, new Provider(resources));
	}

	private record State(TextureResources resources) implements TextureProvider.IntermediaryResources {
		@Override
		public void close() {
		}
	}

	private static final class Provider implements TextureProvider<State, TextureResources> {
		private final TextureResources resources;

		Provider(TextureResources resources) {
			this.resources = resources;
		}

		@Override
		public State prepareState(ResourceManager resourceManager, Identifier identifier) {
			return new State(resources);
		}

		@Override
		public State missingState() {
			return new State(resources);
		}

		@Override
		public TextureResources createTexture(State state, Identifier identifier) {
			return state.resources();
		}

		@Override
		public void dumpContents(Identifier identifier, Path outputDirectory, TextureResources texture) {
			texture.dumpContents(identifier, outputDirectory);
		}

		@Override
		public void releaseTexture(TextureResources texture) {
			texture.close();
		}
	}
}
