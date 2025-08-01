package com.example.idcardscanner.api

data class LVTranslationInfo(
    val detectedSource: String? = null,
    val pronunciation: LVPronunciation? = null,
    val examples: List<String> = emptyList(),
    val similar: List<String> = emptyList(),
    val definitions: List<LVDefinition> = emptyList()
)