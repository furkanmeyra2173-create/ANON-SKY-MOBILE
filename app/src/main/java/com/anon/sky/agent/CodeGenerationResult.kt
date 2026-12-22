package com.anon.sky.agent

data class CodeGenerationResult(
    val fileName: String,
    val language: String,
    val explanation: String,
    val code: String
)
