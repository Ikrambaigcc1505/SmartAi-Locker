package com.example.viewmodel

import android.app.Application
import android.content.Context
import android.content.IntentSender
import android.graphics.Bitmap
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.viewModelScope
import com.example.BuildConfig
import com.example.data.AccentTheme
import com.example.data.AiScanCandidate
import com.example.data.AuthMethod
import com.example.data.AutoLockPreset
import com.example.data.DisguiseMode
import com.example.data.InstalledAppInfo
import com.example.data.InstalledAppsRepository
import com.example.data.IntruderLogEntity
import com.example.data.LockedAppEntity
import com.example.data.SecurityConfigState
import com.example.data.SecurityPreferences
import com.example.data.SmartAiClassifier
import com.example.data.SystemPermissionStatus
import com.example.data.ThemeMode
import com.example.data.VaultCategory
import com.example.data.VaultDatabase
import com.example.data.VaultImportOutcome
import com.example.data.VaultItemEntity
import com.example.data.VaultRepository
import com.example.security.AppDisguiseManager
import com.example.security.AppLockAccessibilityService
import com.example.security.AppLockEngine
import com.example.security.AppLockMonitorService
import com.example.security.CalculatorEngine
import com.example.security.IntruderCameraHelper
import com.example.security.PanicLockEventBus
import com.example.security.PanicLockSensorService
import com.example.security.SystemPermissionsHelper
import com.example.security.findActivity
import com.example.update.AppUpdateManifest
import com.example.update.AppUpdateRepository
import com.example.update.UpdateCheckResult
import com.example.update.UpdateDownloadState
import com.example.update.UpdateInstallLaunchOutcome
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

enum class AppLockPhase {
    SPLASH,
    ONBOARDING,
    LOCKED,
    UNLOCKED
}

data class VaultTransferProgress(
    val operationLabel: String,
    val currentFileName: String,
    val currentFileIndex: Int,
    val totalFiles: Int,
    val fraction: Float? = null,
    val canCancel: Boolean = true
)

data class PendingSourceDeleteUi(
    val entity: VaultItemEntity,
    val intentSender: IntentSender,
    val mediaUri: Uri,
    val candidateId: String? = null
)

sealed interface PreviewPayload {
    data object None : PreviewPayload
    data class Loading(val item: VaultItemEntity) : PreviewPayload
    data class ImageBytes(
        val item: VaultItemEntity,
        val bytes: ByteArray,
        val siblingImages: List<VaultItemEntity> = emptyList(),
        val currentIndex: Int = 0
    ) : PreviewPayload
    data class VideoFile(val item: VaultItemEntity, val tempFile: File) : PreviewPayload
    data class AudioFile(val item: VaultItemEntity, val tempFile: File) : PreviewPayload
    data class PdfFile(val item: VaultItemEntity, val tempFile: File) : PreviewPayload
    data class TextContent(val item: VaultItemEntity, val text: String) : PreviewPayload
    data class ArchiveOrBinary(
        val item: VaultItemEntity,
        val entries: List<String>,
        val infoSummary: String,
        val canOpenExternally: Boolean = true
    ) : PreviewPayload
    data class Error(val item: VaultItemEntity, val message: String) : PreviewPayload
}

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val appContext = application.applicationContext
    private val prefs = SecurityPreferences(appContext)
    private val database = VaultDatabase.getInstance(appContext)
    private val repository = VaultRepository(appContext, database.vaultDao(), prefs)
    private val appsRepository = InstalledAppsRepository(appContext)
    private val updateRepository = AppUpdateRepository(appContext)

    val securityConfig: StateFlow<SecurityConfigState> = prefs.configFlow.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = SecurityConfigState()
    )

    val isPanicSensorMonitoring: StateFlow<Boolean> = PanicLockEventBus.isMonitoring

    private val _lockPhase = MutableStateFlow(AppLockPhase.SPLASH)
    val lockPhase: StateFlow<AppLockPhase> = _lockPhase.asStateFlow()

    // Public Privacy Policy route flag — works BEFORE/ABOVE Splash, Onboarding, and LockScreen (no login required)
    private val _isPublicPrivacyPolicyOpen = MutableStateFlow(false)
    val isPublicPrivacyPolicyOpen: StateFlow<Boolean> = _isPublicPrivacyPolicyOpen.asStateFlow()

    private val _isDecoySession = MutableStateFlow(false)
    val isDecoySession: StateFlow<Boolean> = _isDecoySession.asStateFlow()

    private val _failedAttempts = MutableStateFlow(0)
    val failedAttempts: StateFlow<Int> = _failedAttempts.asStateFlow()

    private val _authErrorMessage = MutableStateFlow<String?>(null)
    val authErrorMessage: StateFlow<String?> = _authErrorMessage.asStateFlow()

    private val _statusToast = MutableStateFlow<String?>(null)
    val statusToast: StateFlow<String?> = _statusToast.asStateFlow()

    private val _isBusy = MutableStateFlow(false)
    val isBusy: StateFlow<Boolean> = _isBusy.asStateFlow()

    private val _transferProgress = MutableStateFlow<VaultTransferProgress?>(null)
    val transferProgress: StateFlow<VaultTransferProgress?> = _transferProgress.asStateFlow()

    private val _pendingDeleteConfirmation = MutableStateFlow<PendingSourceDeleteUi?>(null)
    val pendingDeleteConfirmation: StateFlow<PendingSourceDeleteUi?> = _pendingDeleteConfirmation.asStateFlow()

    private val pendingDeleteQueue = ArrayDeque<PendingSourceDeleteUi>()
    private var activeTransferJob: Job? = null
    private val transferCancelledFlag = AtomicBoolean(false)

    private val _externalAppUnlockedEvent = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val externalAppUnlockedEvent: SharedFlow<String> = _externalAppUnlockedEvent.asSharedFlow()

    private val _launchExternalAppEvent = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val launchExternalAppEvent: SharedFlow<String> = _launchExternalAppEvent.asSharedFlow()

    private val _openExternalDocumentEvent = MutableSharedFlow<Pair<File, String>>(extraBufferCapacity = 2)
    val openExternalDocumentEvent: SharedFlow<Pair<File, String>> = _openExternalDocumentEvent.asSharedFlow()

    private val _permissionStatus = MutableStateFlow(SystemPermissionsHelper.getStatus(appContext))
    val permissionStatus: StateFlow<SystemPermissionStatus> = _permissionStatus.asStateFlow()

    private val _installedApps = MutableStateFlow<List<InstalledAppInfo>>(emptyList())
    val installedApps: StateFlow<List<InstalledAppInfo>> = _installedApps.asStateFlow()

    private val _aiCandidates = MutableStateFlow<List<AiScanCandidate>>(emptyList())
    val aiCandidates: StateFlow<List<AiScanCandidate>> = _aiCandidates.asStateFlow()

    private val _previewPayload = MutableStateFlow<PreviewPayload>(PreviewPayload.None)
    val previewPayload: StateFlow<PreviewPayload> = _previewPayload.asStateFlow()

    private val _isMediaPlaying = MutableStateFlow(false)
    val isMediaPlaying: StateFlow<Boolean> = _isMediaPlaying.asStateFlow()

    private val _isViewerSessionOpen = MutableStateFlow(false)
    private val _isExternalDocHandoffActive = MutableStateFlow(false)
    private val _isExternalUpdateHandoffActive = MutableStateFlow(false)
    private val _isSystemPickerActive = MutableStateFlow(false)
    private var pendingLaunchAfterAuthPackage: String? = null

    private val _availableUpdateManifest = MutableStateFlow<AppUpdateManifest?>(null)
    val availableUpdateManifest: StateFlow<AppUpdateManifest?> = _availableUpdateManifest.asStateFlow()

    private val _isUpdateDialogVisible = MutableStateFlow(false)
    val isUpdateDialogVisible: StateFlow<Boolean> = _isUpdateDialogVisible.asStateFlow()

    private val _isCheckingForUpdates = MutableStateFlow(false)
    val isCheckingForUpdates: StateFlow<Boolean> = _isCheckingForUpdates.asStateFlow()

    private val _updateStatusMessage = MutableStateFlow(
        "Installed: v${BuildConfig.VERSION_NAME} (Code ${BuildConfig.VERSION_CODE})"
    )
    val updateStatusMessage: StateFlow<String> = _updateStatusMessage.asStateFlow()

    private val _updateDownloadState = MutableStateFlow<UpdateDownloadState>(UpdateDownloadState.Idle)
    val updateDownloadState: StateFlow<UpdateDownloadState> = _updateDownloadState.asStateFlow()

    private var updateCheckJob: Job? = null
    private var updateDownloadJob: Job? = null

    private val _lockedTargetPackage = MutableStateFlow<String?>(null)
    val lockedTargetPackage: StateFlow<String?> = _lockedTargetPackage.asStateFlow()

    private val _lockedTargetAppLabel = MutableStateFlow<String?>(null)
    val lockedTargetAppLabel: StateFlow<String?> = _lockedTargetAppLabel.asStateFlow()

    private var lastBackgroundedAtMs: Long = 0L

    val activeVaultItems: StateFlow<List<VaultItemEntity>> = combine(
        repository.observeActiveItems(),
        _isDecoySession
    ) { items, isDecoy ->
        if (isDecoy) emptyList() else items
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val trashItems: StateFlow<List<VaultItemEntity>> = combine(
        repository.observeTrashItems(),
        _isDecoySession
    ) { items, isDecoy ->
        if (isDecoy) emptyList() else items
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val lockedApps: StateFlow<List<LockedAppEntity>> = combine(
        repository.observeLockedApps(),
        _isDecoySession
    ) { apps, isDecoy ->
        if (isDecoy) emptyList() else apps
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val intruderLogs: StateFlow<List<IntruderLogEntity>> = combine(
        repository.observeIntruderLogs(),
        _isDecoySession
    ) { logs, isDecoy ->
        if (isDecoy) emptyList() else logs
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    init {
        viewModelScope.launch {
            if (_lockedTargetPackage.value == null) {
                delay(1_450L)
            }
            val cfg = securityConfig.value
            if (_lockPhase.value == AppLockPhase.SPLASH) {
                _lockPhase.value = if (cfg.onboardingCompleted && cfg.hasMasterPin) {
                    AppLockPhase.LOCKED
                } else {
                    AppLockPhase.ONBOARDING
                }
            }
        }
        refreshPermissionsAndApps()
        viewModelScope.launch {
            delay(1_800L)
            checkForUpdates(userInitiated = false)
        }
    }

    fun openPublicPrivacyPolicy() {
        _isPublicPrivacyPolicyOpen.value = true
    }

    fun closePublicPrivacyPolicy() {
        _isPublicPrivacyPolicyOpen.value = false
    }

    fun clearStatusToast() {
        _statusToast.value = null
    }

    fun clearAuthError() {
        _authErrorMessage.value = null
    }

    fun setMediaPlaying(playing: Boolean) {
        _isMediaPlaying.value = playing
    }

    fun setSystemPickerActive(active: Boolean) {
        _isSystemPickerActive.value = active
        syncGuardSuppression()
    }

    fun shouldSuppressAppOpenAd(): Boolean {
        return _isViewerSessionOpen.value ||
            _isMediaPlaying.value ||
            _isExternalDocHandoffActive.value ||
            _isExternalUpdateHandoffActive.value ||
            _isSystemPickerActive.value ||
            _pendingDeleteConfirmation.value != null
    }

    private fun syncGuardSuppression() {
        val suppress = _isExternalDocHandoffActive.value ||
            _isExternalUpdateHandoffActive.value ||
            _isSystemPickerActive.value ||
            _pendingDeleteConfirmation.value != null
        AppLockEngine.setTemporaryGuardSuppression(suppress)
    }

    fun cancelActiveTransfer() {
        transferCancelledFlag.set(true)
        activeTransferJob?.cancel()
        activeTransferJob = null
        _transferProgress.value = null
        _isBusy.value = false
        _statusToast.value = "File transfer cancelled and rolled back cleanly"
    }

    fun onAppBackgrounded() {
        val cfg = securityConfig.value
        if (!cfg.onboardingCompleted || _lockPhase.value != AppLockPhase.UNLOCKED) return
        val playbackPauseActive = cfg.keepUnlockedDuringPlayback &&
            (_isMediaPlaying.value || _isViewerSessionOpen.value)
        val transientInternalHandoff = _isExternalDocHandoffActive.value ||
            _isExternalUpdateHandoffActive.value ||
            _isSystemPickerActive.value ||
            _pendingDeleteConfirmation.value != null
        if (playbackPauseActive || transientInternalHandoff) {
            lastBackgroundedAtMs = 0L
            return
        }
        lastBackgroundedAtMs = System.currentTimeMillis()
        if (cfg.autoLockSeconds == 0) {
            closePreview()
            AppLockEngine.clearUnlockedSessions()
            _lockPhase.value = AppLockPhase.LOCKED
            _isDecoySession.value = false
        }
    }

    fun onAppForegrounded() {
        refreshPermissionStatus()
        val wasExternalDocHandoff = _isExternalDocHandoffActive.value
        val wasExternalUpdateHandoff = _isExternalUpdateHandoffActive.value
        val wasSystemPicker = _isSystemPickerActive.value
        _isExternalDocHandoffActive.value = false
        _isExternalUpdateHandoffActive.value = false
        _isSystemPickerActive.value = false
        syncGuardSuppression()

        val cfg = securityConfig.value
        if (!cfg.onboardingCompleted || _lockPhase.value != AppLockPhase.UNLOCKED) return
        val playbackPauseActive = cfg.keepUnlockedDuringPlayback &&
            (_isMediaPlaying.value || _isViewerSessionOpen.value)
        if (playbackPauseActive || wasExternalDocHandoff || wasExternalUpdateHandoff || wasSystemPicker) {
            lastBackgroundedAtMs = 0L
            return
        }
        if (lastBackgroundedAtMs <= 0L) return

        val elapsedSeconds = (System.currentTimeMillis() - lastBackgroundedAtMs) / 1000L
        if (elapsedSeconds >= cfg.autoLockSeconds) {
            closePreview()
            AppLockEngine.clearUnlockedSessions()
            _lockPhase.value = AppLockPhase.LOCKED
            _isDecoySession.value = false
        }
        lastBackgroundedAtMs = 0L
    }

    fun lockVaultNow() {
        pendingLaunchAfterAuthPackage = null
        closePreview()
        AppLockEngine.clearUnlockedSessions()
        _isDecoySession.value = false
        _failedAttempts.value = 0
        _authErrorMessage.value = null
        _lockedTargetPackage.value = null
        _lockedTargetAppLabel.value = null
        if (securityConfig.value.onboardingCompleted) {
            _lockPhase.value = AppLockPhase.LOCKED
        }
    }

    fun triggerPanicLock(reason: com.example.security.PanicTriggerReason? = null) {
        pendingLaunchAfterAuthPackage = null
        closePreview()
        AppLockEngine.clearUnlockedSessions()
        _isDecoySession.value = false
        _failedAttempts.value = 0
        _authErrorMessage.value = null
        _lockedTargetPackage.value = null
        _lockedTargetAppLabel.value = null
        // Terminate session silently with zero visible toast/banner for stealth security
        _statusToast.value = null
        if (securityConfig.value.onboardingCompleted) {
            _lockPhase.value = AppLockPhase.LOCKED
        }
    }

    fun onExternalLockedAppIntercepted(packageName: String?) {
        if (packageName.isNullOrBlank()) return
        if (AppLockEngine.isPackageTemporarilyUnlocked(packageName, securityConfig.value.autoLockSeconds)) {
            return
        }
        pendingLaunchAfterAuthPackage = null
        val label = runCatching {
            val pm = appContext.packageManager
            val info = pm.getApplicationInfo(packageName, 0)
            pm.getApplicationLabel(info).toString()
        }.getOrElse { packageName.substringAfterLast('.') }

        _isPublicPrivacyPolicyOpen.value = false
        _lockedTargetPackage.value = packageName
        _lockedTargetAppLabel.value = label
        if (securityConfig.value.onboardingCompleted) {
            _lockPhase.value = AppLockPhase.LOCKED
        }
    }

    fun launchAppFromLocker(app: InstalledAppInfo) {
        val launchIntent = runCatching {
            appContext.packageManager.getLaunchIntentForPackage(app.packageName)
        }.getOrNull()
        if (launchIntent == null) {
            _statusToast.value = "${app.appName} has no launchable screen."
            return
        }
        val isLocked = app.isLocked || lockedApps.value.any { it.packageName == app.packageName && it.isLocked }
        if (!isLocked) {
            _launchExternalAppEvent.tryEmit(app.packageName)
            return
        }
        pendingLaunchAfterAuthPackage = app.packageName
        _lockedTargetPackage.value = app.packageName
        _lockedTargetAppLabel.value = app.appName
        _failedAttempts.value = 0
        _authErrorMessage.value = null
        if (securityConfig.value.onboardingCompleted) {
            _lockPhase.value = AppLockPhase.LOCKED
        } else {
            AppLockEngine.markPackageTemporarilyUnlocked(app.packageName)
            _launchExternalAppEvent.tryEmit(app.packageName)
        }
    }

    fun dismissLockedTargetAfterCancel() {
        val pkg = _lockedTargetPackage.value
        if (pkg != null) {
            AppLockEngine.resetPromptCooldown()
        }
        pendingLaunchAfterAuthPackage = null
        _lockedTargetPackage.value = null
        _lockedTargetAppLabel.value = null
    }

    fun completeOnboarding(
        pin: String,
        pinLength: Int,
        pattern: String,
        question1: String,
        answer1: String,
        question2: String,
        answer2: String,
        enableBiometric: Boolean,
        decoyPin: String?
    ) {
        viewModelScope.launch {
            prefs.saveMasterPin(pin, pinLength)
            prefs.savePattern(pattern)
            prefs.saveSecurityQuestions(question1, answer1, question2, answer2)
            if (!decoyPin.isNullOrBlank() && decoyPin != pin) {
                prefs.saveDecoyPin(decoyPin, enabled = true)
            }
            prefs.completeOnboarding(enableBiometric)
            _isDecoySession.value = false
            _lockPhase.value = AppLockPhase.UNLOCKED
            _statusToast.value = "SmartAi Vault initialized with AES-256 local encryption"
            refreshPermissionsAndApps()
        }
    }

    suspend fun handleCalculatorEquals(rawExpression: String): Boolean {
        val candidate = CalculatorEngine.extractPinCandidate(rawExpression) ?: return false
        if (prefs.verifyMasterPin(candidate)) {
            completeUnlock(decoy = false)
            return true
        }
        if (prefs.verifyDecoyPin(candidate)) {
            completeUnlock(decoy = true)
            return true
        }
        return false
    }

    fun submitPinAttempt(pin: String, lifecycleOwner: LifecycleOwner) {
        viewModelScope.launch {
            if (prefs.verifyMasterPin(pin)) {
                completeUnlock(decoy = false)
                return@launch
            }
            if (prefs.verifyDecoyPin(pin)) {
                completeUnlock(decoy = true)
                return@launch
            }
            handleFailedUnlockAttempt(AuthMethod.PIN, lifecycleOwner)
        }
    }

    fun submitPatternAttempt(patternDigits: String, lifecycleOwner: LifecycleOwner) {
        viewModelScope.launch {
            if (prefs.verifyPattern(patternDigits)) {
                completeUnlock(decoy = false)
                return@launch
            }
            handleFailedUnlockAttempt(AuthMethod.PATTERN, lifecycleOwner)
        }
    }

    fun unlockViaBiometric() {
        completeUnlock(decoy = false)
    }

    private fun completeUnlock(decoy: Boolean) {
        val interceptedPackage = _lockedTargetPackage.value
        val pendingLaunchPkg = pendingLaunchAfterAuthPackage
        pendingLaunchAfterAuthPackage = null
        _failedAttempts.value = 0
        _authErrorMessage.value = null
        _lockedTargetPackage.value = null
        _lockedTargetAppLabel.value = null

        if (interceptedPackage != null && !decoy) {
            AppLockEngine.markPackageTemporarilyUnlocked(
                packageName = interceptedPackage,
                postUnlockGraceMs = AppLockEngine.DEFAULT_POST_UNLOCK_GRACE_MS
            )
            // Keep SmartAi Locker itself locked while handing control directly to the unlocked target app
            _lockPhase.value = AppLockPhase.LOCKED
            if (interceptedPackage == pendingLaunchPkg) {
                _launchExternalAppEvent.tryEmit(interceptedPackage)
            } else {
                _externalAppUnlockedEvent.tryEmit(interceptedPackage)
            }
            return
        }

        _isDecoySession.value = decoy
        _lockPhase.value = AppLockPhase.UNLOCKED
        if (!decoy) {
            refreshPermissionsAndApps()
        }
    }

    private fun handleFailedUnlockAttempt(method: AuthMethod, lifecycleOwner: LifecycleOwner) {
        val nextCount = _failedAttempts.value + 1
        _failedAttempts.value = nextCount
        // Never reveal attempt threshold or intruder capture to the person trying to unlock
        _authErrorMessage.value = "Incorrect ${method.label}. Please try again."

        if (nextCount >= 3) {
            _failedAttempts.value = 0
            val selfieEnabled = securityConfig.value.intruderSelfieEnabled
            if (selfieEnabled) {
                IntruderCameraHelper.captureIntruderSelfie(
                    context = appContext,
                    lifecycleOwner = lifecycleOwner
                ) { result ->
                    viewModelScope.launch {
                        repository.logIntruderAttempt(
                            method = method,
                            failedCount = 3,
                            encryptedPhotoFileName = result.encryptedFileName,
                            note = result.statusNote
                        )
                    }
                }
            } else {
                viewModelScope.launch {
                    repository.logIntruderAttempt(
                        method = method,
                        failedCount = 3,
                        encryptedPhotoFileName = null,
                        note = "Selfie capture disabled — timestamp logged"
                    )
                }
            }
        }
    }

    fun triggerManualIntruderSelfieTest(lifecycleOwner: LifecycleOwner) {
        if (!IntruderCameraHelper.hasCameraPermission(appContext)) {
            _statusToast.value = "Grant Camera permission to capture intruder selfies."
            return
        }
        IntruderCameraHelper.captureIntruderSelfie(appContext, lifecycleOwner) { result ->
            viewModelScope.launch {
                repository.logIntruderAttempt(
                    method = AuthMethod.PIN,
                    failedCount = 3,
                    encryptedPhotoFileName = result.encryptedFileName,
                    note = result.statusNote
                )
                _statusToast.value = if (result.encryptedFileName != null) {
                    "Encrypted intruder selfie captured locally."
                } else {
                    result.statusNote
                }
            }
        }
    }

    suspend fun verifySecurityAnswers(answer1: String, answer2: String): Boolean {
        return prefs.verifySecurityQuestions(answer1, answer2)
    }

    suspend fun verifyMasterPinDirect(pin: String): Boolean {
        return prefs.verifyMasterPin(pin)
    }

    fun resetMasterPinAndPattern(newPin: String, pinLength: Int, newPattern: String?) {
        viewModelScope.launch {
            if (newPin.isNotBlank()) {
                prefs.saveMasterPin(newPin, pinLength)
            }
            if (!newPattern.isNullOrBlank() && newPattern.length >= 4) {
                prefs.savePattern(newPattern)
            }
            _failedAttempts.value = 0
            _authErrorMessage.value = null
            _statusToast.value = if (newPin.isNotBlank()) "Master PIN updated securely" else "Pattern Lock updated securely"
        }
    }

    fun updateSecurityQuestions(q1: String, a1: String, q2: String, a2: String) {
        viewModelScope.launch {
            prefs.saveSecurityQuestions(q1, a1, q2, a2)
            _statusToast.value = "Local security questions updated"
        }
    }

    fun updateDecoyPin(decoyPin: String, enabled: Boolean) {
        viewModelScope.launch {
            if (decoyPin.isNotBlank()) {
                if (prefs.verifyMasterPin(decoyPin)) {
                    _statusToast.value = "Decoy PIN must differ from Master PIN"
                    return@launch
                }
                prefs.saveDecoyPin(decoyPin, enabled)
            } else {
                prefs.setDecoyEnabled(enabled)
            }
            _statusToast.value = if (enabled) "Decoy Vault PIN active" else "Decoy Vault disabled"
        }
    }

    fun toggleDecoyVault(enabled: Boolean) {
        viewModelScope.launch {
            prefs.setDecoyEnabled(enabled)
        }
    }

    suspend fun loadVaultThumbnail(item: VaultItemEntity): Bitmap? {
        return repository.loadThumbnailBitmap(item)
    }

    fun importFilesToVault(uris: List<Uri>, targetCategory: VaultCategory) {
        if (uris.isEmpty()) return
        activeTransferJob?.cancel()
        transferCancelledFlag.set(false)

        activeTransferJob = viewModelScope.launch {
            _isBusy.value = true
            var hiddenDirectlyCount = 0
            var pendingConfirmCount = 0
            var lastError: String? = null

            try {
                uris.forEachIndexed { idx, uri ->
                    if (transferCancelledFlag.get()) throw CancellationException()
                    val name = queryDisplayName(uri)
                    _transferProgress.value = VaultTransferProgress(
                        operationLabel = "Encrypting & Hiding",
                        currentFileName = name,
                        currentFileIndex = idx + 1,
                        totalFiles = uris.size,
                        fraction = 0f,
                        canCancel = true
                    )

                    var lastProgressEmitMs = 0L
                    val outcome = repository.importAndHideFromUri(
                        uri = uri,
                        targetCategory = targetCategory,
                        onProgress = { processed, total ->
                            val nowMs = android.os.SystemClock.elapsedRealtime()
                            val isComplete = total > 0L && processed >= total
                            if (isComplete || nowMs - lastProgressEmitMs >= 80L) {
                                lastProgressEmitMs = nowMs
                                val frac = if (total > 0L) (processed.toFloat() / total.toFloat()).coerceIn(0f, 1f) else null
                                _transferProgress.value = VaultTransferProgress(
                                    operationLabel = "Encrypting & Hiding",
                                    currentFileName = name,
                                    currentFileIndex = idx + 1,
                                    totalFiles = uris.size,
                                    fraction = frac,
                                    canCancel = true
                                )
                            }
                        },
                        isCancelled = { transferCancelledFlag.get() }
                    )

                    when (outcome) {
                        is VaultImportOutcome.Hidden -> hiddenDirectlyCount++
                        is VaultImportOutcome.PendingDeleteConfirmation -> {
                            pendingConfirmCount++
                            enqueuePendingDelete(
                                PendingSourceDeleteUi(
                                    entity = outcome.entity,
                                    intentSender = outcome.intentSender,
                                    mediaUri = outcome.mediaUri
                                )
                            )
                        }
                        is VaultImportOutcome.Failed -> {
                            lastError = outcome.reason
                        }
                    }
                }
            } catch (_: CancellationException) {
                // Handled by cancelActiveTransfer()
            } finally {
                _transferProgress.value = null
                _isBusy.value = false
            }

            if (!transferCancelledFlag.get()) {
                _statusToast.value = when {
                    pendingConfirmCount > 0 ->
                        "Confirm Android's system dialog to finish removing $pendingConfirmCount original file(s) from Gallery."
                    hiddenDirectlyCount > 0 && lastError == null ->
                        "Encrypted & hidden $hiddenDirectlyCount file(s) — removed from public storage"
                    hiddenDirectlyCount > 0 && lastError != null ->
                        "Hidden $hiddenDirectlyCount file(s). Some failed: $lastError"
                    else ->
                        lastError ?: "Could not hide selected file(s)."
                }
            }
        }
    }

    private fun enqueuePendingDelete(item: PendingSourceDeleteUi) {
        if (_pendingDeleteConfirmation.value == null) {
            _pendingDeleteConfirmation.value = item
        } else {
            pendingDeleteQueue.addLast(item)
        }
        syncGuardSuppression()
    }

    fun onSystemDeleteConfirmationResult(approved: Boolean) {
        val current = _pendingDeleteConfirmation.value ?: return
        _pendingDeleteConfirmation.value = null
        syncGuardSuppression()
        viewModelScope.launch {
            if (approved) {
                repository.finalizePendingImport(current.entity, current.mediaUri)
                current.candidateId?.let { candId ->
                    _aiCandidates.value = _aiCandidates.value.map {
                        if (it.id == candId) it.copy(isAlreadyVaulted = true, existingVaultItemId = current.entity.id)
                        else it
                    }
                }
                _statusToast.value = "Hidden ${current.entity.originalName} & removed original from Gallery"
            } else {
                repository.rollbackPendingImport(current.entity)
                _statusToast.value = "Gallery deletion cancelled — hide rolled back so ${current.entity.originalName} wasn't duplicated"
            }
            if (pendingDeleteQueue.isNotEmpty()) {
                _pendingDeleteConfirmation.value = pendingDeleteQueue.removeFirst()
                syncGuardSuppression()
            }
        }
    }

    private suspend fun queryDisplayName(uri: Uri): String = withContext(Dispatchers.IO) {
        runCatching {
            appContext.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull() ?: uri.lastPathSegment ?: "Selected file"
    }

    fun openVaultItem(item: VaultItemEntity) {
        viewModelScope.launch {
            _previewPayload.value = PreviewPayload.Loading(item)
            try {
                val category = VaultCategory.entries.firstOrNull { it.name == item.category }
                    ?: VaultCategory.DOCUMENTS
                when (category) {
                    VaultCategory.PHOTOS -> {
                        val siblings = activeVaultItems.value.filter { it.category == VaultCategory.PHOTOS.name }
                        val idx = siblings.indexOfFirst { it.id == item.id }.coerceAtLeast(0)
                        val bytes = repository.readDecryptedBytes(item)
                        _previewPayload.value = PreviewPayload.ImageBytes(
                            item = item,
                            bytes = bytes,
                            siblingImages = siblings.ifEmpty { listOf(item) },
                            currentIndex = idx
                        )
                    }
                    VaultCategory.VIDEOS -> {
                        _isViewerSessionOpen.value = true
                        _isMediaPlaying.value = true
                        val file = repository.createTempStreamFile(item)
                        _previewPayload.value = PreviewPayload.VideoFile(item, file)
                    }
                    VaultCategory.AUDIO -> {
                        _isViewerSessionOpen.value = true
                        _isMediaPlaying.value = true
                        val file = repository.createTempStreamFile(item)
                        _previewPayload.value = PreviewPayload.AudioFile(item, file)
                    }
                    VaultCategory.DOCUMENTS -> {
                        val lower = item.originalName.lowercase()
                        when {
                            item.mimeType == "application/pdf" || lower.endsWith(".pdf") -> {
                                val file = repository.createTempStreamFile(item)
                                _previewPayload.value = PreviewPayload.PdfFile(item, file)
                            }
                            item.mimeType.startsWith("text/") ||
                                lower.endsWith(".txt") || lower.endsWith(".json") ||
                                lower.endsWith(".csv") || lower.endsWith(".xml") ||
                                lower.endsWith(".log") || lower.endsWith(".md") -> {
                                val bytes = repository.readDecryptedBytes(item)
                                _previewPayload.value = PreviewPayload.TextContent(
                                    item,
                                    String(bytes, Charsets.UTF_8)
                                )
                            }
                            lower.endsWith(".zip") -> {
                                val bytes = repository.readDecryptedBytes(item)
                                val entries = withContext(Dispatchers.IO) {
                                    val list = mutableListOf<String>()
                                    runCatching {
                                        java.util.zip.ZipInputStream(bytes.inputStream()).use { zis ->
                                            var entry = zis.nextEntry
                                            while (entry != null && list.size < 40) {
                                                list += entry.name
                                                entry = zis.nextEntry
                                            }
                                        }
                                    }
                                    list
                                }
                                _previewPayload.value = PreviewPayload.ArchiveOrBinary(
                                    item = item,
                                    entries = entries,
                                    infoSummary = "ZIP Archive • ${entries.size} entries inspected inside encrypted sandbox",
                                    canOpenExternally = true
                                )
                            }
                            else -> {
                                _previewPayload.value = PreviewPayload.ArchiveOrBinary(
                                    item = item,
                                    entries = emptyList(),
                                    infoSummary = "Encrypted ${item.mimeType} document. Open safely with an external document viewer or Unhide to Documents/${VaultRepository.RESTORE_SUBFOLDER}.",
                                    canOpenExternally = true
                                )
                            }
                        }
                    }
                }
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                _isViewerSessionOpen.value = false
                _isMediaPlaying.value = false
                _previewPayload.value = PreviewPayload.Error(
                    item,
                    if (t is OutOfMemoryError) {
                        "File is too large to preview in memory. Tap Unhide to restore it to device storage."
                    } else {
                        t.localizedMessage ?: "Unable to decrypt file."
                    }
                )
            }
        }
    }

    fun navigateImagePreview(targetIndex: Int) {
        val current = _previewPayload.value as? PreviewPayload.ImageBytes ?: return
        val siblings = current.siblingImages
        if (targetIndex !in siblings.indices || targetIndex == current.currentIndex) return
        val targetItem = siblings[targetIndex]
        viewModelScope.launch {
            runCatching {
                repository.readDecryptedBytes(targetItem)
            }.onSuccess { bytes ->
                _previewPayload.value = PreviewPayload.ImageBytes(
                    item = targetItem,
                    bytes = bytes,
                    siblingImages = siblings,
                    currentIndex = targetIndex
                )
            }.onFailure { err ->
                _statusToast.value = err.localizedMessage ?: "Unable to decrypt image."
            }
        }
    }

    fun openExternalDocumentFromPreview(item: VaultItemEntity) {
        viewModelScope.launch {
            _isBusy.value = true
            runCatching {
                repository.createTempStreamFile(item)
            }.onSuccess { tempFile ->
                _isBusy.value = false
                _isExternalDocHandoffActive.value = true
                syncGuardSuppression()
                _openExternalDocumentEvent.tryEmit(tempFile to item.mimeType)
            }.onFailure { err ->
                _isBusy.value = false
                _statusToast.value = err.localizedMessage ?: "Unable to prepare document preview."
            }
        }
    }

    fun closePreview() {
        _isViewerSessionOpen.value = false
        _isMediaPlaying.value = false
        _isExternalDocHandoffActive.value = false
        syncGuardSuppression()
        _previewPayload.value = PreviewPayload.None
        // Offload secure temp cache wipe to Dispatchers.IO so closing videos/PDFs/docs never freezes the UI
        viewModelScope.launch(Dispatchers.IO) {
            repository.clearTempStreamCache()
        }
    }

    fun unhideItem(item: VaultItemEntity) {
        unhideItems(listOf(item))
    }

    fun unhideItems(items: List<VaultItemEntity>) {
        if (items.isEmpty()) return
        activeTransferJob?.cancel()
        transferCancelledFlag.set(false)
        activeTransferJob = viewModelScope.launch {
            _isBusy.value = true
            var restoredCount = 0
            var lastFolder: String? = null
            var lastError: String? = null

            try {
                items.forEachIndexed { idx, item ->
                    if (transferCancelledFlag.get()) throw CancellationException()
                    _transferProgress.value = VaultTransferProgress(
                        operationLabel = "Decrypting & Restoring",
                        currentFileName = item.originalName,
                        currentFileIndex = idx + 1,
                        totalFiles = items.size,
                        fraction = 0f,
                        canCancel = true
                    )
                    var lastProgressEmitMs = 0L
                    val res = repository.unhideAndRestoreToDevice(
                        item = item,
                        onProgress = { processed, total ->
                            val nowMs = android.os.SystemClock.elapsedRealtime()
                            val isComplete = total > 0L && processed >= total
                            if (isComplete || nowMs - lastProgressEmitMs >= 80L) {
                                lastProgressEmitMs = nowMs
                                val frac = if (total > 0L) (processed.toFloat() / total.toFloat()).coerceIn(0f, 1f) else null
                                _transferProgress.value = VaultTransferProgress(
                                    operationLabel = "Decrypting & Restoring",
                                    currentFileName = item.originalName,
                                    currentFileIndex = idx + 1,
                                    totalFiles = items.size,
                                    fraction = frac,
                                    canCancel = true
                                )
                            }
                        },
                        isCancelled = { transferCancelledFlag.get() }
                    )
                    res.onSuccess { folder ->
                        restoredCount++
                        lastFolder = folder
                    }.onFailure { err ->
                        lastError = err.localizedMessage ?: "Restore failed"
                    }
                }
            } catch (_: CancellationException) {
                // Handled by cancelActiveTransfer()
            } finally {
                _transferProgress.value = null
                _isBusy.value = false
            }

            if (!transferCancelledFlag.get()) {
                _statusToast.value = when {
                    items.size == 1 && restoredCount == 1 ->
                        "Restored ${items.first().originalName} to ${lastFolder ?: "device storage"}"
                    restoredCount > 0 && lastError == null ->
                        "Unhid & restored $restoredCount file(s) to ${lastFolder ?: "device storage"}"
                    restoredCount > 0 && lastError != null ->
                        "Restored $restoredCount file(s); some failed: $lastError"
                    else ->
                        lastError ?: "Restore failed"
                }
            }
        }
    }

    fun softDeleteItem(item: VaultItemEntity) {
        viewModelScope.launch {
            repository.softDeleteItem(item.id)
            _statusToast.value = "Moved ${item.originalName} to Trash Bin"
        }
    }

    fun restoreItemFromTrash(item: VaultItemEntity) {
        viewModelScope.launch {
            repository.restoreFromTrash(item.id)
            _statusToast.value = "Restored ${item.originalName} to Vault"
        }
    }

    fun permanentDeleteItem(item: VaultItemEntity) {
        viewModelScope.launch {
            repository.permanentDeleteItem(item)
            _statusToast.value = "Permanently erased ${item.originalName}"
        }
    }

    fun refreshPermissionStatus() {
        val status = SystemPermissionsHelper.getStatus(appContext)
        _permissionStatus.value = status
        // Auto-arm background monitor whenever permissions were just granted & at least one lock is active
        val anyLocked = securityConfig.value.settingsAppLocked ||
            lockedApps.value.any { it.isLocked } ||
            _installedApps.value.any { it.isLocked }
        if (anyLocked && status.usageAccessGranted) {
            AppLockMonitorService.startIfPermitted(appContext)
        }
    }

    fun refreshPermissionsAndApps() {
        refreshPermissionStatus()
        viewModelScope.launch {
            val lockedSet = withContext(Dispatchers.IO) {
                runCatching {
                    database.vaultDao().getLockedAppsOnce()
                        .filter { it.isLocked }
                        .map { it.packageName }
                        .toSet()
                }.getOrDefault(emptySet())
            }
            _installedApps.value = appsRepository.loadInstalledApps(lockedSet)
            val status = SystemPermissionsHelper.getStatus(appContext)
            _permissionStatus.value = status
            if ((lockedSet.isNotEmpty() || securityConfig.value.settingsAppLocked) &&
                status.usageAccessGranted
            ) {
                AppLockMonitorService.startIfPermitted(appContext)
            }
        }
    }

    fun restartAppGuardMonitor() {
        viewModelScope.launch {
            val status = SystemPermissionsHelper.getStatus(appContext)
            _permissionStatus.value = status
            if (status.usageAccessGranted) {
                AppLockMonitorService.startIfPermitted(appContext)
                _statusToast.value = "App Guard background monitor re-armed."
            } else {
                _statusToast.value = "Grant Usage Access or enable Accessibility Guard first."
            }
            delay(400L)
            _permissionStatus.value = SystemPermissionsHelper.getStatus(appContext)
        }
    }

    fun toggleAppLock(app: InstalledAppInfo, locked: Boolean) {
        viewModelScope.launch {
            runCatching {
                repository.toggleLockedApp(app.packageName, app.appName, locked)
                if (locked) {
                    AppLockEngine.revokePackageUnlock(app.packageName)
                }
                val updated = _installedApps.value.map {
                    if (it.packageName == app.packageName) it.copy(isLocked = locked) else it
                }
                _installedApps.value = updated

                val status = SystemPermissionsHelper.getStatus(appContext)
                _permissionStatus.value = status
                if (locked) {
                    if (status.usageAccessGranted) {
                        AppLockMonitorService.startIfPermitted(appContext)
                    }
                    if (!status.usageAccessGranted && !status.accessibilityEnabled) {
                        _statusToast.value = "${app.appName} marked locked — enable Usage Access or Accessibility Guard to enforce"
                    } else if (!status.overlayGranted) {
                        _statusToast.value = "${app.appName} locked — enable Display Over Other Apps for reliable lock prompts"
                    }
                }
            }.onFailure { err ->
                _statusToast.value = "Could not update lock state for ${app.appName}: ${err.localizedMessage ?: "unexpected error"}"
            }
        }
    }

    fun toggleConnectivityLock(
        wifi: Boolean? = null,
        mobileData: Boolean? = null,
        bluetooth: Boolean? = null,
        usb: Boolean? = null,
        settingsApp: Boolean? = null,
        notificationPanel: Boolean? = null
    ) {
        viewModelScope.launch {
            prefs.setConnectivityLock(
                wifi = wifi,
                mobileData = mobileData,
                bluetooth = bluetooth,
                usb = usb,
                settingsApp = settingsApp,
                notificationPanel = notificationPanel
            )
            if (settingsApp == true) {
                AppLockEngine.revokePackageUnlock("com.android.settings")
                if (SystemPermissionsHelper.hasUsageStatsPermission(appContext)) {
                    AppLockMonitorService.startIfPermitted(appContext)
                }
            }
        }
    }

    fun scanCandidateUris(uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            _isBusy.value = true
            val scanned = withContext(Dispatchers.IO) {
                uris.mapNotNull { uri ->
                    runCatching { SmartAiClassifier.inspectUriForSuggestion(appContext, uri) }.getOrNull()
                }.sortedByDescending { it.confidence }
            }
            _aiCandidates.value = scanned
            _isBusy.value = false
            _statusToast.value = if (scanned.isNotEmpty()) {
                "On-device SmartAI scanned ${scanned.size} file(s)"
            } else {
                "Could not inspect selected file(s) from this provider."
            }
        }
    }

    fun autoHideCandidate(candidate: AiScanCandidate) {
        val uriString = candidate.sourceUriString ?: return
        val parsedUri = runCatching { Uri.parse(uriString) }.getOrNull() ?: run {
            _statusToast.value = "Invalid file URI for ${candidate.displayName}."
            return
        }
        viewModelScope.launch {
            _isBusy.value = true
            val outcome = repository.importAndHideFromUri(parsedUri, candidate.recommendedCategory)
            _isBusy.value = false
            when (outcome) {
                is VaultImportOutcome.Hidden -> {
                    _aiCandidates.value = _aiCandidates.value.map {
                        if (it.id == candidate.id) it.copy(isAlreadyVaulted = true, existingVaultItemId = outcome.entity.id)
                        else it
                    }
                    _statusToast.value = "Auto-hidden ${candidate.displayName} (${candidate.aiTag})"
                }
                is VaultImportOutcome.PendingDeleteConfirmation -> {
                    enqueuePendingDelete(
                        PendingSourceDeleteUi(
                            entity = outcome.entity,
                            intentSender = outcome.intentSender,
                            mediaUri = outcome.mediaUri,
                            candidateId = candidate.id
                        )
                    )
                    _statusToast.value = "Confirm system dialog to finish hiding ${candidate.displayName}"
                }
                is VaultImportOutcome.Failed -> {
                    _statusToast.value = outcome.reason
                }
            }
        }
    }

    fun autoHideAllSuggested() {
        val pending = _aiCandidates.value.filter { !it.isAlreadyVaulted && it.sourceUriString != null }
        if (pending.isEmpty()) return
        viewModelScope.launch {
            _isBusy.value = true
            var hiddenCount = 0
            var confirmCount = 0
            val updated = _aiCandidates.value.toMutableList()
            for (index in updated.indices) {
                val cand = updated[index]
                val parsedUri = cand.sourceUriString?.let { raw -> runCatching { Uri.parse(raw) }.getOrNull() }
                if (!cand.isAlreadyVaulted && parsedUri != null) {
                    when (
                        val outcome = repository.importAndHideFromUri(
                            parsedUri,
                            cand.recommendedCategory
                        )
                    ) {
                        is VaultImportOutcome.Hidden -> {
                            hiddenCount++
                            updated[index] = cand.copy(
                                isAlreadyVaulted = true,
                                existingVaultItemId = outcome.entity.id
                            )
                        }
                        is VaultImportOutcome.PendingDeleteConfirmation -> {
                            confirmCount++
                            enqueuePendingDelete(
                                PendingSourceDeleteUi(
                                    entity = outcome.entity,
                                    intentSender = outcome.intentSender,
                                    mediaUri = outcome.mediaUri,
                                    candidateId = cand.id
                                )
                            )
                        }
                        is VaultImportOutcome.Failed -> Unit
                    }
                }
            }
            _aiCandidates.value = updated
            _isBusy.value = false
            _statusToast.value = when {
                confirmCount > 0 -> "Confirm system dialog to remove $confirmCount hidden file(s) from Gallery"
                hiddenCount > 0 -> "SmartAI encrypted & hid $hiddenCount sensitive file(s)"
                else -> "Could not hide suggested files from read-only source"
            }
        }
    }

    fun reclassifyVaultItems() {
        viewModelScope.launch {
            _isBusy.value = true
            val count = repository.runOnDeviceVaultCategorization()
            _isBusy.value = false
            _statusToast.value = "On-device SmartAI analyzed vault ($count tags refined)"
        }
    }

    suspend fun loadDecryptedIntruderPhoto(fileName: String?): ByteArray? {
        if (fileName.isNullOrBlank()) return null
        return repository.readIntruderPhotoBytes(fileName)
    }

    fun deleteIntruderLog(log: IntruderLogEntity) {
        viewModelScope.launch { repository.deleteIntruderLog(log) }
    }

    fun clearAllIntruderLogs() {
        viewModelScope.launch {
            repository.clearAllIntruderLogs()
            _statusToast.value = "All intruder logs erased"
        }
    }

    fun exportEncryptedBackup(passphrase: String, customUri: Uri? = null) {
        viewModelScope.launch {
            _isBusy.value = true
            val res = repository.exportEncryptedBackupToDownloads(passphrase, customUri)
            _isBusy.value = false
            res.onSuccess { path ->
                _statusToast.value = "AES-256 backup saved to $path"
            }.onFailure { err ->
                _statusToast.value = err.localizedMessage ?: "Backup export failed"
            }
        }
    }

    fun importEncryptedBackup(uri: Uri, passphrase: String) {
        viewModelScope.launch {
            _isBusy.value = true
            val res = repository.importEncryptedBackup(uri, passphrase)
            _isBusy.value = false
            res.onSuccess { count ->
                _statusToast.value = "Restored $count encrypted item(s) from .smartvault backup"
            }.onFailure { err ->
                _statusToast.value = "Invalid passphrase or backup file: ${err.localizedMessage}"
            }
        }
    }

    fun setBiometricEnabled(enabled: Boolean) {
        viewModelScope.launch { prefs.setBiometricEnabled(enabled) }
    }

    fun setPreferredAuthMethod(method: AuthMethod) {
        viewModelScope.launch { prefs.setPreferredAuthMethod(method) }
    }

    fun setAutoLockTimer(preset: AutoLockPreset, customSeconds: Int? = null) {
        viewModelScope.launch {
            prefs.setAutoLockTimer(preset, customSeconds)
            _statusToast.value = "Auto-lock timer updated"
        }
    }

    fun setKeepUnlockedDuringPlayback(enabled: Boolean) {
        viewModelScope.launch {
            prefs.setKeepUnlockedDuringPlayback(enabled)
            _statusToast.value = if (enabled) {
                "Video Playback Lock Pause ON — auto-lock paused during active media viewing"
            } else {
                "Video Playback Lock Pause OFF — strict auto-lock timer active"
            }
        }
    }

    fun setBackgroundAudioPlay(enabled: Boolean) {
        viewModelScope.launch { prefs.setBackgroundAudioPlay(enabled) }
    }

    fun setFlagSecureEnabled(enabled: Boolean) {
        viewModelScope.launch { prefs.setFlagSecureEnabled(enabled) }
    }

    fun setIntruderSelfieEnabled(enabled: Boolean) {
        viewModelScope.launch { prefs.setIntruderSelfieEnabled(enabled) }
    }

    fun setRandomizeKeypad(enabled: Boolean) {
        viewModelScope.launch {
            prefs.setRandomizeKeypad(enabled)
            _statusToast.value = if (enabled) "Randomized PIN keypad enabled" else "Standard 0-9 keypad layout restored"
        }
    }

    fun setFakeCrashEnabled(enabled: Boolean) {
        viewModelScope.launch {
            prefs.setFakeCrashEnabled(enabled)
            _statusToast.value = if (enabled) "Decoy Error Cover enabled (Long-press OK to unlock)" else "Decoy Error Cover disabled"
        }
    }

    fun setPanicLockEnabled(enabled: Boolean) {
        viewModelScope.launch {
            prefs.setPanicLockEnabled(enabled)
            if (enabled && _lockPhase.value == AppLockPhase.UNLOCKED) {
                PanicLockSensorService.start(appContext)
            } else if (!enabled) {
                PanicLockSensorService.stop(appContext)
            }
            _statusToast.value = if (enabled) {
                "Panic Gesture armed — monitoring face-down & shake sensors"
            } else {
                "Panic Gesture disabled — sensor monitoring stopped"
            }
        }
    }

    fun setDisguiseMode(mode: DisguiseMode) {
        viewModelScope.launch {
            prefs.setDisguiseMode(mode)
            val applied = AppDisguiseManager.applyLauncherDisguise(appContext, mode)
            _statusToast.value = if (applied) {
                "Home icon switched to ${mode.launcherLabel}. It may take a few seconds to refresh."
            } else {
                "Saved ${mode.title} preference"
            }
        }
    }

    fun setThemeMode(mode: ThemeMode) {
        viewModelScope.launch { prefs.setThemeMode(mode) }
    }

    fun setAccentTheme(accent: AccentTheme) {
        viewModelScope.launch { prefs.setAccentTheme(accent) }
    }

    fun unlockProWithReward() {
        viewModelScope.launch {
            prefs.unlockProFeatures()
            _statusToast.value = "Pro Vault Themes & Deep AI Scan unlocked!"
        }
    }

    fun checkForUpdates(userInitiated: Boolean) {
        if (_isCheckingForUpdates.value && !userInitiated) return
        updateCheckJob?.cancel()
        updateCheckJob = viewModelScope.launch {
            _isCheckingForUpdates.value = true
            when (val result = updateRepository.checkForUpdates()) {
                is UpdateCheckResult.UpdateAvailable -> {
                    _availableUpdateManifest.value = result.manifest
                    _updateDownloadState.value = UpdateDownloadState.Idle
                    _updateStatusMessage.value =
                        "Update available: v${result.manifest.latestVersionName} (Code ${result.manifest.latestVersionCode})"
                    _isUpdateDialogVisible.value = true
                }
                is UpdateCheckResult.UpToDate -> {
                    _availableUpdateManifest.value = null
                    _isUpdateDialogVisible.value = false
                    _updateDownloadState.value = UpdateDownloadState.Idle
                    _updateStatusMessage.value =
                        "Up to date: v${result.currentVersionName} (Code ${result.currentVersionCode})"
                    if (userInitiated) {
                        _statusToast.value = "You are on the latest version (v${result.currentVersionName})."
                    }
                }
                is UpdateCheckResult.Error -> {
                    _updateStatusMessage.value = result.message
                    if (userInitiated) {
                        _statusToast.value = result.message
                    }
                }
            }
            _isCheckingForUpdates.value = false
        }
    }

    fun dismissUpdateDialog() {
        if (_availableUpdateManifest.value?.forceUpdate == true) return
        updateDownloadJob?.cancel()
        _updateDownloadState.value = UpdateDownloadState.Idle
        _isUpdateDialogVisible.value = false
    }

    fun performPrimaryUpdateAction(uiContext: Context) {
        val manifest = _availableUpdateManifest.value ?: return
        val safeContext = uiContext.findActivity() ?: uiContext
        if (manifest.storeUrl.isNotBlank()) {
            _isExternalUpdateHandoffActive.value = true
            syncGuardSuppression()
            val opened = updateRepository.openStoreOrWebUpdate(safeContext, manifest)
            if (opened) {
                if (!manifest.forceUpdate) {
                    _isUpdateDialogVisible.value = false
                }
                return
            }
            _isExternalUpdateHandoffActive.value = false
            syncGuardSuppression()
        }
        if (manifest.apkUrl.isNotBlank()) {
            startApkDownloadAndInstall(safeContext)
        } else {
            _updateDownloadState.value = UpdateDownloadState.Failed(
                "No store or APK download link is available for this release."
            )
        }
    }

    fun startApkDownloadAndInstall(uiContext: Context) {
        val manifest = _availableUpdateManifest.value ?: return
        val safeContext = uiContext.findActivity() ?: uiContext
        if (manifest.apkUrl.isBlank()) {
            _updateDownloadState.value = UpdateDownloadState.Failed("No direct APK URL provided.")
            return
        }
        if (!updateRepository.isNetworkAvailable()) {
            _updateDownloadState.value = UpdateDownloadState.Failed("No internet connection.")
            return
        }

        updateDownloadJob?.cancel()
        updateDownloadJob = viewModelScope.launch {
            _updateDownloadState.value = UpdateDownloadState.Downloading(
                progressFraction = null,
                downloadedBytes = 0L,
                totalBytes = -1L
            )
            val result = updateRepository.downloadApk(
                manifest = manifest,
                onProgress = { downloaded, total ->
                    val fraction = if (total > 0L) (downloaded.toFloat() / total.toFloat()).coerceIn(0f, 1f) else null
                    _updateDownloadState.value = UpdateDownloadState.Downloading(
                        progressFraction = fraction,
                        downloadedBytes = downloaded,
                        totalBytes = total
                    )
                },
                onVerifying = { fileName ->
                    _updateDownloadState.value = UpdateDownloadState.Verifying(fileName)
                }
            )
            result.onSuccess { apkFile ->
                launchDownloadedApkInstall(safeContext, apkFile, manifest)
            }.onFailure { err ->
                _updateDownloadState.value = UpdateDownloadState.Failed(
                    err.localizedMessage ?: "Failed to download APK update."
                )
            }
        }
    }

    fun openUnknownSourcesSettings(uiContext: Context) {
        val safeContext = uiContext.findActivity() ?: uiContext
        _isExternalUpdateHandoffActive.value = true
        syncGuardSuppression()
        if (!updateRepository.openUnknownAppSourcesSettings(safeContext)) {
            _isExternalUpdateHandoffActive.value = false
            syncGuardSuppression()
        }
    }

    fun retryInstallDownloadedApk(uiContext: Context) {
        val manifest = _availableUpdateManifest.value ?: return
        val apkFile = when (val st = _updateDownloadState.value) {
            is UpdateDownloadState.ReadyToInstall -> st.apkFile
            is UpdateDownloadState.NeedsUnknownSourcesPermission -> st.apkFile
            else -> return
        }
        val safeContext = uiContext.findActivity() ?: uiContext
        launchDownloadedApkInstall(safeContext, apkFile, manifest)
    }

    fun openUpdateInBrowserFallback(uiContext: Context) {
        val manifest = _availableUpdateManifest.value ?: return
        val safeContext = uiContext.findActivity() ?: uiContext
        _isExternalUpdateHandoffActive.value = true
        syncGuardSuppression()
        if (!updateRepository.openStoreOrWebUpdate(safeContext, manifest)) {
            _isExternalUpdateHandoffActive.value = false
            syncGuardSuppression()
            _statusToast.value = "No browser app available to open update link."
        }
    }

    private fun launchDownloadedApkInstall(
        uiContext: Context,
        apkFile: File,
        manifest: AppUpdateManifest
    ) {
        _isExternalUpdateHandoffActive.value = true
        syncGuardSuppression()
        when (updateRepository.launchApkInstaller(uiContext, apkFile)) {
            UpdateInstallLaunchOutcome.LAUNCHED_INSTALLER -> {
                _updateDownloadState.value = UpdateDownloadState.ReadyToInstall(apkFile, apkFile.name)
            }
            UpdateInstallLaunchOutcome.NEEDS_UNKNOWN_SOURCES_PERMISSION -> {
                _isExternalUpdateHandoffActive.value = false
                syncGuardSuppression()
                _updateDownloadState.value = UpdateDownloadState.NeedsUnknownSourcesPermission(
                    apkFile = apkFile,
                    fileName = apkFile.name,
                    fallbackUrl = manifest.apkUrl.ifBlank { manifest.storeUrl }
                )
            }
            UpdateInstallLaunchOutcome.FAILED -> {
                _isExternalUpdateHandoffActive.value = false
                syncGuardSuppression()
                _updateDownloadState.value = UpdateDownloadState.Failed(
                    "Unable to launch package installer for ${apkFile.name}."
                )
            }
        }
    }

    override fun onCleared() {
        updateCheckJob?.cancel()
        updateDownloadJob?.cancel()
        super.onCleared()
    }
}
