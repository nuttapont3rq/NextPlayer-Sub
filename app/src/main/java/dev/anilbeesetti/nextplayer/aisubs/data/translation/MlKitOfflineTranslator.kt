package dev.anilbeesetti.nextplayer.aisubs.data.translation

import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.nl.languageid.LanguageIdentification
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.Translator
import com.google.mlkit.nl.translate.TranslatorOptions
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.tasks.await

class MlKitOfflineTranslator : LocalOfflineTranslator {
    private val langIdentifier = LanguageIdentification.getClient()

    // One long-lived client per source language (creating/closing one per sentence was very slow).
    private val clients = ConcurrentHashMap<String, Translator>()
    private val downloaded = ConcurrentHashMap.newKeySet<String>()

    private fun clientFor(srcLang: String): Translator = clients.getOrPut(srcLang) {
        Translation.getClient(
            TranslatorOptions.Builder()
                .setSourceLanguage(srcLang)
                .setTargetLanguage(TranslateLanguage.THAI)
                .build(),
        )
    }

    override suspend fun translateLine(sourceText: String): String? = runCatching {
        val detected = langIdentifier.identifyLanguage(sourceText).await()
        val srcLang = when {
            // "und" (undetermined) used to fall through to Chinese and produce nonsense.
            detected.startsWith("ja") -> TranslateLanguage.JAPANESE

            detected.startsWith("ko") -> TranslateLanguage.KOREAN

            detected.startsWith("zh") -> TranslateLanguage.CHINESE

            else -> return@runCatching null
        }
        val client = clientFor(srcLang)
        if (srcLang !in downloaded) {
            client.downloadModelIfNeeded(DownloadConditions.Builder().build()).await()
            downloaded.add(srcLang)
        }
        client.translate(sourceText).await()
    }.getOrNull()

    fun close() {
        clients.values.forEach { runCatching { it.close() } }
        clients.clear()
        downloaded.clear()
    }
}
