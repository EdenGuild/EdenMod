package tel.eden.mod.update;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import net.fabricmc.loader.api.FabricLoader;
import tel.eden.mod.EdenLogger;
import tel.eden.mod.net.TlsPolicy;

/**
 * Checks the EdenMod GitHub repo for a release newer than the installed version.
 *
 * <p>Queries the public release list (no auth), reads each release's
 * {@code tag_name} and (non-sources) jar asset, and compares the version to the one Fabric reports for this mod. The
 * Minecraft version a release is built for is part of that version. Network/parse failures resolve to "no update" so
 * a checker hiccup never disrupts play.
 */
public final class UpdateChecker {
	private static final EdenLogger LOGGER = EdenLogger.get();
	private static final String MOD_ID = "edenmod";
	private static final String RELEASES_API = "https://api.github.com/repos/EdenGuild/EdenMod/releases?per_page=20";
	private static final int HTTP_OK = 200;

	private final HttpClient http = TlsPolicy.newHttpClientBuilder().connectTimeout(Duration.ofSeconds(10)).followRedirects(HttpClient.Redirect.NORMAL).build();

	/**
	 * Days until the embedded Fulcio root cert expires. Negative when already expired.
	 * Exposes the package-private {@link FulcioTrust} check to callers in other packages.
	 */
	public static long fulcioCertDaysLeft() {
		return FulcioTrust.rootDaysUntilExpiry();
	}

	/** The installed mod version (e.g. {@code "1.0.3"}), or null if unknown. */
	public static String currentVersion() {
		return FabricLoader.getInstance().getModContainer(MOD_ID).map(c -> c.getMetadata().getVersion().getFriendlyString()).orElse(null);
	}

	/** The Minecraft version this game runs, as Fabric reports it (e.g. {@code "26.4"}), or null if unknown. */
	public static String runningMinecraft() {
		return FabricLoader.getInstance().getModContainer("minecraft").map(c -> c.getMetadata().getVersion().getFriendlyString()).orElse(null);
	}

	/** One GitHub release as far as the update check cares. */
	record Release(String version, boolean prerelease, String jarUrl, String pageUrl) {
	}

	/**
	 * The release to offer, or empty if there is nothing newer. Looks at every newer release, not only GitHub's "latest": the
	 * newest one built for this Minecraft version is offered for install; if the only newer releases are for another
	 * Minecraft version, the newest of those is returned so the player can be told, with {@link UpdateInfo#installableOn}
	 * false. Pre-releases are not offered (unless the jar was built with {@code -PofferPrereleaseUpdates=true}). Only releases named in the standard format ({@link EdenVersion}) are considered, and only when the installed
	 * version is one too (a development build has no version to compare).
	 */
	static Optional<UpdateInfo> select(List<Release> releases, String current, String runningMinecraft) {
		return select(releases, current, runningMinecraft, BuildFlags.offerPrereleaseUpdates());
	}

	/** As above; {@code offerPrereleases} also admits alpha, beta and rc releases (a local build flag, see {@link BuildFlags}). */
	static Optional<UpdateInfo> select(List<Release> releases, String current, String runningMinecraft, boolean offerPrereleases) {
		Optional<EdenVersion> installed = EdenVersion.parse(current);
		if (installed.isEmpty()) {
			return Optional.empty();
		}
		List<EdenVersion> newer = new ArrayList<>();
		Map<EdenVersion, Release> byVersion = new HashMap<>();
		for (Release release : releases) {
			// The version's text ends up in chat, so only the standard format is let through. GitHub's own pre-release flag
			// is honoured on top of the name.
			Optional<EdenVersion> version = EdenVersion.parse(release.version());
			if (version.isPresent() && (offerPrereleases || !release.prerelease() && !version.get().isPreRelease()) && release.jarUrl() != null && version.get().compareTo(installed.get()) > 0) {
				newer.add(version.get());
				byVersion.put(version.get(), release);
			}
		}
		newer.sort(Comparator.reverseOrder());
		UpdateInfo otherMinecraft = null;
		for (EdenVersion version : newer) {
			Release release = byVersion.get(version);
			UpdateInfo info = new UpdateInfo(release.version(), release.jarUrl(), release.pageUrl());
			if (version.runsOn(runningMinecraft)) {
				return Optional.of(info);
			}
			if (otherMinecraft == null) {
				otherMinecraft = info;
			}
		}
		return Optional.ofNullable(otherMinecraft);
	}

	/** The release to offer if there is a newer one, else empty. See {@link #select}. */
	public Optional<UpdateInfo> check() {
		try {
			String current = currentVersion();
			if (current == null) {
				return Optional.empty();
			}
			HttpResponse<String> resp = get(RELEASES_API);
			if (resp.statusCode() != HTTP_OK) {
				LOGGER.debug("Update check returned HTTP {}", resp.statusCode());
				return Optional.empty();
			}
			List<Release> releases = new ArrayList<>();
			for (var element : JsonParser.parseString(resp.body()).getAsJsonArray()) {
				JsonObject release = element.getAsJsonObject();
				if (release.has("draft") && release.get("draft").getAsBoolean()) {
					continue;
				}
				String tag = release.has("tag_name") ? release.get("tag_name").getAsString() : "";
				String version = tag.startsWith("v") ? tag.substring(1) : tag;
				boolean prerelease = release.has("prerelease") && release.get("prerelease").getAsBoolean();
				String pageUrl = release.has("html_url") ? release.get("html_url").getAsString() : "";
				releases.add(new Release(version, prerelease, findJarAsset(release), pageUrl));
			}
			return select(releases, current, runningMinecraft());
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			return Optional.empty();
		} catch (Exception e) {
			LOGGER.debug("Update check failed", e);
			return Optional.empty();
		}
	}

	private HttpResponse<String> get(String url) throws java.io.IOException, InterruptedException {
		return http.send(HttpRequest.newBuilder(URI.create(url)).header("Accept", "application/vnd.github+json").header("User-Agent", "EdenMod-updater").timeout(Duration.ofSeconds(15)).GET().build(), HttpResponse.BodyHandlers.ofString());
	}

	private static String findJarAsset(JsonObject release) {
		if (!release.has("assets") || !release.get("assets").isJsonArray()) {
			return null;
		}
		JsonArray assets = release.getAsJsonArray("assets");
		for (var element : assets) {
			JsonObject asset = element.getAsJsonObject();
			String name = asset.has("name") ? asset.get("name").getAsString() : "";
			if (name.endsWith(".jar") && !name.endsWith("-sources.jar") && asset.has("browser_download_url")) {
				return asset.get("browser_download_url").getAsString();
			}
		}
		return null;
	}
}
