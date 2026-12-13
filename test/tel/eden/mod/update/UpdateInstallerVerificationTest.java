package tel.eden.mod.update;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.cert.X509Certificate;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tel.eden.mod.TestResources;
import tel.eden.mod.update.UpdateInstaller.Endpoints;

/**
 * The whole attestation check of a jar, from asking GitHub to the verdict, against a local stand-in for GitHub's three
 * services, fed with real data: the 1.6.8 release's attestation, GitHub's trust bundle as it is after the November 2026
 * rotation (which no longer lists the intermediate 1.6.8 was signed under) and its trusted root (which keeps every
 * intermediate it ever used).
 *
 * <p>That is the situation a future rotation will recreate, so these tests are the replay of it. The certificates are the
 * fixtures of {@link SigstoreVerifyTest}.
 */
class UpdateInstallerVerificationTest {
	private static final String SHA_1_6_8 = "84c80ab2ca7f6044a24bbe2b3bd72c1a05e801539c402ea7408faf2f981b4fec";
	/** 1.6.9 was signed after GitHub renewed its release signer under the new l1, unlike every release before it. */
	private static final String SHA_1_6_9 = "3b3b97b850ab6658904c5258d7f98438e172eb5d442f36b3ba7a40b4563d4f44";
	private static final String BUNDLE_FILE = "edenmod-1.6.8-attestation.json";
	private static final String CACHE_FILE = "fulcio_intermediates.pem";

	@TempDir
	Path dir;

	private HttpServer server;
	private String base;
	/** Paths asked, in order. */
	private final List<String> requests = new CopyOnWriteArrayList<>();
	/** Path to {status, body}; a path not listed is a 404. */
	private final Map<String, Object[]> routes = new ConcurrentHashMap<>();

	private String trustedRoot;

	@BeforeEach
	void startGitHub() throws Exception {
		trustedRoot = fixture("github-trusted-root.json");
		server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		server.createContext("/", exchange -> {
			String path = exchange.getRequestURI().getPath();
			requests.add(path);
			Object[] route = routes.get(path);
			int status = route == null ? 404 : (int) route[0];
			byte[] body = route == null ? new byte[0] : ((String) route[1]).getBytes(StandardCharsets.UTF_8);
			exchange.sendResponseHeaders(status, body.length == 0 ? -1 : body.length);
			if (body.length > 0) {
				exchange.getResponseBody().write(body);
			}
			exchange.close();
		});
		server.start();
		base = "http://127.0.0.1:" + server.getAddress().getPort();

		serveAttestation(SHA_1_6_8, fixture("bundle-1.6.8.json"));
		serveTrustBundle(pemOf(fixture("fulcio-trustbundle-2026-11.pem")));
		serveTuf(trustedRoot, sha256(trustedRoot));
	}

	@AfterEach
	void stopGitHub() {
		server.stop(0);
	}

	private UpdateInstaller installer() {
		return installer(base);
	}

	private UpdateInstaller installer(String origin) {
		HttpClient http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(Duration.ofSeconds(2)).build();
		return new UpdateInstaller(http, new Endpoints(origin + "/attestations/sha256:", origin + "/trustBundle", origin + "/tuf/"));
	}

	private boolean fetchVerifyAndSave(UpdateInstaller installer, String sha) throws UpdateInstaller.Unavailable {
		return installer.fetchVerifyAndSaveBundle(dir.resolve(BUNDLE_FILE), sha, "1.6.8");
	}

	// ── the rotation replay ───────────────────────────────────────────────────

	@Test
	void aReleaseSignedBeforeTheRotationIsVerifiedThroughTheTufHistory() throws Exception {
		assertTrue(fetchVerifyAndSave(installer(), SHA_1_6_8));

		assertTrue(Files.isRegularFile(dir.resolve(BUNDLE_FILE)), "the verified bundle is kept for the next launch");
		assertTrue(Files.readString(dir.resolve(CACHE_FILE)).contains("BEGIN CERTIFICATE"), "and so is the intermediate it needed");
		// Cheapest source first: the attestation, then the current trust bundle (no help), then the TUF repository.
		assertEquals(List.of("/attestations/sha256:" + SHA_1_6_8, "/trustBundle", "/tuf/timestamp.json", "/tuf/85.snapshot.json", "/tuf/11.targets.json", "/tuf/targets/" + sha256(trustedRoot) + ".trusted_root.json"), requests);
	}

	@Test
	void theNextVerificationOfTheSavedBundleNeedsNoNetwork() throws Exception {
		assertTrue(fetchVerifyAndSave(installer(), SHA_1_6_8));
		requests.clear();

		JsonObject saved = JsonParser.parseString(Files.readString(dir.resolve(BUNDLE_FILE))).getAsJsonObject();
		installer().verifyAnyBundle(List.of(saved), SHA_1_6_8, "1.6.8", dir);
		assertEquals(List.of(), requests);

		// Not even a GitHub that is gone gets in the way.
		installer("http://127.0.0.1:1").verifyAnyBundle(List.of(saved), SHA_1_6_8, "1.6.8", dir);
	}

	@Test
	void aTrustBundleThatStillHoldsTheIssuerNeedsNoTufRepository() throws Exception {
		serveTrustBundle(allPems(trustedRoot));
		assertTrue(fetchVerifyAndSave(installer(), SHA_1_6_8));
		assertFalse(requests.stream().anyMatch(p -> p.startsWith("/tuf/")), requests.toString());
	}

	@Test
	void anUnreachableTrustBundleDoesNotStopTheTufHistoryFromBeingUsed() throws Exception {
		routes.put("/trustBundle", new Object[]{503, "unavailable"});
		assertTrue(fetchVerifyAndSave(installer(), SHA_1_6_8));
	}

	// ── the cache of an older install ─────────────────────────────────────────

	/** The state of a player who ran 1.6.7 or 1.6.8 since before the rotation: a valid but outdated pair of intermediates on disk. */
	@Test
	void aCachedPairThatPredatesTheRotationDoesNotStopTheCurrentChainFromBeingUsed() throws Exception {
		serveAttestation(SHA_1_6_9, fixture("bundle-1.6.9.json"));
		String oldPair = pem("fulcio_inter2.b64") + pem("fulcio_inter.b64");
		Files.writeString(dir.resolve(CACHE_FILE), oldPair);

		assertTrue(fetchVerifyAndSave(installer(), SHA_1_6_9));

		assertEquals(List.of("/attestations/sha256:" + SHA_1_6_9, "/trustBundle"), requests, "the current trust bundle is enough, no TUF history needed");
		assertEquals(3, Files.readString(dir.resolve(CACHE_FILE)).split("BEGIN CERTIFICATE", -1).length - 1, "the cache keeps the old pair and gains the new l1");
	}

	@Test
	void aCacheThatIsNotAPemFileIsIgnored() throws Exception {
		Files.writeString(dir.resolve(CACHE_FILE), "this is not a certificate\n");
		assertTrue(fetchVerifyAndSave(installer(), SHA_1_6_8));
	}

	@Test
	void anInstallFromBeforeTheRotationStillVerifiesTheLaterReleaseThroughTheCache() throws Exception {
		serveAttestation(SHA_1_6_9, fixture("bundle-1.6.9.json"));
		assertTrue(fetchVerifyAndSave(installer(), SHA_1_6_9));
		requests.clear();
		// The cache from that run now answers for 1.6.9 and, together with the TUF history it was seeded from, 1.6.8 as well.
		JsonObject saved = JsonParser.parseString(Files.readString(dir.resolve(BUNDLE_FILE))).getAsJsonObject();
		installer("http://127.0.0.1:1").verifyAnyBundle(List.of(saved), SHA_1_6_9, "1.6.9", dir);
		assertEquals(List.of(), requests);
	}

	// ── what is and is not a verdict ──────────────────────────────────────────

	@Test
	void aTufRepositoryThatCannotBeReadLeavesTheQuestionOpen() {
		routes.put("/tuf/timestamp.json", new Object[]{503, "unavailable"});
		assertThrows(UpdateInstaller.Unavailable.class, () -> fetchVerifyAndSave(installer(), SHA_1_6_8));
		assertFalse(Files.exists(dir.resolve(BUNDLE_FILE)), "nothing is saved without a verdict");
	}

	@Test
	void aTrustedRootThatDoesNotMatchItsMetadataHashLeavesTheQuestionOpen() {
		serveTuf(trustedRoot, "0".repeat(64));
		routes.put("/tuf/targets/" + "0".repeat(64) + ".trusted_root.json", new Object[]{200, trustedRoot});
		assertThrows(UpdateInstaller.Unavailable.class, () -> fetchVerifyAndSave(installer(), SHA_1_6_8));
	}

	@Test
	void aTufRepositoryThatAnswersWithoutTheIssuerIsARejection() throws Exception {
		// An answer is a verdict: the repository holds every intermediate, so a signer it lacks is not GitHub's.
		String noIntermediates = trustedRootWithout("Fulcio Intermediate");
		serveTuf(noIntermediates, sha256(noIntermediates));
		assertFalse(fetchVerifyAndSave(installer(), SHA_1_6_8));
	}

	@Test
	void aJarGitHubHasNoAttestationForIsRejected() throws Exception {
		assertFalse(fetchVerifyAndSave(installer(), "f".repeat(64)));
		assertFalse(Files.exists(dir.resolve(BUNDLE_FILE)));
	}

	@Test
	void anAttestationForAnotherJarIsRejected() throws Exception {
		String other = "e".repeat(64);
		serveAttestation(other, fixture("bundle-1.6.8.json"));
		assertFalse(fetchVerifyAndSave(installer(), other), "the attestation names 1.6.8's hash, not this one");
	}

	@Test
	void githubBeingRateLimitedDownOrUnreachableIsNotAVerdict() {
		for (int status : new int[]{403, 429, 500, 503}) {
			routes.put("/attestations/sha256:" + SHA_1_6_8, new Object[]{status, "{}"});
			assertThrows(UpdateInstaller.Unavailable.class, () -> fetchVerifyAndSave(installer(), SHA_1_6_8), "HTTP " + status);
		}
		assertThrows(UpdateInstaller.Unavailable.class, () -> fetchVerifyAndSave(installer("http://127.0.0.1:1"), SHA_1_6_8), "connection refused");
		routes.put("/attestations/sha256:" + SHA_1_6_8, new Object[]{200, "not json"});
		assertThrows(UpdateInstaller.Unavailable.class, () -> fetchVerifyAndSave(installer(), SHA_1_6_8), "an unreadable reply");
	}

	// ── the stand-in ──────────────────────────────────────────────────────────

	private void serveAttestation(String sha, String bundleJson) {
		JsonObject entry = new JsonObject();
		entry.add("bundle", JsonParser.parseString(bundleJson));
		JsonArray attestations = new JsonArray();
		attestations.add(entry);
		JsonObject body = new JsonObject();
		body.add("attestations", attestations);
		routes.put("/attestations/sha256:" + sha, new Object[]{200, body.toString()});
	}

	private void serveTrustBundle(List<String> pems) {
		JsonArray certs = new JsonArray();
		pems.forEach(certs::add);
		JsonObject chain = new JsonObject();
		chain.add("certificates", certs);
		JsonArray chains = new JsonArray();
		chains.add(chain);
		JsonObject body = new JsonObject();
		body.add("chains", chains);
		routes.put("/trustBundle", new Object[]{200, body.toString()});
	}

	/** GitHub's TUF repository: timestamp, snapshot and targets metadata, and the trusted root they name by hash. */
	private void serveTuf(String root, String sha256Named) {
		routes.put("/tuf/timestamp.json", new Object[]{200, "{\"signed\":{\"meta\":{\"snapshot.json\":{\"version\":85}}}}"});
		routes.put("/tuf/85.snapshot.json", new Object[]{200, "{\"signed\":{\"meta\":{\"targets.json\":{\"version\":11}}}}"});
		routes.put("/tuf/11.targets.json", new Object[]{200, "{\"signed\":{\"targets\":{\"trusted_root.json\":{\"hashes\":{\"sha256\":\"" + sha256Named + "\"}}}}}"});
		routes.put("/tuf/targets/" + sha256Named + ".trusted_root.json", new Object[]{200, root});
	}

	// ── data ──────────────────────────────────────────────────────────────────

	private static String fixture(String name) {
		return TestResources.text(SigstoreVerifyTest.class, name);
	}

	/** A PEM block of the base64 DER file {@code name}. */
	private static String pem(String name) {
		return "-----BEGIN CERTIFICATE-----\n" + fixture(name).strip() + "\n-----END CERTIFICATE-----\n";
	}

	private static String sha256(String text) throws Exception {
		return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
	}

	/** The PEM blocks of a PEM bundle. */
	private static List<String> pemOf(String bundle) {
		List<String> out = new ArrayList<>();
		for (String block : bundle.split("(?<=-----END CERTIFICATE-----)\\s*")) {
			if (block.contains("BEGIN CERTIFICATE")) {
				out.add(block.strip() + "\n");
			}
		}
		return out;
	}

	private static List<String> allPems(String trustedRootJson) throws Exception {
		List<String> out = new ArrayList<>();
		for (X509Certificate cert : UpdateInstaller.trustedRootCerts(trustedRootJson)) {
			out.add("-----BEGIN CERTIFICATE-----\n" + Base64.getMimeEncoder(64, "\n".getBytes(StandardCharsets.US_ASCII)).encodeToString(cert.getEncoded()) + "\n-----END CERTIFICATE-----\n");
		}
		return out;
	}

	/** The trusted root with every certificate whose subject mentions {@code what} taken out. */
	private static String trustedRootWithout(String what) throws Exception {
		JsonObject root = JsonParser.parseString(fixture("github-trusted-root.json")).getAsJsonObject();
		for (var authority : root.getAsJsonArray("certificateAuthorities")) {
			JsonArray kept = new JsonArray();
			for (var cert : authority.getAsJsonObject().getAsJsonObject("certChain").getAsJsonArray("certificates")) {
				byte[] der = Base64.getDecoder().decode(cert.getAsJsonObject().get("rawBytes").getAsString());
				X509Certificate parsed = (X509Certificate) java.security.cert.CertificateFactory.getInstance("X.509").generateCertificate(new java.io.ByteArrayInputStream(der));
				if (!parsed.getSubjectX500Principal().getName().contains(what)) {
					kept.add(cert);
				}
			}
			authority.getAsJsonObject().getAsJsonObject("certChain").add("certificates", kept);
		}
		return root.toString();
	}
}
