package com.example.idcardscanner.network

import android.content.Context
import android.util.Log
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.TranslatorOptions
import kotlinx.coroutines.*
import com.example.idcardscanner.LingvaTranslateHelper // Import the new helper

class TranslationService(private val context: Context) {

    private val coroutineScope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    // ML Kit translator as fallback
    private val mlKitTranslator by lazy {
        Translation.getClient(
            TranslatorOptions.Builder()
                .setSourceLanguage(TranslateLanguage.ARABIC)
                .setTargetLanguage(TranslateLanguage.ENGLISH)
                .build()
        )
    }

    // Initialize LingvaTranslateHelper
    private val lingvaTranslateHelper by lazy {
        LingvaTranslateHelper(context)
    }

    init {
        // Pre-download ML Kit model
        mlKitTranslator.downloadModelIfNeeded()
            .addOnSuccessListener {
                Log.d("TranslationService", "ML Kit model downloaded successfully")
            }
            .addOnFailureListener { exception ->
                Log.e("TranslationService", "Failed to download ML Kit model", exception)
            }
    }

    fun translateText(
        text: String,
        sourceLanguage: String = "auto",
        targetLanguage: String = "en",
        onSuccess: (String) -> Unit,
        onError: (Exception) -> Unit
    ) {
        if (text.isEmpty() || text.trim().length < 2) {
            onSuccess(text)
            return
        }

        Log.d("TranslationService", "Starting translation: '$text'")

        coroutineScope.launch {
            try {
                // Try Lingva API first using the new suspend function
                val translatedText = try {
                    lingvaTranslateHelper.translateTextSuspend(
                        text = text,
                        sourceLanguage = sourceLanguage,
                        targetLanguage = targetLanguage
                    )
                } catch (e: Exception) {
                    Log.d("TranslationService", "Lingva translation failed: ${e.message}")
                    null
                }

                withContext(Dispatchers.Main) {
                    if (translatedText != null && isTranslationMeaningful(text, translatedText)) {
                        Log.d("TranslationService", "Lingva translation successful: '$translatedText'")
                        onSuccess(translatedText)
                    } else {
                        Log.d("TranslationService", "Lingva translation not meaningful or failed, trying ML Kit")
                        translateWithMLKit(text, onSuccess, onError)
                    }
                }
            } catch (e: Exception) {
                Log.e("TranslationService", "Unexpected error during Lingva translation attempt: ${e.message}")
                withContext(Dispatchers.Main) {
                    translateWithMLKit(text, onSuccess, onError)
                }
            }
        }
    }

    private fun translateWithMLKit(
        text: String,
        onSuccess: (String) -> Unit,
        onError: (Exception) -> Unit
    ) {
        Log.d("TranslationService", "Attempting ML Kit translation")

        mlKitTranslator.translate(text)
            .addOnSuccessListener { translatedText ->
                Log.d("TranslationService", "ML Kit result: '$translatedText'")

                if (isTranslationMeaningful(text, translatedText)) {
                    Log.d("TranslationService", "ML Kit translation successful")
                    onSuccess(translatedText)
                } else {
                    Log.d("TranslationService", "ML Kit translation not meaningful, returning original")
                    onSuccess(text)
                }
            }
            .addOnFailureListener { exception ->
                Log.e("TranslationService", "ML Kit translation failed", exception)
                // Return original text as final fallback
                onSuccess(text)
            }
    }

    private fun isTranslationMeaningful(originalText: String, translatedText: String): Boolean {
        val original = originalText.trim().lowercase()
        val translated = translatedText.trim().lowercase()

        return translated.isNotEmpty() &&
                translated != original &&
                translated.length > 2 &&
                !translated.matches(Regex("^[0-9\\s]+$")) && // Not just numbers
                !translated.matches(Regex("^[a-zA-Z]\\s*$"))  // Not just single letters
    }

    // Helper to detect if text contains Arabic characters
    fun containsArabicCharacters(text: String): Boolean {
        return text.any { char ->
            char.code in 0x0600..0x06FF ||     // Arabic block
                    char.code in 0x0750..0x077F ||     // Arabic Supplement
                    char.code in 0x08A0..0x08FF ||     // Arabic Extended-A
                    char.code in 0xFB50..0xFDFF ||     // Arabic Presentation Forms-A
                    char.code in 0xFE70..0xFEFF        // Arabic Presentation Forms-B
        }
    }

    fun cleanup() {
        try {
            coroutineScope.cancel()
            mlKitTranslator.close()
            lingvaTranslateHelper.cleanup() // Clean up LingvaTranslateHelper as well
        } catch (e: Exception) {
            Log.e("TranslationService", "Error during cleanup", e)
        }
    }
}