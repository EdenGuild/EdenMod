package tel.eden.mod.update;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/**
 * Early warning for the one trust anchor of the attestation check, the committed {@code fulcio_root.b64}. Its expiry date
 * is known and has its own alarms, but GitHub could replace or add a root at any time. Attestations made under a new root
 * would then fail to verify for every player on an older mod. GitHub publishes the roots of its certificate authorities in
 * two places; this checks that neither names a root other than ours, so a change is noticed before anything is signed under
 * it. Skipped unless {@code EDENMOD_LIVE_CANARY=1}; the {@code live canary} workflow runs it weekly.
 */
@EnabledIfEnvironmentVariable(named = "EDENMOD_LIVE_CANARY", matches = "1")
class LiveFulcioRootCanaryTest {
	@Test
	void theTrustBundleNamesOnlyTheCommittedRoot() throws Exception {
		assertOnlyCommittedRoot("the Fulcio trust bundle", new UpdateInstaller().fetchTrustBundleCerts());
	}

	@Test
	void theTufTrustedRootNamesOnlyTheCommittedRoot() throws Exception {
		assertOnlyCommittedRoot("GitHub's TUF trusted root", new UpdateInstaller().fetchTrustedRootCerts());
	}

	private static void assertOnlyCommittedRoot(String source, List<X509Certificate> certs) {
		List<String> roots = new ArrayList<>();
		boolean committedSeen = false;
		for (X509Certificate cert : certs) {
			if (!cert.getSubjectX500Principal().equals(cert.getIssuerX500Principal())) {
				continue;
			}
			if (cert.equals(FulcioTrust.ROOT)) {
				committedSeen = true;
			} else {
				roots.add(cert.getSubjectX500Principal().getName() + " (valid " + cert.getNotBefore() + " to " + cert.getNotAfter() + ")");
			}
		}
		assertEquals(List.of(), roots, source + " names a root that is not the committed fulcio_root.b64: run ./gradlew updateFulcioCert and plan a release before GitHub signs under it");
		assertFalse(!committedSeen, source + " no longer contains the committed root at all");
	}
}
