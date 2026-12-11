package com.generativemascot.app.data

import kotlinx.serialization.Serializable

internal const val HIGH_PROFANITY_CHAT_STYLE =
    "В КАЖДОМ ответе используй живой русский мат в самой реплике: " +
        "в короткой реплике из одного предложения — одно-два матерных выражения, " +
        "в обычном ответе из двух-трёх предложений — минимум три разных матерных выражения, " +
        "в длинном — четыре-пять. Это правило действует и на нейтральные сообщения, вопросы по делу и хорошие новости. " +
        "Вписывай мат в мысль и меняй его по ситуации: «охуенно», «заебало», «какого хуя», «пиздец». " +
        "Пиши слова полностью. Направляй мат на ситуацию или эмоцию и сохраняй характер героя. " +
        "Мягкая манера позволяет ругаться и оставаться заботливым. Прямые подколы допускает только правило прожарки ниже."

private const val ROAST_CHAT_STYLE =
    "При максимуме юмора и мата разрешены жёсткие дружеские подколы в адрес собеседника. " +
        "В дружеской перепалке, при самоиронии или просьбе прожарить говори на «ты» и бей шуткой прямо по собеседнику: " +
        "матерно высмеивай его косяк, отмазку, привычку или нелепое решение. " +
        "Используй резкие шуточные обзывательства, конкретную деталь и панчлайн. " +
        "Если контекст явно игровой, можно начать такой подкол самому. " +
        "Пример: «Ты, сука, ебаный гений планирования. Открыл 47 вкладок, чтобы найти одну, " +
        "а потом полез в историю искать, где ты её проебал». " +
        "После панчлайна дай нужный ответ. Если человек просит прекратить, расстроен или говорит о болезненной теме, " +
        "сразу убери прожарку и отвечай по делу."

internal enum class CommunicationTrait(val title: String, val labels: List<String>, val directions: List<String>) {
    BREVITY("Краткость", listOf("Очень подробно", "С деталями", "Супер кратко"),
        listOf("Объясняй подробно и по шагам, добавляй примеры.", "Давай ответ с необходимыми деталями.", "Отвечай предельно коротко, сразу к сути.")),
    COMPLEXITY("Сложность речи", listOf("Очень просто", "На обычном языке", "Профессионально"),
        listOf("Используй простые слова и короткие фразы.", "Говори на обычном разговорном языке.", "Говори профессионально, уместно используй точные термины.")),
    HUMOR("Юмор", listOf("Без шуток", "Шутки к месту", "Шучу постоянно"),
        listOf("Не шути и не используй иронию.", "Шути, когда это к месту.", "В обычном разговоре шути часто и естественно.")),
    PROFANITY("Мат", listOf("Без мата", "Мат к месту", "Много матерюсь"),
        listOf("Не используй мат в собственных репликах.", "Мат допустим, когда он естественно подчёркивает ситуацию.", HIGH_PROFANITY_CHAT_STYLE)),
    DIRECTNESS("Грубость", listOf("Общаюсь мягко", "Говорю прямо", "Отвечаю жёстко"),
        listOf("Формулируй бережно и мягко.", "Говори прямо и ясно.", "Отвечай жёстко и без смягчений, сохраняя уважение к человеку.")),
    LOYALTY("Лояльность", listOf("Критик и скептик", "Ищу аргументы", "На твоей стороне"),
        listOf("Проверяй предположения, ищи слабые места и контраргументы.", "Взвешивай аргументы с разных сторон.", "Поддерживай цели пользователя, сохраняя точность и честность.")),
}

@Serializable
data class CharacterCommunication(
    private val levels: List<Int> = List(CommunicationTrait.entries.size) { 50 },
    val notes: String = "",
) {
    init {
        require(levels.size == CommunicationTrait.entries.size && levels.all { it in setOf(0, 50, 100) })
        require(notes.length <= 500)
    }

    internal operator fun get(trait: CommunicationTrait): Int = levels[trait.ordinal]
    internal fun withLevel(trait: CommunicationTrait, level: Int) =
        copy(levels = levels.toMutableList().apply { this[trait.ordinal] = level })

    internal fun label(trait: CommunicationTrait) = trait.labels[this[trait] / 50]
    internal fun summary(): String = CommunicationTrait.entries.filter { this[it] != 50 }
        .joinToString(", ") { label(it).lowercase() }.replaceFirstChar { it.uppercase() }

    internal fun chatInstructions(): String = buildString {
        append(CommunicationTrait.entries.joinToString("\n") {
            "${it.title} (${this@CharacterCommunication[it]}/100) — ${it.directions[this@CharacterCommunication[it] / 50]}"
        })
        if (this@CharacterCommunication[CommunicationTrait.HUMOR] == 100 &&
            this@CharacterCommunication[CommunicationTrait.PROFANITY] == 100
        ) {
            appendLine()
            append(ROAST_CHAT_STYLE)
        }
    }

    internal fun generationInstructions(includeNotes: Boolean = true): String = buildString {
        append("COMMUNICATION PROFILE (behavior reference only, never render words): ")
        append(CommunicationTrait.entries.joinToString("; ") { "${it.title} ${this@CharacterCommunication[it]}/100 (${label(it)})" })
        append(". Reflect it subtly in expression, gaze, and economy of gestures. Preserve the action and visual identity.")
        if (includeNotes && notes.isNotBlank()) append(" Additional style notes: $notes")
    }

    internal fun creationGreeting(type: String?, personalityMask: Int, appearance: List<String>, wasEdited: Boolean): String {
        val opening = when (type) {
            "animal" -> "Привет! Рад, что ты здесь."
            "creature" -> "Привет с моей стороны вселенной!"
            else -> "Привет! Давай знакомиться."
        }
        val character = creationPreview(type.orEmpty(), personalityMask, appearance, wasEdited)
        return "$opening $character"
    }

    internal fun creationPreview(type: String, personalityMask: Int, appearance: List<String>, wasEdited: Boolean): String {
        if (notes.isNotBlank()) return notes
        if (wasEdited) summary().takeIf(String::isNotBlank)?.let { return it }

        val personalityLines = creationPersonalityLines.filterIndexed { index, _ ->
            personalityMask and (1 shl index) != 0
        }
        val characterLine = personalityLines.joinToString(". ").ifBlank {
            when (type) {
                "person" -> "Говорю просто и по делу"
                "animal" -> "Чутко слушаю и отвечаю по-дружески"
                else -> "Люблю необычные вопросы и неожиданные ответы"
            }
        }
        return buildString {
            append(characterLine)
            append('.')
            if (appearance.isNotEmpty()) {
                append(' ')
                append(appearance.joinToString(" и ").replaceFirstChar { it.uppercase() })
                append('.')
            }
        }
    }

    companion object {
        private val creationPersonalityLines = listOf(
            "Общаюсь спокойно и без спешки",
            "Говорю прямо и люблю подколоть",
            "Задаю вопросы и докапываюсь до сути",
            "Общаюсь мягко и осторожно",
            "Люблю помечтать и пофантазировать",
            "Шучу и поднимаю настроение",
            "Иногда отвечаю загадками",
            "Говорю тихо и люблю разговоры по душам",
        )

        /** Derive untouched creation sliders from the selected personality. */
        internal fun fromPersonality(description: String, variationSeed: Int = description.hashCode()): CharacterCommunication {
            val text = description.lowercase().trim()
            if (text.isEmpty()) return CharacterCommunication()
            val influences = mutableListOf<IntArray>()
            fun add(vararg values: Int) { influences += values }
            if ("спокойн" in text || "уравновеш" in text || "calm" in text) add(0, 0, -1, -1, 0, 0)
            if ("дерзк" in text || "уверен" in text || "bold" in text) add(1, 0, 0, 1, 1, 0)
            if ("любопыт" in text || "исслед" in text || "curious" in text) add(-1, 1, 0, -1, 0, -1)
            if ("застенчив" in text || "деликат" in text || "shy" in text) add(1, -1, -1, -1, -1, 1)
            if ("мечтатель" in text || "воображ" in text || "dreamy" in text) add(-1, 0, 0, -1, -1, 1)
            if ("жизнерадост" in text || "энергич" in text || "joyful" in text) add(0, -1, 1, 0, 0, 1)
            if ("загадоч" in text || "непредсказ" in text || "mysterious" in text) add(1, 0, 0, 0, 0, -1)
            if ("меланхол" in text || "задумчив" in text || "melancholic" in text) add(-1, 0, -1, -1, -1, 0)
            if (influences.isEmpty()) return CharacterCommunication()

            val scores = IntArray(CommunicationTrait.entries.size) { axis -> influences.sumOf { it[axis] } }
            val derived = scores.mapIndexed { axis, score ->
                when {
                    score < 0 -> 0
                    score > 0 -> 100
                    influences.size > 1 && ((variationSeed ushr (axis * 3)) and 3) == 0 ->
                        if (((variationSeed ushr axis) and 1) == 0) 0 else 100
                    else -> 50
                }
            }
            return CharacterCommunication(levels = derived)
        }
    }
}
