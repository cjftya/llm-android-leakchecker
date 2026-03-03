package com.chat.localchat.util

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration

object OllamaManager {
    private val client = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(30))
        .build()

    suspend fun request(
        model: String,
        systemPrompt: String,
        userPrompt: String,
        useJson: Boolean = false,
        onChunkReceive: (String) -> Unit,
        onComplete: ((String) -> Unit)? = null
    ) = withContext(Dispatchers.IO) {
        val fullResponse = StringBuilder()

        val options = JsonObject().apply {
            if (model.contains("4b")) {
                addProperty("temperature", 0.1)
                addProperty("top_p", 0.8)
                addProperty("repeat_penalty", 1.3)
                addProperty("num_ctx", 24576)
            } else {
                addProperty("temperature", 0.3)
                addProperty("top_p", 0.9)
                addProperty("repeat_penalty", 1.1)
                addProperty("num_ctx", 65536)
            }
        }

        val requestBody = JsonObject().apply {
            addProperty("model", model)
            addProperty("system", systemPrompt)
            addProperty("prompt", userPrompt)
            if (useJson) addProperty("format", "json")
            addProperty("stream", true)
            add("options", options)
        }.toString()

        val request = HttpRequest.newBuilder()
            .uri(URI.create("http://localhost:11434/api/generate"))
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(requestBody))
            .build()

        try {
            val response = client.send(request, HttpResponse.BodyHandlers.ofLines())

            response.body().forEach { line ->
                if (line.isNotBlank()) {
                    val jsonResponse = JsonParser.parseString(line).asJsonObject
                    val content = jsonResponse.get("response")?.asString ?: ""
                    val isDone = jsonResponse.get("done")?.asBoolean ?: false

                    if (content.isNotEmpty()) {
                        fullResponse.append(content)
                        onChunkReceive(content)
                    }

                    if (isDone) return@forEach
                }
            }
            // [수정] 안전한 호출(Safe Call) 사용
            onComplete?.invoke(fullResponse.toString())
        } catch (e: Exception) {
            val errorMsg = "\n[Error: Ollama 서버 확인 필요] ${e.localizedMessage}"
            throw Exception(errorMsg)
        }
    }
}