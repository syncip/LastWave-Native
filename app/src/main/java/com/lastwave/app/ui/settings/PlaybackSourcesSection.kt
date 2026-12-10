package com.lastwave.app.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.lastwave.app.R
import com.lastwave.app.data.local.PlaybackSource
import com.lastwave.app.data.local.PlaybackSourceKind

/**
 * YouTube Music and TIDAL as an ordered checklist: the first enabled source
 * that has the song plays it.
 */
@Composable
internal fun PlaybackSourcesSection(
    sources: List<PlaybackSource>,
    onChange: (List<PlaybackSource>) -> Unit,
    tidal: TidalAccountViewModel = hiltViewModel(),
) {
    val session by tidal.session.collectAsStateWithLifecycle()

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        SectionLabel(stringResource(R.string.settings_section_playback_sources))
        SettingsGroup(rowCount = sources.size) { index, position ->
            val source = sources[index]
            val title = when (source.kind) {
                PlaybackSourceKind.YOUTUBE -> stringResource(R.string.source_youtube)
                PlaybackSourceKind.TIDAL -> stringResource(R.string.source_tidal)
            }
            val subtitle = when (source.kind) {
                PlaybackSourceKind.YOUTUBE -> stringResource(R.string.source_youtube_sub)
                PlaybackSourceKind.TIDAL -> session?.let { stringResource(R.string.source_tidal_sub, it.username.ifBlank { "TIDAL" }, it.countryCode) }
                    ?: stringResource(R.string.source_tidal_signed_out)
            }
            // The last enabled source stays on: with none, nothing could play.
            val canToggle = !source.enabled || sources.count { it.enabled } > 1
            SourceRow(
                title = title,
                subtitle = subtitle,
                checked = source.enabled,
                canToggle = canToggle,
                position = position,
                onToggle = { onChange(sources.toMutableList().also { it[index] = source.copy(enabled = !source.enabled) }) },
                onUp = if (index > 0) { { onChange(sources.swap(index, index - 1)) } } else null,
                onDown = if (index < sources.lastIndex) { { onChange(sources.swap(index, index + 1)) } } else null,
            )
        }
        Text(
            stringResource(R.string.source_order_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
        )
    }
}

@Composable
private fun SourceRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    canToggle: Boolean,
    position: GroupPosition,
    onToggle: () -> Unit,
    onUp: (() -> Unit)?,
    onDown: (() -> Unit)?,
) {
    Card(
        shape = groupShape(position),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .clickable(enabled = canToggle, onClick = onToggle)
                .padding(start = 4.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Checkbox(checked = checked, enabled = canToggle, onCheckedChange = { onToggle() })
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium, maxLines = 1)
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            IconButton(onClick = { onUp?.invoke() }, enabled = onUp != null) {
                Icon(Icons.Filled.KeyboardArrowUp, contentDescription = stringResource(R.string.source_move_up, title))
            }
            IconButton(onClick = { onDown?.invoke() }, enabled = onDown != null) {
                Icon(Icons.Filled.KeyboardArrowDown, contentDescription = stringResource(R.string.source_move_down, title))
            }
        }
    }
}

private fun List<PlaybackSource>.swap(a: Int, b: Int): List<PlaybackSource> =
    toMutableList().also { val t = it[a]; it[a] = it[b]; it[b] = t }
