package com.example.idcardscanner.screens

import android.Manifest
import android.content.pm.PackageManager
import android.util.Log
import android.view.ViewGroup
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.*
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import com.example.idcardscanner.TextRecognitionHelper
import com.example.idcardscanner.TranslationHelper
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

@ExperimentalGetImage
@Composable
fun CameraScreen(
    onTextScanned: (String, String) -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    var hasCameraPermission by remember { mutableStateOf(false) }
    var isProcessing by remember { mutableStateOf(false) }
    var lastProcessTime by remember { mutableStateOf(0L) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var processingStatus by remember { mutableStateOf("Ready to scan") }

    val debounceDelayMs = 3000L // 3 seconds between processing for better stability

    val textRecognitionHelper = remember { TextRecognitionHelper(context) }
    val translationHelper = remember { TranslationHelper(context) }

    // Ensure cleanup when the composable leaves the composition
    DisposableEffect(Unit) {
        onDispose {
            Log.d("CameraScreen", "Cleaning up resources")
            try {
                translationHelper.cleanup()
                textRecognitionHelper.cleanup()
            } catch (e: Exception) {
                Log.e("CameraScreen", "Error during cleanup", e)
            }
        }
    }

    val cameraExecutor: ExecutorService = remember { Executors.newSingleThreadExecutor() }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        hasCameraPermission = isGranted
    }

    LaunchedEffect(Unit) {
        when (PackageManager.PERMISSION_GRANTED) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) -> {
                hasCameraPermission = true
            }
            else -> {
                permissionLauncher.launch(Manifest.permission.CAMERA)
            }
        }
    }

    if (hasCameraPermission) {
        Box(modifier = Modifier.fillMaxSize()) {
            AndroidView(
                factory = { ctx ->
                    val previewView = PreviewView(ctx).apply {
                        layoutParams = ViewGroup.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT
                        )
                    }
                    val cameraProviderFuture = ProcessCameraProvider.getInstance(ctx)

                    cameraProviderFuture.addListener({
                        try {
                            val cameraProvider = cameraProviderFuture.get()

                            val preview = Preview.Builder().build().also {
                                it.setSurfaceProvider(previewView.surfaceProvider)
                            }

                            val imageAnalyzer = ImageAnalysis.Builder()
                                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                                .build()
                                .also { analysis ->
                                    analysis.setAnalyzer(cameraExecutor) { imageProxy ->
                                        val currentTime = System.currentTimeMillis()

                                        // Only process if not already processing and enough time has passed
                                        if (!isProcessing && (currentTime - lastProcessTime) > debounceDelayMs) {
                                            isProcessing = true
                                            lastProcessTime = currentTime
                                            errorMessage = null
                                            processingStatus = "Analyzing image..."

                                            Log.d("CameraScreen", "Starting image processing")

                                            try {
                                                textRecognitionHelper.processImageProxy(
                                                    imageProxy = imageProxy,
                                                    onSuccess = { originalText ->
                                                        if (originalText.isNotEmpty()) {
                                                            Log.d("CameraScreen", "Text detected: '${originalText.take(100)}'")
                                                            processingStatus = "Translating text..."

                                                            // Now translate the text
                                                            try {
                                                                translationHelper.translateText(
                                                                    text = originalText,
                                                                    onSuccess = { translatedText ->
                                                                        Log.d("CameraScreen", "Translation completed")
                                                                        Log.d("CameraScreen", "Original: '${originalText.take(100)}'")
                                                                        Log.d("CameraScreen", "Translated: '${translatedText.take(100)}'")

                                                                        processingStatus = "Processing complete"
                                                                        onTextScanned(originalText, translatedText)
                                                                        isProcessing = false
                                                                    },
                                                                    onError = { error ->
                                                                        Log.e("CameraScreen", "Translation error: ${error.message}")
                                                                        errorMessage = "Translation failed: ${error.message}"
                                                                        // Use original text for both if translation fails
                                                                        onTextScanned(originalText, originalText)
                                                                        isProcessing = false
                                                                    }
                                                                )
                                                            } catch (e: Exception) {
                                                                Log.e("CameraScreen", "Translation setup error", e)
                                                                errorMessage = "Translation error: ${e.message}"
                                                                onTextScanned(originalText, originalText)
                                                                isProcessing = false
                                                            }
                                                        } else {
                                                            Log.d("CameraScreen", "No text detected")
                                                            processingStatus = "No text detected"
                                                            isProcessing = false
                                                        }
                                                    },
                                                    onError = { error ->
                                                        Log.e("CameraScreen", "Text recognition error: ${error.message}", error)
                                                        errorMessage = "Recognition failed: ${error.message}"
                                                        processingStatus = "Recognition failed"
                                                        isProcessing = false
                                                    }
                                                )
                                            } catch (e: Exception) {
                                                Log.e("CameraScreen", "Processing setup error", e)
                                                errorMessage = "Processing error: ${e.message}"
                                                processingStatus = "Processing failed"
                                                isProcessing = false
                                                imageProxy.close()
                                            }
                                        } else {
                                            // Close the imageProxy if we're already processing
                                            imageProxy.close()
                                        }
                                    }
                                }

                            val cameraSelector = CameraSelector.DEFAULT_BACK_CAMERA

                            try {
                                cameraProvider.unbindAll()
                                cameraProvider.bindToLifecycle(
                                    lifecycleOwner,
                                    cameraSelector,
                                    preview,
                                    imageAnalyzer
                                )
                                Log.d("CameraScreen", "Camera binding successful")
                            } catch (exc: Exception) {
                                Log.e("CameraX", "Use case binding failed", exc)
                                errorMessage = "Camera binding failed: ${exc.message}"
                            }
                        } catch (e: Exception) {
                            Log.e("CameraScreen", "Camera setup failed", e)
                            errorMessage = "Camera setup failed: ${e.message}"
                        }
                    }, ContextCompat.getMainExecutor(ctx))

                    previewView
                },
                modifier = Modifier.fillMaxSize()
            )

            // Overlay UI - Positioned at center for status indicators
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center
            ) {
                // Processing indicator
                if (isProcessing) {
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = Color.Black.copy(alpha = 0.8f)
                        )
                    ) {
                        Row(
                            modifier = Modifier.padding(16.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(24.dp),
                                color = Color.White
                            )
                            Spacer(modifier = Modifier.width(12.dp))
                            Text(
                                text = processingStatus,
                                color = Color.White,
                                style = MaterialTheme.typography.bodyMedium
                            )
                        }
                    }
                }

                // Error indicator
                errorMessage?.let { error ->
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = Color.Red.copy(alpha = 0.8f)
                        )
                    ) {
                        Row(
                            modifier = Modifier.padding(16.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Default.Warning,
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(24.dp)
                            )
                            Spacer(modifier = Modifier.width(12.dp))
                            Text(
                                text = error.take(50) + if (error.length > 50) "..." else "",
                                color = Color.White,
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                    }
                }
            }

            // Top instruction
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp)
                    .align(Alignment.TopCenter),
                colors = CardDefaults.cardColors(
                    containerColor = Color.Black.copy(alpha = 0.7f)
                )
            ) {
                Text(
                    text = "Point camera at text to scan",
                    color = Color.White,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.padding(16.dp)
                )
            }

            // Bottom status
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp)
                    .align(Alignment.BottomCenter),
                colors = CardDefaults.cardColors(
                    containerColor = Color.Black.copy(alpha = 0.7f)
                )
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Default.PhotoCamera,
                        contentDescription = null,
                        tint = Color.White
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = if (isProcessing) "Processing..." else "Auto-scanning enabled",
                        color = Color.White,
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
            }
        }
    } else {
        // Permission denied UI
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = "Camera permission required",
                    style = MaterialTheme.typography.headlineSmall
                )
                Spacer(modifier = Modifier.height(16.dp))
                Button(
                    onClick = { permissionLauncher.launch(Manifest.permission.CAMERA) }
                ) {
                    Text("Grant Permission")
                }
            }
        }
    }
}