package com.generativemascot.app.ui

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Test

class CreationGreetingStateTest {
    @Test fun initialAndRestoredSettingsNeverRequestAReply() = runBlocking {
        val state = CreationGreetingState()
        state.load("original", initialPrompt = "original") { error("Initial settings sent a request") }
        assertNull(state.text)
        state.load("edited", initialPrompt = "original") { "Новый ответ" }
        assertEquals("Новый ответ", state.text)
        state.load("original", initialPrompt = "original") { error("Original settings sent a request") }
    }

    @Test fun retainsPreviousTextAndReusesGreetingForUnchangedSettings() = runBlocking {
        val state = CreationGreetingState()
        assertNull(state.text)
        state.load("A") { "Первое приветствие" }
        val response = CompletableDeferred<String?>()
        val request = launch { state.load("B") { response.await() } }
        yield()
        assertNull(state.completedPrompt)
        assertEquals("Первое приветствие", state.text)
        response.complete("Второе приветствие")
        request.join()
        assertEquals("Второе приветствие", state.text)
        state.load("B") { error("Do not request the same greeting") }
        state.load("A") { error("Reuse a previously loaded greeting") }
        assertEquals("Первое приветствие", state.text)
    }

    @Test fun failureKeepsGreetingAndAllowsRetry() = runBlocking {
        val state = CreationGreetingState()
        state.load("A") { "Привет" }
        state.load("B") { null }
        assertTrue(state.failed)
        assertEquals("Привет", state.text)
        state.load("B") { "Рад знакомству" }
        assertFalse(state.failed)
        assertEquals("Рад знакомству", state.text)
    }

    @Test fun lateResponseCannotReplaceTheLatestGreeting() = runBlocking {
        val state = CreationGreetingState()
        val oldResponse = CompletableDeferred<String?>()
        val old = launch { state.load("A") { oldResponse.await() } }
        yield()
        state.load("B") { "Новый ответ" }
        oldResponse.complete("Устаревший ответ")
        old.join()
        assertEquals("B", state.completedPrompt)
        assertEquals("Новый ответ", state.text)
    }
}
