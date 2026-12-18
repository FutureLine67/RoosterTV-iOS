package com.nuvio.app.core.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.painterResource

internal enum class RoosterReaction { Connection, Playback, Missing, EmptyLibrary, Service, Unexpected }

@Composable
internal fun RoosterArt(reaction: RoosterReaction) {
    val artwork = when (reaction) {
        RoosterReaction.Connection -> Res.drawable.rooster_nervous
        RoosterReaction.Playback -> Res.drawable.rooster_shocked
        RoosterReaction.Missing -> Res.drawable.rooster_confused
        RoosterReaction.EmptyLibrary -> Res.drawable.rooster_sad
        RoosterReaction.Service -> Res.drawable.rooster_sleepy
        RoosterReaction.Unexpected -> Res.drawable.rooster_dizzy
    }
    Image(painterResource(artwork), contentDescription = null, modifier = Modifier.size(80.dp))
}
