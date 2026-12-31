package me.bmax.apatch.ui.component

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.bmax.apatch.APApplication
import me.bmax.apatch.R
import me.bmax.apatch.util.rootShellForResult
import me.bmax.apatch.util.ui.LocalSnackbarHost
import org.json.JSONObject

/** Status from `apd susfs status --json` (config + boot-time KPM readback). */
private data class SusfsStatus(
    val enabled: Boolean = false,
    val deployed: Boolean = false,
    val external: Boolean = false,
    val loaded: Boolean = false,
    val error: String? = null,
)

private fun parseSusfsStatus(raw: String): SusfsStatus? = runCatching {
    val json = JSONObject(raw)
    SusfsStatus(
        enabled = json.optBoolean("enabled", false),
        deployed = json.optBoolean("deployed", false),
        external = json.optBoolean("external", false),
        loaded = json.optBoolean("loaded", false),
        // Android's org.json coerces an explicit JSON null into "null".
        error = json.optString("error", "").takeUnless { it.isEmpty() || it == "null" },
    )
}.getOrNull()

/** Same process-wide cache pattern as the NekoZygisk section: no flip-back. */
private var lastKnownSusfsStatus by mutableStateOf<SusfsStatus?>(null)

private suspend fun readSusfsStatus(): SusfsStatus? = withContext(Dispatchers.IO) {
    val result = rootShellForResult("${APApplication.APD_PATH} susfs status --json")
    if (!result.isSuccess) return@withContext null
    parseSusfsStatus(result.out.joinToString("\n").trim())
}

private suspend fun runSusfs(args: String): String? = withContext(Dispatchers.IO) {
    val result = rootShellForResult("${APApplication.APD_PATH} susfs $args")
    if (result.isSuccess) null
    else result.out.joinToString("\n").ifBlank {
        result.err.joinToString("\n").ifBlank { "apd susfs $args failed" }
    }
}

@Composable
fun SusfsSection() {
    val snackbar = LocalSnackbarHost.current
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf(lastKnownSusfsStatus) }
    var busy by remember { mutableStateOf(false) }

    suspend fun refresh() {
        readSusfsStatus()?.let {
            status = it
            lastKnownSusfsStatus = it
        }
    }

    LaunchedEffect(Unit) { refresh() }

    val enabledToast = stringResource(R.string.susfs_enabled_toast)
    val disabledToast = stringResource(R.string.susfs_disabled_toast)

    val current = status
    val unknownText = stringResource(R.string.susfs_state_unknown)
    val externalModuleText = stringResource(R.string.susfs_external_module)
    val stateLabel = when {
        current == null -> unknownText
        current.external -> stringResource(R.string.susfs_state_external, externalModuleText)
        current.loaded -> stringResource(R.string.susfs_state_loaded)
        current.deployed && current.enabled -> stringResource(R.string.susfs_state_deployed)
        !current.enabled -> stringResource(R.string.susfs_state_disabled)
        else -> stringResource(
            R.string.susfs_state_failed,
            current.error ?: unknownText,
        )
    }

    val stateLine = stringResource(R.string.susfs_state_current, stateLabel)
    val bootHint = stringResource(R.string.susfs_boot_hint)
    val detail = buildString {
        append(stateLine)
        if (current?.error != null && !current.loaded && !current.external) {
            append("\n")
            append(current.error)
        }
        append("\n")
        append(bootHint)
    }

    Column(Modifier.fillMaxWidth()) {
        SwitchItem(
            icon = Icons.Filled.Shield,
            title = stringResource(R.string.susfs_title),
            summary = detail,
            checked = current?.enabled ?: false,
            enabled = current != null && !busy,
            onCheckedChange = { enable ->
                busy = true
                scope.launch {
                    val error = runSusfs(if (enable) "enable" else "disable")
                    refresh()
                    busy = false
                    val toastText = if (enable) enabledToast else disabledToast
                    if (error != null) {
                        snackbar.showSnackbar(error.lineSequence().lastOrNull().orEmpty())
                    } else {
                        snackbar.showSnackbar(toastText)
                    }
                }
            },
        )

        // The module binary is device/kernel-specific; users drop their own
        // matching susfs.kpm into /data/adb/ap/bin and the deployment stages it.
        ListItem(
            leadingContent = { Icon(Icons.Filled.Shield, contentDescription = null) },
            headlineContent = { Text(stringResource(R.string.susfs_module_hint_title)) },
            supportingContent = { Text(stringResource(R.string.susfs_module_hint)) },
        )
    }
}
