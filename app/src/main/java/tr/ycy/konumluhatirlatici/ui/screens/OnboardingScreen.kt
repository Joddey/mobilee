package tr.ycy.konumluhatirlatici.ui.screens

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings as AndroidSettings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.automirrored.filled.DirectionsWalk
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import kotlinx.coroutines.launch
import tr.ycy.konumluhatirlatici.location.GeofenceManager

/**
 * İzin ekranı. Arka plan konum izni istenmeden ÖNCE neden gerektiği anlatılır
 * (Google Play politikası ve Android 10+ gereksinimi).
 */
@Composable
fun OnboardingScreen(onDone: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var tick by remember { mutableIntStateOf(0) } // izin durumu yenilensin diye
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { tick++ }

    val fine = remember(tick) { ctx.has(Manifest.permission.ACCESS_FINE_LOCATION) }
    val bg = remember(tick) { ctx.has(Manifest.permission.ACCESS_BACKGROUND_LOCATION) }
    val notif = remember(tick) { Build.VERSION.SDK_INT < 33 || ctx.has(Manifest.permission.POST_NOTIFICATIONS) }
    val activity = remember(tick) { ctx.has(Manifest.permission.ACTIVITY_RECOGNITION) }
    val mic = remember(tick) { ctx.has(Manifest.permission.RECORD_AUDIO) }

    val single = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { tick++ }
    val multi = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { tick++ }

    Column(
        Modifier.fillMaxSize().systemBarsPadding().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Konumlu Hatırlatıcı", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
        Text("Hatırlatmaların saate değil yere bağlı. Bunun için birkaç izne ihtiyaç var. " +
            "Her birinin ne için kullanıldığı aşağıda yazıyor.", style = MaterialTheme.typography.bodyMedium)

        PermCard(Icons.Default.LocationOn, "Konum", "Kayıtlı yerlerini ve yakındaki marketleri bulmak için.", fine) {
            multi.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
        }
        PermCard(Icons.Default.Notifications, "Bildirim", "Yere vardığında hatırlatmayı göstermek için.", notif) {
            if (Build.VERSION.SDK_INT >= 33) single.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        PermCard(
            Icons.Default.MyLocation, "Konuma her zaman izin ver",
            "Uygulama kapalıyken de markete girdiğini anlayabilmemiz için gerekli. " +
                "GPS sürekli açık tutulmaz: Android'in bölge (geofence) servisi kullanılır, pil tüketimi düşüktür. " +
                "Koordinatların telefondan çıkmaz; yapay zekâya yalnızca hatırlatma metni gider.\n\n" +
                "Açılan sayfada \"Her zaman izin ver\"i seç.",
            bg, enabled = fine,
        ) { single.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION) }
        PermCard(Icons.AutoMirrored.Filled.DirectionsWalk, "Fiziksel etkinlik (isteğe bağlı)",
            "Adım sayarla yürüyüp yürümediğini anlamak için.", activity) {
            single.launch(Manifest.permission.ACTIVITY_RECOGNITION)
        }
        PermCard(Icons.Default.Mic, "Mikrofon (isteğe bağlı)",
            "Yalnızca ortamın ne kadar gürültülü olduğunu (dB) ölçmek için. Ses KAYDEDİLMEZ, saklanmaz, gönderilmez.", mic) {
            single.launch(Manifest.permission.RECORD_AUDIO)
        }

        OutlinedButton(onClick = {
            ctx.startActivity(Intent(AndroidSettings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", ctx.packageName, null)))
        }, modifier = Modifier.fillMaxWidth()) { Text("Uygulama ayarlarını aç") }

        Spacer(Modifier.height(4.dp))
        Button(
            onClick = {
                scope.launch { GeofenceManager(ctx).reRegisterAll() }
                onDone()
            },
            enabled = fine,
            modifier = Modifier.fillMaxWidth(),
        ) { Text(if (fine && bg && notif) "Başla" else "Şimdilik devam et") }
        if (!bg && fine) Text("Arka plan izni olmadan hatırlatmalar yalnızca uygulama açıkken çalışabilir.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
    }
}

@Composable
private fun PermCard(icon: ImageVector, title: String, why: String, granted: Boolean, enabled: Boolean = true, onRequest: () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(icon, null, tint = MaterialTheme.colorScheme.primary)
                Text(title, Modifier.padding(start = 10.dp).weight(1f), fontWeight = FontWeight.SemiBold)
                if (granted) Icon(Icons.Default.CheckCircle, "Verildi", tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(22.dp))
            }
            Text(why, style = MaterialTheme.typography.bodySmall)
            if (!granted) Button(onClick = onRequest, enabled = enabled) { Text("İzin ver") }
        }
    }
}
