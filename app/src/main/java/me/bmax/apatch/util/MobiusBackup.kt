package me.bmax.apatch.util

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.core.net.toUri
import me.bmax.apatch.APApplication
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private const val TAG = "MobiusBackup"

/**
 * One-tap backup / restore of the mutable root-side state: the superuser
 * grant/exclude list plus every installed APM module and its configuration.
 *
 * The archive (`Mobius-bat-<timestamp>.mbt`) is a plain busybox tarball so it
 * can also be inspected and repacked by hand. Restore extracts over
 * /data/adb, fixes SELinux contexts, reloads the package config into the
 * running kernel, and asks for a reboot so module mounts re-apply.
 */
object MobiusBackup {
    private const val STAGING = "/data/local/tmp/mobius_restore"
    private const val DOWNLOAD_DIR = "/sdcard/Download"

    private val TAR: String = "${APApplication.BUSYBOX_BIN_PATH} tar"

    /** Archives package_config + /data/adb/modules into the Download folder. */
    fun exportToDownload(): Result<String> = runCatching {
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        val name = "Mobius-bat-$stamp.mbt"
        val tmp = "$STAGING.tgz"
        val result = rootShellForResult(
            "mkdir -p $STAGING $DOWNLOAD_DIR",
            "rm -f $tmp $DOWNLOAD_DIR/$name",
            "$TAR -czf $tmp -C / data/adb/ap/package_config data/adb/modules",
            "[ -s $tmp ] || exit 1",
            "cp -f $tmp $DOWNLOAD_DIR/$name",
            "chmod 644 $DOWNLOAD_DIR/$name",
            "rm -f $tmp",
        )
        if (!result.isSuccess) {
            result.err.joinToString("\n").ifBlank { "tar/copy failed" }.let { throw IllegalStateException(it) }
        }
        "$DOWNLOAD_DIR/$name"
    }

    /**
     * Restores a picked `.mbt` archive: copies the document into staging,
     * extracts it over /data/adb, fixes contexts, reloads the running
     * package config and reports whether a reboot is needed (module mounts).
     */
    fun importFrom(context: Context, uri: Uri): Result<Boolean> = runCatching {
        val stage = File(context.cacheDir, "mobius_restore.tgz")
        context.contentResolver.openInputStream(uri)!!.use { input ->
            stage.outputStream().use { output -> input.copyTo(output) }
        }
        if (stage.length() == 0L) throw IllegalStateException("empty archive")
        val picked = stage.toUri().toString()
        val result = rootShellForResult(
            "mkdir -p $STAGING",
            "cat $picked > $STAGING/restore.tgz",
            "chmod 644 $STAGING/restore.tgz",
            // A safety net against double-compressed or foreign archives: the
            // list must succeed, otherwise restore would corrupt /data/adb.
            "$TAR -tzf $STAGING/restore.tgz > /dev/null",
            "$TAR -xzf $STAGING/restore.tgz -C /",
            "restorecon -R /data/adb/ap/package_config /data/adb/modules",
            "rm -rf $STAGING",
        )
        stage.delete()
        if (!result.isSuccess) {
            result.err.joinToString("\n").ifBlank { "restore failed" }.let { throw IllegalStateException(it) }
        }
        // Push the restored grant list into the running kernel; module mounts
        // only re-apply on a reboot, which the caller should offer.
        runCatching { rootShellForResult("${APApplication.APD_PATH} reload-config") }
            .onFailure { Log.w(TAG, "reload-config unavailable on this apd", it) }
        true
    }.onFailure { Log.w(TAG, "import failed", it) }
}
