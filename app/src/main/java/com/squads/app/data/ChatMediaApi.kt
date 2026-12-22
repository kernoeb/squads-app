package com.squads.app.data

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.core.graphics.scale
import coil3.ImageLoader
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.size.Precision
import coil3.size.Scale
import coil3.toBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import javax.inject.Inject
import javax.inject.Singleton

/** Uploads inline chat images to Teams AMS (`pish/image`), matching how Teams sends pasted screenshots. */
@Singleton
class ChatMediaApi
    @Inject
    constructor(
        private val api: TeamsApiClient,
        private val imageLoader: ImageLoader,
    ) {
        suspend fun uploadImage(
            conversationId: String,
            filename: String,
            context: Context,
            uri: Uri,
        ): AmsUploadedImage {
            val request =
                ImageRequest
                    .Builder(context)
                    .data(uri)
                    .size(MAX_EDGE, MAX_EDGE)
                    .scale(Scale.FIT)
                    .precision(Precision.INEXACT)
                    .allowHardware(false)
                    .memoryCachePolicy(CachePolicy.DISABLED)
                    .build()
            val result = imageLoader.execute(request) as? SuccessResult ?: error("Could not decode image")
            val bitmap =
                withContext(Dispatchers.Default) {
                    val decoded = result.image.toBitmap()
                    val edge = maxOf(decoded.width, decoded.height)
                    if (edge <= MAX_EDGE) {
                        decoded
                    } else {
                        decoded.scale(
                            (decoded.width * MAX_EDGE / edge).coerceAtLeast(1),
                            (decoded.height * MAX_EDGE / edge).coerceAtLeast(1),
                        )
                    }
                }
            val safeName = filename.substringBeforeLast('.').ifBlank { "image" } + ".jpg"
            if (api.isDemoMode) {
                return AmsUploadedImage(
                    objectId = "demo-img-${System.currentTimeMillis()}",
                    url = uri.toString(),
                    filename = safeName,
                    width = bitmap.width,
                    height = bitmap.height,
                )
            }
            val bytes =
                withContext(Dispatchers.Default) {
                    val output = ByteArrayOutputStream()
                    check(bitmap.compress(Bitmap.CompressFormat.JPEG, 85, output))
                    check(output.size() <= 5 * 1024 * 1024) { "Image too large" }
                    output.toByteArray()
                }
            val createBody =
                JSONObject()
                    .put("type", "pish/image")
                    .put("permissions", JSONObject().put(conversationId, JSONArray().put("read")))
                    .put("sharingMode", "Inline")
                    .put("filename", safeName)
                    .toString()

            val (amsBase, objectId) = createAmsObject(createBody)
            val putUrl = "$amsBase/v1/objects/$objectId/content/imgpsh"
            putAmsBytes(putUrl, bytes)

            return AmsUploadedImage(
                objectId = objectId,
                url = "$amsBase/v1/objects/$objectId/views/imgpsh_fullsize",
                filename = safeName,
                width = bitmap.width,
                height = bitmap.height,
            )
        }

        private suspend fun createAmsObject(createBody: String): Pair<String, String> {
            repeat(2) { attempt ->
                val skypeToken = api.getSkypeToken(forceRefresh = attempt > 0)
                val amsBase = api.resolvedAmsBase()
                val (code, raw) = api.amsPostJson("$amsBase/v1/objects/", createBody, skypeToken)
                if (code == 401 && attempt == 0) {
                    api.invalidateSkypeToken()
                    return@repeat
                }
                if (code !in 200..299) {
                    throw HttpException.fromResponse(code, raw)
                }
                val id =
                    JSONObject(raw).optString("id", "").ifBlank { null }
                        ?: throw IllegalStateException("AMS upload response missing object id")
                return amsBase to id
            }
            throw IllegalStateException("AMS create object failed after token refresh")
        }

        private companion object {
            const val MAX_EDGE = 1920
        }

        private suspend fun putAmsBytes(
            putUrl: String,
            bytes: ByteArray,
        ) {
            repeat(2) { attempt ->
                val skypeToken = api.getSkypeToken(forceRefresh = attempt > 0)
                val (code, raw) = api.amsPutBytes(putUrl, bytes, skypeToken)
                if (code == 401 && attempt == 0) {
                    api.invalidateSkypeToken()
                    return@repeat
                }
                if (code !in 200..299) {
                    throw HttpException.fromResponse(code, raw)
                }
                return
            }
            throw IllegalStateException("AMS upload bytes failed after token refresh")
        }
    }
