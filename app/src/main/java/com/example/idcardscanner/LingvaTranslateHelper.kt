package com.example.idcardscanner

import android.content.Context
import android.util.Log
import kotlinx.coroutines.*
import okhttp3.*
import org.json.JSONObject
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.coroutines.suspendCoroutine

class LingvaTranslateHelper(private val context: Context?) {

    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .writeTimeout(10, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    // Use a single coroutine scope with proper supervision
    private val coroutineScope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    // Working Lingva Translate instances
    private val lingvaInstances = listOf(
        "https://lingva.lunar.icu",
        "https://lingva.ml",
        "https://translate.igna.rock",
        "https://lingva.garudalinux.org",
        "https://translate.plausibility.cloud"
    )

    // New suspend function that returns the result directly
    suspend fun translateTextSuspend(
        text: String,
        sourceLanguage: String = "auto",
        targetLanguage: String = "en"
    ): String {
        if (text.isEmpty() || text.trim().length < 2) {
            return text
        }

        Log.d("LingvaTranslate", "Starting translation: '$text' from $sourceLanguage to $targetLanguage")

        return withContext(Dispatchers.IO) {
            performTranslation(text.trim(), sourceLanguage, targetLanguage)
        }
    }

    // Keep the old callback-based method for backward compatibility
    fun translateText(
        text: String,
        sourceLanguage: String = "auto",
        targetLanguage: String = "en",
        onSuccess: (String) -> Unit,
        onError: (String) -> Unit
    ) {
        if (text.isEmpty() || text.trim().length < 2) {
            onSuccess(text)
            return
        }

        Log.d("LingvaTranslate", "Starting translation: '$text' from $sourceLanguage to $targetLanguage")

        // Cancel any previous translation jobs to avoid conflicts
        coroutineScope.coroutineContext[Job]?.children?.forEach { it.cancel() }

        // Create a new job for this translation
        coroutineScope.launch {
            try {
                val translatedText = performTranslation(text.trim(), sourceLanguage, targetLanguage)
                if (isActive) { // Check if coroutine is still active
                    withContext(Dispatchers.Main) {
                        Log.d("LingvaTranslate", "Translation successful: '$translatedText'")
                        onSuccess(translatedText)
                    }
                }
            } catch (e: CancellationException) {
                Log.d("LingvaTranslate", "Translation cancelled")
                // Don't call onError for cancellation
            } catch (e: Exception) {
                Log.e("LingvaTranslate", "Translation failed: ${e.message}", e)
                if (isActive) {
                    withContext(Dispatchers.Main) {
                        onError(e.message ?: "Translation failed")
                    }
                }
            }
        }
    }

    private suspend fun performTranslation(
        text: String,
        sourceLanguage: String,
        targetLanguage: String
    ): String = withContext(Dispatchers.IO) {
        var lastException: Exception? = null

        // Try each Lingva instance with timeout
        for (baseUrl in lingvaInstances) {
            if (!isActive) throw CancellationException("Translation cancelled")

            try {
                Log.d("LingvaTranslate", "Trying instance: $baseUrl")

                // Use withTimeout to prevent hanging requests
                val result = withTimeout(8000) { // 8 second timeout per instance
                    translateWithInstance(baseUrl, text, sourceLanguage, targetLanguage)
                }

                if (result.isNotEmpty() && result.trim() != text.trim()) {
                    Log.d("LingvaTranslate", "Success with $baseUrl: '$result'")
                    return@withContext result
                }
                Log.d("LingvaTranslate", "Instance $baseUrl returned same text or empty")
            } catch (e: TimeoutCancellationException) {
                lastException = Exception("Timeout for instance $baseUrl")
                Log.w("LingvaTranslate", "Instance $baseUrl timed out")
                continue
            } catch (e: CancellationException) {
                throw e // Re-throw cancellation
            } catch (e: Exception) {
                lastException = e
                Log.w("LingvaTranslate", "Instance $baseUrl failed: ${e.message}")
                continue
            }
        }

        throw lastException ?: Exception("All translation instances failed")
    }

    private suspend fun translateWithInstance(
        baseUrl: String,
        text: String,
        sourceLanguage: String,
        targetLanguage: String
    ): String = withContext(Dispatchers.IO) {

        if (!isActive) throw CancellationException("Translation cancelled")

        // Clean text similar to the reference implementation
        val cleanedText = text.replace("/", "").trim()

        // URL encode the text
        val encodedText = URLEncoder.encode(cleanedText, "UTF-8")

        // Construct API URL following the pattern: /api/v1/{source}/{target}/{query}
        val apiSource = if (sourceLanguage == "auto") "auto" else sourceLanguage
        val url = "$baseUrl/api/v1/$apiSource/$targetLanguage/$encodedText"

        Log.d("LingvaTranslate", "=== MAKING REQUEST ===")
        Log.d("LingvaTranslate", "Base URL: $baseUrl")
        Log.d("LingvaTranslate", "Original text: '$text'")
        Log.d("LingvaTranslate", "Cleaned text: '$cleanedText'")
        Log.d("LingvaTranslate", "Encoded text: '$encodedText'")
        Log.d("LingvaTranslate", "Request URL: $url")
        Log.d("LingvaTranslate", "Source language: $apiSource")
        Log.d("LingvaTranslate", "Target language: $targetLanguage")

        val request = Request.Builder()
            .url(url)
            .get()
            .addHeader("User-Agent", "Mozilla/5.0 (Android; Mobile) IDCardScanner/1.0")
            .addHeader("Accept", "application/json")
            .addHeader("Accept-Language", "en-US,en;q=0.9,ar;q=0.8")
            .build()

        // Check for cancellation before making request
        if (!isActive) throw CancellationException("Translation cancelled")

        val call = client.newCall(request)

        try {
            // Use suspendCoroutine to properly wait for the HTTP response
            suspendCoroutine<String> { continuation ->
                call.enqueue(object : Callback {
                    override fun onFailure(call: Call, e: IOException) {
                        Log.e("LingvaTranslate", "Request failed for $baseUrl: ${e.message}", e)
                        continuation.resumeWithException(e)
                    }

                    override fun onResponse(call: Call, response: Response) {
                        try {
                            val responseCode = response.code
                            Log.d("LingvaTranslate", "=== RESPONSE RECEIVED ===")
                            Log.d("LingvaTranslate", "Response code: $responseCode")
                            Log.d("LingvaTranslate", "Response message: ${response.message}")
                            Log.d("LingvaTranslate", "Response headers: ${response.headers}")

                            if (!response.isSuccessful) {
                                val errorBody = response.body?.string() ?: "No error body"
                                Log.e("LingvaTranslate", "HTTP Error $responseCode: ${response.message}")
                                Log.e("LingvaTranslate", "Error body: $errorBody")
                                continuation.resumeWithException(IOException("HTTP $responseCode: ${response.message}"))
                                return
                            }

                            val responseBody = response.body?.string()
                            if (responseBody.isNullOrEmpty()) {
                                Log.e("LingvaTranslate", "Empty response body")
                                continuation.resumeWithException(IOException("Empty response body"))
                                return
                            }

                            Log.d("LingvaTranslate", "Response body: $responseBody")

                            val result = parseTranslationResponse(responseBody)
                            continuation.resume(result)

                        } catch (e: Exception) {
                            Log.e("LingvaTranslate", "Error processing response", e)
                            continuation.resumeWithException(e)
                        } finally {
                            response.close()
                        }
                    }
                })
            }
        } catch (e: CancellationException) {
            call.cancel()
            throw e
        } catch (e: Exception) {
            call.cancel()
            Log.e("LingvaTranslate", "Request failed for $baseUrl: ${e.message}", e)
            throw e
        }
    }

    private fun parseTranslationResponse(responseBody: String): String {
        try {
            val jsonResponse = JSONObject(responseBody)

            // Extract translation following the LVTranslationResponse structure
            val translation = jsonResponse.optString("translation", "").trim()

            if (translation.isEmpty()) {
                // Check for error in response
                val error = jsonResponse.optString("error", "")
                if (error.isNotEmpty()) {
                    throw IOException("API error: $error")
                }
                throw IOException("No translation found in response")
            }

            // URL decode the translation to fix the + signs
            val decodedTranslation = try {
                java.net.URLDecoder.decode(translation, "UTF-8")
            } catch (e: Exception) {
                Log.w("LingvaTranslate", "Failed to URL decode translation, using as-is: ${e.message}")
                translation
            }

            // Log additional info if available
            val info = jsonResponse.optJSONObject("info")
            if (info != null) {
                val detectedSource = info.optString("detectedSource", "")
                if (detectedSource.isNotEmpty()) {
                    Log.d("LingvaTranslate", "Detected source language: $detectedSource")
                }
            }

            Log.d("LingvaTranslate", "Extracted translation: '$translation'")
            Log.d("LingvaTranslate", "Decoded translation: '$decodedTranslation'")
            return decodedTranslation

        } catch (e: Exception) {
            Log.e("LingvaTranslate", "Failed to parse response: $responseBody", e)
            throw IOException("Failed to parse translation response: ${e.message}")
        }
    }

    fun cleanup() {
        try {
            // Cancel all running jobs
            coroutineScope.cancel()

            // Shutdown OkHttp client
            client.dispatcher.executorService.shutdown()
            client.connectionPool.evictAll()

            Log.d("LingvaTranslate", "Cleanup completed")
        } catch (e: Exception) {
            Log.e("LingvaTranslate", "Error during cleanup", e)
        }
    }
}