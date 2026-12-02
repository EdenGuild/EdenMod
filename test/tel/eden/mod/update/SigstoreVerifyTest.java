package tel.eden.mod.update;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.Base64;
import org.junit.jupiter.api.Test;

/**
 * The updater's Sigstore check against GitHub's real attestation for the 1.6.5
 * release jar. Certificates are checked at signing time, so the fixture doesn't expire.
 */
class SigstoreVerifyTest {

	private static final String JAR_SHA256 = "15c8661151c3e64d549a6aeba73dd1dff2b62db4406eee6e45afc93ba2ca8343";

	@Test
	void acceptsTheRealReleaseAttestation() throws Exception {
		assertDoesNotThrow(() -> UpdateInstaller.verifySigstoreBundle(bundle(), JAR_SHA256, "1.6.5", chain()));
	}

	@Test
	void rejectsAJarWithADifferentHash() throws Exception {
		String other = "0".repeat(64);
		assertThrows(SecurityException.class, () -> UpdateInstaller.verifySigstoreBundle(bundle(), other, "1.6.5", chain()));
	}

	@Test
	void rejectsATamperedSignature() throws Exception {
		JsonObject bundle = bundle();
		JsonObject sig = bundle.getAsJsonObject("dsseEnvelope").getAsJsonArray("signatures").get(0).getAsJsonObject();
		byte[] bytes = Base64.getDecoder().decode(sig.get("sig").getAsString());
		bytes[bytes.length - 1] ^= 1;
		sig.addProperty("sig", Base64.getEncoder().encodeToString(bytes));

		assertThrows(Exception.class, () -> UpdateInstaller.verifySigstoreBundle(bundle, JAR_SHA256, "1.6.5", chain()));
	}

	@Test
	void rejectsAPayloadRewrittenToNameAnotherJar() throws Exception {
		JsonObject bundle = bundle();
		JsonObject envelope = bundle.getAsJsonObject("dsseEnvelope");
		String payload = new String(Base64.getDecoder().decode(envelope.get("payload").getAsString()), StandardCharsets.UTF_8);
		String evil = "f".repeat(64);
		envelope.addProperty("payload", Base64.getEncoder().encodeToString(payload.replace(JAR_SHA256, evil).getBytes(StandardCharsets.UTF_8)));

		assertThrows(SecurityException.class, () -> UpdateInstaller.verifySigstoreBundle(bundle, evil, "1.6.5", chain()));
	}

	private static JsonObject bundle() throws IOException {
		return JsonParser.parseString(read("bundle-1.6.5.json")).getAsJsonObject();
	}

	private static X509Certificate[] chain() throws Exception {
		return new X509Certificate[]{cert("fulcio_inter2.b64"), cert("fulcio_inter.b64"), FulcioTrust.ROOT};
	}

	private static X509Certificate cert(String name) throws Exception {
		byte[] der = Base64.getDecoder().decode(read(name).trim());
		return (X509Certificate) CertificateFactory.getInstance("X.509").generateCertificate(new ByteArrayInputStream(der));
	}

	private static String read(String name) throws IOException {
		try (InputStream in = SigstoreVerifyTest.class.getResourceAsStream(name)) {
			if (in == null) {
				throw new IOException("missing test fixture " + name);
			}
			return new String(in.readAllBytes(), StandardCharsets.UTF_8);
		}
	}
}
