package com.nutrirecorder.app.backup

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.nutrirecorder.app.NutriApp
import com.nutrirecorder.app.ai.AiProviderEntity
import com.nutrirecorder.app.ai.KeyCipher
import com.nutrirecorder.app.ai.Protocol
import com.nutrirecorder.app.data.FoodEntity
import com.nutrirecorder.app.data.HcPendingDelete
import com.nutrirecorder.app.data.LogEntryEntity
import com.nutrirecorder.app.data.MealEntity
import com.nutrirecorder.app.data.MealItemEntity
import com.nutrirecorder.app.data.TargetEntity
import androidx.room.withTransaction
import java.io.BufferedReader
import java.io.File
import java.io.IOException
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

enum class BackupKind(val fileTag: String, val label: String) {
    CONFIG("config", "Settings & API keys"),
    DATA("data", "Diary, foods & meals"),
}

/** What a backup holds, read from its manifest.json. */
data class BackupManifest(
    val kind: BackupKind,
    val createdAt: String,
    val device: String,
    val appVersion: String,
    val counts: Map<String, Int>,
) {
    fun summary(): String = counts.entries.joinToString(", ") { (k, v) -> "$v $k" }
}

/** WebDAV folder settings; the password is stored encrypted with [KeyCipher]. */
data class WebDavSettings(val url: String = "", val user: String = "", val password: String = "") {
    val isSet: Boolean get() = url.startsWith("http")

    companion object {
        const val PREFS = "webdav"
        fun load(context: Context): WebDavSettings {
            val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            return WebDavSettings(
                url = p.getString("url", "").orEmpty(),
                user = p.getString("user", "").orEmpty(),
                password = p.getString("password", null)?.let { runCatching { KeyCipher.decrypt(it) }.getOrNull() }.orEmpty(),
            )
        }

        fun save(context: Context, s: WebDavSettings) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString("url", s.url.trim())
                .putString("user", s.user.trim())
                .putString("password", KeyCipher.encrypt(s.password))
                .apply()
        }
    }
}

/**
 * Builds and restores backup files. A backup is a zip with `manifest.json` plus:
 *  - config: `config.json` – AI providers with their API keys in plain text (the file is always
 *    password-encrypted for that reason) and the app's preference files (profile, app settings incl.
 *    the USDA key, AI job settings, appearance, WebDAV login).
 *  - data: `entries.jsonl` (the diary), `foods.jsonl`, `meals.jsonl`, `meal_items.jsonl`,
 *    `targets.jsonl`, `day_targets.jsonl`. Photos and food / meal thumbnails are not included.
 * The zip is optionally encrypted with [BackupCrypto] (required for config).
 */
class BackupManager(private val context: Context) {

    private val app = context.applicationContext as NutriApp
    private val dao get() = app.database.backupDao()
    private val gson: Gson = GsonBuilder().disableHtmlEscaping().create()

    fun fileName(kind: BackupKind, encrypted: Boolean): String =
        "$FILE_PREFIX${kind.fileTag}-${LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmm"))}" +
            if (encrypted) ".nrbackup" else ".zip"

    // ---- Create -------------------------------------------------------------------------------

    /** Writes a backup to [out]. Returns its manifest. [password] null = unencrypted (data only). */
    suspend fun create(kind: BackupKind, out: File, password: CharArray?, progress: (String) -> Unit = {}): BackupManifest {
        require(kind == BackupKind.DATA || password != null) { "Settings backups need a password – they contain your API keys." }
        val zip = File.createTempFile("backup", ".zip", context.cacheDir)
        try {
            lateinit var manifest: BackupManifest
            ZipOutputStream(zip.outputStream().buffered()).use { z ->
                val counts = when (kind) {
                    BackupKind.CONFIG -> writeConfig(z)
                    // One transaction: a meal saved or an entry deleted meanwhile can't tear the snapshot.
                    BackupKind.DATA -> app.database.withTransaction { writeData(z, progress) }
                }
                manifest = BackupManifest(
                    kind = kind,
                    createdAt = LocalDateTime.now().withNano(0).toString(),
                    device = "${Build.MANUFACTURER} ${Build.MODEL}",
                    appVersion = runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull().orEmpty(),
                    counts = counts,
                )
                // Written last because the counts are only known now; ZipFile reads entries in any order.
                z.putNextEntry(ZipEntry(MANIFEST)); z.write(gson.toJson(manifest).toByteArray()); z.closeEntry()
            }
            if (password != null) {
                progress("Encrypting…")
                BackupCrypto.encrypt(zip, out, password)
            } else {
                zip.copyTo(out, overwrite = true)
            }
            return manifest
        } finally {
            zip.delete()
        }
    }

    private suspend fun writeConfig(z: ZipOutputStream): Map<String, Int> {
        val providers = app.database.providerDao().all()
        val root = JsonObject().apply {
            add("providers", JsonArray().apply {
                providers.forEach { p ->
                    add(gson.toJsonTree(p).asJsonObject.apply {
                        remove("encryptedKey")
                        addProperty("apiKey", runCatching { KeyCipher.decrypt(p.encryptedKey) }.getOrDefault(""))
                    })
                }
            })
            add("prefs", JsonObject().apply { PREF_FILES.forEach { name -> add(name, dumpPrefs(name)) } })
        }
        z.putNextEntry(ZipEntry(CONFIG_JSON)); z.write(gson.toJson(root).toByteArray()); z.closeEntry()
        val webdav = WebDavSettings.load(context).isSet
        return buildMap {
            put("AI providers", providers.size)
            if (app.prefs.usdaApiKey.isNotBlank()) put("USDA key", 1)
            if (webdav) put("WebDAV login", 1)
        }
    }

    private suspend fun writeData(z: ZipOutputStream, progress: (String) -> Unit): Map<String, Int> {
        val counts = linkedMapOf<String, Int>()
        val writer = OutputStreamWriter(z, Charsets.UTF_8)
        suspend fun <T> table(entry: String, label: String, pageSize: Int, page: suspend (Int, Int) -> List<T>) {
            z.putNextEntry(ZipEntry(entry))
            var offset = 0
            while (true) {
                val rows = page(pageSize, offset)
                rows.forEach { writer.write(gson.toJson(it)); writer.write("\n") }
                writer.flush()
                offset += rows.size
                progress("Backing up $label… $offset")
                if (rows.size < pageSize) break
            }
            z.closeEntry()
            counts[label] = offset
        }
        fun <T> once(list: List<T>): suspend (Int, Int) -> List<T> = { _, o -> if (o == 0) list else emptyList() }
        table(ENTRIES, "diary entries", 1000) { l, o -> dao.entriesPage(l, o) }
        table(FOODS, "foods", Int.MAX_VALUE, once(dao.allFoods()))
        table(MEALS, "meals", Int.MAX_VALUE, once(dao.allMeals()))
        table(MEAL_ITEMS, "meal ingredients", Int.MAX_VALUE, once(dao.allMealItems()))
        table(TARGETS, "target changes", Int.MAX_VALUE, once(dao.allTargets()))
        table(DAY_TARGETS, "day targets", Int.MAX_VALUE, once(dao.allDayTargets()))
        table(DAY_STATUS, "weekly budget days", Int.MAX_VALUE, once(dao.allDayStatuses()))
        counts.remove("meal ingredients")
        counts.remove("weekly budget days")
        return counts
    }

    // ---- Restore ------------------------------------------------------------------------------

    /** Decrypts (if needed) into a plain zip and reads its manifest. Caller deletes [Opened.zip]. */
    fun open(file: File, password: CharArray?): Opened {
        val zip = if (BackupCrypto.isEncrypted(file)) {
            password ?: throw WrongPasswordException()
            File.createTempFile("restore", ".zip", context.cacheDir).also {
                try { BackupCrypto.decrypt(file, it, password) } catch (e: Exception) { it.delete(); throw e }
            }
        } else file
        val manifest = try {
            ZipFile(zip).use { z ->
                val e = z.getEntry(MANIFEST) ?: throw IOException("This isn't a NutriRecorder backup (no manifest)")
                gson.fromJson(z.getInputStream(e).reader().readText(), BackupManifest::class.java)
            }
        } catch (e: java.util.zip.ZipException) {
            throw IOException("This isn't a NutriRecorder backup file")
        }
        return Opened(zip, manifest, temporary = zip != file)
    }

    data class Opened(val zip: File, val manifest: BackupManifest, val temporary: Boolean) {
        fun cleanup() { if (temporary) zip.delete() }
    }

    /** Replaces the current settings or data with the backup's. */
    suspend fun restore(opened: Opened, progress: (String) -> Unit = {}) {
        ZipFile(opened.zip).use { z ->
            when (opened.manifest.kind) {
                BackupKind.CONFIG -> restoreConfig(z)
                BackupKind.DATA -> restoreData(z, progress)
            }
        }
    }

    private suspend fun restoreConfig(z: ZipFile) {
        val root = z.getInputStream(z.getEntry(CONFIG_JSON) ?: throw IOException("config.json missing"))
            .reader().use { JsonParser.parseReader(it).asJsonObject }
        val providers = root.getAsJsonArray("providers").map { e ->
            val o = e.asJsonObject
            val key = o.get("apiKey")?.takeIf { it.isJsonPrimitive }?.asString.orEmpty()
            o.remove("apiKey")
            o.addProperty("encryptedKey", KeyCipher.encrypt(key)) // re-encrypt with this phone's keystore
            if (runCatching { Protocol.valueOf(o.get("protocol").asString) }.isFailure) o.addProperty("protocol", Protocol.OPENAI.name)
            if (o.get("thinkingLevel") == null || runCatching { com.nutrirecorder.app.ai.ThinkingLevel.valueOf(o.get("thinkingLevel").asString) }.isFailure) {
                o.addProperty("thinkingLevel", com.nutrirecorder.app.ai.ThinkingLevel.DEFAULT.name)
            }
            gson.fromJson(o, AiProviderEntity::class.java)
        }
        // Read every preference file first, so a damaged backup fails before anything is replaced.
        val prefWrites = root.getAsJsonObject("prefs")?.entrySet().orEmpty()
            .filter { it.key in PREF_FILES }
            .map { (name, values) -> name to parsePrefs(name, values.asJsonObject) }
        app.database.withTransaction { dao.deleteProviders(); dao.insertProviders(providers) }
        prefWrites.forEach { (name, apply) ->
            val edit = prefs(name).edit().clear()
            apply(edit)
            if (!edit.commit()) throw IOException("Couldn't save the restored $name settings")
        }
    }

    /**
     * Replaces the diary, foods, meals and targets. Health Connect is kept in step: records of
     * entries that aren't in the backup are queued for deletion, and every restored entry is
     * marked for writing with a newer version, so the next sync puts Health Connect in line.
     */
    private suspend fun restoreData(z: ZipFile, progress: (String) -> Unit) {
        // Check every table is present before deleting anything.
        listOf(ENTRIES, FOODS, MEALS, MEAL_ITEMS, TARGETS).forEach { if (z.getEntry(it) == null) throw IOException("Backup is missing $it") }
        val restoredIds = HashSet<String>()
        val now = System.currentTimeMillis()
        val photoDir = com.nutrirecorder.app.ui.Photos.dir(context).canonicalPath + File.separator
        val thumbDir = com.nutrirecorder.app.ui.Photos.thumbDir(context).canonicalPath + File.separator
        // Thumbnails aren't in backups either; same rule as entry photos, inside the thumbnail folder.
        fun thumb(path: String?) = path?.takeIf { p -> File(p).let { it.isFile && it.canonicalPath.startsWith(thumbDir) } }
        app.database.withTransaction {
            // Versions already used on this phone: a restored entry must go above them, or Health
            // Connect would ignore its write as older than what it has.
            val beforeVersions = dao.entryVersions().associate { it.hcClientId to it.version }
            dao.deleteEntries()
            readLines(z, ENTRIES, 1000, LogEntryEntity::class.java) { batch, n ->
                dao.insertEntries(
                    batch.map { e ->
                        restoredIds += e.hcClientId
                        // Photos aren't in backups; keep the link only when the file is still on this phone.
                        // Only a file inside this app's photo folder: a crafted backup must not make a later
                        // delete remove some other file.
                        e.copy(
                            photoPath = e.photoPath?.takeIf { path -> File(path).let { it.isFile && it.canonicalPath.startsWith(photoDir) } },
                            version = LogEntryEntity.nextVersion(maxOf(e.version, beforeVersions[e.hcClientId] ?: 0L), now),
                            hcSyncedVersion = 0,
                        )
                    },
                )
                progress("Restoring diary… $n")
            }
            val outbox = app.database.outboxDao()
            beforeVersions.keys.filterNot { it in restoredIds }.forEach { outbox.queue(HcPendingDelete(it)) }
            restoredIds.chunked(500).forEach { outbox.clear(it) }

            dao.deleteMealItems(); dao.deleteMeals(); dao.deleteFoods(); dao.deleteTargets(); dao.deleteDayTargets(); dao.deleteDayStatuses()
            readLines(z, FOODS, 500, FoodEntity::class.java) { b, _ -> dao.insertFoods(b.map { it.copy(photoPath = thumb(it.photoPath)) }) }
            // Backups from before barcodes had their own column keep them in sourceId (inside this transaction).
            com.nutrirecorder.app.data.BarcodeMigration.BARCODE_BACKFILL.forEach { app.database.openHelper.writableDatabase.execSQL(it) }
            readLines(z, MEALS, 500, MealEntity::class.java) { b, _ -> dao.insertMeals(b.map { it.copy(photoPath = thumb(it.photoPath)) }) }
            readLines(z, MEAL_ITEMS, 500, MealItemEntity::class.java) { b, _ -> dao.insertMealItems(b) }
            // Gson skips constructor defaults: an older backup without weekday plans gets "" here, not null.
            readLines(z, TARGETS, 500, TargetEntity::class.java) { b, _ -> dao.insertTargets(b.map { @Suppress("SENSELESS_COMPARISON") if (it.weekdays == null) it.copy(weekdays = "") else it }) }
            // Backups made before per-day targets have no such table.
            if (z.getEntry(DAY_TARGETS) != null) readLines(z, DAY_TARGETS, 500, com.nutrirecorder.app.data.DayTargetEntity::class.java) { b, _ -> dao.insertDayTargets(b) }
            // Nor before the weekly budget.
            if (z.getEntry(DAY_STATUS) != null) readLines(z, DAY_STATUS, 500, com.nutrirecorder.app.data.DayStatusEntity::class.java) { b, _ -> dao.insertDayStatuses(b) }
        }
        if (app.prefs.hcAutoSync) app.syncHealthConnect()
    }

    private suspend fun <T> readLines(z: ZipFile, entry: String, batchSize: Int, type: Class<T>, onBatch: suspend (List<T>, Int) -> Unit) {
        BufferedReader(InputStreamReader(z.getInputStream(z.getEntry(entry)), Charsets.UTF_8)).use { r ->
            val batch = ArrayList<T>(batchSize)
            var n = 0
            while (true) {
                val line = r.readLine() ?: break
                if (line.isBlank()) continue
                batch += gson.fromJson(line, type)
                n++
                if (batch.size >= batchSize) { onBatch(batch.toList(), n); batch.clear() }
            }
            if (batch.isNotEmpty()) onBatch(batch.toList(), n)
        }
    }

    // ---- SharedPreferences <-> JSON (secrets in plain text, re-encrypted on restore) ----------

    private fun prefs(name: String): SharedPreferences = context.getSharedPreferences(name, Context.MODE_PRIVATE)

    private fun dumpPrefs(name: String): JsonObject = JsonObject().apply {
        prefs(name).all.forEach { (key, value) ->
            val secret = key in SECRETS[name].orEmpty()
            add(key, JsonObject().apply {
                when (value) {
                    is String -> {
                        addProperty("t", "s")
                        addProperty("v", if (secret) runCatching { KeyCipher.decrypt(value) }.getOrDefault("") else value)
                    }
                    is Int -> { addProperty("t", "i"); addProperty("v", value) }
                    is Long -> { addProperty("t", "l"); addProperty("v", value) }
                    is Float -> { addProperty("t", "f"); addProperty("v", value) }
                    is Boolean -> { addProperty("t", "b"); addProperty("v", value) }
                    is Set<*> -> { addProperty("t", "set"); add("v", JsonArray().apply { value.forEach { add(it.toString()) } }) }
                    else -> return@forEach
                }
            })
        }
    }

    /** Parses (and re-encrypts) one preference file; the returned function only writes. */
    private fun parsePrefs(name: String, values: JsonObject): (SharedPreferences.Editor) -> Unit {
        val ops: List<(SharedPreferences.Editor) -> Unit> = values.entrySet().mapNotNull { (key, e) ->
            val o = e.asJsonObject
            val v = o.get("v")
            when (o.get("t").asString) {
                "s" -> (if (key in SECRETS[name].orEmpty()) KeyCipher.encrypt(v.asString) else v.asString).let { s -> { ed: SharedPreferences.Editor -> ed.putString(key, s) } }
                "i" -> v.asInt.let { n -> { ed: SharedPreferences.Editor -> ed.putInt(key, n) } }
                "l" -> v.asLong.let { n -> { ed: SharedPreferences.Editor -> ed.putLong(key, n) } }
                "f" -> v.asFloat.let { n -> { ed: SharedPreferences.Editor -> ed.putFloat(key, n) } }
                "b" -> v.asBoolean.let { n -> { ed: SharedPreferences.Editor -> ed.putBoolean(key, n) } }
                "set" -> v.asJsonArray.map { it.asString }.toSet().let { n -> { ed: SharedPreferences.Editor -> ed.putStringSet(key, n) } }
                else -> null
            }
        }
        return { ed -> ops.forEach { it(ed) } }
    }

    companion object {
        private const val MANIFEST = "manifest.json"
        private const val CONFIG_JSON = "config.json"
        private const val ENTRIES = "entries.jsonl"
        private const val FOODS = "foods.jsonl"
        private const val MEALS = "meals.jsonl"
        private const val MEAL_ITEMS = "meal_items.jsonl"
        private const val TARGETS = "targets.jsonl"
        private const val DAY_TARGETS = "day_targets.jsonl"
        private const val DAY_STATUS = "day_status.jsonl"

        /** Start of every backup file name (manual and automatic). */
        const val FILE_PREFIX = "NutriRecorder-"

        /** Preference files that make up "settings". */
        val PREF_FILES = listOf("profile", "app_prefs", "ai_settings", "ui_settings", WebDavSettings.PREFS)

        /** Values stored with [KeyCipher]; exported decrypted, re-encrypted on restore. */
        private val SECRETS = mapOf(
            WebDavSettings.PREFS to setOf("password"),
        )
    }
}
