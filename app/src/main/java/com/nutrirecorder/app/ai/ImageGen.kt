package com.nutrirecorder.app.ai

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.Base64

/**
 * Draws a picture of a food or meal with the provider picked for [AiTask.PICTURE].
 * Speaks OpenAI's Images API (`/images/generations`), Gemini image models (`generateContent`
 * with an IMAGE response) and OpenRouter (chat completions with `modalities: ["image","text"]`).
 * Claude and the ChatGPT sign-in can't draw.
 */
object ImageGen {
    const val OPENAI_MODEL = "gpt-image-1-mini"
    const val GEMINI_MODEL = "gemini-2.5-flash-image"
    const val OPENROUTER_MODEL = "google/gemini-2.5-flash-image"

    private val JSON = "application/json".toMediaType()

    fun isOpenRouter(baseUrl: String) = baseUrl.contains("openrouter.ai", ignoreCase = true)
    private fun isOpenAi(baseUrl: String) = baseUrl.contains("api.openai.com", ignoreCase = true)

    fun looksLikeImageModel(model: String) =
        model.contains("image", ignoreCase = true) || model.startsWith("dall-e", ignoreCase = true)

    /** True for providers this can draw with when the user hasn't picked one for pictures. */
    fun canDraw(p: AiProviderEntity): Boolean = when (p.protocol) {
        Protocol.GEMINI -> true
        Protocol.OPENAI -> isOpenAi(p.baseUrl) || isOpenRouter(p.baseUrl) || looksLikeImageModel(p.model)
        Protocol.ANTHROPIC, Protocol.CHATGPT -> false
    }

    /** The image model used when none is set for pictures and the provider's own model is a chat model. */
    fun defaultModel(p: AiProviderEntity): String = when {
        p.protocol == Protocol.GEMINI -> GEMINI_MODEL
        isOpenRouter(p.baseUrl) -> OPENROUTER_MODEL
        else -> OPENAI_MODEL
    }

    /**
     * The provider to draw with, as a copy carrying the image model: the one picked for
     * [AiTask.PICTURE], else the first provider that can draw. The copy must never be saved.
     */
    fun pick(models: TaskModels, providers: List<AiProviderEntity>): AiProviderEntity {
        if (providers.isEmpty()) throw LlmException("Add an AI provider in Settings → AI first.")
        val chosen = models.liveProviderId(AiTask.PICTURE, providers)?.let { id -> providers.first { it.id == id } }
        val p = chosen ?: providers.firstOrNull(::canDraw)
            ?: throw LlmException(
                "None of your AI providers can draw pictures. Add an OpenAI or Google Gemini provider in Settings → AI, " +
                    "then pick it for Food pictures under Model per job.",
            )
        if (p.protocol == Protocol.ANTHROPIC || p.protocol == Protocol.CHATGPT) {
            throw LlmException(
                "${p.name} can't draw pictures. In Settings → AI → Model per job, pick an OpenAI or Google Gemini provider for Food pictures.",
            )
        }
        val t = models[AiTask.PICTURE]
        val model = when {
            t.providerId == p.id && t.model.isNotBlank() -> t.model.trim()
            looksLikeImageModel(p.model) -> p.model
            else -> defaultModel(p)
        }
        return p.copy(model = model)
    }

    /** What to draw: a tight close-up of the food for a thumbnail, square, no text. [ingredients] for meals. */
    fun prompt(name: String, brand: String = "", ingredients: List<String> = emptyList()): String {
        val what = name.trim() + (brand.trim().takeIf { it.isNotEmpty() }?.let { " ($it)" } ?: "")
        val with = ingredients.map { it.trim() }.filter { it.isNotEmpty() }.distinct().take(12)
            .takeIf { it.isNotEmpty() }?.let { " Made with: ${it.joinToString(", ")}." }.orEmpty()
        // Shown as a small square thumbnail: the food itself has to fill the frame and read at a glance.
        return "Close-up food photo of $what, the food filling the whole square frame almost edge to edge.$with " +
            "Tight crop on the food itself: no table, no plate or bowl rim, no cutlery, no napkins, no scene around it. " +
            "If it is a drink, show the drink close up. Simple plain soft background only where the food doesn't reach. " +
            "Bright even light, vivid true colours, sharp detail, easy to recognise at a very small size. " +
            "No text, labels, logos, packaging or hands."
    }

    /** Draws [prompt] and returns the image file's bytes (PNG, JPEG or WebP). */
    suspend fun draw(http: OkHttpClient, config: LlmConfig, prompt: String): ByteArray = withContext(Dispatchers.IO) {
        val base = config.baseUrl.trimEnd('/')
        when {
            config.protocol == Protocol.GEMINI -> {
                val model = config.model.removePrefix("models/")
                val json = post(http, "$base/v1beta/models/$model:generateContent", geminiBody(prompt)) { header("x-goog-api-key", config.apiKey) }
                decode(geminiImage(json))
            }
            config.protocol == Protocol.OPENAI && isOpenRouter(base) -> {
                val json = post(http, "$base/chat/completions", openRouterBody(config.model, prompt)) { bearer(config.apiKey) }
                decode(openRouterImage(json))
            }
            config.protocol == Protocol.OPENAI -> {
                val json = post(http, "$base/images/generations", openAiBody(config.model, prompt)) { bearer(config.apiKey) }
                when (val img = openAiImage(json)) {
                    is Image.Inline -> decode(img)
                    is Image.Link -> download(http, img.url)
                }
            }
            else -> throw LlmException("This provider can't draw pictures.")
        }
    }

    sealed interface Image {
        /** Base64 data (a plain string or a `data:` URL). */
        data class Inline(val base64: String) : Image
        data class Link(val url: String) : Image
    }

    fun openAiBody(model: String, prompt: String): JsonObject = JsonObject().apply {
        addProperty("model", model)
        addProperty("prompt", prompt)
        addProperty("n", 1)
        addProperty("size", "1024x1024")
        if (model.startsWith("dall-e", ignoreCase = true)) {
            addProperty("response_format", "b64_json")
        } else if (model.startsWith("gpt-image", ignoreCase = true)) {
            // A 480 px thumbnail doesn't need more; low is the quickest and cheapest.
            addProperty("quality", "low")
            addProperty("output_format", "jpeg")
        }
    }

    fun geminiBody(prompt: String): JsonObject = JsonObject().apply {
        add("contents", JsonArray().apply {
            add(JsonObject().apply {
                addProperty("role", "user")
                add("parts", JsonArray().apply { add(JsonObject().apply { addProperty("text", prompt) }) })
            })
        })
        add("generationConfig", JsonObject().apply {
            add("responseModalities", JsonArray().apply { add("TEXT"); add("IMAGE") })
        })
    }

    fun openRouterBody(model: String, prompt: String): JsonObject = JsonObject().apply {
        addProperty("model", model)
        add("messages", JsonArray().apply {
            add(JsonObject().apply { addProperty("role", "user"); addProperty("content", prompt) })
        })
        add("modalities", JsonArray().apply { add("image"); add("text") })
    }

    /** `data[0].b64_json`, or `data[0].url` when the server links the picture instead. */
    fun openAiImage(json: JsonObject): Image {
        val first = json.arr("data")?.firstOrNull()?.takeIf { it.isJsonObject }?.asJsonObject
        first?.str("b64_json")?.takeIf { it.isNotBlank() }?.let { return Image.Inline(it) }
        first?.str("url")?.takeIf { it.isNotBlank() }?.let { return if (it.startsWith("data:")) Image.Inline(it) else Image.Link(it) }
        throw LlmException("The AI didn't return a picture." + (json.errorText()?.let { " $it" } ?: ""))
    }

    /** The first `inlineData` part of the first candidate; its text parts explain a refusal. */
    fun geminiImage(json: JsonObject): Image.Inline {
        val candidates = json.arr("candidates")?.mapNotNull { it.takeIf { e -> e.isJsonObject }?.asJsonObject }.orEmpty()
        val parts = candidates.flatMap { c -> c.obj("content")?.arr("parts")?.mapNotNull { it.takeIf { e -> e.isJsonObject }?.asJsonObject }.orEmpty() }
        parts.firstNotNullOfOrNull { p -> (p.obj("inlineData") ?: p.obj("inline_data"))?.str("data")?.takeIf { it.isNotBlank() } }
            ?.let { return Image.Inline(it) }
        val said = parts.mapNotNull { it.str("text") }.joinToString(" ").trim()
        val reason = json.obj("promptFeedback")?.str("blockReason") ?: candidates.firstOrNull()?.str("finishReason")
        throw LlmException(
            "The AI didn't return a picture" +
                (said.takeIf { it.isNotEmpty() }?.let { ": ${it.take(300)}" } ?: reason?.let { " ($it)." } ?: ". Pick an image model, e.g. $GEMINI_MODEL."),
        )
    }

    /** `choices[0].message.images[0].image_url.url`, a `data:` URL. */
    fun openRouterImage(json: JsonObject): Image.Inline {
        val msg = json.arr("choices")?.firstOrNull()?.takeIf { it.isJsonObject }?.asJsonObject?.obj("message")
        msg?.arr("images")?.firstNotNullOfOrNull { e -> e.takeIf { it.isJsonObject }?.asJsonObject?.obj("image_url")?.str("url") }
            ?.let { return Image.Inline(it) }
        val said = msg?.str("content")?.trim().orEmpty()
        throw LlmException(
            "The AI didn't return a picture" +
                (if (said.isNotEmpty()) ": ${said.take(300)}" else ". Pick a model that makes images, e.g. $OPENROUTER_MODEL."),
        )
    }

    fun decode(img: Image.Inline): ByteArray {
        val data = img.base64.substringAfter("base64,", img.base64).trim()
        return runCatching { Base64.getMimeDecoder().decode(data) }.getOrNull()?.takeIf { it.isNotEmpty() }
            ?: throw LlmException("The AI's picture couldn't be read.")
    }

    private fun Request.Builder.bearer(key: String) = apply { if (key.isNotBlank()) header("Authorization", "Bearer $key") }

    private fun post(http: OkHttpClient, url: String, body: JsonObject, auth: Request.Builder.() -> Request.Builder): JsonObject {
        val req = Request.Builder().url(url).auth().post(body.toString().toRequestBody(JSON)).build()
        http.newCall(req).execute().use { r ->
            val text = r.body?.string().orEmpty()
            val json = runCatching { JsonParser.parseString(text).asJsonObject }.getOrNull()
            if (!r.isSuccessful) {
                throw LlmException("HTTP ${r.code}: ${(json?.errorText() ?: text).take(400)}")
            }
            return json ?: throw LlmException("Unexpected answer from the AI provider.")
        }
    }

    private fun download(http: OkHttpClient, url: String): ByteArray =
        http.newCall(Request.Builder().url(url).get().build()).execute().use { r ->
            if (!r.isSuccessful) throw LlmException("Couldn't download the picture: HTTP ${r.code}")
            r.body?.bytes()?.takeIf { it.isNotEmpty() } ?: throw LlmException("The picture was empty.")
        }

    private fun JsonObject.obj(name: String): JsonObject? = get(name)?.takeIf { it.isJsonObject }?.asJsonObject
    private fun JsonObject.arr(name: String): JsonArray? = get(name)?.takeIf { it.isJsonArray }?.asJsonArray
    private fun JsonObject.str(name: String): String? = get(name)?.takeIf { it.isJsonPrimitive }?.asString
    private fun JsonObject.errorText(): String? = obj("error")?.let { it.str("message") ?: it.toString() } ?: str("error") ?: str("message")
}
