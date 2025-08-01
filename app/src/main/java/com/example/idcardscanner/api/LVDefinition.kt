package com.example.idcardscanner.api

data class LVDefinition(
    val type: String? = null,
    val list: List<LVDefinitionItem> = emptyList()
)