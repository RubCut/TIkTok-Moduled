package dev.moduled.manager.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.annotation.StringRes
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.outlined.Build
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.MediumFlexibleTopAppBar
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.rememberTopAppBarState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.compose.runtime.collectAsState
import dev.moduled.manager.TModulesApplication
import dev.moduled.manager.R
import dev.moduled.manager.storage.SettingsStore
import dev.moduled.ui.ThemeMode
import dev.moduled.manager.notifications.ManagerNotifications
import dev.moduled.manager.notifications.UpdateCheckService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** One host Activity for all manager destinations. */
class MainActivity : AppCompatActivity() {
    private val notificationDestination = MutableStateFlow<String?>(null)
    private var requestingNotifications = false
    private val notificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        requestingNotifications = false
        UpdateCheckService.schedule(this, true)
    }
    companion object {
        /** Kept for the Java diagnostics screen and existing integrations. */
        @JvmField
        val STALE_AFTER_MS: Long = 24L * 60L * 60L * 1000L
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        applyManagerWindowTheme()
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        WindowCompat.setDecorFitsSystemWindows(window, false)
        if (savedInstanceState == null) notificationDestination.value = intent.getStringExtra(ManagerNotifications.EXTRA_DESTINATION)
        setContent { ManagerApp(notificationDestination) { notificationDestination.value = null } }
        val preferences = getSharedPreferences("notification-permission", MODE_PRIVATE)
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED &&
            !preferences.getBoolean("asked", false)) {
            preferences.edit().putBoolean("asked", true).apply()
            requestingNotifications = true
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    override fun onStart() {
        super.onStart()
        if (!requestingNotifications) UpdateCheckService.schedule(this, true)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        notificationDestination.value = intent.getStringExtra(ManagerNotifications.EXTRA_DESTINATION)
    }
}

private enum class TopTab(@StringRes val label: Int, val icon: ImageVector, val selectedIcon: ImageVector) {
    HOME(R.string.screen_main, Icons.Outlined.Home, Icons.Filled.Home),
    MODULES(R.string.screen_modules, Icons.Outlined.Extension, Icons.Filled.Extension),
    PATCHER(R.string.screen_patcher, Icons.Outlined.Build, Icons.Filled.Build),
    SETTINGS(R.string.screen_settings, Icons.Outlined.Settings, Icons.Filled.Settings),
}

/** An immutable snapshot keeps the outgoing screen intact until its animation ends. */
private data class ManagerDestination(
    val tab: TopTab,
    val route: String = "",
    val moduleId: String = "",
) {
    val stateKey: String get() = "${tab.name}/$route/$moduleId"

    val depth: Int get() = when (tab) {
        TopTab.MODULES -> when (route) {
            "catalog" -> 1
            "detail" -> 2
            "editor" -> 3
            else -> 0
        }
        TopTab.SETTINGS -> SettingsNavigation.depth(route)
        else -> 0
    }

    val isNested: Boolean get() = depth > 0
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ManagerApp(notificationDestination: StateFlow<String?>, consumeNotification: () -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext as TModulesApplication
    val updater: UpdateViewModel = viewModel()
    val updateState by updater.state.collectAsState()
    val applyChanges: ApplyChangesViewModel = viewModel()
    val applyState by applyChanges.state.collectAsState()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(lifecycle, applyChanges) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            applyChanges.state.collect { state ->
                 if (state.restartRequested) applyChanges.restart { host, generation ->
                     HostRestartController.restart(context, host, generation)
                }
            }
        }
    }
    LaunchedEffect(applyState.message, lifecycle) {
        val message = applyState.message ?: return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            snackbar.showSnackbar(message, duration = SnackbarDuration.Long)
            applyChanges.clearMessage(message)
        }
    }
    LaunchedEffect(app) { updater.attach(app, automaticChecks = false) }
    LaunchedEffect(updater, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            updater.state.collect { state ->
                if (state.openUpdater) {
                    context.startActivity(Intent(context, UpdateActivity::class.java))
                    updater.acknowledgeAvailable()
                }
            }
        }
    }
    var themeEpoch by remember { mutableIntStateOf(0) }
    val mode = remember(themeEpoch) {
        ThemeMode.fromStorage(app.settings().getString(SettingsStore.KEY_THEME, ThemeMode.SYSTEM.name))
    }
    var tab by rememberSaveable { mutableStateOf(app.settings().startScreen().name) }
    var moduleRoute by rememberSaveable { mutableStateOf("list") }
    var moduleId by rememberSaveable { mutableStateOf("") }
    var settingsRoute by rememberSaveable { mutableStateOf("settings") }
    val requestedDestination by notificationDestination.collectAsState()
    LaunchedEffect(requestedDestination) {
        when (requestedDestination) {
            "patcher" -> tab = TopTab.PATCHER.name
            "catalog" -> { tab = TopTab.MODULES.name; moduleRoute = "catalog" }
        }
        if (requestedDestination != null) consumeNotification()
    }

    val selectedTab = TopTab.entries.firstOrNull { it.name == tab } ?: TopTab.HOME
    // Inactive tab state must not create spurious transitions or change saved-screen keys.
    val destination = when (selectedTab) {
        TopTab.MODULES -> ManagerDestination(
            selectedTab, moduleRoute,
            if (moduleRoute == "detail" || moduleRoute == "editor") moduleId else "",
        )
        TopTab.SETTINGS -> ManagerDestination(selectedTab, settingsRoute)
        else -> ManagerDestination(selectedTab)
    }

    fun goTab(destination: TopTab) {
        tab = destination.name
        if (destination != TopTab.SETTINGS) settingsRoute = "settings"
    }

    // A local function reference (::goBack) compares equal across recompositions,
    // even when its captured selectedTab changes. BackHandler's updated state can
    // then retain the initial HOME callback and consume Back without navigating.
    val goBack: () -> Unit = {
        if (selectedTab == TopTab.MODULES) {
            moduleRoute = when (moduleRoute) {
                "editor" -> "detail"
                "detail", "catalog" -> "list"
                else -> "list"
            }
        } else if (selectedTab == TopTab.SETTINGS) {
            settingsRoute = SettingsNavigation.parent(settingsRoute)
        }
    }

    BackHandler(enabled = destination.isNested, onBack = goBack)

    ModuledTheme(mode) {
        val dark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
        SideEffect {
            context.findActivity()?.window?.let { window ->
                WindowCompat.getInsetsController(window, window.decorView).apply {
                    isAppearanceLightStatusBars = !dark
                    isAppearanceLightNavigationBars = !dark
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    window.isNavigationBarContrastEnforced = false
                }
            }
        }
        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
            BoxWithConstraints {
                val useRail = maxWidth >= 600.dp
                val showRailLabels = maxHeight >= 480.dp
                val density = LocalDensity.current
                var navigationHeight by remember { mutableStateOf(80.dp) }
                // The editor handles IME insets separately; safeDrawing includes them.
                val bottomClearance = if (useRail) 0.dp else navigationHeight + 24.dp +
                    with(density) { WindowInsets.navigationBars.getBottom(this).toDp() }
                Row(Modifier.fillMaxSize()) {
                    if (useRail) {
                        ManagerNavigationRail(selectedTab, ::goTab, showRailLabels)
                    }
                    Box(Modifier.weight(1f).fillMaxHeight()) {
                        CompositionLocalProvider(LocalScreenBottomPadding provides bottomClearance) {
                            ManagerScreenTransition(destination) { screen ->
                                ModuledExpressiveTheme {
                                    val title = stringResource(screenTitle(screen))
                                    val appBarState = rememberTopAppBarState()
                                    val scrollBehavior = if (screen.tab == TopTab.SETTINGS && screen.isNested) {
                                        TopAppBarDefaults.pinnedScrollBehavior(appBarState)
                                    } else {
                                        TopAppBarDefaults.exitUntilCollapsedScrollBehavior(appBarState)
                                    }
                                    Scaffold(
                                        modifier = Modifier.fillMaxSize()
                                            .nestedScroll(scrollBehavior.nestedScrollConnection),
                                        containerColor = MaterialTheme.colorScheme.surface,
                                        contentWindowInsets = WindowInsets.safeDrawing.only(
                                            if (useRail) WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom
                                            else WindowInsetsSides.Horizontal,
                                        ),
                                        topBar = {
                                            if (screen.isNested) {
                                                TopAppBar(
                                                    title = { ScreenTitle(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                                    navigationIcon = {
                                                        IconButton(onClick = goBack) {
                                                            Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.cd_back))
                                                        }
                                                    },
                                                    colors = TopAppBarDefaults.topAppBarColors(
                                                        containerColor = MaterialTheme.colorScheme.surface,
                                                        scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                                                    ),
                                                    scrollBehavior = scrollBehavior,
                                                )
                                            } else {
                                                MediumFlexibleTopAppBar(
                                                    title = { ScreenTitle(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                                    colors = TopAppBarDefaults.topAppBarColors(
                                                        containerColor = MaterialTheme.colorScheme.surface,
                                                        scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                                                    ),
                                                    scrollBehavior = scrollBehavior,
                                                )
                                            }
                                        },
                                    ) { padding ->
                                        Box(
                                            modifier = Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding),
                                            contentAlignment = Alignment.TopCenter,
                                        ) {
                                            Box(Modifier.widthIn(max = ModuledSpacing.contentWidth).fillMaxSize()) {
                                                when (screen.tab) {
                                                    TopTab.HOME -> HomeScreen(
                                                        onOpenModules = { goTab(TopTab.MODULES) },
                                                        onOpenPatcher = { goTab(TopTab.PATCHER) },
                                                        onOpenCatalog = { moduleRoute = "catalog"; goTab(TopTab.MODULES) },
                                                    )
                                                    TopTab.MODULES -> when (screen.route) {
                                                        "catalog" -> CatalogScreen(
                                                            onBack = { moduleRoute = "list" },
                                                            onOpenModule = { moduleId = it; moduleRoute = "detail" },
                                                        )
                                                        "detail" -> ModuleDetailScreen(
                                                            moduleId = screen.moduleId,
                                                            onBack = { moduleRoute = "list" },
                                                            onEditConfig = { moduleId = it; moduleRoute = "editor" },
                                                        )
                                                        "editor" -> ConfigEditorScreen(
                                                            moduleId = screen.moduleId,
                                                            onBack = { moduleRoute = "detail" },
                                                        )
                                                        else -> ModulesScreen(
                                                            onOpenCatalog = { moduleRoute = "catalog" },
                                                            onOpenModule = { moduleId = it; moduleRoute = "detail" },
                                                            onOpenDiagnostics = {
                                                                tab = TopTab.SETTINGS.name
                                                                settingsRoute = "diagnostics"
                                                            },
                                                            onApplyChanges = applyChanges::apply,
                                                            applying = applyState.busy,
                                                        )
                                                    }
                                                    TopTab.PATCHER -> PatcherScreen()
                                                    TopTab.SETTINGS -> when (screen.route) {
                                                        "access" -> AccessScreen(onBack = { settingsRoute = "settings" })
                                                        SettingsNavigation.DIAGNOSTICS, SettingsNavigation.LOG_DIAGNOSTICS -> DiagnosticsScreen(
                                                            onBack = { settingsRoute = SettingsNavigation.parent(screen.route) },
                                                        )
                                                        else -> SettingsScreen(
                                                            section = SettingsSection.fromRoute(screen.route),
                                                            onOpenSection = { settingsRoute = it.route },
                                                            updateState = updateState,
                                                            onCheckUpdates = { context.startActivity(Intent(context, UpdateActivity::class.java)) },
                                                            onOpenDiagnostics = { settingsRoute = SettingsNavigation.LOG_DIAGNOSTICS },
                                                            onThemeChanged = { themeEpoch++ },
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        if (!useRail) {
                            Box(
                                modifier = Modifier.align(Alignment.BottomCenter)
                                    .windowInsetsPadding(WindowInsets.safeDrawing.only(
                                        WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom,
                                    ))
                                    .padding(horizontal = 16.dp, vertical = 12.dp),
                            ) {
                                ModuledExpressiveTheme {
                                    ManagerNavigationBar(
                                        selectedTab, ::goTab,
                                        Modifier.widthIn(max = 480.dp).fillMaxWidth().onSizeChanged {
                                            navigationHeight = with(density) { it.height.toDp() }
                                        },
                                    )
                                }
                            }
                        }
                        SnackbarHost(
                            hostState = snackbar,
                            modifier = Modifier.align(Alignment.BottomCenter)
                                .padding(horizontal = ModuledSpacing.screen)
                                .padding(bottom = bottomClearance),
                        )
                    }
                }
            }
        }
    }
}

/** Material fade-through between tabs; shared-axis motion for forward/back navigation. */
@Composable
private fun ManagerScreenTransition(
    destination: ManagerDestination,
    content: @Composable (ManagerDestination) -> Unit,
) {
    val savedScreens = rememberSaveableStateHolder()
    val slideDistance = with(LocalDensity.current) { 32.dp.roundToPx() }
    val forwardSign = if (LocalLayoutDirection.current == LayoutDirection.Ltr) 1 else -1
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current

    LaunchedEffect(destination) {
        focusManager.clearFocus()
        keyboard?.hide()
    }

    AnimatedContent(
        targetState = destination,
        modifier = Modifier.fillMaxSize().clipToBounds(),
        contentAlignment = Alignment.TopCenter,
        contentKey = { it.stateKey },
        transitionSpec = {
            val enter = fadeIn(tween(210, delayMillis = 90))
            val exit = fadeOut(tween(90))
            if (initialState.tab != targetState.tab) {
                (enter + scaleIn(tween(210, delayMillis = 90, easing = FastOutSlowInEasing), initialScale = 0.96f))
                    .togetherWith(exit)
                    .using(null)
            } else {
                val direction = if (targetState.depth >= initialState.depth) forwardSign else -forwardSign
                (enter + slideInHorizontally(tween(300, easing = FastOutSlowInEasing)) { direction * slideDistance })
                    .togetherWith(
                        exit + slideOutHorizontally(tween(300, easing = FastOutSlowInEasing)) { -direction * slideDistance },
                    )
                    .using(null)
            }
        },
        label = "Manager screen transition",
    ) { screen ->
        // Preserve scroll/draft state, and never expose the fading-out screen to input or TalkBack.
        savedScreens.SaveableStateProvider(screen.stateKey) {
            val inactiveModifier = if (screen == destination) Modifier else Modifier
                .clearAndSetSemantics { }
                .pointerInput(Unit) {
                    awaitPointerEventScope {
                        while (true) {
                            awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
                        }
                    }
                }
            Box(Modifier.fillMaxSize().then(inactiveModifier)) {
                content(screen)
            }
        }
    }
}

@Composable
private fun ManagerNavigationBar(selectedTab: TopTab, onSelected: (TopTab) -> Unit, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier,
        shape = MaterialTheme.shapes.extraLarge,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        contentColor = MaterialTheme.colorScheme.onSurface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        shadowElevation = 8.dp,
    ) {
        NavigationBar(
            containerColor = Color.Transparent,
            tonalElevation = 0.dp,
            windowInsets = WindowInsets(0, 0, 0, 0),
        ) {
            TopTab.entries.forEach { item ->
                NavigationBarItem(
                    selected = item == selectedTab,
                    onClick = { onSelected(item) },
                    colors = NavigationBarItemDefaults.colors(
                        selectedIconColor = MaterialTheme.colorScheme.onSecondaryContainer,
                        selectedTextColor = MaterialTheme.colorScheme.primary,
                        indicatorColor = MaterialTheme.colorScheme.secondaryContainer,
                        unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    ),
                    icon = {
                        // Keep the 64 dp selection pill with the library's 16 dp side padding.
                        Box(Modifier.width(32.dp), contentAlignment = Alignment.Center) {
                            Icon(if (item == selectedTab) item.selectedIcon else item.icon, null)
                        }
                    },
                    label = {
                        Text(
                            stringResource(item.label),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                )
            }
        }
    }
}

@Composable
private fun ManagerNavigationRail(selectedTab: TopTab, onSelected: (TopTab) -> Unit, showLabels: Boolean) {
    NavigationRail(
        modifier = Modifier.fillMaxHeight().windowInsetsPadding(
            WindowInsets.safeDrawing.only(WindowInsetsSides.Start + WindowInsetsSides.Vertical),
        ),
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        windowInsets = WindowInsets(0, 0, 0, 0),
        header = if (showLabels) {
            {
                TonalIcon(Icons.Filled.Extension, Modifier.padding(top = 12.dp, bottom = 24.dp), prominent = true)
            }
        } else null,
    ) {
        TopTab.entries.forEach { item ->
            NavigationRailItem(
                selected = item == selectedTab,
                onClick = { onSelected(item) },
                icon = {
                    Icon(
                        if (item == selectedTab) item.selectedIcon else item.icon,
                        contentDescription = if (showLabels) null else stringResource(item.label),
                    )
                },
                label = if (showLabels) { { Text(stringResource(item.label)) } } else null,
            )
            Spacer(Modifier.height(8.dp))
        }
    }
}

@StringRes
private fun screenTitle(destination: ManagerDestination): Int = when (destination.tab) {
    TopTab.HOME -> R.string.app_name
    TopTab.PATCHER -> R.string.screen_patcher
    TopTab.MODULES -> when (destination.route) {
        "catalog" -> R.string.screen_catalog
        "detail" -> R.string.screen_module_card
        "editor" -> R.string.screen_editor
        else -> R.string.screen_modules
    }
    TopTab.SETTINGS -> SettingsNavigation.title(destination.route)
}

private fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
