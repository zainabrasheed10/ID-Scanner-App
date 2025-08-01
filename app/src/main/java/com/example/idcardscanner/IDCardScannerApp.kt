package com.example.idcardscanner

import androidx.camera.core.ExperimentalGetImage
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import com.example.idcardscanner.screens.CameraScreen
import com.example.idcardscanner.screens.ResultScreen
import androidx.navigation.compose.rememberNavController

@ExperimentalGetImage
@Composable
fun IDCardScannerApp() {
    val navController = rememberNavController()
    var scannedText by remember { mutableStateOf("") }
    var translatedText by remember { mutableStateOf("") }

    NavHost(
        navController = navController,
        startDestination = "camera"
    ){
        composable("camera") {
            CameraScreen(
                onTextScanned = { original, translated ->
                    scannedText = original
                    translatedText = translated
                    navController.navigate("result")
                }
            )
        }

        composable("result") {
            ResultScreen(
                translatedText = translatedText,
                onScanAgain = {
                    navController.popBackStack()
                }
            )
        }
    }
}