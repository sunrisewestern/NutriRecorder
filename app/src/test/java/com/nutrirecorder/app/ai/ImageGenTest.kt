package com.nutrirecorder.app.ai

import com.google.gson.JsonParser
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ImageGenTest {
    private fun provider(id: Long, protocol: Protocol, baseUrl: String, model: String = "") =
        AiProviderEntity(id = id, name = "P$id", protocol = protocol, baseUrl = baseUrl, encryptedKey = "", model = model)

    private val claude = provider(1, Protocol.ANTHROPIC, "https://api.anthropic.com", "claude-opus-5-5")
    private val chatgpt = provider(2, Protocol.CHATGPT, CodexAuth.BASE_URL)
    private val deepseek = provider(3, Protocol.OPENAI, "https://api.deepseek.com/v1", "deepseek-chat")
    private val openai = provider(4, Protocol.OPENAI, "https://api.openai.com/v1", "gpt-5")
    private val gemini = provider(5, Protocol.GEMINI, "https://generativelanguage.googleapis.com", "gemini-2.5-flash")
    private val openrouter = provider(6, Protocol.OPENAI, "https://openrouter.ai/api/v1", "anthropic/claude-sonnet-4")

    private fun json(s: String) = JsonParser.parseString(s).asJsonObject
    private fun message(block: () -> Unit) = runCatching(block).exceptionOrNull()?.message.orEmpty()

    @Test fun picksTheFirstProviderThatCanDrawWithItsImageModel() {
        val p = ImageGen.pick(TaskModels(), listOf(claude, chatgpt, deepseek, gemini, openai))
        assertEquals(gemini.id, p.id)
        assertEquals(ImageGen.GEMINI_MODEL, p.model)
        assertEquals(ImageGen.OPENAI_MODEL, ImageGen.pick(TaskModels(), listOf(claude, openai)).model)
        assertEquals(ImageGen.OPENROUTER_MODEL, ImageGen.pick(TaskModels(), listOf(openrouter)).model)
    }

    @Test fun usesThePicturesTaskProviderAndModel() {
        val models = TaskModels().with(AiTask.PICTURE, TaskModel(providerId = openai.id, model = " gpt-image-1 "))
        val p = ImageGen.pick(models, listOf(gemini, openai))
        assertEquals(openai.id, p.id)
        assertEquals("gpt-image-1", p.model)
        // A provider whose own model already is an image model keeps it.
        val imageGemini = gemini.copy(model = "gemini-3-pro-image-preview")
        assertEquals("gemini-3-pro-image-preview", ImageGen.pick(TaskModels(), listOf(imageGemini)).model)
    }

    @Test fun explainsWhenNothingCanDraw() {
        assertTrue(message { ImageGen.pick(TaskModels(), emptyList()) }.startsWith("Add an AI provider"))
        assertTrue(message { ImageGen.pick(TaskModels(), listOf(claude, chatgpt, deepseek)) }.startsWith("None of your AI providers can draw pictures"))
        val chosenClaude = TaskModels().with(AiTask.PICTURE, TaskModel(providerId = claude.id))
        assertTrue(message { ImageGen.pick(chosenClaude, listOf(claude, gemini)) }.startsWith("P1 can't draw pictures"))
    }

    @Test fun promptNamesTheFoodBrandAndIngredients() {
        val p = ImageGen.prompt(" Pad thai ", "Thai Kitchen")
        assertTrue(p, p.contains("photo of Pad thai (Thai Kitchen),"))
        assertTrue(p, p.contains("filling the whole square frame"))
        assertTrue(p, p.contains("no table, no plate or bowl rim"))
        assertTrue(p, p.contains("No text"))
        val meal = ImageGen.prompt("Bowl", ingredients = listOf("Rice", " ", "Salmon", "Rice"))
        assertTrue(meal, meal.contains("Made with: Rice, Salmon."))
    }

    @Test fun requestBodies() {
        val gptImage = ImageGen.openAiBody("gpt-image-1-mini", "x")
        assertEquals("low", gptImage.get("quality").asString)
        assertEquals("jpeg", gptImage.get("output_format").asString)
        assertEquals(false, gptImage.has("response_format"))
        assertEquals("b64_json", ImageGen.openAiBody("dall-e-3", "x").get("response_format").asString)
        val g = ImageGen.geminiBody("draw")
        assertEquals("IMAGE", g.getAsJsonObject("generationConfig").getAsJsonArray("responseModalities")[1].asString)
        assertEquals("image", ImageGen.openRouterBody("m", "x").getAsJsonArray("modalities")[0].asString)
    }

    private val bytes = byteArrayOf(1, 2, 3, 4, 5)
    private val b64 = java.util.Base64.getEncoder().encodeToString(bytes)

    @Test fun readsTheImageFromEachResponseShape() {
        assertArrayEquals(bytes, ImageGen.decode(ImageGen.openAiImage(json("""{"data":[{"b64_json":"$b64"}]}""")) as ImageGen.Image.Inline))
        assertEquals(ImageGen.Image.Link("https://x/y.png"), ImageGen.openAiImage(json("""{"data":[{"url":"https://x/y.png"}]}""")))
        assertArrayEquals(
            bytes,
            ImageGen.decode(ImageGen.geminiImage(json("""{"candidates":[{"content":{"parts":[{"text":"Here"},{"inlineData":{"mimeType":"image/png","data":"$b64"}}]}}]}"""))),
        )
        assertArrayEquals(
            bytes,
            ImageGen.decode(ImageGen.openRouterImage(json("""{"choices":[{"message":{"content":"","images":[{"type":"image_url","image_url":{"url":"data:image/png;base64,$b64"}}]}}]}"""))),
        )
    }

    @Test fun explainsAnswersWithoutAPicture() {
        assertTrue(message { ImageGen.geminiImage(json("""{"candidates":[{"content":{"parts":[{"text":"I can only answer in text."}]},"finishReason":"STOP"}]}""")) }
            .contains("I can only answer in text."))
        assertTrue(message { ImageGen.geminiImage(json("""{"promptFeedback":{"blockReason":"SAFETY"}}""")) }.contains("SAFETY"))
        assertTrue(message { ImageGen.openRouterImage(json("""{"choices":[{"message":{"content":""}}]}""")) }.contains(ImageGen.OPENROUTER_MODEL))
        assertTrue(message { ImageGen.openAiImage(json("""{"data":[]}""")) }.startsWith("The AI didn't return a picture"))
        assertTrue(message { ImageGen.decode(ImageGen.Image.Inline("")) }.contains("couldn't be read"))
    }
}
