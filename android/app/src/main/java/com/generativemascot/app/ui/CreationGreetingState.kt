package com.generativemascot.app.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal class CreationGreetingState {
    private val cache = LinkedHashMap<String, String>()
    private var requestId = 0

    var text by mutableStateOf<String?>(null)
        private set
    var completedPrompt by mutableStateOf<String?>(null)
        private set
    var failed by mutableStateOf(false)
        private set

    suspend fun load(prompt: String, initialPrompt: String? = null, request: suspend (String) -> String?) {
        if (prompt == initialPrompt) return
        val id = ++requestId
        val cachedText = cache[prompt]
        if (cachedText != null) {
            text = cachedText
            completedPrompt = prompt
            failed = false
            return
        }

        completedPrompt = null
        failed = false
        val result = request(prompt)?.trim()?.takeIf(String::isNotEmpty)
        currentCoroutineContext().ensureActive()
        if (id != requestId) return
        if (result != null) {
            cache[prompt] = result
            if (cache.size > 8) cache.remove(cache.keys.first())
            text = result
        }
        failed = result == null
        completedPrompt = prompt
    }
}
