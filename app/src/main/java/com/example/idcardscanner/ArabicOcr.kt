package com.example.idcardscanner

import android.content.Context
import android.graphics.*
import android.util.Log
import com.googlecode.tesseract.android.TessBaseAPI
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.*
import java.util.concurrent.TimeUnit
import java.util.concurrent.Future
import java.util.concurrent.Executors
import java.util.concurrent.TimeoutException

class ArabicOcr(private val context: Context) {

    private val TAG = "ArabicOcr"

    // Parent dir passed to TessBaseAPI.init(); it must contain a "tessdata" subfolder.
    private val dataPath: File by lazy { File(context.filesDir, "tesseract") }
    private val tessDataDir: File by lazy { File(dataPath, "tessdata") }
    private var tess: TessBaseAPI? = null
    private val isInitialized = AtomicBoolean(false)
    private val isProcessing = AtomicBoolean(false)
    private val initializationScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val executor = Executors.newSingleThreadExecutor()

    @Synchronized
    fun init(): Boolean {
        if (isInitialized.get()) {
            Log.d(TAG, "Tesseract already initialized")
            return true
        }

        return try {
            Log.d(TAG, "Starting Tesseract initialization...")

            // Ensure trained data is available
            if (!ensureTrainedData("ara")) {
                Log.e(TAG, "Failed to copy Arabic trained data")
                return false
            }

            val api = TessBaseAPI()
            Log.d(TAG, "Initializing Tesseract with datapath: ${dataPath.absolutePath}")

            val success = api.init(dataPath.absolutePath, "ara")

            if (!success) {
                Log.e(TAG, "Tesseract init failed. datapath=${dataPath.absolutePath}")
                Log.e(TAG, "Checking if tessdata directory exists: ${tessDataDir.exists()}")
                Log.e(TAG, "Checking if ara.traineddata exists: ${File(tessDataDir, "ara.traineddata").exists()}")
                api.recycle()
                return false
            }

            // Configure Tesseract for better Arabic OCR with safer settings
            try {
                // Use simpler page segmentation mode to avoid crashes
                api.setPageSegMode(TessBaseAPI.PageSegMode.PSM_SINGLE_BLOCK)

                // Clear any character restrictions for Arabic
                api.setVariable(TessBaseAPI.VAR_CHAR_WHITELIST, "")
                api.setVariable(TessBaseAPI.VAR_CHAR_BLACKLIST, "")

                // Disable problematic features that can cause crashes
                api.setVariable("textord_debug_baselines", "0")
                api.setVariable("textord_really_old_xheight", "0")
                api.setVariable("textord_oldbl_debug", "0")

                // CRITICAL: Disable the problematic baseline detection features
                api.setVariable("textord_heavy_nr", "0") // Changed from "1" to "0"
                api.setVariable("textord_baseline_debug", "0")
                api.setVariable("textord_show_initial_words", "0")
                api.setVariable("textord_make_spline_use_box_angles", "0")

                // Disable table detection which can cause issues
                api.setVariable("textord_tabfind_find_tables", "0")

                // Simpler word detection
                api.setVariable("preserve_interword_spaces", "0") // Changed from "1" to "0"

                // Set DPI for better recognition
                api.setVariable("user_defined_dpi", "300")

                // Disable some advanced features that might cause crashes
                api.setVariable("load_system_dawg", "0")
                api.setVariable("load_freq_dawg", "0")
                api.setVariable("load_unambig_dawg", "0")
                api.setVariable("load_punc_dawg", "0")
                api.setVariable("load_number_dawg", "0")
                api.setVariable("load_bigram_dawg", "0")

                // Disable problematic features
                api.setVariable("segment_penalty_dict_nonword", "0")
                api.setVariable("segment_penalty_garbage", "0")

                // Simplify processing
                api.setVariable("tessedit_enable_doc_dict", "0")
                api.setVariable("tessedit_enable_dict_correction", "0")

                Log.d(TAG, "Tesseract configuration completed with safer settings")
            } catch (e: Exception) {
                Log.w(TAG, "Some Tesseract variables failed to set, continuing anyway", e)
            }

            tess = api
            isInitialized.set(true)
            Log.d(TAG, "Tesseract initialized successfully for Arabic")

            return true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to initialize Tesseract", e)
            isInitialized.set(false)
            false
        }
    }

    suspend fun initializeAsync(): Boolean = withContext(Dispatchers.IO) {
        init()
    }

    @Synchronized
    fun recognize(bitmap: Bitmap, rotationDegrees: Int = 0): String {
        if (!isInitialized.get()) {
            Log.e(TAG, "Tesseract not initialized - current state: ${isInitialized.get()}")
            return ""
        }

        if (isProcessing.getAndSet(true)) {
            Log.w(TAG, "Another recognition is in progress, skipping")
            return ""
        }

        var processedBitmap: Bitmap? = null

        return try {
            Log.d(TAG, "Starting OCR recognition on bitmap: ${bitmap.width}x${bitmap.height}")

            // Create a defensive copy of the input bitmap to avoid concurrent access issues
            val safeBitmap = bitmap.copy(bitmap.config ?: Bitmap.Config.ARGB_8888, false)

            // Preprocess the image (rotate, sharpen, etc.)
            processedBitmap = preprocess(safeBitmap, rotationDegrees)
            Log.d(TAG, "Preprocessed bitmap: ${processedBitmap.width}x${processedBitmap.height}")

            val currentTess = tess
            if (currentTess == null) {
                Log.e(TAG, "Tesseract instance is null")
                return ""
            }

            // Clear any previous image
            try {
                currentTess.clear()
                // Small delay to ensure cleanup
                Thread.sleep(50)
            } catch (e: Exception) {
                Log.w(TAG, "Error clearing previous Tesseract state", e)
            }

            // Set the new image
            currentTess.setImage(processedBitmap)

            // Get the recognized text with timeout using ExecutorService
            val recognizedText = try {
                Log.d(TAG, "Calling Tesseract UTF8Text...")

                // Use ExecutorService with timeout instead of coroutines
                val future: Future<String> = executor.submit<String> {
                    try {
                        val text = currentTess.utF8Text
                        Log.d(TAG, "Tesseract returned: '${text?.take(100) ?: "null"}'")
                        text?.trim() ?: ""
                    } catch (e: Exception) {
                        Log.e(TAG, "Error in UTF8Text call", e)
                        ""
                    }
                }

                try {
                    future.get(10, TimeUnit.SECONDS) // 10 second timeout
                } catch (e: TimeoutException) {
                    Log.w(TAG, "Tesseract operation timed out after 10 seconds")
                    future.cancel(true)
                    ""
                }

            } catch (e: Exception) {
                Log.e(TAG, "Error getting UTF8 text from Tesseract", e)

                // Try alternative method with different PSM
                try {
                    Log.d(TAG, "Trying alternative recognition method...")
                    currentTess.clear()
                    Thread.sleep(50)
                    currentTess.setImage(processedBitmap)

                    // Try with different page segmentation mode
                    val originalPSM = currentTess.pageSegMode
                    currentTess.setPageSegMode(TessBaseAPI.PageSegMode.PSM_AUTO)

                    val retryText = try {
                        currentTess.utF8Text?.trim() ?: ""
                    } catch (e2: Exception) {
                        Log.e(TAG, "Alternative method also failed", e2)
                        ""
                    }

                    // Restore original PSM
                    try {
                        currentTess.setPageSegMode(originalPSM)
                    } catch (e3: Exception) {
                        Log.w(TAG, "Could not restore PSM", e3)
                    }

                    if (retryText.isNotEmpty()) {
                        Log.d(TAG, "Alternative method successful: '${retryText.take(100)}'")
                        retryText
                    } else {
                        Log.w(TAG, "Alternative method also returned empty result")
                        ""
                    }
                } catch (e2: Exception) {
                    Log.e(TAG, "Alternative text extraction also failed", e2)
                    ""
                }
            }

            Log.d(TAG, "Raw OCR result length: ${recognizedText.length}")
            if (recognizedText.isNotEmpty()) {
                Log.d(TAG, "Raw OCR result: '${recognizedText.take(200)}'")
            }

            // Post-process
            val cleanedText = postProcessArabicText(recognizedText)
            Log.d(TAG, "Cleaned OCR result: '$cleanedText'")
            Log.d(TAG, "Contains Arabic: ${containsArabicCharacters(cleanedText)}")

            // Clean up the safe bitmap copy
            if (!safeBitmap.isRecycled) {
                safeBitmap.recycle()
            }

            cleanedText
        } catch (e: Exception) {
            Log.e(TAG, "OCR recognition failed", e)
            ""
        } finally {
            // Clean up processed bitmap (but not the original input bitmap)
            processedBitmap?.takeIf { !it.isRecycled }?.recycle()

            // Clear Tesseract state safely
            try {
                tess?.clear()
            } catch (e: Exception) {
                Log.w(TAG, "Error clearing Tesseract state in finally", e)
            }

            isProcessing.set(false)
        }
    }

    fun isInitialized(): Boolean = isInitialized.get()

    @Synchronized
    fun close() {
        try {
            isInitialized.set(false)
            initializationScope.cancel()
            executor.shutdown()

            // Wait for executor to terminate
            if (!executor.awaitTermination(5, TimeUnit.SECONDS)) {
                executor.shutdownNow()
            }

            tess?.let { api ->
                api.clear()
                Thread.sleep(100) // Give time for cleanup
                api.recycle()
            }
            Log.d(TAG, "Tesseract resources released")
        } catch (e: Exception) {
            Log.e(TAG, "Error releasing Tesseract resources", e)
        } finally {
            tess = null
        }
    }

    private fun ensureTrainedData(lang: String): Boolean {
        return try {
            // Create tessdata directory if it doesn't exist
            if (!tessDataDir.exists()) {
                val created = tessDataDir.mkdirs()
                if (!created) {
                    Log.e(TAG, "Failed to create tessdata directory")
                    return false
                }
                Log.d(TAG, "Created tessdata directory: ${tessDataDir.absolutePath}")
            }

            val dest = File(tessDataDir, "$lang.traineddata")

            // Check if file already exists and is valid
            if (dest.exists() && dest.length() > 1000000) { // Arabic traineddata should be several MB
                Log.d(TAG, "Trained data already exists at ${dest.absolutePath}, size: ${dest.length()} bytes")
                return true
            }

            // Copy from assets
            val assetPath = "tessdata/$lang.traineddata"
            Log.d(TAG, "Copying $assetPath to ${dest.absolutePath}")

            // Check if asset exists
            val assetList = context.assets.list("tessdata") ?: emptyArray()
            Log.d(TAG, "Available tessdata assets: ${assetList.joinToString(", ")}")

            if (!assetList.contains("$lang.traineddata")) {
                Log.e(TAG, "Arabic traineddata not found in assets. Available: ${assetList.joinToString(", ")}")
                return false
            }

            context.assets.open(assetPath).use { inputStream ->
                FileOutputStream(dest).use { outputStream ->
                    val buffer = ByteArray(8192)
                    var bytesRead: Int
                    var totalBytes = 0

                    while (inputStream.read(buffer).also { bytesRead = it } != -1) {
                        outputStream.write(buffer, 0, bytesRead)
                        totalBytes += bytesRead
                    }

                    outputStream.flush()
                    Log.d(TAG, "Successfully copied $totalBytes bytes to ${dest.absolutePath}")
                }
            }

            // Verify the copied file
            if (dest.exists() && dest.length() > 1000000) {
                Log.d(TAG, "Trained data verification successful, file size: ${dest.length()} bytes")
                return true
            } else {
                Log.e(TAG, "Trained data verification failed, file size: ${dest.length()} bytes")
                return false
            }

        } catch (e: IOException) {
            Log.e(TAG, "Failed to copy trained data for $lang", e)
            false
        }
    }

    private fun preprocess(src: Bitmap, rotationDegrees: Int): Bitmap {
        var currentBitmap = src

        try {
            // Step 1: Rotate if needed
            if (rotationDegrees != 0) {
                val matrix = Matrix().apply { postRotate(rotationDegrees.toFloat()) }
                val rotated = Bitmap.createBitmap(src, 0, 0, src.width, src.height, matrix, true)
                if (currentBitmap != src) currentBitmap.recycle()
                currentBitmap = rotated
                Log.d(TAG, "Rotated bitmap by $rotationDegrees degrees")
            }

            // Step 2: Scale up for better OCR (if too small)
            val minSize = 800  // Increased minimum size
            val maxSize = 1600 // Reduced maximum size to prevent memory issues

            val scaledBitmap = when {
                currentBitmap.width < minSize || currentBitmap.height < minSize -> {
                    val scale = maxOf(minSize.toFloat() / currentBitmap.width, minSize.toFloat() / currentBitmap.height)
                    val newWidth = (currentBitmap.width * scale).toInt().coerceAtMost(maxSize)
                    val newHeight = (currentBitmap.height * scale).toInt().coerceAtMost(maxSize)
                    Log.d(TAG, "Scaling up bitmap from ${currentBitmap.width}x${currentBitmap.height} to ${newWidth}x${newHeight}")
                    val scaled = Bitmap.createScaledBitmap(currentBitmap, newWidth, newHeight, true)
                    if (currentBitmap != src) currentBitmap.recycle()
                    scaled
                }
                currentBitmap.width > maxSize || currentBitmap.height > maxSize -> {
                    val scale = minOf(maxSize.toFloat() / currentBitmap.width, maxSize.toFloat() / currentBitmap.height)
                    val newWidth = (currentBitmap.width * scale).toInt()
                    val newHeight = (currentBitmap.height * scale).toInt()
                    Log.d(TAG, "Scaling down bitmap from ${currentBitmap.width}x${currentBitmap.height} to ${newWidth}x${newHeight}")
                    val scaled = Bitmap.createScaledBitmap(currentBitmap, newWidth, newHeight, true)
                    if (currentBitmap != src) currentBitmap.recycle()
                    scaled
                }
                else -> currentBitmap
            }

            // Step 3: Create a mutable copy for processing
            val processed = if (scaledBitmap.config == Bitmap.Config.ARGB_8888) {
                scaledBitmap.copy(Bitmap.Config.ARGB_8888, true)
            } else {
                val newBitmap = Bitmap.createBitmap(scaledBitmap.width, scaledBitmap.height, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(newBitmap)
                canvas.drawBitmap(scaledBitmap, 0f, 0f, null)
                newBitmap
            }

            // Step 4: Apply image processing for better OCR (simplified)
            val canvas = Canvas(processed)

            // Simplified color matrix for better stability
            val colorMatrix = ColorMatrix().apply {
                // Convert to grayscale
                setSaturation(0f)

                // Moderate contrast and brightness adjustments
                val contrast = 1.2f // Reduced from 1.3f
                val brightness = 10f // Reduced from 15f

                postConcat(ColorMatrix(floatArrayOf(
                    contrast, 0f, 0f, 0f, brightness,
                    0f, contrast, 0f, 0f, brightness,
                    0f, 0f, contrast, 0f, brightness,
                    0f, 0f, 0f, 1f, 0f
                )))
            }

            val paint = Paint().apply {
                colorFilter = ColorMatrixColorFilter(colorMatrix)
                isAntiAlias = false // Disable anti-aliasing for sharper text
            }

            // Clear and redraw with processing
            canvas.drawColor(Color.WHITE)
            canvas.drawBitmap(scaledBitmap, 0f, 0f, paint)

            // Clean up intermediate bitmaps
            if (scaledBitmap !== processed && !scaledBitmap.isRecycled) {
                scaledBitmap.recycle()
            }

            Log.d(TAG, "Preprocessing completed")
            return processed
        } catch (e: Exception) {
            Log.e(TAG, "Error during preprocessing", e)
            // Clean up on error
            if (currentBitmap !== src && !currentBitmap.isRecycled) {
                currentBitmap.recycle()
            }
            // Return a safe copy of original bitmap if preprocessing fails
            return src.copy(src.config ?: Bitmap.Config.ARGB_8888, false)
        }
    }

    private fun postProcessArabicText(rawText: String): String {
        if (rawText.isEmpty()) return ""

        Log.d(TAG, "Post-processing text: '${rawText.take(200)}'")

        val processed = rawText
            // Remove common OCR artifacts
            .replace(Regex("[|\\\\/_\\-~`]+"), " ")
            // Fix common Arabic OCR mistakes
            .replace("ا", "ا") // Normalize alef
            .replace("إ", "إ") // Normalize alef with hamza
            .replace("أ", "أ") // Normalize alef with hamza above
            // Remove excessive whitespace
            .replace(Regex("\\s+"), " ")
            // Remove standalone punctuation and numbers at line boundaries
            .lines()
            .map { line -> line.trim() }
            .filter { line ->
                line.isNotEmpty() &&
                        line.length > 1 &&
                        !line.matches(Regex("^[\\d\\s\\p{Punct}]+$"))
            }
            .joinToString(" ")
            .trim()

        Log.d(TAG, "Post-processed result: '${processed.take(200)}'")
        return processed
    }

    fun containsArabicCharacters(text: String): Boolean {
        val hasArabic = text.any { char ->
            char.code in 0x0600..0x06FF ||     // Arabic block
                    char.code in 0x0750..0x077F ||     // Arabic Supplement
                    char.code in 0x08A0..0x08FF ||     // Arabic Extended-A
                    char.code in 0xFB50..0xFDFF ||     // Arabic Presentation Forms-A
                    char.code in 0xFE70..0xFEFF        // Arabic Presentation Forms-B
        }

        if (hasArabic) {
            Log.d(TAG, "Text contains Arabic characters: '${text.take(100)}'")
        }

        return hasArabic
    }
}