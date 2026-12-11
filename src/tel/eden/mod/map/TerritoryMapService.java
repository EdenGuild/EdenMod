package tel.eden.mod.map;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import tel.eden.mod.EdenLogger;
import tel.eden.mod.map.TerritoryMapData.MapResource;
import tel.eden.mod.map.TerritoryMapData.MapSeason;
import tel.eden.mod.map.TerritoryMapData.MapTerritory;
import tel.eden.mod.map.TerritoryMapData.ResourceType;
import tel.eden.mod.map.TerritoryMapData.SeasonMeta;
import tel.eden.mod.map.TerritoryMapData.SeasonStanding;
import tel.eden.mod.map.TerritoryMapData.TerritoryMapSnapshot;
import tel.eden.mod.map.TerritoryMapData.TowerEstimate;
import tel.eden.mod.map.TerritoryTowerEstimator.TowerObservation;
import tel.eden.mod.net.TlsPolicy;

/**
 * Fetches live territory data directly from the Wynncraft public API (with optional
 * Athena guild-color enrichment), caches snapshots for 10s (aligned to the API's
 * Age header), and maintains the rolling multi-snapshot window used by
 * {@link TerritoryTowerEstimator}.
 */
public final class TerritoryMapService {
	private TerritoryMapService() {
	}

	private static final EdenLogger LOGGER = EdenLogger.get();
	private static final String WYNN_URL = "https://api.wynncraft.com/v3/guild/list/territory";
	private static final String ATHENA_URL = "https://athena.wynntils.com/cache/get/territoryList";
	private static final String SEASONS_URL = "https://api.wynncraft.com/v3/guild/seasons";
	private static final String LEADERBOARD_URL = "https://api.wynncraft.com/v3/leaderboards/guildSeason";
	private static final int HTTP_OK = 200;
	private static final int HTTP_TOO_MANY_REQUESTS = 429;
	private static final long TTL_MS = 10_000L;
	private static final long MIN_POLL_MS = 2_000L;
	private static final long ERROR_BACKOFF_MS = 15_000L;
	private static final long MAX_RETRY_AFTER_MS = 60_000L;
	// The request timeout stops at the response headers; a body that stalls mid-download would
	// otherwise hold IN_FLIGHT forever and freeze the map, so each whole fetch gets this deadline.
	private static final long FETCH_DEADLINE_S = 30L;
	private static final long FORCE_MIN_GAP_MS = 3_000L;
	/** Data older than this reads as "Delayed" even without an error. */
	public static final long STALE_AFTER_MS = 60_000L;
	private static final long ATHENA_TTL_MS = 5L * 60_000L;
	private static final long ATHENA_ERROR_BACKOFF_MS = 60_000L;
	// Colours are optional: a hung Athena must not hold up (or time out) the territory fetch.
	private static final long ATHENA_DEADLINE_S = 15L;
	private static final long SEASON_TTL_MS = 5L * 60_000L;
	private static final long SEASON_ERROR_BACKOFF_MS = 60_000L;
	private static final int SEASON_ROWS = 25;
	private static final int MAX_RESPONSE_BYTES = 4 * 1024 * 1024;
	private static final int MAX_SNAPSHOTS = 20;
	private static final long WARM_WINDOW_MS = 10L * 60_000L;

	private static final HttpClient HTTP = TlsPolicy.newHttpClientBuilder().connectTimeout(Duration.ofSeconds(10)).followRedirects(HttpClient.Redirect.NORMAL).build();

	private record Reading(String ownerUuid, long acquiredMs, boolean hq, String defence, Map<ResourceType, MapResource> resources) {
	}

	private record ObservationSnapshot(long totalKey, double phase, long capturedAtMs, Map<String, Reading> byName) {
	}

	private static final Object STATE_LOCK = new Object();
	private static final Deque<ObservationSnapshot> SNAPSHOTS = new ArrayDeque<>();
	private static String cachedTowerKey = "";
	private static Map<String, TowerEstimate> cachedTowers = Map.of();

	private static final AtomicBoolean IN_FLIGHT = new AtomicBoolean(false);
	private static final AtomicBoolean SEASON_IN_FLIGHT = new AtomicBoolean(false);
	private static volatile TerritoryMapSnapshot snapshot;
	private static volatile MapSeason season;
	private static volatile String lastError = "";
	private static volatile Map<String, String> guildColors = Map.of();
	private static volatile long lastAttemptAtMs = 0L;
	private static volatile long lastSuccessAtMs = 0L;
	private static volatile long nextAllowedFetchAtMs = 0L;
	private static volatile long lastAthenaSuccessAtMs = 0L;
	private static volatile long nextAllowedAthenaAtMs = 0L;
	private static volatile long lastSeasonSuccessAtMs = 0L;
	private static volatile long nextAllowedSeasonAtMs = 0L;
	private static volatile long keepWarmUntilMs = 0L;
	private static volatile long lastForceAtMs = 0L;
	private static volatile long rateLimitedUntilMs = 0L;

	public static TerritoryMapSnapshot snapshot() {
		return snapshot;
	}

	public static MapSeason season() {
		return season;
	}

	public static String error() {
		return lastError;
	}

	public static boolean isRefreshing() {
		return IN_FLIGHT.get() || SEASON_IN_FLIGHT.get();
	}

	/** Keep polling in the background for 10 minutes after the map is opened or closed. */
	public static void noteMapUsed() {
		keepWarmUntilMs = System.currentTimeMillis() + WARM_WINDOW_MS;
	}

	/** Stop background polling immediately (e.g. on disconnect). */
	public static void stopBackground() {
		keepWarmUntilMs = 0L;
	}

	/** Refresh live territory state while inside the 10-minute warm window after map use. */
	public static void tickBackground() {
		long until = keepWarmUntilMs;
		if (until == 0L) {
			return;
		}
		if (System.currentTimeMillis() > until) {
			keepWarmUntilMs = 0L;
			return;
		}
		requestRefresh(false);
	}

	/** Request an asynchronous refresh if due, coalescing concurrent callers. */
	public static void requestRefresh(boolean force) {
		long now = System.currentTimeMillis();
		if (force) {
			// A held R key or repeated clicks must not hammer the API, and a 429 is never forced through.
			if (now - lastForceAtMs < FORCE_MIN_GAP_MS || now < rateLimitedUntilMs) {
				return;
			}
			lastForceAtMs = now;
		}
		requestSeasonRefreshIfDue(force);
		if (!force && now < nextAllowedFetchAtMs) {
			return;
		}
		if (!force && nextAllowedFetchAtMs == 0L && snapshot != null && now - lastSuccessAtMs < TTL_MS) {
			return;
		}
		if (!force && now - lastAttemptAtMs < MIN_POLL_MS) {
			return;
		}
		if (!IN_FLIGHT.compareAndSet(false, true)) {
			return;
		}
		lastAttemptAtMs = now;

		CompletableFuture<HttpResponse<InputStream>> wynnFuture = HTTP.sendAsync(buildRequest(WYNN_URL), HttpResponse.BodyHandlers.ofInputStream());

		boolean fetchAthena = (guildColors.isEmpty() || now - lastAthenaSuccessAtMs >= ATHENA_TTL_MS) && now >= nextAllowedAthenaAtMs;
		CompletableFuture<Optional<Map<String, String>>> athenaFuture = fetchAthena ? HTTP.sendAsync(buildRequest(ATHENA_URL), HttpResponse.BodyHandlers.ofInputStream()).handle((resp, err) -> readAthenaColors(resp, err, now)).orTimeout(ATHENA_DEADLINE_S, TimeUnit.SECONDS).exceptionally(err -> {
			nextAllowedAthenaAtMs = now + ATHENA_ERROR_BACKOFF_MS;
			return Optional.empty();
		}) : CompletableFuture.completedFuture(Optional.empty());

		wynnFuture.thenCombine(athenaFuture, (wynnResp, maybeColors) -> {
			try (InputStream bodyStream = wynnResp.body()) {
				int status = wynnResp.statusCode();
				if (status != HTTP_OK) {
					handleHttpFailure(status, wynnResp.headers().firstValue("Retry-After").orElse(null));
					return null;
				}
				String body = readUtf8Bounded(bodyStream, MAX_RESPONSE_BYTES);
				long nowMs = System.currentTimeMillis();
				long ageSeconds = parseCacheAgeSeconds(wynnResp.headers().firstValue("Age").orElse(null));
				long capturedAtMs = ageSeconds >= 0L ? nowMs - ageSeconds * 1000L : nowMs;
				long nextDelayMs = ageSeconds >= 0L ? Math.max(2_000L, (10L - ageSeconds + 1L) * 1000L) : TTL_MS;
				Map<String, String> colors = maybeColors.orElse(guildColors);
				if (maybeColors.isPresent()) {
					guildColors = maybeColors.get();
					lastAthenaSuccessAtMs = nowMs;
				}
				List<MapTerritory> territories = TerritoryMapData.parseWynnTerritoryList(body, colors);
				if (territories.isEmpty()) {
					markFailure("Wynncraft API returned no territories", ERROR_BACKOFF_MS);
					return null;
				}
				publishSnapshot(territories, capturedAtMs, nextDelayMs);
			} catch (IOException | RuntimeException e) {
				LOGGER.debug("Territory map response read/parse failed", e);
				markFailure("Wynncraft API parse failed", ERROR_BACKOFF_MS);
			}
			return null;
		}).orTimeout(FETCH_DEADLINE_S, TimeUnit.SECONDS).whenComplete((ignored, err) -> {
			try {
				if (err != null) {
					LOGGER.debug("Territory map fetch failed", err);
					markFailure("Wynncraft API unreachable", ERROR_BACKOFF_MS);
				}
			} finally {
				IN_FLIGHT.set(false);
			}
		});
	}

	private static void requestSeasonRefreshIfDue(boolean force) {
		long now = System.currentTimeMillis();
		if (!force && season != null && now - lastSeasonSuccessAtMs < SEASON_TTL_MS) {
			return;
		}
		if (!force && now < nextAllowedSeasonAtMs) {
			return;
		}
		if (!SEASON_IN_FLIGHT.compareAndSet(false, true)) {
			return;
		}
		HTTP.sendAsync(buildRequest(SEASONS_URL), HttpResponse.BodyHandlers.ofInputStream()).thenCompose(resp -> {
			SeasonMeta meta = null;
			try (InputStream is = resp.body()) {
				if (resp.statusCode() == HTTP_OK) {
					meta = TerritoryMapData.parseCurrentSeason(readUtf8Bounded(is, MAX_RESPONSE_BYTES), System.currentTimeMillis());
				}
			} catch (IOException | RuntimeException e) {
				LOGGER.debug("Season list read/parse failed", e);
			}
			if (meta == null) {
				return CompletableFuture.completedFuture((MapSeason) null);
			}
			final SeasonMeta currentMeta = meta;
			return HTTP.sendAsync(buildRequest(LEADERBOARD_URL + currentMeta.number() + "?resultLimit=" + SEASON_ROWS), HttpResponse.BodyHandlers.ofInputStream()).thenApply(lbResp -> {
				try (InputStream lbIs = lbResp.body()) {
					if (lbResp.statusCode() != HTTP_OK) {
						return null;
					}
					List<SeasonStanding> standings = TerritoryMapData.parseSeasonStandings(readUtf8Bounded(lbIs, MAX_RESPONSE_BYTES), SEASON_ROWS);
					return standings.isEmpty() ? null : new MapSeason(currentMeta.number(), currentMeta.endsAtMs(), standings);
				} catch (IOException | RuntimeException e) {
					LOGGER.debug("Season leaderboard read/parse failed", e);
					return null;
				}
			});
		}).orTimeout(FETCH_DEADLINE_S, TimeUnit.SECONDS).whenComplete((loaded, err) -> {
			try {
				if (err == null && loaded != null) {
					season = loaded;
					lastSeasonSuccessAtMs = System.currentTimeMillis();
					nextAllowedSeasonAtMs = 0L;
				} else {
					if (err != null) {
						LOGGER.debug("Season leaderboard fetch failed", err);
					}
					nextAllowedSeasonAtMs = System.currentTimeMillis() + SEASON_ERROR_BACKOFF_MS;
				}
			} finally {
				SEASON_IN_FLIGHT.set(false);
			}
		});
	}

	private static HttpRequest buildRequest(String url) {
		return HttpRequest.newBuilder(URI.create(url)).header("User-Agent", "EdenMod").timeout(Duration.ofSeconds(12)).GET().build();
	}

	private static Optional<Map<String, String>> readAthenaColors(HttpResponse<InputStream> resp, Throwable err, long attemptAtMs) {
		if (err != null || resp == null) {
			nextAllowedAthenaAtMs = attemptAtMs + ATHENA_ERROR_BACKOFF_MS;
			return Optional.empty();
		}
		try (InputStream is = resp.body()) {
			if (resp.statusCode() != HTTP_OK) {
				nextAllowedAthenaAtMs = attemptAtMs + ATHENA_ERROR_BACKOFF_MS;
				return Optional.empty();
			}
			String body = readUtf8Bounded(is, MAX_RESPONSE_BYTES);
			Map<String, String> parsed = TerritoryMapData.parseAthenaGuildColors(body);
			if (parsed.isEmpty()) {
				nextAllowedAthenaAtMs = attemptAtMs + ATHENA_ERROR_BACKOFF_MS;
				return Optional.empty();
			}
			return Optional.of(parsed);
		} catch (IOException | RuntimeException e) {
			LOGGER.debug("Athena guild color fetch failed", e);
			nextAllowedAthenaAtMs = attemptAtMs + ATHENA_ERROR_BACKOFF_MS;
			return Optional.empty();
		}
	}

	private static long parseCacheAgeSeconds(String header) {
		if (header == null || header.isBlank()) {
			return -1L;
		}
		try {
			long age = Long.parseLong(header.trim());
			return (age >= 0L && age <= 10L) ? age : -1L;
		} catch (NumberFormatException ignored) {
			return -1L;
		}
	}

	private static void publishSnapshot(List<MapTerritory> territories, long capturedAtMs, long nextDelayMs) {
		Map<String, MapTerritory> byName = new HashMap<>(territories.size() * 2);
		for (MapTerritory t : territories) {
			byName.put(t.name(), t);
		}
		Map<String, MapTerritory> unmodifiableByName = Collections.unmodifiableMap(byName);
		Map<String, TowerEstimate> towers;
		synchronized (STATE_LOCK) {
			rememberSnapshotLocked(territories, capturedAtMs);
			towers = cachedTowersLocked(territories, unmodifiableByName);
		}
		long now = System.currentTimeMillis();
		snapshot = new TerritoryMapSnapshot(now, false, territories, unmodifiableByName, towers);
		lastSuccessAtMs = now;
		nextAllowedFetchAtMs = now + nextDelayMs;
		lastError = "";
	}

	private static void handleHttpFailure(int status, String retryAfterHeader) {
		long backoff = ERROR_BACKOFF_MS;
		if (status == HTTP_TOO_MANY_REQUESTS && retryAfterHeader != null) {
			try {
				long secs = Long.parseLong(retryAfterHeader.trim());
				backoff = Math.max(ERROR_BACKOFF_MS, Math.min(MAX_RETRY_AFTER_MS, secs * 1000L));
			} catch (NumberFormatException ignored) {
			}
		}
		if (status == HTTP_TOO_MANY_REQUESTS) {
			rateLimitedUntilMs = System.currentTimeMillis() + backoff;
		}
		markFailure("Wynncraft API HTTP " + status, backoff);
	}

	private static void markFailure(String message, long backoffMs) {
		long now = System.currentTimeMillis();
		nextAllowedFetchAtMs = now + backoffMs;
		lastError = message;
		TerritoryMapSnapshot prev = snapshot;
		if (prev != null && !prev.stale()) {
			snapshot = new TerritoryMapSnapshot(prev.updatedAtMs(), true, prev.territories(), prev.byName(), prev.towers());
		}
	}

	private static void rememberSnapshotLocked(List<MapTerritory> territories, long capturedAtMs) {
		long total = 0L;
		for (MapTerritory t : territories) {
			for (MapResource r : t.resources().values()) {
				total += r.stored();
			}
		}
		ObservationSnapshot tail = SNAPSHOTS.peekLast();
		if (tail != null && tail.totalKey() == total) {
			return;
		}
		Double phase = TerritoryTowerEstimator.resourcePhase(territories);
		if (phase == null) {
			return;
		}
		Map<String, Reading> byName = new HashMap<>(territories.size() * 2);
		for (MapTerritory t : territories) {
			byName.put(t.name(), new Reading(t.guild() != null ? t.guild().uuid() : null, t.acquiredMs(), t.hq(), t.defence(), t.resources()));
		}
		SNAPSHOTS.addLast(new ObservationSnapshot(total, phase, capturedAtMs, Collections.unmodifiableMap(byName)));
		while (SNAPSHOTS.size() > MAX_SNAPSHOTS) {
			SNAPSHOTS.removeFirst();
		}
	}

	private static Map<String, TowerEstimate> cachedTowersLocked(List<MapTerritory> territories, Map<String, MapTerritory> byName) {
		ObservationSnapshot tail = SNAPSHOTS.peekLast();
		long snapKey = tail != null ? tail.totalKey() : -1L;
		StringBuilder state = new StringBuilder(territories.size() * 24);
		state.append(snapKey).append(':');
		for (MapTerritory t : territories) {
			state.append(t.guild() != null ? t.guild().uuid() : "").append('|').append(t.acquiredMs()).append('|').append(t.hq()).append('|').append(t.defence()).append('|').append(t.treasury()).append(';');
		}
		String key = state.toString();
		if (!key.equals(cachedTowerKey)) {
			Map<String, TowerEstimate> towers = new HashMap<>(territories.size() * 2);
			for (MapTerritory t : territories) {
				String ownerUuid = t.guild() != null ? t.guild().uuid() : null;
				List<TowerObservation> obs = new ArrayList<>(SNAPSHOTS.size());
				for (ObservationSnapshot snap : SNAPSHOTS) {
					Reading past = snap.byName().get(t.name());
					if (past != null && java.util.Objects.equals(past.ownerUuid(), ownerUuid) && past.acquiredMs() == t.acquiredMs() && past.hq() == t.hq() && java.util.Objects.equals(past.defence(), t.defence())) {
						obs.add(new TowerObservation(snap.phase(), snap.capturedAtMs(), past.resources()));
					}
				}
				towers.put(t.name(), TerritoryTowerEstimator.estimateTower(t, byName, obs));
			}
			cachedTowers = Collections.unmodifiableMap(towers);
			cachedTowerKey = key;
		}
		return cachedTowers;
	}

	private static String readUtf8Bounded(InputStream is, int maxBytes) throws IOException {
		ByteArrayOutputStream out = new ByteArrayOutputStream(8192);
		byte[] buf = new byte[8192];
		int total = 0;
		int read;
		while ((read = is.read(buf)) != -1) {
			total += read;
			if (total > maxBytes) {
				throw new IOException("Response exceeded " + maxBytes + " bytes");
			}
			out.write(buf, 0, read);
		}
		return out.toString(StandardCharsets.UTF_8);
	}
}
