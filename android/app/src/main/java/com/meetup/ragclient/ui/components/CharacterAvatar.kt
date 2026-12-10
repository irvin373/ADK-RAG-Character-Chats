package com.meetup.ragclient.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade
import kotlin.math.abs

private data class MonogramColors(
    val container: Color,
    val content: Color,
)

private val MonogramPalette = listOf(
    MonogramColors(container = Color(0xFF2B4C7E), content = Color(0xFFEAF1FF)),
    MonogramColors(container = Color(0xFF6B3E52), content = Color(0xFFFFECF2)),
    MonogramColors(container = Color(0xFF2F5E4E), content = Color(0xFFE6FAEE)),
    MonogramColors(container = Color(0xFF6A4E23), content = Color(0xFFFFF3DC)),
    MonogramColors(container = Color(0xFF4B3D78), content = Color(0xFFF0ECFF)),
    MonogramColors(container = Color(0xFF753B34), content = Color(0xFFFFECEA)),
    MonogramColors(container = Color(0xFF245D6B), content = Color(0xFFE3F9FF)),
    MonogramColors(container = Color(0xFF4F5D2F), content = Color(0xFFF2F9E3)),
)

private fun extractInitials(displayName: String): String {
    val parts = displayName
        .trim()
        .split(Regex("\\s+"))
        .filter { it.isNotEmpty() }
    return when {
        parts.isEmpty() -> "?"
        parts.size == 1 -> parts[0].take(1).uppercase()
        else -> "${parts.first().first()}${parts.last().first()}".uppercase()
    }
}

private fun monogramColorsFor(displayName: String): MonogramColors {
    val normalized = displayName.trim().lowercase()
    if (normalized.isEmpty()) return MonogramPalette.first()
    val index = abs(normalized.hashCode()) % MonogramPalette.size
    return MonogramPalette[index]
}

private fun String?.toHttpUrlOrNull(): String? {
    val trimmed = this?.trim() ?: return null
    val isHttp = trimmed.startsWith("http://", ignoreCase = true) ||
        trimmed.startsWith("https://", ignoreCase = true)
    return trimmed.takeIf { isHttp }
}

/**
 * Reusable circular avatar rendering either a remote portrait via Coil [AsyncImage]
 * or a deterministic Material 3 monogram circle derived from [displayName].
 */
@Composable
fun CharacterAvatar(
    displayName: String,
    portraitAsset: String?,
    size: Dp,
    modifier: Modifier = Modifier,
) {
    val imageUrl = remember(portraitAsset) { portraitAsset.toHttpUrlOrNull() }
    val monogram = remember(displayName) { extractInitials(displayName) }
    val colors = remember(displayName) { monogramColorsFor(displayName) }
    var imageFailed by remember(imageUrl) { mutableStateOf(false) }

    Box(
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .background(colors.container)
            .semantics { contentDescription = displayName },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = monogram,
            color = colors.content,
            style = MaterialTheme.typography.titleMedium.copy(
                fontSize = (size.value * 0.38f).coerceAtLeast(11f).sp,
                fontWeight = FontWeight.SemiBold,
            ),
            maxLines = 1,
        )

        if (imageUrl != null && !imageFailed) {
            AsyncImage(
                model = ImageRequest.Builder(LocalContext.current)
                    .data(imageUrl)
                    .crossfade(true)
                    .build(),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                onError = { imageFailed = true },
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

@Preview(showBackground = true)
@Composable
private fun CharacterAvatarPreview() {
    MaterialTheme {
        Surface {
            Row(
                modifier = Modifier.padding(16.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                CharacterAvatar(displayName = "Edward", portraitAsset = null, size = 48.dp)
                CharacterAvatar(displayName = "Alphonse Elric", portraitAsset = "edward.png", size = 48.dp)
                CharacterAvatar(displayName = "Alex Morgan", portraitAsset = "", size = 48.dp)
            }
        }
    }
}
