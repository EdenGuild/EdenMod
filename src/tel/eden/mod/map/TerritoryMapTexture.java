package tel.eden.mod.map;

import com.mojang.blaze3d.platform.NativeImage;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Iterator;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.Resource;
import tel.eden.mod.EdenLogger;

/**
 * Lazily decodes the bundled {@code wynncraft_map.webp} once off-thread via TwelveMonkeys
 * ImageIO and uploads a single persistent {@link DynamicTexture} for the territory map screen.
 */
public final class TerritoryMapTexture {
	private TerritoryMapTexture() {
	}

	private static final EdenLogger LOGGER = EdenLogger.get();
	private static final Identifier WEBP_RESOURCE = Identifier.parse("edenmod:textures/map/wynncraft_map.webp");
	private static final Identifier DYNAMIC_ID = Identifier.parse("edenmod:territory_map_base");

	static {
		try {
			Class<?> spiClass = Class.forName("com.twelvemonkeys.imageio.plugins.webp.WebPImageReaderSpi");
			Object spi = spiClass.getDeclaredConstructor().newInstance();
			javax.imageio.spi.IIORegistry.getDefaultInstance().registerServiceProvider(spi);
		} catch (Throwable t) {
			LOGGER.warn("Could not register WebPImageReaderSpi for territory map: {}", t.toString());
		}
	}

	private enum State {
		IDLE, LOADING, READY, FAILED
	}

	private static volatile State state = State.IDLE;
	private static volatile NativeImage pendingImage;
	private static volatile int texWidth = 2304;
	private static volatile int texHeight = 3322;

	/** Return the uploaded texture id once ready, or {@code null} while decoding on the first open. */
	public static Identifier getOrRequest() {
		if (state == State.READY) {
			return DYNAMIC_ID;
		}
		if (state == State.FAILED) {
			return null;
		}
		NativeImage ready = pendingImage;
		if (ready != null) {
			pendingImage = null;
			try {
				DynamicTexture tex = new DynamicTexture(() -> "edenmod:territory_map_base", ready);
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
		// Read the resource bytes on the render thread; only image decoding runs off-thread.
		byte[] webpBytes;
		try {
			Resource res = Minecraft.getInstance().getResourceManager().getResource(WEBP_RESOURCE).orElse(null);
			if (res == null) {
				state = State.FAILED;
				LOGGER.warn("Missing bundled territory map asset {}", WEBP_RESOURCE);
				return;
			}
			try (InputStream is = res.open()) {
				webpBytes = is.readAllBytes();
			}
		} catch (IOException | RuntimeException e) {
			state = State.FAILED;
			LOGGER.warn("Failed to read territory map webp resource: {}", e.toString());
			return;
		}

		state = State.LOADING;
		Thread loader = new Thread(() -> {
			NativeImage decoded = null;
			try {
				BufferedImage buffered;
				try (ImageInputStream iis = ImageIO.createImageInputStream(new ByteArrayInputStream(webpBytes))) {
					if (iis == null) {
						state = State.FAILED;
						return;
					}
					Iterator<ImageReader> readers = ImageIO.getImageReaders(iis);
					buffered = null;
					while (readers.hasNext()) {
						ImageReader reader = readers.next();
						try {
							iis.seek(0);
							reader.setInput(iis, true, true);
							buffered = reader.read(0);
							break;
						} catch (Exception e) {
							LOGGER.debug("Territory map reader {} failed: {}", reader.getClass().getSimpleName(), e.toString());
						} finally {
							reader.dispose();
						}
					}
				}
				if (buffered == null) {
					state = State.FAILED;
					return;
				}
				ByteArrayOutputStream png = new ByteArrayOutputStream();
				ImageIO.write(buffered, "png", png);
				decoded = NativeImage.read(new ByteArrayInputStream(png.toByteArray()));
				texWidth = decoded.getWidth();
				texHeight = decoded.getHeight();
				pendingImage = decoded;
				decoded = null;
			} catch (IOException | RuntimeException e) {
				if (decoded != null) {
					decoded.close();
				}
				state = State.FAILED;
				LOGGER.warn("Failed to decode territory map webp: {}", e.toString());
			}
		}, "edenmod-territory-map-decode");
		loader.setDaemon(true);
		loader.start();
	}
}
