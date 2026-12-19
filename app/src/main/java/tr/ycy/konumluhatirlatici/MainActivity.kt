package tr.ycy.konumluhatirlatici

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import tr.ycy.konumluhatirlatici.data.Settings
import tr.ycy.konumluhatirlatici.ui.screens.ChecklistScreen
import tr.ycy.konumluhatirlatici.ui.screens.CompassScreen
import tr.ycy.konumluhatirlatici.ui.screens.CreateScreen
import tr.ycy.konumluhatirlatici.ui.screens.DemoScreen
import tr.ycy.konumluhatirlatici.ui.screens.HomeScreen
import tr.ycy.konumluhatirlatici.ui.screens.MapScreen
import tr.ycy.konumluhatirlatici.ui.screens.SettingsScreen
import tr.ycy.konumluhatirlatici.ui.screens.SimScreen
import tr.ycy.konumluhatirlatici.ui.screens.CompareScreen
import tr.ycy.konumluhatirlatici.ui.screens.OnboardingScreen
import tr.ycy.konumluhatirlatici.ui.screens.PlacesScreen
import tr.ycy.konumluhatirlatici.ui.screens.SensorTestScreen
import tr.ycy.konumluhatirlatici.ui.theme.KonumluTheme

class MainActivity : ComponentActivity() {

    /** Bildirimden gelen hedef ekran ("compass/12", "checklist"). */
    private val pendingRoute = mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        pendingRoute.value = intent?.getStringExtra(EXTRA_ROUTE)
        val start = if (Settings(this).onboardingDone) "home" else "onboarding"

        setContent {
            KonumluTheme {
                val nav = rememberNavController()
                val route = pendingRoute.value
                LaunchedEffect(route) {
                    if (route != null) {
                        nav.navigate(route) { launchSingleTop = true }
                        pendingRoute.value = null
                    }
                }
                NavHost(navController = nav, startDestination = start) {
                    composable("onboarding") {
                        OnboardingScreen(onDone = {
                            Settings(this@MainActivity).onboardingDone = true
                            nav.navigate("home") { popUpTo("onboarding") { inclusive = true } }
                        })
                    }
                    composable("home") { HomeScreen(nav) }
                    composable(
                        "create?prefill={prefill}",
                        arguments = listOf(navArgument("prefill") { type = NavType.StringType; nullable = true; defaultValue = null }),
                    ) { CreateScreen(nav, it.arguments?.getString("prefill")) }
                    composable("places") { PlacesScreen(nav) }
                    composable("map") { MapScreen(nav) }
                    composable("settings") { SettingsScreen(nav) }
                    composable("sim") { SimScreen(nav) }
                    composable("compare") { CompareScreen(nav) }
                    composable(
                        "compass/{targetId}",
                        arguments = listOf(navArgument("targetId") { type = NavType.LongType }),
                    ) { CompassScreen(nav, it.arguments?.getLong("targetId") ?: -1) }
                    composable("checklist") { ChecklistScreen(nav) }
                    composable("demo") { DemoScreen(nav) }
                    composable("sensors") { SensorTestScreen(nav) }
                    composable("permissions") { OnboardingScreen(onDone = { nav.popBackStack() }) }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.getStringExtra(EXTRA_ROUTE)?.let { pendingRoute.value = it }
    }

    companion object {
        const val EXTRA_ROUTE = "route"
    }
}
