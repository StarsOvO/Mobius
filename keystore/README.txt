Development signing key for Mobius.

keystore: mobius-release.jks
alias:    mobius
password: REDACTED (store and key)

The certificate SHA-256 digest (DER) is embedded in app/src/main/assets/kpimg
and the KMI kernelpatch.ko assets as the trusted manager. If you replace this
key, rebuild those assets (scripts/build-kpimg.sh and
scripts/patch-kernelpatch-ko.py) before shipping an APK.

Do not use this key for a production/public release.
