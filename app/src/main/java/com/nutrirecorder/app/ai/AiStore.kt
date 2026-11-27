package com.nutrirecorder.app.ai

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Entity
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

/** Wire protocol an endpoint speaks. Most vendors are OpenAI-compatible with their own base URL. */
enum class Protocol(val label: String) {
    OPENAI("OpenAI-compatible"),
    ANTHROPIC("Anthropic (Claude)"),
    GEMINI("Google Gemini"),
    CHATGPT("ChatGPT sign-in (Codex)"),
}

/** Ready-made endpoint settings; everything stays editable after picking one. (Same list as Run Analyzer.) */
data class ProviderPreset(
    val name: String,
    val protocol: Protocol,
    val baseUrl: String,
    val defaultModel: String = "",
    val needsKey: Boolean = true,
    val defaultThinkingLevel: ThinkingLevel = ThinkingLevel.DEFAULT,
)

val PROVIDER_PRESETS = listOf(
    ProviderPreset("ChatGPT sign-in (Codex)", Protocol.CHATGPT, CodexAuth.BASE_URL, needsKey = false),
    ProviderPreset("Anthropic", Protocol.ANTHROPIC, "https://api.anthropic.com", "claude-opus-5-5"),
    ProviderPreset("OpenAI", Protocol.OPENAI, "https://api.openai.com/v1"),
    ProviderPreset("Google Gemini", Protocol.GEMINI, "https://generativelanguage.googleapis.com", "gemini-2.5-flash"),
    ProviderPreset("OpenRouter", Protocol.OPENAI, "https://openrouter.ai/api/v1"),
    ProviderPreset("DeepSeek", Protocol.OPENAI, "https://api.deepseek.com/v1", "deepseek-chat"),
    ProviderPreset("Qwen (DashScope)", Protocol.OPENAI, "https://dashscope.aliyuncs.com/compatible-mode/v1"),
    ProviderPreset("Moonshot / Kimi", Protocol.OPENAI, "https://api.moonshot.cn/v1"),
    ProviderPreset("Zhipu GLM", Protocol.OPENAI, "https://open.bigmodel.cn/api/paas/v4"),
    ProviderPreset("SiliconFlow", Protocol.OPENAI, "https://api.siliconflow.cn/v1"),
    ProviderPreset("Groq", Protocol.OPENAI, "https://api.groq.com/openai/v1"),
    ProviderPreset("xAI", Protocol.OPENAI, "https://api.x.ai/v1"),
    ProviderPreset("Mistral", Protocol.OPENAI, "https://api.mistral.ai/v1"),
    ProviderPreset("Ollama (LAN)", Protocol.OPENAI, "http://192.168.1.10:11434/v1", needsKey = false),
    ProviderPreset("LM Studio (LAN)", Protocol.OPENAI, "http://192.168.1.10:1234/v1", needsKey = false),
    ProviderPreset("Custom", Protocol.OPENAI, "https://"),
)

@Entity(tableName = "providers")
data class AiProviderEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val protocol: Protocol,
    val baseUrl: String,
    /** API key encrypted with the Android Keystore (see [KeyCipher]); empty if none. ChatGPT: the sign-in tokens. */
    val encryptedKey: String,
    val model: String,
    val maxTokens: Int = 16000,
    /** Extra system-prompt text sent with every request through this provider (optional). */
    val extraSystem: String = "",
    val thinkingLevel: ThinkingLevel = ThinkingLevel.DEFAULT,
)

@Dao
interface ProviderDao {
    @Query("SELECT * FROM providers ORDER BY id") fun observe(): Flow<List<AiProviderEntity>>
    @Query("SELECT * FROM providers ORDER BY id") suspend fun all(): List<AiProviderEntity>
    @Query("SELECT * FROM providers WHERE id = :id") suspend fun byId(id: Long): AiProviderEntity?
    @Upsert suspend fun upsert(p: AiProviderEntity): Long
    @Query("UPDATE providers SET encryptedKey = :encryptedKey WHERE id = :id") suspend fun updateKey(id: Long, encryptedKey: String)
    @Delete suspend fun delete(p: AiProviderEntity)
}
