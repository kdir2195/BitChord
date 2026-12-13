package com.music.bitchord.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.bitchord.R
import com.music.bitchord.ui.icons.SfIcons
import com.music.bitchord.wear.WatchAppStatus
import com.music.bitchord.wear.WatchEntry
import com.music.bitchord.wear.WatchInstaller
import com.music.bitchord.wear.WatchUpdateState

/**
 * Settings' way in: one row, with what is true of the watches right now on the
 * right, opening [WearOsScreen].
 */
@Composable
internal fun WearOsSettingsRow(onClick: () -> Unit) {
    val context = LocalContext.current
    val watches by WatchInstaller.watches.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { WatchInstaller.refresh(context) }
    val list = watches.orEmpty()
    SettingsRow(
        icon = SfIcons.Watch,
        title = stringResource(R.string.wear_os_section),
        value = when {
            watches == null -> null
            list.isEmpty() -> stringResource(R.string.wear_os_value_none)
            list.any { it.status == WatchAppStatus.UPDATE_AVAILABLE } -> stringResource(R.string.wear_os_update_available)
            list.any { it.status == WatchAppStatus.NOT_INSTALLED } -> stringResource(R.string.wear_os_value_not_installed)
            list.all { it.status == WatchAppStatus.UP_TO_DATE } -> stringResource(R.string.wear_os_value_up_to_date)
            else -> null
        },
        onClick = onClick,
    )
}

/**
 * Settings → BitChord for Wear OS, a page of its own: every watch paired with
 * this phone, whether it has this build of BitChord, and the one action that
 * makes it so.
 *
 * A watch without BitChord is told where to get it rather than installed from
 * here: that path needed an ADB client and was removed from this build.
 */
@Composable
fun WearOsScreen(contentPadding: PaddingValues, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val watches by WatchInstaller.watches.collectAsStateWithLifecycle()
    val update by WatchInstaller.update.collectAsStateWithLifecycle()

    LaunchedEffect(Unit) { WatchInstaller.refresh(context) }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(contentPadding),
    ) {
        SettingsPageTitle(stringResource(R.string.wear_os_page_title))

        SettingsGroup(header = stringResource(R.string.wear_os_your_watches)) {
            val list = watches
            when {
                list == null -> SettingsRow(
                    icon = SfIcons.Watch,
                    title = stringResource(R.string.wear_os_looking),
                )
                list.isEmpty() -> SettingsRow(
                    icon = SfIcons.Watch,
                    title = stringResource(R.string.wear_os_no_watch),
                    subtitle = stringResource(R.string.wear_os_no_watch_subtitle),
                )
                else -> list.forEachIndexed { index, watch ->
                    if (index > 0) RowDivider()
                    WatchRow(
                        watch = watch,
                        update = update,
                        onUpdate = { WatchInstaller.sendUpdate(context, watch.nodeId) },
                    )
                }
            }
        }
    }
}

@Composable
private fun WatchRow(
    watch: WatchEntry,
    update: WatchUpdateState,
    onUpdate: () -> Unit,
) {
    val mine = when (update) {
        is WatchUpdateState.Sending -> update.nodeId == watch.nodeId
        is WatchUpdateState.Sent -> update.nodeId == watch.nodeId
        is WatchUpdateState.Failed -> update.nodeId == watch.nodeId
        WatchUpdateState.Idle -> false
    }
    val subtitle = when {
        mine && update is WatchUpdateState.Sending -> stringResource(R.string.wear_os_sending)
        mine && update is WatchUpdateState.Sent && watch.status != WatchAppStatus.UP_TO_DATE ->
            stringResource(R.string.wear_os_sent)
        mine && update is WatchUpdateState.Failed -> stringResource(R.string.wear_os_send_failed, update.reason)
        else -> when (watch.status) {
            WatchAppStatus.CHECKING -> stringResource(R.string.wear_os_checking)
            WatchAppStatus.NOT_INSTALLED -> stringResource(R.string.wear_os_not_installed)
            WatchAppStatus.UP_TO_DATE -> stringResource(R.string.wear_os_up_to_date, watch.versionName.orEmpty())
            WatchAppStatus.UPDATE_AVAILABLE -> stringResource(R.string.wear_os_update_available)
            WatchAppStatus.UNKNOWN -> stringResource(R.string.wear_os_unknown)
        }
    }
    SettingsRow(
        icon = SfIcons.Watch,
        title = watch.name,
        subtitle = subtitle,
        trailing = {
            when {
                mine && update is WatchUpdateState.Sending || watch.status == WatchAppStatus.CHECKING ->
                    CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                watch.status == WatchAppStatus.UPDATE_AVAILABLE || watch.status == WatchAppStatus.UNKNOWN ->
                    ActionPill(stringResource(R.string.wear_os_update), onUpdate)
                else -> Icon(
                    SfIcons.Check,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
            }
        },
    )
}

/** The trailing action, as the App Store draws UPDATE: a small filled capsule. */
@Composable
private fun ActionPill(text: String, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.primary)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 6.dp),
    ) {
        Text(
            text = text.uppercase(),
            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
            color = MaterialTheme.colorScheme.onPrimary,
        )
    }
}

/** The page's one big action: full width, fully rounded. */
@Composable
internal fun PrimaryButton(text: String, enabled: Boolean, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(50.dp)
            .alpha(if (enabled) 1f else 0.35f)
            .clip(RoundedCornerShape(25.dp))
            .background(MaterialTheme.colorScheme.primary)
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
            color = MaterialTheme.colorScheme.onPrimary,
        )
    }
}
