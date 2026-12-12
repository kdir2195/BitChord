package com.music.bitchord.playback

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * Tempat overlay lirik berada, sebagai geseran dalam dp dari lokasi bawaannya
 * (tengah atas layar). 0, 0 berarti bawaan.
 *
 * Disimpan di prefs sendiri, terpisah dari AppSettings, supaya overlay bisa
 * mengingat posisinya tanpa menyentuh setelan utama app.
 */
object OverlayPosition {

    private const val PREFS = "lyric_overlay_position"
    private const val KEY_X = "offset_x"
    private const val KEY_Y = "offset_y"

    private var prefs: SharedPreferences? = null

    /** Geseran mendatar dari garis tengah. */
    val x = MutableStateFlow(0f)

    /** Geseran ke bawah dari tepi atas. */
    val y = MutableStateFlow(0f)

    /** Baca posisi tersimpan. Aman dipanggil berulang. */
    fun init(context: Context) {
        if (prefs != null) return
        val p = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs = p
        x.value = p.getFloat(KEY_X, 0f)
        y.value = p.getFloat(KEY_Y, 0f)
    }

    /** Simpan posisi baru. Dipanggil setelah jari dilepas. */
    fun save(newX: Float, newY: Float) {
        if (x.value == newX && y.value == newY) return
        x.value = newX
        y.value = newY
        prefs?.edit()?.putFloat(KEY_X, newX)?.putFloat(KEY_Y, newY)?.apply()
    }

    /** Kembalikan ke lokasi bawaan. */
    fun reset() = save(0f, 0f)
}
