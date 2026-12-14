package com.generativemascot.app.ui

import com.generativemascot.app.data.HeroLocalStore
import com.generativemascot.app.data.chatReactionBase

// Ordered by specificity. A request for help takes precedence over a greeting or a joke.
private fun cue(pattern: String, vararg actions: String) =
    Regex("""(?iu)(?<![\p{L}\p{N}_])(?:$pattern)(?![\p{L}\p{N}_])""") to actions.toList()

private val quotedSpeech = Regex("""«[^»]*»|„[^“]*“|"[^"]*"|“[^”]*”""")
private val negatedCue = Regex("""(?iu)(?<![\p{L}\p{N}_])не\s+(?:очень\s+)?(?:смешно|страшно|грустно|люблю тебя|хочу спать|скучно|боюсь|плохо|тяжело|злюсь|устал[а]?|переживаю)(?![\p{L}\p{N}_])""")

private val messageReactions = listOf(
    cue("мне страшно|мне плохо|мне тяжело|боюсь|тревожно|паника|я переживаю|одиноко", "worried", "encouraging", "sad"),
    cue("мне грустно|грустно|печально|я расстроен[а]?|у меня горе|я потерял[а]? друга", "sad", "worried", "encouraging"),
    cue("поддержи меня|у меня не получается|я не справлюсь|хочу сдаться|не сдаюсь|пожелай удачи", "encouraging", "worried"),
    cue("злюсь|раздраж[её]н[а]?|бесит|возмущ[её]н[а]?|устал[а]?", "worried", "encouraging", "sad"),
    cue("извини|прости|извиняюсь|миримся", "affection", "chat_happy"),
    cue("я тебя ненавижу|ты идиот|ты тупой|разозлись|покажи злость", "angry", "annoyed", "offended"),
    cue("ты бесполезн[а]?|ты меня разочаровал[а]?|обидься", "offended", "sad"),
    cue("отстань|достал[а]? ты|ты меня достал[а]?|покажи раздражение", "annoyed", "offended"),
    cue("спокойной ночи|сладких снов|пора спать|я засыпаю|хочу спать|зеваю", "sleepy"),
    cue("мне скучно|скукота|одно и то же|давай сменим тему", "bored", "curious"),
    cue("сомневаюсь|звучит подозрительно|слишком хорошо,? чтобы быть правдой|не верю|это точно правда", "skeptical", "curious"),
    cue("я запутал(?:ся|ась)|ничего не понял[а]?|что ты имеешь в виду|не понимаю", "confused", "curious"),
    cue("вот это поворот|ничего себе|прикинь|не поверишь|неожиданно", "surprised", "curious"),
    cue("у меня получилось|я справил(?:ся|ась)|я сдал[а]? экзамен|я смог(?:ла)?", "proud", "excited", "chat_happy", "joyful"),
    cue("мы победили|отличные новости|ура|я выиграл[а]?|меня повысили", "excited", "proud", "chat_happy", "joyful"),
    cue("люблю тебя|я тебя люблю|обнимаю|скучаю по тебе", "affection", "chat_happy", "tender"),
    cue("ты (?:такой |такая )?(?:милый|милая|красивый|красивая|очаровательный|очаровательная)|ты прелесть", "shy", "chat_happy"),
    cue("ха[- ]ха|а?ха(?:ха)+|смешно|уморительно|рассмешил[а]?|лол|😂|🤣", "laughing", "chat_happy", "joyful"),
    cue("спасибо|благодарю|классно|здорово|отлично|супер|молодец", "chat_happy", "affection", "joyful", "tender"),
    cue("танцуй|потанцуй|станцуй", "dancing", "joyful"),
    cue("привет|здравствуй|здравствуйте|доброе утро|добрый день|добрый вечер", "greeting", "chat_happy", "joyful"),
)

internal fun contextualChatReaction(text: String, previous: List<String>, available: Set<String>): String? {
    val message = text.replace(quotedSpeech, " ").replace(negatedCue, " ").trim()
    val match = messageReactions.firstOrNull { (pattern, _) -> pattern.containsMatchIn(message) }
    if (match != null) return match.second.firstOrNull(available::contains)
    if (question.containsMatchIn(message)) return null
    if (message.length >= 4 && previous.size >= 2 && previous.takeLast(2).all { it.trim().equals(message, true) }) {
        return "bored".takeIf(available::contains)
    }
    return null
}

private val question = Regex("""(?iu)(почему|как мне|объясни|расскажи|помоги|что думаешь|можешь ли|подскажи|\?)""")
private val sleepRequest = Regex("""(?iu)(?<![\p{L}\p{N}_])(спи|засыпай|поспи|сон)(?![\p{L}\p{N}_])""")

/** Fill a missing model reaction only when a matching clip is already saved. */
internal fun savedMessageReaction(text: String, hasImage: Boolean, available: Set<String>): String? {
    contextualChatReaction(text, emptyList(), available)?.let { return it }
    val candidates = when {
        hasImage -> listOf("curious", "surprised")
        question.containsMatchIn(text) -> listOf("curious", "confused")
        else -> emptyList()
    }
    return candidates.firstOrNull(available::contains)
}

/** Pick an already-generated reaction from the user's message, without a model call. */
internal fun chatAnimationForMessage(text: String, hasImage: Boolean, available: Set<String>): String {
    val saved = available.map(HeroLocalStore::normalizeVideoAction).toSet()
    val sleep = if (!hasImage && sleepRequest.containsMatchIn(text)) {
        listOf("sleeping", "resting").firstOrNull(saved::contains)
    } else null
    return sleep ?: savedMessageReaction(text, hasImage, saved)
        ?: listOf("thinking", "watching", "idle").firstOrNull(saved::contains)
        ?: resolveAvailableHomeAction("thinking", saved)
}

/** Each event advances its own action through the clips actually saved for this hero. */
internal class ChatReactionRotation {
    private val lastPlayed = mutableMapOf<String, String>()

    fun next(action: String, available: Set<String>): String? {
        val variants = available.filter { chatReactionBase(it) == action }.sorted()
        if (variants.isEmpty()) return null
        val index = (variants.indexOf(lastPlayed[action]) + 1) % variants.size
        return variants[index].also { lastPlayed[action] = it }
    }
}
