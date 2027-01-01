#!/usr/bin/env bash
# Build a KernelPatch kpimg whose trusted-manager table contains Mobius.
#
# KernelPatch authenticates the manager by verifying the APK's v2 signing
# certificate against an embedded SHA-256 digest. A renamed manager package
# (me.starsovo.mobius) therefore needs its own kpimg. This script pins
# KernelPatch 0.14.0, adds the entry derived from the signing keystore, builds
# the payload and drops it into the APK assets.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
KERNELPATCH_REF="${KERNELPATCH_REF:-0.14.0}"
KERNELPATCH_REPO="${KERNELPATCH_REPO:-https://github.com/bmax121/KernelPatch}"
KERNELPATCH_DIR="${KERNELPATCH_DIR:-$ROOT/third_party/KernelPatch}"
PACKAGE_NAME="${MANAGER_PACKAGE_NAME:-me.starsovo.mobius}"
KEYSTORE_FILE="${KEYSTORE_FILE:-$ROOT/keystore/mobius-release.jks}"
KEY_ALIAS="${KEY_ALIAS:-mobius}"
STOREPASS="${KEY_STORE_PASSWORD:?set KEY_STORE_PASSWORD}"
KEYPASS="${KEY_PASSWORD:?set KEY_PASSWORD}"
TARGET_COMPILE="${TARGET_COMPILE:-aarch64-linux-gnu-}"

command -v "${TARGET_COMPILE}gcc" >/dev/null 2>&1 ||
    { echo "missing ${TARGET_COMPILE}gcc (install gcc-aarch64-linux-gnu)" >&2; exit 1; }
command -v keytool >/dev/null 2>&1 || export PATH="/opt/jdk21/bin:$PATH"
command -v keytool >/dev/null 2>&1 || { echo "keytool not found" >&2; exit 1; }

if [[ ! -d "$KERNELPATCH_DIR/.git" ]]; then
    mkdir -p "$(dirname "$KERNELPATCH_DIR")"
    git clone --depth 1 --branch "$KERNELPATCH_REF" "$KERNELPATCH_REPO" "$KERNELPATCH_DIR"
fi
git -C "$KERNELPATCH_DIR" checkout -- kernel/patch/android/userd.c kernel/patch/common/supercall.c lkm/manager/apk_sign.c

# Mobius root fix: the trusted-manager refresh runs once at the first app
# process and can lose a race against packages.xml at cold boot, leaving the
# manager "not installed" until reboot. The manager's own hello handshake now
# refreshes the trusted manager on demand before the auth verdict.
python3 - "$KERNELPATCH_DIR" <<'PY'
import sys
from pathlib import Path

sc = Path(sys.argv[1]) / "kernel/patch/common/supercall.c"
text = sc.read_text()
anchor = """    int trusted_mgr = is_trusted_manager_uid(uid);
    int su_allow = !trusted_mgr && is_su_allow_uid(uid);
    /* Match su_syscall_gate(): reject unprivileged callers before reading
     * arg0 or calling auth_superkey(), eliminating the syscall 45 timing
     * oracle even on the per-syscall fallback path. */
    if (uid != 0 && !trusted_mgr && !su_allow) return;
"""
patch = """    int trusted_mgr = is_trusted_manager_uid(uid);
    int su_allow = !trusted_mgr && is_su_allow_uid(uid);
    /* Match su_syscall_gate(): reject unprivileged callers before reading
     * arg0 or calling auth_superkey(), eliminating the syscall 45 timing
     * oracle even on the per-syscall fallback path. */
    if (uid != 0 && !trusted_mgr && !su_allow) {
        /* Mobius: the trusted-manager refresh runs once at the first app
         * process and can lose a race against packages.xml at cold boot,
         * leaving the manager "not installed" until reboot. The manager's
         * own hello handshake is the cheapest place to self-heal: refresh
         * the trusted manager on demand, then re-evaluate the caller. */
        long ver_xx_cmd_hello = (long)syscall_argn(args, 1);
        if ((ver_xx_cmd_hello & 0xFFFF) == SUPERCALL_HELLO) {
            refresh_trusted_manager_state();
            trusted_mgr = is_trusted_manager_uid(uid);
            su_allow = !trusted_mgr && is_su_allow_uid(uid);
            if (uid != 0 && !trusted_mgr && !su_allow) return;
        } else {
            return;
        }
    }
"""
if anchor not in text:
    if patch.strip() in text.strip():
        print("supercall.c already patched")
    else:
        raise SystemExit("anchor not found in supercall.c")
else:
    text = text.replace(anchor, patch)
    extern = "extern int refresh_trusted_manager_state(void);"
    if extern not in text:
        text = text.replace("static long supercall(int is_authed,",
                            extern + "\n\nstatic long supercall(int is_authed,")
    sc.write_text(text)
    print("supercall.c patched")
PY

CERT_DER="$(mktemp)"
trap 'rm -f "$CERT_DER"' EXIT
keytool -exportcert -alias "$KEY_ALIAS" -keystore "$KEYSTORE_FILE" \
    -storepass "$STOREPASS" -file "$CERT_DER" >/dev/null
DIGEST="$(sha256sum "$CERT_DER" | cut -d' ' -f1)"
echo "Manager package: $PACKAGE_NAME"
echo "Signing cert SHA-256: $DIGEST"

python3 - "$KERNELPATCH_DIR" "$PACKAGE_NAME" "$DIGEST" <<'PY'
import sys
from pathlib import Path

root, package, digest = Path(sys.argv[1]), sys.argv[2], sys.argv[3]
raw = bytes.fromhex(digest)
assert len(raw) == 32
bytes_c = ", ".join(f"0x{b:02x}" for b in raw)

def wrap(values: str, indent: str, width: int = 16) -> str:
    parts = [p.strip() for p in values.split(",")]
    lines = []
    for i in range(0, len(parts), 8):
        lines.append(indent + ", ".join(parts[i:i+8]))
    return ",\n".join(lines)

userd = root / "kernel/patch/android/userd.c"
text = userd.read_text()
entry = f"""    {{
        "{package}",
        {{
{wrap(bytes_c, "            ")}
        }}
    }},
"""
text = text.replace('    { "", { 0 } }\n};', entry + '    { "", { 0 } }\n};')
userd.write_text(text)

lkm = root / "lkm/manager/apk_sign.c"
text = lkm.read_text()
entry = f"""\t{{
\t\t.package = "{package}",
\t\t.digest = {{
{wrap(bytes_c, "\t\t\t")},
\t\t}},
\t}},
"""
text = text.replace('\t{ .package = NULL, .digest = { 0 } },\n',
                    entry + '\t{ .package = NULL, .digest = { 0 } },\n')
lkm.write_text(text)
PY

cd "$KERNELPATCH_DIR/kernel"
make clean >/dev/null 2>&1 || true
# Ubuntu's GCC enables stack protector/PIE by default; the payload is a
# freestanding blob and must not carry either.
CFLAGS="-fno-stack-protector -fno-pic -fno-pie" \
    make ANDROID=1 TARGET_COMPILE="$TARGET_COMPILE" kpimg -j"$(nproc)"
install -m 0644 kpimg "$ROOT/app/src/main/assets/kpimg"
echo "Installed Mobius kpimg: $ROOT/app/src/main/assets/kpimg"
