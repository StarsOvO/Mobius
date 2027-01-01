Development signing key for Mobius.

keystore: mobius-release.jks
alias:    mobius

The keystore itself is intentionally NOT in the repository (a signing key
must never be public). It lives locally next to this folder and, on CI, is
decoded from the SIGNING_KEY secret by .github/workflows/build.yml.

The certificate SHA-256 digest (DER) is embedded in app/src/main/assets/kpimg
and the KMI kernelpatch.ko assets as the trusted manager. If you replace this
key, rebuild those assets (scripts/build-kpimg.sh and
scripts/patch-kernelpatch-ko.py, both read the passwords from environment
variables) before shipping an APK.
