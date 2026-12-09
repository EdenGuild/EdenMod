package tel.eden.mod.util;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuSampler;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Map;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.TextureProvider;
import net.minecraft.client.renderer.texture.TextureResources;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.ResourceManager;

/**
 * Registers runtime-generated images (player heads, chat previews, map tiles) as textures. Minecraft 26.x
 * removed {@code DynamicTexture}; textures are now served by a {@link TextureProvider} per identifier.
 * The image is uploaded to the GPU straight away (as {@code DynamicTexture} did) and then closed.
 *
 * <p>GPU resources are freed late on purpose. The GUI is extracted into a render state first and drawn at the end
 * of the frame, and up to a few frames are in flight, so a texture freed the moment its owner lets go (a map tile
 * evicted while the same frame still draws it) is read after it was destroyed: wrong pictures, then
 * {@code VK_ERROR_DEVICE_LOST}. {@link #release} and re-registering an id therefore only close the old texture
 * after {@link #CLOSE_DELAY_TICKS} client ticks.
 */
public final class DynamicTextures {
	/** Ticks (50 ms each) a released texture stays alive; far longer than any frame is in flight. */
	private static final int CLOSE_DELAY_TICKS = 10;

	/** Textures registered here and not released yet (render thread only). */
	private static final Map<Identifier, TextureResources> LIVE = new HashMap<>();
	/** Textures waiting to be closed, oldest first (render thread only). */
	private static final ArrayDeque<Doomed> DOOMED = new ArrayDeque<>();
	private static boolean tickerRegistered;
	private static long tick;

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
		ensureTicker();
		TextureResources replaced = LIVE.put(id, resources);
		if (replaced != null) {
			doom(replaced);
		}
		Minecraft.getInstance().getTextureManager().registerProvider(id, new Provider(resources));
	}

	/** Stop serving {@code id}; its GPU texture is closed shortly after, once no frame can still be using it. */
	public static void release(Identifier id) {
		Minecraft.getInstance().getTextureManager().release(id);
		TextureResources resources = LIVE.remove(id);
		if (resources != null) {
			doom(resources);
		}
	}

	private static void doom(TextureResources resources) {
		DOOMED.add(new Doomed(resources, tick + CLOSE_DELAY_TICKS));
	}

	private static void ensureTicker() {
		if (!tickerRegistered) {
			tickerRegistered = true;
			ClientTickEvents.END_CLIENT_TICK.register(client -> onTick());
		}
	}

	private static void onTick() {
		tick++;
		while (!DOOMED.isEmpty() && DOOMED.peekFirst().closeAtTick() <= tick) {
			DOOMED.pollFirst().resources().close();
		}
	}

	private record Doomed(TextureResources resources, long closeAtTick) {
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

		/** Not closed here: a resource reload releases and re-creates the same object, and {@link DynamicTextures#release} closes it late. */
		@Override
		public void releaseTexture(TextureResources texture) {
		}
	}
}
