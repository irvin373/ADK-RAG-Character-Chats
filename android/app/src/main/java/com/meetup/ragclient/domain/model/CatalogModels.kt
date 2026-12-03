package com.meetup.ragclient.domain.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Playable character entry returned from `characters` (`active = true`). */
@Serializable
data class ChatCharacter(
    val id: String,
    @SerialName("story_id") val storyId: Long,
    val slug: String,
    @SerialName("display_name") val displayName: String,
    @SerialName("portrait_asset") val portraitAsset: String? = null,
    val active: Boolean = true,
)

/** Scenario preset belonging to a character (`chat_scenarios`). */
@Serializable
data class ChatScenario(
    val id: String,
    @SerialName("version_id") val versionId: String,
    @SerialName("character_id") val characterId: String,
    @SerialName("scenario_mode") val scenarioMode: String = "canon_adjacent",
    val slug: String,
    val title: String,
    val location: String? = null,
    @SerialName("player_role") val playerRole: String = "visitor",
    @SerialName("story_time_order") val storyTimeOrder: Int? = null,
    @SerialName("opening_segments_json") val openingSegments: List<MessageSegment> = emptyList(),
    @SerialName("is_canon_event") val isCanonEvent: Boolean = false,
    val active: Boolean = true,
)

/** Allowlisted mood metadata from `chat_moods`. */
@Serializable
data class ChatMood(
    val slug: String,
    val label: String,
    @SerialName("dot_color") val dotColor: String = "#34C759",
    @SerialName("sort_order") val sortOrder: Int = 0,
)

/** Global server-owned chat configuration (`chat_config`). */
@Serializable
data class ChatConfig(
    @SerialName("max_turns_per_day") val maxTurnsPerDay: Int = 100,
    @SerialName("max_input_chars") val maxInputChars: Int = 2000,
)
