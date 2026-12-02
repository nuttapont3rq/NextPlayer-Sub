# HANDOFF — nextplayers-sub

> อัปเดตล่าสุด: 2026-12-02 · ผู้รับช่วง: อ่านไฟล์นี้ก่อนแตะโค้ด
> สถานะ: security P0/P1 + DevOps + tests แก้แล้ว · **ยังไม่ได้ build APK สำเร็จ** (รายละเอียดในหัวข้อ 6)

---

## 1. โปรเจกต์นี้คืออะไร

Fork ของ [anilbeesetti/nextplayer](https://github.com/anilbeesetti/nextplayer) (Android video player, Kotlin + Jetpack Compose + Media3) ที่เพิ่มฟีเจอร์ **AI subtitles**:

```
SenseVoice (sherpa-onnx, on-device ASR)
   → HybridGroqTranslator (Groq → OpenRouter fallback → ML Kit on-device)
   → SRT cache (cacheDir/ai_srt/<sha256 ของ uri>.srt)
   → AiSubtitleOverlay (วาดซับทับวิดีโอ) / AiBatchManager (คิวแปลเบื้องหลัง)
```

| ข้อมูล | ค่า |
|---|---|
| Base | upstream `main` @ `f0a8d72` (2026-12-01) — **ตามหลังอยู่ 1 คอมมิต** (`#2161`) |
| เวอร์ชัน | `versionCode 78` / `0.21.0` |
| ขนาด | 811 ไฟล์, ~48.9 KLOC Kotlin (394 ไฟล์ใน `src/main`) |
| โมดูล | `:app`, `core/{common,data,database,datastore,domain,media,model,ui}`, `feature/{network,player,playlist,settings,videopicker}`, `:ktlint-rules` |
| เทสต์ | 100 local + 44 instrumented + **4 ไฟล์ใหม่ของ aisubs** |

**AI code อยู่ที่:** `app/src/main/java/dev/anilbeesetti/nextplayer/aisubs/**` (16 ไฟล์), `feature/player/src/main/java/.../ai/**` (3 ไฟล์), `feature/player/src/main/java/.../ui/AiSubtitleSettingsView.kt`

สัญญาข้ามโมดูล: `AiSubtitleProvider` (feature:player รู้จักแค่ interface) + `AiSubtitleHook` + `core/common/AiBatchBridge`.

---

## 2. Git state ในซิปนี้

repo ถูก `git init` ใหม่ (ไม่มี history เดิม) — 4 คอมมิต:

```
a7edde4 test: cover SRT cache, SRT formatting, translator fallbacks and key parsing
6a8fbb4 perf: event-driven AI subtitle overlay, throttled SRT cache, batch timeouts
2b7bf7e security: keep API keys out of backup, pin model hashes, add consent, drop all-files access
03fba5d chore: baseline import of nextplayers-sub backup
```

`03fba5d` = ซิปต้นฉบับที่ได้รับมา ใช้เป็น base สำหรับ diff ได้:
```bash
git diff 03fba5d..HEAD          # ทุกอย่างที่แก้ในรอบนี้
git diff 03fba5d..HEAD --stat
```

---

## 3. สิ่งที่แก้แล้วในรอบนี้ (และเหตุผล)

### 3.1 Security / privacy (P0)

| ไฟล์ | การเปลี่ยนแปลง |
|---|---|
| `app/src/main/res/xml/backup_rules.xml`, `data_extraction_rules.xml` | **exclude** `subx_ai_settings.xml`, `ai_subs_ui.xml`, `ai_batch.xml`, `sensevoice/`, `ai_log.txt`, cache — API key ไม่ถูกสำรองขึ้น Google Drive / ย้ายเครื่องอีก |
| `aisubs/data/model/ModelDownloadManager.kt` | **pin SHA-256 + ขนาด** ของ `model.int8.onnx` (239,233,841 B / `c71f0ce0…cd51`) และ `tokens.txt` (315,894 B / `f449eb28…a1dc`); ตรวจก่อน rename; รองรับ **resume** ด้วย `Range` |
| `aisubs/AiSubtitleProviderImpl.kt`, `feature/player/.../ai/AiSubtitleHook.kt`, `ui/AiSubtitleSettingsView.kt`, `ai/AiSettingsForm.kt` | **consent flow**: ปิดสวิตช์ไว้จนผู้ใช้กดยอมรับใน dialog (`networkConsent` StateFlow + `grantNetworkConsent()`); engine เองก็ปฏิเสธ `setEnabled(true)` ถ้ายังไม่ยอมรับ |
| `PRIVACY` | เขียนใหม่: ระบุชัดว่าอะไรอยู่ในเครื่อง อะไรถูกส่งออก (เฉพาะข้อความซับ ไปยัง Groq/OpenRouter) + offline fallback |
| `app/src/main/AndroidManifest.xml` | **ลบ `MANAGE_EXTERNAL_STORAGE`** (Play policy risk) |
| `aisubs/batch/SrtSaver.kt`, `aisubs/ui/AiBatchScreen.kt` | ลบ UI/โค้ดขอ All-files access; `BESIDE_VIDEO` พยายามเขียนตรงก่อน ถ้าไม่ได้ → `Download/NextSub` พร้อมข้อความบอก |

### 3.2 Performance (P1)

| ไฟล์ | การเปลี่ยนแปลง |
|---|---|
| `feature/player/.../ai/AiSubtitleOverlay.kt` | ลบ polling 100 ms ตลอดเวลา → ใช้ `Player.Listener` (`onMediaItemTransition`, `onPositionDiscontinuity`) เป็น event-driven; ตำแหน่งเล่นถูกอ่านเฉพาะตอนเปิดฟีเจอร์ (66 ms) และผลลัพธ์ผ่าน `derivedStateOf` → recompose เฉพาะตอน "cue ที่แสดง" เปลี่ยน; ค้นหา cue เปลี่ยนจาก O(n) เป็น **binary search** O(log n) (`cueAt`) |
| `aisubs/AiSubtitleProviderImpl.kt` | debounce: detach 1.5 s (กัน rotation/PiP ทำให้ ASR รีสตาร์ท), seek 400 ms (กัน scrubbing ถล่ม) |
| `aisubs/asr/SenseVoicePipeline.kt` | เขียน SRT cache แบบ throttle 20 s + force ตอนจบ (เดิมเขียนทั้งไฟล์ทุก ~4 ประโยค = O(n²) I/O) |
| `aisubs/batch/AiBatchManager.kt` | รอ Wi-Fi มีเพดาน 15 นาทีแล้ว fail พร้อมเหตุผล (เดิมวนไม่จำกัด) + `stopForForegroundTimeout()` |
| `aisubs/batch/AiBatchService.kt` | override `onTimeout` (Android 15+ จำกัด FGS `dataSync`) → หยุดคิวอย่างสุภาพแทนถูกฆ่า |

### 3.3 DevOps / CI (P2)

| ไฟล์ | การเปลี่ยนแปลง |
|---|---|
| `.github/workflows/build-debug.yml` | เพิ่ม step **`./gradlew test`** + **`ktlintCheck`** (เดิมมีแค่ build) + upload test/ktlint reports + AAR ผ่าน script ที่ตรวจ sha256 |
| `tools/fetch-sherpa-onnx.sh` (ใหม่) | ดาวน์โหลด sherpa-onnx AAR + ตรวจ SHA-256 (ใช้ได้ทั้ง CI และ local) |
| `.github/workflows/publish.yaml`, `bump-version.yaml` | เพิ่ม `if: github.repository == 'anilbeesetti/nextplayer'` → fork จะไม่ trigger Play upload / bump PR โดยไม่ตั้งใจ |
| `gradle/libs.versions.toml`, `app/build.gradle.kts` | ย้าย `mlkit`, `okhttp`, `coroutines-play-services` เข้า version catalog (เดิม hardcode ใน build file) |
| `.gitignore` | ignore `app/libs/*.aar` (50 MB binary) |

### 3.4 Tests (P2)

`app/src/test/java/dev/anilbeesetti/nextplayer/aisubs/`:
- `SrtCacheManagerTest` — round-trip, sorting, malformed block, missing file (4 tests)
- `SrtSaverTest` — DUAL / THAI_ONLY / SOURCE_ONLY / blank cue (4 tests)
- `HybridGroqTranslatorTest` — fallback endpoint สำเร็จ, refusal filter, 429 แล้วสลับคีย์, offline fallback (4 tests, Robolectric + MockWebServer)
- `ApiKeySettingsStoreTest` — การแยก key, dedupe/short filter, glossary, defaults (5 tests)

---

## 4. วิธี build (normal — เครื่องมี Linux/JDK ปกติ)

```bash
./tools/fetch-sherpa-onnx.sh          # ดาวน์โหลด AAR + ตรวจ sha256
echo "sdk.dir=$HOME/Android/Sdk" > local.properties
./gradlew :app:assembleDebug          # APK: app/build/outputs/apk/debug/
./gradlew test ktlintCheck            # ต้องผ่านก่อน merge
```

ต้องมี: JDK 17, Android SDK `platforms;android-37` + `build-tools;37.0.0`

## 5. วิธี build บนอุปกรณ์ (Termux / ไม่มี Debian) — ที่ใช้อยู่ในรอบนี้

เครื่องทดสอบเป็น aarch64 Android ไม่มี Debian จึงประกอบ toolchain เอง:

```bash
# 1) JDK 17 + aapt2 (aarch64) จาก Termux repo
#    (ดาวน์โหลด .deb แล้ว dpkg-deb -x เข้า .tmp/tc)
# 2) Android SDK: platform-37.0_r02.zip + build-tools_r37_linux.zip จาก dl.google.com
# 3) รัน gradle ด้วย:
export JAVA_HOME=$PWD/.tmp/tc/lib/jvm/java-17-openjdk
export LD_LIBRARY_PATH=$PWD/.tmp/tc/lib:$PWD/.tmp/tc/lib/jvm/java-17-openjdk/lib:$PREFIX/lib
./gradlew :app:assembleDebug \
  -Pandroid.aapt2FromMavenOverride=$PWD/.tmp/tc/bin/aapt2 \
  -Dorg.gradle.jvmargs="-Xmx2g -XX:MaxMetaspaceSize=512m"
```

> เหตุที่ต้อง override aapt2: AGP ดึง aapt2 **x86_64** จาก Maven ซึ่งรันบน ARM ไม่ได้; ตัวที่ใช้คือ aarch64 build (aapt2 2.20-android-16.0.0_r4) จาก Termux

---

## 6. สถานะ build / สิ่งที่ยังค้าง

- [x] โค้ดแก้ครบ P0–P3 (ตามรีวิว)
- [x] เทสต์ใหม่ 17 เคสเขียนแล้ว — **ยังไม่ได้รัน** (ต้องมี toolchain)
- [ ] `./gradlew assembleDebug` ให้ผ่านบนอุปกรณ์ → ยังไม่ยืนยัน
- [ ] รัน `./gradlew test ktlintCheck` (ktlint จะ autocorrect รูปแบบ call layout ของโค้ดใหม่)
- [ ] สร้าง APK + ทดสอบติดตั้งจริง (คาดว่าใช้ได้ แต่ยังไม่พิสูจน์)

### ความเสี่ยงที่รู้ล่วงหน้า

1. **custom ktlint rule `call-layout`** บังคับให้ call ที่มี >1 argument แตกบรรทัด — โค้ดใหม่ (โดยเฉพาะ test) อาจต้อง `./gradlew ktlintFormat`
2. **`Service.onTimeout(Int)`** ต้อง compileSdk ≥ 35 (โปรเจกต์ใช้ 37) ✓ แต่ต้องรันบน Android 15+ จึงจะถูกเรียก
3. **aapt2 aarch64** อาจไม่รองรับ flag บางตัวที่ AGP 9 ใช้ — ถ้า link resource ไม่ผ่าน ให้ดู error `aapt2` ก่อนเป็นอันดับแรก
4. **หน่วยความจำ**: `gradle.properties` ตั้ง `-Xmx4g` แต่เครื่องมี RAM ว่าง ~3.5 GB → ลดเหลือ 2g ตอน build บนอุปกรณ์
5. **upstream drift**: fork ตามหลัง 1 คอมมิตที่แตะ `SubtitleView.kt` (ไฟล์ที่ fork แก้) → rebase จะ conflict ต้องแก้มือ

---

## 7. เอกสารต่อยอด (อ่านต่อ)

รายละเอียดแยกเฟสอยู่ใน `docs/worklog/`:

| เฟส | ไฟล์ | เนื้อหา |
|---|---|---|
| P0 | `docs/worklog/P0-security-privacy.md` | backup/consent/privacy/all-files |
| P1 | `docs/worklog/P1-supply-chain.md` | pin hash โมเดล + AAR |
| P2 | `docs/worklog/P2-performance.md` | overlay event-driven, binary search, SRT throttle |
| P3 | `docs/worklog/P3-reliability.md` | retry/backoff, FGS timeout, ML Kit mapping |
| P4 | `docs/worklog/P4-architecture.md` | SRT cache repository + แผน engine เดียว |
| P5 | `docs/worklog/P5-testing.md` | 17 เทสต์ + ปัญหา Robolectric บน Termux |
| P6 | `docs/worklog/P6-devops-ci.md` | CI/test/ktlint + guard workflow |
| P7 | `docs/worklog/P7-uiux.md` | UI ที่แก้แล้ว + backlog 6 ข้อ |
| P8 | `docs/worklog/P8-i18n.md` | แผนย้าย 129 สตริง → resources |
| P9 | `docs/worklog/P9-release-readiness.md` | Play policy, GPL, signing |

## 8. งานที่ยังไม่ได้ทำ (backlog จัดลำดับแล้ว)

### ควรทำต่อทันที
1. **ยืนยัน build + รันเทสต์** ตามหัวข้อ 4/5 แล้วปิดช่องว่างนี้
2. **Rebase ตาม upstream** `f0a8d72` (#2161) — แตะ `SubtitleView.kt`, เพิ่ม `PlaybackProgress.kt`
3. **i18n**: ยังมีสตริงไทย hardcode ~129 จุดใน aisubs, `strings_ai.xml` มีแค่ 3 ค่า (ขัดกับ `AGENTS.md` ที่ให้ใส่ `core/ui` strings)
4. **DI**: aisubs ยังใช้ singleton manual (`AiSubtitleHook`, `AiBatchBridge`, `AiBatchManager.get`) ไม่ผ่าน Koin → inject ของปลอมในเทสต์ทำไม่ได้

### ควรทำเมื่อมีเวลา
5. **Typed errors + retry/backoff**: `HybridGroqTranslator.executeSingleRequest` กลืนทุก error เป็น `Pair(-1, emptyMap())`; จัดการ 429 ดีแล้วแต่ 5xx/timeout ยังไม่มี backoff
6. **ใช้ OkHttpClient ร่วมกัน** (ตอนนี้มี 2 อินสแตนซ์) และเรียก `MlKitOfflineTranslator.close()`
7. **persist คิวแปลลง Room** (ตอนนี้อยู่ใน memory; FGS ถูกฆ่า = คิวหาย)
8. **VAD**: เปลี่ยน RMS threshold (`ENERGY_THRESHOLD = 0.012f`) เป็น Silero VAD ของ sherpa-onnx, และ resampler ที่มี anti-aliasing
9. **Play Console**: อัปเดต Data safety (ส่งข้อความไป third-party) + privacy policy URL ก่อนขึ้นสโตร์

### ข้อควรระวังระยะยาว
- **GPLv3**: แจก APK ที่ดัดแปลงต้องแจกซอร์ส
- `DEFAULT_GROQ_MODEL = "qwen/qwen3.8-27b"` และ fallback `qwen/qwen-2.5-72b-instruct` (รุ่นเก่า 2024) — ควรมีหน้าเช็กโมเดลจาก `/models`
- `debug.keystore` + build type `release-with-debug-signing` มีอยู่ — **ห้ามใช้เซ็นขึ้น Play**
