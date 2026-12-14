package com.generativemascot.app.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatAnimationRoutingTest {
    @Test fun recognizableMessagesGetDifferentSavedReactions() {
        val expected = mapOf(
            "Привет!" to "greeting",
            "У меня получилось!" to "proud",
            "Мне тяжело сегодня" to "worried",
            "Ха-ха, вот это история" to "laughing",
            "Спасибо!" to "chat_happy",
            "Объясни, почему это работает?" to "curious",
            "Извини, я погорячился" to "affection",
            "Потанцуй" to "dancing",
        )
        expected.forEach { (message, reaction) ->
            assertEquals(message, reaction, savedMessageReaction(message, false, expected.values.toSet()))
        }
        assertTrue("encouraging" in chatMoodActions("upset"))
    }

    @Test fun everyEmotionHasAReachableContext() {
        val examples = mapOf(
            "Почему?" to "curious", "Мне грустно" to "sad", "Ты идиот" to "angry",
            "Спасибо" to "chat_happy", "Ура!" to "excited", "Ахаха" to "laughing",
            "Ты такая милая" to "shy", "Я справилась" to "proud", "Обнимаю" to "affection",
            "Ничего себе" to "surprised", "Я запутался" to "confused", "Не верю" to "skeptical",
            "Ты меня разочаровал" to "offended", "Отстань" to "annoyed", "Привет, мне страшно" to "worried",
            "Поддержи меня" to "encouraging", "Скукота" to "bored", "Спокойной ночи" to "sleepy",
        )
        val available = examples.values.toSet()
        examples.forEach { (text, action) -> assertEquals(text, action, savedMessageReaction(text, false, available)) }
        assertEquals("bored", contextualChatReaction("повтор", listOf("повтор", "повтор"), available))
        assertEquals("worried", contextualChatReaction("боюсь", listOf("боюсь", "боюсь"), available))
        assertNull(savedMessageReaction("Это не смешно", false, available))
    }

    @Test fun fallbackRequiresASavedMatchingClip() {
        assertEquals("encouraging", savedMessageReaction("Мне грустно", false, setOf("encouraging", "excited")))
        assertEquals("surprised", savedMessageReaction("", true, setOf("surprised")))
        assertNull(savedMessageReaction("Потанцуй", false, setOf("sad", "idle")))
        assertNull(savedMessageReaction("Я купил хлеб", false, setOf("chat_happy", "curious")))
    }

    @Test fun repeatedEventsRotateOnlyThroughSavedTakesForTheirOwnReaction() {
        val rotation = ChatReactionRotation()
        val saved = setOf("angry_3", "angry", "worried_2")
        assertEquals("angry", rotation.next("angry", saved))
        assertEquals("worried_2", rotation.next("worried", saved))
        assertEquals("angry_3", rotation.next("angry", saved))
        assertEquals("angry", rotation.next("angry", saved))
        assertNull(rotation.next("laughing", saved))
    }
}
