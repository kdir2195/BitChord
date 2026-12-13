package com.music.bitchord.wear

import android.content.Context
import android.net.Uri
import android.util.Log
import com.google.android.gms.tasks.Tasks
import com.google.android.gms.wearable.ChannelClient
import com.google.android.gms.wearable.DataMapItem
import com.google.android.gms.wearable.PutDataRequest
import com.google.android.gms.wearable.Wearable
import androidx.wear.remote.interactions.RemoteActivityHelper
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.concurrent.TimeUnit
import com.music.bitchord.wear.WearProtocol as P

/**
 * Settings → "BitChord for Wear OS": which watches have BitChord, whether it is
 * this phone's build, and putting it there without a computer.
 *
 * The phone APK carries the watch APK of the same flavor and signing key
 * (`assets/wear/`, see app/build.gradle.kts), so what it installs always pairs
 * with it and is always the matching version.
 *
 * Updates go over the Wearable channel to the watch app already there, which
 * hands them to its own package installer — see the watch's SelfUpdate. Play
 * services carries the bytes, not this process.
 *
 * The first install over ADB (libadb, a Wireless debugging pairing code) was
 * removed to keep the APK smaller. A watch without BitChord has to get it from
 * the Play Store or from a computer now; a watch that already has it still
 * updates from here.
 */
object WatchInstaller {

    private const val TAG = "BitChordWear"
    private const val APK_ASSET = "wear/BitChordWear.apk"
    private const val SHA_ASSET = "wear/BitChordWear.sha256"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _watches = MutableStateFlow<List<WatchEntry>?>(null)

    /** Null until first looked for. */
    val watches: StateFlow<List<WatchEntry>?> = _watches.asStateFlow()

    private val _update = MutableStateFlow<WatchUpdateState>(WatchUpdateState.Idle)
    val update: StateFlow<WatchUpdateState> = _update.asStateFlow()

    /** Whether this build carries a watch APK at all (a `-Pbitchord.bundleWear=false` build doesn't). */
    fun available(context: Context): Boolean = bundledHash(context) != null

    private var cachedHash: String? = null

    private fun bundledHash(context: Context): String? = cachedHash ?: runCatching {
        context.assets.open(SHA_ASSET).bufferedReader().use { it.readText().trim() }
    }.getOrNull()?.also { cachedHash = it }

    // ---- What is on the watches ----

    fun refresh(context: Context) {
        val app = context.applicationContext
        scope.launch {
            val nodes = runCatching {
                Tasks.await(Wearable.getNodeClient(app).connectedNodes, 10, TimeUnit.SECONDS)
            }.getOrElse {
                // No Wear OS app on this phone at all.
                _watches.value = emptyList()
                return@launch
            }
            // Every watch is asked, whatever Play services' capability list
            // says: that list lags an install or an uninstall by minutes, and
            // only the app answering proves it is there.
            val known = _watches.value.orEmpty().associateBy { it.nodeId }
            _watches.value = nodes.map { node ->
                WatchEntry(
                    nodeId = node.id,
                    name = node.displayName,
                    status = known[node.id]?.status?.takeIf { it != WatchAppStatus.NOT_INSTALLED }
                        ?: WatchAppStatus.CHECKING,
                    versionName = known[node.id]?.versionName,
                )
            }
            nodes.forEach { node -> launch { ask(app, node.id) } }
        }
    }

    /** Asks one watch what it has and waits for the answer. */
    private suspend fun ask(app: Context, nodeId: String) {
        val askedAt = System.currentTimeMillis()
        runCatching {
            Tasks.await(
                Wearable.getMessageClient(app).sendMessage(nodeId, P.PATH_WATCH_INFO_REQUEST, ByteArray(0)),
                10, TimeUnit.SECONDS,
            )
        }
        val uri = Uri.Builder().scheme(PutDataRequest.WEAR_URI_SCHEME).authority(nodeId).path(P.PATH_WATCH_INFO).build()
        val answer = withTimeoutOrNull(12_000) {
            while (true) {
                val map = runCatching {
                    val items = Tasks.await(Wearable.getDataClient(app).getDataItems(uri), 5, TimeUnit.SECONDS)
                    val found = items.firstOrNull()?.let { DataMapItem.fromDataItem(it).dataMap }
                    items.release()
                    found
                }.getOrNull()
                // A fresh answer, not one left over from an earlier ask; the
                // watch keeps the phone's time, so a little slack is enough.
                if (map != null && map.getLong(P.KEY_POSITION_AT) >= askedAt - 5_000) return@withTimeoutOrNull map
                delay(500)
            }
            @Suppress("UNREACHABLE_CODE")
            null
        }
        // Just put there by this phone: a first answer can take a moment while
        // the new install settles, and "not installed" would be a lie meanwhile.
        if (answer == null && System.currentTimeMillis() - (installedAt[nodeId] ?: 0L) < SETTLE_MS) return
        val status = when {
            // Only an answer proves the app is there. Play services goes on
            // listing a watch's capabilities for a while after the app is
            // uninstalled, and offering Update to an empty watch is a channel
            // with nobody at the other end — it just times out.
            answer == null -> WatchAppStatus.NOT_INSTALLED
            answer.getString(P.KEY_APK_SHA256) == bundledHash(app) -> WatchAppStatus.UP_TO_DATE
            else -> WatchAppStatus.UPDATE_AVAILABLE
        }
        _watches.update { list ->
            list?.map {
                if (it.nodeId != nodeId) it else it.copy(status = status, versionName = answer?.getString(P.KEY_VERSION_NAME))
            }
        }
    }

    /** When this phone last installed onto each watch, by node. */
    private val installedAt = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private const val SETTLE_MS = 60_000L

    // ---- Updating a watch that has BitChord ----

    fun sendUpdate(context: Context, nodeId: String) {
        val app = context.applicationContext
        if (_update.value is WatchUpdateState.Sending) return
        _update.value = WatchUpdateState.Sending(nodeId)
        scope.launch {
            val result = runCatching {
                val apk = bundledApk(app)
                val client = Wearable.getChannelClient(app)
                val channel = Tasks.await(client.openChannel(nodeId, P.PATH_APK), 20, TimeUnit.SECONDS)
                val closed = CompletableDeferred<Int>()
                val callback = object : ChannelClient.ChannelCallback() {
                    override fun onOutputClosed(c: ChannelClient.Channel, closeReason: Int, appSpecificErrorCode: Int) {
                        if (c.path == channel.path) closed.complete(closeReason)
                    }
                }
                Tasks.await(client.registerChannelCallback(channel, callback), 10, TimeUnit.SECONDS)
                Tasks.await(client.sendFile(channel, Uri.fromFile(apk)), 20, TimeUnit.SECONDS)
                // A few MB over Bluetooth is a minute or so.
                val reason = withTimeoutOrNull(5 * 60_000) { closed.await() }
                runCatching { client.unregisterChannelCallback(channel, callback) }
                when (reason) {
                    ChannelClient.ChannelCallback.CLOSE_REASON_NORMAL -> Unit
                    null, ChannelClient.ChannelCallback.CLOSE_REASON_CONNECTION_TIMEOUT -> error("the watch didn’t answer")
                    ChannelClient.ChannelCallback.CLOSE_REASON_DISCONNECTED -> error("the watch disconnected")
                    else -> error("the transfer stopped ($reason)")
                }
            }
            if (result.isSuccess) openOnWatch(app, nodeId)
            _update.value = result.fold(
                onSuccess = { WatchUpdateState.Sent(nodeId) },
                onFailure = {
                    Log.w(TAG, "watch update failed", it)
                    WatchUpdateState.Failed(nodeId, it.message ?: it.javaClass.simpleName)
                },
            )
            // Give the watch a moment to install, then look again.
            delay(20_000)
            refresh(app)
        }
    }

    /**
     * Brings BitChord to the front on the watch, which is where Android's
     * install prompt can be shown: a background app may not open it itself,
     * and a Galaxy Watch gives the notification it falls back to no alert.
     */
    private fun openOnWatch(app: Context, nodeId: String) {
        val intent = android.content.Intent(android.content.Intent.ACTION_VIEW)
            .addCategory(android.content.Intent.CATEGORY_BROWSABLE)
            .setData(Uri.parse("bitchord-wear://${app.packageName}/update"))
        runCatching { RemoteActivityHelper(app).startRemoteActivity(intent, nodeId).get(15, TimeUnit.SECONDS) }
            .onFailure { Log.w(TAG, "couldn't open the watch app: ${it.message}") }
    }

    /** The bundled APK, as a file — sendFile wants one. */
    private fun bundledApk(app: Context): File {
        val target = File(app.cacheDir, "wear/BitChordWear.apk")
        val hash = bundledHash(app)
        val stamp = File(target.parentFile, "BitChordWear.sha256")
        if (target.exists() && stamp.exists() && stamp.readText() == hash) return target
        target.parentFile?.mkdirs()
        app.assets.open(APK_ASSET).use { input -> target.outputStream().use { input.copyTo(it) } }
        stamp.writeText(hash.orEmpty())
        return target
    }
}
