package com.meetup.ragclient.data

import com.meetup.ragclient.domain.logic.NoteValidationResult
import com.meetup.ragclient.domain.logic.parseNoteTone
import com.meetup.ragclient.domain.logic.validateUserNote
import com.meetup.ragclient.domain.model.CharacterNote
import com.meetup.ragclient.domain.model.ChatError
import com.meetup.ragclient.domain.model.NoteKind
import com.meetup.ragclient.domain.model.UserNote
import io.github.jan.supabase.SupabaseClient
import io.github.jan.supabase.postgrest.postgrest
import io.github.jan.supabase.postgrest.rpc
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.datetime.Instant
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/** Character notes feed and "Your note" CRUD + reply-trigger repository. */
interface NotesRepository {
    val characterNotes: StateFlow<List<CharacterNote>>
    val myNote: StateFlow<UserNote?>

    suspend fun fetchCharacterNotes(): Result<List<CharacterNote>>
    suspend fun fetchMyNote(): Result<UserNote?>
    suspend fun postMyNote(body: String): Result<String>
    suspend fun deleteMyNote(): Result<Unit>
}

@Serializable
private data class CharacterNoteRowDto(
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
    val tone: String? = null,
)

@Serializable
private data class PostMyNoteParams(
    @SerialName("p_body") val body: String,
)

@Serializable
private data class TriggerNoteResponsesBody(
    @SerialName("note_id") val noteId: String,
)

class SupabaseNotesRepository(
    private val supabase: SupabaseClient,
    private val authRepository: AuthRepository,
    private val okHttpClient: OkHttpClient,
    private val supabaseUrl: String,
    private val supabaseAnonKey: String,
    private val json: Json = Json { ignoreUnknownKeys = true },
) : NotesRepository {

    private val _characterNotes = MutableStateFlow<List<CharacterNote>>(emptyList())
    override val characterNotes: StateFlow<List<CharacterNote>> = _characterNotes.asStateFlow()

    private val _myNote = MutableStateFlow<UserNote?>(null)
    override val myNote: StateFlow<UserNote?> = _myNote.asStateFlow()

    override suspend fun fetchCharacterNotes(): Result<List<CharacterNote>> = runCatching {
        val rows = supabase.postgrest.rpc("live_character_notes")
            .decodeList<CharacterNoteRowDto>()
        val mapped = rows.map { dto ->
            CharacterNote(
                id = dto.id,
                characterId = dto.characterId,
                characterSlug = dto.characterSlug,
                characterName = dto.characterName,
                portraitAsset = dto.portraitAsset,
                kind = dto.kind,
                body = dto.body,
                songTitle = dto.songTitle,
                artist = dto.artist,
                postedAt = dto.postedAt,
                tone = parseNoteTone(dto.tone),
            )
        }
        _characterNotes.value = mapped
        mapped
    }

    override suspend fun fetchMyNote(): Result<UserNote?> = runCatching {
        val note = supabase.postgrest.rpc("my_note")
            .decodeList<UserNote>()
            .firstOrNull()
        _myNote.value = note
        note
    }

    override suspend fun postMyNote(body: String): Result<String> = runCatching {
        val normalized = when (val validation = validateUserNote(body)) {
            is NoteValidationResult.Valid -> validation.normalizedBody
            NoteValidationResult.Empty -> throw IllegalArgumentException("Note cannot be empty")
            is NoteValidationResult.TooLong ->
                throw IllegalArgumentException("Note exceeds ${validation.maxChars} characters")
        }

        val noteId = supabase.postgrest.rpc(
            function = "post_my_note",
            parameters = PostMyNoteParams(body = normalized),
        ).decodeAs<String>()

        // Refresh local my_note state immediately, trigger character replies (best-effort),
        // then refresh again so myNote.answered reflects note-responses right away.
        runCatching { fetchMyNote() }
        runCatching { triggerNoteResponses(noteId) }
        runCatching { fetchMyNote() }
        noteId
    }

    override suspend fun deleteMyNote(): Result<Unit> = runCatching {
        supabase.postgrest.rpc("delete_my_note")
        _myNote.value = null
    }

    private suspend fun triggerNoteResponses(noteId: String) {
        val token = authRepository.currentAccessToken()
            ?: throw ChatErrorException(ChatError.NotAuthenticated)

        withContext(Dispatchers.IO) {
            val endpoint = "${supabaseUrl.trimEnd('/')}/functions/v1/note-responses"
            val payload = json.encodeToString(TriggerNoteResponsesBody(noteId = noteId))
            val request = Request.Builder()
                .url(endpoint)
                .post(payload.toRequestBody("application/json; charset=utf-8".toMediaType()))
                .header("Authorization", "Bearer $token")
                .header("apikey", supabaseAnonKey)
                .build()

            okHttpClient.newCall(request).execute().use { /* fire-and-forget trigger */ }
        }
    }
}
