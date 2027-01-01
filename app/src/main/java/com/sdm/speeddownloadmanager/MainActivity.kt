package com.sdm.speeddownloadmanager

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.sdm.speeddownloadmanager.browser.BrowserViewModel
import com.sdm.speeddownloadmanager.data.settings.AppThemeMode
import com.sdm.speeddownloadmanager.ui.DownloadViewModel
import com.sdm.speeddownloadmanager.ui.MainScreen
import com.sdm.speeddownloadmanager.ui.SettingsViewModel
import com.sdm.speeddownloadmanager.ui.extractor.VideoExtractorViewModel
import com.sdm.speeddownloadmanager.ui.readHttpUrlFromClipboard
import com.sdm.speeddownloadmanager.ui.theme.SpeedDownloadManagerTheme
import com.sdm.speeddownloadmanager.util.IntentUrlExtractor
import com.sdm.speeddownloadmanager.util.LocaleHelper
import com.sdm.speeddownloadmanager.util.UpdateNotificationHelper

class MainActivity : ComponentActivity() {

    private lateinit var downloadViewModel: DownloadViewModel
    private lateinit var browserViewModel: BrowserViewModel
    private lateinit var settingsViewModel: SettingsViewModel
    private lateinit var videoExtractorViewModel: VideoExtractorViewModel

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(LocaleHelper.wrapContext(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        val splashScreen = installSplashScreen()
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val app = application as SpeedDownloadApp
        val settingsRepository = app.settingsRepository
        splashScreen.setKeepOnScreenCondition { !settingsRepository.isLoaded }

        val viewModelProvider = ViewModelProvider(this)
        downloadViewModel = viewModelProvider[DownloadViewModel::class.java]
        browserViewModel = viewModelProvider[BrowserViewModel::class.java]
        settingsViewModel = viewModelProvider[SettingsViewModel::class.java]
        videoExtractorViewModel = ViewModelProvider(
            this,
            VideoExtractorViewModel.factory(
                installer = app.ytDlpInstaller,
                extractor = app.ytDlpExtractor,
                enqueuer = app.extractorDownloadEnqueuer,
                isAbiSupportedProvider = app.pythonRuntimeManager::isDeviceAbiSupported
            )
        )[VideoExtractorViewModel::class.java]

        if (savedInstanceState == null) {
            handleIncomingIntent(intent)
        }

        setContent {
            val appSettings by settingsRepository.settingsFlow.collectAsStateWithLifecycle()
            val systemDark = isSystemInDarkTheme()
            val darkTheme = when (appSettings.themeMode) {
                AppThemeMode.SYSTEM -> systemDark
                AppThemeMode.LIGHT -> false
                AppThemeMode.DARK -> true
            }

            DisposableEffect(darkTheme) {
                enableEdgeToEdge(
                    statusBarStyle = SystemBarStyle.auto(
                        lightScrim = Color.TRANSPARENT,
                        darkScrim = Color.TRANSPARENT
                    ) { darkTheme },
                    navigationBarStyle = SystemBarStyle.auto(
                        lightScrim = Color.TRANSPARENT,
                        darkScrim = Color.TRANSPARENT
                    ) { darkTheme }
                )
                onDispose {}
            }

            SpeedDownloadManagerTheme(
                darkTheme = darkTheme,
                dynamicColor = appSettings.useDynamicColor,
                amoledBlack = appSettings.amoledBlack
            ) {
                val context = LocalContext.current
                val lifecycleOwner = LocalLifecycleOwner.current
                val latestNotifyUpdates by rememberUpdatedState(appSettings.notifyUpdates)
                var hasCompletedInitialPermissionCheck by remember {
                    mutableStateOf(
                        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                            ContextCompat.checkSelfPermission(
                                context,
                                Manifest.permission.POST_NOTIFICATIONS
                            ) == PackageManager.PERMISSION_GRANTED
                    )
                }
                val notificationPermissionLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.RequestPermission()
                ) { _ ->
                    hasCompletedInitialPermissionCheck = true
                }

                LaunchedEffect(Unit) {
                    if (!hasCompletedInitialPermissionCheck &&
                        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                    ) {
                        notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    }
                }

                // Dual-trigger update check (primary foreground passive check + periodic WorkManager sync).
                // Waits for the Android 13+ notification permission prompt to finish before running
                // the initial check so first-launch update alerts never race against GrantPermissionsActivity.
                LaunchedEffect(appSettings.notifyUpdates, hasCompletedInitialPermissionCheck) {
                    if (!appSettings.notifyUpdates || hasCompletedInitialPermissionCheck) {
                        settingsViewModel.onMainScreenVisibleSyncAutoUpdates(appSettings.notifyUpdates)
                    }
                }

                // Re-sync on foreground resume so enabling notifications in OS Settings or returning
                // after the 12h cooldown expires triggers an automatic check without process restart.
                DisposableEffect(lifecycleOwner) {
                    var hasSeenInitialResume = false
                    val observer = LifecycleEventObserver { _, event ->
                        if (event == Lifecycle.Event.ON_RESUME) {
                            if (!hasSeenInitialResume) {
                                hasSeenInitialResume = true
                                return@LifecycleEventObserver
                            }
                            if (hasCompletedInitialPermissionCheck) {
                                settingsViewModel.onMainScreenVisibleSyncAutoUpdates(latestNotifyUpdates)
                            }
                        }
                    }
                    lifecycleOwner.lifecycle.addObserver(observer)
                    onDispose {
                        lifecycleOwner.lifecycle.removeObserver(observer)
                    }
                }

                MainScreen(
                    downloadViewModel = downloadViewModel,
                    browserViewModel = browserViewModel,
                    settingsViewModel = settingsViewModel,
                    videoExtractorViewModel = videoExtractorViewModel
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        val app = application as? SpeedDownloadApp ?: return
        if (hasFocus && ::downloadViewModel.isInitialized && app.settingsRepository.currentSettings.clipboardMonitorEnabled) {
            val clipboardUrl = runCatching { readHttpUrlFromClipboard(this) }.getOrNull()
            downloadViewModel.onClipboardUrlDetected(clipboardUrl)
        }
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent == null) return
        if (intent.action == UpdateNotificationHelper.ACTION_OPEN_APP_UPDATE &&
            !intent.getBooleanExtra(EXTRA_UPDATE_INTENT_CONSUMED, false)
        ) {
            intent.putExtra(EXTRA_UPDATE_INTENT_CONSUMED, true)
            downloadViewModel.selectMainTab(com.sdm.speeddownloadmanager.ui.MainNavigationTab.SETTINGS)
            settingsViewModel.openAboutFromUpdateNotification()
            return
        }
        if (intent.getBooleanExtra(EXTRA_SHARE_INTENT_CONSUMED, false)) return
        val extractedUrl = IntentUrlExtractor.extractUrl(intent) ?: return
        intent.putExtra(EXTRA_SHARE_INTENT_CONSUMED, true)
        downloadViewModel.handleExternalUrl(extractedUrl)
    }

    companion object {
        private const val EXTRA_SHARE_INTENT_CONSUMED =
            "com.sdm.speeddownloadmanager.extra.SHARE_INTENT_CONSUMED"
        private const val EXTRA_UPDATE_INTENT_CONSUMED =
            "com.sdm.speeddownloadmanager.extra.UPDATE_INTENT_CONSUMED"
    }
}
