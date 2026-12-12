package com.music.bitchord.playback

import android.content.ComponentName
import android.content.Context
import android.graphics.PixelFormat
import android.provider.Settings
import android.view.Gravity
import android.view.WindowManager
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.LongState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import coil3.compose.AsyncImage
import com.google.common.util.concurrent.ListenableFuture
import com.music.bitchord.R
import com.music.bitchord.data.lyrics.LyricLine
import com.music.bitchord.data.lyrics.LyricsRepository
import com.music.bitchord.data.settings.AppSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.runtime.withFrameNanos

/**
 * PlaybackService menaruh baris lirik yang sedang dinyanyikan di
 * `playlistMetadata.subtitle` dengan awalan ini (lihat updateLyricSubtitle).
 * Tanpa awalan ini, subtitle hanyalah nama artis, artinya belum ada lirik.
 */
private const val LYRIC_PREFIX = "\u266A "

// Ukuran jendela overlay dibuat TETAP (bukan WRAP_CONTENT) supaya animasi tidak
// memaksa WindowManager menghitung ulang layout di setiap frame. Jendela hanya
// diganti ukurannya sekali saat kartu akan dibuka atau selesai menutup.
private const val WINDOW_WIDTH_DP = 360
private const val WINDOW_COLLAPSED_DP = 52

/** Jarak bawaan dari tepi atas layar. Y = 0 pada setelan pengguna berarti ini. */
private const val DEFAULT_TOP_DP = 8f

/** Ukuran besar sementara selama animasi buka/tutup, supaya isi tidak terpotong. */
private const val WINDOW_BIG_HEIGHT_DP = 250

/** Jeda setelah ukuran pil/kartu berhenti berubah, baru jendela dipas ke ukurannya. */
private const val WINDOW_SETTLE_MS = 250L

/** Ruang cadangan di sekeliling kartu yang terbuka, supaya perubahan kecil tidak terpotong. */
private const val WINDOW_OPEN_MARGIN_DP = 12

/**
 * Lirik ditampilkan sedikit lebih awal dari posisi lagu untuk menutup jeda
 * gambar (frame) dan pembacaan posisi. Naikkan kalau lirik masih terasa
 * telat, turunkan kalau terasa terlalu cepat.
 */
private const val LYRIC_LEAD_MS = 100L

/**
 * Posisi lagu untuk lirik: posisi pemutar + [LYRIC_LEAD_MS], dikurangi offset
 * lirik yang diatur pengguna di app (rumus yang sama dengan pemutar utama).
 */
private fun lyricPosition(rawPositionMs: Long): Long =
    (rawPositionMs + LYRIC_LEAD_MS - AppSettings.lyricsOffsetMs.value).coerceAtLeast(0L)

/** Lebar area teks lirik di pil (pil = ini + padding 14dp kiri-kanan). */
private const val PILL_TEXT_WIDTH_DP = 182

/** Warna kata yang belum dinyanyikan; yang sudah dinyanyikan putih penuh. */
private val UNSUNG = Color(0x66FFFFFF)

/** Berapa lama kartu yang terbuka dibiarkan sebelum menciut sendiri. */
private const val AUTO_COLLAPSE_MS = 6000L

private data class IslandUi(
    val title: String = "",
    val artist: String = "",
    val playing: Boolean = false,
    /** Uri atau ByteArray; keduanya bisa langsung dimakan Coil. */
    val artwork: Any? = null,
    /** Baris lirik dari service (teks saja); cadangan kalau [lines] kosong. */
    val lyric: String? = null,
    /** Seluruh lirik beserta waktu per kata, untuk efek karaoke. */
    val lines: List<LyricLine>? = null,
)

/** Pemilik lifecycle palsu supaya ComposeView bisa hidup di luar Activity. */
private class OverlayOwner : LifecycleOwner, SavedStateRegistryOwner, ViewModelStoreOwner {
    private val registry = LifecycleRegistry(this)
    private val controller = SavedStateRegistryController.create(this)
    override val viewModelStore = ViewModelStore()
    override val lifecycle: Lifecycle get() = registry
    override val savedStateRegistry: SavedStateRegistry get() = controller.savedStateRegistry

    init {
        controller.performRestore(null)
        registry.currentState = Lifecycle.State.RESUMED
    }

    fun destroy() {
        registry.currentState = Lifecycle.State.DESTROYED
        viewModelStore.clear()
    }
}

object IslandOverlay {

    private val ui = mutableStateOf(IslandUi())
    private var view: ComposeView? = null
    private var owner: OverlayOwner? = null
    private var future: ListenableFuture<MediaController>? = null
    private var controller: MediaController? = null
    private var params: WindowManager.LayoutParams? = null
    private var wm: WindowManager? = null
    private var density = 1f
    private var screenWidthPx = 0
    private var screenHeightPx = 0

    // Geser overlay dari tempat bawaannya, dalam dp. Disimpan di OverlayPosition.
    private var offsetX = 0f
    private var offsetY = 0f
    private var dragBaseX = 0f
    private var dragBaseY = 0f

    // Lirik: utamanya dari PlaybackService (subtitle). Kalau sampai 3 detik
    // service belum memberi lirik, overlay mengambil sendiri sebagai cadangan.
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var base = IslandUi()
    private var serviceLyric: String? = null
    private var ownLines: List<LyricLine>? = null
    private var trackId: String? = null
    private var fetchJob: Job? = null

    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) = update(player)
    }

    /** Panggil di AKHIR PlaybackService.onCreate() (atau Application.onCreate seperti sekarang). */
    fun start(context: Context) {
        val app = context.applicationContext
        OverlayPosition.init(app)
        if (view != null || future != null) return
        val token = SessionToken(app, ComponentName(app, PlaybackService::class.java))
        val f = MediaController.Builder(app, token).buildAsync()
        future = f
        f.addListener({
            val c = try {
                f.get()
            } catch (e: Exception) {
                future = null
                return@addListener
            }
            controller = c
            c.addListener(listener)
            update(c)
            show(app)
        }, ContextCompat.getMainExecutor(app))
    }

    /**
     * Coba tampilkan lagi setelah izin "Tampil di atas aplikasi lain" diberikan.
     * Aman dipanggil berulang, mis. dari MainActivity.onResume().
     */
    fun refresh(context: Context) {
        if (controller != null) show(context.applicationContext)
    }

    /** Panggil di PlaybackService.onDestroy(). */
    fun stop(context: Context) {
        val app = context.applicationContext
        view?.let {
            try {
                app.getSystemService(WindowManager::class.java).removeView(it)
            } catch (e: Exception) {
            }
        }
        view = null
        params = null
        wm = null
        owner?.destroy()
        owner = null
        fetchJob?.cancel()
        trackId = null
        controller?.removeListener(listener)
        future?.let { MediaController.releaseFuture(it) }
        future = null
        controller = null
    }

    private fun update(p: Player) {
        val m = p.mediaMetadata
        serviceLyric = p.playlistMetadata.subtitle
            ?.toString()
            ?.takeIf { it.startsWith(LYRIC_PREFIX) }
            ?.removePrefix(LYRIC_PREFIX)
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
        val id = p.currentMediaItem?.mediaId
        if (id != trackId) {
            trackId = id
            ownLines = null
            fetchOwnLyrics(p)
        }
        base = IslandUi(
            title = m.title?.toString().orEmpty(),
            artist = (m.artist ?: m.albumArtist)?.toString().orEmpty(),
            playing = p.isPlaying,
            artwork = m.artworkUri ?: m.artworkData,
        )
        publish()
    }

    private fun publish() {
        ui.value = base.copy(lyric = serviceLyric, lines = ownLines)
    }

    /** Ambil lirik lengkap (dengan waktu per kata) untuk efek karaoke di pil. */
    private fun fetchOwnLyrics(p: Player) {
        fetchJob?.cancel()
        val item = p.currentMediaItem ?: return
        val id = item.mediaId
        val title = item.mediaMetadata.title?.toString().orEmpty()
        if (title.isBlank()) return
        val artist = (item.mediaMetadata.artist ?: item.mediaMetadata.albumArtist)?.toString().orEmpty()
        val album = item.mediaMetadata.albumTitle?.toString()
        fetchJob = scope.launch {
            delay(500)
            if (trackId != id) return@launch
            if (!AppSettings.syncedLyrics.value) return@launch
            val duration = controller?.duration?.takeIf { it != C.TIME_UNSET && it > 0 } ?: 0L
            val found = withContext(Dispatchers.IO) {
                runCatching {
                    LyricsRepository.lyrics(
                        videoId = id,
                        title = title,
                        artist = artist,
                        durationMs = duration,
                        album = album,
                        sources = AppSettings.lyricsSources.value,
                        order = AppSettings.lyricsSourceOrder.value,
                        prioritizeSyllableSync = AppSettings.prioritizeSyllableSync.value,
                    )
                }.getOrNull()
            }
            if (trackId == id) {
                ownLines = found?.lines
                publish()
            }
        }
    }

    private fun show(app: Context) {
        // Izin "Tampil di atas aplikasi lain" harus sudah diberikan manual.
        if (view != null || !Settings.canDrawOverlays(app)) return
        val o = OverlayOwner()
        val v = ComposeView(app).apply {
            setViewTreeLifecycleOwner(o)
            setViewTreeSavedStateRegistryOwner(o)
            setViewTreeViewModelStoreOwner(o)
            setContent {
                val offsetXNow by OverlayPosition.x.collectAsState()
                val offsetYNow by OverlayPosition.y.collectAsState()
                Island(
                    s = ui.value,
                    showReset = offsetXNow != 0f || offsetYNow != 0f,
                    onResetPosition = { resetPosition() },
                    onDragStart = { beginDrag() },
                    onDrag = { dx, dy -> dragBy(dx, dy) },
                    onDragEnd = { endDrag() },
                    onPrev = { controller?.seekToPreviousMediaItem() },
                    onToggle = { controller?.let { if (it.isPlaying) it.pause() else it.play() } },
                    onNext = { controller?.seekToNextMediaItem() },
                    onSeek = { controller?.seekTo(it) },
                    progress = {
                        controller?.let { c ->
                            c.currentPosition to (c.duration.takeIf { d -> d != C.TIME_UNSET && d > 0 } ?: 0L)
                        } ?: (0L to 0L)
                    },
                    position = { lyricPosition(controller?.currentPosition ?: 0L) },
                    onWindowBig = { applyWindowBig() },
                    onWindowFit = { w, h, open -> applyWindowFit(w, h, open) },
                    onVisible = { applyTouchable(it) },
                )
            }
        }
        density = app.resources.displayMetrics.density
        screenWidthPx = app.resources.displayMetrics.widthPixels
        screenHeightPx = app.resources.displayMetrics.heightPixels
        offsetX = OverlayPosition.x.value
        offsetY = OverlayPosition.y.value
        val lp = WindowManager.LayoutParams(
            (WINDOW_WIDTH_DP * density).toInt(),
            (WINDOW_COLLAPSED_DP * density).toInt(),
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            // HARDWARE_ACCELERATED wajib: tanpa ini jendela non-Activity digambar
            // lewat CPU dan animasi Compose jadi patah-patah.
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            x = (offsetX * density).toInt()
            y = ((DEFAULT_TOP_DP + offsetY) * density).toInt()
        }
        try {
            val manager = app.getSystemService(WindowManager::class.java)
            manager.addView(v, lp)
            view = v
            owner = o
            params = lp
            wm = manager
        } catch (e: Exception) {
            o.destroy()
        }
    }

    /** Pasang posisi geser ke jendela. Dipanggil saat geser dan saat reset. */
    private fun applyPosition() {
        val v = view ?: return
        val lp = params ?: return
        val x = (offsetX * density).toInt()
        val y = ((DEFAULT_TOP_DP + offsetY) * density).toInt()
        if (lp.x == x && lp.y == y) return
        lp.x = x
        lp.y = y
        try {
            wm?.updateViewLayout(v, lp)
        } catch (e: Exception) {
        }
    }

    /** Jari mulai menekan lama: ingat posisi awal supaya geseran dihitung dari situ. */
    private fun beginDrag() {
        dragBaseX = offsetX
        dragBaseY = offsetY
    }

    /**
     * Geser sejauh [dx]/[dy] piksel dari awal geseran. Dipegang di dalam layar:
     * kiri-kanan sampai tepi, atas sampai tepi atas, bawah sampai 70% layar.
     */
    private fun dragBy(dx: Float, dy: Float) {
        val lp = params ?: return
        if (density <= 0f) return
        val halfFree = ((screenWidthPx - lp.width) / 2f / density).coerceAtLeast(0f)
        val bottomFree = (screenHeightPx / density - lp.height / density - DEFAULT_TOP_DP)
            .coerceAtLeast(0f)
        val maxY = minOf(bottomFree, screenHeightPx / density * 0.7f)
        offsetX = (dragBaseX + dx / density).coerceIn(-halfFree, halfFree)
        offsetY = (dragBaseY + dy / density).coerceIn(-DEFAULT_TOP_DP, maxY)
        applyPosition()
    }

    /** Jari lepas: simpan posisi baru supaya tetap ada setelah app ditutup. */
    private fun endDrag() {
        OverlayPosition.save(offsetX, offsetY)
    }

    /** Kembalikan overlay ke tempat bawaan. */
    private fun resetPosition() {
        offsetX = 0f
        offsetY = 0f
        applyPosition()
        OverlayPosition.reset()
    }

    /** Besar sementara selama animasi. */
    private fun applyWindowBig() {
        resizeWindow((WINDOW_WIDTH_DP * density).toInt(), (WINDOW_BIG_HEIGHT_DP * density).toInt())
    }

    /**
     * Pas ke ukuran isi (pil atau kartu). Area transparan di kiri-kanan pil
     * ikut menelan sentuhan, jadi jendela dibuat sekecil isinya supaya tombol
     * aplikasi di sampingnya tetap bisa ditekan.
     */
    private fun applyWindowFit(w: Int, h: Int, open: Boolean) {
        val pad = if (open) (WINDOW_OPEN_MARGIN_DP * density).toInt() else 0
        resizeWindow(w + 2 * pad, h + pad)
    }

    private fun resizeWindow(w: Int, h: Int) {
        val v = view ?: return
        val lp = params ?: return
        if (lp.width == w && lp.height == h) return
        lp.width = w
        lp.height = h
        try {
            wm?.updateViewLayout(v, lp)
        } catch (e: Exception) {
        }
    }

    /** Saat tidak ada yang ditampilkan, jendela tidak boleh menelan sentuhan ke app di bawahnya. */
    private fun applyTouchable(touchable: Boolean) {
        val v = view ?: return
        val lp = params ?: return
        val flags = if (touchable) {
            lp.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
        } else {
            lp.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        }
        if (flags == lp.flags) return
        lp.flags = flags
        try {
            wm?.updateViewLayout(v, lp)
        } catch (e: Exception) {
        }
    }
}

@Composable
private fun Island(
    s: IslandUi,
    showReset: Boolean,
    onResetPosition: () -> Unit,
    onDragStart: () -> Unit,
    onDrag: (Float, Float) -> Unit,
    onDragEnd: () -> Unit,
    onPrev: () -> Unit,
    onToggle: () -> Unit,
    onNext: () -> Unit,
    onSeek: (Long) -> Unit,
    progress: () -> Pair<Long, Long>,
    position: () -> Long,
    onWindowBig: () -> Unit,
    onWindowFit: (Int, Int, Boolean) -> Unit,
    onVisible: (Boolean) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    var islandSize by remember { mutableStateOf(IntSize.Zero) }
    // Naik setiap kali pengguna menyentuh sesuatu di kartu, supaya timer
    // menciut otomatis mulai dari awal.
    var touch by remember { mutableIntStateOf(0) }

    LaunchedEffect(expanded, touch) {
        if (expanded) {
            delay(AUTO_COLLAPSE_MS)
            expanded = false
        }
    }

    // Selama buka/tutup jendela dibuat besar; begitu ukuran isi berhenti
    // berubah, jendela dipas ke ukuran isinya.
    LaunchedEffect(expanded) { onWindowBig() }
    LaunchedEffect(islandSize, expanded) {
        delay(WINDOW_SETTLE_MS)
        if (islandSize != IntSize.Zero) {
            onWindowFit(islandSize.width, islandSize.height, expanded)
        }
    }

    val visible = s.title.isNotEmpty() && (s.playing || expanded)
    LaunchedEffect(visible) { onVisible(visible) }
    if (!visible) return

    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
    Box(
        Modifier
            // Paling luar: mengukur ukuran yang benar-benar terlihat (sesudah animasi).
            .onSizeChanged { islandSize = it }
            .clip(RoundedCornerShape(28.dp))
            .background(Color.Black)
            .animateContentSize(
                spring(
                    dampingRatio = Spring.DampingRatioLowBouncy,
                    stiffness = Spring.StiffnessMediumLow,
                ),
            ),
    ) {
        if (expanded) {
            ExpandedCard(
                s = s,
                showReset = showReset,
                onResetPosition = onResetPosition,
                onCollapse = { expanded = false },
                onInteract = { touch++ },
                onPrev = onPrev,
                onToggle = onToggle,
                onNext = onNext,
                onSeek = onSeek,
                progress = progress,
            )
        } else {
            // Tidak disentuh: hanya lirik, karaoke per kata.
            // Tekan lama lalu geser memindahkan overlay; ketuk membuka kartu.
            var dragged by remember { mutableStateOf(Offset.Zero) }
            Box(
                Modifier
                    .pointerInput(Unit) {
                        detectDragGesturesAfterLongPress(
                            onDragStart = {
                                dragged = Offset.Zero
                                onDragStart()
                            },
                            onDrag = { change, amount ->
                                change.consume()
                                dragged += amount
                                onDrag(dragged.x, dragged.y)
                            },
                            onDragEnd = { onDragEnd() },
                            onDragCancel = { onDragEnd() },
                        )
                    }
                    .tap {
                        // Jendela dibesarkan dulu, baru kartu mengembang.
                        onWindowBig()
                        expanded = true
                    }
                    .padding(horizontal = 14.dp, vertical = 9.dp),
                contentAlignment = Alignment.Center,
            ) {
                LyricPill(s, position)
            }
        }
    }
    }
}

@Composable
private fun ExpandedCard(
    s: IslandUi,
    showReset: Boolean,
    onResetPosition: () -> Unit,
    onCollapse: () -> Unit,
    onInteract: () -> Unit,
    onPrev: () -> Unit,
    onToggle: () -> Unit,
    onNext: () -> Unit,
    onSeek: (Long) -> Unit,
    progress: () -> Pair<Long, Long>,
) {
    var pos by remember { mutableLongStateOf(0L) }
    var dur by remember { mutableLongStateOf(0L) }
    var lyricNow by remember { mutableStateOf(s.lyric) }
    // Posisi jari saat menggeser bar (0..1); null kalau tidak sedang digeser.
    var dragging by remember { mutableStateOf<Float?>(null) }

    // Baca posisi sambil kartu terbuka dan lagu berjalan; saat jeda cukup sekali.
    LaunchedEffect(s.playing, s.title, s.lines) {
        while (true) {
            if (dragging == null) {
                val (p, d) = progress()
                pos = p
                dur = d
                lyricNow = currentLine(s.lines, lyricPosition(p))?.text?.takeIf { it.isNotBlank() } ?: s.lyric
            }
            if (!s.playing) break
            delay(250)
        }
    }

    val fraction = dragging ?: if (dur > 0) (pos.toFloat() / dur).coerceIn(0f, 1f) else 0f
    val shownPos = dragging?.let { (it * dur).toLong() } ?: pos

    Column(
        Modifier
            .widthIn(min = 300.dp, max = 340.dp)
            .padding(horizontal = 16.dp, vertical = 14.dp),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .tap { onCollapse() },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AsyncImage(
                model = s.artwork,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .size(52.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color(0xFF2A2A2A)),
            )
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                BasicText(
                    text = s.title,
                    style = TextStyle(
                        color = Color.White,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                BasicText(
                    text = s.artist,
                    style = TextStyle(color = Color(0xFFB0B0B0), fontSize = 13.sp),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        val shownLyric = lyricNow
        if (shownLyric != null) {
            Spacer(Modifier.height(8.dp))
            Crossfade(targetState = shownLyric, label = "island-card-lyric") { text ->
                BasicText(
                    text = text,
                    style = TextStyle(color = Color.White, fontSize = 13.sp),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }

        Spacer(Modifier.height(8.dp))

        Row(verticalAlignment = Alignment.CenterVertically) {
            BasicText(
                text = formatTime(shownPos),
                style = TextStyle(color = Color(0xFFB0B0B0), fontSize = 11.sp),
            )
            Spacer(Modifier.width(8.dp))
            // Area sentuh 20dp supaya mudah dipegang, garis aslinya cuma 4dp.
            Box(
                Modifier
                    .weight(1f)
                    .height(20.dp)
                    .pointerInput(dur) {
                        detectTapGestures { o ->
                            if (dur > 0 && size.width > 0) {
                                val f = (o.x / size.width).coerceIn(0f, 1f)
                                val target = (f * dur).toLong()
                                onSeek(target)
                                pos = target
                                onInteract()
                            }
                        }
                    }
                    .pointerInput(dur) {
                        detectHorizontalDragGestures(
                            onDragStart = { o ->
                                if (size.width > 0) dragging = (o.x / size.width).coerceIn(0f, 1f)
                            },
                            onHorizontalDrag = { change, _ ->
                                if (size.width > 0) {
                                    dragging = (change.position.x / size.width).coerceIn(0f, 1f)
                                    onInteract()
                                }
                            },
                            onDragEnd = {
                                dragging?.let { f ->
                                    if (dur > 0) {
                                        val target = (f * dur).toLong()
                                        onSeek(target)
                                        pos = target
                                    }
                                }
                                dragging = null
                            },
                            onDragCancel = { dragging = null },
                        )
                    },
                contentAlignment = Alignment.CenterStart,
            ) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(4.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(Color(0x40FFFFFF)),
                )
                Box(
                    Modifier
                        .fillMaxWidth(fraction)
                        .height(4.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(Color.White),
                )
            }
            Spacer(Modifier.width(8.dp))
            BasicText(
                text = "-" + formatTime((dur - shownPos).coerceAtLeast(0L)),
                style = TextStyle(color = Color(0xFFB0B0B0), fontSize = 11.sp),
            )
        }

        Row(
            Modifier
                .fillMaxWidth()
                .padding(top = 4.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IslandIcon(Icons.Rounded.SkipPrevious, 28.dp) { onPrev(); onInteract() }
            IslandIcon(if (s.playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, 36.dp) {
                onToggle(); onInteract()
            }
            IslandIcon(Icons.Rounded.SkipNext, 28.dp) { onNext(); onInteract() }
        }

        if (showReset) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .padding(top = 6.dp)
                    .tap { onResetPosition(); onInteract() },
                contentAlignment = Alignment.Center,
            ) {
                BasicText(
                    text = stringResource(R.string.overlay_reset_position),
                    style = TextStyle(color = Color(0xFFB0B0B0), fontSize = 12.sp),
                )
            }
        }
    }
}

/** Baris yang sedang dinyanyikan pada [positionMs]; null kalau belum mulai. */
private fun currentLine(lines: List<LyricLine>?, positionMs: Long): LyricLine? =
    lines?.lastOrNull { it.timeMs <= positionMs }

/**
 * Posisi x (px) tiap karakter + lebar teks. Dihitung SEKALI per baris saat teks
 * selesai di-layout, lalu hanya dibaca saat menggambar; jadi per frame tidak ada
 * layout ulang teks. Sengaja bukan State supaya tidak memicu recompose berantai.
 */
private class CaretMap {
    var x: FloatArray = FloatArray(0)
    var width: Float = 0f
}

/**
 * Lirik di pil. Kalau lirik lengkap tersedia, tampil karaoke (kata yang sudah
 * dinyanyikan memutih, sisanya abu-abu, baris menggeser mengikuti kata).
 * Kalau tidak, cukup teks statis dari service.
 */
@Composable
private fun LyricPill(s: IslandUi, position: () -> Long) {
    val lines = s.lines
    if (lines.isNullOrEmpty()) {
        // Belum ada lirik lengkap: teks dari service, atau judul lagu kalau tidak ada.
        Box(Modifier.width(PILL_TEXT_WIDTH_DP.dp), contentAlignment = Alignment.Center) {
            PillText(s.lyric ?: s.title)
        }
        return
    }

    // Posisi ini TIDAK dibaca saat komposisi (kecuali lewat derivedStateOf di bawah),
    // hanya di lambda gambar/graphicsLayer. Jadi 60-120 kali per detik yang
    // dikerjakan hanya fase gambar, bukan compose + layout ulang teks.
    val pos = remember(lines) { mutableLongStateOf(position()) }
    val playing = s.playing
    LaunchedEffect(lines, playing) {
        if (playing) {
            while (true) {
                withFrameNanos { pos.longValue = position() }
            }
        } else {
            // Jeda: tidak perlu per frame, cukup sesekali (mis. kalau di-seek).
            while (true) {
                pos.longValue = position()
                delay(250)
            }
        }
    }

    // Recompose hanya saat BARIS berganti, bukan tiap frame.
    val index by remember(lines) {
        derivedStateOf { lines.indexOfLast { it.timeMs <= pos.longValue } }
    }
    val line = lines.getOrNull(index)
    Box(Modifier.width(PILL_TEXT_WIDTH_DP.dp), contentAlignment = Alignment.Center) {
        Crossfade(targetState = line, label = "island-lyric") { l ->
            if (l == null || l.isGap) {
                // Intro atau bagian instrumental: tampilkan judul lagu.
                PillText(s.title)
            } else {
                KaraokeText(l, lines.getOrNull(lines.indexOf(l) + 1)?.timeMs, pos)
            }
        }
    }
}

@Composable
private fun PillText(text: String) {
    BasicText(
        text = text,
        style = TextStyle(color = Color.White, fontSize = 13.sp),
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
private fun KaraokeText(line: LyricLine, nextStartMs: Long?, pos: LongState) {
    val text = line.text
    val carets = remember(line) { CaretMap() }
    var viewport by remember(line) { mutableIntStateOf(0) }
    // Naik sekali tiap teks selesai di-layout, supaya lambda gambar ikut membaca ukuran baru.
    var layoutTick by remember(line) { mutableIntStateOf(0) }
    // Jarak kosong kecil di ujung kiri/kanan supaya huruf pertama dan terakhir tidak mepet.
    val edgePad = with(LocalDensity.current) { 6.dp.toPx() }

    // Berapa karakter yang sudah dinyanyikan (pecahan, supaya sapuannya halus).
    val revealedChars: () -> Float = {
        val p = pos.longValue
        val r = if (line.isWordSynced || line.hasKnownEnd) {
            line.revealedChars(p)
        } else {
            // Lirik per baris tanpa waktu per kata: sapu merata sepanjang baris.
            val slot = ((nextStartMs ?: (line.timeMs + 4000L)) - line.timeMs).coerceAtLeast(1L)
            val sing = minOf(slot, maxOf(1200L, text.length * 80L))
            ((p - line.timeMs).toFloat() / sing).coerceIn(0f, 1f) * text.length
        }
        r.coerceIn(0f, text.length.toFloat())
    }

    // Posisi x (px, di dalam teks) tempat warna putih berhenti.
    val sweepX: () -> Float = {
        val c = carets.x
        if (c.size < 2) {
            0f
        } else {
            val r = revealedChars()
            val i = r.toInt().coerceAtMost(c.size - 2)
            val f = (r - i).coerceIn(0f, 1f)
            c[i] + (c[i + 1] - c[i]) * f
        }
    }

    // Teks pendek: di tengah. Teks panjang: geser agar bagian yang sedang
    // dinyanyikan tetap kira-kira di 55% lebar pil, ujung kiri/kanan tetap utuh.
    val scrollX: () -> Float = scroll@{
        if (layoutTick < 0) return@scroll 0f // tidak pernah terjadi; hanya agar ikut update saat layout selesai
        val textW = carets.width
        val vp = viewport.toFloat()
        if (textW + 2 * edgePad <= vp) {
            (vp - textW) / 2f
        } else {
            val maxShift = textW + 2 * edgePad - vp
            edgePad - (sweepX() - vp * 0.55f).coerceIn(0f, maxShift)
        }
    }

    Box(
        Modifier
            .fillMaxWidth()
            .onSizeChanged { viewport = it.width }
            .clipToBounds(),
    ) {
        Box(
            Modifier
                .wrapContentWidth(Alignment.Start, unbounded = true)
                // Geser lewat layer: hanya fase gambar yang jalan tiap frame.
                .graphicsLayer { translationX = scrollX() },
        ) {
            // Lapisan abu-abu (belum dinyanyikan): digambar dari titik sapuan ke kanan.
            BasicText(
                text = text,
                style = TextStyle(color = UNSUNG, fontSize = 13.sp),
                softWrap = false,
                maxLines = 1,
                overflow = TextOverflow.Clip,
                onTextLayout = { r ->
                    carets.x = FloatArray(text.length + 1) { i -> r.getHorizontalPosition(i, true) }
                    carets.width = r.size.width.toFloat()
                    layoutTick++
                },
                modifier = Modifier.drawWithContent {
                    clipRect(left = sweepX(), top = 0f, right = size.width, bottom = size.height) {
                        this@drawWithContent.drawContent()
                    }
                },
            )
            // Lapisan putih (sudah dinyanyikan): digambar dari kiri sampai titik sapuan.
            BasicText(
                text = text,
                style = TextStyle(color = Color.White, fontSize = 13.sp),
                softWrap = false,
                maxLines = 1,
                overflow = TextOverflow.Clip,
                modifier = Modifier.drawWithContent {
                    clipRect(left = 0f, top = 0f, right = sweepX(), bottom = size.height) {
                        this@drawWithContent.drawContent()
                    }
                },
            )
        }
    }
}

@Composable
private fun IslandIcon(icon: ImageVector, size: Dp, onClick: () -> Unit) {
    Icon(
        imageVector = icon,
        contentDescription = null,
        tint = Color.White,
        modifier = Modifier
            .tap(onClick)
            .padding(8.dp)
            .size(size),
    )
}

/** clickable tanpa riak/abu-abu, karena overlay tidak punya MaterialTheme. */
@Composable
private fun Modifier.tap(onClick: () -> Unit): Modifier =
    clickable(
        interactionSource = remember { MutableInteractionSource() },
        indication = null,
        onClick = onClick,
    )

private fun formatTime(ms: Long): String {
    val total = (ms / 1000).coerceAtLeast(0)
    return "%d:%02d".format(total / 60, total % 60)
}
