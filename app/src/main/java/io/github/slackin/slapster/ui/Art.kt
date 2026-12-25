package io.github.slackin.slapster.ui

import androidx.annotation.DrawableRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.slackin.slapster.SlapsterApplication
import io.github.slackin.slapster.art.ArtSource

/** Shows [placeholder] until there is a picture, or if there is none. [size] is in pixels. */
@Composable
fun Art(art: ArtSource?, size: Int, @DrawableRes placeholder: Int, modifier: Modifier = Modifier) {
    val loader = (LocalContext.current.applicationContext as SlapsterApplication).art
    val version by loader.version.collectAsStateWithLifecycle()
    val bitmap by produceState(art?.let { loader.cached(it, size) }, art, size, version) {
        value = art?.let { loader.load(it, size) }
    }
    Box(
        modifier
            .clip(RoundedCornerShape(6.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHighest),
        contentAlignment = Alignment.Center,
    ) {
        val shown = bitmap
        if (shown == null) {
            Icon(painterResource(placeholder), null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            Image(shown.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        }
    }
}
