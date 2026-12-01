package tel.eden.mod.map;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.FilterMode;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import javax.imageio.ImageIO;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.Resource;
import tel.eden.mod.EdenLogger;

/**
 * Lazily decodes the bundled {@code wynncraft_map_overview.jpg} Tier-0 overview
 * once off-thread and uploads a persistent {@link DynamicTexture} for the territory map screen.
 */
public final class TerritoryMapTexture {
	private TerritoryMapTexture() {
	}

	private static final EdenLogger LOGGER = EdenLogger.get();
	private static final Identifier OVERVIEW_RESOURCE = Identifier.parse("edenmod:textures/map/wynncraft_map_overview.jpg");
	private static final Identifier DYNAMIC_ID = Identifier.parse("edenmod:territory_map_base");
	private static final long IDLE_RELEASE_MS = 10L * 60_000L;

	private enum State {
		IDLE, LOADING, READY, FAILED
	}

	private static final AtomicReference<NativeImage> PENDING_IMAGE = new AtomicReference<>();
	private static final AtomicInteger LOAD_GEN = new AtomicInteger();
	private static volatile State state = State.IDLE;
	private static volatile long releaseAfterMs = 0L;
	private static volatile int texWidth = 1152;
	private static volatile int texHeight = 1664;

	/** DynamicTexture uses REPEAT by default; clamp edges so tile borders cannot wrap to the far side. */
	static DynamicTexture createClampedTexture(String label, NativeImage image) {
		return new DynamicTexture(() -> label, image) {
			{
				this.sampler = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST);
			}
		};
	}

	/** Pre-decode the Tier-0 overview texture off-thread on Wynncraft join so opens have no black flash. */
	public static void prewarmOverview() {
		if (state == State.IDLE) {
			startLoad();
		}
	}

	/** Return the uploaded texture id once ready, or {@code null} while decoding on the first open. */
	public static Identifier getOrRequest() {
		releaseAfterMs = 0L;
		if (state == State.READY) {
			return DYNAMIC_ID;
		}
		if (state == State.FAILED) {
			return null;
		}
		NativeImage ready = PENDING_IMAGE.getAndSet(null);
		if (ready != null) {
			try {
				DynamicTexture tex = createClampedTexture("edenmod:territory_map_base", ready);
				Minecraft.getInstance().getTextureManager().register(DYNAMIC_ID, tex);
				state = State.READY;
				return DYNAMIC_ID;
			} catch (Throwable t) {
				ready.close();
				state = State.FAILED;
				LOGGER.warn("Failed to upload territory map texture: {}", t.toString());
				return null;
			}
		}
		if (state == State.IDLE) {
			startLoad();
		}
		return null;
	}

	/** Schedule GPU texture release 10m after the map closes so quick reopens avoid re-decoding. */
	public static void scheduleRelease() {
		if (state == State.READY || state == State.LOADING || PENDING_IMAGE.get() != null) {
			releaseAfterMs = System.currentTimeMillis() + IDLE_RELEASE_MS;
		}
	}

	/** Check whether the idle texture release deadline has passed (render/client tick). */
	public static void tickRelease() {
		long releaseAt = releaseAfterMs;
		if (releaseAt == 0L) {
			return;
		}
		Minecraft mc = Minecraft.getInstance();
		if (mc != null && mc.screen instanceof TerritoryMapScreen) {
			releaseAfterMs = 0L;
			return;
		}
		if (System.currentTimeMillis() >= releaseAt) {
			releaseNow();
		}
	}

	/** Immediately free any pending or uploaded territory map GPU texture (render thread). */
	public static synchronized void releaseNow() {
		releaseAfterMs = 0L;
		LOAD_GEN.incrementAndGet();
		NativeImage pending = PENDING_IMAGE.getAndSet(null);
		if (pending != null) {
			pending.close();
		}
		if (state == State.READY) {
			Minecraft mc = Minecraft.getInstance();
			if (mc != null) {
				mc.getTextureManager().release(DYNAMIC_ID);
			}
		}
		if (state != State.FAILED) {
			state = State.IDLE;
		}
		TerritoryMapTiles.releaseNow();
	}

	public static int width() {
		return texWidth;
	}

	public static int height() {
		return texHeight;
	}

	private static synchronized void startLoad() {
		if (state != State.IDLE) {
			return;
		}
		// Read the resource bytes on the client/render thread; only image decoding runs off-thread.
		byte[] overviewBytes;
		try {
			Resource res = Minecraft.getInstance().getResourceManager().getResource(OVERVIEW_RESOURCE).orElse(null);
			if (res == null) {
				state = State.FAILED;
				LOGGER.warn("Missing bundled territory map asset {}", OVERVIEW_RESOURCE);
				return;
			}
			try (InputStream is = res.open()) {
				overviewBytes = is.readAllBytes();
			}
		} catch (IOException | RuntimeException e) {
			state = State.FAILED;
			LOGGER.warn("Failed to read territory map overview resource: {}", e.toString());
			return;
		}

		int gen = LOAD_GEN.incrementAndGet();
		state = State.LOADING;
		Thread loader = new Thread(() -> {
			NativeImage decoded = null;
			try {
				BufferedImage buffered = ImageIO.read(new ByteArrayInputStream(overviewBytes));
				if (buffered == null) {
					markLoadFailed(gen);
					return;
				}
				int w = buffered.getWidth();
				int h = buffered.getHeight();
				decoded = new NativeImage(w, h, false);
				int[] row = new int[w];
				for (int y = 0; y < h; y++) {
					buffered.getRGB(0, y, w, 1, row, 0, w);
					for (int x = 0; x < w; x++) {
						decoded.setPixel(x, y, row[x]);
					}
				}
				synchronized (TerritoryMapTexture.class) {
					if (gen != LOAD_GEN.get()) {
						decoded.close();
						decoded = null;
						return;
					}
					texWidth = w;
					texHeight = h;
					NativeImage prev = PENDING_IMAGE.getAndSet(decoded);
					decoded = null;
					if (prev != null) {
						prev.close();
					}
				}
			} catch (Throwable e) {
				if (decoded != null) {
					decoded.close();
				}
				markLoadFailed(gen);
				LOGGER.warn("Failed to decode territory map overview: {}", e.toString());
			}
		}, "edenmod-territory-map-decode");
		loader.setDaemon(true);
		loader.start();
	}

	private static synchronized void markLoadFailed(int gen) {
		if (gen == LOAD_GEN.get()) {
			state = State.FAILED;
		}
	}
}
