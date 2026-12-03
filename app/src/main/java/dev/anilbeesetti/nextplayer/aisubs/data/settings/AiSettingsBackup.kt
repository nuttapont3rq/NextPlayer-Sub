package dev.anilbeesetti.nextplayer.aisubs.data.settings

import android.content.Context
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/**
 * Export/import for the AI subtitle preferences only (the player/video preferences have their own
 * backup in `feature:settings`). API keys are excluded unless [includeKeys] is explicitly requested,
 * because a backup file usually ends up in a shared folder.
 */
object AiSettingsBackup {

    private const val VERSION = 1
    private const val FILE_AI_SETTINGS = "subx_ai_settings"
    private const val FILE_AI_UI = "ai_subs_ui"
    private const val FILE_AI_BATCH = "ai_batch"

    private val keyNames = setOf(
        "groq_keys",
        "fallback_keys",
    )
    private val files = listOf(
        FILE_AI_SETTINGS,
        FILE_AI_UI,
        FILE_AI_BATCH,
    )

    private val json = Json {
        ignoreUnknownKeys = true
        prettyPrint = true
    }

    fun export(context: Context, includeKeys: Boolean): String {
        val sections = files.associateWith { name ->
            val prefs = context.getSharedPreferences(
                name,
                Context.MODE_PRIVATE,
            )
            buildJsonObject {
                prefs.all.forEach { (key, value) ->
                    if (!includeKeys && key in keyNames) return@forEach
                    when (value) {
                        is Boolean -> put(
                            key,
                            value,
                        )

                        is Int -> put(
                            key,
                            value,
                        )

                        is Long -> put(
                            key,
                            value,
                        )

                        is Float -> put(
                            key,
                            value,
                        )

                        is String -> put(
                            key,
                            value,
                        )
                    }
                }
            }
        }
        return buildJsonObject {
            put(
                "version",
                VERSION,
            )
            put(
                "includeKeys",
                includeKeys,
            )
            sections.forEach { (name, body) ->
                put(
                    name,
                    body,
                )
            }
        }.toString()
    }

    /** Returns the number of preferences that were restored. */
    fun restore(context: Context, raw: String): Result<Int> = runCatching {
        val root = json.parseToJsonElement(raw).jsonObject
        val version = root["version"]?.let { (it as? JsonPrimitive)?.intOrNull } ?: 0
        require(version == VERSION) { "ไฟล์สำรองเวอร์ชัน $version ไม่รองรับ (ต้องเป็น $VERSION)" }

        var restored = 0
        files.forEach { name ->
            val body = root[name] as? JsonObject ?: return@forEach
            val editor = context.getSharedPreferences(
                name,
                Context.MODE_PRIVATE,
            ).edit()
            body.forEach { (key, element) ->
                val primitive = element as? JsonPrimitive ?: return@forEach
                when {
                    primitive.booleanOrNull != null && (primitive.isString.not()) ->
                        editor.putBoolean(
                            key,
                            primitive.booleanOrNull!!,
                        )

                    primitive.intOrNull != null && !primitive.isString ->
                        editor.putInt(
                            key,
                            primitive.intOrNull!!,
                        )

                    primitive.longOrNull != null && !primitive.isString ->
                        editor.putLong(
                            key,
                            primitive.longOrNull!!,
                        )

                    primitive.floatOrNull != null && !primitive.isString ->
                        editor.putFloat(
                            key,
                            primitive.floatOrNull!!,
                        )

                    else ->
                        editor.putString(
                            key,
                            primitive.content,
                        )
                }
                restored++
            }
            editor.apply()
        }
        restored
    }
}
