package tel.eden.mod.map;

import com.mojang.blaze3d.platform.NativeImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.Identifier;
import tel.eden.mod.EdenLogger;
import tel.eden.mod.map.TerritoryMapData.MapTileSpec;
import tel.eden.mod.net.TlsPolicy;

/**
 * Lazy Tier-1 full-resolution (1:1 block) overworld map tiles. Reuses Wynntils'
 * existing local tile cache read-only when present, otherwise downloads and
 * MD5-caches tiles on disk, keeping at most {@link #MAX_GPU_TILES} uploaded.
 */
public final class TerritoryMapTiles {
	private TerritoryMapTiles() {
	}

	public record ReadyTile(MapTileSpec spec, Identifier textureId) {
	}

	private static final EdenLogger LOGGER = EdenLogger.get();
	private static final String CDN_BASE = "https://cdn.wynntils.com/static/";
	private static final String GITHUB_BASE = "https://raw.githubusercontent.com/Wynntils/Static-Storage/refs/heads/main/";
	private static final String MANIFEST_PATH = "Reference/maps.json";
	private static final int HTTP_OK = 200;
	private static final int MAX_MANIFEST_BYTES = 512 * 1024;
	private static final int MAX_TILE_BYTES = 8 * 1024 * 1024;
	private static final int MAX_GPU_TILES = 20;
	static final int MAX_VISIBLE_FOR_DETAIL = 12;
	private static final long MANIFEST_CACHE_TTL_MS = 24L * 60L * 60L * 1000L;
	private static final long ERROR_BACKOFF_MS = 60_000L;

	private static final HttpClient HTTP = TlsPolicy.newHttpClientBuilder().connectTimeout(Duration.ofSeconds(4)).followRedirects(HttpClient.Redirect.NORMAL).build();
	private static final AtomicInteger THREAD_SEQ = new AtomicInteger();
	private static final ExecutorService WORKERS = Executors.newFixedThreadPool(2, r -> {
		Thread t = new Thread(r, "edenmod-map-tile-" + THREAD_SEQ.incrementAndGet());
		t.setDaemon(true);
		return t;
	});

	private static final Object LOCK = new Object();
	private static final AtomicBoolean MANIFEST_IN_FLIGHT = new AtomicBoolean(false);
	private static final AtomicInteger LOAD_GEN = new AtomicInteger();
	private static final Set<String> IN_FLIGHT_MD5 = new HashSet<>();
	private static final Map<String, Long> FAILED_UNTIL_MS = new HashMap<>();
	private static final Map<String, NativeImage> PENDING_IMAGES = new HashMap<>();
	private static final LinkedHashMap<String, Identifier> UPLOADED_TILES = new LinkedHashMap<>(16, 0.75f, true);

	private static volatile List<MapTileSpec> manifest = List.of();
	private static volatile long manifestFailedUntilMs = 0L;
	private static volatile boolean cdnFailed = false;

	static List<MapTileSpec> filterIntersectingForDetail(List<MapTileSpec> specs, double viewLeft, double viewTop, double viewRight, double viewBottom) {
		if (specs == null || specs.isEmpty()) {
			return List.of();
		}
		List<MapTileSpec> intersecting = new ArrayList<>(MAX_VISIBLE_FOR_DETAIL);
		for (MapTileSpec spec : specs) {
			if (spec.x2() + 1.0 < viewLeft || spec.x1() > viewRight || spec.z2() + 1.0 < viewTop || spec.z1() > viewBottom) {
				continue;
			}
			// Skip Tier-1 detail tiles whenever more than MAX_VISIBLE_FOR_DETAIL fit on screen to avoid LRU thrashing
			if (intersecting.size() >= MAX_VISIBLE_FOR_DETAIL) {
				return List.of();
			}
			intersecting.add(spec);
		}
		return intersecting;
	}

	/** Return ready 1:1 textures intersecting the given world bounds and trigger loads for missing ones. */
	public static List<ReadyTile> visibleTiles(double viewLeft, double viewTop, double viewRight, double viewBottom) {
		ensureManifestRequested();
		List<MapTileSpec> intersecting = filterIntersectingForDetail(manifest, viewLeft, viewTop, viewRight, viewBottom);
		if (intersecting.isEmpty()) {
			return List.of();
		}
		List<ReadyTile> ready = new ArrayList<>(intersecting.size());
		for (MapTileSpec spec : intersecting) {
			Identifier texId = acquireUploadedTile(spec);
			if (texId != null) {
				ready.add(new ReadyTile(spec, texId));
			} else {
				requestTileLoad(spec);
			}
		}
		return ready;
	}

	/** Release all pending decoded images and uploaded Tier-1 GPU textures (render thread). */
	public static void releaseNow() {
		LOAD_GEN.incrementAndGet();
		synchronized (LOCK) {
			for (NativeImage img : PENDING_IMAGES.values()) {
				img.close();
			}
			PENDING_IMAGES.clear();
			IN_FLIGHT_MD5.clear();
		}
		Minecraft mc = Minecraft.getInstance();
		if (mc != null && !UPLOADED_TILES.isEmpty()) {
			var tm = mc.getTextureManager();
			for (Identifier id : UPLOADED_TILES.values()) {
				tm.release(id);
			}
		}
		UPLOADED_TILES.clear();
	}

	private static Identifier acquireUploadedTile(MapTileSpec spec) {
		Identifier existing = UPLOADED_TILES.get(spec.md5());
		if (existing != null) {
			return existing;
		}
		NativeImage pending;
		synchronized (LOCK) {
			pending = PENDING_IMAGES.remove(spec.md5());
		}
		if (pending == null) {
			return null;
		}
		Minecraft mc = Minecraft.getInstance();
		if (mc == null) {
			pending.close();
			return null;
		}
		Identifier id = Identifier.parse("edenmod:territory_map_tile_" + spec.md5());
		try {
			DynamicTexture tex = TerritoryMapTexture.createClampedTexture("edenmod:territory_map_tile_" + spec.md5(), pending);
			var tm = mc.getTextureManager();
			tm.register(id, tex);
			UPLOADED_TILES.put(spec.md5(), id);
			while (UPLOADED_TILES.size() > MAX_GPU_TILES) {
				Iterator<Map.Entry<String, Identifier>> it = UPLOADED_TILES.entrySet().iterator();
				if (!it.hasNext()) {
					break;
				}
				Identifier oldest = it.next().getValue();
				it.remove();
				tm.release(oldest);
			}
			return id;
		} catch (Throwable t) {
			pending.close();
			synchronized (LOCK) {
				FAILED_UNTIL_MS.put(spec.md5(), System.currentTimeMillis() + ERROR_BACKOFF_MS);
			}
			LOGGER.warn("Failed to upload map tile {}: {}", spec.name(), t.toString());
			return null;
		}
	}

	private static void ensureManifestRequested() {
		if (!manifest.isEmpty() || System.currentTimeMillis() < manifestFailedUntilMs) {
			return;
		}
		if (!MANIFEST_IN_FLIGHT.compareAndSet(false, true)) {
			return;
		}
		WORKERS.execute(() -> {
			try {
				List<MapTileSpec> parsed = loadManifestOffThread();
				if (!parsed.isEmpty()) {
					manifest = parsed;
				} else {
					manifestFailedUntilMs = System.currentTimeMillis() + ERROR_BACKOFF_MS;
				}
			} catch (Throwable t) {
				LOGGER.debug("Map tile manifest load failed: {}", t.toString());
				manifestFailedUntilMs = System.currentTimeMillis() + ERROR_BACKOFF_MS;
			} finally {
				MANIFEST_IN_FLIGHT.set(false);
			}
		});
	}

	private static List<MapTileSpec> loadManifestOffThread() {
		Path wynntilsManifest = wynntilsCacheDir().resolve("dataStaticMaps");
		if (Files.isRegularFile(wynntilsManifest)) {
			try {
				List<MapTileSpec> fromWynntils = TerritoryMapData.parseTileManifest(Files.readString(wynntilsManifest, StandardCharsets.UTF_8));
				if (!fromWynntils.isEmpty()) {
					return fromWynntils;
				}
			} catch (IOException | RuntimeException e) {
				LOGGER.debug("Could not read Wynntils map manifest: {}", e.toString());
			}
		}

		Path edenManifest = edenCacheDir().resolve("maps.json");
		long now = System.currentTimeMillis();
		if (Files.isRegularFile(edenManifest)) {
			try {
				long age = now - Files.getLastModifiedTime(edenManifest).toMillis();
				if (age >= 0L && age < MANIFEST_CACHE_TTL_MS) {
					List<MapTileSpec> cached = TerritoryMapData.parseTileManifest(Files.readString(edenManifest, StandardCharsets.UTF_8));
					if (!cached.isEmpty()) {
						return cached;
					}
				}
			} catch (IOException | RuntimeException e) {
				LOGGER.debug("Could not read cached map manifest: {}", e.toString());
			}
		}

		byte[] remote = fetchStaticAsset(MANIFEST_PATH, MAX_MANIFEST_BYTES);
		if (remote != null) {
			String json = new String(remote, StandardCharsets.UTF_8);
			List<MapTileSpec> parsed = TerritoryMapData.parseTileManifest(json);
			if (!parsed.isEmpty()) {
				writeAtomic(edenManifest, remote);
				return parsed;
			}
		}

		if (Files.isRegularFile(edenManifest)) {
			try {
				List<MapTileSpec> stale = TerritoryMapData.parseTileManifest(Files.readString(edenManifest, StandardCharsets.UTF_8));
				if (!stale.isEmpty()) {
					return stale;
				}
			} catch (IOException | RuntimeException e) {
				LOGGER.debug("Could not read stale cached map manifest: {}", e.toString());
			}
		}
		return List.of();
	}

	private static void requestTileLoad(MapTileSpec spec) {
		long now = System.currentTimeMillis();
		synchronized (LOCK) {
			if (PENDING_IMAGES.containsKey(spec.md5()) || IN_FLIGHT_MD5.contains(spec.md5())) {
				return;
			}
			Long retryAt = FAILED_UNTIL_MS.get(spec.md5());
			if (retryAt != null && now < retryAt) {
				return;
			}
			IN_FLIGHT_MD5.add(spec.md5());
		}

		int gen = LOAD_GEN.get();
		WORKERS.execute(() -> {
			NativeImage decoded = null;
			try {
				byte[] pngBytes = loadTileBytes(spec);
				if (pngBytes == null) {
					synchronized (LOCK) {
						FAILED_UNTIL_MS.put(spec.md5(), System.currentTimeMillis() + ERROR_BACKOFF_MS);
					}
					return;
				}
				decoded = NativeImage.read(new ByteArrayInputStream(pngBytes));
				if (decoded.getWidth() != spec.width() || decoded.getHeight() != spec.height()) {
					decoded.close();
					decoded = null;
					synchronized (LOCK) {
						FAILED_UNTIL_MS.put(spec.md5(), System.currentTimeMillis() + ERROR_BACKOFF_MS);
					}
					LOGGER.warn("Unexpected map tile dimensions for {} ({}x{})", spec.name(), spec.width(), spec.height());
					return;
				}
				synchronized (LOCK) {
					if (gen != LOAD_GEN.get()) {
						decoded.close();
						decoded = null;
						return;
					}
					NativeImage prev = PENDING_IMAGES.put(spec.md5(), decoded);
					decoded = null;
					if (prev != null) {
						prev.close();
					}
				}
			} catch (Throwable t) {
				if (decoded != null) {
					decoded.close();
				}
				synchronized (LOCK) {
					FAILED_UNTIL_MS.put(spec.md5(), System.currentTimeMillis() + ERROR_BACKOFF_MS);
				}
				LOGGER.debug("Failed to load map tile {}: {}", spec.name(), t.toString());
			} finally {
				synchronized (LOCK) {
					IN_FLIGHT_MD5.remove(spec.md5());
				}
			}
		});
	}

	private static byte[] loadTileBytes(MapTileSpec spec) {
		Path wynntilsTile = wynntilsCacheDir().resolve("maps").resolve(spec.md5() + ".png");
		byte[] fromWynntils = readVerifiedCachedPng(wynntilsTile, spec.md5());
		if (fromWynntils != null) {
			return fromWynntils;
		}

		Path edenTile = edenCacheDir().resolve(spec.md5() + ".png");
		byte[] fromEden = readVerifiedCachedPng(edenTile, spec.md5());
		if (fromEden != null) {
			return fromEden;
		}

		byte[] downloaded = fetchStaticAsset(spec.path(), MAX_TILE_BYTES);
		if (downloaded == null || !spec.md5().equals(md5Hex(downloaded))) {
			return null;
		}
		writeAtomic(edenTile, downloaded);
		return downloaded;
	}

	private static byte[] readVerifiedCachedPng(Path path, String expectedMd5) {
		if (!Files.isRegularFile(path)) {
			return null;
		}
		try {
			long size = Files.size(path);
			if (size <= 0L || size > MAX_TILE_BYTES) {
				return null;
			}
			byte[] bytes = Files.readAllBytes(path);
			return expectedMd5.equals(md5Hex(bytes)) ? bytes : null;
		} catch (IOException | RuntimeException e) {
			return null;
		}
	}

	private static byte[] fetchStaticAsset(String relativePath, int maxBytes) {
		if (!cdnFailed) {
			byte[] fromCdn = httpGetBounded(CDN_BASE + relativePath, maxBytes, Duration.ofSeconds(4));
			if (fromCdn != null) {
				return fromCdn;
			}
			cdnFailed = true;
		}
		return httpGetBounded(GITHUB_BASE + relativePath, maxBytes, Duration.ofSeconds(12));
	}

	private static byte[] httpGetBounded(String url, int maxBytes, Duration timeout) {
		HttpRequest req = HttpRequest.newBuilder(URI.create(url)).header("User-Agent", "EdenMod").timeout(timeout).GET().build();
		try {
			HttpResponse<InputStream> resp = HTTP.send(req, HttpResponse.BodyHandlers.ofInputStream());
			try (InputStream is = resp.body()) {
				if (resp.statusCode() != HTTP_OK) {
					return null;
				}
				return readBytesBounded(is, maxBytes);
			}
		} catch (IOException | RuntimeException e) {
			LOGGER.debug("Static asset fetch {} failed: {}", url, e.toString());
			return null;
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			return null;
		}
	}

	private static byte[] readBytesBounded(InputStream is, int maxBytes) throws IOException {
		ByteArrayOutputStream out = new ByteArrayOutputStream(16_384);
		byte[] buf = new byte[16_384];
		int total = 0;
		int read;
		while ((read = is.read(buf)) != -1) {
			total += read;
			if (total > maxBytes) {
				throw new IOException("Asset exceeded " + maxBytes + " bytes");
			}
			out.write(buf, 0, read);
		}
		return out.toByteArray();
	}

	private static void writeAtomic(Path target, byte[] bytes) {
		Path tmp = target.resolveSibling(target.getFileName().toString() + ".tmp");
		try {
			Files.createDirectories(target.getParent());
			Files.write(tmp, bytes);
			Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
		} catch (IOException | RuntimeException e) {
			try {
				Files.deleteIfExists(tmp);
			} catch (IOException ignored) {
			}
		}
	}

	private static String md5Hex(byte[] bytes) {
		try {
			byte[] digest = MessageDigest.getInstance("MD5").digest(bytes);
			char[] hex = new char[digest.length * 2];
			final char[] digits = "0123456789abcdef".toCharArray();
			for (int i = 0; i < digest.length; i++) {
				int v = digest[i] & 0xFF;
				hex[i * 2] = digits[v >>> 4];
				hex[i * 2 + 1] = digits[v & 0x0F];
			}
			return new String(hex);
		} catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException(e);
		}
	}

	private static Path gameDir() {
		Minecraft mc = Minecraft.getInstance();
		return mc != null ? mc.gameDirectory.toPath() : Path.of(".");
	}

	private static Path wynntilsCacheDir() {
		return gameDir().resolve("wynntils").resolve("cache");
	}

	private static Path edenCacheDir() {
		return gameDir().resolve("config").resolve("edenmod").resolve("cache").resolve("maps");
	}
}
