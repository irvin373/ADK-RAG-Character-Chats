package com.meetup.ragclient.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import android.util.Base64
import com.meetup.ragclient.domain.model.ChatError
import com.meetup.ragclient.domain.model.UploadedImage
import io.github.jan.supabase.SupabaseClient
import io.github.jan.supabase.storage.storage
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.datetime.Clock
import kotlinx.datetime.Instant
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/** Upload + signed-URL access for private `chat-images` attachments (V10, R14). */
interface ChatImageRepository {
    suspend fun uploadImage(sessionId: String, imageUri: Uri): Result<UploadedImage>
    suspend fun getSignedUrl(attachmentPath: String): Result<String>
    fun clearSignedUrlCache()
}

@Serializable
private data class ChatImageUploadRequest(
    @SerialName("session_id") val sessionId: String,
    @SerialName("mime_type") val mimeType: String,
    val data: String,
    val width: Int,
    val height: Int,
)

private data class CachedSignedUrl(
    val url: String,
    val expiresAt: Instant,
)

internal object ImageScaling {
    const val MAX_LONG_EDGE_PX = 1280
    const val JPEG_QUALITY = 82
    const val MAX_UPLOAD_BYTES = 6 * 1024 * 1024
    const val MAX_SERVER_DIMENSION = 4096

    fun computeTargetSize(width: Int, height: Int, maxLongEdge: Int = MAX_LONG_EDGE_PX): Pair<Int, Int> {
        require(width > 0 && height > 0) { "Invalid source dimensions: ${width}x${height}" }
        val longEdge = max(width, height)
        if (longEdge <= maxLongEdge) return width to height
        val scale = maxLongEdge.toDouble() / longEdge.toDouble()
        val targetW = (width * scale).roundToInt().coerceAtLeast(1)
        val targetH = (height * scale).roundToInt().coerceAtLeast(1)
        return targetW to targetH
    }

    fun computeSampleSize(width: Int, height: Int, maxLongEdge: Int = MAX_LONG_EDGE_PX): Int {
        var sample = 1
        while (width / sample > maxLongEdge * 2 || height / sample > maxLongEdge * 2) {
            sample *= 2
        }
        return sample
    }
}

class SupabaseChatImageRepository(
    private val context: Context,
    private val supabase: SupabaseClient,
    private val authRepository: AuthRepository,
    private val okHttpClient: OkHttpClient,
    private val supabaseUrl: String,
    private val supabaseAnonKey: String,
    private val json: Json = Json { ignoreUnknownKeys = true },
    private val clock: Clock = Clock.System,
) : ChatImageRepository {

    private val signedUrlCache = ConcurrentHashMap<String, CachedSignedUrl>()

    override suspend fun uploadImage(
        sessionId: String,
        imageUri: Uri,
    ): Result<UploadedImage> = runCatching {
        val token = authRepository.currentAccessToken()
            ?: throw ChatErrorException(ChatError.NotAuthenticated)

        val encoded = withContext(Dispatchers.IO) {
            encodeJpegDownscaled(imageUri)
        }

        val payload = ChatImageUploadRequest(
            sessionId = sessionId,
            mimeType = "image/jpeg",
            data = encoded.base64,
            width = encoded.width,
            height = encoded.height,
        )

        withContext(Dispatchers.IO) {
            val endpoint = "${supabaseUrl.trimEnd('/')}/functions/v1/chat-image"
            val request = Request.Builder()
                .url(endpoint)
                .post(json.encodeToString(payload).toRequestBody("application/json; charset=utf-8".toMediaType()))
                .header("Authorization", "Bearer $token")
                .header("apikey", supabaseAnonKey)
                .build()

            try {
                okHttpClient.newCall(request).execute().use { response ->
                    val rawBody = response.body?.string()
                    if (!response.isSuccessful) {
                        throw ChatErrorException(mapHttpEdgeError(response.code, rawBody, json))
                    }
                    json.decodeFromString<UploadedImage>(
                        rawBody ?: throw ChatErrorException(ChatError.ServerError(500, "empty_response")),
                    )
                }
            } catch (e: IOException) {
                throw ChatErrorException(ChatError.NetworkError(e.message), cause = e)
            }
        }
    }

    override suspend fun getSignedUrl(attachmentPath: String): Result<String> = runCatching {
        val now = clock.now()
        val cached = signedUrlCache[attachmentPath]
        if (cached != null && cached.expiresAt - now > 5.minutes) {
            return@runCatching cached.url
        }

        val url = supabase.storage
            .from("chat-images")
            .createSignedUrl(path = attachmentPath, expiresIn = 1.hours)
        signedUrlCache[attachmentPath] = CachedSignedUrl(
            url = url,
            expiresAt = now + 1.hours,
        )
        url
    }

    override fun clearSignedUrlCache() {
        signedUrlCache.clear()
    }

    private data class EncodedImage(
        val base64: String,
        val width: Int,
        val height: Int,
    )

    private fun encodeJpegDownscaled(imageUri: Uri): EncodedImage {
        val bitmap = decodeDownscaledBitmap(imageUri)
        try {
            val width = bitmap.width
            val height = bitmap.height
            if (width !in 1..ImageScaling.MAX_SERVER_DIMENSION || height !in 1..ImageScaling.MAX_SERVER_DIMENSION) {
                throw ChatErrorException(ChatError.ImageTooLarge)
            }

            val out = ByteArrayOutputStream()
            val ok = bitmap.compress(Bitmap.CompressFormat.JPEG, ImageScaling.JPEG_QUALITY, out)
            if (!ok) {
                throw ChatErrorException(ChatError.BadDimensions)
            }
            val bytes = out.toByteArray()
            if (bytes.size > ImageScaling.MAX_UPLOAD_BYTES) {
                throw ChatErrorException(ChatError.ImageTooLarge)
            }

            // R14: chat-image/validate.ts matches strict ^[A-Za-z0-9+/]*={0,2}$ (NO newlines).
            val base64 = Base64.encodeToString(bytes, Base64.NO_WRAP)
            return EncodedImage(base64 = base64, width = width, height = height)
        } finally {
            bitmap.recycle()
        }
    }

    private fun decodeDownscaledBitmap(imageUri: Uri): Bitmap {
        val resolver = context.contentResolver
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val source = ImageDecoder.createSource(resolver, imageUri)
            return ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val (targetW, targetH) = ImageScaling.computeTargetSize(
                    info.size.width,
                    info.size.height,
                )
                decoder.setTargetSize(targetW, targetH)
            }
        }

        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(imageUri)?.use { stream ->
            BitmapFactory.decodeStream(stream, null, bounds)
        } ?: throw ChatErrorException(ChatError.BadDimensions)

        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            throw ChatErrorException(ChatError.BadDimensions)
        }

        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = ImageScaling.computeSampleSize(bounds.outWidth, bounds.outHeight)
        }
        val sampled = resolver.openInputStream(imageUri)?.use { stream ->
            BitmapFactory.decodeStream(stream, null, decodeOpts)
        } ?: throw ChatErrorException(ChatError.BadDimensions)

        val (targetW, targetH) = ImageScaling.computeTargetSize(sampled.width, sampled.height)
        if (sampled.width == targetW && sampled.height == targetH) {
            return sampled
        }
        val scaled = Bitmap.createScaledBitmap(sampled, targetW, targetH, true)
        if (scaled !== sampled) sampled.recycle()
        return scaled
    }
}
