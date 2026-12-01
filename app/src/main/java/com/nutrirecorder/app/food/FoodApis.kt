package com.nutrirecorder.app.food

import com.nutrirecorder.app.data.FoodEntity
import com.nutrirecorder.app.data.FoodSource
import com.nutrirecorder.app.data.Nutrients
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

/** A food found in an online database. Nutrients are per 100 g (or 100 ml). */
data class FoodHit(
    val source: FoodSource,
    val sourceId: String,
    val name: String,
    val brand: String,
    val per100: Nutrients,
    val servingGrams: Double? = null,
    val servingLabel: String = "",
    val detail: String = "",
) {
    fun toEntity(): FoodEntity = FoodEntity(
        name = name,
        brand = brand,
        source = source,
        sourceId = sourceId,
        per100g = true,
        nutrients = per100,
        servingGrams = servingGrams,
        servingLabel = servingLabel,
    )
}

class FoodApiException(message: String) : IOException(message)

object FoodHttp {
    /**
     * Open Food Facts asks every client to identify itself. A generic name is used on purpose:
     * no personal contact details are sent.
     */
    const val USER_AGENT = "NutriRecorder/0.1 (Android; personal nutrition log)"

    val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .callTimeout(25, TimeUnit.SECONDS)
        .addInterceptor { chain -> chain.proceed(chain.request().newBuilder().header("User-Agent", USER_AGENT).build()) }
        .build()

    suspend fun getJson(http: OkHttpClient, url: String): JSONObject = call(http, Request.Builder().url(url).get().build())

    /** POSTs [body] as JSON. */
    suspend fun postJson(http: OkHttpClient, url: String, body: JSONObject, headers: Map<String, String> = emptyMap()): JSONObject =
        call(http, Request.Builder().url(url).apply { headers.forEach { (k, v) -> header(k, v) } }
            .post(body.toString().toRequestBody("application/json".toMediaType())).build())

    private suspend fun call(http: OkHttpClient, request: Request): JSONObject = withContext(Dispatchers.IO) {
        http.newCall(request).execute().use { r ->
            val body = r.body?.string().orEmpty()
            when {
                r.code == 429 -> throw FoodApiException("Too many searches for now (rate limit). Try again later.")
                r.code == 503 -> throw FoodApiException("The service is busy. Try again in a minute.")
                !r.isSuccessful -> throw FoodApiException("HTTP ${r.code}")
            }
            runCatching { JSONObject(body) }.getOrElse { throw FoodApiException("Unexpected answer from the server.") }
        }
    }
}

// ---- JSON helpers that tolerate numbers sent as strings ----

internal fun JSONObject.num(key: String): Double? {
    if (!has(key) || isNull(key)) return null
    return when (val v = opt(key)) {
        is Number -> v.toDouble()
        is String -> v.trim().replace(',', '.').toDoubleOrNull()
        else -> null
    }?.takeIf { it.isFinite() }
}

internal fun JSONObject.str(key: String): String = if (has(key) && !isNull(key)) optString(key).trim() else ""

/** Open Food Facts: free, no key. Text search uses Search-a-licious, nutrients come from /api/v2. */
object OffParser {
    val PRODUCT_FIELDS = listOf("code", "product_name", "product_name_en", "generic_name", "brands", "nutriments", "serving_size", "serving_quantity", "quantity")

    /** Codes in the order Search-a-licious ranked them. */
    fun searchCodes(json: JSONObject): List<String> = searchHits(json).map { it.first }

    /**
     * Search-a-licious hits in rank order: the code and the product when the hit already carries
     * its nutrients (most don't: the search index often has no `nutriments`).
     */
    fun searchHits(json: JSONObject): List<Pair<String, FoodHit?>> {
        val hits = json.optJSONArray("hits") ?: return emptyList()
        return (0 until hits.length()).mapNotNull { i ->
            val h = hits.optJSONObject(i) ?: return@mapNotNull null
            val code = h.str("code").ifBlank { return@mapNotNull null }
            code to product(h)
        }.distinctBy { it.first }
    }

    /**
     * Fills in the hits that came without nutrients by looking each one up ([lookup], at most
     * [maxLookups] of them, [parallel] at a time: Open Food Facts answers 429 to bursts).
     * Hits whose lookup fails or finds no nutrition data are dropped; the order is kept.
     * Throws the first lookup error only when nothing at all could be shown.
     */
    suspend fun fillMissing(
        hits: List<Pair<String, FoodHit?>>,
        maxLookups: Int = 12,
        parallel: Int = 3,
        lookup: suspend (String) -> FoodHit?,
    ): List<FoodHit> = coroutineScope {
        val gate = Semaphore(parallel)
        val missing = hits.filter { it.second == null }.map { it.first }.take(maxLookups).toSet()
        var firstError: Exception? = null
        val found = missing.map { code ->
            async {
                gate.withPermit {
                    try {
                        code to lookup(code)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        if (firstError == null) firstError = e
                        code to null
                    }
                }
            }
        }.awaitAll().toMap()
        val out = hits.mapNotNull { (code, hit) -> hit ?: found[code] }
        if (out.isEmpty()) firstError?.let { throw it }
        out
    }

    fun products(json: JSONObject): List<FoodHit> {
        val arr = json.optJSONArray("products") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.let(::product) }
    }

    /** /api/v2/product/{code}: `status` 1 = found. */
    fun barcodeResult(json: JSONObject): FoodHit? {
        if (json.optInt("status", 0) != 1) return null
        return json.optJSONObject("product")?.let(::product)
    }

    fun product(p: JSONObject): FoodHit? {
        val code = p.str("code").ifBlank { return null }
        val name = p.str("product_name").ifBlank { p.str("product_name_en") }.ifBlank { p.str("generic_name") }.ifBlank { return null }
        val n = nutrients(p.optJSONObject("nutriments") ?: return null) ?: return null
        val servingGrams = p.num("serving_quantity")?.takeIf { it > 0 }
        return FoodHit(
            source = FoodSource.OFF,
            sourceId = code,
            name = name,
            brand = brands(p.opt("brands")),
            per100 = n,
            servingGrams = servingGrams,
            servingLabel = p.str("serving_size"),
            detail = p.str("quantity"),
        )
    }

    /** Brands come as "A, B" from /api/v2 and as ["xx:a", …] from Search-a-licious. */
    fun brands(raw: Any?): String = when (raw) {
        is String -> raw.split(',').firstOrNull()?.trim().orEmpty()
        is JSONArray -> (0 until raw.length()).map { raw.optString(it).substringAfter(':').trim() }.firstOrNull { it.isNotBlank() }.orEmpty()
        else -> ""
    }

    /**
     * Per-100 g nutrients. Energy often only comes in kJ ("energy_100g" is kJ); sodium is in grams
     * and often only salt is given (sodium = salt / 2.5). Null when the product has no nutrition data.
     */
    fun nutrients(nm: JSONObject): Nutrients? {
        val protein = nm.num("proteins_100g")
        val carbs = nm.num("carbohydrates_100g")
        val fat = nm.num("fat_100g")
        val kcal = nm.num("energy-kcal_100g")
            ?: nm.num("energy-kj_100g")?.div(4.184)
            ?: nm.num("energy_100g")?.div(4.184)
            ?: if (protein != null || carbs != null || fat != null) (protein ?: 0.0) * 4 + (carbs ?: 0.0) * 4 + (fat ?: 0.0) * 9 else null
        if (kcal == null) return null
        val sodiumMg = nm.num("sodium_100g")?.times(1000) ?: nm.num("salt_100g")?.times(400)
        return Nutrients(
            kcal = kcal,
            protein = protein ?: 0.0,
            carbs = carbs ?: 0.0,
            fat = fat ?: 0.0,
            fiber = nm.num("fiber_100g"),
            sugar = nm.num("sugars_100g"),
            sodiumMg = sodiumMg,
        ).sanitized()
    }
}

class OpenFoodFactsClient(private val http: OkHttpClient = FoodHttp.client) {
    /**
     * Text search through Search-a-licious. Its index often lacks nutrients, so those hits are
     * looked up one by one (/api/v2/product). The batch lookup (/api/v2/search?code=…) is no
     * longer used: Open Food Facts answers it with 503 "temporarily unavailable".
     */
    suspend fun search(query: String, limit: Int = 20): List<FoodHit> {
        val searchUrl = "https://search.openfoodfacts.org/search".toHttpUrl().newBuilder()
            .addQueryParameter("q", query)
            .addQueryParameter("page_size", limit.toString())
            .addQueryParameter("fields", OffParser.PRODUCT_FIELDS.joinToString(","))
            .build().toString()
        val hits = OffParser.searchHits(FoodHttp.getJson(http, searchUrl))
        return OffParser.fillMissing(hits) { barcode(it) }
    }

    suspend fun barcode(code: String): FoodHit? {
        val clean = code.filter { it.isDigit() }.ifBlank { return null }
        val url = "https://world.openfoodfacts.org/api/v2/product/$clean".toHttpUrl().newBuilder()
            .addQueryParameter("fields", OffParser.PRODUCT_FIELDS.joinToString(","))
            .build().toString()
        return try {
            OffParser.barcodeResult(FoodHttp.getJson(http, url))
        } catch (e: FoodApiException) {
            if (e.message == "HTTP 404") null else throw e
        }
    }
}

/** USDA FoodData Central: values are per 100 g for every data type (Branded too). */
object UsdaParser {
    private const val ENERGY = 1008
    private const val ENERGY_ATWATER_SPECIFIC = 2048
    private const val ENERGY_ATWATER_GENERAL = 2047
    private const val ENERGY_KJ = 1062
    private const val PROTEIN = 1003
    private const val FAT = 1004
    private const val CARBS = 1005
    private const val FIBER = 1079
    private const val SUGARS = 2000
    private const val SUGARS_NLEA = 1063
    private const val SODIUM = 1093

    val DATA_TYPES = listOf("Foundation", "SR Legacy", "Survey (FNDDS)", "Branded")

    fun searchBody(query: String, pageSize: Int): JSONObject = JSONObject()
        .put("query", query)
        .put("pageSize", pageSize)
        .put("dataType", JSONArray(DATA_TYPES))

    fun search(json: JSONObject): List<FoodHit> {
        val foods = json.optJSONArray("foods") ?: return emptyList()
        return (0 until foods.length()).mapNotNull { foods.optJSONObject(it)?.let(::food) }
    }

    fun food(f: JSONObject): FoodHit? {
        val id = f.opt("fdcId")?.toString()?.takeIf { it.isNotBlank() } ?: return null
        val name = f.str("description").ifBlank { return null }
        val values = mutableMapOf<Int, Double>()
        val arr = f.optJSONArray("foodNutrients") ?: JSONArray()
        for (i in 0 until arr.length()) {
            val n = arr.optJSONObject(i) ?: continue
            val nid = n.optInt("nutrientId", -1).takeIf { it > 0 } ?: continue
            val v = n.num("value") ?: continue
            values.putIfAbsent(nid, v)
        }
        val protein = values[PROTEIN]
        val fat = values[FAT]
        val carbs = values[CARBS]
        // Foundation foods report Atwater energy (2047/2048) instead of 1008.
        val kcal = values[ENERGY] ?: values[ENERGY_ATWATER_SPECIFIC] ?: values[ENERGY_ATWATER_GENERAL]
            ?: values[ENERGY_KJ]?.div(4.184)
            ?: if (protein != null || fat != null || carbs != null) (protein ?: 0.0) * 4 + (carbs ?: 0.0) * 4 + (fat ?: 0.0) * 9 else return null
        val unit = f.str("servingSizeUnit").lowercase()
        val serving = f.num("servingSize")?.takeIf { it > 0 && (unit == "g" || unit == "grm" || unit == "ml" || unit == "mlt") }
        val household = f.str("householdServingFullText")
        val type = f.str("dataType")
        return FoodHit(
            source = FoodSource.USDA,
            sourceId = id,
            name = prettify(name),
            brand = f.str("brandName").ifBlank { f.str("brandOwner") },
            per100 = Nutrients(
                kcal = kcal,
                protein = protein ?: 0.0,
                carbs = carbs ?: 0.0, // can be slightly negative "by difference"; sanitized to 0
                fat = fat ?: 0.0,
                fiber = values[FIBER],
                sugar = values[SUGARS] ?: values[SUGARS_NLEA],
                sodiumMg = values[SODIUM],
            ).sanitized(),
            servingGrams = serving,
            servingLabel = household.ifBlank { serving?.let { "${com.nutrirecorder.app.data.fmt(it)} ${if (unit.startsWith("m")) "ml" else "g"}" }.orEmpty() },
            detail = type,
        )
    }

    /** "CHICKEN BREAST, RAW" → "Chicken breast, raw"; mixed-case names are kept. */
    fun prettify(s: String): String =
        if (s.any { it.isLowerCase() }) s else s.lowercase().replaceFirstChar { it.titlecase() }
}

class UsdaClient(private val apiKey: () -> String, private val http: OkHttpClient = FoodHttp.client) {
    /**
     * POST with a JSON body: the GET form with `dataType=Foundation,SR Legacy,…` in one parameter
     * is now refused with HTTP 400. The key goes in a header so it stays out of URLs.
     */
    suspend fun search(query: String, pageSize: Int = 25): List<FoodHit> {
        val body = UsdaParser.searchBody(query, pageSize)
        val json = FoodHttp.postJson(http, URL, body, mapOf("X-Api-Key" to apiKey().ifBlank { "DEMO_KEY" }))
        return UsdaParser.search(json)
    }

    private companion object {
        const val URL = "https://api.nal.usda.gov/fdc/v1/foods/search"
    }
}
