package tel.eden.mod.auth;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.util.Util;
import tel.eden.mod.EdenLogger;
import tel.eden.mod.net.TlsPolicy;

/**
 * Drives the browser link flow: {@code POST /auth/start} -> open the authorization
 * URL in the player's browser -> poll {@code GET /auth/status} until COMPLETE.
 *
 * <p>Runs on a daemon thread so the game is never blocked.
 */
public final class AuthFlow {
	private static final EdenLogger LOGGER = EdenLogger.get();
	private static final String MOD_VERSION = FabricLoader.getInstance().getModContainer("edenmod").map(c -> c.getMetadata().getVersion().getFriendlyString()).orElse("unknown");
	private static final int POLL_ATTEMPTS = 150; // 150 * 2s = 5 minutes
	private static final long POLL_INTERVAL_MS = 2000L;

	/** Result callback for the link flow. */
	public interface Callback {
		void onSuccess();

		void onError(String message);
	}

	private final HttpClient http = TlsPolicy.newHttpClientBuilder().connectTimeout(Duration.ofSeconds(10)).build();

	/** Begin a link flow against {@code backendBaseUrl} (an https:// URL). */
	public void begin(String backendBaseUrl, Callback callback) {
		Thread thread = new Thread(() -> run(backendBaseUrl, callback), "edenmod-auth");
		thread.setDaemon(true);
		thread.start();
	}

	private void run(String backendBaseUrl, Callback callback) {
		String base = backendBaseUrl.strip();
		if (!base.startsWith("https://")) {
			callback.onError("Backend URL must be https.");
			return;
		}
		if (base.endsWith("/")) {
			base = base.substring(0, base.length() - 1);
		}
		try {
			JsonObject start = postJson(base + "/auth/start");
			String authorizationUrl = start.get("authorizationUrl").getAsString();
			String pollToken = start.get("pollToken").getAsString();
			// Never hand an arbitrary scheme to the OS protocol handler: a hostile or
			// compromised backend could return e.g. ms-msdt:/file:/search-ms: and turn
			// "open in browser" into local code execution. Only ever open https.
			URI authUri = URI.create(authorizationUrl);
			if (authUri.getScheme() == null || !authUri.getScheme().equalsIgnoreCase("https")) {
				callback.onError("Backend returned a non-https authorization URL; refusing to open it.");
				return;
			}
			com.mojang.blaze3d.Blaze3D.openUri(authUri);
			pollUntilComplete(base, pollToken, callback);
		} catch (Exception e) {
			LOGGER.warn("Link flow failed", e);
			callback.onError("Linking failed: " + e.getMessage());
		}
	}

	private void pollUntilComplete(String base, String pollToken, Callback callback) throws Exception {
		for (int attempt = 0; attempt < POLL_ATTEMPTS; attempt++) {
			String encodedToken = URLEncoder.encode(pollToken, StandardCharsets.UTF_8);
			HttpResponse<String> response = http.send(HttpRequest.newBuilder(URI.create(base + "/auth/status?token=" + encodedToken)).GET().build(), HttpResponse.BodyHandlers.ofString());
			if (response.statusCode() == 200) {
				JsonObject body = JsonParser.parseString(response.body()).getAsJsonObject();
				if ("COMPLETE".equals(stringOrEmpty(body, "status"))) {
					callback.onSuccess();
					return;
				}
			}
			Thread.sleep(POLL_INTERVAL_MS);
		}
		callback.onError("Linking timed out. Please try again.");
	}

	private JsonObject postJson(String url) throws Exception {
		HttpResponse<String> response = http.send(HttpRequest.newBuilder(URI.create(url)).header("Content-Type", "application/json").header("X-Mod-Version", MOD_VERSION).POST(HttpRequest.BodyPublishers.ofString("{}")).build(), HttpResponse.BodyHandlers.ofString());
		if (response.statusCode() != 200) {
			throw new IllegalStateException("auth/start returned " + response.statusCode());
		}
		return JsonParser.parseString(response.body()).getAsJsonObject();
	}

	private static String stringOrEmpty(JsonObject obj, String key) {
		return obj.has(key) && !obj.get(key).isJsonNull() ? obj.get(key).getAsString() : "";
	}
}
