package com.example.idcardscanner

import android.content.Context
import com.example.idcardscanner.network.TranslationService
import android.util.Log

class TranslationHelper(private val context: Context) {

    private val translationService = TranslationService(context)

    fun translateText(
        text: String,
        onSuccess: (String) -> Unit,
        onError: (Exception) -> Unit
    ) {
        if (text.isEmpty() || text.trim().length < 2) {
            Log.d("Translation", "Text too short for translation: '$text'")
            onSuccess(text)
            return
        }

        val cleanedText = text.trim()
        Log.d("Translation", "Starting translation for: '$cleanedText'")

        // Determine source language based on content
        val sourceLanguage = if (translationService.containsArabicCharacters(cleanedText)) {
            "ar" // Arabic
        } else {
            "auto" // Auto-detect
        }

        translationService.translateText(
            text = cleanedText,
            sourceLanguage = sourceLanguage,
            targetLanguage = "en",
            onSuccess = { translatedText ->
                Log.d("Translation", "Translation completed: '$translatedText'")
                onSuccess(translatedText)
            },
            onError = { exception ->
                Log.e("Translation", "Translation error: ${exception.message}", exception)
                onError(exception)
            }
        )
    }

    fun cleanup() {
        translationService.cleanup()
    }
}