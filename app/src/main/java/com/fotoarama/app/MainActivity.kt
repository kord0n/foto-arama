package com.fotoarama.app

import android.Manifest
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

private val Scheme = lightColorScheme(
    primary = Color(0xFF0B5D3B), onPrimary = Color.White,
    primaryContainer = Color(0xFFD3E8DC), onPrimaryContainer = Color(0xFF06301F),
    secondaryContainer = Color(0xFFD3E8DC), onSecondaryContainer = Color(0xFF06301F),
    background = Color(0xFFF7F6F2), surface = Color(0xFFF7F6F2), onSurface = Color(0xFF1B1B1B),
    surfaceVariant = Color(0xFFE6E3DC), onSurfaceVariant = Color(0xFF55534D),
    surfaceContainer = Color.White, surfaceContainerHigh = Color.White, surfaceContainerLow = Color.White,
)

sealed interface Screen {
    data object Pages : Screen
    /** pageId boşsa yeni sayfa kurulur. */
    data class Pick(val pageId: String?) : Screen
    data class Edit(val pageId: String) : Screen
}

class MainActivity : ComponentActivity() {
    private var resumes by mutableIntStateOf(0)
    override fun onResume() { super.onResume(); resumes++ }
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        enableEdgeToEdge()
        Store.load(this)
        setContent { MaterialTheme(Scheme) { Surface(Modifier.fillMaxSize()) { App(resumes) } } }
    }
}

private fun granted(c: Context, p: String) = c.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

@Composable
private fun App(resumes: Int) {
    val c = LocalContext.current
    var ok by remember { mutableStateOf(false) }
    var asked by remember { mutableStateOf(false) }
    LaunchedEffect(resumes) {
        ok = granted(c, Manifest.permission.READ_CONTACTS) && granted(c, Manifest.permission.CALL_PHONE)
    }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        ok = it.values.all { v -> v }; asked = true
    }
    if (!ok) {
        Column(Modifier.fillMaxSize().systemBarsPadding().padding(24.dp), Arrangement.Center) {
            Text("Rehber ve arama izni", fontSize = 28.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(12.dp))
            Text("Kişileri rehberden seçmek ve fotoğrafa dokununca aramak için iki izin gerekir. Uygulamanın internet erişimi yoktur, bilgiler telefonda kalır.")
            Spacer(Modifier.height(24.dp))
            Button({ ask.launch(arrayOf(Manifest.permission.READ_CONTACTS, Manifest.permission.CALL_PHONE)) },
                Modifier.fillMaxWidth().height(52.dp)) { Text("İzin ver") }
            if (asked) TextButton({
                c.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", c.packageName, null)))
            }, Modifier.fillMaxWidth()) { Text("İzin penceresi çıkmıyorsa ayarları aç") }
        }
        return
    }
    var screen by remember { mutableStateOf<Screen>(Screen.Pages) }
    var contacts by remember { mutableStateOf<List<Contact>?>(null) }
    LaunchedEffect(resumes) { contacts = withContext(Dispatchers.IO) { loadContacts(c) } }
    when (val s = screen) {
        Screen.Pages -> PagesScreen(resumes) { screen = it }
        is Screen.Pick -> key(s) { PickScreen(s.pageId, contacts) { screen = it } }
        is Screen.Edit -> EditScreen(s.pageId, contacts.orEmpty()) { screen = it }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Bar(title: String, back: (() -> Unit)? = null, actions: @Composable RowScope.() -> Unit = {}) =
    TopAppBar({ Text(title, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        navigationIcon = { back?.let { IconButton(it) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Geri") } } },
        actions = actions)

// ---------- Sayfalar ----------

private fun pin(c: Context, page: Page): Boolean {
    val m = AppWidgetManager.getInstance(c)
    if (!m.isRequestPinAppWidgetSupported) return false
    val cb = PendingIntent.getBroadcast(c, 0,
        Intent(c, PinnedReceiver::class.java).setData(Uri.parse("fotoarama:${page.id}")),
        PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    return m.requestPinAppWidget(ComponentName(c, PhotoWidget::class.java), null, cb)
}

@Composable
private fun PagesScreen(resumes: Int, go: (Screen) -> Unit) {
    val c = LocalContext.current
    val pages = Store.pages
    val placed = remember(resumes, Store.widgetTick, pages) { Store.placed(c) }
    val next = pages.firstOrNull { it.id !in placed && it.people.isNotEmpty() }
    var manual by remember { mutableStateOf(false) }
    Scaffold(topBar = { Bar("Sayfalar") }, bottomBar = {
        Column(Modifier.navigationBarsPadding().padding(16.dp), Arrangement.spacedBy(8.dp)) {
            if (next != null) Button({ if (!pin(c, next)) manual = true }, Modifier.fillMaxWidth().height(52.dp)) {
                Text("Ana ekrana ekle: ${next.title}", maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (next == null) Button({ go(Screen.Pick(null)) }, Modifier.fillMaxWidth().height(52.dp)) { Text("Yeni sayfa") }
            else OutlinedButton({ go(Screen.Pick(null)) }, Modifier.fillMaxWidth().height(52.dp)) { Text("Yeni sayfa") }
        }
    }) { pad ->
        LazyColumn(Modifier.fillMaxSize().padding(pad), contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (pages.isEmpty()) item {
                Text("Henüz sayfa yok. Yeni sayfa açın, ad verin ve rehberden en fazla 6 kişi işaretleyin.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            items(pages, key = { it.id }) { pg ->
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Color.White)
                    .clickable { go(Screen.Edit(pg.id)) }.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    MiniPage(pg)
                    Spacer(Modifier.width(16.dp))
                    Column(Modifier.weight(1f)) {
                        Text(pg.title, fontSize = 19.sp, fontWeight = FontWeight.Bold)
                        Text(pg.people.joinToString(", ") { it.label }.ifEmpty { "Kişi yok" }, maxLines = 2,
                            overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(if (pg.id in placed) "Ana ekranda" else "Ana ekranda değil", fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                            color = if (pg.id in placed) MaterialTheme.colorScheme.primary else Color(0xFF8A4B00))
                    }
                }
            }
            if (pages.isNotEmpty() && next == null) item {
                Text("Hepsi ana ekranda. Son adım: telefonun Ayarlar > Ana ekran bölümünden \"Ana ekran düzenini kilitle\" seçeneğini açın. Böylece basılı tutunca sayfalar bozulmaz.",
                    Modifier.padding(4.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
    if (manual) AlertDialog({ manual = false }, { TextButton({ manual = false }) { Text("Tamam") } },
        title = { Text("Elle ekleyin") },
        text = { Text("Ana ekranda boş yere basılı tutun, Widget'lar içinden Fotoğraflı Arama'yı seçin, sonra sayfayı işaretleyin.") })
}

@Composable
private fun MiniPage(pg: Page) {
    Column(Modifier.size(64.dp, 92.dp).clip(RoundedCornerShape(8.dp)).background(Color(pg.color)).padding(4.dp),
        Arrangement.spacedBy(3.dp)) {
        for (r in 0..2) Row(Modifier.weight(1f), Arrangement.spacedBy(3.dp)) {
            for (k in 0..1) Box(Modifier.weight(1f).fillMaxHeight()) {
                pg.people.getOrNull(r * 2 + k)?.let { Photo(it.photo, it.label, 12, Modifier.fillMaxSize().clip(RoundedCornerShape(4.dp))) }
            }
        }
    }
}

@Composable
private fun Photo(file: String?, label: String, letter: Int, modifier: Modifier) {
    val c = LocalContext.current
    val bmp by produceState<ImageBitmap?>(null, file) {
        value = withContext(Dispatchers.IO) { Store.bitmap(c, file, 360)?.asImageBitmap() }
    }
    Box(modifier.background(Color(0xFFE6E3DC)), Alignment.Center) {
        val b = bmp
        if (b != null) Image(b, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        else Text(label.take(1).uppercase(TR), fontSize = letter.sp, fontWeight = FontWeight.Bold)
    }
}

// ---------- Kişi seçme ----------

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PickScreen(pageId: String?, contacts: List<Contact>?, go: (Screen) -> Unit) {
    val c = LocalContext.current
    val scope = rememberCoroutineScope()
    val page = pageId?.let { id -> Store.pages.find { it.id == id } }
    val room = PAGE_SIZE - (page?.people?.size ?: 0)
    var title by remember { mutableStateOf("") }
    var query by remember { mutableStateOf("") }
    var onlyPhoto by remember { mutableStateOf(false) }
    var onlyStar by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    val chosen = remember { mutableStateListOf<Contact>() }
    val where = remember(Store.pages) {
        Store.pages.flatMap { pg -> pg.people.map { it.contactKey to pg.title } }.groupBy({ it.first }, { it.second })
    }
    val back = { go(if (page == null) Screen.Pages else Screen.Edit(page.id)) }
    BackHandler { back() }

    fun save(another: Boolean) {
        busy = true
        scope.launch {
            val people = withContext(Dispatchers.IO) { toPeople(c, chosen.toList(), page?.people.orEmpty()) }
            if (page != null) { Store.update(c, page.copy(people = page.people + people)); go(Screen.Edit(page.id)) }
            else {
                Store.save(c, Store.pages + Page(title = title.trim(), color = Store.nextColor(), people = people))
                if (another) { title = ""; query = ""; chosen.clear(); busy = false } else go(Screen.Pages)
            }
        }
    }

    Scaffold(topBar = { Bar(if (page == null) "Yeni sayfa" else "${page.title}: kişi ekle", back) }, bottomBar = {
        Column(Modifier.background(Color.White).imePadding().navigationBarsPadding().padding(16.dp), Arrangement.spacedBy(8.dp)) {
            val ready = chosen.isNotEmpty() && !busy && (page != null || title.isNotBlank())
            Text(when {
                page == null && title.isBlank() && chosen.isNotEmpty() -> "Kaydetmek için sayfaya ad verin"
                chosen.isEmpty() -> "Sırayla dokunun, en fazla $room kişi"
                else -> "${chosen.size} / $room: " + chosen.joinToString(", ") { it.given ?: it.name }
            }, maxLines = 2, overflow = TextOverflow.Ellipsis, fontSize = 14.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (page == null) OutlinedButton({ save(true) }, Modifier.weight(1f).height(52.dp), enabled = ready) { Text("Kaydet, sıradaki") }
                Button({ save(false) }, Modifier.weight(1f).height(52.dp), enabled = ready) { Text(if (page == null) "Kaydet, bitir" else "Ekle") }
            }
        }
    }) { pad ->
        Column(Modifier.fillMaxSize().padding(pad)) {
            Column(Modifier.padding(horizontal = 16.dp)) {
                if (page == null) {
                    OutlinedTextField(title, { title = it.take(30) }, Modifier.fillMaxWidth(), singleLine = true,
                        label = { Text("Sayfa adı") }, placeholder = { Text("Örneğin Mehmet'in ailesi") })
                    val ideas = listOf("En sık arananlar", "Kardeşler", "Akrabalar").filter { i -> Store.pages.none { it.title == i } }
                    if (title.isBlank() && ideas.isNotEmpty()) Row(Modifier.horizontalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) {
                        ideas.forEach { SuggestionChip({ title = it }, { Text(it) }) }
                    }
                }
                OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Rehberde ara") })
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(onlyPhoto, { onlyPhoto = !onlyPhoto }, { Text("Fotoğraflı") })
                    FilterChip(onlyStar, { onlyStar = !onlyStar }, { Text("Favori") })
                }
            }
            if (contacts == null) { Box(Modifier.fillMaxSize(), Alignment.Center) { CircularProgressIndicator() }; return@Column }
            val q = fold(query.trim())
            val here = page?.people?.map { it.contactKey }?.toSet().orEmpty()
            val list = remember(contacts, q, onlyPhoto, onlyStar, here) {
                contacts.filter { ct -> ct.key !in here && (!onlyPhoto || ct.photo != null) && (!onlyStar || ct.starred) &&
                    (q.isEmpty() || fold(ct.name).contains(q) || ct.numbers.any { it.filter(Char::isDigit).contains(q) }) }
            }
            LazyColumn(Modifier.fillMaxSize()) {
                if (list.isEmpty()) item { Text("Eşleşen kişi yok.", Modifier.padding(16.dp)) }
                items(list, key = { it.key }) { ct ->
                    val n = chosen.indexOfFirst { it.key == ct.key }
                    Row(Modifier.fillMaxWidth().clickable(enabled = n >= 0 || chosen.size < room) {
                        if (n >= 0) chosen.removeAt(n) else { chosen.add(ct); query = "" }
                    }.background(if (n >= 0) MaterialTheme.colorScheme.primaryContainer else Color.Transparent)
                        .padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Thumb(ct)
                        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                            Text(ct.name, fontSize = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(where[ct.key]?.joinToString(", ") ?: ct.numbers.first(), fontSize = 13.sp, maxLines = 1,
                                overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (n >= 0) Box(Modifier.size(30.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primary), Alignment.Center) {
                            Text("${n + 1}", color = Color.White, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Thumb(ct: Contact) {
    val c = LocalContext.current
    val bmp by produceState<ImageBitmap?>(null, ct.thumb) {
        value = ct.thumb?.let { u -> withContext(Dispatchers.IO) {
            runCatching { c.contentResolver.openInputStream(u)?.use(android.graphics.BitmapFactory::decodeStream)?.asImageBitmap() }.getOrNull()
        } }
    }
    Box(Modifier.size(48.dp).clip(CircleShape).background(Color(0xFFE6E3DC)), Alignment.Center) {
        val b = bmp
        if (b != null) Image(b, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        else Text(ct.name.take(1).uppercase(TR), fontWeight = FontWeight.Bold)
    }
}

// ---------- Sayfa düzenleme ----------

@Composable
private fun EditScreen(pageId: String, contacts: List<Contact>, go: (Screen) -> Unit) {
    val c = LocalContext.current
    val page = Store.pages.find { it.id == pageId }
    BackHandler { go(Screen.Pages) }
    if (page == null) { LaunchedEffect(Unit) { go(Screen.Pages) }; return }
    var title by remember { mutableStateOf(page.title) }
    var openId by remember { mutableStateOf<String?>(null) }
    var askDelete by remember { mutableStateOf(false) }
    Scaffold(topBar = { Bar("Sayfayı düzenle", { go(Screen.Pages) }) { TextButton({ askDelete = true }) { Text("Sil", color = Color(0xFF8E1B1B)) } } }) { pad ->
        Column(Modifier.fillMaxSize().padding(pad).imePadding().verticalScroll(rememberScrollState()).padding(16.dp),
            Arrangement.spacedBy(14.dp)) {
            OutlinedTextField(title, {
                title = it.take(30)
                if (title.isNotBlank()) Store.pages.find { p -> p.id == pageId }?.let { p -> Store.update(c, p.copy(title = title.trim())) }
            }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Sayfa adı") })
            Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
                PAGE_COLORS.forEachIndexed { i, col ->
                    Box(Modifier.size(38.dp).clip(CircleShape).background(Color(col))
                        .semantics { contentDescription = "Renk ${i + 1}" }
                        .clickable { Store.update(c, page.copy(color = col)) }, Alignment.Center) {
                        if (page.color == col) Icon(Icons.Filled.Check, "Seçili", tint = Color.White)
                    }
                }
            }
            Text("Sırayı değiştirmek için basılı tutup sürükleyin. Ad, numara veya fotoğraf için dokunun.",
                fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            DragGrid(page, onOpen = { openId = it }) { Store.update(c, page.copy(people = it)) }
            if (page.people.size < PAGE_SIZE) Button({ go(Screen.Pick(pageId)) }, Modifier.fillMaxWidth().height(52.dp)) { Text("Kişi ekle") }
        }
    }
    page.people.find { it.id == openId }?.let { p ->
        PersonDialog(p, contacts.find { it.key == p.contactKey }, onClose = { openId = null },
            onSave = { new -> Store.update(c, page.copy(people = page.people.map { if (it.id == new.id) new else it })); openId = null },
            onRemove = { Store.update(c, page.copy(people = page.people.filter { it.id != p.id })); openId = null })
    }
    if (askDelete) AlertDialog({ askDelete = false },
        confirmButton = { TextButton({ Store.save(c, Store.pages.filter { it.id != pageId }); go(Screen.Pages) }) { Text("Sil") } },
        dismissButton = { TextButton({ askDelete = false }) { Text("Vazgeç") } },
        title = { Text("\"${page.title}\" silinsin mi?") },
        text = { Text("Rehberdeki kişiler silinmez. Ana ekrandaki sayfayı ayrıca kaldırmanız gerekir.") })
}

@Composable
private fun DragGrid(page: Page, onOpen: (String) -> Unit, onOrder: (List<Person>) -> Unit) {
    var order by remember(page.people) { mutableStateOf(page.people) }
    var dragId by remember { mutableStateOf<String?>(null) }
    var dx by remember { mutableFloatStateOf(0f) }
    var dy by remember { mutableFloatStateOf(0f) }
    val save by rememberUpdatedState(onOrder)
    BoxWithConstraints(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(Color(page.color)).padding(6.dp)) {
        val d = LocalDensity.current
        val cw = maxWidth / 2; val ch = cw * 1.05f
        val cwPx = with(d) { cw.toPx() }; val chPx = with(d) { ch.toPx() }
        Spacer(Modifier.height(ch * maxOf(1, (order.size + 1) / 2)))
        order.forEachIndexed { i, p ->
            key(p.id) {
                val drag = dragId == p.id
                val x = if (drag) dx else (i % 2) * cwPx
                val y = if (drag) dy else (i / 2) * chPx
                Column(Modifier.zIndex(if (drag) 1f else 0f).offset { IntOffset(x.roundToInt(), y.roundToInt()) }
                    .size(cw, ch).padding(6.dp).clip(RoundedCornerShape(16.dp)).background(Color.White)
                    .then(if (drag) Modifier.border(3.dp, Color.White, RoundedCornerShape(16.dp)) else Modifier)
                    .pointerInput(p.id) {
                        detectDragGesturesAfterLongPress(
                            onDragStart = {
                                val at = order.indexOfFirst { it.id == p.id }
                                dx = (at % 2) * cwPx; dy = (at / 2) * chPx; dragId = p.id
                            },
                            onDragEnd = { dragId = null; save(order) },
                            onDragCancel = { dragId = null; save(order) },
                        ) { ch0, a ->
                            ch0.consume(); dx += a.x; dy += a.y
                            val col = (dx / cwPx).roundToInt().coerceIn(0, 1)
                            val row = (dy / chPx).roundToInt().coerceIn(0, 2)
                            val to = (row * 2 + col).coerceAtMost(order.lastIndex)
                            val from = order.indexOfFirst { it.id == p.id }
                            if (from >= 0 && to != from) order = order.toMutableList().apply { add(to, removeAt(from)) }
                        }
                    }.clickable { onOpen(p.id) }) {
                    Photo(p.photo, p.label, 56, Modifier.weight(1f).fillMaxWidth())
                    Text(p.label.uppercase(TR), Modifier.fillMaxWidth().padding(6.dp), fontWeight = FontWeight.Bold, fontSize = 18.sp,
                        maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                }
            }
        }
    }
}

@Composable
private fun PersonDialog(p: Person, contact: Contact?, onClose: () -> Unit, onSave: (Person) -> Unit, onRemove: () -> Unit) {
    val c = LocalContext.current
    val scope = rememberCoroutineScope()
    var label by remember { mutableStateOf(p.label) }
    var number by remember { mutableStateOf(p.number) }
    var photo by remember { mutableStateOf(p.photo) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { u ->
        if (u != null) scope.launch { withContext(Dispatchers.IO) { Store.importPhoto(c, u) }?.let { photo = it } }
    }
    AlertDialog(onClose,
        confirmButton = { TextButton({ onSave(p.copy(label = label.trim(), number = number, photo = photo)) }, enabled = label.isNotBlank()) { Text("Kaydet") } },
        dismissButton = { TextButton(onRemove) { Text("Sayfadan çıkar", color = Color(0xFF8E1B1B)) } },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Photo(photo, label, 32, Modifier.size(84.dp).clip(RoundedCornerShape(12.dp)))
                    Column(Modifier.padding(start = 8.dp)) {
                        TextButton({ pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }) { Text("Galeriden seç") }
                        contact?.photo?.let { u ->
                            TextButton({ scope.launch { withContext(Dispatchers.IO) { Store.importPhoto(c, u) }?.let { photo = it } } }) { Text("Rehberdekini al") }
                        }
                    }
                }
                OutlinedTextField(label, { label = it.take(24) }, singleLine = true, label = { Text("Görünen ad") })
                (listOf(p.number) + contact?.numbers.orEmpty()).distinct().forEach { n ->
                    Row(Modifier.fillMaxWidth().clickable { number = n }, verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(number == n, { number = n }); Text(n)
                    }
                }
            }
        })
}

// ---------- Widget'ı elle ekleyenler için sayfa seçimi ----------

class PickPageActivity : ComponentActivity() {
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        enableEdgeToEdge()
        Store.load(this)
        val id = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
        val result = Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
        setResult(RESULT_CANCELED, result)
        if (id == AppWidgetManager.INVALID_APPWIDGET_ID) { finish(); return }
        setContent {
            MaterialTheme(Scheme) {
                Scaffold(topBar = { Bar("Hangi sayfa gösterilsin?") }) { pad ->
                    LazyColumn(Modifier.fillMaxSize().padding(pad), contentPadding = PaddingValues(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        if (Store.pages.isEmpty()) item { Text("Önce Fotoğraflı Arama uygulamasını açıp bir sayfa oluşturun.") }
                        items(Store.pages, key = { it.id }) { pg ->
                            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Color.White).clickable {
                                Store.assign(this@PickPageActivity, id, pg.id)
                                AppWidgetManager.getInstance(this@PickPageActivity)
                                    .updateAppWidget(id, PhotoWidget.build(this@PickPageActivity, id))
                                setResult(RESULT_OK, result); finish()
                            }.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                MiniPage(pg); Spacer(Modifier.width(16.dp))
                                Text(pg.title, fontSize = 19.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }
        }
    }
}
