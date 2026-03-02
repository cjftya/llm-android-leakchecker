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

    suspend fun request(model: String, prompt: String, onChunkReceive: (String) -> Unit) = withContext(Dispatchers.IO) {
        val options = JsonObject().apply {
            if (model.contains("4b")) {
                // [Gemma 3 4B: 엄격한 수사관 모드]
                addProperty("temperature", 0.1)      // 창의성 억제, 지시 준수 강조
                addProperty("top_p", 0.85)           // 답변 일관성 확보
                addProperty("num_ctx", 24576)        // 24K 컨텍스트 (VRAM 효율)
                addProperty("repeat_penalty", 1.2)   // 프롬프트 반복 출력 방지
            } else {
                // [Gemma 3 12B: 심층 분석관 모드]
                addProperty("temperature", 0.3)      // 풍부한 아키텍처 조언 유도
                addProperty("top_p", 0.95)           // 넓은 문맥 고려
                addProperty("num_ctx", 65536)        // 64K 컨텍스트 (대형 클래스 분석)
                addProperty("repeat_penalty", 1.1)   // 표준 반복 방지
            }
        }

        val requestBody = JsonObject().apply {
            addProperty("model", model)
            addProperty("prompt", prompt)
            addProperty("stream", true)
            add("option", options)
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
                    val content = jsonResponse.get("response").asString
                    onChunkReceive(content)
                }
            }
        } catch (e: Exception) {
            onChunkReceive("\n[Error: Ollama 서버 확인 필요] ${e.localizedMessage}")
        }
    }
}