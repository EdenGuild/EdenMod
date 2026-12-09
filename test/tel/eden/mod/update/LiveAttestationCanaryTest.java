package tel.eden.mod.update;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;

/**
 * The one test that asks the real GitHub, so it is the one that notices when GitHub changes something the offline tests
 * cannot know about: a new intermediate certificate, a changed trust bundle or TUF layout, a new attestation format.
 *
 * <p>It takes the newest published releases of EdenMod and verifies each one's attestation the way a player's game does on a
 * fresh install: the real endpoints, an empty {@code edenmod/} folder, no cache. Every one must verify. It needs the network
 * and is rate-limited by GitHub, so it only runs when {@code EDENMOD_LIVE_ATTESTATION=1}; the {@code attestation canary}
 * workflow runs it every week and on changes to the updater, and the failure email is the alarm.
 */
@EnabledIfEnvironmentVariable(named = "EDENMOD_LIVE_ATTESTATION", matches = "1")
class LiveAttestationCanaryTest {
	private static final int RELEASES_CHECKED = 5;

	@TempDir
	Path dir;

	@Test
	void theNewestReleasesAllVerifyFromAFreshInstall() throws Exception {
		List<String[]> releases = newestReleases();
		assertFalse(releases.isEmpty(), "no release with a jar digest found");
		UpdateInstaller installer = new UpdateInstaller();
		List<String> failed = new ArrayList<>();
		for (String[] release : releases) {
			Path fresh = java.nio.file.Files.createTempDirectory(dir, "install");
			boolean verified;
			try {
				verified = installer.fetchVerifyAndSaveBundle(fresh.resolve("edenmod-" + release[0] + "-attestation.json"), release[1], release[0]);
			} catch (UpdateInstaller.Unavailable e) {
				failed.add(release[0] + " (could not be checked: " + e.getMessage() + ")");
				continue;
			}
			if (!verified) {
				failed.add(release[0] + " (rejected)");
			}
		}
		assertTrue(failed.isEmpty(), "these releases do not verify from a fresh install: " + failed);
	}

	/** {tag, sha256 hex} of the jar of each of the newest published releases. */
	private static List<String[]> newestReleases() throws Exception {
		HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("https://api.github.com/repos/EdenGuild/EdenMod/releases?per_page=15")).header("Accept", "application/vnd.github+json").header("User-Agent", "EdenMod-canary").timeout(Duration.ofSeconds(20));
		String token = System.getenv("GITHUB_TOKEN");
		if (token != null && !token.isBlank()) {
			request.header("Authorization", "Bearer " + token);
		}
		HttpResponse<String> resp = HttpClient.newHttpClient().send(request.GET().build(), HttpResponse.BodyHandlers.ofString());
		assertEquals(200, resp.statusCode(), "GitHub's release list");
		List<String[]> out = new ArrayList<>();
		for (var element : JsonParser.parseString(resp.body()).getAsJsonArray()) {
			JsonObject release = element.getAsJsonObject();
			if (release.get("draft").getAsBoolean() || out.size() >= RELEASES_CHECKED) {
				continue;
			}
			JsonArray assets = release.getAsJsonArray("assets");
			for (var asset : assets) {
				JsonObject a = asset.getAsJsonObject();
				String name = a.get("name").getAsString();
				if (name.endsWith(".jar") && !name.endsWith("-sources.jar") && a.has("digest") && !a.get("digest").isJsonNull() && a.get("digest").getAsString().startsWith("sha256:")) {
					out.add(new String[]{release.get("tag_name").getAsString(), a.get("digest").getAsString().substring("sha256:".length())});
					break;
				}
			}
		}
		return out;
	}
}
