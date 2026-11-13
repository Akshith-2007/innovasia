package `in`.kisancoldlink.app.navigation

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Agriculture
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Storefront
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import `in`.kisancoldlink.app.R
import `in`.kisancoldlink.app.core.design.KclColors
import `in`.kisancoldlink.app.features.advisory.AnalysisScreen
import `in`.kisancoldlink.app.features.advisory.RaithannaScreen
import `in`.kisancoldlink.app.features.authentication.AuthScreen
import `in`.kisancoldlink.app.features.call.CallScreen
import `in`.kisancoldlink.app.features.call.IncomingCallScreen
import `in`.kisancoldlink.app.features.home.HomeScreen
import `in`.kisancoldlink.app.features.lot.MyLotScreen
import `in`.kisancoldlink.app.features.market.MarketScreen
import `in`.kisancoldlink.app.features.onboarding.WelcomeScreen
import `in`.kisancoldlink.app.features.settings.ProfileScreen

object Routes {
    const val WELCOME = "welcome"
    const val AUTH = "auth"
    const val HOME = "home"
    const val MARKET = "market"
    const val LOT = "lot"
    const val RAITHANNA = "raithanna"
    const val PROFILE = "profile"
    const val CALL = "call"
    const val ANALYSIS = "analysis"
    const val INCOMING = "incoming/{alertId}"
    const val ADMIN_LOGIN = "admin_login"
    const val ADMIN_HOME = "admin_home"
    const val STORAGE_ALERT = "storage_alert/{alertId}?ring={ring}"
    fun storageAlert(alertId: String, ring: Boolean = true) = "storage_alert/$alertId?ring=$ring"
    fun incoming(alertId: String) = "incoming/$alertId"
}

private data class Tab(val route: String, @StringRes val label: Int, val icon: ImageVector)

private val TABS = listOf(
    Tab(Routes.HOME, R.string.nav_home, Icons.Filled.Home),
    Tab(Routes.MARKET, R.string.nav_market, Icons.Filled.Storefront),
    Tab(Routes.LOT, R.string.nav_lot, Icons.Filled.Agriculture),
    Tab(Routes.RAITHANNA, R.string.nav_raithanna, Icons.Filled.RecordVoiceOver),
    Tab(Routes.PROFILE, R.string.nav_profile, Icons.Filled.Person),
)

@Composable
fun AppNavigation(
    startRoute: String, openCall: Boolean, onCallOpened: () -> Unit,
    incomingAlert: String? = null, onIncomingOpened: () -> Unit = {},
    storageAlert: String? = null, onStorageAlertOpened: () -> Unit = {},
    role: `in`.kisancoldlink.app.domain.model.Role? = null,
    nav: NavHostController = rememberNavController(),
) {
    val entry by nav.currentBackStackEntryAsState()
    val route = entry?.destination?.route
    // Decided by who is signed in now, not by the start route: a farmer who signed in during this run
    // must still get the incoming-call screen (ADR-034 fix).
    LaunchedEffect(openCall, role) {
        if (openCall && role == `in`.kisancoldlink.app.domain.model.Role.FARMER) {
            nav.navigate(Routes.CALL) { launchSingleTop = true }
            onCallOpened()
        }
    }
    LaunchedEffect(incomingAlert, role) {
        if (incomingAlert != null && role == `in`.kisancoldlink.app.domain.model.Role.FARMER) {
            nav.navigate(Routes.incoming(incomingAlert)) { launchSingleTop = true }
            onIncomingOpened()
        }
    }
    LaunchedEffect(storageAlert, role) {
        if (storageAlert != null && role == `in`.kisancoldlink.app.domain.model.Role.STORAGE_ADMIN) {
            nav.navigate(Routes.storageAlert(storageAlert)) { launchSingleTop = true }
            onStorageAlertOpened()
        }
    }
    Scaffold(
        containerColor = KclColors.Cream,
        bottomBar = {
            if (route in TABS.map { it.route }) NavigationBar(containerColor = KclColors.White) {
                TABS.forEach { tab ->
                    NavigationBarItem(
                        selected = route == tab.route,
                        onClick = {
                            nav.navigate(tab.route) {
                                popUpTo(nav.graph.findStartDestination().id) { saveState = true }
                                launchSingleTop = true
                                restoreState = true
                            }
                        },
                        icon = { Icon(tab.icon, contentDescription = null) },
                        label = { Text(stringResource(tab.label)) },
                        colors = NavigationBarItemDefaults.colors(selectedIconColor = KclColors.Forest, indicatorColor = KclColors.Sage),
                    )
                }
            }
        },
    ) { padding ->
        val toHome: () -> Unit = { nav.navigate(Routes.HOME) { popUpTo(0) { inclusive = true } } }
        NavHost(nav, startDestination = startRoute, modifier = Modifier.padding(padding)) {
            composable(Routes.WELCOME) {
                WelcomeScreen(
                    onContinue = { nav.navigate(Routes.AUTH) { popUpTo(Routes.WELCOME) { inclusive = true } } },
                    onAdmin = { nav.navigate(Routes.ADMIN_LOGIN) },
                )
            }
            composable(Routes.ADMIN_LOGIN) {
                `in`.kisancoldlink.app.features.admin.AdminLoginScreen(
                    onDone = { nav.navigate(Routes.ADMIN_HOME) { popUpTo(0) { inclusive = true } } },
                    onBack = { if (!nav.popBackStack()) nav.navigate(Routes.AUTH) },
                )
            }
            composable(Routes.ADMIN_HOME) {
                `in`.kisancoldlink.app.features.admin.AdminHomeScreen(
                    onSignedOut = { nav.navigate(Routes.AUTH) { popUpTo(0) { inclusive = true } } },
                    onHearAlert = { nav.navigate(Routes.storageAlert(it, ring = false)) },
                )
            }
            composable(
                Routes.STORAGE_ALERT,
                arguments = listOf(androidx.navigation.navArgument("ring") { type = androidx.navigation.NavType.BoolType; defaultValue = true }),
            ) {
                `in`.kisancoldlink.app.features.admin.StorageAlertScreen(onDone = {
                    if (!nav.popBackStack(Routes.ADMIN_HOME, inclusive = false)) nav.navigate(Routes.ADMIN_HOME) { popUpTo(0) { inclusive = true } }
                })
            }
            composable(Routes.AUTH) { AuthScreen(onDone = toHome, onAdmin = { nav.navigate(Routes.ADMIN_LOGIN) }) }
            composable(Routes.HOME) { HomeScreen(onCall = { nav.navigate(Routes.CALL) }) }
            composable(Routes.MARKET) { MarketScreen() }
            composable(Routes.LOT) { MyLotScreen() }
            composable(Routes.RAITHANNA) { RaithannaScreen(onCall = { nav.navigate(Routes.CALL) }, onAnalysis = { nav.navigate(Routes.ANALYSIS) }) }
            composable(Routes.PROFILE) { ProfileScreen(onSignedOut = { nav.navigate(Routes.AUTH) { popUpTo(0) { inclusive = true } } }) }
            composable(Routes.CALL) {
                CallScreen(
                    onFinished = { if (!nav.popBackStack(Routes.HOME, inclusive = false)) toHome() },
                    onOpenAnalysis = { nav.navigate(Routes.ANALYSIS) },
                )
            }
            composable(Routes.INCOMING) {
                IncomingCallScreen(
                    onAnswered = { nav.navigate(Routes.CALL) { popUpTo(Routes.INCOMING) { inclusive = true } } },
                    onDeclined = { if (!nav.popBackStack()) toHome() },
                )
            }
            composable(Routes.ANALYSIS) { AnalysisScreen(onBack = { if (!nav.popBackStack()) toHome() }) }
        }
    }
}
