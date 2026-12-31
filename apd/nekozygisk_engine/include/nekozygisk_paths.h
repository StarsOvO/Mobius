/* NekoZygisk: shared built-in engine/runtime paths (ReZygisk-derived).
 * Upstream copyright and license notices remain in LICENSE/NOTICE.
 */
#ifndef NEKOZYGISK_PATHS_H
#define NEKOZYGISK_PATHS_H

#define NEKOZYGISK_ENGINE_DIR "/data/adb/ap/bin/nekozygisk"
#define NEKOZYGISK_RUNTIME_DIR "/data/adb/ap/nekozygisk"
#define NEKOZYGISK_STATE_FILE NEKOZYGISK_RUNTIME_DIR "/state.json"
#define NEKOZYGISK_MONITOR_LOCK NEKOZYGISK_RUNTIME_DIR "/monitor.lock"
#define NEKOZYGISK_DAEMON_BASE NEKOZYGISK_ENGINE_DIR "/bin/zygiskd"
#define NEKOZYGISK_TRACER_BASE NEKOZYGISK_ENGINE_DIR "/bin/zygisk-ptrace"

#endif
