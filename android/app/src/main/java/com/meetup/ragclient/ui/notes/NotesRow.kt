package com.meetup.ragclient.ui.notes

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.meetup.ragclient.domain.logic.formatCharacterNoteText
import com.meetup.ragclient.domain.logic.noteToneMeta
import com.meetup.ragclient.domain.model.CharacterNote
import com.meetup.ragclient.domain.model.NoteKind
import com.meetup.ragclient.domain.model.NoteTone
import com.meetup.ragclient.domain.model.UserNote
import com.meetup.ragclient.ui.components.CharacterAvatar
import kotlin.time.Duration.Companion.hours
import kotlinx.datetime.Instant

/**
 * Horizontal notes strip at the top of Chats, starting with "Your note" followed by
 * live character notes (V9 / C11 / AC11).
 */
@Composable
fun NotesRow(
    myNote: UserNote?,
    characterNotes: List<CharacterNote>,
    userDisplayName: String? = null,
    userAvatarUrl: String? = null,
    onMyNoteClick: () -> Unit,
    onCharacterNoteClick: (CharacterNote) -> Unit,
    modifier: Modifier = Modifier,
) {
    LazyRow(
        modifier = modifier.fillMaxWidth(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "my-note") {
            MyNoteBubbleItem(
                myNote = myNote,
                userDisplayName = userDisplayName ?: "You",
                userAvatarUrl = userAvatarUrl,
                onClick = onMyNoteClick,
            )
        }

        items(
            items = characterNotes,
            key = { it.id },
        ) { note ->
            CharacterNoteBubbleItem(
                note = note,
                onClick = { onCharacterNoteClick(note) },
            )
        }
    }
}

@Composable
private fun MyNoteBubbleItem(
    myNote: UserNote?,
    userDisplayName: String,
    userAvatarUrl: String?,
    onClick: () -> Unit,
) {
    NoteColumnShell(
        label = "Your note",
        avatarDisplayName = userDisplayName,
        avatarAsset = userAvatarUrl,
        badgeContent = if (myNote?.answered == true) {
            {
                Icon(
                    imageVector = Icons.Rounded.CheckCircle,
                    contentDescription = "Answered",
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .size(18.dp)
                        .background(MaterialTheme.colorScheme.surface, CircleShape),
                )
            }
        } else {
            null
        },
        onClick = onClick,
    ) {
        val hasNote = myNote != null
        Surface(
            shape = RoundedCornerShape(14.dp),
            color = if (hasNote) {
                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.72f)
            } else {
                MaterialTheme.colorScheme.surfaceContainerHigh
            },
            border = BorderStroke(
                width = 1.dp,
                color = if (hasNote) {
                    MaterialTheme.colorScheme.primary.copy(alpha = 0.3f)
                } else {
                    MaterialTheme.colorScheme.outlineVariant
                },
            ),
            shadowElevation = if (hasNote) 1.dp else 0.dp,
        ) {
            Text(
                text = myNote?.body ?: "+ Your note",
                style = MaterialTheme.typography.labelSmall,
                color = if (hasNote) {
                    MaterialTheme.colorScheme.onPrimaryContainer
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                fontWeight = if (hasNote) FontWeight.Medium else FontWeight.Normal,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
            )
        }
    }
}

@Composable
private fun CharacterNoteBubbleItem(
    note: CharacterNote,
    onClick: () -> Unit,
) {
    val toneMeta = note.tone?.let(::noteToneMeta)
    val toneColor = toneMeta?.let { Color(it.accentHex) }

    NoteColumnShell(
        label = note.characterName,
        avatarDisplayName = note.characterName,
        avatarAsset = note.portraitAsset,
        badgeContent = toneMeta?.let { meta ->
            {
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, Color(meta.accentHex).copy(alpha = 0.45f)),
                ) {
                    Text(
                        text = meta.badgeEmoji,
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.padding(horizontal = 3.dp, vertical = 1.dp),
                    )
                }
            }
        },
        onClick = onClick,
    ) {
        Surface(
            shape = RoundedCornerShape(14.dp),
            color = toneColor?.copy(alpha = 0.14f) ?: MaterialTheme.colorScheme.surfaceContainerHigh,
            border = BorderStroke(
                width = 1.dp,
                color = toneColor?.copy(alpha = 0.38f)
                    ?: MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f),
            ),
            shadowElevation = 1.dp,
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
            ) {
                if (note.kind == NoteKind.MUSIC) {
                    Icon(
                        imageVector = Icons.Rounded.MusicNote,
                        contentDescription = "Music note",
                        tint = toneColor ?: MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(13.dp),
                    )
                    Spacer(modifier = Modifier.width(3.dp))
                }
                Text(
                    text = formatCharacterNoteText(note),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun NoteColumnShell(
    label: String,
    avatarDisplayName: String,
    avatarAsset: String?,
    badgeContent: (@Composable () -> Unit)?,
    onClick: () -> Unit,
    bubbleContent: @Composable () -> Unit,
) {
    Column(
        modifier = Modifier
            .width(86.dp)
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp),
            contentAlignment = Alignment.BottomCenter,
        ) {
            bubbleContent()
        }

        Spacer(modifier = Modifier.height(6.dp))

        Box(contentAlignment = Alignment.BottomEnd) {
            CharacterAvatar(
                displayName = avatarDisplayName,
                portraitAsset = avatarAsset,
                size = 54.dp,
            )
            if (badgeContent != null) {
                badgeContent()
            }
        }

        Spacer(modifier = Modifier.height(6.dp))

        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
        )
    }
}

@Preview(showBackground = true)
@Composable
private fun NotesRowPreview() {
    val now = Instant.parse("2026-12-03T12:00:00Z")
    MaterialTheme {
        Surface {
            NotesRow(
                myNote = UserNote(
                    id = "u1",
                    body = "coffee before midnight",
                    postedAt = now,
                    expiresAt = now + 24.hours,
                    answered = true,
                ),
                characterNotes = listOf(
                    CharacterNote(
                        id = "n1",
                        characterId = "c1",
                        characterSlug = "edward",
                        characterName = "Edward",
                        kind = NoteKind.TEXT,
                        body = "ledgers never lie",
                        postedAt = now,
                        tone = NoteTone.MUNDANE,
                    ),
                    CharacterNote(
                        id = "n2",
                        characterId = "c2",
                        characterSlug = "alphonse",
                        characterName = "Alphonse",
                        kind = NoteKind.MUSIC,
                        songTitle = "After Hours",
                        artist = "The Weeknd",
                        postedAt = now,
                        tone = NoteTone.DRAMA,
                    ),
                ),
                userDisplayName = "Alex",
                onMyNoteClick = {},
                onCharacterNoteClick = {},
            )
        }
    }
}
