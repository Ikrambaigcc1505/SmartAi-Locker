package com.example

import android.app.Activity
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.WindowManager
import android.widget.Toast
import androidx.core.content.FileProvider
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.windowsizeclass.ExperimentalMaterial3WindowSizeClassApi
import androidx.compose.material3.windowsizeclass.WindowWidthSizeClass
import androidx.compose.material3.windowsizeclass.calculateWindowSizeClass
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.withResumed
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import com.example.ads.AdManager
import com.example.ads.BannerAdSlot
import com.example.config.WebsiteConfig
import com.example.data.VaultCategory
import com.example.security.AppLockMonitorService
import com.example.security.PanicGestureBroadcastReceiver
import com.example.security.PanicLockEventBus
import com.example.security.PanicLockSensorService
import com.example.security.PanicTriggerReason
import com.example.security.showToastSafe
import com.example.security.startActivitySafely
import com.example.ui.components.UpdatePromptDialog
import com.example.ui.components.VaultMediaViewerDialog
import com.example.ui.navigation.VaultRoute
import com.example.ui.screens.AppDisguiseScreen
import com.example.ui.screens.AppLockerScreen
import com.example.ui.screens.HomeDashboardScreen
import com.example.ui.screens.LockScreen
import com.example.ui.screens.OnboardingScreen
import com.example.ui.screens.PrivacyGuaranteeScreen
import com.example.ui.screens.PrivacyPolicyConfig
import com.example.ui.screens.SettingsScreen
import com.example.ui.screens.SmartAiIntruderScreen
import com.example.ui.screens.SplashScreen
import com.example.ui.screens.SystemConnectivityLockScreen
import com.example.ui.screens.TrashAndBackupScreen
import com.example.ui.screens.VaultCategoryScreen
import com.example.ui.theme.SmartAiLockerTheme
import com.example.viewmodel.AppLockPhase
import com.example.viewmodel.MainViewModel
import kotlinx.coroutines.launch

class MainActivity : FragmentActivity() {

    private val viewModel: MainViewModel by viewModels()
    private lateinit var adManager: AdManager

    @OptIn(ExperimentalMaterial3WindowSizeClassApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        adManager = (application as SmartAiApplication).adManager.apply {
            initializeInBackground()
            requestConsentInfo(this@MainActivity)
        }
        handleInterceptIntent(intent)

        setContent {
            val windowSizeClass = calculateWindowSizeClass(this)
            val config by viewModel.securityConfig.collectAsStateWithLifecycle()
            val lockPhase by viewModel.lockPhase.collectAsStateWithLifecycle()

            val lockedTargetAppLabel by viewModel.lockedTargetAppLabel.collectAsStateWithLifecycle()

            // Dynamically enforce FLAG_SECURE only when explicitly enabled in Settings and vault is unlocked
            // (keeps Splash, Onboarding / Create Vault, and Lock screens screenshot-friendly for verification).
            LaunchedEffect(config.flagSecureEnabled, lockPhase) {
                if (config.flagSecureEnabled && lockPhase == AppLockPhase.UNLOCKED) {
                    window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                } else {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
                }
            }

            // Ensure lock overlay presents reliably over keyguard/transitions when intercepting an external app.
            LaunchedEffect(lockPhase, lockedTargetAppLabel) {
                updateLockOverlayWindowFlags(
                    lockedForExternalApp = lockPhase == AppLockPhase.LOCKED && !lockedTargetAppLabel.isNullOrBlank()
                )
            }

            // SensorManager Panic Lock Service (monitors Shake & Face-Down while vault session is unlocked)
            LaunchedEffect(config.panicLockEnabled, lockPhase) {
                if (config.panicLockEnabled && lockPhase == AppLockPhase.UNLOCKED) {
                    PanicLockSensorService.start(applicationContext)
                } else {
                    PanicLockSensorService.stop(applicationContext)
                }
            }

            LaunchedEffect(config.panicLockEnabled) {
                if (!config.panicLockEnabled) return@LaunchedEffect
                PanicLockEventBus.events.collect { reason ->
                    viewModel.triggerPanicLock(reason)
                }
            }

            // Return seamlessly to the target app immediately after external app-lock auth passes
            LaunchedEffect(Unit) {
                viewModel.externalAppUnlockedEvent.collect {
                    moveTaskToBack(true)
                }
            }

            // Directly launch target app from App Locker (unlocked directly or after passing lock screen auth)
            LaunchedEffect(Unit) {
                viewModel.launchExternalAppEvent.collect { pkg ->
                    val launchIntent = runCatching {
                        packageManager.getLaunchIntentForPackage(pkg)
                    }.getOrNull()
                    if (launchIntent != null) {
                        this@MainActivity.startActivitySafely(
                            intent = launchIntent,
                            tag = "MainActivity",
                            errorMessage = "Unable to open selected app."
                        )
                    } else {
                        this@MainActivity.showToastSafe("Unable to open selected app.")
                    }
                }
            }

            // Secure temporary FileProvider handoff for Office / binary documents inside encrypted vault
            LaunchedEffect(Unit) {
                viewModel.openExternalDocumentEvent.collect { (tempFile, mimeType) ->
                    runCatching {
                        require(tempFile.exists()) { "Temporary preview file missing" }
                        val contentUri = FileProvider.getUriForFile(
                            this@MainActivity,
                            "$packageName.fileprovider",
                            tempFile
                        )
                        val viewIntent = Intent(Intent.ACTION_VIEW).apply {
                            setDataAndType(contentUri, mimeType.ifBlank { "*/*" })
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        val chooser = Intent.createChooser(viewIntent, "Open encrypted preview with")
                        if (!this@MainActivity.startActivitySafely(
                                intent = chooser,
                                tag = "MainActivity",
                                errorMessage = "No installed app can open this document format. Tap Unhide to restore it to Documents/SmartAiLocker."
                            )
                        ) {
                            Log.w("MainActivity", "Document chooser launch returned false for $mimeType")
                        }
                    }.onFailure { err ->
                        Log.w("MainActivity", "Document handoff failed: ${err.message}", err)
                        this@MainActivity.showToastSafe(
                            "No installed app can open this document format. Tap Unhide to restore it to Documents/SmartAiLocker.",
                            Toast.LENGTH_LONG
                        )
                    }
                }
            }

            // Package-scoped BroadcastReceiver for immediate session clearing on panic gesture
            DisposableEffect(config.panicLockEnabled) {
                if (!config.panicLockEnabled) {
                    onDispose { }
                } else {
                    val receiver = PanicGestureBroadcastReceiver { reason ->
                        viewModel.triggerPanicLock(reason)
                    }
                    ContextCompat.registerReceiver(
                        applicationContext,
                        receiver,
                        PanicGestureBroadcastReceiver.createIntentFilter(),
                        ContextCompat.RECEIVER_NOT_EXPORTED
                    )
                    onDispose {
                        runCatching { applicationContext.unregisterReceiver(receiver) }
                    }
                }
            }

            // Anti-kill & background AppState observer
            DisposableEffect(Unit) {
                val observer = LifecycleEventObserver { _, event ->
                    when (event) {
                        Lifecycle.Event.ON_STOP -> viewModel.onAppBackgrounded()
                        Lifecycle.Event.ON_START -> {
                            val wasUnlocked = viewModel.lockPhase.value == AppLockPhase.UNLOCKED
                            val suppressAd = viewModel.shouldSuppressAppOpenAd()
                            viewModel.onAppForegrounded()
                            if (wasUnlocked && !suppressAd && viewModel.lockPhase.value == AppLockPhase.UNLOCKED) {
                                adManager.showAppOpenIfAvailable(this@MainActivity)
                            }
                        }
                        else -> Unit
                    }
                }
                ProcessLifecycleOwner.get().lifecycle.addObserver(observer)
                onDispose {
                    ProcessLifecycleOwner.get().lifecycle.removeObserver(observer)
                }
            }

            SmartAiLockerTheme(
                themeMode = config.themeMode,
                accentTheme = config.accentTheme
            ) {
                SmartAiAppRoot(
                    widthSizeClass = windowSizeClass.widthSizeClass,
                    viewModel = viewModel,
                    adManager = adManager,
                    hostActivity = this@MainActivity,
                    lockPhase = lockPhase
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleInterceptIntent(intent)
    }

    private fun handleInterceptIntent(intent: Intent?) {
        // Public Privacy Policy & Terms deep-links / HTTPS URLs — work WITHOUT login/PIN authentication
        if (PrivacyPolicyConfig.isPrivacyPolicyIntent(intent)) {
            viewModel.openPublicPrivacyPolicy()
            return
        }
        if (WebsiteConfig.isTermsIntent(intent)) {
            val opened = WebsiteConfig.openExternalUrl(this, WebsiteConfig.TERMS_URL)
            if (!opened) {
                viewModel.openPublicPrivacyPolicy()
            }
            return
        }
        if (intent?.getBooleanExtra(PanicLockSensorService.EXTRA_PANIC_LOCK_TRIGGERED, false) == true) {
            val reason = intent.getStringExtra(PanicLockSensorService.EXTRA_PANIC_REASON)
                ?.let { name -> PanicTriggerReason.entries.firstOrNull { it.name == name } }
            viewModel.triggerPanicLock(reason)
            return
        }
        val pkg = intent?.getStringExtra(AppLockMonitorService.EXTRA_LOCKED_TARGET_PACKAGE)
        if (!pkg.isNullOrBlank()) {
            viewModel.onExternalLockedAppIntercepted(pkg)
        }
    }

    @Suppress("DEPRECATION")
    private fun updateLockOverlayWindowFlags(lockedForExternalApp: Boolean) {
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                setShowWhenLocked(lockedForExternalApp)
                setTurnScreenOn(lockedForExternalApp)
            } else if (lockedForExternalApp) {
                window.addFlags(
                    WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                        WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
                )
            } else {
                window.clearFlags(
                    WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                        WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
                )
            }
        }
    }
}

private fun navigateToDeviceHome(activity: Activity) {
    val homeIntent = Intent(Intent.ACTION_MAIN).apply {
        addCategory(Intent.CATEGORY_HOME)
        flags = Intent.FLAG_ACTIVITY_NEW_TASK
    }
    runCatching { activity.startActivity(homeIntent) }
}

@Composable
private fun SmartAiAppRoot(
    widthSizeClass: WindowWidthSizeClass,
    viewModel: MainViewModel,
    adManager: AdManager,
    hostActivity: Activity,
    lockPhase: AppLockPhase
) {
    val config by viewModel.securityConfig.collectAsStateWithLifecycle()
    val isPublicPrivacyPolicyOpen by viewModel.isPublicPrivacyPolicyOpen.collectAsStateWithLifecycle()
    val failedAttempts by viewModel.failedAttempts.collectAsStateWithLifecycle()
    val authErrorMessage by viewModel.authErrorMessage.collectAsStateWithLifecycle()
    val isDecoySession by viewModel.isDecoySession.collectAsStateWithLifecycle()
    val activeItems by viewModel.activeVaultItems.collectAsStateWithLifecycle()
    val trashItems by viewModel.trashItems.collectAsStateWithLifecycle()
    val lockedApps by viewModel.lockedApps.collectAsStateWithLifecycle()
    val intruderLogs by viewModel.intruderLogs.collectAsStateWithLifecycle()
    val installedApps by viewModel.installedApps.collectAsStateWithLifecycle()
    val permissionStatus by viewModel.permissionStatus.collectAsStateWithLifecycle()
    val aiCandidates by viewModel.aiCandidates.collectAsStateWithLifecycle()
    val previewPayload by viewModel.previewPayload.collectAsStateWithLifecycle()
    val isBusy by viewModel.isBusy.collectAsStateWithLifecycle()
    val transferProgress by viewModel.transferProgress.collectAsStateWithLifecycle()
    val pendingDeleteConfirmation by viewModel.pendingDeleteConfirmation.collectAsStateWithLifecycle()
    val isPanicSensorMonitoring by viewModel.isPanicSensorMonitoring.collectAsStateWithLifecycle()
    val statusToast by viewModel.statusToast.collectAsStateWithLifecycle()
    val availableUpdateManifest by viewModel.availableUpdateManifest.collectAsStateWithLifecycle()
    val isUpdateDialogVisible by viewModel.isUpdateDialogVisible.collectAsStateWithLifecycle()
    val isCheckingForUpdates by viewModel.isCheckingForUpdates.collectAsStateWithLifecycle()
    val updateStatusMessage by viewModel.updateStatusMessage.collectAsStateWithLifecycle()
    val updateDownloadState by viewModel.updateDownloadState.collectAsStateWithLifecycle()
    val lockedTargetAppName by viewModel.lockedTargetAppLabel.collectAsStateWithLifecycle()

    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    // Android 11+ MediaStore.createDeleteRequest system confirmation launcher for true Gallery hiding
    val systemDeleteLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        viewModel.onSystemDeleteConfirmationResult(result.resultCode == Activity.RESULT_OK)
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(pendingDeleteConfirmation, lifecycleOwner) {
        val pending = pendingDeleteConfirmation ?: return@LaunchedEffect
        runCatching {
            lifecycleOwner.lifecycle.withResumed {
                if (hostActivity.isFinishing || hostActivity.isDestroyed) {
                    viewModel.onSystemDeleteConfirmationResult(approved = false)
                } else {
                    systemDeleteLauncher.launch(
                        IntentSenderRequest.Builder(pending.intentSender).build()
                    )
                }
            }
        }.onFailure { err ->
            Log.w("MainActivity", "System delete confirmation launch failed: ${err.message}", err)
            viewModel.onSystemDeleteConfirmationResult(approved = false)
        }
    }

    LaunchedEffect(statusToast) {
        val msg = statusToast ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg)
        viewModel.clearStatusToast()
    }

    // Public Privacy Policy route rendered ABOVE any auth guard (Splash/Onboarding/LockScreen)
    if (isPublicPrivacyPolicyOpen) {
        PrivacyGuaranteeScreen(
            adManager = adManager,
            onBack = { viewModel.closePublicPrivacyPolicy() }
        )
        return
    }

    AnimatedContent(
        targetState = lockPhase,
        transitionSpec = {
            fadeIn(animationSpec = tween(320)) togetherWith fadeOut(animationSpec = tween(220))
        },
        label = "lockPhase"
    ) { phase ->
        when (phase) {
            AppLockPhase.SPLASH -> SplashScreen()

            AppLockPhase.ONBOARDING -> {
                OnboardingScreen(
                    onComplete = { pin, pinLength, pattern, q1, a1, q2, a2, bio, decoy ->
                        viewModel.completeOnboarding(
                            pin = pin,
                            pinLength = pinLength,
                            pattern = pattern,
                            question1 = q1,
                            answer1 = a1,
                            question2 = q2,
                            answer2 = a2,
                            enableBiometric = bio,
                            decoyPin = decoy
                        )
                    },
                    onOpenPrivacyPolicy = { viewModel.openPublicPrivacyPolicy() }
                )
            }

            AppLockPhase.LOCKED -> {
                LockScreen(
                    config = config,
                    failedAttempts = failedAttempts,
                    authErrorMessage = authErrorMessage,
                    lockedTargetAppName = lockedTargetAppName,
                    onDismissFakeCrashToHome = {
                        viewModel.dismissLockedTargetAfterCancel()
                        navigateToDeviceHome(hostActivity)
                    },
                    onCalculatorTrigger = { expr -> viewModel.handleCalculatorEquals(expr) },
                    onPinSubmit = { pin, owner -> viewModel.submitPinAttempt(pin, owner) },
                    onPatternSubmit = { pattern, owner -> viewModel.submitPatternAttempt(pattern, owner) },
                    onBiometricUnlock = { viewModel.unlockViaBiometric() },
                    onVerifySecurityQuestions = { a1, a2 -> viewModel.verifySecurityAnswers(a1, a2) },
                    onResetMasterPin = { newPin, len, newPattern ->
                        viewModel.resetMasterPinAndPattern(newPin, len, newPattern)
                    },
                    onClearError = { viewModel.clearAuthError() },
                    onOpenPrivacyPolicy = { viewModel.openPublicPrivacyPolicy() }
                )
            }

            AppLockPhase.UNLOCKED -> {
                val navController = rememberNavController()
                val backStackEntry by navController.currentBackStackEntryAsState()
                val currentDestination = backStackEntry?.destination
                val useRail = widthSizeClass != WindowWidthSizeClass.Compact

                val topDestinations = listOf(
                    Triple(VaultRoute.Home, "Vault", Icons.Default.Home),
                    Triple(VaultRoute.AppLocker, "App Lock", Icons.Default.Apps),
                    Triple(VaultRoute.SmartAiIntruder, "SmartAI", Icons.Default.AutoAwesome),
                    Triple(VaultRoute.Settings, "Settings", Icons.Default.Settings)
                )

                val showPrimaryNav = currentDestination?.let { dest ->
                    dest.hasRoute<VaultRoute.Home>() ||
                        dest.hasRoute<VaultRoute.AppLocker>() ||
                        dest.hasRoute<VaultRoute.SmartAiIntruder>() ||
                        dest.hasRoute<VaultRoute.Settings>()
                } ?: true

                fun triggerRewardedUnlock(activity: Activity?) {
                    adManager.showRewarded(
                        activity = activity,
                        onRewardEarned = { viewModel.unlockProWithReward() },
                        onUnavailable = {
                            scope.launch {
                                snackbarHostState.showSnackbar("Rewarded ad loading. Try again in a moment.")
                            }
                        }
                    )
                }

                Scaffold(
                    snackbarHost = { SnackbarHost(snackbarHostState) },
                    contentWindowInsets = WindowInsets.safeDrawing,
                    bottomBar = {
                        if (!useRail && showPrimaryNav) {
                            Column {
                                BannerAdSlot(adManager = adManager)
                                NavigationBar(windowInsets = WindowInsets.navigationBars) {
                                    topDestinations.forEach { (route, label, icon) ->
                                        val selected = when (route) {
                                            VaultRoute.Home -> currentDestination?.hasRoute<VaultRoute.Home>() == true
                                            VaultRoute.AppLocker -> currentDestination?.hasRoute<VaultRoute.AppLocker>() == true
                                            VaultRoute.SmartAiIntruder -> currentDestination?.hasRoute<VaultRoute.SmartAiIntruder>() == true
                                            VaultRoute.Settings -> currentDestination?.hasRoute<VaultRoute.Settings>() == true
                                            else -> false
                                        }
                                        NavigationBarItem(
                                            selected = selected,
                                            onClick = {
                                                navController.navigate(route) {
                                                    popUpTo(VaultRoute.Home) { saveState = true }
                                                    launchSingleTop = true
                                                    restoreState = true
                                                }
                                            },
                                            icon = { Icon(icon, contentDescription = label) },
                                            label = { Text(label) }
                                        )
                                    }
                                }
                            }
                        }
                    }
                ) { innerPadding ->
                    Row(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(innerPadding)
                    ) {
                        if (useRail && showPrimaryNav) {
                            NavigationRail(modifier = Modifier.fillMaxHeight()) {
                                topDestinations.forEach { (route, label, icon) ->
                                    val selected = when (route) {
                                        VaultRoute.Home -> currentDestination?.hasRoute<VaultRoute.Home>() == true
                                        VaultRoute.AppLocker -> currentDestination?.hasRoute<VaultRoute.AppLocker>() == true
                                        VaultRoute.SmartAiIntruder -> currentDestination?.hasRoute<VaultRoute.SmartAiIntruder>() == true
                                        VaultRoute.Settings -> currentDestination?.hasRoute<VaultRoute.Settings>() == true
                                        else -> false
                                    }
                                    NavigationRailItem(
                                        selected = selected,
                                        onClick = {
                                            navController.navigate(route) {
                                                popUpTo(VaultRoute.Home) { saveState = true }
                                                launchSingleTop = true
                                                restoreState = true
                                            }
                                        },
                                        icon = { Icon(icon, contentDescription = label) },
                                        label = { Text(label) }
                                    )
                                }
                            }
                        }

                        Column(modifier = Modifier.weight(1f).fillMaxHeight()) {
                            if (isBusy && transferProgress == null) {
                                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                            }

                            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                                NavHost(
                                    navController = navController,
                                    startDestination = VaultRoute.Home
                                ) {
                                    composable<VaultRoute.Home> {
                                        HomeDashboardScreen(
                                            config = config,
                                            permissionStatus = permissionStatus,
                                            activeItems = activeItems,
                                            trashCount = trashItems.size,
                                            lockedApps = lockedApps,
                                            intruderLogs = intruderLogs,
                                            isDecoySession = isDecoySession,
                                            isPanicSensorMonitoring = isPanicSensorMonitoring,
                                            adManager = adManager,
                                            onOpenCategory = { cat ->
                                                navController.navigate(VaultRoute.CategoryVault(cat.name))
                                            },
                                            onOpenAppLocker = {
                                                navController.navigate(VaultRoute.AppLocker)
                                            },
                                            onOpenConnectivityLock = {
                                                navController.navigate(VaultRoute.ConnectivityLock)
                                            },
                                            onOpenSmartAiIntruder = {
                                                navController.navigate(VaultRoute.SmartAiIntruder)
                                            },
                                            onOpenTrashAndBackup = {
                                                navController.navigate(VaultRoute.TrashAndBackup)
                                            },
                                            onOpenSettings = {
                                                navController.navigate(VaultRoute.Settings)
                                            },
                                            onOpenPrivacyPolicy = {
                                                navController.navigate(VaultRoute.PrivacyGuarantee)
                                            },
                                            onToggleKeepUnlockedDuringPlayback = {
                                                viewModel.setKeepUnlockedDuringPlayback(it)
                                            },
                                            onLockNow = { viewModel.lockVaultNow() }
                                        )
                                    }

                                    composable<VaultRoute.CategoryVault> { entry ->
                                        val route = entry.toRoute<VaultRoute.CategoryVault>()
                                        val category = VaultCategory.entries.firstOrNull {
                                            it.name == route.categoryName
                                        } ?: VaultCategory.PHOTOS
                                        val catItems = activeItems.filter { it.category == category.name }

                                        VaultCategoryScreen(
                                            category = category,
                                            items = catItems,
                                            transferProgress = transferProgress,
                                            onCancelTransfer = { viewModel.cancelActiveTransfer() },
                                            onLoadThumbnail = { item -> viewModel.loadVaultThumbnail(item) },
                                            onBack = {
                                                adManager.maybeShowInterstitial(hostActivity) {
                                                    navController.popBackStack()
                                                }
                                            },
                                            onImportUris = { uris ->
                                                viewModel.importFilesToVault(uris, category)
                                            },
                                            onOpenItem = { item -> viewModel.openVaultItem(item) },
                                            onUnhideItem = { item -> viewModel.unhideItem(item) },
                                            onUnhideItems = { items -> viewModel.unhideItems(items) },
                                            onSystemPickerStateChanged = { active ->
                                                viewModel.setSystemPickerActive(active)
                                            },
                                            onSoftDeleteItem = { item -> viewModel.softDeleteItem(item) },
                                            onPermanentDeleteItem = { item -> viewModel.permanentDeleteItem(item) }
                                        )
                                    }

                                    composable<VaultRoute.AppLocker> {
                                        AppLockerScreen(
                                            config = config,
                                            permissionStatus = permissionStatus,
                                            installedApps = installedApps,
                                            onBack = { navController.popBackStack() },
                                            onRefresh = { viewModel.refreshPermissionsAndApps() },
                                            onRestartMonitor = { viewModel.restartAppGuardMonitor() },
                                            onToggleAppLock = { app, locked ->
                                                viewModel.toggleAppLock(app, locked)
                                            },
                                            onLaunchApp = { app ->
                                                viewModel.launchAppFromLocker(app)
                                            },
                                            onToggleSettingsLock = { locked ->
                                                viewModel.toggleConnectivityLock(settingsApp = locked)
                                            },
                                            onToggleNotificationLock = { locked ->
                                                viewModel.toggleConnectivityLock(notificationPanel = locked)
                                            },
                                            onToggleKeepUnlockedDuringPlayback = { enabled ->
                                                viewModel.setKeepUnlockedDuringPlayback(enabled)
                                            }
                                        )
                                    }

                                    composable<VaultRoute.ConnectivityLock> {
                                        SystemConnectivityLockScreen(
                                            config = config,
                                            onBack = { navController.popBackStack() },
                                            onUpdateLock = { wifi, data, bt, usb, settings, notif ->
                                                viewModel.toggleConnectivityLock(
                                                    wifi = wifi,
                                                    mobileData = data,
                                                    bluetooth = bt,
                                                    usb = usb,
                                                    settingsApp = settings,
                                                    notificationPanel = notif
                                                )
                                            }
                                        )
                                    }

                                    composable<VaultRoute.SmartAiIntruder> {
                                        SmartAiIntruderScreen(
                                            config = config,
                                            permissionStatus = permissionStatus,
                                            aiCandidates = aiCandidates,
                                            intruderLogs = intruderLogs,
                                            onBack = { navController.popBackStack() },
                                            onScanUris = { uris -> viewModel.scanCandidateUris(uris) },
                                            onSystemPickerStateChanged = { active ->
                                                viewModel.setSystemPickerActive(active)
                                            },
                                            onAutoHideCandidate = { cand -> viewModel.autoHideCandidate(cand) },
                                            onAutoHideAll = { viewModel.autoHideAllSuggested() },
                                            onReclassifyVault = { viewModel.reclassifyVaultItems() },
                                            onToggleIntruderSelfie = { enabled ->
                                                viewModel.setIntruderSelfieEnabled(enabled)
                                            },
                                            onTestIntruderSelfie = { owner ->
                                                viewModel.triggerManualIntruderSelfieTest(owner)
                                            },
                                            onLoadIntruderPhoto = { file ->
                                                viewModel.loadDecryptedIntruderPhoto(file)
                                            },
                                            onDeleteIntruderLog = { log ->
                                                viewModel.deleteIntruderLog(log)
                                            },
                                            onClearIntruderLogs = { viewModel.clearAllIntruderLogs() },
                                            onSaveDecoyPin = { pin, enabled ->
                                                viewModel.updateDecoyPin(pin, enabled)
                                            },
                                            onToggleDecoy = { enabled -> viewModel.toggleDecoyVault(enabled) },
                                            onRefreshPermissions = { viewModel.refreshPermissionStatus() },
                                            onWatchRewardedUnlock = { act -> triggerRewardedUnlock(act) }
                                        )
                                    }

                                    composable<VaultRoute.TrashAndBackup> {
                                        TrashAndBackupScreen(
                                            trashItems = trashItems,
                                            onBack = { navController.popBackStack() },
                                            onExportBackup = { pass, uri ->
                                                viewModel.exportEncryptedBackup(pass, uri)
                                            },
                                            onImportBackup = { uri, pass ->
                                                viewModel.importEncryptedBackup(uri, pass)
                                            },
                                            onRestoreFromTrash = { item ->
                                                viewModel.restoreItemFromTrash(item)
                                            },
                                            onPermanentDelete = { item ->
                                                viewModel.permanentDeleteItem(item)
                                            },
                                            onSystemPickerStateChanged = { active ->
                                                viewModel.setSystemPickerActive(active)
                                            }
                                        )
                                    }

                                    composable<VaultRoute.Settings> {
                                        SettingsScreen(
                                            config = config,
                                            permissionStatus = permissionStatus,
                                            isPanicSensorMonitoring = isPanicSensorMonitoring,
                                            isCheckingForUpdates = isCheckingForUpdates,
                                            updateStatusMessage = updateStatusMessage,
                                            onBack = { navController.popBackStack() },
                                            onRefreshPermissions = { viewModel.refreshPermissionStatus() },
                                            onOpenAppLocker = { navController.navigate(VaultRoute.AppLocker) },
                                            onSetThemeMode = { viewModel.setThemeMode(it) },
                                            onSetAccentTheme = { viewModel.setAccentTheme(it) },
                                            onSetPreferredAuth = { viewModel.setPreferredAuthMethod(it) },
                                            onSetBiometricEnabled = { viewModel.setBiometricEnabled(it) },
                                            onSetIntruderSelfieEnabled = { viewModel.setIntruderSelfieEnabled(it) },
                                            onSetAutoLockTimer = { preset, custom ->
                                                viewModel.setAutoLockTimer(preset, custom)
                                            },
                                            onSetKeepUnlockedDuringPlayback = {
                                                viewModel.setKeepUnlockedDuringPlayback(it)
                                            },
                                            onSetBackgroundAudioPlay = {
                                                viewModel.setBackgroundAudioPlay(it)
                                            },
                                            onSetFlagSecure = { viewModel.setFlagSecureEnabled(it) },
                                            onSetRandomizeKeypad = { viewModel.setRandomizeKeypad(it) },
                                            onSetFakeCrashEnabled = { viewModel.setFakeCrashEnabled(it) },
                                            onSetPanicLockEnabled = { viewModel.setPanicLockEnabled(it) },
                                            onOpenAppDisguise = {
                                                navController.navigate(VaultRoute.AppDisguise)
                                            },
                                            onOpenPrivacyGuarantee = {
                                                navController.navigate(VaultRoute.PrivacyGuarantee)
                                            },
                                            onCheckForUpdates = {
                                                viewModel.checkForUpdates(userInitiated = true)
                                            },
                                            onVerifyCurrentPin = { pin ->
                                                viewModel.verifyMasterPinDirect(pin)
                                            },
                                            onUpdatePinAndPattern = { newPin, len, newPattern ->
                                                viewModel.resetMasterPinAndPattern(newPin, len, newPattern)
                                            },
                                            onUpdateSecurityQuestions = { q1, a1, q2, a2 ->
                                                viewModel.updateSecurityQuestions(q1, a1, q2, a2)
                                            },
                                            onWatchRewardedUnlock = { act -> triggerRewardedUnlock(act) }
                                        )
                                    }

                                    composable<VaultRoute.AppDisguise> {
                                        AppDisguiseScreen(
                                            config = config,
                                            onBack = { navController.popBackStack() },
                                            onSelectDisguiseMode = { mode -> viewModel.setDisguiseMode(mode) },
                                            onSetRandomizeKeypad = { viewModel.setRandomizeKeypad(it) },
                                            onSetFakeCrashEnabled = { viewModel.setFakeCrashEnabled(it) }
                                        )
                                    }

                                    composable<VaultRoute.PrivacyGuarantee> {
                                        PrivacyGuaranteeScreen(
                                            adManager = adManager,
                                            onBack = { navController.popBackStack() }
                                        )
                                    }
                                }
                            }

                            if (useRail && showPrimaryNav) {
                                BannerAdSlot(adManager = adManager)
                            }
                        }
                    }

                    VaultMediaViewerDialog(
                        payload = previewPayload,
                        backgroundAudioPlay = config.backgroundAudioPlay,
                        keepUnlockedDuringPlayback = config.keepUnlockedDuringPlayback,
                        onToggleKeepUnlockedDuringPlayback = { viewModel.setKeepUnlockedDuringPlayback(it) },
                        onNavigateImage = { idx -> viewModel.navigateImagePreview(idx) },
                        onOpenDocumentExternally = { item -> viewModel.openExternalDocumentFromPreview(item) },
                        onPlaybackActiveChanged = { viewModel.setMediaPlaying(it) },
                        onClose = { viewModel.closePreview() }
                    )
                }
            }
        }
    }

    val activeManifest = availableUpdateManifest
    if (isUpdateDialogVisible &&
        activeManifest != null &&
        (lockPhase == AppLockPhase.UNLOCKED || (activeManifest.forceUpdate && lockedTargetAppName == null && lockPhase != AppLockPhase.SPLASH))
    ) {
        UpdatePromptDialog(
            manifest = activeManifest,
            downloadState = updateDownloadState,
            onUpdateNow = { viewModel.performPrimaryUpdateAction(hostActivity) },
            onDownloadDirectApk = { viewModel.startApkDownloadAndInstall(hostActivity) },
            onOpenUnknownSourcesSettings = { viewModel.openUnknownSourcesSettings(hostActivity) },
            onRetryInstall = { viewModel.retryInstallDownloadedApk(hostActivity) },
            onOpenInBrowserFallback = { viewModel.openUpdateInBrowserFallback(hostActivity) },
            onDismiss = { viewModel.dismissUpdateDialog() }
        )
    }
}
