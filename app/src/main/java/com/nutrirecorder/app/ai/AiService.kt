package com.nutrirecorder.app.ai

import android.content.Context
import kotlinx.coroutines.flow.Flow

/** Runs one-shot AI requests through the user's providers (same clients as Run Analyzer). */
class AiService(private val context: Context, private val dao: ProviderDao) {

    val providers: Flow<List<AiProviderEntity>> get() = dao.observe()

    data class Reply(val text: String, val providerLabel: String)

    /** The provider and model a task will use, for labels. */
    suspend fun providerFor(task: AiTask): AiProviderEntity? = TaskModels.load(context).providerFor(task, dao.all())

    fun config(p: AiProviderEntity): LlmConfig {
        val key = if (p.encryptedKey.isEmpty()) "" else runCatching { KeyCipher.decrypt(p.encryptedKey) }.getOrElse {
            throw LlmException("The key for ${p.name} can't be read on this device any more. Enter it again in Settings → AI.")
        }
        return LlmConfig(
            protocol = p.protocol,
            baseUrl = p.baseUrl,
            apiKey = key,
            model = p.model,
            maxTokens = p.maxTokens,
            thinkingLevel = p.thinkingLevel,
            onCredentialsRefreshed = { fresh -> dao.updateKey(p.id, KeyCipher.encrypt(fresh)) },
        )
    }

    /** Sends one user turn (with optional images) and returns the whole answer. */
    suspend fun complete(task: AiTask, system: String, user: String, media: List<MediaPart> = emptyList(), onProgress: (Int) -> Unit = {}): Reply {
        val p = providerFor(task) ?: throw LlmException("Add an AI provider in Settings → AI first.")
        val sys = listOf(system, p.extraSystem).filter { it.isNotBlank() }.joinToString("\n\n")
        val out = StringBuilder()
        LlmClients.forProtocol(p.protocol)
            .chat(config(p), sys, listOf(ChatTurn(ChatTurn.USER, user, media)))
            .collect { out.append(it); onProgress(out.length) }
        if (out.isBlank()) throw LlmException("The AI returned an empty answer.")
        return Reply(out.toString(), "${p.name} · ${p.model.ifBlank { "default model" }}")
    }

    /** Draws [prompt] with the provider for [AiTask.PICTURE]; returns the image file's bytes. */
    suspend fun drawPicture(prompt: String): ByteArray {
        val p = ImageGen.pick(TaskModels.load(context), dao.all())
        return ImageGen.draw(LlmClients.http, config(p), prompt)
    }

    suspend fun listModels(p: AiProviderEntity): List<String> = LlmClients.forProtocol(p.protocol).listModels(config(p))

    suspend fun save(p: AiProviderEntity): Long = dao.upsert(p)
    suspend fun delete(p: AiProviderEntity) = dao.delete(p)
    suspend fun all(): List<AiProviderEntity> = dao.all()
}
