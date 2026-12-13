package com.music.bitchord

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager

/**
 * The home-screen icon choices. Each is an `<activity-alias>` in the manifest
 * carrying the launcher intent filter; exactly one is enabled at a time.
 *
 * Only two are left: the app's own icon and a monochrome one. The 22 glass and
 * neon styles were removed to keep the APK small. [ensureLauncherEntry] repairs
 * an install that still has one of those styles enabled, because that alias no
 * longer exists in the manifest and Android would otherwise leave the app with
 * no launcher entry at all after the update.
 */
enum class AppIcon(val alias: String, val iconRes: Int, val labelRes: Int, val previewRes: Int? = null) {
    Default("LauncherDefault", R.mipmap.ic_launcher, R.string.app_icon_default),
    Monochrome("LauncherMonochrome", R.mipmap.ic_monochrome, R.string.app_icon_monochrome);

    private fun component(context: Context) =
        ComponentName(context.packageName, "com.music.bitchord.$alias")

    companion object {
        fun current(context: Context): AppIcon {
            val pm = context.packageManager
            return entries.firstOrNull {
                pm.getComponentEnabledSetting(it.component(context)) ==
                    PackageManager.COMPONENT_ENABLED_STATE_ENABLED
            } ?: Default
        }

        /** Enables [icon] before disabling the rest so there is never a moment with no launcher entry. */
        fun apply(context: Context, icon: AppIcon) {
            val pm = context.packageManager
            pm.setComponentEnabledSetting(
                icon.component(context),
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                PackageManager.DONT_KILL_APP,
            )
            entries.filter { it != icon }.forEach {
                pm.setComponentEnabledSetting(
                    it.component(context),
                    PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                    PackageManager.DONT_KILL_APP,
                )
            }
        }

        /**
         * Puts the default icon back when the package has no launcher entry.
         *
         * A build before the icon styles were removed could have left one of
         * those aliases enabled. That alias is gone from the manifest now, and
         * the enable flag went with it, so the app would be installed but not
         * reachable from the home screen. Asked of the launcher list rather than
         * of a remembered choice: it repairs exactly the broken case and does
         * nothing on a normal install.
         */
        fun ensureLauncherEntry(context: Context) {
            val query = Intent(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_LAUNCHER)
                .setPackage(context.packageName)
            val entries = context.packageManager.queryIntentActivities(query, 0)
            if (entries.isEmpty()) apply(context, Default)
        }
    }
}
