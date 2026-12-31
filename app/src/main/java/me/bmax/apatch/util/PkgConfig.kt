package me.bmax.apatch.util

import android.os.Parcelable
import android.util.Log
import androidx.annotation.Keep
import androidx.compose.runtime.Immutable
import kotlinx.parcelize.Parcelize
import android.os.Process
import me.bmax.apatch.APApplication
import me.bmax.apatch.Natives
import me.bmax.apatch.apApp
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStreamWriter
import java.io.RandomAccessFile
import kotlin.concurrent.thread

object PkgConfig {
    private const val TAG = "PkgConfig"

    private const val CSV_HEADER = "pkg,exclude,allow,uid,to_uid,sctx"
    private val CSV_COLUMNS = CSV_HEADER.split(',')

    @Immutable
    @Parcelize
    @Keep
    data class Config(
        var pkg: String = "", var exclude: Int = 0, var allow: Int = 0, var profile: Natives.Profile
    ) : Parcelable {
        companion object {
            fun fromLine(line: String): Config? {
                val sp = line.split(',', limit = 6)
                if (sp.size < 6) return null
                val pkg = sp[0].trim().removePrefix("\uFEFF")
                val exclude = sp[1].trim().toIntOrNull()
                val allow = sp[2].trim().toIntOrNull()
                val uid = sp[3].trim().toIntOrNull()
                val toUid = sp[4].trim().toIntOrNull()
                val scontext = sp[5].trim()
                if (pkg.isEmpty() || exclude == null || allow == null ||
                    uid == null || toUid == null || scontext.isEmpty()
                ) return null
                return Config(pkg, exclude, allow, Natives.Profile(uid, toUid, scontext))
            }
        }

        fun isDefault(): Boolean {
            return allow == 0 && exclude == 0
        }

        fun toLine(): String {
            return "${pkg},${exclude},${allow},${profile.uid},${profile.toUid},${profile.scontext}"
        }
    }

    private fun isHeaderLine(line: String): Boolean {
        val columns = line.trimStart().removePrefix("\uFEFF").split(',')
        if (columns.size != CSV_COLUMNS.size) return false
        return columns.indices.all { columns[it].trim() == CSV_COLUMNS[it] }
    }

    fun readConfigs(): HashMap<Int, Config> {
        val configs = HashMap<Int, Config>()
        val file = File(APApplication.PACKAGE_CONFIG_FILE)
        if (file.exists()) {
            file.readLines().filter { it.isNotBlank() }.forEach {
                Log.d(TAG, it)
                // Skip the CSV header (and a possible UTF-8 BOM) quietly:
                // it is not a malformed row.
                if (isHeaderLine(it)) return@forEach
                val p = Config.fromLine(it)
                if (p == null) {
                    Log.w(TAG, "Skip malformed package_config line: $it")
                } else if (!p.isDefault()) {
                    configs[p.profile.uid] = p
                }
            }
        }
        return configs
    }

    /** Reads the root-only config file; the only way outside code should read it. */
    suspend fun readConfigsPrivileged(): HashMap<Int, Config> =
        try {
            RootIo.withRoot { readConfigs() }
        } catch (_: SuUnavailableException) {
            Log.e(TAG, "su failed, abort reading package config")
            HashMap()
        }

    private fun writeConfigs(configs: HashMap<Int, Config>) {
        val file = File(APApplication.PACKAGE_CONFIG_FILE)
        if (!file.parentFile?.exists()!!) file.parentFile?.mkdirs()
        // Write to a sibling temp file then rename into place: a concurrent
        // reader (apd uid-listener / kernel reload) must never observe a
        // half-written config, or it would treat every grant as gone. The temp
        // name is app-specific to avoid clashing with apd's own .tmp writer.
        val tmp = File(file.parentFile, "package_config.app.tmp")
        try {
            FileOutputStream(tmp, false).use { fos ->
                OutputStreamWriter(fos, Charsets.UTF_8).use { writer ->
                    writer.write(CSV_HEADER + '\n')
                    configs.values.forEach {
                        // The manager authenticates through the kernel's signature
                        // path, never through a package_config grant. Persisting an
                        // entry for it - especially exclude=1 - silences every
                        // manager supercall and bricks the UI, so never write one.
                        if (it.pkg == apApp.packageName) {
                            Log.w(TAG, "Skip writing manager's own package_config entry: $it")
                            return@forEach
                        }
                        if (!it.isDefault()) {
                            writer.write(it.toLine() + '\n')
                        }
                    }
                    writer.flush()
                    fos.fd.sync()
                }
            }
            if (!tmp.renameTo(file)) {
                Log.e(TAG, "Failed to atomically replace ${file.path}")
                // Don't leave a stale tmp behind to confuse the next write or
                // a manual inspection; the original file is still intact.
                tmp.delete()
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to write package configs", e)
            tmp.delete()
        }
    }

    private fun <T> withConfigLock(block: () -> T): T {
        val lockFile = File(
            File(APApplication.PACKAGE_CONFIG_FILE).parentFile,
            "package_config.lock"
        )
        lockFile.parentFile?.mkdirs()
        val raf = try {
            RandomAccessFile(lockFile, "rw")
        } catch (e: Exception) {
            Log.w(TAG, "Failed to open config lock, proceeding unlocked", e)
            return block()
        }
        return raf.use { r ->
            val lock = try {
                r.channel.lock()
            } catch (e: Exception) {
                Log.w(TAG, "Failed to acquire config lock, proceeding unlocked", e)
                return@use block()
            }
            lock.use { block() }
        }
    }

    fun changeConfig(config: Config) {
        if (config.pkg == apApp.packageName || config.profile.uid == Process.myUid()) {
            Log.w(TAG, "Refusing to change the manager's own package_config entry: $config")
            return
        }
        thread {
            synchronized(PkgConfig.javaClass) {
                if (!Natives.su()) {
                    Log.e(TAG, "su failed, abort change config")
                    return@synchronized
                }
                withConfigLock {
                    val configs = readConfigs()
                    val uid = config.profile.uid
                    // Root App should not be excluded
                    if (config.allow == 1) {
                        config.exclude = 0
                    }
                    if (config.allow == 0 && configs[uid] != null && config.exclude != 0) {
                        configs.remove(uid)
                    } else {
                        Log.d(TAG, "change config: $config")
                        configs[uid] = config
                    }
                    writeConfigs(configs)
                }
            }
        }
    }


    /**
     * One-shot exclude / un-exclude for every app in [targets] (pkg -> uid):
     * a single package_config rewrite plus the kernel calls, instead of N
     * full rewrite rounds. Excluding revokes root first; un-excluding only
     * clears the flag and keeps whatever grant state the entry still has.
     */
    fun batchSetExcluded(targets: Map<String, Int>, exclude: Boolean) {
        if (targets.isEmpty()) return
        thread {
            synchronized(PkgConfig.javaClass) {
                if (!Natives.su()) {
                    Log.e(TAG, "su failed, abort batch exclude")
                    return@thread
                }
                withConfigLock {
                    val configs = readConfigs()
                    targets.forEach { (pkg, uid) ->
                        // The manager is never written into the config (its
                        // authorization is the kernel signature path).
                        if (pkg == apApp.packageName) return@forEach
                        val existing = configs[uid]
                        if (exclude) {
                            // Never revoke root from an already-granted app.
                            if (existing != null && existing.allow == 1) return@forEach
                            configs[uid] = Config(
                                pkg, 1, 0,
                                Natives.Profile(uid, 0, APApplication.DEFAULT_SCONTEXT),
                            )
                            Natives.revokeSu(uid)
                            Natives.setUidExclude(uid, 1)
                        } else {
                            // Clearing the exclusion never grants anything:
                            // only flip the flag off, keep allow as it is.
                            if (existing != null) {
                                existing.exclude = 0
                                if (existing.isDefault()) configs.remove(uid)
                            }
                            Natives.setUidExclude(uid, 0)
                        }
                    }
                    writeConfigs(configs)
                    Log.i(TAG, "batch exclude=${exclude} for ${targets.size} apps")
                }
            }
        }
    }
}
