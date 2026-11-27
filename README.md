# NutriRecorder

An Android app (Kotlin, Jetpack Compose) for recording what you eat every day: calories, protein, carbs, fat and fibre against your own targets. It is the nutrition companion to **LiftTracker** and **Run Analyzer**, shares their look, AI layer and Health Connect approach, and can read your training from them.

## Features

**Food diary**
- Today screen: calorie ring, macro bars against the targets that applied that day, breakfast / lunch / dinner / snacks.
- Add food by search, saved meals, photo (AI), barcode scan or quick add (calories and macros).
- Edit, scale (×½, ×1½, ×2), move between meals or delete entries; copy a meal from another day to today; save a meal slot as a reusable meal.
- Trends: 7 / 30 / 90-day calories and protein, averages per logged day, days within ±10 % of target.

**Your own foods and meals**
- Custom foods per 100 g or per serving (with or without a serving weight), with optional barcode so a later scan finds them.
- Meals / recipes built from foods, online results or typed-in items, with "makes N servings"; log any number of servings in one tap.

**Free online food databases**
- **USDA, offline** (built in, public domain): 13,568 generic foods from SR Legacy 2018-04, Foundation 2025-04 and FNDDS survey 2024-10, searched instantly as you type, with no network. The asset `app/src/main/assets/usda_foods.tsv` (1.3 MB, about 370 KB compressed in the APK) is made by `docs/build_usda.py` from the FoodData Central CSV downloads (`python3 -I docs/build_usda.py <folder with the unzipped CSV dirs> app/src/main/assets/usda_foods.tsv`); it is loaded into its own `usda_reference.db` on first launch, never the diary database.
- **Open Food Facts** (packaged foods, barcodes; no key). Search uses Search-a-licious, then one structured query for nutrients.
- **USDA FoodData Central** (raw ingredients and branded foods). Works with the shared `DEMO_KEY` (30 searches an hour); add a free personal key in Settings for 1000.
- Your library shows up while typing; online databases are searched on submit (they rate-limit), each showing results as soon as it answers.
- Handles kJ-only energy, salt-only sodium, USDA Atwater energy for Foundation foods and slightly negative "by difference" carbs.

**Photo → nutrition (AI)**
- Take a photo or pick one; add notes ("ate half", "cooked in olive oil"); your AI provider returns each food with weight, calories and macros.
- Review and edit before logging (changing the weight scales the values), log to any meal, or save as a meal. The photo is kept with the diary entries.

**Targets and profile**
- Set targets yourself, use the calculator (Mifflin-St Jeor or Katch-McArdle × activity, goal rate × 7700 kcal/kg with safety caps; protein by training type on a reference weight; fat floor; fibre 14 g/1000 kcal), or ask your AI, which sees your profile, the last 4 weeks of training and the calculator estimate, and explains its numbers.
- Targets keep their history, so past days are judged against the targets that applied then.
- Weight, height and body fat can be filled in from Health Connect or Samsung Health.

**Training sources** (Profile → Training sources)
- **Health Connect**: workouts, active energy, steps.
- **Samsung Health** via the Samsung Health Data SDK (needs Samsung Health's developer mode for data read, like Run Analyzer).
- **LiftTracker** through its export provider (`content://com.lifttracker.app.export/workouts.json`; you grant NutriRecorder the "Read Lift Tracker workout exports" permission).
- **Run Analyzer** through `content://com.healthanalyzer.app.export/runs.json` once Run Analyzer offers that export (current versions don't; NutriRecorder says so).
- The same workout reaching several sources is counted once (richest source wins).

**Health Connect sync**
- Each diary entry is written as a `NutritionRecord` (meal type, energy, protein, carbs, fat, fibre, sugar, sodium). Edits update the same record, deletes remove it.
- Works like an outbox: changes made while sync is off or Health Connect is unreachable are sent later, never lost.

**For your other apps**
- NutriRecorder exposes its log at `content://com.nutrirecorder.app.export/nutrition.json?days=30` (daily totals, entries and targets), protected by the runtime permission `com.nutrirecorder.app.permission.READ_EXPORT` (the same scheme LiftTracker uses) and readable only by LiftTracker and Run Analyzer.

**AI providers (bring your own model)**: same list as Run Analyzer: Anthropic, OpenAI, Gemini, ChatGPT sign-in (Codex), OpenRouter, DeepSeek, Qwen, Kimi, GLM, SiliconFlow, Groq, xAI, Mistral, Ollama / LM Studio on your LAN, or any OpenAI-compatible endpoint. Keys are encrypted with the Android Keystore. Photo estimates and targets can each use their own provider and model (photos need a model that accepts images).

## Privacy

Everything stays on the phone. Data leaves it only when you ask: food searches go to Open Food Facts / USDA, photos and AI questions to your AI provider, synced entries to Health Connect. Open Food Facts receives a generic app name as User-Agent, no personal details. Plain-HTTP endpoints are allowed so local models work; anything sent to an `http://` URL is unencrypted.

## Building

1. Android Studio (JDK 17, SDK 36). Same toolchain as Run Analyzer (AGP 9.5, Kotlin 2.2, Gradle 9.6).
2. **Samsung Health Data SDK** isn't in the repository. Copy `samsung-health-data-api-1.1.0.aar` (from [developer.samsung.com/health/data](https://developer.samsung.com/health/data), or from Run Analyzer's `app/libs/`) into `app/libs/`.
3. `./gradlew installDebug` (debug builds install as `com.nutrirecorder.app.dev` next to a release build).
4. Unit tests: `./gradlew testDebugUnitTest`. Compose UI and database tests: `./gradlew connectedDebugAndroidTest` (they use an in-memory database and never touch real data).

Release signing reads the same `HEALTHANALYZER_*` properties from `~/.gradle/gradle.properties` as LiftTracker and Run Analyzer, so all three apps share a key.

The launcher icon is drawn by `docs/icons/make_icon.py` (neon apple with a heartbeat, cyan → magenta → orange on dark navy, matching the other two apps).
