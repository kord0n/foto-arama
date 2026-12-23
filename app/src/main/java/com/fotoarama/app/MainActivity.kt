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
import android.text.format.DateUtils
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
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

private val Light = lightColorScheme(primary = Color(0xFF0B62D6), onPrimary = Color.White, primaryContainer = Color(0xFFE1ECFB),
    onPrimaryContainer = Color(0xFF0B62D6), background = Color(0xFFF1F1F4), surface = Color(0xFFF1F1F4), onSurface = Color(0xFF111113),
    onBackground = Color(0xFF111113), onSurfaceVariant = Color(0xFF66666C), surfaceContainerLowest = Color.White,
    surfaceContainerHigh = Color.White, surfaceContainerHighest = Color(0xFFE0E0E6), outlineVariant = Color(0xFFE6E6EA), error = Color(0xFFB3261E))
private val Dark = darkColorScheme(primary = Color(0xFF7DB0FF), onPrimary = Color(0xFF06264F), primaryContainer = Color(0xFF1D3557),
    onPrimaryContainer = Color(0xFFB9D4FF), background = Color(0xFF010102), surface = Color(0xFF010102), onSurface = Color(0xFFF3F3F5),
    onBackground = Color(0xFFF3F3F5), onSurfaceVariant = Color(0xFFA5A5AC), surfaceContainerLowest = Color(0xFF1B1B1E),
    surfaceContainerHigh = Color(0xFF252528), surfaceContainerHighest = Color(0xFF38383D), outlineVariant = Color(0xFF333338), error = Color(0xFFFF8A80))

@Composable private fun Theme(content: @Composable () -> Unit) =
    MaterialTheme(if (isSystemInDarkTheme()) Dark else Light) { Surface(Modifier.fillMaxSize(), content = content) }

sealed interface Screen {
    data object Pages : Screen
    data object Add : Screen
    data object Web : Screen
    /** pageId boşsa yeni sayfa kurulur. */
    data class Pick(val pageId: String?) : Screen
    data class Edit(val pageId: String) : Screen
}

class MainActivity : ComponentActivity() {
    private var resumes by mutableIntStateOf(0)
    override fun onResume() { super.onResume(); visible = true; resumes++ }
    override fun onPause() { visible = false; super.onPause() }
    companion object { @Volatile var visible = false; private set }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        Store.load(this)
        setContent { Theme { App(resumes) } }
    }
}

private fun granted(c: Context, p: String) = c.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

@Composable
private fun App(resumes: Int) {
    val c = LocalContext.current
    var ok by remember { mutableStateOf(granted(c, Manifest.permission.READ_CONTACTS) && granted(c, Manifest.permission.CALL_PHONE)) }
    var asked by remember { mutableStateOf(false) }
    LaunchedEffect(resumes) {
        ok = granted(c, Manifest.permission.READ_CONTACTS) && granted(c, Manifest.permission.CALL_PHONE)
    }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        ok = it.values.all { v -> v }; asked = true
    }
    if (!ok) {
        Column(Modifier.fillMaxSize().systemBarsPadding().verticalScroll(rememberScrollState()).padding(24.dp)) {
            BigTitle("Fotoğraflı Arama")
            Text("Rehberdeki kişileri göstermek ve fotoğrafa dokununca aramak için iki izin gerekir. Web yönetimini açmadığınız sürece bilgiler telefonda kalır.", fontSize = 17.sp)
            Spacer(Modifier.height(28.dp))
            Pill("İzin ver", Modifier.fillMaxWidth()) { ask.launch(arrayOf(Manifest.permission.READ_CONTACTS, Manifest.permission.CALL_PHONE)) }
            if (asked) TextButton({
                c.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", c.packageName, null)))
            }, Modifier.fillMaxWidth()) { Text("İzin penceresi çıkmıyorsa ayarları aç") }
        }
        return
    }
    // Rehbere yazma izni yalnızca web yönetimi açıkken istenir.
    val scope = rememberCoroutineScope()
    var askedWrite by remember { mutableStateOf(false) }
    val askWrite = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { scope.launch(Dispatchers.IO) { Cloud.tick(c) } }
    LaunchedEffect(resumes, Cloud.tick) {
        if (!askedWrite && Cloud.linked(c) && !Cloud.canWrite(c)) { askedWrite = true; askWrite.launch(Manifest.permission.WRITE_CONTACTS) }
    }
    LaunchedEffect(resumes) { withContext(Dispatchers.IO) { Updater.check(c, false) } }
    var screen by remember { mutableStateOf<Screen>(Screen.Pages) }
    var book by remember { mutableStateOf<Book?>(null) }
    LaunchedEffect(resumes, ok) {
        withContext(Dispatchers.IO) { Store.sync(c); book = runCatching { loadBook(c) }.getOrNull(); SyncJob.watch(c); Cloud.tick(c) }
    }
    when (val s = screen) {
        Screen.Pages -> PagesScreen(resumes) { screen = it }
        Screen.Web -> WebScreen { screen = it }
        Screen.Add -> AddScreen(book) { screen = it }
        is Screen.Pick -> key(s) { PickScreen(s.pageId, book?.contacts) { screen = it } }
        is Screen.Edit -> EditScreen(s.pageId, book) { screen = it }
    }
}

// ---------- One UI parçaları ----------

@Composable private fun BigTitle(t: String) =
    Text(t, Modifier.fillMaxWidth().padding(top = 44.dp, bottom = 32.dp), fontSize = 32.sp, lineHeight = 38.sp, textAlign = TextAlign.Center)

@Composable private fun Bar(title: String, back: () -> Unit, action: @Composable () -> Unit = {}) =
    Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(back) { Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, "Geri", Modifier.size(30.dp)) }
        Text(title, Modifier.weight(1f), fontSize = 21.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        action()
    }

@Composable private fun Group(content: @Composable ColumnScope.() -> Unit) =
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(26.dp)).background(MaterialTheme.colorScheme.surfaceContainerLowest), content = content)

@Composable private fun Head(t: String) =
    Text(t, Modifier.padding(start = 20.dp, top = 20.dp, bottom = 8.dp), fontSize = 14.sp, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onSurfaceVariant)

@Composable private fun Note(t: String) =
    Text(t, Modifier.padding(horizontal = 20.dp, vertical = 14.dp), fontSize = 14.sp, lineHeight = 20.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)

@Composable private fun Pill(t: String, m: Modifier = Modifier, on: Boolean = true, plain: Boolean = false, click: () -> Unit) =
    Button(click, m.heightIn(min = 52.dp), on, CircleShape,
        if (plain) ButtonDefaults.buttonColors(MaterialTheme.colorScheme.surfaceContainerHighest, MaterialTheme.colorScheme.onSurface) else ButtonDefaults.buttonColors()) {
        Text(t, fontSize = 17.sp, fontWeight = FontWeight.Medium, textAlign = TextAlign.Center)
    }

@Composable private fun Item(title: String, sub: String? = null, last: Boolean = false, lead: (@Composable () -> Unit)? = null,
                             tail: (@Composable () -> Unit)? = null, click: (() -> Unit)? = null) {
    Row(Modifier.fillMaxWidth().then(if (click != null) Modifier.clickable(onClick = click) else Modifier).padding(horizontal = 20.dp),
        verticalAlignment = Alignment.CenterVertically) {
        if (lead != null) { lead(); Spacer(Modifier.width(16.dp)) }
        Column(Modifier.weight(1f)) {
            Row(Modifier.heightIn(min = 70.dp).padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(title, fontSize = 18.sp, lineHeight = 23.sp)
                    if (sub != null) Text(sub, fontSize = 14.sp, lineHeight = 19.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (tail != null) { Spacer(Modifier.width(12.dp)); tail() }
            }
            if (!last) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        }
    }
}

@Composable private fun Chevron() = Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)

@Composable private fun Photo(p: Person, side: Dp, modifier: Modifier = Modifier) {
    val c = LocalContext.current
    val bmp by produceState<ImageBitmap?>(null, p.photo, p.label) {
        value = withContext(Dispatchers.IO) { iconBitmap(Store.square(c, p.photo, 360), p.label, 360).asImageBitmap() }
    }
    Box(modifier.size(side)) { bmp?.let { Image(it, null, Modifier.fillMaxSize()) } }
}

@Composable private fun Stack(people: List<Person>) = Column(Modifier.size(52.dp), Arrangement.spacedBy(2.dp)) {
    for (r in 0..1) Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        for (k in 0..1) people.getOrNull(r * 2 + k)?.let { Photo(it, 25.dp) } ?: Spacer(Modifier.size(25.dp))
    }
}

// ---------- Sayfalar ----------

private fun pin(c: Context, slot: String): Boolean {
    val m = AppWidgetManager.getInstance(c)
    if (!m.isRequestPinAppWidgetSupported) return false
    val cb = PendingIntent.getBroadcast(c, 0, Intent(c, PinnedReceiver::class.java).setData(Uri.parse("fotoarama:$slot")),
        PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    return m.requestPinAppWidget(ComponentName(c, PhotoWidget::class.java), null, cb)
}

@Composable
private fun PagesScreen(resumes: Int, go: (Screen) -> Unit) {
    val c = LocalContext.current
    val scope = rememberCoroutineScope()
    val pages = Store.pages
    val placed = remember(resumes, Store.widgetTick, pages) { Store.placed(c) }
    var manual by remember { mutableStateOf(false) }
    val linked = remember(Cloud.tick, resumes) { Cloud.linked(c) }
    var webNote by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().systemBarsPadding().verticalScroll(rememberScrollState()).padding(horizontal = 12.dp)) {
        BigTitle("Fotoğraflı Arama")
        Group {
            Item("Rehberle eşitle", if (Store.lastSync == 0L) "Henüz eşitlenmedi" else "Son eşitleme " +
                DateUtils.formatDateTime(c, Store.lastSync, DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_MONTH), false,
                { Box(Modifier.size(52.dp), Alignment.Center) { Icon(Icons.Filled.Refresh, null, tint = MaterialTheme.colorScheme.primary) } }) {
                scope.launch(Dispatchers.IO) { Cloud.tick(c) }
            }
            Item("Web'den yönetim", if (linked) Cloud.status(c) else "Kapalı", true, { Spacer(Modifier.size(52.dp)) }, { Chevron() }) { go(Screen.Web) }
        }
        Head("Sayfalar")
        Group {
            pages.forEach { pg ->
                val missing = (0 until pg.parts).firstOrNull { pg.slot(it) !in placed }
                Item(pg.title, last = linked && pg == pages.last(), sub = "${pg.people.size} kişi, " + when {
                    missing == null -> "ana ekranda"
                    missing == 0 -> "ana ekranda değil"
                    else -> "${missing + 1}. bölümü ana ekranda değil"
                }, lead = { Stack(pg.people) }, tail = {
                    if (missing != null && pg.people.isNotEmpty()) Button({ if (!pin(c, pg.slot(missing))) manual = true },
                        colors = ButtonDefaults.buttonColors(MaterialTheme.colorScheme.primaryContainer, MaterialTheme.colorScheme.onPrimaryContainer)) { Text("Ekle") }
                    else Chevron()
                }) { if (linked) webNote = true else go(Screen.Edit(pg.id)) }
            }
            if (linked && pages.isEmpty()) Note("Sayfaları web panelinden oluşturun.")
            if (!linked) Item("Sayfa ekle", last = true, lead = { Box(Modifier.size(52.dp), Alignment.Center) { Icon(Icons.Filled.Add, null, tint = MaterialTheme.colorScheme.primary) } }) { go(Screen.Add) }
        }
        Head("Uygulama")
        UpdateGroup(resumes)
        Note("Rehberde ad, numara veya fotoğraf değişince ana ekran da kendiliğinden yenilenir." +
            if (placed.isNotEmpty()) "\n\nSayfalar bozulmasın diye telefonun Ayarlar > Ana ekran bölümünden \"Ana ekran düzenini kilitle\" seçeneğini açın." else "")
    }
    if (webNote) AlertDialog({ webNote = false }, { TextButton({ webNote = false }) { Text("Tamam") } },
        title = { Text("Webden yönetiliyor") }, text = { Text("Sayfaları web panelinden düzenleyin. Telefonda düzenlemek için önce web yönetimini kapatın.") })
    if (manual) AlertDialog({ manual = false }, { TextButton({ manual = false }) { Text("Tamam") } },
        title = { Text("Elle ekleyin") },
        text = { Text("Ana ekranda boş yere basılı tutun, Widget'lar içinden Fotoğraflı Arama'yı seçin, sonra sayfayı işaretleyin.") })
}

@Composable
private fun UpdateGroup(resumes: Int) {
    val c = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var ask by remember { mutableStateOf(false) }
    val new = remember(Updater.tick) { Updater.available(c) }
    val auto = remember(Updater.tick) { Updater.auto(c) }
    val msg = remember(Updater.tick) { Updater.message(c) }
    val allowed = remember(resumes, Updater.tick) { Updater.allowed(c) }
    fun run(f: () -> Unit) { if (!busy) { busy = true; scope.launch { withContext(Dispatchers.IO) { f() }; busy = false } } }
    fun update() { if (allowed) run { Updater.install(c) } else ask = true }
    Group {
        Item(if (new != null) "Yeni sürüm: $new" else "Güncellemeyi denetle",
            msg ?: if (busy) "Denetleniyor" else "Kurulu sürüm ${BuildConfig.VERSION_NAME}" + if (new == null) ", güncel" else "",
            tail = if (new == null) null else ({ Button({ update() }, enabled = !busy) { Text("Güncelle") } })) { if (new != null) update() else run { Updater.check(c, true) } }
        Item("Kendiliğinden güncelle", if (auto && !allowed) "Açmak için bir kez izin verin" else "Telefon şarjdayken kurulur", true,
            tail = { Switch(auto && allowed, null) }) { if (!allowed) { Updater.setAuto(c, true); ask = true } else Updater.setAuto(c, !auto) }
    }
    if (ask) AlertDialog({ ask = false }, { TextButton({ ask = false
        c.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.fromParts("package", c.packageName, null)))
    }) { Text("Ayarları aç") } }, dismissButton = { TextButton({ ask = false }) { Text("Vazgeç") } }, title = { Text("Bir kez izin gerekiyor") },
        text = { Text("Açılacak ekranda Fotoğraflı Arama için yükleme iznini açıp geri dönün. Uygulama yalnızca kendi yeni sürümlerini kurar.") })
}

@Composable
private fun AddScreen(book: Book?, go: (Screen) -> Unit) {
    val c = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    BackHandler { go(Screen.Pages) }
    val groups = book?.groups.orEmpty().filter { g -> Store.pages.none { it.group == g.title } }
    Column(Modifier.fillMaxSize().systemBarsPadding()) {
        Bar("Sayfa ekle", { go(Screen.Pages) })
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 12.dp)) {
            Group { Item("Kişileri elle seç", "Sayfaya ad verip rehberden kişi işaretleyin", true, tail = { Chevron() }) { go(Screen.Pick(null)) } }
            Head("Rehberdeki gruplar")
            if (groups.isNotEmpty()) Group {
                groups.forEachIndexed { i, g ->
                    Item(g.title, "${g.members.size} kişi: " + g.members.take(4).joinToString(", ") { it.short }, i == groups.lastIndex) {
                        if (!busy) { busy = true; scope.launch {
                            withContext(Dispatchers.IO) {
                                Store.save(c, Store.pages + Page(title = g.title, group = g.title, people = fixNames(toPeople(c, g.members), book!!)))
                            }
                            go(Screen.Pages)
                        } }
                    }
                }
            }
            Note(if (groups.isEmpty()) "Eklenecek grup yok. Rehber uygulamasında grup açarsanız ya da Google Kişiler'de etiket oluşturursanız burada görünür."
                else "Gruba sonradan eklenen kişiler sayfaya kendiliğinden gelir.")
        }
    }
}

// ---------- Kişi seçme ----------

@Composable
private fun PickScreen(pageId: String?, contacts: List<Contact>?, go: (Screen) -> Unit) {
    val c = LocalContext.current
    val scope = rememberCoroutineScope()
    val page = pageId?.let { id -> Store.pages.find { it.id == id } }
    var title by remember { mutableStateOf("") }
    var query by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val chosen = remember { mutableStateListOf<Contact>() }
    val back = { go(if (page == null) Screen.Add else Screen.Edit(page.id)) }
    BackHandler { back() }
    val ink = MaterialTheme.colorScheme.onSurface
    Column(Modifier.fillMaxSize().systemBarsPadding().imePadding()) {
        Bar(if (chosen.isEmpty()) "Kişi seç" else "${chosen.size} kişi seçildi", back)
        Column(Modifier.padding(horizontal = 12.dp), Arrangement.spacedBy(10.dp)) {
            if (page == null) Group { Field(title, "Sayfa adı", Modifier.padding(horizontal = 20.dp, vertical = 16.dp)) { title = it.take(30) } }
            Row(Modifier.fillMaxWidth().clip(CircleShape).background(MaterialTheme.colorScheme.surfaceContainerHighest).padding(horizontal = 18.dp, vertical = 13.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.Search, null, tint = MaterialTheme.colorScheme.onSurfaceVariant); Spacer(Modifier.width(10.dp))
                Field(query, "Ara", Modifier.weight(1f)) { query = it }
            }
        }
        Spacer(Modifier.height(10.dp))
        val q = fold(query.trim())
        val here = page?.people?.map { it.contactKey }?.toSet().orEmpty()
        val list = remember(contacts, q, here) {
            contacts.orEmpty().filter { ct -> ct.key !in here && (q.isEmpty() || fold(ct.name).contains(q) || ct.numbers.any { it.filter(Char::isDigit).contains(q) }) }
        }
        LazyColumn(Modifier.weight(1f).padding(horizontal = 12.dp).clip(RoundedCornerShape(26.dp)).background(MaterialTheme.colorScheme.surfaceContainerLowest)) {
            if (contacts == null || list.isEmpty()) item { Note(if (contacts == null) "Rehber okunuyor" else "Eşleşen kişi yok") }
            itemsIndexed(list, key = { _, it -> it.key }) { i, ct ->
                val n = chosen.indexOfFirst { it.key == ct.key }
                Item(ct.name, ct.numbers.first(), i == list.lastIndex, lead = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(26.dp).clip(CircleShape).then(if (n >= 0) Modifier.background(MaterialTheme.colorScheme.primary)
                            else Modifier.border(2.dp, MaterialTheme.colorScheme.onSurfaceVariant, CircleShape)), Alignment.Center) {
                            if (n >= 0) Icon(Icons.Filled.Check, "Seçili", Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onPrimary)
                        }
                        Spacer(Modifier.width(14.dp)); Thumb(ct)
                    }
                }) { if (n >= 0) chosen.removeAt(n) else { chosen.add(ct); query = "" } }
            }
        }
        if (page == null && title.isBlank() && chosen.isNotEmpty()) Text("Bitirmek için sayfaya ad verin.", Modifier.padding(start = 32.dp, top = 10.dp), fontSize = 14.sp, color = ink)
        Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), Arrangement.spacedBy(10.dp)) {
            Pill("İptal", Modifier.weight(1f), plain = true, click = back)
            Pill("Bitti", Modifier.weight(1f), chosen.isNotEmpty() && !busy && (page != null || title.isNotBlank())) {
                busy = true
                scope.launch {
                    withContext(Dispatchers.IO) {
                        val people = toPeople(c, chosen.toList())
                        val names = Book(contacts.orEmpty(), emptyList())
                        if (page != null) Store.edit(c, page.id) { it.copy(people = fixNames(it.people + people, names)) }
                        else Store.save(c, Store.pages + Page(title = title.trim(), people = fixNames(people, names)))
                    }
                    go(if (page != null) Screen.Edit(page.id) else Screen.Pages)
                }
            }
        }
    }
}

@Composable private fun Field(v: String, hint: String, m: Modifier = Modifier, set: (String) -> Unit) =
    BasicTextField(v, set, m.fillMaxWidth(), singleLine = true, textStyle = TextStyle(MaterialTheme.colorScheme.onSurface, 18.sp),
        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary), decorationBox = { inner ->
            Box { if (v.isEmpty()) Text(hint, fontSize = 18.sp, color = MaterialTheme.colorScheme.onSurfaceVariant); inner() }
        })

@Composable
private fun Thumb(ct: Contact) {
    val c = LocalContext.current
    val bmp by produceState<ImageBitmap?>(null, ct.thumb) {
        value = ct.thumb?.let { u -> withContext(Dispatchers.IO) {
            runCatching { c.contentResolver.openInputStream(u)?.use(android.graphics.BitmapFactory::decodeStream)?.asImageBitmap() }.getOrNull()
        } }
    }
    Box(Modifier.size(46.dp).clip(CircleShape).background(Color(toneOf(ct.short))), Alignment.Center) {
        val b = bmp
        if (b != null) Image(b, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        else Text(ct.name.take(1).uppercase(TR), color = Color(0xFFF0E9DA), fontWeight = FontWeight.Medium)
    }
}

// ---------- Sayfa düzenleme ----------

@Composable
private fun EditScreen(pageId: String, book: Book?, go: (Screen) -> Unit) {
    val c = LocalContext.current
    val page = Store.pages.find { it.id == pageId }
    BackHandler { go(Screen.Pages) }
    if (page == null) { LaunchedEffect(Unit) { go(Screen.Pages) }; return }
    var openId by remember { mutableStateOf<String?>(null) }
    var askDelete by remember { mutableStateOf(false) }
    var rename by remember { mutableStateOf<String?>(null) }
    Column(Modifier.fillMaxSize().systemBarsPadding()) {
        Bar(page.title, { go(Screen.Pages) }) { TextButton({ askDelete = true }) { Text("Sil", color = MaterialTheme.colorScheme.error, fontSize = 16.sp) } }
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 12.dp)) {
            DragGrid(page, onOpen = { openId = it }) { new -> Store.edit(c, pageId) { it.copy(people = new) } }
            Note("Sırayı değiştirmek için basılı tutup sürükleyin. Ad, numara ve fotoğraf için dokunun." +
                if (page.parts > 1) " Her ${page.cap} kişi ayrı bir ana ekran sayfası olur." else "")
            Group {
                Item("Büyük göster", "Sayfada 6 yerine 4 kişi, daha iri adlar", tail = {
                    Switch(page.big, null)
                }) { Store.edit(c, pageId) { it.copy(big = !it.big) } }
                Item("Sayfa adı", page.title, last = page.group != null) { rename = page.title }
                if (page.group == null) Item("Kişi ekle", last = true, tail = { Chevron() }) { go(Screen.Pick(pageId)) }
            }
            if (page.group != null) Note("Kişiler rehberdeki \"${page.group}\" grubundan gelir. Eklemek veya çıkarmak için rehberde grubu değiştirin.")
            Spacer(Modifier.height(16.dp))
        }
    }
    page.people.find { it.id == openId }?.let { p ->
        PersonDialog(p, book?.contacts?.find { it.key == p.contactKey }, page.group == null, onClose = { openId = null },
            onSave = { new -> Store.edit(c, pageId) { pg -> pg.copy(people = pg.people.map { if (it.id == new.id) new else it }) }; openId = null },
            onRemove = { Store.edit(c, pageId) { pg -> pg.copy(people = pg.people.filter { it.id != p.id }) }; openId = null })
    }
    rename?.let { t ->
        AlertDialog({ rename = null }, { TextButton({ Store.edit(c, pageId) { it.copy(title = t.trim()) }; rename = null }, enabled = t.isNotBlank()) { Text("Kaydet") } },
            dismissButton = { TextButton({ rename = null }) { Text("İptal") } }, title = { Text("Sayfa adı") },
            text = { OutlinedTextField(t, { rename = it.take(30) }, singleLine = true) })
    }
    if (askDelete) AlertDialog({ askDelete = false },
        confirmButton = { TextButton({ Store.save(c, Store.pages.filter { it.id != pageId }); go(Screen.Pages) }) { Text("Sil", color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton({ askDelete = false }) { Text("İptal") } },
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
    val density = LocalDensity.current
    val nameH = with(density) { 30.sp.toDp() }
    BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 28.dp)) {
        val cw = maxWidth / 2; val ph = cw - 24.dp; val ch = ph + nameH + 14.dp
        val cwPx = with(density) { cw.toPx() }; val chPx = with(density) { ch.toPx() }
        Spacer(Modifier.height(ch * maxOf(1, (order.size + 1) / 2)))
        order.forEachIndexed { i, p ->
            key(p.id) {
                val drag = dragId == p.id
                val x = if (drag) dx else (i % 2) * cwPx
                val y = if (drag) dy else (i / 2) * chPx
                Column(Modifier.zIndex(if (drag) 1f else 0f).offset { IntOffset(x.roundToInt(), y.roundToInt()) }.size(cw, ch)
                    .pointerInput(p.id) {
                        detectDragGesturesAfterLongPress(
                            onDragStart = {
                                val at = order.indexOfFirst { it.id == p.id }
                                dx = (at % 2) * cwPx; dy = (at / 2) * chPx; dragId = p.id
                            },
                            onDragEnd = { dragId = null; save(order) },
                            onDragCancel = { dragId = null; save(order) },
                        ) { change, a ->
                            change.consume(); dx += a.x; dy += a.y
                            val col = (dx / cwPx).roundToInt().coerceIn(0, 1)
                            val row = (dy / chPx).roundToInt().coerceIn(0, order.lastIndex / 2)
                            val to = (row * 2 + col).coerceAtMost(order.lastIndex)
                            val from = order.indexOfFirst { it.id == p.id }
                            if (from >= 0 && to != from) order = order.toMutableList().apply { add(to, removeAt(from)) }
                        }
                    }.clickable { onOpen(p.id) }, horizontalAlignment = Alignment.CenterHorizontally) {
                    Photo(p, if (drag) ph + 8.dp else ph)
                    Text(p.label, Modifier.height(nameH).padding(horizontal = 4.dp), fontWeight = FontWeight.Medium, fontSize = 18.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

@Composable
private fun PersonDialog(p: Person, contact: Contact?, canRemove: Boolean, onClose: () -> Unit, onSave: (Person) -> Unit, onRemove: () -> Unit) {
    val c = LocalContext.current
    val scope = rememberCoroutineScope()
    var cur by remember { mutableStateOf(p) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { u ->
        if (u != null) scope.launch { withContext(Dispatchers.IO) { Store.importPhoto(c, u) }?.let { cur = cur.copy(photo = it, photoSrc = CUSTOM) } }
    }
    AlertDialog(onClose,
        confirmButton = { TextButton({ onSave(cur.copy(label = cur.label.trim(), autoLabel = p.autoLabel && cur.label.trim() == p.label)) }, enabled = cur.label.isNotBlank()) { Text("Kaydet") } },
        dismissButton = { if (canRemove) TextButton(onRemove) { Text("Sayfadan çıkar", color = MaterialTheme.colorScheme.error) } else TextButton(onClose) { Text("İptal") } },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Photo(cur, 92.dp)
                    Column(Modifier.padding(start = 4.dp)) {
                        TextButton({ pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }) { Text("Galeriden seç") }
                        contact?.photo?.let { u ->
                            TextButton({ scope.launch { withContext(Dispatchers.IO) { Store.importPhoto(c, u) }?.let { cur = cur.copy(photo = it, photoSrc = u.toString()) } } }) { Text("Rehberdekini kullan") }
                        }
                    }
                }
                OutlinedTextField(cur.label, { cur = cur.copy(label = it.take(24)) }, singleLine = true, label = { Text("Görünen ad") })
                (listOf(p.number) + contact?.numbers.orEmpty()).distinctBy(::digits).forEach { n ->
                    Row(Modifier.fillMaxWidth().clickable { cur = cur.copy(number = n) }, verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(cur.number == n, { cur = cur.copy(number = n) }); Text(n)
                    }
                }
            }
        })
}

// ---------- Widget'ı elle ekleyenler için sayfa seçimi ----------

class PickPageActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        Store.load(this)
        val id = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
        val result = Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
        setResult(RESULT_CANCELED, result)
        if (id == AppWidgetManager.INVALID_APPWIDGET_ID) { finish(); return }
        setContent {
            Theme {
                Column(Modifier.fillMaxSize().systemBarsPadding().verticalScroll(rememberScrollState()).padding(horizontal = 12.dp)) {
                    BigTitle("Hangi sayfa gösterilsin?")
                    val slots = Store.pages.flatMap { pg -> (0 until pg.parts).map { pg to it } }
                    if (slots.isEmpty()) Note("Önce Fotoğraflı Arama uygulamasını açıp bir sayfa oluşturun.")
                    else Group {
                        slots.forEachIndexed { i, (pg, n) ->
                            Item(pg.title + if (pg.parts > 1) " (${n + 1})" else "", pg.part(n).joinToString(", ") { it.label }, i == slots.lastIndex, { Stack(pg.part(n)) }) {
                                Store.assign(this@PickPageActivity, id, pg.slot(n))
                                AppWidgetManager.getInstance(this@PickPageActivity).updateAppWidget(id, PhotoWidget.build(this@PickPageActivity, id))
                                setResult(RESULT_OK, result); finish()
                            }
                        }
                    }
                }
            }
        }
    }
}

// ---------- Web yönetimi ----------

@Composable
private fun WebScreen(go: (Screen) -> Unit) {
    val c = LocalContext.current
    val scope = rememberCoroutineScope()
    val linked = remember(Cloud.tick) { Cloud.linked(c) }
    var project by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var askOff by remember { mutableStateOf(false) }
    fun run(f: () -> String?) { busy = true; error = null; scope.launch { error = withContext(Dispatchers.IO) { f() }; busy = false } }
    BackHandler { go(Screen.Pages) }
    Column(Modifier.fillMaxSize().systemBarsPadding().imePadding()) {
        Bar("Web'den yönetim", { go(Screen.Pages) })
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 12.dp)) {
            if (!linked) {
                Group { Field(project, "Firebase proje kimliği", Modifier.padding(horizontal = 20.dp, vertical = 18.dp)) { project = it.trim().take(64) } }
                Note("Rehberdeki adlar, numaralar ve fotoğraflar bu telefonda şifrelenir ve kendi Firebase projenize gönderilir. Panelde değiştirdiğiniz ad ve fotoğraflar bu telefonun rehberine yazılabilir. Yalnızca birazdan görünecek kodu bilen açabilir. Telefonun sahibine haber verip onayını alın.")
                Pill(if (busy) "Bağlanıyor" else "Bağla", Modifier.fillMaxWidth(), project.isNotEmpty() && !busy) { run { Cloud.link(c, project) } }
            } else {
                Head("Panel kodu")
                Group {
                    Text(Cloud.code(c).chunked(4).chunked(2).joinToString("\n") { it.joinToString("  ") }, Modifier.fillMaxWidth().padding(vertical = 24.dp),
                        fontSize = 32.sp, lineHeight = 44.sp, fontWeight = FontWeight.Medium, textAlign = TextAlign.Center)
                }
                Note("Kodu web paneline yazın. Kodu bilen herkes rehberi görebilir ve sayfaları değiştirebilir, kimseyle paylaşmayın.")
                Group {
                    Item("Firebase projesi", Cloud.project(c))
                    Item(if (busy) "Eşitleniyor" else "Şimdi eşitle", Cloud.status(c), true) { if (!busy) run { Cloud.tick(c) } }
                }
                Note("Webdeki değişiklikler yaklaşık 15 dakikada bir alınır. Telefon uykudaysa gecikebilir.")
                Pill("Web yönetimini kapat", Modifier.fillMaxWidth(), !busy, true) { askOff = true }
            }
            error?.let { Text(it, Modifier.padding(20.dp), color = MaterialTheme.colorScheme.error, fontSize = 16.sp) }
        }
    }
    if (askOff) AlertDialog({ askOff = false },
        { TextButton({ askOff = false; run { Cloud.unlink(c) } }) { Text("Kapat", color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton({ askOff = false }) { Text("İptal") } }, title = { Text("Web yönetimi kapatılsın mı?") },
        text = { Text("Buluttaki şifreli veriler silinir ve kod geçersiz olur. Ana ekrandaki sayfalar kalır.") })
}
