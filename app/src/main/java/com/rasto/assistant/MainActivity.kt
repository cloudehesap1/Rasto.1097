package com.rasto.assistant

import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.rasto.assistant.ui.MainViewModel
import com.rasto.assistant.ui.screens.AboutScreen
import com.rasto.assistant.ui.screens.ChatScreen
import com.rasto.assistant.ui.screens.HistoryScreen
import com.rasto.assistant.ui.screens.HomeScreen
import com.rasto.assistant.ui.screens.MemoryScreen
import com.rasto.assistant.ui.screens.MusicAppScreen
import com.rasto.assistant.ui.screens.PermissionsScreen
import com.rasto.assistant.ui.screens.PrivacyScreen
import com.rasto.assistant.ui.screens.RoutinesScreen
import com.rasto.assistant.ui.screens.SettingsScreen
import com.rasto.assistant.ui.screens.Caps
import com.rasto.assistant.ui.screens.SetupScreen
import com.rasto.assistant.ui.screens.SkillsScreen
import androidx.compose.ui.platform.LocalContext
import com.rasto.assistant.ui.screens.VoiceSettingsScreen
import com.rasto.assistant.ui.screens.WakeWordScreen
import com.rasto.assistant.ui.screens.XiaomiGuideScreen
import com.rasto.assistant.ui.theme.RastoColors
import com.rasto.assistant.ui.theme.RastoTheme

class MainActivity : ComponentActivity() {
    companion object { const val EXTRA_OPEN = "open" }

    private val openRoute = mutableStateOf<String?>(null)

    private val permLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        openRoute.value = intent?.getStringExtra(EXTRA_OPEN)
        // İlk açılışta izinleri tanışma ekranı ister
        if (savedInstanceState == null && com.rasto.assistant.ui.screens.Onboarding.done(this)) {
            val first = mutableListOf(Manifest.permission.RECORD_AUDIO)
            if (Build.VERSION.SDK_INT >= 33) first.add(Manifest.permission.POST_NOTIFICATIONS)
            permLauncher.launch(first.toTypedArray())
        }
        setContent { RastoTheme { RastoRoot(openRoute.value) { openRoute.value = null } } }
    }

    override fun onResume() {
        super.onResume()
        // aShell'den yetki verildiyse ve Xiaomi erişilebilirliği kapattıysa yeniden aç
        try { com.rasto.assistant.access.RastoAccessibilityService.tryEnable(this) } catch (_: Exception) { }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        openRoute.value = intent.getStringExtra(EXTRA_OPEN)
    }
}

private data class Tab(val route: String, val label: String, val icon: ImageVector)

private val tabs = listOf(
    Tab("home", "Ana", Icons.Filled.Home),
    Tab("memory", "Hafıza", Icons.Filled.Psychology),
    Tab("skills", "Yetenekler", Icons.Filled.AutoAwesome),
    Tab("routines", "Rutinler", Icons.Filled.Bolt),
    Tab("settings", "Ayarlar", Icons.Filled.Settings),
)

@Composable
private fun RastoRoot(openRoute: String?, consumed: () -> Unit) {
    val vm: MainViewModel = viewModel()
    val nav = rememberNavController()
    val snack = remember { SnackbarHostState() }
    val toast by vm.toast.collectAsState()
    LaunchedEffect(toast) { toast?.let { snack.showSnackbar(it); vm.consumeToast() } }
    val ctx = LocalContext.current
    LaunchedEffect(openRoute) {
        if (openRoute == "permissions") { nav.navigate("settings/permissions"); consumed() }
    }
    val firstRun = remember { !com.rasto.assistant.ui.screens.Onboarding.done(ctx) }
    var onboarding by remember { mutableStateOf(firstRun) }
    LaunchedEffect(Unit) { if (!firstRun && openRoute == null && Caps.needsSetup(ctx)) nav.navigate("setup") }
    val entry by nav.currentBackStackEntryAsState()
    val current = entry?.destination?.route ?: "home"

    Scaffold(
        containerColor = RastoColors.Bg,
        snackbarHost = { SnackbarHost(snack) },
        bottomBar = {
            if (current != "setup" && current != "welcome" && !onboarding) NavigationBar(containerColor = RastoColors.Surface) {
                tabs.forEach { t ->
                    val selected = current == t.route || current.startsWith(t.route + "/")
                    NavigationBarItem(
                        selected = selected,
                        onClick = {
                            nav.navigate(t.route) {
                                popUpTo(nav.graph.findStartDestination().id) { saveState = true }
                                launchSingleTop = true
                                restoreState = true
                            }
                        },
                        icon = { Icon(t.icon, t.label) },
                        label = { Text(t.label) },
                        colors = NavigationBarItemDefaults.colors(
                            selectedIconColor = RastoColors.Cyan, selectedTextColor = RastoColors.Cyan,
                            indicatorColor = RastoColors.Cyan.copy(alpha = 0.14f), unselectedIconColor = RastoColors.TextDim, unselectedTextColor = RastoColors.TextDim
                        )
                    )
                }
            }
        }
    ) { pad ->
        NavHost(nav, startDestination = if (firstRun) "welcome" else "home", modifier = Modifier.padding(if (current == "welcome") androidx.compose.foundation.layout.PaddingValues() else pad)) {
            composable("welcome") {
                com.rasto.assistant.ui.screens.OnboardingScreen(vm, openAppPicker = { key -> nav.navigate("settings/apps/$key") }) {
                    onboarding = false
                    nav.navigate("home") { popUpTo("welcome") { inclusive = true } }
                }
            }
            composable("home") { HomeScreen(vm, nav) }
            composable("chat") { ChatScreen(vm) }
            composable("history") { HistoryScreen(vm) }
            composable("memory") { MemoryScreen(vm) }
            composable("skills") { SkillsScreen(vm, nav) }
            composable("routines") { RoutinesScreen(vm, nav) }
            composable("setup") { SetupScreen(vm, nav) }
            composable("settings") { SettingsScreen(vm, nav) }
            composable("settings/city") { com.rasto.assistant.ui.screens.CitySettingsScreen(vm, nav) }
            composable("settings/permissions") { PermissionsScreen(vm, nav) }
            composable("settings/wake") { WakeWordScreen(vm, nav) }
            composable("settings/voice") { VoiceSettingsScreen(vm, nav) }
            composable("settings/routines") { RoutinesScreen(vm, nav) }
            composable("settings/music") { MusicAppScreen(vm, nav) }
            composable("settings/apps") { com.rasto.assistant.ui.screens.MyAppsScreen(vm, nav) }
            composable("settings/apps/{cat}") { b -> com.rasto.assistant.ui.screens.MyAppPickScreen(vm, nav, b.arguments?.getString("cat") ?: "") }
            composable("settings/ondevice") { com.rasto.assistant.ui.screens.OnDeviceAiScreen(vm, nav) }
            composable("settings/diag") { com.rasto.assistant.ui.screens.DiagnosticsScreen(vm, nav) }
            composable("settings/xiaomi") { XiaomiGuideScreen(nav) }
            composable("settings/privacy") { PrivacyScreen(vm, nav) }
            composable("settings/about") { AboutScreen(nav) }
        }
    }
}
