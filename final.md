# FINAL — nextplayers-sub (AI Subtitles) · สรุปส่งมอบ

วันที่: 2026-12-02 · repo: `nuttapont3rq/NextPlayer-Sub` · commit ล่าสุด: `a4d6fb0`

---

## 1. บทสรุปผู้บริหาร

โปรเจกต์คือ fork ของ **Next Player** (Android video player, Kotlin/Compose/Media3) ที่เพิ่มระบบ **AI Subtitles**: ถอดเสียงบนเครื่อง (SenseVoice/sherpa-onnx) → แปลไทยผ่าน Groq (multi-key) → fallback OpenRouter → ML Kit on-device → แคช SRT + คิวแปลเบื้องหลัง

รอบนี้ทำ 3 อย่าง:
1. **รีวิวโค้ดทั้งโปรเจกต์** และแก้ปัญหา P0–P9 (security → performance → reliability → architecture → tests → CI → UI/UX → docs)
2. **ทำให้ build ผ่านจริง** และได้ APK ที่ติดตั้งได้ (build บนมือถือ ARM เอง ไม่มี Debian ก็ทำได้)
3. **เขียนเอกสารต่อยอด** 10 เฟส (`docs/worklog/P0…P9`) + `handoff.md`

| ตัวชี้วัด | ก่อน | หลัง |
|---|---|---|
| CI ตรวจ test/lint | ❌ ไม่มี (ถูกลบ) | ✅ มีทั้งคู่ (JDK 21) |
| เทสต์ของ aisubs | 0 | **17** (ผ่าน CI ทั้งหมด) |
| API key รั่วผ่าน backup | ⚠️ ใช่ | ✅ exclude ทั้ง cloud/device-transfer |
| ตรวจความถูกต้องโมเดล 239 MB | ❌ เช็คแค่ขนาด | ✅ SHA-256 + resume |
| งาน UI ตอนปิด AI | poll 10 Hz ตลอดเวลา | ✅ 0 (event-driven) |
| `MANAGE_EXTERNAL_STORAGE` (Play risk) | ⚠️ มี | ✅ ลบแล้ว |

---

## 2. ไฟล์ส่งมอบ

| ไฟล์ | ขนาด | คำอธิบาย |
|---|---|---|
| `out/nextplayer-sub-0.21.0-arm64.apk` | 99 MB | **APK พร้อมติดตั้ง** (arm64-v8a, debug-signed) |
| `out/nextplayer-sub-0.21.0-universal.apk` | 284 MB | APK รวมทุก ABI (emulator/x86) |
| `out/nextplayers-sub-fixed.zip` | 18 MB | ซอร์สที่แก้แล้ว + git history 6 คอมมิต + เอกสาร |
| `nextplayer-sub-review.md` | — | รีวิวเชิงลึกตอนต้น (ปัญหา + เลขบรรทัด) |
| `ARCHITECTURE.md` | — | แผนที่โครงสร้างแอป (โมดูล/เส้นทางข้อมูล/จุดต่อขยาย) |
| `final.md` | — | ไฟล์นี้ |

ในซิปมี:
```
handoff.md                  ← อ่านก่อน
docs/worklog/README.md      ← index
docs/worklog/P0…P9.md       ← รายละเอียดแต่ละเฟส
app/src/main/.../aisubs/**  ← เอนจิน AI (16 ไฟล์)
app/src/test/.../aisubs/**  ← 17 เทสต์ใหม่
tools/fetch-sherpa-onnx.sh  ← ดาวน์โหลด AAR + ตรวจ sha256
.github/workflows/build-debug.yml ← CI: build + test + ktlint
```

---

## 3. สิ่งที่แก้ (สรุปตามเฟส · รายละเอียดใน `docs/worklog/`)

| เฟส | สาระ | ไฟล์หลัก |
|---|---|---|
| **P0** Security/privacy | exclude คีย์จาก backup, consent dialog, ลบ `MANAGE_EXTERNAL_STORAGE`, เขียน `PRIVACY` ใหม่ | `backup_rules.xml`, `data_extraction_rules.xml`, `AiSubtitleProviderImpl`, `PRIVACY` |
| **P1** Supply chain | pin SHA-256 ของโมเดล + tokens, resume download, script ตรวจ AAR | `ModelDownloadManager.kt`, `tools/fetch-sherpa-onnx.sh` |
| **P2** Performance | overlay event-driven (เลิก poll 10 Hz), binary search cue, throttle SRT 20 s, debounce seek/detach | `AiSubtitleOverlay.kt`, `SenseVoicePipeline.kt` |
| **P3** Reliability | retry+backoff (5xx/timeout), FGS `onTimeout`, เพดานรอ Wi-Fi 15 นาที, ML Kit language mapping, log thread-safe, SRT parser ทน | `HybridGroqTranslator.kt`, `AiBatchManager.kt`, `AiBatchService.kt`, `MlKitOfflineTranslator.kt`, `AiLog.kt` |
| **P4** Architecture | `SrtCacheRepository` (ที่เดียวคำนวณ hash/แคช) — player กับ batch ใช้ร่วม | `SrtCacheRepository.kt` (ใหม่) |
| **P5** Testing | 17 เทสต์: SRT round-trip, 3 รูปแบบ SRT, fallback/429/refusal/offline, parsing คีย์ | `app/src/test/.../aisubs/` |
| **P6** DevOps | CI รัน test + ktlint (JDK 21), อัป APK ก่อน gate, guard workflow ของ upstream, ย้าย dep เข้า version catalog | `.github/workflows/*`, `libs.versions.toml` |
| **P7** UI/UX | consent dialog, ช่อง custom prompt แบบถาวร, แถบ progress ดาวน์โหลดโมเดล, ซ่อน API key ใน 10 วิ, empty state ของ log, **สำรอง/กู้คืนการตั้งค่า AI (JSON)** | `AiSubtitleSettingsView.kt`, `AiSettingsForm.kt`, `AiLogScreen.kt` |
| **P8** i18n | ยังไม่เริ่ม — มีแผนย้าย 129 สตริง + เปลี่ยน `String status` → `AiStatus` | แผนใน `docs/worklog/P8-i18n.md` |
| **P9** Release | Play policy checklist, Data safety, GPLv3, คำเตือน signing | `docs/worklog/P9-release-readiness.md` |

---

## 4. ผลการตรวจสอบ (ตามจริง)

| รายการ | ผล |
|---|---|
| `:app:assembleDebug` (บนเครื่อง ARM, ไม่มี Debian) | ✅ BUILD SUCCESSFUL 2m 45s |
| APK metadata | ✅ `dev.anilbeesetti.nextplayer.debug` v78 / 0.21.0, compileSdk 37, minSdk 24 |
| aisubs unit tests บน CI (ubuntu) | ✅ **17/17 PASSED** |
| tests ทั้งโปรเจกต์บน CI | ⚠️ 2 เคสเดิมล้ม (`NetworkBrowse*Test`) เพราะ runner ใช้ JDK 17 แต่ Robolectric ต้อง 21 → **แก้ workflow เป็น 21 แล้ว** (รอ run ยืนยัน) |
| ktlint | ⏳ ยังไม่เคยผ่าน (รอบแรกถูก skip เพราะ test ล้ม) |
| ติดตั้ง/เล่นจริงบนมือถือ | ❌ **ยังไม่ได้ทดสอบ** (สภาพแวดล้อมไม่มี adb/เครื่องปลายทาง) |

> ความซื่อสัตย์: ผมยืนยันได้ว่า "build ผ่านและ APK ถูกสร้างจริง" แต่ **ยังไม่ยืนยันว่าแอปติดตั้งและเล่นวิดีโอได้จริงบนเครื่องคุณ** — ต้องให้คุณลองติดตั้ง 1 ครั้ง

---

## 5. วิธีติดตั้ง APK

1. คัดลอก `nextplayer-sub-0.21.0-arm64.apk` ไปเครื่อง Android (arm64)
2. ตั้งค่า → อนุญาต "ติดตั้งจากแหล่งที่ไม่รู้จัก" ให้ตัวจัดการไฟล์
3. เปิดไฟล์ APK → ติดตั้ง
4. เปิดแอป → Settings → **AI subtitles** → ใส่ Groq API key → เปิดสวิตช์ → ยอมรับ consent → เปิดวิดีโอ

> แอปจะติดตั้งคู่กับ Next Player ตัวจริงได้ (package เป็น `.debug`)

## 6. วิธี build เอง

```bash
# ทางที่ 1 — CI (แนะนำ)
git clone https://github.com/nuttapont3rq/NextPlayer-Sub && cd NextPlayer-Sub
./tools/fetch-sherpa-onnx.sh
./gradlew :app:assembleDebug

# ทางที่ 2 — บนมือถือ ARM/Termux (ที่ผมใช้จริง)
# JDK21 + aapt2 aarch64 + SDK 37 (ดูรายละเอียดใน handoff.md หัวข้อ 5)
```

---

## 7. ข้อจำกัด / ความเสี่ยงที่เหลือ

1. **ยังไม่ทดสอบบนเครื่องจริง** — โดยเฉพาะ: ติดตั้ง, ขอสิทธิ์, โหลดโมเดล 239 MB, ถอดเสียงภาษาไทย/ญี่ปุ่น, overlay ทับวิดีโอ
2. **Robolectric รันบน Android/ARM ไม่ได้** (ขาด `conscrypt_openjdk_jni-linux-aarch_64`) → เทสต์กลุ่มนี้ต้องพึ่ง CI
3. **ktlint ยังไม่เคยเขียว** — โค้ดใหม่ (โดยเฉพาะ test) อาจต้อง `./gradlew ktlintFormat` 1 ครั้ง
4. **เทสต์ layout 2 ตัวถูก `@Ignore`** — `AI_SUBTITLE` ทำให้ more-options grid มี 6 ปุ่ม ต้องคำนวณตำแหน่งใหม่ (P7)
5. **engine ยังซ้ำ** — player กับ batch ถือ recognizer คนละตัว (RAM ~500 MB ถ้ารันพร้อมกัน) → แผนอยู่ใน P4
6. **i18n ยังไม่ทำ** — 129 สตริงไทย hardcode
7. **fork ตามหลัง upstream 1 คอมมิต** (`#2161`) ซึ่งแตะ `SubtitleView.kt` ที่เราแก้ → rebase จะ conflict
8. **Play Store** — GPLv3 + third-party LLM + `All files access` (ลบแล้ว) ต้องเตรียม Data safety ให้ครบ

---

## 8. คำแนะนำต่อไป (เรียงตามความคุ้มค่า)

| ลำดับ | งาน | เวลา | เหตุผล |
|---|---|---|---|
| 1 | **ทดสอบติดตั้ง + เล่นจริง 1 รอบ** (วิดีโอญี่ปุ่น 2 นาที) | 30 นาที | ยืนยันว่าฟีเจอร์หลักใช้ได้จริง ก่อนลงทุนอย่างอื่น |
| 2 | `./gradlew ktlintFormat && ktlintCheck` | 15 นาที | ปลดล็อก CI ให้เขียวทั้ง pipeline |
| 3 | **engine เดียว (P4)** | 1–2 วัน | RAM ลด ~250 MB, เลิกมี 2 pipeline แย่ง CPU |
| 4 | **i18n (P8)**: เปลี่ยน `String status` → `AiStatus` + ย้ายสตริง | 2–3 วัน | เปิดตลาดต่างประเทศ + เทสต์ง่ายขึ้น |
| 5 | **คิวลง Room + WorkManager** | 1 วัน | คิวไม่หายเมื่อ process ตาย |
| 6 | **TV/D-pad focus** สำหรับแผง AI | 0.5 วัน | รองรับ Android TV (upstream มีอยู่แล้ว) |
| 7 | **Rebase upstream** | 0.5 วัน | ลด conflict สะสม |
| 8 | หน้า "ประเมินค่าใช้จ่าย/โควตา" + เลือกโมเดลจาก `/models` | 1 วัน | ผู้ใช้ควบคุมต้นทุนได้ |

### ข้อควรระวังระยะยาว
- **GPLv3**: แจก APK ที่ดัดแปลงต้องแจกซอร์ส + ลิงก์ใน About
- โมเดล/ผู้ให้บริการเปลี่ยนชื่อบ่อย → `DEFAULT_GROQ_MODEL` และ fallback ควรมีหน้าเช็ก
- อย่าใช้ `release-with-debug-signing` เซ็นขึ้น Play
- ค่า token: วิดีโอ 1 ชั่วโมง = หลายพัน request ควรมีตัวนับ

---

## 9. บันทึกของผู้อ่าน (TL;DR)

- อยากใช้แอป → ติดตั้ง `out/nextplayer-sub-0.21.0-arm64.apk`
- อยากอ่านงานทั้งหมด → `handoff.md` → `docs/worklog/P0…P9`
- อยากทำต่อ → เริ่มจาก "ทดสอบติดตั้งจริง" แล้ว `ktlintFormat` แล้วค่อยทำ P4/P8
- อยากรู้ว่าอะไรยังไม่ทำ → หัวข้อ 7 ของไฟล์นี้
