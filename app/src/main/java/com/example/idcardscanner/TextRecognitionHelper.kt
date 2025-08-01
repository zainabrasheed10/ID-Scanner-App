package com.example.idcardscanner

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.YuvImage
import android.media.Image
import androidx.camera.core.ExperimentalGetImage
import androidx.camera.core.ImageProxy
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import android.util.Log
import androidx.annotation.OptIn
import kotlinx.coroutines.*
import java.io.ByteArrayOutputStream
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class TextRecognitionHelper(private val context: Context) {

    private val TAG = "TextRecognition"
    private val mlKitTextRecognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    private val arabicOcr = ArabicOcr(context)
    private var isArabicOcrInitialized = false

    // Coroutine scope for background OCR processing
    private val ocrScope = CoroutineScope(Dispatchers.Default + SupervisorJob())

    init {
        // Initialize Tesseract OCR in background with proper waiting
        ocrScope.launch {
            try {
                Log.d(TAG, "Starting Arabic OCR initialization...")
                isArabicOcrInitialized = arabicOcr.initializeAsync()
                if (isArabicOcrInitialized) {
                    Log.d(TAG, "Arabic OCR initialized successfully")
                } else {
                    Log.e(TAG, "Failed to initialize Arabic OCR")
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error initializing Arabic OCR", e)
                isArabicOcrInitialized = false
            }
        }
    }

    @ExperimentalGetImage
    fun processImageProxy(
        imageProxy: ImageProxy,
        onSuccess: (String) -> Unit,
        onError: (Exception) -> Unit
    ) {
        val mediaImage = imageProxy.image
        if (mediaImage == null) {
            imageProxy.close()
            onError(Exception("MediaImage is null"))
            return
        }

        val rotationDegrees = imageProxy.imageInfo.rotationDegrees

        // Convert ImageProxy to Bitmap for dual processing
        val bitmap = try {
            imageProxyToBitmap(imageProxy)
        } catch (e: Exception) {
            imageProxy.close()
            onError(e)
            return
        }

        // Process with sequential OCR instead of concurrent to avoid issues
        processWithSequentialOCR(bitmap, rotationDegrees, onSuccess, onError)
        imageProxy.close()
    }

    private fun processWithSequentialOCR(
        bitmap: Bitmap,
        rotationDegrees: Int,
        onSuccess: (String) -> Unit,
        onError: (Exception) -> Unit
    ) {
        ocrScope.launch {
            try {
                var mlKitResult = ""
                var tesseractResult = ""
                var mlKitError: Exception? = null
                var tesseractError: Exception? = null

                // Wait for Arabic OCR initialization if still in progress
                var waitCount = 0
                while (!isArabicOcrInitialized && waitCount < 50) { // Wait up to 5 seconds
                    delay(100)
                    waitCount++
                    if (waitCount % 10 == 0) {
                        Log.d(TAG, "Still waiting for Arabic OCR initialization... (${waitCount * 100}ms)")
                    }
                }

                Log.d(TAG, "Arabic OCR ready: $isArabicOcrInitialized")

                // First, try ML Kit (safer and faster)
                try {
                    Log.d(TAG, "Starting ML Kit recognition...")
                    val inputImage = InputImage.fromBitmap(bitmap, rotationDegrees)
                    mlKitResult = processWithMLKit(inputImage)
                    Log.d(TAG, "ML Kit completed: '${mlKitResult.take(100)}'")
                } catch (e: Exception) {
                    mlKitError = e
                    Log.e(TAG, "ML Kit processing failed", e)
                }

                // Only try Tesseract if ML Kit didn't find Arabic text or failed completely
                val mlKitHasArabic = containsArabicScript(mlKitResult)
                val shouldTryTesseract = !mlKitHasArabic || mlKitResult.isEmpty()

                if (shouldTryTesseract && isArabicOcrInitialized && arabicOcr.isInitialized()) {
                    try {
                        Log.d(TAG, "Starting Tesseract recognition...")

                        // Create a separate bitmap copy for Tesseract to avoid concurrent access
                        val tesseractBitmap = bitmap.copy(bitmap.config ?: Bitmap.Config.ARGB_8888, false)

                        // Add timeout for Tesseract processing
                        tesseractResult = withTimeout(15000) { // 15 second timeout
                            val result = arabicOcr.recognize(tesseractBitmap, rotationDegrees)
                            Log.d(TAG, "Tesseract recognition completed: '${result.take(100)}'")
                            result
                        }

                        // Clean up the tesseract bitmap copy
                        if (!tesseractBitmap.isRecycled) {
                            tesseractBitmap.recycle()
                        }

                    } catch (e: TimeoutCancellationException) {
                        tesseractError = Exception("Tesseract processing timed out after 15 seconds")
                        Log.e(TAG, "Tesseract processing timed out", tesseractError)
                    } catch (e: Exception) {
                        tesseractError = e
                        Log.e(TAG, "Tesseract processing failed", e)
                    }
                } else {
                    if (!shouldTryTesseract) {
                        Log.d(TAG, "Skipping Tesseract as ML Kit found sufficient text")
                    } else {
                        Log.w(TAG, "Skipping Tesseract - not initialized (ready: $isArabicOcrInitialized, instance: ${arabicOcr.isInitialized()})")
                    }
                }

                // Process results
                withContext(Dispatchers.Main) {
                    val finalResult = chooseBestResult(mlKitResult, tesseractResult)

                    if (finalResult.isNotEmpty()) {
                        Log.d(TAG, "Final result: '${finalResult.take(200)}'")
                        Log.d(TAG, "ML Kit: '${mlKitResult.take(100)}', Tesseract: '${tesseractResult.take(100)}'")
                        onSuccess(finalResult)
                    } else {
                        val error = mlKitError ?: tesseractError ?: Exception("No text recognized by either OCR engine")
                        Log.e(TAG, "Both OCR methods failed - ML Kit: '${mlKitError?.message}', Tesseract: '${tesseractError?.message}'")
                        onError(error)
                    }
                }

            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    Log.e(TAG, "OCR processing failed", e)
                    onError(e)
                }
            } finally {
                // Clean up original bitmap
                try {
                    if (!bitmap.isRecycled) {
                        bitmap.recycle()
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Error recycling bitmap", e)
                }
            }
        }
    }

    private suspend fun processWithMLKit(inputImage: InputImage): String = suspendCancellableCoroutine { continuation ->
        val startTime = System.currentTimeMillis()

        mlKitTextRecognizer.process(inputImage)
            .addOnSuccessListener { visionText ->
                try {
                    val processingTime = System.currentTimeMillis() - startTime
                    Log.d(TAG, "ML Kit processing took ${processingTime}ms")

                    val blocks = visionText.textBlocks
                    val imageHeight = inputImage.height
                    val imageWidth = inputImage.width

                    // Calculate scanning area (focus on center region)
                    val centerY = imageHeight / 2
                    val centerX = imageWidth / 2
                    val frameHeight = imageHeight / 3
                    val frameWidth = (imageWidth * 0.75).toInt()
                    val topLimit = centerY - frameHeight / 2
                    val bottomLimit = centerY + frameHeight / 2
                    val leftLimit = centerX - frameWidth / 2
                    val rightLimit = centerX + frameWidth / 2

                    val filtered = blocks.filter { block ->
                        val box = block.boundingBox
                        if (box != null) {
                            val blockCenterX = (box.left + box.right) / 2
                            val blockCenterY = (box.top + box.bottom) / 2
                            blockCenterX >= leftLimit && blockCenterX <= rightLimit &&
                                    blockCenterY >= topLimit && blockCenterY <= bottomLimit
                        } else false
                    }

                    val finalText = filtered.joinToString(" ") { it.text }
                    val cleaned = cleanAndProcessText(finalText)

                    Log.d(TAG, "ML Kit result: '${cleaned.take(200)}'")
                    continuation.resume(cleaned)
                } catch (e: Exception) {
                    Log.e(TAG, "Error processing ML Kit result", e)
                    continuation.resumeWithException(e)
                }
            }
            .addOnFailureListener { e ->
                Log.e(TAG, "ML Kit failed", e)
                continuation.resumeWithException(e)
            }
    }

    private fun chooseBestResult(mlKitResult: String, tesseractResult: String): String {
        Log.d(TAG, "Choosing best result - ML Kit: '${mlKitResult.take(100)}', Tesseract: '${tesseractResult.take(100)}'")

        val mlKitCleaned = mlKitResult.trim()
        val tesseractCleaned = tesseractResult.trim()

        // If one is empty, use the other
        if (mlKitCleaned.isEmpty() && tesseractCleaned.isEmpty()) {
            Log.d(TAG, "Both results are empty")
            return ""
        }
        if (mlKitCleaned.isEmpty()) {
            Log.d(TAG, "ML Kit empty, using Tesseract result")
            return tesseractCleaned
        }
        if (tesseractCleaned.isEmpty()) {
            Log.d(TAG, "Tesseract empty, using ML Kit result")
            return mlKitCleaned
        }

        // Check for Arabic content
        val mlKitHasArabic = containsArabicScript(mlKitCleaned)
        val tesseractHasArabic = containsArabicScript(tesseractCleaned)

        Log.d(TAG, "Arabic detection - ML Kit: $mlKitHasArabic, Tesseract: $tesseractHasArabic")

        // If only one has Arabic text, prefer that one (especially Tesseract for Arabic)
        if (tesseractHasArabic && !mlKitHasArabic) {
            Log.d(TAG, "Choosing Tesseract result (has Arabic)")
            return tesseractCleaned
        }
        if (mlKitHasArabic && !tesseractHasArabic) {
            Log.d(TAG, "Choosing ML Kit result (has Arabic)")
            return mlKitCleaned
        }

        // If both have Arabic, choose the longer one (likely more complete)
        if (mlKitHasArabic && tesseractHasArabic) {
            Log.d(TAG, "Both have Arabic, choosing longer result")
            return if (tesseractCleaned.length > mlKitCleaned.length) tesseractCleaned else mlKitCleaned
        }

        // For non-Arabic text, prefer ML Kit (usually more accurate for Latin text)
        Log.d(TAG, "No Arabic detected, choosing ML Kit result")
        return mlKitCleaned
    }

    @OptIn(ExperimentalGetImage::class)
    private fun imageProxyToBitmap(imageProxy: ImageProxy): Bitmap {
        val image = imageProxy.image ?: throw Exception("MediaImage is null")

        return when (imageProxy.format) {
            ImageFormat.YUV_420_888 -> {
                // Convert YUV_420_888 to RGB bitmap
                yuv420ToBitmap(image)
            }
            ImageFormat.JPEG -> {
                // Handle JPEG format
                val buffer = image.planes[0].buffer
                val bytes = ByteArray(buffer.remaining())
                buffer.get(bytes)
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                    ?: throw Exception("Failed to decode JPEG bitmap")
            }
            else -> {
                // Fallback: convert using YUV method
                try {
                    yuv420ToBitmap(image)
                } catch (e: Exception) {
                    throw Exception("Unsupported image format: ${imageProxy.format}")
                }
            }
        }
    }

    private fun yuv420ToBitmap(image: Image): Bitmap {
        val planes = image.planes
        val yBuffer = planes[0].buffer
        val uBuffer = planes[1].buffer
        val vBuffer = planes[2].buffer

        val ySize = yBuffer.remaining()
        val uSize = uBuffer.remaining()
        val vSize = vBuffer.remaining()

        val nv21 = ByteArray(ySize + uSize + vSize)

        // U and V are swapped
        yBuffer.get(nv21, 0, ySize)
        vBuffer.get(nv21, ySize, vSize)
        uBuffer.get(nv21, ySize + vSize, uSize)

        val yuvImage = YuvImage(nv21, ImageFormat.NV21, image.width, image.height, null)
        val out = ByteArrayOutputStream()
        yuvImage.compressToJpeg(Rect(0, 0, image.width, image.height), 85, out)
        val imageBytes = out.toByteArray()

        return BitmapFactory.decodeByteArray(imageBytes, 0, imageBytes.size)
            ?: throw Exception("Failed to convert YUV to bitmap")
    }

    private fun cleanAndProcessText(rawText: String): String {
        if (rawText.isEmpty()) return ""

        val cleaned = rawText
            .replace(Regex("\\s+"), " ")
            .replace(Regex("\\.(png|jpg|jpeg|pdf|txt)\\b", RegexOption.IGNORE_CASE), "")
            .replace(Regex("\\d{4}-\\d{2}-\\d{2}\\s+at\\s+\\d+\\.\\d+\\.\\d+\\s+(AM|PM)", RegexOption.IGNORE_CASE), "")
            .replace(Regex("\\d+:\\d+\\s+(AM|PM)", RegexOption.IGNORE_CASE), "")
            .lines()
            .map { line ->
                line.trim()
                    .replace(Regex("[|\\\\/_\\-]+"), " ")
                    .replace(Regex("^[\\d\\s\\p{Punct}]+$"), "")
                    .replace(Regex("\\s+"), " ")
                    .trim()
            }
            .filter { line ->
                line.isNotEmpty() &&
                        line.length > 2 &&
                        !line.matches(Regex("^[\\d\\s\\p{Punct}]+$"))
            }
            .joinToString(" ")
            .trim()

        return cleaned
    }

    private fun containsArabicScript(text: String): Boolean {
        val hasArabic = text.any { char ->
            char.code in 0x0600..0x06FF ||     // Arabic block
                    char.code in 0x0750..0x077F ||     // Arabic Supplement
                    char.code in 0x08A0..0x08FF ||     // Arabic Extended-A
                    char.code in 0xFB50..0xFDFF ||     // Arabic Presentation Forms-A
                    char.code in 0xFE70..0xFEFF        // Arabic Presentation Forms-B
        }

        if (hasArabic) {
            Log.d(TAG, "Arabic script detected in: '${text.take(100)}'")
        }

        return hasArabic
    }

    private fun Char.isArabic(): Boolean {
        return this.code in 0x0600..0x06FF ||
                this.code in 0x0750..0x077F ||
                this.code in 0x08A0..0x08FF ||
                this.code in 0xFB50..0xFDFF ||
                this.code in 0xFE70..0xFEFF
    }

    private fun isValidRecognitionResult(text: String): Boolean {
        if (text.length < 5) return false

        val arabicCharCount = text.count { it.isArabic() }
        val totalMeaningfulChars = text.count { it.isLetterOrDigit() }
        val totalChars = text.length

        return arabicCharCount > 0 || (totalMeaningfulChars >= totalChars * 0.6 && totalChars >= 8)
    }

    /**
     * Check if Arabic OCR is ready
     */
    fun isArabicOcrReady(): Boolean {
        return isArabicOcrInitialized && arabicOcr.isInitialized()
    }

    /**
     * Force reinitialize Arabic OCR
     */
    suspend fun reinitializeArabicOcr(): Boolean {
        return withContext(Dispatchers.IO) {
            try {
                Log.d(TAG, "Reinitializing Arabic OCR...")
                arabicOcr.close()
                delay(200) // Increased delay to ensure cleanup
                isArabicOcrInitialized = arabicOcr.init()
                Log.d(TAG, "Arabic OCR reinitialization result: $isArabicOcrInitialized")
                isArabicOcrInitialized
            } catch (e: Exception) {
                Log.e(TAG, "Error reinitializing Arabic OCR", e)
                false
            }
        }
    }

    /**
     * Clean up resources
     */
    fun cleanup() {
        try {
            Log.d(TAG, "Starting cleanup...")
            ocrScope.cancel()

            // Give time for ongoing operations to complete
            Thread.sleep(200)

            arabicOcr.close()
            mlKitTextRecognizer.close()
            Log.d(TAG, "Cleanup completed")
        } catch (e: Exception) {
            Log.e(TAG, "Error during cleanup", e)
        }
    }
}