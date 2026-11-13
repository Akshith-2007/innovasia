package `in`.kisancoldlink.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import `in`.kisancoldlink.app.notifications.EXTRA_INCOMING_ALERT
import `in`.kisancoldlink.app.notifications.RaithannaAlertService
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dagger.hilt.android.AndroidEntryPoint
import `in`.kisancoldlink.app.core.design.KclColors
import `in`.kisancoldlink.app.core.design.KisanTheme
import `in`.kisancoldlink.app.core.utils.ProvideLanguage
import `in`.kisancoldlink.app.navigation.AppNavigation
import `in`.kisancoldlink.app.navigation.RootViewModel
import `in`.kisancoldlink.app.notifications.EXTRA_OPEN_CALL

/** Hosts navigation only; every screen lives in features/. */
@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    private val root: RootViewModel by viewModels()
    private var openCall by mutableStateOf(false)
    private var incomingAlert by mutableStateOf<String?>(null)
    private var storageAlert by mutableStateOf<String?>(null)
    private val askNotifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        openCall = intent?.getBooleanExtra(EXTRA_OPEN_CALL, false) == true
        handleIncoming(intent)
        lifecycleScope.launch {
            root.signedIn.collect { signedIn ->
                if (signedIn) {
                    if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                        askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS) // needed to ring for Raithanna alerts
                    }
                    RaithannaAlertService.start(this@MainActivity)
                }
            }
        }
        setContent {
            val language by root.language.collectAsStateWithLifecycle()
            val start by root.startRoute.collectAsStateWithLifecycle()
            val role by root.role.collectAsStateWithLifecycle()
            ProvideLanguage(language) {
                KisanTheme {
                    Box(Modifier.fillMaxSize().background(KclColors.Cream)) {
                        start?.let {
                            AppNavigation(it, openCall, onCallOpened = { openCall = false },
                                incomingAlert = incomingAlert, onIncomingOpened = { incomingAlert = null },
                                storageAlert = storageAlert, onStorageAlertOpened = { storageAlert = null },
                                role = role)
                        }
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.getBooleanExtra(EXTRA_OPEN_CALL, false)) openCall = true
        handleIncoming(intent)
    }

    /** A Raithanna alert opened the app: show the incoming-call screen even over the lock screen. */
    private fun handleIncoming(intent: Intent?) {
        val storageId = intent?.getStringExtra(`in`.kisancoldlink.app.notifications.EXTRA_STORAGE_ALERT)
        val id = intent?.getStringExtra(EXTRA_INCOMING_ALERT)
        if (id == null && storageId == null) return
        if (Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        }
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (storageId != null) storageAlert = storageId else incomingAlert = id
    }
}
