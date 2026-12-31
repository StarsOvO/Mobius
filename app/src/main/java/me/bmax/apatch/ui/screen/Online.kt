package me.bmax.apatch.ui.screen

import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.TextButton
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SearchBarScrollBehavior
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.livedata.observeAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.ramcosta.composedestinations.annotation.Destination
import com.ramcosta.composedestinations.annotation.RootGraph
import com.ramcosta.composedestinations.generated.destinations.InstallScreenDestination
import com.ramcosta.composedestinations.navigation.DestinationsNavigator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import me.bmax.apatch.APApplication
import me.bmax.apatch.R
import me.bmax.apatch.ui.component.ConfirmResult
import me.bmax.apatch.ui.component.ProvideMenuShape
import me.bmax.apatch.ui.component.ModuleDownloadProgressDialog
import me.bmax.apatch.ui.component.SearchAppBar
import me.bmax.apatch.ui.component.pinnedScrollBehavior
import me.bmax.apatch.ui.component.rememberConfirmDialog
import me.bmax.apatch.ui.viewmodel.OnlineCategory
import me.bmax.apatch.ui.viewmodel.OnlineModule
import me.bmax.apatch.ui.viewmodel.OnlineModuleViewModel
import me.bmax.apatch.util.DownloadCancelHandle
import me.bmax.apatch.util.ModuleRepo
import me.bmax.apatch.util.ModuleSources
import me.bmax.apatch.util.RepoSource
import me.bmax.apatch.util.downloadToCache
import me.bmax.apatch.util.reboot
import me.bmax.apatch.util.ui.LocalSnackbarHost

/** A download in flight, shown as a modal progress dialog. */
private data class DownloadTask(val title: String, val progress: Int)

/** A star reads as a star in any theme; no dynamic colour improves on amber. */
private val StarColor = Color(0xFFFFB300)

/**
 * The community module repository: every module registered at repo.apatch.dev,
 * with a button that downloads and installs it. System modules go through the
 * normal install flow; KPMs are written into the KPM store and take effect
 * after a reboot.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Destination<RootGraph>
@Composable
fun OnlineModuleScreen(navigator: DestinationsNavigator, kpmOnly: Boolean) {
    val viewModel = viewModel<OnlineModuleViewModel>()
    val snackBarHost = LocalSnackbarHost.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val scrollBehavior = pinnedScrollBehavior()
    val listState = rememberLazyListState()
    val confirmDialog = rememberConfirmDialog()

    val installText = stringResource(R.string.online_install)
    val updateText = stringResource(R.string.online_update)
    val cancelText = stringResource(android.R.string.cancel)
    val rebootText = stringResource(R.string.reboot)
    val downloadFailedText = stringResource(R.string.online_download_failed)
    val downloadCancelledText = stringResource(R.string.online_download_cancelled)
    val installFailedText = stringResource(R.string.online_install_failed)
    val updateSuccessText = stringResource(R.string.kpm_update_succ)
    val updateConfirmText = stringResource(R.string.online_update_confirm)
    val installConfirmText = stringResource(R.string.online_install_confirm)
    val kpmUnavailableText = stringResource(R.string.kpm_kp_not_installed)

    val state by APApplication.apStateLiveData.observeAsState(APApplication.State.UNKNOWN_STATE)
    val kpatchReady = state != APApplication.State.UNKNOWN_STATE

    LaunchedEffect(Unit) { viewModel.onEnter(kpmOnly) }

    var downloadTask by remember { mutableStateOf<DownloadTask?>(null) }
    var downloadHandle by remember { mutableStateOf<DownloadCancelHandle?>(null) }

    suspend fun install(module: OnlineModule) {
        if (!module.canInstall) return
        // Nothing is written before the user has seen what is about to happen,
        // whether that is a first install or a replacement of an older version.
        val confirmResult = confirmDialog.awaitConfirm(
            title = if (module.installed) updateText else installText,
            content = if (module.installed) {
                updateConfirmText.format(module.title, module.installedVersion, module.version)
            } else {
                installConfirmText.format(
                    listOf(module.title, module.version).filter { it.isNotBlank() }.joinToString(" ")
                )
            },
            confirm = if (module.installed) updateText else installText,
            dismiss = cancelText,
        )
        if (confirmResult != ConfirmResult.Confirmed) return

        val fileName = "${module.id}-${module.version}.${if (module.kpm) "kpm" else "zip"}"
        val handle = DownloadCancelHandle()
        downloadHandle = handle
        downloadTask = DownloadTask(module.title, 0)
        val file = try {
            if (viewModel.sourceId != ModuleSources.OFFICIAL_ID) {
                // Static catalogues point straight at the author's file; the
                // mirror fallback in downloadToCache handles GitHub hosts.
                downloadToCache(
                    module.downloadUrl,
                    fileName,
                    cancel = handle,
                ) { percent -> downloadTask = DownloadTask(module.title, percent) }
            } else {
                ModuleRepo.downloadModuleFile(
                    id = module.id,
                    kpm = module.kpm,
                    fileName = fileName,
                    authorUrl = module.downloadUrl,
                    cancel = handle,
                ) { percent -> downloadTask = DownloadTask(module.title, percent) }
            }
        } finally {
            downloadTask = null
            downloadHandle = null
        }
        if (handle.isCancelled) {
            Toast.makeText(context, downloadCancelledText, Toast.LENGTH_SHORT).show()
            return
        }
        if (file == null) {
            Toast.makeText(context, downloadFailedText, Toast.LENGTH_SHORT).show()
            return
        }

        if (module.kpm) {
            // The installer replaces the stored file of an already installed
            // KPM, so an update is the same operation as a fresh install.
            val rc = kpmInstallMutex.withLock { installKpm(Uri.fromFile(file)) }
            file.delete()
            if (rc == 0) {
                viewModel.refresh()
                val result = snackBarHost.showSnackbar(
                    message = updateSuccessText.format(module.version),
                    actionLabel = rebootText,
                    duration = SnackbarDuration.Long,
                )
                if (result == SnackbarResult.ActionPerformed) {
                    withContext(Dispatchers.IO) { reboot() }
                }
            } else {
                Toast.makeText(context, installFailedText.format(rc), Toast.LENGTH_SHORT).show()
            }
        } else {
            // The install screen runs the apd install, shows the log and offers
            // the reboot, so nothing is installed here.
            navigator.navigate(InstallScreenDestination(Uri.fromFile(file), MODULE_TYPE.APM))
            viewModel.refresh()
        }
    }

    Scaffold(topBar = {
        Column {
            SearchAppBar(
                searchText = viewModel.search,
                onSearchTextChange = { viewModel.onSearchChange(it) },
                onBackClick = { navigator.popBackStack() },
                searchBarPlaceHolderText = stringResource(R.string.search_modules),
                dropdownContent = {
                    var showDropdown by remember { mutableStateOf(false) }
                    var showManage by remember { mutableStateOf(false) }
                    IconButton(onClick = { showDropdown = true }) {
                        Icon(Icons.Filled.MoreVert, contentDescription = stringResource(R.string.settings))
                    }
                    ProvideMenuShape(RoundedCornerShape(10.dp)) {
                        DropdownMenu(expanded = showDropdown, onDismissRequest = { showDropdown = false }) {
                            DropdownMenuItem(text = {
                                Text(stringResource(R.string.online_manage_sources))
                            }, onClick = {
                                showManage = true
                                showDropdown = false
                            })
                        }
                    }
                    if (showManage) {
                        RepoManageDialog(
                            activeId = viewModel.sourceId,
                            onDismiss = { showManage = false },
                            onChanged = { viewModel.onSourcesChanged() },
                        )
                    }
                }
            )
            Row(
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OnlineCategory.entries.forEach { category ->
                    FilterChip(
                        selected = viewModel.category == category,
                        onClick = { viewModel.onCategoryChange(category) },
                        label = { Text(stringResource(category.labelRes)) },
                    )
                }
            }
            Row(
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // Source picker lives at the top of the page, not buried in a
                // menu: which catalogue is shown must be visible at a glance.
                var showSourceMenu by remember { mutableStateOf(false) }
                var showManage by remember { mutableStateOf(false) }
                Box {
                    FilterChip(
                        selected = true,
                        onClick = { showSourceMenu = true },
                        label = {
                            Text(
                                stringResource(R.string.online_source_label)
                                    .format(viewModel.sourceName)
                            )
                        },
                        trailingIcon = {
                            Icon(Icons.Filled.ArrowDropDown, contentDescription = null)
                        },
                    )
                    ProvideMenuShape(RoundedCornerShape(10.dp)) {
                        DropdownMenu(
                            expanded = showSourceMenu,
                            onDismissRequest = { showSourceMenu = false },
                        ) {
                            ModuleSources.sources().forEach { source ->
                                DropdownMenuItem(
                                    text = { Text(source.name) },
                                    trailingIcon = {
                                        if (source.id == viewModel.sourceId) {
                                            Icon(Icons.Filled.Check, contentDescription = null)
                                        }
                                    },
                                    onClick = {
                                        viewModel.onSourceChange(source.id)
                                        showSourceMenu = false
                                    },
                                )
                            }
                        }
                    }
                }
                TextButton(onClick = { showManage = true }) {
                    Text(stringResource(R.string.online_manage_sources))
                }
                if (showManage) {
                    RepoManageDialog(
                        activeId = viewModel.sourceId,
                        onDismiss = { showManage = false },
                        onChanged = { viewModel.onSourcesChanged() },
                    )
                }
            }
        }
    }, snackbarHost = { SnackbarHost(snackBarHost) }) { innerPadding ->
        PullToRefreshBox(
            modifier = Modifier
                .padding(innerPadding)
                .fillMaxSize(),
            onRefresh = { viewModel.refresh() },
            isRefreshing = viewModel.isRefreshing,
        ) {
            OnlineModuleList(
                modules = viewModel.modules,
                hasMore = viewModel.hasMore,
                isLoadingMore = viewModel.isLoadingMore,
                errorMessage = viewModel.errorMessage,
                kpatchReady = kpatchReady,
                kpmUnavailableText = kpmUnavailableText,
                installLabel = installText,
                updateLabel = updateText,
                listState = listState,
                scrollBehavior = scrollBehavior,
                onInstall = { module -> scope.launch { install(module) } },
                onLoadMore = { viewModel.loadMore() },
            )
        }
    }

    downloadTask?.let { task ->
        ModuleDownloadProgressDialog(
            title = task.title,
            progress = task.progress,
            onCancel = { downloadHandle?.cancel() },
        )
    }
}

private val OnlineCategory.labelRes: Int
    get() = when (this) {
        OnlineCategory.ALL -> R.string.online_filter_all
        OnlineCategory.SYSTEM -> R.string.online_filter_system
        OnlineCategory.KPM -> R.string.online_filter_kpm
    }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun OnlineModuleList(
    modules: List<OnlineModule>,
    hasMore: Boolean,
    isLoadingMore: Boolean,
    errorMessage: String,
    kpatchReady: Boolean,
    kpmUnavailableText: String,
    installLabel: String,
    updateLabel: String,
    listState: LazyListState,
    scrollBehavior: SearchBarScrollBehavior,
    onInstall: (OnlineModule) -> Unit,
    onLoadMore: () -> Unit,
) {
    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .nestedScroll(scrollBehavior.nestedScrollConnection),
        state = listState,
        verticalArrangement = Arrangement.spacedBy(16.dp),
        contentPadding = PaddingValues(start = 16.dp, top = 11.dp, end = 16.dp, bottom = 24.dp),
    ) {
        when {
            modules.isEmpty() -> item {
                Box(
                    modifier = Modifier.fillParentMaxSize(),
                    contentAlignment = Alignment.Center,
                ) {
                    if (errorMessage.isNotBlank()) {
                        Column(
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Text(
                                stringResource(R.string.online_load_failed),
                                textAlign = TextAlign.Center,
                            )
                            Text(
                                text = errorMessage,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.outline,
                                textAlign = TextAlign.Center,
                            )
                        }
                    } else {
                        Text(stringResource(R.string.online_empty), textAlign = TextAlign.Center)
                    }
                }
            }

            else -> items(modules, key = { "${it.kpm}:${it.id}" }) { module ->
                OnlineModuleItem(
                    module = module,
                    installLabel = installLabel,
                    updateLabel = updateLabel,
                    enabled = !module.kpm || kpatchReady,
                    disabledHint = kpmUnavailableText,
                    onInstall = { onInstall(module) },
                )
                Spacer(Modifier.height(1.dp))
            }
        }

        if (hasMore) {
            item {
                LaunchedEffect(modules.size, hasMore) { onLoadMore() }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 8.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    if (isLoadingMore) {
                        CircularProgressIndicator(modifier = Modifier.size(28.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun OnlineModuleItem(
    module: OnlineModule,
    installLabel: String,
    updateLabel: String,
    enabled: Boolean,
    disabledHint: String,
    onInstall: () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 1.dp,
        shape = RoundedCornerShape(20.dp),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier.padding(all = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = module.title,
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        module.typeTags.forEach { tag ->
                            Spacer(Modifier.width(6.dp))
                            Surface(
                                shape = RoundedCornerShape(4.dp),
                                color = MaterialTheme.colorScheme.tertiary,
                            ) {
                                Text(
                                    text = stringResource(tag),
                                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp),
                                    color = MaterialTheme.colorScheme.onTertiary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }

                    val meta = listOfNotNull(
                        module.version.takeIf { it.isNotBlank() },
                        module.author.takeIf { it.isNotBlank() },
                    ).joinToString(", ")
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (meta.isNotBlank()) {
                            Text(
                                text = meta,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                        }
                        if (module.stars > 0) {
                            val stars = ModuleRepo.formatStars(module.stars)
                            Spacer(Modifier.width(10.dp))
                            Icon(
                                imageVector = Icons.Filled.Star,
                                contentDescription = stringResource(R.string.online_stars, stars),
                                modifier = Modifier.size(13.dp),
                                tint = StarColor,
                            )
                            Spacer(Modifier.width(3.dp))
                            Text(
                                text = stars,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }

                    when {
                        module.installed && module.updateAvailable -> Text(
                            text = stringResource(R.string.online_update_available, module.version),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                        )

                        module.installed -> Text(
                            text = if (module.installedVersion.isBlank()) {
                                stringResource(R.string.online_installed)
                            } else {
                                stringResource(R.string.online_installed_version, module.installedVersion)
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }

                    if (module.kpm && !enabled) {
                        Text(
                            text = disabledHint,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            }

            if (module.summary.isNotBlank()) {
                Text(
                    modifier = Modifier.padding(horizontal = 16.dp),
                    text = module.summary,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.outline,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            HorizontalDivider(
                thickness = 1.5.dp,
                color = MaterialTheme.colorScheme.surface,
                modifier = Modifier.padding(top = 8.dp),
            )

            Row(
                modifier = Modifier
                    .padding(horizontal = 16.dp, vertical = 8.dp)
                    .fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Spacer(modifier = Modifier.weight(1f))

                if (module.canInstall && !(module.installed && !module.updateAvailable)) {
                    FilledTonalButton(
                        onClick = onInstall,
                        enabled = enabled,
                        contentPadding = PaddingValues(12.dp),
                    ) {
                        Icon(
                            modifier = Modifier.size(20.dp),
                            painter = painterResource(
                                if (module.updateAvailable) R.drawable.device_mobile_down
                                else R.drawable.package_import
                            ),
                            contentDescription = if (module.updateAvailable) updateLabel else installLabel,
                        )
                    }
                }
            }
        }
    }
}

/**
 * Add / import / remove catalogue sources. The official repository is
 * permanent; everything else can be added as a URL or an imported local JSON
 * document and removed here.
 */
@Composable
private fun RepoManageDialog(
    activeId: String,
    onDismiss: () -> Unit,
    onChanged: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var adding by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf("") }
    var url by remember { mutableStateOf("") }
    var changed by remember { mutableStateOf(false) }

    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    val content = context.contentResolver.openInputStream(uri)!!
                        .bufferedReader().use { it.readText() }
                    ModuleSources.importLocalSource(uri.lastPathSegment.orEmpty(), content) != null
                }.getOrDefault(false)
            }
            if (ok) changed = true else Toast.makeText(context, R.string.online_repo_invalid, Toast.LENGTH_SHORT).show()
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.online_manage_sources)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                ModuleSources.sources().forEach { source ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                source.name + if (source.id == activeId) {
                                    " " + stringResource(R.string.online_repo_active)
                                } else "",
                                fontWeight = if (source.id == activeId) FontWeight.Bold else FontWeight.Normal,
                            )
                            if (source.builtIn || source.local) {
                                Text(
                                    stringResource(
                                        if (source.local) R.string.online_repo_local else R.string.online_repo_builtin
                                    ),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.outline,
                                )
                            }
                        }
                        if (!source.builtIn) {
                            IconButton(onClick = {
                                scope.launch(Dispatchers.IO) {
                                    ModuleSources.removeCustomSource(source.id)
                                    changed = true
                                }
                            }) {
                                Icon(Icons.Filled.Delete, contentDescription = stringResource(R.string.delete))
                            }
                        }
                    }
                }
                TextButton(onClick = { adding = !adding }) {
                    Icon(Icons.Filled.Add, contentDescription = null)
                    Text(stringResource(R.string.online_repo_add_url))
                }
                TextButton(onClick = {
                    importLauncher.launch(arrayOf("application/json", "text/*", "*/*"))
                }) {
                    Icon(Icons.Filled.Add, contentDescription = null)
                    Text(stringResource(R.string.online_repo_import_local))
                }
                if (adding) {
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it },
                        label = { Text(stringResource(R.string.online_repo_name)) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = url,
                        onValueChange = { url = it },
                        label = { Text(stringResource(R.string.online_repo_url)) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                if (adding) {
                    scope.launch(Dispatchers.IO) {
                        val ok = ModuleSources.addCustomSource(name, url) != null
                        if (!ok) {
                            Toast.makeText(context, R.string.online_repo_invalid, Toast.LENGTH_SHORT).show()
                        } else {
                            changed = true
                        }
                    }
                } else {
                    onChanged()
                    onDismiss()
                }
                if (adding) {
                    name = ""
                    url = ""
                    adding = false
                    onChanged()
                }
            }) {
                Text(stringResource(if (adding) R.string.online_repo_save else R.string.done))
            }
        },
        dismissButton = {
            TextButton(onClick = {
                if (changed) onChanged()
                onDismiss()
            }) {
                Text(stringResource(android.R.string.cancel))
            }
        },
    )
}
