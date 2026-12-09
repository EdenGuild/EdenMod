# Certificates for TlsPolicyTest

Public certificates in four PEM bundles; the test picks a certificate by its subject. Generated; do not edit by hand.

- `isrg-roots.pem`: Let's Encrypt's four roots (ISRG Root X1, X2, YE, YR), fetched from https://letsencrypt.org/certs/ and
  checked against the chain bridge.eden.tel serves. For the pinning tests.
- `test-certs.pem`: made with `keytool` (EC P-256, valid 100 years) so the tests do not expire. `Pinned Test CA` issued the
  `bridge.eden.tel` leaf that should pass the pin; `Rogue Test CA` issued the other `bridge.eden.tel` leaf and the
  `example.com` one.
- `denied-intermediates.pem`: the 8 compromised eMudhra intermediates (EM DV/OV/EV TLS CA G3B and G3C, EM OV CS CA G3B and
  G3C), one certificate per key, from the researchers' data at https://emudhra.we-have-a-problem.com/
  (`impacted-intermediates.json`). Each key also exists as a second, identical-key copy cross-signed by Sectigo's AAA root,
  which the same deny-list entry covers, so it is not repeated here.
- `other-roots.pem`, from the researchers' `roots.json`:
  - `AAA Certificate Services`, a root whose compromised intermediates are denied but which itself must stay trusted.
  - `emSign ECC Root CA - G3`, the root that signed the compromised hierarchy. Chrome (Root Store) and Mozilla (NSS) removed
    it after the incident, so `TlsPolicy` denies it too.
