package com.example.idcardscanner.network

import android.util.Log
import com.example.idcardscanner.api.LingvaApiService
import com.google.gson.Gson
import com.google.gson.GsonBuilder
import okhttp3.OkHttpClient
import okhttp3.logging.HttpLoggingInterceptor
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import java.util.concurrent.TimeUnit

object NetworkHelper {

    // List of working Lingva instances
    private val lingvaInstances = listOf(
        "https://lingva.lunar.icu/",
        "https://lingva.ml/",
        "https://translate.igna.rock/",
        "https://lingva.garudalinux.org/",
        "https://translate.plausibility.cloud/"
    )

    private val gson: Gson = GsonBuilder()
        .setLenient()
        .create()

    private val okHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .addInterceptor(HttpLoggingInterceptor { message ->
            Log.d("NetworkHelper", message)
        }.apply {
            level = HttpLoggingInterceptor.Level.BODY
        })
        .build()

    fun createLingvaService(baseUrl: String): LingvaApiService {
        val retrofit = Retrofit.Builder()
            .baseUrl(baseUrl)
            .client(okHttpClient)
            .addConverterFactory(GsonConverterFactory.create(gson))
            .build()

        return retrofit.create(LingvaApiService::class.java)
    }

    fun getLingvaInstances(): List<String> = lingvaInstances

    fun cleanTextForTranslation(text: String): String {
        return text
            .replace("/", "") // Remove forward slashes as per reference
            .replace("\\", " ")
            .replace("|", " ")
            .replace("\n", " ")
            .replace("\t", " ")
            .replace(Regex("\\s+"), " ")
            .trim()
    }
}