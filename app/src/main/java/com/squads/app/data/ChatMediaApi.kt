package com.squads.app.data

import org.json.JSONArray
import org.json.JSONObject
import javax.inject.Inject
import javax.inject.Singleton

/** Uploads inline chat images to Teams AMS (`pish/image`), matching how Teams sends pasted screenshots. */
@Singleton
class ChatMediaApi
    @Inject
    constructor(
        private val api: TeamsApiClient,
    ) {
        suspend fun uploadImage(
            conversationId: String,
            filename: String,
            bytes: ByteArray,
        ): AmsUploadedImage {
            if (api.isDemoMode) {
                return AmsUploadedImage(
                    objectId = "demo-img-${System.currentTimeMillis()}",
                    url = "https://example.invalid/demo.png",
                    filename = filename,
                )
            }
            val safeName = filename.ifBlank { "image.jpg" }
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
