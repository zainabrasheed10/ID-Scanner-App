package com.example.idcardscanner.api

data class LVDefinitionItem(
    val definition: String = "",
    val example: String? = null,
    val synonyms: List<String> = emptyList()
)