@file:OptIn(ExperimentalMaterial3Api::class)

package com.surge.dm.ui

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.surge.dm.data.Prefs
import com.surge.dm.data.SoundFormat
import com.surge.dm.data.StreamPick

/** The kind of file and the kbps for songs. Surge remembers them for the next time. */
@Stable
object SoundChoice {
    /** Read along with the settings, so that the screen notices when they change. */
    private var changes by mutableIntStateOf(0)

    private fun rate(f: SoundFormat) = when (f) { SoundFormat.M4A -> Prefs.m4aRate; SoundFormat.OPUS -> Prefs.opusRate; SoundFormat.MP3 -> Prefs.mp3Rate }

    /** The choice among [offered], or what comes closest to it. */
    fun of(offered: List<StreamPick>): StreamPick? {
        if (changes < 0) return null
        val same = offered.filter { it.format?.name == Prefs.soundFormat.value }.ifEmpty { offered.filter { it.format == offered.firstOrNull()?.format } }
        val wish = same.firstOrNull()?.format?.let { rate(it).value } ?: return offered.firstOrNull()
        return same.minByOrNull { kotlin.math.abs((if (it.kbps == SoundFormat.BEST) it.format!!.rates.first() else it.kbps) - wish) }
    }

    fun choose(f: SoundFormat) { Prefs.soundFormat.set(f.name); changes++ }
    /** Whoever takes the best of what is [offered] wants the best of the next song too, whatever that is. */
    fun choose(f: SoundFormat, kbps: Int, offered: List<StreamPick>) { rate(f).set(if (kbps == offered.maxOf { it.kbps }) SoundFormat.BEST else kbps); choose(f) }
}

/** "Audio options": which kind of file sound is saved as, and how good. [scope] says what they count for, if that isn't plain to see. */
@Composable
fun SoundOptions(offered: List<StreamPick>, modifier: Modifier = Modifier, scope: String? = null) {
    val now = SoundChoice.of(offered) ?: return
    val format = now.format ?: return
    val kinds = offered.mapNotNull { it.format }.distinct()
    val rates = offered.filter { it.format == format }
    Column(modifier.fillMaxWidth().animateContentSize()) {
        Row(Modifier.padding(start = 4.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.GraphicEq, null, Modifier.size(22.dp), tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(10.dp))
            Column {
                Text("Audio options", style = MaterialTheme.typography.titleMedium)
                if (scope != null) Text(scope, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Heading("Format")
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            kinds.forEachIndexed { i, k ->
                SegmentedButton(selected = k == format, onClick = { SoundChoice.choose(k) }, shape = SegmentedButtonDefaults.itemShape(i, kinds.size)) { Text(k.label) }
            }
        }
        Heading("Quality in kbps", Modifier.padding(top = 10.dp))
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            rates.forEachIndexed { i, r ->
                SegmentedButton(
                    selected = r.kbps == now.kbps, onClick = { SoundChoice.choose(format, r.kbps, rates) },
                    shape = SegmentedButtonDefaults.itemShape(i, rates.size), icon = {},
                ) { Text(if (r.kbps == SoundFormat.BEST) "Best" else "${r.kbps}", maxLines = 1) }
            }
        }
        val best = if (rates.any { it.kbps == SoundFormat.BEST }) " The best is about ${format.rates.first()} kbps for most songs." else ""
        Text(
            when (format) {
                SoundFormat.M4A -> "The original sound. Plays everywhere.$best"
                SoundFormat.OPUS -> "The original sound in a newer kind of file. Some older players and car radios can't play it.$best"
                SoundFormat.MP3 -> "Plays everywhere. Made from the original of about 130 kbps, so a higher number mostly makes a bigger file."
            },
            // Room for two lines at all times, so nothing moves when another format is tapped.
            minLines = 2,
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 4.dp, top = 8.dp),
        )
    }
}

@Composable
private fun Heading(text: String, modifier: Modifier = Modifier) =
    Text(text, modifier.padding(start = 4.dp, bottom = 4.dp), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
