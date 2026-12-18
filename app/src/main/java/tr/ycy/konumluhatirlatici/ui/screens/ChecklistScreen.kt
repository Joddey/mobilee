package tr.ycy.konumluhatirlatici.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import tr.ycy.konumluhatirlatici.data.Settings
import tr.ycy.konumluhatirlatici.notify.NotificationHelper

@Composable
fun ChecklistScreen(nav: NavController) {
    val ctx = LocalContext.current
    val items = remember { Settings(ctx).checklist }
    val checked = remember { mutableStateListOf<Boolean>().apply { repeat(items.size) { add(false) } } }

    Scaffold(topBar = { BackBar("Evden çıkış", nav) }) { pad ->
        Column(Modifier.fillMaxSize().padding(pad).padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Kapıdan çıkmadan önce:", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            items.forEachIndexed { i, item ->
                Row(
                    Modifier.fillMaxWidth().clickable { checked[i] = !checked[i] },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(checked[i], { checked[i] = it })
                    Text(item, style = MaterialTheme.typography.titleMedium)
                }
            }
            val all = checked.all { it }
            Button(
                onClick = {
                    NotificationHelper.cancel(ctx, NotificationHelper.CHECKLIST_NOTIFICATION_ID)
                    nav.popBackStack()
                },
                modifier = Modifier.fillMaxWidth(),
            ) { Text(if (all) "Hepsi yanımda ✓" else "Kapat") }
        }
    }
}
