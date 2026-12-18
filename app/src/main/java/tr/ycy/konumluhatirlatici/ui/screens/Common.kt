package tr.ycy.konumluhatirlatici.ui.screens

import android.content.Context
import android.content.pm.PackageManager
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.foundation.layout.RowScope
import androidx.core.content.ContextCompat
import androidx.navigation.NavController

fun Context.has(perm: String) = ContextCompat.checkSelfPermission(this, perm) == PackageManager.PERMISSION_GRANTED

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BackBar(title: String, nav: NavController, actions: @Composable RowScope.() -> Unit = {}) {
    TopAppBar(
        title = { Text(title) },
        navigationIcon = {
            IconButton(onClick = { if (!nav.popBackStack()) nav.navigate("home") }) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Geri")
            }
        },
        actions = actions,
    )
}

/** Uygulamanın tanıdığı yer türleri (EVREN'in yer_turu listesiyle aynı). */
val PLACE_TYPES = listOf(
    "ev", "iş", "okul", "market", "eczane", "fırın", "banka", "atm", "postane", "kargo", "hastane",
    "kırtasiye", "kitapçı", "benzinlik", "kafe", "restoran", "kuaför", "spor salonu", "kütüphane",
    "kasap", "manav", "terzi", "cami", "durak", "metro", "otopark", "park", "avm", "pazar", "diğer",
)
