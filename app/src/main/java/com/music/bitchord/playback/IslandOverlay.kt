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
import androidx.compose.foundation.layout.width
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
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
import com.music.bitchord.data.lyrics.LyricLine
import com.music.bitchord.data.lyrics.LyricsRepository
import com.music.bitchord.data.settings.AppSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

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
private const val WINDOW_EXPANDED_DP = 230
private const val COLLAPSE_SETTLE_MS = 450L

/** Berapa lama kartu yang terbuka dibiarkan sebelum menciut sendiri. */
private const val AUTO_COLLAPSE_MS = 6000L

private data class IslandUi(
    val title: String = "",
    val artist: String = "",
    val playing: Boolean = false,
    /** Uri atau ByteArray; keduanya bisa langsung dimakan Coil. */
    val artwork: Any? = null,
    /** Baris lirik saat ini, null kalau belum ada lirik. */
    val lyric: String? = null,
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

    // Lirik: utamanya dari PlaybackService (subtitle). Kalau sampai 3 detik
    // service belum memberi lirik, overlay mengambil sendiri sebagai cadangan.
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var base = IslandUi()
    private var serviceLyric: String? = null
    private var ownLyric: String? = null
    private var ownLines: List<LyricLine>? = null
    private var trackId: String? = null
    private var fetchJob: Job? = null
    private var tickJob: Job? = null

    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) = update(player)
    }

    /** Panggil di AKHIR PlaybackService.onCreate() (atau Application.onCreate seperti sekarang). */
    fun start(context: Context) {
        val app = context.applicationContext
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
            tickJob?.cancel()
            tickJob = scope.launch {
                while (isActive) {
                    tick()
                    delay(400)
                }
            }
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
        tickJob?.cancel()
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
            ownLyric = null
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
        ui.value = base.copy(lyric = serviceLyric ?: ownLyric)
    }

    /** Cadangan: ambil lirik sendiri kalau service belum memberi lirik setelah 3 detik. */
    private fun fetchOwnLyrics(p: Player) {
        fetchJob?.cancel()
        val item = p.currentMediaItem ?: return
        val id = item.mediaId
        val title = item.mediaMetadata.title?.toString().orEmpty()
        if (title.isBlank()) return
        val artist = (item.mediaMetadata.artist ?: item.mediaMetadata.albumArtist)?.toString().orEmpty()
        val album = item.mediaMetadata.albumTitle?.toString()
        fetchJob = scope.launch {
            delay(3000)
            if (serviceLyric != null || trackId != id) return@launch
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
                tick()
            }
        }
    }

    /** Cari baris lirik cadangan yang sesuai posisi lagu sekarang. */
    private fun tick() {
        val c = controller ?: return
        val lines = ownLines
        if (lines.isNullOrEmpty() || serviceLyric != null || !c.isPlaying) return
        val pos = c.currentPosition
        val line = lines.lastOrNull { it.timeMs <= pos }
        val text = line?.takeIf { !it.isGap && it.text.isNotBlank() }?.text
        if (text != ownLyric) {
            ownLyric = text
            publish()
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
                Island(
                    s = ui.value,
                    onPrev = { controller?.seekToPreviousMediaItem() },
                    onToggle = { controller?.let { if (it.isPlaying) it.pause() else it.play() } },
                    onNext = { controller?.seekToNextMediaItem() },
                    onSeek = { controller?.seekTo(it) },
                    progress = {
                        controller?.let { c ->
                            c.currentPosition to (c.duration.takeIf { d -> d != C.TIME_UNSET && d > 0 } ?: 0L)
                        } ?: (0L to 0L)
                    },
                    onWindowExpanded = { applyWindow(it) },
                    onVisible = { applyTouchable(it) },
                )
            }
        }
        density = app.resources.displayMetrics.density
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
            y = (8 * density).toInt()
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

    private fun applyWindow(expanded: Boolean) {
        val v = view ?: return
        val lp = params ?: return
        val h = ((if (expanded) WINDOW_EXPANDED_DP else WINDOW_COLLAPSED_DP) * density).toInt()
        if (lp.height == h) return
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
    onPrev: () -> Unit,
    onToggle: () -> Unit,
    onNext: () -> Unit,
    onSeek: (Long) -> Unit,
    progress: () -> Pair<Long, Long>,
    onWindowExpanded: (Boolean) -> Unit,
    onVisible: (Boolean) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    // Naik setiap kali pengguna menyentuh sesuatu di kartu, supaya timer
    // menciut otomatis mulai dari awal.
    var touch by remember { mutableIntStateOf(0) }

    LaunchedEffect(expanded, touch) {
        if (expanded) {
            delay(AUTO_COLLAPSE_MS)
            expanded = false
        }
    }

    // Jendela dikecilkan lagi hanya setelah animasi menutup selesai.
    LaunchedEffect(expanded) {
        if (!expanded) {
            delay(COLLAPSE_SETTLE_MS)
            onWindowExpanded(false)
        }
    }

    val visible = s.title.isNotEmpty() && (s.playing || expanded)
    LaunchedEffect(visible) { onVisible(visible) }
    if (!visible) return

    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
    Box(
        Modifier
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
                onCollapse = { expanded = false },
                onInteract = { touch++ },
                onPrev = onPrev,
                onToggle = onToggle,
                onNext = onNext,
                onSeek = onSeek,
                progress = progress,
            )
        } else {
            // Tidak disentuh: hanya lirik. Belum ada lirik: cukup not kecil.
            Box(
                Modifier
                    .tap {
                        // Jendela dibesarkan dulu, baru kartu mengembang.
                        onWindowExpanded(true)
                        expanded = true
                    }
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                Crossfade(targetState = s.lyric ?: "\u266A", label = "island-lyric") { text ->
                    BasicText(
                        text = text,
                        style = TextStyle(color = Color.White, fontSize = 13.sp),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.widthIn(min = 24.dp, max = 260.dp),
                    )
                }
            }
        }
    }
    }
}

@Composable
private fun ExpandedCard(
    s: IslandUi,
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
    // Posisi jari saat menggeser bar (0..1); null kalau tidak sedang digeser.
    var dragging by remember { mutableStateOf<Float?>(null) }

    // Baca posisi sambil kartu terbuka dan lagu berjalan; saat jeda cukup sekali.
    LaunchedEffect(s.playing, s.title) {
        while (true) {
            if (dragging == null) {
                val (p, d) = progress()
                pos = p
                dur = d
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

        if (s.lyric != null) {
            Spacer(Modifier.height(8.dp))
            Crossfade(targetState = s.lyric, label = "island-card-lyric") { text ->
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
