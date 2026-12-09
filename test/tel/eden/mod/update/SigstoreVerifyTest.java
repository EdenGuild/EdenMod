package tel.eden.mod.update;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Date;
import java.util.List;
import org.junit.jupiter.api.Test;
import tel.eden.mod.TestResources;

/**
 * The updater's Sigstore check against GitHub's real attestations for released jars.
 * Certificates are checked at signing time, so the fixtures don't expire.
 *
 * <p>1.6.5 was signed through an l2 intermediate, 1.6.8 directly by l1; GitHub then rotated
 * both intermediates (Nov 2026), which is what the rotation tests pin down.
 */
class SigstoreVerifyTest {

	private static final String SHA_1_6_5 = "15c8661151c3e64d549a6aeba73dd1dff2b62db4406eee6e45afc93ba2ca8343";
	private static final String SHA_1_6_8 = "84c80ab2ca7f6044a24bbe2b3bd72c1a05e801539c402ea7408faf2f981b4fec";

	@Test
	void acceptsTheRealReleaseAttestation() throws Exception {
		assertDoesNotThrow(() -> UpdateInstaller.verifySigstoreBundle(bundle("bundle-1.6.5.json"), SHA_1_6_5, "1.6.5", fixturePool()));
	}

	@Test
	void theTrustedRootHoldsTheHistoryThatVerifiesEveryReleasedJar() throws Exception {
		List<X509Certificate> history = trustedRoot();
		assertDoesNotThrow(() -> UpdateInstaller.verifySigstoreBundle(bundle("bundle-1.6.5.json"), SHA_1_6_5, "1.6.5", history));
		assertDoesNotThrow(() -> UpdateInstaller.verifySigstoreBundle(bundle("bundle-1.6.8.json"), SHA_1_6_8, "1.6.8", history));
	}

	/** The reported "Boot attestation failure": 1.6.8's signer vanished from the live trust bundle. */
	@Test
	void theLiveTrustBundleAloneCannotVerifyAReleaseSignedBeforeTheRotation() throws Exception {
		List<X509Certificate> postRotation = pem("fulcio-trustbundle-2026-11.pem");
		assertThrows(UpdateInstaller.IssuerNotFoundException.class, () -> UpdateInstaller.verifySigstoreBundle(bundle("bundle-1.6.8.json"), SHA_1_6_8, "1.6.8", postRotation));
	}

	@Test
	void theTrustedRootCoversTheCurrentChainToo() throws Exception {
		List<X509Certificate> history = trustedRoot();
		for (X509Certificate live : pem("fulcio-trustbundle-2026-11.pem")) {
			assertTrue(history.contains(live), "the trusted root misses " + live.getSubjectX500Principal() + " valid from " + live.getNotBefore());
		}
	}

	@Test
	void anythingInThePoolIsOnlyUsedIfItChainsToTheCommittedRoot() throws Exception {
		// A certificate authority of someone else, in the same trusted-root file, never makes a chain.
		List<X509Certificate> pool = new ArrayList<>(trustedRoot());
		pool.removeIf(c -> c.getSubjectX500Principal().getName().contains("Fulcio Intermediate"));
		assertFalse(pool.isEmpty(), "the roots are still there");
		assertThrows(UpdateInstaller.IssuerNotFoundException.class, () -> UpdateInstaller.verifySigstoreBundle(bundle("bundle-1.6.8.json"), SHA_1_6_8, "1.6.8", pool));
	}

	@Test
	void anIntermediateUsedOutsideItsValidityIsNotAChain() throws Exception {
		// Signed in Jun 2026, so any l1/l2 that only came into force in Nov 2026 must not count.
		List<X509Certificate> onlyLater = new ArrayList<>();
		for (X509Certificate cert : trustedRoot()) {
			if (cert.getNotBefore().after(new Date(1_790_000_000_000L))) {
				onlyLater.add(cert);
			}
		}
		assertFalse(onlyLater.isEmpty());
		assertThrows(UpdateInstaller.IssuerNotFoundException.class, () -> UpdateInstaller.verifySigstoreBundle(bundle("bundle-1.6.8.json"), SHA_1_6_8, "1.6.8", onlyLater));
	}

	@Test
	void readsGitHubsTufMetadata() {
		String timestamp = "{\"signed\": {\"meta\": {\"snapshot.json\": {\"version\": 85}}}}";
		String snapshot = "{\"signed\": {\"meta\": {\"targets.json\": {\"version\": 11}}}}";
		String sha = "4e8b69449ee442962b292ec1826d30d88b38790a2c4a2c9df4ca1bffdfbd1d61";
		String targets = "{\"signed\": {\"targets\": {\"trusted_root.json\": {\"length\": 36910, \"hashes\": {\"sha256\": \"" + sha + "\"}}}}}";
		assertEquals(85, UpdateInstaller.tufMetaVersion(timestamp, "snapshot.json"));
		assertEquals(11, UpdateInstaller.tufMetaVersion(snapshot, "targets.json"));
		assertEquals(sha, UpdateInstaller.tufTargetSha256(targets, "trusted_root.json"));
		assertThrows(RuntimeException.class, () -> UpdateInstaller.tufTargetSha256(targets.replace(sha, "../../etc/passwd"), "trusted_root.json"), "the hash ends up in a URL");
	}

	@Test
	void returnsTheChainItUsed() throws Exception {
		List<X509Certificate> chain = UpdateInstaller.verifySigstoreBundle(bundle("bundle-1.6.8.json"), SHA_1_6_8, "1.6.8", trustedRoot());
		assertEquals(1, chain.size());
		assertTrue(chain.get(0).getSubjectX500Principal().getName().contains("Fulcio Intermediate l1"));
	}

	@Test
	void rejectsAJarWithADifferentHash() throws Exception {
		String other = "0".repeat(64);
		assertThrows(SecurityException.class, () -> UpdateInstaller.verifySigstoreBundle(bundle("bundle-1.6.5.json"), other, "1.6.5", fixturePool()));
	}

	@Test
	void rejectsATamperedSignature() throws Exception {
		JsonObject bundle = bundle("bundle-1.6.5.json");
		JsonObject sig = bundle.getAsJsonObject("dsseEnvelope").getAsJsonArray("signatures").get(0).getAsJsonObject();
		byte[] bytes = Base64.getDecoder().decode(sig.get("sig").getAsString());
		bytes[bytes.length - 1] ^= 1;
		sig.addProperty("sig", Base64.getEncoder().encodeToString(bytes));

		assertThrows(Exception.class, () -> UpdateInstaller.verifySigstoreBundle(bundle, SHA_1_6_5, "1.6.5", fixturePool()));
	}

	@Test
	void rejectsAPayloadRewrittenToNameAnotherJar() throws Exception {
		JsonObject bundle = bundle("bundle-1.6.5.json");
		JsonObject envelope = bundle.getAsJsonObject("dsseEnvelope");
		String payload = new String(Base64.getDecoder().decode(envelope.get("payload").getAsString()), StandardCharsets.UTF_8);
		String evil = "f".repeat(64);
		envelope.addProperty("payload", Base64.getEncoder().encodeToString(payload.replace(SHA_1_6_5, evil).getBytes(StandardCharsets.UTF_8)));

		assertThrows(SecurityException.class, () -> UpdateInstaller.verifySigstoreBundle(bundle, evil, "1.6.5", fixturePool()));
	}

	private static boolean signedBy(X509Certificate cert, X509Certificate issuer) {
		try {
			cert.verify(issuer.getPublicKey());
			return true;
		} catch (Exception e) {
			return false;
		}
	}

	private static JsonObject bundle(String name) {
		return JsonParser.parseString(read(name)).getAsJsonObject();
	}

	/** The pair the pre-1.6.9 updater cached on disk. */
	private static List<X509Certificate> fixturePool() throws Exception {
		return List.of(cert("fulcio_inter2.b64"), cert("fulcio_inter.b64"));
	}

	/** Every certificate of GitHub's Fulcio authorities, as GitHub's TUF repository serves them. */
	private static List<X509Certificate> trustedRoot() throws Exception {
		return UpdateInstaller.trustedRootCerts(read("github-trusted-root.json"));
	}

	private static List<X509Certificate> pem(String name) throws Exception {
		return UpdateInstaller.parsePemCerts(read(name));
	}

	private static X509Certificate cert(String name) throws Exception {
		byte[] der = Base64.getDecoder().decode(read(name).trim());
		return (X509Certificate) CertificateFactory.getInstance("X.509").generateCertificate(new ByteArrayInputStream(der));
	}

	private static String read(String name) {
		return TestResources.text(SigstoreVerifyTest.class, name);
	}
}
