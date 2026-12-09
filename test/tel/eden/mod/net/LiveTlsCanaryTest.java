package tel.eden.mod.net;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/**
 * Early warning for the pin on {@code eden.tel}, which only accepts chains that lead to one of Let's Encrypt's root keys.
 * If Let's Encrypt starts issuing from a root we do not pin, every player's connection to the bridge fails until they update
 * the mod. Let's Encrypt announces a new root well before it issues from it, so these checks run weekly against the real
 * internet (see {@code live-canary.yml}) and are skipped unless {@code EDENMOD_LIVE_CANARY=1}.
 */
@EnabledIfEnvironmentVariable(named = "EDENMOD_LIVE_CANARY", matches = "1")
class LiveTlsCanaryTest {
	private static final String LETS_ENCRYPT = "https://letsencrypt.org";
	/** A root's own certificate on the page: not a cross-signed copy ({@code -cross-signed}, {@code root-ye-by-x2}) and not an intermediate. */
	private static final Pattern ROOT_LINK = Pattern.compile("href=\"(/certs/[^\"]*root[^\"]*\\.pem)\"", Pattern.CASE_INSENSITIVE);

	private static final HttpClient HTTP = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL).connectTimeout(Duration.ofSeconds(20)).build();

	/** Every root Let's Encrypt lists is one we pin, so a root they announce is noticed before they issue from it. */
	@Test
	void everyRootLetsEncryptPublishesIsPinned() throws Exception {
		String page = get(LETS_ENCRYPT + "/certificates/");
		List<String> links = new ArrayList<>();
		Matcher m = ROOT_LINK.matcher(page);
		while (m.find()) {
			String path = m.group(1);
			if (!path.toLowerCase().contains("cross") && !path.toLowerCase().contains("-by-") && !links.contains(path)) {
				links.add(path);
			}
		}
		// If the page is redesigned this finds nothing or little; that must fail loudly, never pass quietly.
		assertTrue(links.size() >= 4, "found only " + links + " on letsencrypt.org/certificates/ - has the page changed?");

		List<String> unpinned = new ArrayList<>();
		for (String path : links) {
			X509Certificate root = (X509Certificate) CertificateFactory.getInstance("X.509").generateCertificate(new ByteArrayInputStream(get(LETS_ENCRYPT + path).getBytes(java.nio.charset.StandardCharsets.US_ASCII)));
			boolean selfSigned = root.getSubjectX500Principal().equals(root.getIssuerX500Principal());
			if (selfSigned && !TlsPolicy.PINNED_ROOT_SPKI_SHA256.contains(TlsPolicy.spkiSha256(root))) {
				unpinned.add(root.getSubjectX500Principal().getName() + " (" + TlsPolicy.spkiSha256(root) + ", " + path + ")");
			}
		}
		assertEquals(List.of(), unpinned, "Let's Encrypt publishes roots that TlsPolicy.PINNED_ROOT_SPKI_SHA256 lacks: add them before the bridge's certificate moves to one");
	}

	/** The chain the bridge serves today passes our own policy, pin included. */
	@Test
	void theBridgeServesAChainThePinAccepts() throws Exception {
		HttpClient client = TlsPolicy.newHttpClientBuilder().connectTimeout(Duration.ofSeconds(20)).build();
		// Any HTTP answer will do; a TLS failure throws.
		client.send(HttpRequest.newBuilder(URI.create("https://bridge.eden.tel/")).timeout(Duration.ofSeconds(20)).GET().build(), HttpResponse.BodyHandlers.discarding());
	}

	private static String get(String url) throws Exception {
		HttpResponse<String> resp = HTTP.send(HttpRequest.newBuilder(URI.create(url)).header("User-Agent", "EdenMod-canary").timeout(Duration.ofSeconds(20)).GET().build(), HttpResponse.BodyHandlers.ofString());
		assertEquals(200, resp.statusCode(), url);
		return resp.body();
	}
}
