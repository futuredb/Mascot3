package com.generativemascot.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CharacterCommunicationPreviewTest {
    @Test
    fun everySupportedPresetCombinationHasACompletePreview() {
        val appearance = listOf(
            "люблю модную одежду", "выгляжу как хищник", "у меня милая внешность",
            "выгляжу загадочно", "выгляжу как воин", "моя внешность немного разрушена",
            "у меня технологичная внешность", "выгляжу элегантно", "у меня мощное телосложение",
            "у меня есть природные детали", "выгляжу как учёный",
        )
        val profile = CharacterCommunication()
        var checked = 0
        for (type in listOf("person", "animal", "creature")) {
            for (traits in (0 until 256).filter { Integer.bitCount(it) <= 2 }) {
                for (looks in (0 until (1 shl appearance.size)).filter { Integer.bitCount(it) <= 2 }) {
                    val selected = appearance.filterIndexed { index, _ -> looks and (1 shl index) != 0 }
                    val preview = profile.creationGreeting(type, traits, selected, wasEdited = false)
                    assertTrue(preview.startsWith("Привет"))
                    assertFalse("Как с тобой общаться?" in preview)
                    selected.forEach { assertTrue(preview.contains(it, ignoreCase = true)) }
                    checked++
                }
            }
        }
        assertEquals(7437, checked)
    }

    @Test
    fun missingPresetsDriveChatAndManualNotesRemainIntact() {
        for (description in listOf("Меланхоличный и задумчивый", "Загадочный и непредсказуемый")) {
            assertTrue(CharacterCommunication.fromPersonality(description).summary().isNotBlank())
        }
        val notes = "а".repeat(500)
        val profile = CharacterCommunication(notes = notes)
        assertEquals(notes, profile.creationPreview("animal", 1 shl 7, listOf("выгляжу загадочно"), wasEdited = true))
    }
}
