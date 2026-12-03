package com.meetup.ragclient.domain.model

import kotlinx.datetime.Instant
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Format of a character note (`text` vs `music`). */
@Serializable
enum class NoteKind {
    @SerialName("text")
    TEXT,

    @SerialName("music")
    MUSIC,
}

/** Emotional tone associated with a character note's social event. */
@Serializable
enum class NoteTone {
    @SerialName("drama")
    DRAMA,

    @SerialName("petty")
    PETTY,

    @SerialName("romantic")
    ROMANTIC,

    @SerialName("awkward")
    AWKWARD,

    @SerialName("mundane")
    MUNDANE,

    @SerialName("funny")
    FUNNY,

    @SerialName("vulnerable")
    VULNERABLE,
}

/** Live character note visible from `live_character_notes()`. */
@Serializable
data class CharacterNote(
    val id: String,
    @SerialName("character_id") val characterId: String,
    @SerialName("character_slug") val characterSlug: String,
    @SerialName("character_name") val characterName: String,
    @SerialName("portrait_asset") val portraitAsset: String? = null,
    val kind: NoteKind = NoteKind.TEXT,
    val body: String? = null,
    @SerialName("song_title") val songTitle: String? = null,
    val artist: String? = null,
    @SerialName("posted_at") val postedAt: Instant,
    val tone: NoteTone? = null,
)

/** Caller's own live note returned by `my_note()`. */
@Serializable
data class UserNote(
    val id: String,
    val body: String,
    @SerialName("posted_at") val postedAt: Instant,
    @SerialName("expires_at") val expiresAt: Instant,
    val answered: Boolean = false,
)
