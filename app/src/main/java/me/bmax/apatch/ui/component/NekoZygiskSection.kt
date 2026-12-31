package me.bmax.apatch.ui.component

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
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

/**
 * State exposed by `apd nekozygisk status --json`. The switch is a next-boot
 * selection; the injection state comes from the current-boot engine runtime.
 */
private data class NekoZygiskStatus(
    val enabled: Boolean = false,
    val engineAvailable: Boolean = false,
    val externalProviders: List<String> = emptyList(),
    val injectionState: String = "unverified",
    val startupFailures: Int = 0,
    val startupBlocked: Boolean = false,
    val startupFailureCode: String? = null,
)

private fun parseNekoZygiskStatus(raw: String): NekoZygiskStatus? = runCatching {
    val json = JSONObject(raw)
    val providers = json.optJSONArray("external_providers")
    val external = buildList {
        if (providers != null) {
            for (i in 0 until providers.length()) add(providers.optString(i))
        }
    }
    val engine = json.optJSONObject("engine")
    NekoZygiskStatus(
        enabled = json.optBoolean("enabled", false),
        engineAvailable = json.optBoolean("engine_available", false),
        externalProviders = external,
        // Android's org.json turns an explicit JSON null into the literal
        // string "null" through optString; strip it everywhere or the UI
        // prints "null" verbatim (seen in the settings summary).
        injectionState = json.optString("injection_state", "unverified")
            .takeUnless { it.isEmpty() || it == "null" } ?: "unverified",
        startupFailures = json.optInt("startup_failures", 0),
        startupBlocked = json.optBoolean("startup_blocked", false),
        startupFailureCode = json.optString("startup_failure_code", "")
            .takeUnless { it.isEmpty() || it == "null" },
    )
}.getOrNull()

private suspend fun readNekoZygiskStatus(): NekoZygiskStatus? = withContext(Dispatchers.IO) {
    val result = rootShellForResult("${APApplication.APD_PATH} nekozygisk status --json")
    if (!result.isSuccess) return@withContext null
    parseNekoZygiskStatus(result.out.joinToString("\n").trim())
}

private suspend fun runNekoZygisk(args: String): String? = withContext(Dispatchers.IO) {
    val result = rootShellForResult("${APApplication.APD_PATH} nekozygisk $args")
    if (result.isSuccess) null
    else result.out.joinToString("\n").ifBlank {
        result.err.joinToString("\n").ifBlank { "apd nekozygisk $args failed" }
    }
}

private fun injectionLabel(state: String, external: List<String>): String = when {
    external.isNotEmpty() -> "stepped_aside"
    else -> state
}

/**
 * Last known status, process-wide: entering Settings must render the switch
 * in its real position immediately instead of replaying an off->on flip every
 * time the page is (re)entered while the root shell query is in flight.
 */
private var lastKnownStatus by mutableStateOf<NekoZygiskStatus?>(null)

@Composable
fun NekoZygiskSection() {
    val snackbar = LocalSnackbarHost.current
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf(lastKnownStatus) }
    var busy by remember { mutableStateOf(false) }

    suspend fun refresh() {
        readNekoZygiskStatus()?.let {
            status = it
            lastKnownStatus = it
        }
    }

    LaunchedEffect(Unit) { refresh() }

    val current = status
    val stateLabel = when (injectionLabel(current?.injectionState ?: "unverified", current?.externalProviders ?: emptyList())) {
        "stepped_aside" -> stringResource(R.string.nekozygisk_state_stepped_aside)
        "injected" -> stringResource(R.string.nekozygisk_state_injected)
        "partial" -> stringResource(R.string.nekozygisk_state_partial)
        "starting" -> stringResource(R.string.nekozygisk_state_starting)
        "failed" -> stringResource(R.string.nekozygisk_state_failed)
        else -> stringResource(R.string.nekozygisk_state_unverified)
    }

    val stateLine = stringResource(R.string.nekozygisk_state_current, stateLabel)
    val external = current?.externalProviders.orEmpty()
    val externalLine = if (external.isNotEmpty()) {
        stringResource(R.string.nekozygisk_external_providers, external.joinToString(", "))
    } else ""
    val nextBootHint = stringResource(R.string.nekozygisk_next_boot_hint)
    val detail = buildString {
        append(stateLine)
        if (!current?.startupFailureCode.isNullOrBlank()) {
            append(" · ${current?.startupFailureCode}")
        }
        if ((current?.startupFailures ?: 0) > 0) {
            append(" · ${current?.startupFailures}")
        }
        if (externalLine.isNotEmpty()) {
            append("\n")
            append(externalLine)
        }
        append("\n")
        append(nextBootHint)
    }

    Column(Modifier.fillMaxWidth()) {
        SwitchItem(
            icon = Icons.Filled.Extension,
            title = stringResource(R.string.nekozygisk_title),
            summary = detail,
            checked = current?.enabled ?: false,
            enabled = current != null && current.engineAvailable && !busy,
            onCheckedChange = { enable ->
                busy = true
                scope.launch {
                    val error = runNekoZygisk(if (enable) "enable" else "disable")
                    refresh()
                    busy = false
                    if (error != null) snackbar.showSnackbar(error.lineSequence().lastOrNull().orEmpty())
                }
            },
        )

        val recoverDone = stringResource(R.string.nekozygisk_recover_done)
        if (current != null && (current.startupBlocked || !current.engineAvailable)) {
            ListItem(
                leadingContent = { Icon(Icons.Filled.RestartAlt, contentDescription = null) },
                headlineContent = { Text(stringResource(R.string.nekozygisk_recover_action)) },
                supportingContent = { Text(stringResource(R.string.nekozygisk_recover_summary)) },
                modifier = Modifier.clickable(enabled = !busy) {
                    busy = true
                    scope.launch {
                        val error = runNekoZygisk("recover")
                        refresh()
                        busy = false
                        snackbar.showSnackbar(
                            error?.lineSequence()?.lastOrNull() ?: recoverDone
                        )
                    }
                },
            )
        }
    }
}
