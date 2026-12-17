# NutriRecorder

An Android app (Kotlin, Jetpack Compose) for recording what you eat every day: calories, protein, carbs, fat and fibre against your own targets. It is the nutrition companion to **LiftTracker** and **Run Analyzer** and shares their look, AI layer and Health Connect approach. Training is read from Health Connect and Samsung Health, where those apps already write it.

## Features

**Food diary**
- Today screen: calorie ring, macro bars against the targets that applied that day, breakfast / lunch / dinner / snacks.
- Add food by search, saved meals, photo (AI), barcode scan or quick add (calories and macros).
- Edit, scale (×½, ×1½, ×2), move between meals or delete entries; save a meal slot as a reusable meal.
- Long-press an entry to select several (or "Select items" in a meal's menu), then copy or move them to any day and meal, save them as a meal, or delete them.
- "Copy from another day…" in a meal's menu: browse any day and tick what to copy in (starts on the day before, same meal ticked). "Copy to today" copies a whole meal from a past day.
- Deleting, moving and copying show an Undo button for a few seconds; an undone delete goes back to Health Connect too.
- Trends: 7 / 30 / 90-day calories and protein, averages per logged day, days within ±10 % of target, and a month calendar coloured on target / under / over (each day against its own target, a dot when protein was met; the first day of the week is a setting); tap a day to open it.
- Weight on Trends: weigh-ins, body fat and muscle from Health Connect and Samsung Health against your intake, with a trend line and a plan check (measured weekly change against your goal, estimated maintenance, and the intake that would meet the goal).
- The calorie ring can use the theme colours or be split by macro: protein, carbs and fat each take their share of the eaten calories (Settings → Appearance → Calorie ring).

**Home-screen widgets**
- 4×1: ring, calories left, protein / carbs / fat and a + button that opens Add food.
- 4×2: date, ring, four macro bars and shortcuts for Photo (AI), Scan, Search and Quick add.
- 2×2: large ring with mini protein / carbs / fat bars.
- Tapping elsewhere opens Today. They update when the diary or targets change and at midnight, and the picker shows a preview.
- Style (Settings → Home-screen widgets, or long-press a widget → Settings): background (same as app, follow phone, dark, light, black), opacity, ring and button colours, ring style and corners. The launcher may keep its own outer corner rounding.

**Your own foods and meals**
- Custom foods per 100 g or per serving (with or without a serving weight).
- Barcodes on any saved food, so scanning the package opens it: a scan that finds nothing can start a new food (label photo or typed values) or be linked to a food you already have, and the food editor adds, changes or removes a food's barcode.
- Meals / recipes built from foods, online results or typed-in items, with "makes N servings"; log any number of servings in one tap.
- "Fill in with AI": describe a food (or paste its label) and your AI fills in its values; describe a meal and it adds the ingredients with amounts. Everything stays editable before saving.

**Free online food databases**
- **USDA, offline** (built in, public domain): 13,568 generic foods from SR Legacy 2018-04, Foundation 2025-04 and FNDDS survey 2024-10, searched instantly as you type, with no network. The asset `app/src/main/assets/usda_foods.tsv` (1.3 MB, about 370 KB compressed in the APK) is made by `docs/build_usda.py` from the FoodData Central CSV downloads (`python3 -I docs/build_usda.py <folder with the unzipped CSV dirs> app/src/main/assets/usda_foods.tsv`); it is loaded into its own `usda_reference.db` on first launch, never the diary database.
- **Open Food Facts** (packaged foods, barcodes; no key). Search uses Search-a-licious, then one structured query for nutrients.
- **USDA FoodData Central** (raw ingredients and branded foods). Works with the shared `DEMO_KEY` (30 searches an hour); add a free personal key in Settings for 1000.
- Local first: your foods and the offline USDA copy show while typing; Open Food Facts and USDA online are searched only when you tap "Search online" (they rate-limit), each showing results as soon as it answers.
- Handles kJ-only energy, salt-only sodium, USDA Atwater energy for Foundation foods and slightly negative "by difference" carbs.

**Photo → nutrition (AI)**
- Take a photo or pick one; add notes ("ate half", "cooked in olive oil"); your AI provider returns each food with weight, calories and macros.
- Up to 4 photos of one meal (other angles, close-ups, the package or its nutrition label) are estimated together, each food once; a nutrition facts table in a photo supplies its printed values.
- Under each estimated item, chips offer your own foods and meals, else foods from the offline USDA copy (and online on request). An exact match is picked for you; tapping a chip swaps that food in at the same weight, tapping it again goes back to the AI's values. The AI also gives each item an English name, so Chinese items match English foods.
- Review and edit before logging (changing the weight scales the values), log to any meal, or save as a meal. The first photo is kept with the diary entries.

**Voice input** (the microphone in every AI box)
- Speech becomes text on the phone. Settings → Voice input downloads the **X-ASR** offline model (one model for English, Mandarin and the two mixed in a sentence, with punctuation; 136 MB download, about 176 MB installed, from the [sherpa-onnx releases](https://github.com/k2-fsa/sherpa-onnx/releases/tag/asr-models), checked against its SHA-256). It runs through [sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx) with your foods, meals and own words as hotwords. Until it is downloaded, or if you choose so, the phone's own recognizer is used.
- Mis-heard food names are fixed afterwards from the same dictionary (艳麦粥 → 燕麦粥, "oat meal" → oatmeal). This also covers rare characters the model can't write at all: X-ASR has no 蛳, so it hears 螺丝粉 and the dictionary turns it into your 螺蛳粉.
- X-ASR is Apache 2.0, Silero VAD (which splits speech at pauses) MIT.

**Targets and profile**
- Set targets yourself, use the calculator (Mifflin-St Jeor or Katch-McArdle × activity, goal rate × 7700 kcal/kg with safety caps; protein by training type on a reference weight; fat floor; fibre 14 g/1000 kcal), or ask your AI, which sees your profile, the last 4 weeks of training and the calculator estimate, and explains its numbers.
- Targets keep their history, so past days are judged against the targets that applied then.
- Weekday plan (Profile → Daily targets): add or take off calories and macros on chosen weekdays (e.g. Sunday long run +600 kcal, mostly carbs), by hand or suggested by your AI from your training. Stored as differences, so it carries over when the base targets change.
- One day's targets (Today → Summary → Adjust): let your AI fine-tune the shown day for its training and the next day's plan (a minor change, capped at ±20 % calories), or type your own; "Back to plan" undoes it.
- Weekly budget (Profile, off by default): what earlier days left under or ran over is spread over the rest of the week (at most ±300 kcal or 15 % a day, protein unchanged), so the week lands on the sum of its daily plans. Days count once they look fully logged, or you mark them counted or left out. A day you or the AI change keeps following the week, and the days left give the change back.
- Weight, height and body fat can be filled in from Health Connect or Samsung Health.

**Training sources** (Profile → Training sources)
- **Health Connect**: workouts, active energy, steps.
- **Samsung Health** via the Samsung Health Data SDK (needs Samsung Health's developer mode for data read, like Run Analyzer).
- The same workout reaching several sources is counted once (richest source wins).

**Health Connect sync**
- Each diary entry is written as a `NutritionRecord` (meal type, energy, protein, carbs, fat, fibre, sugar, sodium). Edits update the same record, deletes remove it.
- Works like an outbox: changes made while sync is off or Health Connect is unreachable are sent later, never lost.

**Backup** (Settings → Backup, same design as Run Analyzer)
- Back up to a file on the phone (any folder, via the system file picker) or a WebDAV folder (Nextcloud, Jianguoyun, …; files go into a `NutriRecorder` subfolder), by hand or automatically every 6 h to weekly, keeping the newest 3–30 automatic copies.
- Two kinds: "Diary, foods & meals" (optionally password-encrypted) and "Settings & API keys" (always encrypted, AES-256-GCM with a PBKDF2 key). Photos are not included.
- Restoring the diary also brings Health Connect in line: entries not in the backup are removed there, restored ones are written again.

**For your other apps**
- NutriRecorder exposes its log at `content://com.nutrirecorder.app.export/nutrition.json?days=30` (daily totals, entries and targets), protected by the runtime permission `com.nutrirecorder.app.permission.READ_EXPORT` (the same scheme LiftTracker uses) and readable only by LiftTracker and Run Analyzer.

**Settings** are grouped (AI, Data, App) with one page per section.

**AI providers (bring your own model)**: same list as Run Analyzer: Anthropic, OpenAI, Gemini, ChatGPT sign-in (Codex), OpenRouter, DeepSeek, Qwen, Kimi, GLM, SiliconFlow, Groq, xAI, Mistral, Ollama / LM Studio on your LAN, or any OpenAI-compatible endpoint. Keys are encrypted with the Android Keystore. Photo estimates and targets can each use their own provider and model (photos need a model that accepts images). **General instructions** (Settings → AI) go with every AI job, whatever the provider, for example to have answers and food names in Chinese.

## Privacy

Everything stays on the phone. Data leaves it only when you ask: food searches go to Open Food Facts / USDA, photos and AI questions to your AI provider, synced entries to Health Connect. Voice input with X-ASR stays on the phone (the model itself comes from GitHub); the phone's own recognizer, used until the model is downloaded or when you choose it, may send speech to its maker's servers. Open Food Facts receives a generic app name as User-Agent, no personal details. Plain-HTTP endpoints are allowed so local models work; anything sent to an `http://` URL is unencrypted.

## Building

1. Android Studio (JDK 17, SDK 36). Same toolchain as Run Analyzer (AGP 9.5, Kotlin 2.2, Gradle 9.6).
2. **Samsung Health Data SDK** isn't in the repository. Copy `samsung-health-data-api-1.1.0.aar` (from [developer.samsung.com/health/data](https://developer.samsung.com/health/data), or from Run Analyzer's `app/libs/`) into `app/libs/`.
   **sherpa-onnx** (offline speech recognition) isn't either: download `sherpa-onnx-1.13.8.aar` from the [v1.13.8 release](https://github.com/k2-fsa/sherpa-onnx/releases/tag/v1.13.8) (SHA-256 `633c24321e06b1fe79feafa03ea16cbc0f8a286641e2da3559bac91bdb13bd96`) into `app/libs/`. The speech model itself isn't bundled; the app downloads it in Settings → Voice input.
3. `./gradlew installDebug` (debug builds install as `com.nutrirecorder.app.dev` next to a release build).
4. Unit tests: `./gradlew testDebugUnitTest`. Compose UI and database tests: `./gradlew connectedDebugAndroidTest` (they use an in-memory database and never touch real data).

Release signing reads the same `HEALTHANALYZER_*` properties from `~/.gradle/gradle.properties` as LiftTracker and Run Analyzer, so all three apps share a key.

The APK holds native code for 64-bit ARM only (`arm64-v8a`; the speech library is about 27 MB per ABI), so it runs on phones and on emulators on Apple silicon, not on x86 emulators.

The launcher icon is drawn by `docs/icons/make_icon.py` (neon apple with a heartbeat, cyan → magenta → orange on dark navy, matching the other two apps).
