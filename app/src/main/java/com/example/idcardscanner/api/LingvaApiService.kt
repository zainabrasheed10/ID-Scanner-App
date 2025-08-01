package com.example.idcardscanner.api

import retrofit2.http.GET
import retrofit2.http.Path

interface LingvaApiService {
    @GET("api/v1/{source}/{target}/{query}")
    suspend fun translate(
        @Path("source") source: String = "ar",
        @Path("target") target: String = "en",
        @Path("query") query: String
    ): LVTranslationResponse
}