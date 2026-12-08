package com.minimumviablegrind.millstone.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.minimumviablegrind.millstone.MillstoneApplication
import com.minimumviablegrind.millstone.R
import com.minimumviablegrind.millstone.device.WallpaperAccess

@Composable
internal fun DeviceSettings(app: MillstoneApplication, dndAccess: Boolean) {
    val wallpaper by app.wallpaperAccess.collectAsStateWithLifecycle()
    val network by app.networkObservation.collectAsStateWithLifecycle()
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(stringResource(R.string.device_settings), style = MaterialTheme.typography.titleLarge)
        wallpaper?.let {
            Text(stringResource(when (it) {
                WallpaperAccess.Allowed -> R.string.device_wallpaper_allowed
                WallpaperAccess.Unsupported -> R.string.device_wallpaper_unsupported
                WallpaperAccess.Denied -> R.string.device_wallpaper_denied
            }))
        }
        network?.let { Text(stringResource(if (it) R.string.device_network_allowed else R.string.device_network_unavailable)) }
        Text(stringResource(if (dndAccess) R.string.device_dnd_allowed else R.string.device_dnd_unavailable))
        Text(stringResource(R.string.device_audio_visible))
    }
}
