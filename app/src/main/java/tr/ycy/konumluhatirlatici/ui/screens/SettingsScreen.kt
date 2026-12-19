package tr.ycy.konumluhatirlatici.ui.screens

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import kotlinx.coroutines.launch
import tr.ycy.konumluhatirlatici.data.Settings
import tr.ycy.konumluhatirlatici.evren.EvrenClient
import tr.ycy.konumluhatirlatici.tracking.TrackingService

/** Hazır API adresleri (hepsi OpenAI uyumlu /chat/completions). Model adı kullanıcıya kalır. */
private val PRESETS = listOf(
    "EVREN" to "https://evren-llmapi.ssyz.org.tr/v1",
    "Groq" to "https://api.groq.com/openai/v1",
    "OpenRouter" to "https://openrouter.ai/api/v1",
    "Gemini" to "https://generativelanguage.googleapis.com/v1beta/openai",
    "OpenAI" to "https://api.openai.com/v1",
    "Yerel (LM Studio/Ollama)" to "http://192.168.1.10:11434/v1",
)

@Composable
fun SettingsScreen(nav: NavController) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val s = remember { Settings(ctx) }

    // ---- dil modeli
    var mode by remember { mutableStateOf(s.llmMode) }
    var proxyUrl by remember { mutableStateOf(s.proxyUrl) }
    var token by remember { mutableStateOf(s.appToken) }
    var baseUrl by remember { mutableStateOf(s.llmBaseUrl) }
    var apiKey by remember { mutableStateOf(s.llmApiKey) }
    var model by remember { mutableStateOf(s.llmModel) }
    var showKey by remember { mutableStateOf(false) }
    var testing by remember { mutableStateOf(false) }
    var testResult by remember { mutableStateOf<String?>(null) }
    var models by remember { mutableStateOf<List<String>>(emptyList()) }

    fun saveLlm() {
        s.llmMode = mode; s.proxyUrl = proxyUrl; s.appToken = token
        s.llmBaseUrl = baseUrl; s.llmApiKey = apiKey; s.llmModel = model
    }

    // ---- algılama
    var monGps by remember { mutableStateOf(s.monitorGps) }
    var monWifi by remember { mutableStateOf(s.monitorWifi) }
    var monCell by remember { mutableStateOf(s.monitorCell) }
    var exitMethod by remember { mutableStateOf(s.homeExitMethod) }
    var ocid by remember { mutableStateOf(s.openCellIdKey) }
    val nearbyPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}

    fun applyMonitors() {
        s.monitorGps = monGps; s.monitorWifi = monWifi; s.monitorCell = monCell
        TrackingService.sync(ctx)
    }

    Scaffold(topBar = { BackBar("Ayarlar", nav) }) { pad ->
        Column(
            Modifier.fillMaxSize().padding(pad).imePadding().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // ============================================================ DİL MODELİ
            Text("Dil modeli", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(mode == "proxy", { mode = "proxy" }, { Text("EVREN proxy") })
                FilterChip(mode == "direct", { mode = "direct" }, { Text("Doğrudan API") })
            }
            if (mode == "proxy") {
                Text("Anahtar ara sunucuda durur, telefonda değil (önerilen).", style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(proxyUrl, { proxyUrl = it }, label = { Text("Proxy adresi") },
                    placeholder = { Text("http://192.168.1.35:8080/") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
                OutlinedTextField(token, { token = it }, label = { Text("Uygulama jetonu (APP_TOKEN)") },
                    singleLine = true, modifier = Modifier.fillMaxWidth())
            } else {
                Text("OpenAI uyumlu herhangi bir API (/chat/completions). Anahtar yalnızca bu telefonda saklanır, APK'da yoktur.",
                    style = MaterialTheme.typography.bodySmall)
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    PRESETS.forEach { (name, url) ->
                        SuggestionChip(onClick = {
                            baseUrl = url
                            if (name == "EVREN" && model.isBlank()) model = "deepseek-v4.1-flash"
                        }, label = { Text(name) })
                    }
                }
                OutlinedTextField(baseUrl, { baseUrl = it }, label = { Text("API adresi (…/v1)") },
                    placeholder = { Text("https://…/v1") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
                OutlinedTextField(
                    apiKey, { apiKey = it }, label = { Text("API anahtarı") }, singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    visualTransformation = if (showKey) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = { showKey = !showKey }) {
                            Icon(if (showKey) Icons.Default.VisibilityOff else Icons.Default.Visibility, "Göster/gizle")
                        }
                    },
                )
                OutlinedTextField(model, { model = it }, label = { Text("Model adı") },
                    placeholder = { Text("ör. deepseek-v4.1-flash") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedButton(onClick = {
                    saveLlm()
                    scope.launch {
                        runCatching { EvrenClient.listModels(ctx) }
                            .onSuccess { models = it; testResult = if (it.isEmpty()) "Sohbet modeli bulunamadı." else null }
                            .onFailure { testResult = "✗ " + EvrenClient.friendlyError(it) }
                    }
                }) { Text("Modelleri getir") }
                if (models.isNotEmpty()) Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    models.forEach { m -> FilterChip(model == m, { model = m }, { Text(m) }) }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Button(onClick = { saveLlm(); testResult = "Kaydedildi." }) { Text("Kaydet") }
                OutlinedButton(onClick = {
                    saveLlm()
                    testing = true
                    testResult = null
                    scope.launch {
                        testResult = runCatching { EvrenClient.test(ctx) }
                            .getOrElse { "✗ " + EvrenClient.friendlyError(it) }
                        testing = false
                    }
                }, enabled = !testing) { Text("Bağlantıyı dene") }
                if (testing) CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
            }
            testResult?.let {
                Card(Modifier.fillMaxWidth()) {
                    Text(it, Modifier.padding(10.dp), fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
                }
            }

            HorizontalDivider(Modifier.padding(vertical = 6.dp))

            // ============================================================ ALGILAMA
            Text("Yer algılama yöntemleri", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Text("Açtığın yöntemler kayıtlı yerlerine giriş/çıkışı ayrı ayrı algılar ve kaydeder. " +
                "Birden fazlasını açıp Karşılaştırma ekranında hangisinin daha önce ve daha doğru algıladığını görebilirsin.",
                style = MaterialTheme.typography.bodySmall)
            MonitorRow("GPS", "Konum uydusu + ağ. En doğru, en çok pil.", monGps) { monGps = it; applyMonitors() }
            MonitorRow("Wi-Fi", "Yerin Wi-Fi ağına bağlanma/kopma ve çevredeki ağlar. Ev/iş için çok hızlı.", monWifi) {
                monWifi = it
                if (it && Build.VERSION.SDK_INT >= 33) nearbyPerm.launch(Manifest.permission.NEARBY_WIFI_DEVICES)
                applyMonitors()
            }
            MonitorRow("Baz istasyonu", "Telefonun zaten dinlediği hücreleri pasif okur. GPS'siz, az pil, kaba doğruluk.", monCell) {
                monCell = it; applyMonitors()
            }
            Text("Wi-Fi ve baz istasyonu için önce Yerlerim ekranında o yerdeyken \"Sinyalleri öğren\"e bas.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)

            Text("Evden çıkış alarmını çaldıran", fontWeight = FontWeight.SemiBold)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("ilk" to "İlk algılayan", "gps" to "GPS", "wifi" to "Wi-Fi", "baz" to "Baz istasyonu").forEach { (k, l) ->
                    FilterChip(exitMethod == k, { exitMethod = k; s.homeExitMethod = k }, { Text(l) })
                }
            }
            Text("Seçilmeyen yöntemler alarm çaldırmaz ama algıladıkları yine karşılaştırmaya kaydedilir.",
                style = MaterialTheme.typography.bodySmall)

            OutlinedTextField(ocid, { ocid = it; s.openCellIdKey = it },
                label = { Text("OpenCellID anahtarı (isteğe bağlı)") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                supportingText = { Text("Girilirse baz istasyonundan koordinat tahmini yapılır ve GPS'e göre hata ölçülür (opencellid.org).") })

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { nav.navigate("compare") }) { Text("Karşılaştırma") }
                OutlinedButton(onClick = { nav.navigate("places") }) { Text("Sinyalleri öğren") }
            }
        }
    }
}

@Composable
private fun MonitorRow(title: String, desc: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, fontWeight = FontWeight.SemiBold)
            Text(desc, style = MaterialTheme.typography.bodySmall)
        }
        Switch(checked, onChange)
    }
}
