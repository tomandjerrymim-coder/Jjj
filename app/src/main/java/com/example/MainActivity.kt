package com.example

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.automirrored.outlined.Chat
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Security
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.credentials.CredentialManager
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.example.data.ScanRepository
import com.example.data.ScanStatus
import com.example.data.SecurityAiRepository
import com.example.data.authStateFlow
import com.example.data.configureAppCheck
import com.example.data.signOutUser
import com.example.ui.AppTab
import com.example.ui.CodeGuardViewModel
import com.example.ui.HistoryUiState
import com.example.ui.screens.AccountSheet
import com.example.ui.screens.AuthScreen
import com.example.ui.screens.ChatScreen
import com.example.ui.screens.HistoryScreen
import com.example.ui.screens.ReportDetailScreen
import com.example.ui.screens.ScanScreen
import com.example.ui.theme.CodeGuardAppTheme
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.auth
import com.google.firebase.firestore.FirebaseFirestore

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // STEP 1: Configure App Check with launch intent BEFORE UI, ViewModels, or Firebase ops.
        configureAppCheck(this, intent)

        // STEP 2: Edge-to-edge dark obsidian chrome.
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.Transparent.toArgb()),
            navigationBarStyle = SystemBarStyle.dark(Color.Transparent.toArgb()),
        )

        setContent {
            CodeGuardAppTheme(darkTheme = true) {
                CodeGuardRoot()
            }
        }
    }
}

@Composable
private fun CodeGuardRoot() {
    val auth = remember { Firebase.auth }
    val currentUser by auth.authStateFlow().collectAsStateWithLifecycle(initialValue = auth.currentUser)
    val user = currentUser

    if (user == null) {
        AuthScreen(onAuthSuccess = {})
    } else {
        key(user.uid) {
            AuthenticatedWorkspace(user = user)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AuthenticatedWorkspace(user: FirebaseUser) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val credentialManager = remember(context) { CredentialManager.create(context) }

    val viewModel: CodeGuardViewModel = viewModel(
        key = user.uid,
        factory = viewModelFactory {
            initializer {
                val app = checkNotNull(this[APPLICATION_KEY]) {
                    "APPLICATION_KEY missing from CreationExtras"
                }
                val databaseId = app.getString(R.string.firestore_database_id)
                val db = FirebaseFirestore.getInstance(databaseId)
                CodeGuardViewModel(
                    scanRepository = ScanRepository(db),
                    aiRepository = SecurityAiRepository(),
                    currentUserId = user.uid,
                )
            }
        }
    )

    val uiData by viewModel.uiData.collectAsStateWithLifecycle()
    val historyState by viewModel.historyState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(uiData.userMessage) {
        val msg = uiData.userMessage
        if (msg != null) {
            snackbarHostState.showSnackbar(msg)
            viewModel.clearMessage()
        }
    }

    val activeReport = uiData.activeReport
    if (activeReport != null) {
        ReportDetailScreen(
            report = activeReport,
            isSaved = uiData.isActiveReportSaved,
            isSaving = uiData.isSavingReport,
            onBack = viewModel::closeReportDetail,
            onSaveToVault = viewModel::saveActiveReportToVault,
            onUpdateMeta = viewModel::updateActiveReportMeta,
            onDelete = viewModel::deleteActiveReport,
            onAskAdvisor = viewModel::askAdvisorAboutFinding,
        )
        return
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useRail = maxWidth >= 840.dp

        Scaffold(
            contentWindowInsets = WindowInsets.safeDrawing,
            containerColor = MaterialTheme.colorScheme.background,
            snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
            topBar = {
                TopAppBar(
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.background,
                        titleContentColor = MaterialTheme.colorScheme.onBackground,
                    ),
                    title = {
                        Row(
                            horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp),
                            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Security,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(22.dp),
                            )
                            Text(
                                text = when (uiData.selectedTab) {
                                    AppTab.SCAN -> "CodeGuard"
                                    AppTab.ADVISOR -> "Security Advisor"
                                    AppTab.HISTORY -> "Audit Vault"
                                },
                                style = MaterialTheme.typography.titleLarge,
                            )
                        }
                    },
                    actions = {
                        IconButton(
                            onClick = { viewModel.setAccountSheetVisible(true) },
                            modifier = Modifier.testTag("account_sheet_button"),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.AccountCircle,
                                contentDescription = "Account and settings",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(26.dp),
                            )
                        }
                    },
                )
            },
            bottomBar = {
                if (!useRail) {
                    NavigationBar(
                        containerColor = MaterialTheme.colorScheme.surface,
                        contentColor = MaterialTheme.colorScheme.onSurface,
                    ) {
                        AppTab.entries.forEach { tab ->
                            val selected = uiData.selectedTab == tab
                            NavigationBarItem(
                                selected = selected,
                                onClick = { viewModel.selectTab(tab) },
                                icon = {
                                    Icon(
                                        imageVector = tabIcon(tab, selected),
                                        contentDescription = tab.label,
                                    )
                                },
                                label = { Text(tab.label) },
                                colors = NavigationBarItemDefaults.colors(
                                    selectedIconColor = MaterialTheme.colorScheme.primary,
                                    selectedTextColor = MaterialTheme.colorScheme.primary,
                                    indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                                    unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                    unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                ),
                                modifier = Modifier.testTag("nav_tab_${tab.name.lowercase()}"),
                            )
                        }
                    }
                }
            },
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                if (useRail) {
                    NavigationRail(
                        containerColor = MaterialTheme.colorScheme.surface,
                    ) {
                        AppTab.entries.forEach { tab ->
                            val selected = uiData.selectedTab == tab
                            NavigationRailItem(
                                selected = selected,
                                onClick = { viewModel.selectTab(tab) },
                                icon = {
                                    Icon(
                                        imageVector = tabIcon(tab, selected),
                                        contentDescription = tab.label,
                                    )
                                },
                                label = { Text(tab.label) },
                                colors = NavigationRailItemDefaults.colors(
                                    selectedIconColor = MaterialTheme.colorScheme.primary,
                                    selectedTextColor = MaterialTheme.colorScheme.primary,
                                    indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                                    unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                    unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                ),
                            )
                        }
                    }
                }

                when (uiData.selectedTab) {
                    AppTab.SCAN -> ScanScreen(
                        uiData = uiData,
                        onCodeChange = viewModel::updateCodeInput,
                        onTitleChange = viewModel::updateTitleInput,
                        onLanguageSelect = viewModel::selectLanguage,
                        onModeSelect = viewModel::selectScanMode,
                        onSampleSelect = viewModel::loadSample,
                        onClearEditor = viewModel::clearEditor,
                        onRunScan = viewModel::runSecurityScan,
                    )
                    AppTab.ADVISOR -> ChatScreen(
                        uiData = uiData,
                        onSendMessage = viewModel::sendAdvisorMessage,
                        onResetChat = viewModel::resetChat,
                    )
                    AppTab.HISTORY -> HistoryScreen(
                        historyState = historyState,
                        searchQuery = uiData.searchQuery,
                        activeFilter = uiData.historyFilter,
                        onSearchChange = viewModel::updateSearchQuery,
                        onFilterChange = viewModel::selectHistoryFilter,
                        onOpenReport = viewModel::openSavedReport,
                        onStartNewScan = { viewModel.selectTab(AppTab.SCAN) },
                        filterPredicate = viewModel::matchesHistoryFilter,
                    )
                }
            }
        }
    }

    if (uiData.showAccountSheet) {
        val scans = (historyState as? HistoryUiState.Success)?.scans.orEmpty()
        val avg = if (scans.isNotEmpty()) scans.map { it.score }.average().toInt() else null
        val resolved = scans.count { it.statusEnum == ScanStatus.RESOLVED }

        AccountSheet(
            displayName = user.displayName.orEmpty(),
            email = user.email.orEmpty(),
            totalScans = scans.size,
            averageScore = avg,
            resolvedCount = resolved,
            onDismiss = { viewModel.setAccountSheetVisible(false) },
            onSignOut = {
                viewModel.setAccountSheetVisible(false)
                signOutUser(credentialManager = credentialManager, scope = scope)
            },
        )
    }
}

private fun tabIcon(tab: AppTab, selected: Boolean) = when (tab) {
    AppTab.SCAN -> if (selected) Icons.Filled.Security else Icons.Outlined.Security
    AppTab.ADVISOR -> if (selected) Icons.AutoMirrored.Filled.Chat else Icons.AutoMirrored.Outlined.Chat
    AppTab.HISTORY -> if (selected) Icons.Filled.History else Icons.Outlined.History
}
