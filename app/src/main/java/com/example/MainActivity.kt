package com.example

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.fragment.app.FragmentActivity
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Feedback
import androidx.compose.material.icons.filled.VolunteerActivism
import androidx.compose.material3.*
import androidx.compose.material3.windowsizeclass.ExperimentalMaterial3WindowSizeClassApi
import androidx.compose.material3.windowsizeclass.WindowWidthSizeClass
import androidx.compose.material3.windowsizeclass.calculateWindowSizeClass
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.data.fps.DisplayRefreshRateManager
import com.example.data.fps.FpsMonitor
import com.example.data.fps.JankMetricsTracker
import com.example.data.legal.LegalConsentManager
import com.example.ui.AppScreen
import com.example.ui.PdfViewModel
import com.example.ui.components.AdfIcon
import com.example.ui.navigation.NavigationTransitions
import com.example.ui.screens.*
import com.example.ui.theme.*
import com.example.update.AppReleaseInfo
import com.example.update.UpdateCheckAlarmReceiver
import com.example.update.UpdateOverlayHost
import com.example.update.UpdatePushCoordinator
import com.example.update.UpdateViewModel
import android.view.WindowManager
import androidx.biometric.BiometricPrompt
import androidx.compose.foundation.background
import androidx.compose.material.icons.filled.Lock
import com.example.data.security.ProtectedPdfKeystoreStore
import com.example.data.security.ProtectedPdfPreferences
import com.example.data.security.ProtectedSessionManager
import com.example.data.vault.BiometricAuthHelper
import com.example.ui.components.UnlockPdfPasswordDialog
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

private data class MainNavTab(
    val screen: AppScreen,
    val label: String,
    val testTag: String
)

private val SECONDARY_BACK_SCREENS = setOf(
    AppScreen.CONVERSION_HUB,
    AppScreen.SIGNATURE_VAULT,
    AppScreen.SUPPORT,
    AppScreen.CREDITS,
    AppScreen.FEEDBACK,
    AppScreen.LEGAL_CENTER,
    AppScreen.PRIVATE_VAULT
)

private val MAIN_TAB_SCREENS = setOf(
    AppScreen.HOME,
    AppScreen.CONVERSION_HUB,
    AppScreen.SIGNATURE_VAULT,
    AppScreen.SUPPORT,
    AppScreen.CREDITS,
    AppScreen.FEEDBACK
)

class MainActivity : FragmentActivity() {

    private val activeIntentFlow = MutableStateFlow<Intent?>(null)

    @OptIn(ExperimentalMaterial3WindowSizeClassApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        // Respect OS native / user-preferred refresh rate (60 / 90 / 120+ Hz) & initialize telemetry
        DisplayRefreshRateManager.initialize(this)
        ThemeManager.initialize(this)
        if (savedInstanceState == null && intent != null && !intent.getBooleanExtra(EXTRA_INTENT_CONSUMED, false)) {
            activeIntentFlow.value = intent
        }

        setContent {
            val windowSizeClass = calculateWindowSizeClass(this)
            val useNavigationRail = windowSizeClass.widthSizeClass >= WindowWidthSizeClass.Medium
            val activeThemeStyle by ThemeManager.currentTheme.collectAsStateWithLifecycle()

            AcrobatTheme(colorScheme = ThemeManager.getColorScheme(activeThemeStyle)) {
                val context = LocalContext.current
                val lifecycleOwner = LocalLifecycleOwner.current
                val isLiquidTheme = activeThemeStyle == AppThemeStyle.LIQUID_GLASS || activeThemeStyle == AppThemeStyle.FROSTED_CRYSTAL
                var requiresLegalConsent by remember {
                    mutableStateOf(LegalConsentManager.needsConsent(context))
                }
                val consentTriggerReason = remember(requiresLegalConsent) {
                    LegalConsentManager.getTriggerReason(context)
                }

                val rootStage = @Composable {
                    AnimatedContent(
                        targetState = requiresLegalConsent,
                        label = "LegalConsentToViewerTransition",
                        transitionSpec = NavigationTransitions.legalConsentToMainSpec(),
                        modifier = Modifier.fillMaxSize()
                    ) { showConsentGate ->
                        if (showConsentGate) {
                            LegalConsentGateScreen(
                                triggerReason = consentTriggerReason,
                                onAccept = {
                                    LegalConsentManager.recordAcceptance(context)
                                    requiresLegalConsent = false
                                },
                                onDeny = {
                                    val activity = context as? Activity
                                    activity?.finishAffinity()
                                    activity?.finishAndRemoveTask()
                                }
                            )
                        } else {
                            val viewModel: PdfViewModel = viewModel()
                            val updateViewModel: UpdateViewModel = viewModel()
                            val currentScreen by viewModel.currentScreen.collectAsStateWithLifecycle()
                            val statusMessage by viewModel.statusMessage.collectAsStateWithLifecycle()
                            val updateMessage by updateViewModel.userMessage.collectAsStateWithLifecycle()
                            val pendingIntent by activeIntentFlow.collectAsStateWithLifecycle()
                            val snackbarHostState = remember { SnackbarHostState() }
                            val scope = rememberCoroutineScope()

                            // Periodic update check + FCM subscription sync
                            LaunchedEffect(Unit) {
                                UpdatePushCoordinator.ensureTopicSubscribed(context)
                                UpdateCheckAlarmReceiver.schedulePeriodicCheck(context)
                                updateViewModel.checkForUpdates(context, manual = false)
                            }

                            val pendingUnlock by viewModel.pendingUnlockRequest.collectAsStateWithLifecycle()
                            val activeProtectedSession by viewModel.activeProtectedSession.collectAsStateWithLifecycle()
                            val securityPrefs by ProtectedPdfPreferences.state.collectAsStateWithLifecycle()

                            LaunchedEffect(Unit) {
                                ProtectedPdfPreferences.ensureLoaded(context)
                            }
                            DisposableEffect(viewModel) {
                                ProtectedSessionManager.setOnAutoLockedListener { _, _ ->
                                    viewModel.lockActiveProtectedDocument("Protected PDF locked.")
                                }
                                onDispose {
                                    ProtectedSessionManager.setOnAutoLockedListener(null)
                                }
                            }

                            // Dynamic FLAG_SECURE while protected PDFs, unlock prompts, or Vault are visible
                            val shouldProtectScreen = securityPrefs.screenshotProtectionEnabled &&
                                (pendingUnlock != null || activeProtectedSession != null || currentScreen == AppScreen.PRIVATE_VAULT)
                            LaunchedEffect(shouldProtectScreen) {
                                val act = this@MainActivity
                                if (shouldProtectScreen) {
                                    act.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                                } else {
                                    act.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
                                }
                            }

                            // Foreground resume fallback update check + Vault & Protected PDF auto-lock timer
                            DisposableEffect(lifecycleOwner) {
                                val observer = LifecycleEventObserver { _, event ->
                                    when (event) {
                                        Lifecycle.Event.ON_START -> viewModel.onAppForegrounded()
                                        Lifecycle.Event.ON_RESUME -> updateViewModel.checkForegroundFallback(context)
                                        Lifecycle.Event.ON_STOP -> viewModel.onAppBackgrounded(this@MainActivity.isChangingConfigurations)
                                        else -> {}
                                    }
                                }
                                lifecycleOwner.lifecycle.addObserver(observer)
                                onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
                            }

                            // Navigate back to Home from secondary top-level destinations
                            if (currentScreen in SECONDARY_BACK_SCREENS) {
                                BackHandler {
                                    viewModel.navigateTo(AppScreen.HOME)
                                }
                            }

                            LaunchedEffect(statusMessage) {
                                val msg = statusMessage ?: return@LaunchedEffect
                                viewModel.clearStatusMessage()
                                scope.launch {
                                    snackbarHostState.currentSnackbarData?.dismiss()
                                    snackbarHostState.showSnackbar(msg)
                                }
                            }

                            LaunchedEffect(updateMessage) {
                                val msg = updateMessage ?: return@LaunchedEffect
                                updateViewModel.clearUserMessage()
                                scope.launch {
                                    snackbarHostState.currentSnackbarData?.dismiss()
                                    snackbarHostState.showSnackbar(msg)
                                }
                            }

                            // Process cold-start and warm-start external PDF/TXT or Update notification intents
                            LaunchedEffect(pendingIntent) {
                                pendingIntent?.let { incoming ->
                                    if (!incoming.getBooleanExtra(EXTRA_INTENT_CONSUMED, false)) {
                                        incoming.putExtra(EXTRA_INTENT_CONSUMED, true)
                                        handleIntent(incoming, viewModel, updateViewModel)
                                    }
                                    activeIntentFlow.value = null
                                }
                            }

                            // Request notification permission on Android 13+ (API 33+)
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                val notificationPermissionLauncher = rememberLauncherForActivityResult(
                                    contract = ActivityResultContracts.RequestPermission()
                                ) { isGranted ->
                                    if (isGranted) {
                                        UpdatePushCoordinator.ensureTopicSubscribed(context, forceRetry = true)
                                    }
                                }

                                LaunchedEffect(Unit) {
                                    if (ContextCompat.checkSelfPermission(
                                            context,
                                            Manifest.permission.POST_NOTIFICATIONS
                                        ) != PackageManager.PERMISSION_GRANTED
                                    ) {
                                        notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                    }
                                }
                            }

                            val navTabs = remember {
                                listOf(
                                    MainNavTab(AppScreen.HOME, "Documents", "nav_tab_documents"),
                                    MainNavTab(AppScreen.SCANNER, "Scan", "nav_tab_scan"),
                                    MainNavTab(AppScreen.CONVERSION_HUB, "Converter", "nav_tab_converter"),
                                    MainNavTab(AppScreen.SIGNATURE_VAULT, "Signature", "nav_tab_signature"),
                                    MainNavTab(AppScreen.SUPPORT, "Support", "nav_tab_support"),
                                    MainNavTab(AppScreen.CREDITS, "Developer", "nav_tab_credits"),
                                    MainNavTab(AppScreen.FEEDBACK, "Feedback", "nav_tab_feedback")
                                )
                            }

                            val isMainTab = currentScreen in MAIN_TAB_SCREENS

                            Scaffold(
                                containerColor = if (isLiquidTheme) Color.Transparent else MaterialTheme.colorScheme.background,
                                snackbarHost = { SnackbarHost(snackbarHostState) },
                                bottomBar = {
                                    AnimatedVisibility(
                                        visible = isMainTab && !useNavigationRail,
                                        enter = NavigationTransitions.bottomBarEnter(),
                                        exit = NavigationTransitions.bottomBarExit()
                                    ) {
                                        Surface(
                                            color = if (isLiquidTheme) GlassSurfaceDark else AdfSurfaceCard,
                                            tonalElevation = 8.dp,
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .border(
                                                    width = 1.dp,
                                                    brush = if (isLiquidTheme) {
                                                        LiquidGlassBorderGradient
                                                    } else {
                                                        Brush.horizontalGradient(listOf(AdfBorderSubtle, AdfBorderSubtle))
                                                    },
                                                    shape = RectangleShape
                                                )
                                                .navigationBarsPadding()
                                                .testTag("main_bottom_nav_bar")
                                        ) {
                                            Row(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .height(72.dp)
                                                    .horizontalScroll(rememberScrollState())
                                                    .padding(horizontal = 6.dp),
                                                horizontalArrangement = Arrangement.SpaceEvenly,
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                navTabs.forEach { tab ->
                                                    val isSelected = currentScreen == tab.screen
                                                    Surface(
                                                        onClick = { viewModel.navigateTo(tab.screen) },
                                                        color = if (isSelected) AdfElectricCyan.copy(alpha = 0.15f) else Color.Transparent,
                                                        shape = RoundedCornerShape(14.dp),
                                                        modifier = Modifier
                                                            .padding(horizontal = 4.dp, vertical = 6.dp)
                                                            .widthIn(min = 74.dp)
                                                            .heightIn(min = 48.dp)
                                                            .testTag(tab.testTag)
                                                    ) {
                                                        Column(
                                                            horizontalAlignment = Alignment.CenterHorizontally,
                                                            verticalArrangement = Arrangement.Center,
                                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                                                        ) {
                                                            MainNavTabIcon(tab.screen, isSelected)
                                                            Spacer(modifier = Modifier.height(4.dp))
                                                            Text(
                                                                text = tab.label,
                                                                fontSize = 11.sp,
                                                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                                                color = if (isSelected) AdfElectricCyan else AdfTextMuted,
                                                                maxLines = 1,
                                                                softWrap = false
                                                            )
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }
                                },
                                contentWindowInsets = WindowInsets(0, 0, 0, 0),
                                modifier = Modifier.fillMaxSize()
                            ) { innerPadding ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .padding(innerPadding)
                                ) {
                                    // Responsive NavigationRail for unfolded foldables & tablets (Medium / Expanded)
                                    AnimatedVisibility(visible = isMainTab && useNavigationRail) {
                                        NavigationRail(
                                            containerColor = if (isLiquidTheme) GlassSurfaceDark else AdfSurfaceCard,
                                            contentColor = AdfTextPrimary,
                                            modifier = Modifier
                                                .fillMaxHeight()
                                                .displayCutoutPadding()
                                                .navigationBarsPadding()
                                                .border(
                                                    width = 1.dp,
                                                    color = AdfBorderSubtle,
                                                    shape = RectangleShape
                                                )
                                                .testTag("main_navigation_rail")
                                        ) {
                                            Spacer(modifier = Modifier.height(12.dp))
                                            navTabs.forEach { tab ->
                                                val isSelected = currentScreen == tab.screen
                                                NavigationRailItem(
                                                    selected = isSelected,
                                                    onClick = { viewModel.navigateTo(tab.screen) },
                                                    icon = { MainNavTabIcon(tab.screen, isSelected) },
                                                    label = {
                                                        Text(
                                                            text = tab.label,
                                                            fontSize = 10.sp,
                                                            maxLines = 1,
                                                            overflow = TextOverflow.Ellipsis
                                                        )
                                                    },
                                                    colors = NavigationRailItemDefaults.colors(
                                                        selectedIconColor = AdfElectricCyan,
                                                        selectedTextColor = AdfElectricCyan,
                                                        indicatorColor = AdfElectricCyan.copy(alpha = 0.16f),
                                                        unselectedIconColor = AdfTextMuted,
                                                        unselectedTextColor = AdfTextMuted
                                                    ),
                                                    modifier = Modifier.testTag(tab.testTag)
                                                )
                                            }
                                        }
                                    }

                                    Box(modifier = Modifier.weight(1f).fillMaxHeight()) {
                                        AnimatedContent(
                                            targetState = currentScreen,
                                            label = "ScreenTransition",
                                            transitionSpec = NavigationTransitions.appScreenSpec()
                                        ) { screen ->
                                            when (screen) {
                                                AppScreen.HOME -> HomeScreen(
                                                    viewModel = viewModel,
                                                    updateViewModel = updateViewModel
                                                )
                                                AppScreen.SCANNER -> DocumentScannerScreen(
                                                    viewModel = viewModel,
                                                    onBack = { viewModel.navigateTo(AppScreen.HOME) }
                                                )
                                                AppScreen.CONVERSION_HUB -> ConversionHubScreen(
                                                    viewModel = viewModel,
                                                    onSelectConversion = { targetTab ->
                                                        viewModel.setSelectedToolTab(targetTab)
                                                        viewModel.navigateTo(AppScreen.TOOLS)
                                                    },
                                                    onBack = { viewModel.navigateTo(AppScreen.HOME) }
                                                )
                                                AppScreen.READER -> ReaderScreen(viewModel = viewModel)
                                                AppScreen.TOOLS -> ToolsScreen(viewModel = viewModel)
                                                AppScreen.SIGNATURE_VAULT -> SignatureVaultScreen(viewModel = viewModel)
                                                AppScreen.PAGE_MANAGER -> PageManagerScreen(viewModel = viewModel)
                                                AppScreen.CREDITS -> CreditScreen(
                                                    viewModel = viewModel,
                                                    updateViewModel = updateViewModel,
                                                    onBack = { viewModel.navigateTo(AppScreen.HOME) }
                                                )
                                                AppScreen.SUPPORT -> SupportDonateScreen(
                                                    viewModel = viewModel,
                                                    onBack = { viewModel.navigateTo(AppScreen.HOME) }
                                                )
                                                AppScreen.FEEDBACK -> FeedbackScreen(
                                                    viewModel = viewModel,
                                                    onBack = { viewModel.navigateTo(AppScreen.HOME) }
                                                )
                                                AppScreen.PDF_DIFF -> PdfDiffScreen(
                                                    viewModel = viewModel,
                                                    onBack = { viewModel.navigateTo(AppScreen.HOME) }
                                                )
                                                AppScreen.TXT_VIEWER -> TxtViewerScreen(
                                                    viewModel = viewModel,
                                                    onBack = { viewModel.closeTxtDocument() }
                                                )
                                                AppScreen.LEGAL_CENTER -> LegalPrivacyCenterScreen(
                                                    onBack = { viewModel.navigateTo(AppScreen.HOME) }
                                                )
                                                AppScreen.PRIVATE_VAULT -> PrivateVaultScreen(
                                                    viewModel = viewModel,
                                                    onBack = { viewModel.navigateTo(AppScreen.HOME) }
                                                )
                                                AppScreen.SECURITY_PRIVACY -> SecurityPrivacySettingsScreen(
                                                    onBack = { viewModel.navigateTo(AppScreen.HOME) },
                                                    onLockAllActive = { viewModel.lockActiveProtectedDocument() },
                                                    onNotify = { msg -> viewModel.postStatusMessage(msg) }
                                                )
                                            }
                                        }

                                        // Global Password-Protected PDF Unlock Dialog (before Reader opens)
                                        pendingUnlock?.let { req ->
                                            val bioReady = remember(context, securityPrefs.biometricMasterEnabled) {
                                                securityPrefs.biometricMasterEnabled &&
                                                    BiometricAuthHelper.checkCryptoAvailability(context) == BiometricAuthHelper.AuthAvailability.READY
                                            }
                                            UnlockPdfPasswordDialog(
                                                fileName = req.fileName,
                                                isVerifying = req.isVerifying,
                                                errorMessage = req.errorMessage,
                                                hasSavedBiometricCredential = req.hasSavedBiometricCredential,
                                                canEnrollBiometric = bioReady,
                                                biometricAvailableForUnlock = bioReady,
                                                onClearError = { viewModel.clearPendingUnlockError() },
                                                onSubmitPassword = { exactPassword, enrollBiometric ->
                                                    viewModel.verifyAndUnlockPending(exactPassword) { docKeyHash, label, verifiedPwd ->
                                                        if (enrollBiometric && bioReady) {
                                                            val cipherRes = ProtectedPdfKeystoreStore.createEncryptCipher(context)
                                                            cipherRes.onSuccess { cipher ->
                                                                ProtectedSessionManager.suspendAutoLockForPrompt()
                                                                BiometricAuthHelper.authenticateWithCryptoObject(
                                                                    activity = this@MainActivity,
                                                                    cryptoObject = BiometricPrompt.CryptoObject(cipher),
                                                                    title = "Enable Quick Unlock",
                                                                    subtitle = "Save encrypted unlock for $label",
                                                                    onSuccess = { crypto ->
                                                                        ProtectedSessionManager.resumeAutoLockAfterPrompt()
                                                                        val authCipher = crypto?.cipher
                                                                        if (authCipher != null) {
                                                                            val saved = ProtectedPdfKeystoreStore.saveCredential(
                                                                                context = context,
                                                                                docKeyHash = docKeyHash,
                                                                                displayLabel = label,
                                                                                exactPassword = verifiedPwd,
                                                                                authenticatedCipher = authCipher
                                                                            )
                                                                            if (saved.isSuccess) {
                                                                                viewModel.postStatusMessage("Biometric quick unlock enabled for $label.")
                                                                            }
                                                                        }
                                                                    },
                                                                    onError = { _, _ ->
                                                                        ProtectedSessionManager.resumeAutoLockAfterPrompt()
                                                                    }
                                                                )
                                                            }
                                                        }
                                                    }
                                                },
                                                onUnlockWithBiometrics = {
                                                    val cipherRes = ProtectedPdfKeystoreStore.createDecryptCipher(context, req.docKeyHash)
                                                    cipherRes.onFailure { err ->
                                                        val msg = if (err is android.security.keystore.KeyPermanentlyInvalidatedException) {
                                                            com.example.data.pdf.PdfSecurityEngine.PdfUnlockError.KeystoreInvalidated.userMessage
                                                        } else {
                                                            "Saved biometric unlock unavailable. Enter the password manually."
                                                        }
                                                        viewModel.setPendingUnlockError(msg)
                                                    }.onSuccess { cipher ->
                                                        ProtectedSessionManager.suspendAutoLockForPrompt()
                                                        BiometricAuthHelper.authenticateWithCryptoObject(
                                                            activity = this@MainActivity,
                                                            cryptoObject = BiometricPrompt.CryptoObject(cipher),
                                                            title = "Unlock ${req.fileName}",
                                                            subtitle = "Verify to open this protected PDF",
                                                            onSuccess = { crypto ->
                                                                ProtectedSessionManager.resumeAutoLockAfterPrompt()
                                                                val authCipher = crypto?.cipher
                                                                if (authCipher == null) {
                                                                    viewModel.setPendingUnlockError("Biometric unlock failed. Enter password manually.")
                                                                    return@authenticateWithCryptoObject
                                                                }
                                                                val dec = ProtectedPdfKeystoreStore.decryptCredential(
                                                                    context = context,
                                                                    docKeyHash = req.docKeyHash,
                                                                    authenticatedCipher = authCipher
                                                                )
                                                                dec.onSuccess { plainPwd ->
                                                                    viewModel.unlockPendingWithBiometricPassword(plainPwd)
                                                                }.onFailure {
                                                                    viewModel.setPendingUnlockError("Could not retrieve saved unlock. Enter password manually.")
                                                                }
                                                            },
                                                            onError = { errorKind, _ ->
                                                                ProtectedSessionManager.resumeAutoLockAfterPrompt()
                                                                val msg = when (errorKind) {
                                                                    BiometricAuthHelper.CryptoAuthError.CANCELED ->
                                                                        com.example.data.pdf.PdfSecurityEngine.PdfUnlockError.BiometricCanceled.userMessage
                                                                    BiometricAuthHelper.CryptoAuthError.LOCKOUT ->
                                                                        com.example.data.pdf.PdfSecurityEngine.PdfUnlockError.BiometricLockout.userMessage
                                                                    else -> "Biometric authentication unavailable. Enter password manually."
                                                                }
                                                                // Never delete saved credential on temporary error!
                                                                viewModel.setPendingUnlockError(msg)
                                                            }
                                                        )
                                                    }
                                                },
                                                onForgetSavedCredential = { viewModel.forgetSavedCredentialForPending() },
                                                onDismiss = { viewModel.dismissPendingUnlock() }
                                            )
                                        }

                                        // Opaque Privacy Curtain concealing protected PDFs in Recent Apps / background
                                        if (securityPrefs.hideRecentsPreviewEnabled && activeProtectedSession?.isConcealed == true) {
                                            Box(
                                                modifier = Modifier
                                                    .fillMaxSize()
                                                    .background(MaterialTheme.colorScheme.background)
                                                    .testTag("protected_privacy_curtain"),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Column(
                                                    horizontalAlignment = Alignment.CenterHorizontally,
                                                    verticalArrangement = Arrangement.spacedBy(12.dp)
                                                ) {
                                                    Icon(
                                                        imageVector = Icons.Default.Lock,
                                                        contentDescription = "Protected document concealed",
                                                        tint = Color(0xFF10B981),
                                                        modifier = Modifier.size(48.dp)
                                                    )
                                                    Text(
                                                        text = "Protected PDF Hidden",
                                                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                                                        color = MaterialTheme.colorScheme.onBackground
                                                    )
                                                }
                                            }
                                        }

                                        // In-App Update Dialogs & Download Progress Overlay Host
                                        UpdateOverlayHost(viewModel = updateViewModel)
                                    }
                                }
                            }
                        }
                    }
                }

                if (isLiquidTheme) {
                    LiquidGlassBackground {
                        rootStage()
                    }
                } else {
                    rootStage()
                }
            }
        }

        // Attach Jetpack JankStats frame performance tracking after content view is installed
        JankMetricsTracker.attach(this)
    }

    override fun onResume() {
        super.onResume()
        DisplayRefreshRateManager.applyPreferredOrNative(this)
        FpsMonitor.start()
        JankMetricsTracker.setTrackingEnabled(true)
    }

    override fun onPause() {
        JankMetricsTracker.setTrackingEnabled(false)
        FpsMonitor.stop()
        super.onPause()
    }

    override fun onDestroy() {
        JankMetricsTracker.detach()
        FpsMonitor.stop()
        super.onDestroy()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (!intent.getBooleanExtra(EXTRA_INTENT_CONSUMED, false)) {
            activeIntentFlow.value = intent
        }
    }

    companion object {
        private const val EXTRA_INTENT_CONSUMED = "com.example.EXTRA_INTENT_CONSUMED"
    }

    private fun handleIntent(
        intent: Intent?,
        viewModel: PdfViewModel,
        updateViewModel: UpdateViewModel? = null
    ) {
        if (intent == null) return

        // Handle launcher shortcuts & home screen widget deep links
        val shortcutAction = intent.getStringExtra("shortcut_action")
        when (shortcutAction) {
            "open_scanner" -> { viewModel.navigateTo(AppScreen.SCANNER); return }
            "open_signature" -> { viewModel.navigateTo(AppScreen.SIGNATURE_VAULT); return }
            "open_conversion" -> { viewModel.navigateTo(AppScreen.CONVERSION_HUB); return }
            "open_images_to_pdf" -> { viewModel.setSelectedToolTab(0); viewModel.navigateTo(AppScreen.TOOLS); return }
            "open_pdf_to_images" -> { viewModel.setSelectedToolTab(1); viewModel.navigateTo(AppScreen.TOOLS); return }
            "open_word_to_pdf" -> { viewModel.setSelectedToolTab(2); viewModel.navigateTo(AppScreen.TOOLS); return }
            "open_pdf_to_word" -> { viewModel.setSelectedToolTab(3); viewModel.navigateTo(AppScreen.TOOLS); return }
            "open_pdf_to_txt" -> { viewModel.setSelectedToolTab(8); viewModel.navigateTo(AppScreen.TOOLS); return }
            "open_txt_to_pdf" -> { viewModel.setSelectedToolTab(9); viewModel.navigateTo(AppScreen.TOOLS); return }
            "open_credits", "open_developer" -> { viewModel.navigateTo(AppScreen.CREDITS); return }
            "open_support", "open_donate" -> { viewModel.navigateTo(AppScreen.SUPPORT); return }
            "open_feedback" -> { viewModel.navigateTo(AppScreen.FEEDBACK); return }
        }

        // Handle cold-start / background notification tap to open update dialog immediately
        if (intent.getBooleanExtra("open_update_dialog", false) || intent.action == "ACTION_OPEN_UPDATE_DIALOG") {
            val versionName = intent.getStringExtra("version_name")?.takeIf { it.isNotBlank() }
            val downloadUrl = intent.getStringExtra("download_url")?.takeIf { it.isNotBlank() }
            val releaseFromPush = if (versionName != null && downloadUrl != null) {
                AppReleaseInfo(
                    versionName = versionName,
                    versionCode = intent.getIntExtra("version_code", 0),
                    releaseTitle = intent.getStringExtra("release_title") ?: "PDF (AIO) v$versionName",
                    releaseNotes = intent.getStringExtra("release_notes") ?: "",
                    downloadUrl = downloadUrl,
                    apkFileName = intent.getStringExtra("apk_file_name") ?: "pdf_aio_v$versionName.apk",
                    apkSize = intent.getLongExtra("apk_size", 0L),
                    publishedAt = intent.getStringExtra("published_at") ?: "",
                    htmlUrl = intent.getStringExtra("html_url") ?: ""
                )
            } else {
                null
            }
            updateViewModel?.handleNotificationIntent(this, releaseFromPush)
            return
        }

        when (intent.action) {
            Intent.ACTION_SEND -> {
                val streamUri = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
                if (streamUri != null) {
                    viewModel.importPdfFromUri(streamUri, explicitMimeType = intent.type)
                    return
                }
                if (intent.type == "text/plain") {
                    val sharedText = intent.getStringExtra(Intent.EXTRA_TEXT)
                    if (!sharedText.isNullOrBlank()) {
                        val subject = intent.getStringExtra(Intent.EXTRA_SUBJECT)
                            ?.takeIf { it.isNotBlank() }
                            ?: "Shared Text.txt"
                        viewModel.openSharedPlainText(sharedText, title = subject)
                    }
                }
            }
            Intent.ACTION_VIEW -> {
                val uri = intent.data ?: return
                viewModel.importPdfFromUri(uri, explicitMimeType = intent.type)
            }
            else -> {
                val uri = intent.data ?: return
                if (intent.type == "application/pdf" || intent.type == "text/plain") {
                    viewModel.importPdfFromUri(uri, explicitMimeType = intent.type)
                }
            }
        }
    }
}

@Composable
private fun MainNavTabIcon(screen: AppScreen, isSelected: Boolean) {
    when (screen) {
        AppScreen.HOME -> AdfIcon.FileOpen(
            size = 20.dp,
            primaryColor = if (isSelected) AdfElectricCyan else AdfTextMuted,
            accentColor = if (isSelected) AdfVibrantBlue else AdfTextMuted
        )
        AppScreen.SCANNER -> AdfIcon.Camera(
            size = 20.dp,
            primaryColor = if (isSelected) AdfElectricCyan else AdfTextMuted,
            accentColor = if (isSelected) AdfCoral else AdfTextMuted
        )
        AppScreen.CONVERSION_HUB -> AdfIcon.Conversion(
            size = 20.dp,
            primaryColor = if (isSelected) AdfElectricCyan else AdfTextMuted,
            secondaryColor = if (isSelected) AdfVibrantBlue else AdfTextMuted,
            isAnimated = isSelected
        )
        AppScreen.SIGNATURE_VAULT -> AdfIcon.SignatureVault(
            size = 20.dp,
            primaryColor = if (isSelected) AdfElectricCyan else AdfTextMuted,
            accentColor = if (isSelected) AdfCyberViolet else AdfTextMuted
        )
        AppScreen.SUPPORT -> Icon(
            imageVector = Icons.Default.VolunteerActivism,
            contentDescription = "Support",
            tint = if (isSelected) AdfElectricCyan else AdfTextMuted,
            modifier = Modifier.size(20.dp)
        )
        AppScreen.CREDITS -> AdfIcon.Star(
            size = 20.dp,
            isFilled = isSelected,
            fillColor = if (isSelected) AdfElectricCyan else AdfTextMuted,
            outlineColor = if (isSelected) AdfElectricCyan else AdfTextMuted
        )
        AppScreen.FEEDBACK -> Icon(
            imageVector = Icons.Default.Feedback,
            contentDescription = "Feedback",
            tint = if (isSelected) AdfElectricCyan else AdfTextMuted,
            modifier = Modifier.size(20.dp)
        )
        else -> {}
    }
}
