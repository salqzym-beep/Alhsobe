package com.mokh.mikrotikmanager

import android.app.Activity
import android.net.VpnService
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import java.security.SecureRandom

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                MaterialTheme(colorScheme = darkColorScheme()) { Surface(Modifier.fillMaxSize()) { App() } }
            }
        }
    }
}

@Composable
fun Field(label: String, value: String, onChange: (String) -> Unit, lines: Int = 1) =
    OutlinedTextField(value, onChange, Modifier.fillMaxWidth(), label = { Text(label) }, singleLine = lines == 1, minLines = lines)

@Composable
fun App() {
    val context = LocalContext.current
    val store = remember { Store(context) }
    val scope = rememberCoroutineScope()
    var tab by remember { mutableIntStateOf(0) }
    var host by remember { mutableStateOf(store.get("host", "192.168.88.1")) }
    var port by remember { mutableStateOf(store.get("port", "8728")) }
    var user by remember { mutableStateOf(store.get("user", "admin")) }
    var pass by remember { mutableStateOf(store.get("pass")) }
    var wg by remember { mutableStateOf(store.get("wg")) }
    var remote by remember { mutableStateOf(Remote.isUp(context)) }
    var message by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var rows by remember { mutableStateOf(listOf<Map<String, String>>()) }
    var confirm by remember { mutableStateOf<Pair<String, () -> Unit>?>(null) }
    var profile by remember { mutableStateOf("default") }
    var count by remember { mutableStateOf("24") }
    var uptime by remember { mutableStateOf("") }
    var megabytes by remember { mutableStateOf("") }
    var cards by remember { mutableStateOf(listOf<String>()) }

    fun task(block: suspend () -> Unit) {
        if (busy) return
        busy = true; message = ""
        scope.launch {
            try { block() } catch (e: Exception) { message = "تعذر التنفيذ: ${e.message ?: e.javaClass.simpleName}" }
            busy = false
        }
    }
    suspend fun <T> router(block: (Api) -> T): T = withContext(Dispatchers.IO) {
        Api(host.trim(), port.trim().toInt()).use {
            it.run("/login", "=name=$user", "=password=$pass")
            block(it)
        }
    }
    val paths = mapOf(1 to "/system/resource", 2 to "/ip/hotspot/active", 3 to "/ip/hotspot/user")
    fun load(t: Int) { paths[t]?.let { p -> task { rows = router { it.run("$p/print") } } } }
    fun act(vararg words: String) = task {
        router { it.run(*words) }
        rows = router { it.run("${paths[tab]}/print") }
    }

    fun tunnel(up: Boolean) = task {
        withContext(Dispatchers.IO) { Remote.set(context, wg, up) }
        remote = up
        message = if (up) "تم تشغيل النفق. اضغط «اختبار الاتصال» للتأكد من الوصول للراوتر" else "تم إيقاف النفق"
    }
    val vpnPermission = rememberLauncherForActivityResult(StartActivityForResult()) {
        if (it.resultCode == Activity.RESULT_OK) tunnel(true) else message = "لازم توافق على إذن VPN"
    }
    val openConfig = rememberLauncherForActivityResult(OpenDocument()) { uri ->
        if (uri != null) task {
            wg = context.contentResolver.openInputStream(uri)!!.bufferedReader().use { it.readText() }
            store.put("wg", wg)
        }
    }
    val savePdf = rememberLauncherForActivityResult(CreateDocument("application/pdf")) { uri ->
        if (uri != null) task {
            context.contentResolver.openOutputStream(uri)!!.use { writePdf(cards, profile, it) }
            message = "تم حفظ ملف PDF"
        }
    }

    Scaffold(bottomBar = {
        NavigationBar {
            listOf("الاتصال", "الحالة", "المتصلين", "المشتركين", "الكروت").forEachIndexed { i, name ->
                NavigationBarItem(selected = tab == i, enabled = !busy,
                    onClick = { tab = i; rows = emptyList(); message = ""; load(i) },
                    icon = {}, label = { Text(name) })
            }
        }
    }) { padding ->
        Column(Modifier.padding(padding).padding(16.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (message.isNotEmpty()) Text(message)
            when (tab) {
                0 -> {
                    Field("عنوان الراوتر", host, { host = it })
                    Field("منفذ API", port, { port = it })
                    Field("اسم المستخدم", user, { user = it })
                    OutlinedTextField(pass, { pass = it }, Modifier.fillMaxWidth(), label = { Text("كلمة المرور") },
                        visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation())
                    Button(enabled = !busy, onClick = { task {
                        val id = router { it.run("/system/identity/print") }
                        listOf("host" to host, "port" to port, "user" to user, "pass" to pass).forEach { store.put(it.first, it.second) }
                        message = "متصل بـ ${id.firstOrNull()?.get("name")} وتم حفظ البيانات"
                    } }) { Text("اختبار الاتصال وحفظ") }
                    HorizontalDivider()
                    Text("الاتصال عن بعد (Back To Home): ${if (remote) "مفعّل" else "متوقف"}")
                    OutlinedButton(onClick = { openConfig.launch(arrayOf("*/*")) }) { Text("استيراد ملف الإعداد") }
                    Field("أو الصق إعداد WireGuard هنا", wg, { wg = it; store.put("wg", it) }, 4)
                    Button(enabled = !busy && wg.isNotBlank(), onClick = {
                        if (remote) tunnel(false) else {
                            val ask = VpnService.prepare(context)
                            if (ask != null) vpnPermission.launch(ask) else tunnel(true)
                        }
                    }) { Text(if (remote) "إيقاف الاتصال عن بعد" else "تشغيل الاتصال عن بعد") }
                }
                4 -> {
                    Field("البروفايل", profile, { profile = it })
                    Field("العدد (1-500)", count, { count = it })
                    Field("مدة الكرت مثل 1h أو 1d (اختياري)", uptime, { uptime = it })
                    Field("حد البيانات بالميجا (اختياري)", megabytes, { megabytes = it })
                    Button(enabled = !busy, onClick = { task {
                        val n = count.toIntOrNull()?.takeIf { it in 1..500 } ?: error("العدد غير صحيح")
                        val mb = if (megabytes.isBlank()) null else megabytes.toLongOrNull() ?: error("حد البيانات غير صحيح")
                        val made = mutableListOf<String>()
                        cards = emptyList()
                        try {
                            router { api ->
                                val random = SecureRandom()
                                repeat(n) {
                                    val code = (10_000_000 + random.nextInt(90_000_000)).toString()
                                    val words = mutableListOf("/ip/hotspot/user/add", "=name=$code", "=password=$code",
                                        "=profile=$profile", "=comment=mm-app")
                                    if (uptime.isNotBlank()) words += "=limit-uptime=${uptime.trim()}"
                                    if (mb != null) words += "=limit-bytes-total=${mb * 1048576}"
                                    api.run(*words.toTypedArray())
                                    made += code
                                }
                            }
                        } finally { cards = made.toList() }
                        message = "تم إنشاء ${made.size} كرت"
                    } }) { Text("إنشاء الكروت") }
                    if (cards.isNotEmpty()) Button(onClick = { savePdf.launch("cards.pdf") }) { Text("حفظ PDF (${cards.size})") }
                }
                else -> {
                    OutlinedButton(enabled = !busy, onClick = { load(tab) }) { Text("تحديث") }
                    rows.forEach { r ->
                        val id = r[".id"].orEmpty()
                        Card(Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(14.dp)) {
                                when (tab) {
                                    1 -> {
                                        Text("${r["board-name"]} - RouterOS ${r["version"]}")
                                        Text("المعالج: ${r["cpu-load"]}%\nمدة التشغيل: ${r["uptime"]}\nالذاكرة الفارغة: ${(r["free-memory"]?.toLongOrNull() ?: 0) / 1048576} MB")
                                        TextButton(onClick = { confirm = "إعادة تشغيل الراوتر؟" to { task { router { it.run("/system/reboot") }; message = "جاري إعادة التشغيل" } } }) { Text("إعادة تشغيل الراوتر") }
                                    }
                                    2 -> {
                                        Text("${r["user"]} - ${r["address"]} - ${r["uptime"]}")
                                        TextButton(onClick = { confirm = "فصل ${r["user"]}؟" to { act("/ip/hotspot/active/remove", "=.id=$id") } }) { Text("فصل") }
                                    }
                                    else -> {
                                        val off = r["disabled"] == "true"
                                        Text("${r["name"]} - ${r["profile"] ?: ""}${if (off) " (موقوف)" else ""}")
                                        Row {
                                            TextButton(onClick = { act("/ip/hotspot/user/set", "=.id=$id", "=disabled=${if (off) "no" else "yes"}") }) { Text(if (off) "تفعيل" else "إيقاف") }
                                            TextButton(onClick = { confirm = "حذف ${r["name"]}؟" to { act("/ip/hotspot/user/remove", "=.id=$id") } }) { Text("حذف") }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    confirm?.let { (title, action) ->
        AlertDialog(onDismissRequest = { confirm = null }, title = { Text(title) },
            confirmButton = { Button(onClick = { confirm = null; action() }) { Text("نعم") } },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("إلغاء") } })
    }
}
