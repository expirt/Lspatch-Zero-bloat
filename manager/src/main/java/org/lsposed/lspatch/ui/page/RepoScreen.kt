package org.lsposed.lspatch.ui.page

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import org.lsposed.lspatch.data.repository.LSPStoreSettings
import org.lsposed.lspatch.data.repository.RepoRepository
import org.lsposed.lspatch.data.repository.RepoSubscriptions
import org.lsposed.lspatch.ui.appearance.LSPSettings
import org.lsposed.lspatch.ui.navigation.RepoDetails
import org.lsposed.lspatch.util.LSPNetwork
import org.matrix.vector.ui.LocalDialogLocalizer
import org.matrix.vector.ui.navigation.Navigator
import org.matrix.vector.ui.net.DohSettingSection

/**
 * The Store tab. Hosts the shared Store list and exposes both the Network/DoH sheet
 * and the Favorites & Subscriptions sheet.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RepoScreen(navigator: Navigator) {
    val ctx = LocalContext.current
    var showNetwork by remember { mutableStateOf(false) }
    var showSubs by remember { mutableStateOf(false) }
    val subs = remember(ctx) { RepoSubscriptions.getInstance(ctx) }

    org.matrix.vector.ui.store.RepoScreen(
        onModuleClick = { navigator.go(RepoDetails(packageName = it)) },
        dataSource = RepoRepository.getInstance(ctx),
        settings = LSPStoreSettings,
        actions = {
            IconButton(onClick = { showSubs = true }) {
                Icon(
                    Icons.Rounded.Bookmark,
                    contentDescription = "Favorites & Subscriptions",
                )
            }
            IconButton(onClick = { showNetwork = true }) {
                Icon(
                    Icons.Rounded.Tune,
                    contentDescription = stringResource(org.matrix.vector.ui.R.string.settings_network),
                )
            }
        },
    )

    if (showNetwork) {
        val sheetState = rememberBottomSheetState(initialValue = SheetValue.Hidden)
        ModalBottomSheet(onDismissRequest = { showNetwork = false }, sheetState = sheetState) {
            LocalDialogLocalizer.current {
                DohSettingSection(LSPSettings, LSPNetwork.dns.status, LSPNetwork.dns::retry)
                Spacer(Modifier.height(24.dp))
            }
        }
    }

    if (showSubs) {
        val favorites by subs.favorites.collectAsState()
        val versionSubs by subs.versionSubscriptions.collectAsState()
        val appSubs by subs.appSubscriptions.collectAsState()
        var pkgInput by remember { mutableStateOf("") }
        val sheetState = rememberBottomSheetState(initialValue = SheetValue.Hidden)
        ModalBottomSheet(onDismissRequest = { showSubs = false }, sheetState = sheetState) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 8.dp),
            ) {
                Text("Favorites & Subscriptions", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = pkgInput,
                    onValueChange = { pkgInput = it.trim() },
                    label = { Text("Module or target package") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(
                        enabled = pkgInput.isNotBlank(),
                        onClick = {
                            subs.toggleFavorite(pkgInput)
                            pkgInput = ""
                        },
                        modifier = Modifier.weight(1f),
                    ) { Text("Favorite") }
                    OutlinedButton(
                        enabled = pkgInput.isNotBlank(),
                        onClick = {
                            subs.toggleVersionSubscription(pkgInput)
                            pkgInput = ""
                        },
                        modifier = Modifier.weight(1f),
                    ) { Text("Track Updates") }
                    OutlinedButton(
                        enabled = pkgInput.isNotBlank(),
                        onClick = {
                            subs.toggleAppSubscription(pkgInput)
                            pkgInput = ""
                        },
                        modifier = Modifier.weight(1f),
                    ) { Text("Watch App") }
                }
                Spacer(Modifier.height(12.dp))
                LazyColumn(modifier = Modifier.fillMaxWidth()) {
                    if (favorites.isNotEmpty()) {
                        item { Text("Favorites", style = MaterialTheme.typography.labelLarge) }
                        items(favorites.toList().sorted()) { pkg ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        showSubs = false
                                        navigator.go(RepoDetails(packageName = pkg))
                                    }
                                    .padding(vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(pkg, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                                IconButton(onClick = { subs.toggleFavorite(pkg) }) {
                                    Icon(Icons.Rounded.DeleteOutline, contentDescription = "Remove")
                                }
                            }
                        }
                    }
                    if (versionSubs.isNotEmpty()) {
                        item {
                            Spacer(Modifier.height(6.dp))
                            Text("Version Subscriptions", style = MaterialTheme.typography.labelLarge)
                        }
                        items(versionSubs.toList().sorted()) { pkg ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        showSubs = false
                                        navigator.go(RepoDetails(packageName = pkg))
                                    }
                                    .padding(vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(pkg, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                                IconButton(onClick = { subs.toggleVersionSubscription(pkg) }) {
                                    Icon(Icons.Rounded.DeleteOutline, contentDescription = "Remove")
                                }
                            }
                        }
                    }
                    if (appSubs.isNotEmpty()) {
                        item {
                            Spacer(Modifier.height(6.dp))
                            Text("Watched Apps", style = MaterialTheme.typography.labelLarge)
                        }
                        items(appSubs.toList().sorted()) { pkg ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(pkg, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                                IconButton(onClick = { subs.toggleAppSubscription(pkg) }) {
                                    Icon(Icons.Rounded.DeleteOutline, contentDescription = "Remove")
                                }
                            }
                        }
                    }
                    if (favorites.isEmpty() && versionSubs.isEmpty() && appSubs.isEmpty()) {
                        item {
                            Text(
                                "No favorites or subscriptions yet.",
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.padding(vertical = 12.dp),
                            )
                        }
                    }
                }
                Spacer(Modifier.height(24.dp))
            }
        }
    }
}
