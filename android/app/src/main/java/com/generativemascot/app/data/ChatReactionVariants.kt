package com.generativemascot.app.data

internal val baseChatReactionActions = listOf("idle", "thinking", "curious", "sad", "angry") +
    chatEmotionPrompts.keys + "typing_reaction"

// Keep the original action ID as take 1 so existing clips and pending jobs still resolve.
internal val chatReactionVariantGoals = mapOf(
    "idle" to listOf(
        "Take one quiet breath, glance briefly toward a nearby detail, and let the shoulders soften as the gaze returns.",
        "Gently shift weight to the other side, make one unhurried blink, and drift back to the original breathing cycle.",
    ),
    "thinking" to listOf(
        "Dip the eyes to the message, pause in concentration, then make one small nod as the meaning clicks.",
        "Glance down at the message, tilt the head slightly to consider it, then straighten and return the gaze.",
    ),
    "curious" to listOf(
        "Lead with widened eyes and lean a little closer, then draw back to the reference pose.",
        "Briefly glance to one side as if checking a detail, raise the brows, and return with a small inquisitive nod.",
    ),
    "sad" to listOf(
        "Drop the shoulders on a slow breath, look down for a beat, then lift the eyes before straightening.",
        "Hold the viewer's gaze with a subdued expression, tilt the head slightly down and aside, then recover slowly.",
    ),
    "angry" to listOf(
        "Lean forward sharply with a harder glare and a brief emphatic gesture using an already visible free limb. Recover without approaching the camera.",
        "Pull back with visible irritation, turn the head slightly aside, then snap the eyes back to the viewer and deliberately release the tension.",
    ),
    "chat_happy" to listOf(
        "Brighten visibly and tilt the head with a broad smile, then settle.",
        "Give two light shoulder or torso beats and a warm smile, then return to neutral.",
    ),
    "excited" to listOf(
        "Lean in, open the eyes wide and make one quick celebratory gesture with the available limbs.",
        "Rock back on an excited breath, then give one buoyant forward bounce with a delighted expression before settling.",
    ),
    "laughing" to listOf(
        "Break into a warm laugh, tip the head back slightly and let the shoulders bounce twice.",
        "Lean forward with an amused squint and a short silent belly laugh, then straighten as the smile fades.",
    ),
    "shy" to listOf(
        "Draw the shoulders in, smile briefly and glance sideways before meeting the viewer's eyes again.",
        "Start with a surprised blink, lower the gaze with a bashful smile and ease into a small appreciative nod.",
    ),
    "proud" to listOf(
        "Settle into a confidently open posture and deliver one short approving nod with a quiet smile.",
        "Lift the chest gently, glance sideways with a satisfied half-smile, then look back and relax.",
    ),
    "affection" to listOf(
        "Lean in gently with a slight head tilt, a fond look and one slow blink before returning.",
        "Soften the eyes, draw an available free limb toward the chest when possible, and give one tender nod.",
    ),
    "surprised" to listOf(
        "Pull the head briefly back with widened eyes, hold that startled beat, then recover.",
        "Freeze for an instant in recognition, lift the brows and open an available free limb slightly before settling.",
    ),
    "confused" to listOf(
        "Look briefly to either side as if looking for context, then return with a puzzled squint.",
        "Lean forward and lift an available free limb slightly as if asking a question, then ease back.",
    ),
    "skeptical" to listOf(
        "Turn the head a few degrees aside and give the viewer a measured sideways look before recentering.",
        "Lean back slightly, narrow the eyes, and give a small doubtful head tilt before relaxing.",
    ),
    "offended" to listOf(
        "Turn the gaze and shoulders partly away with a guarded expression, then look back before the body recovers.",
        "Hold the viewer's gaze for a hurt beat, draw the posture inward slightly and return with a controlled breath.",
    ),
    "annoyed" to listOf(
        "Give one brief impatient head shake, then hold a level look and soften.",
        "Let the shoulders tense on a short exhale and turn the gaze aside, then release the tension.",
    ),
    "worried" to listOf(
        "Widen the eyes and shift weight back, briefly drawing one available free limb toward the chest before returning.",
        "Lean in with a tense gaze and one tentative outward gesture using an available free limb, then look aside briefly and recover.",
    ),
    "encouraging" to listOf(
        "Lean toward the viewer and make one small inviting gesture with an available free limb, with a warm steady gaze.",
        "Straighten with a confident smile and give two soft reassuring nods, then relax.",
    ),
    "bored" to listOf(
        "Let the shoulders slump on a slow exhale, drift into a sideways gaze and lift the attention back.",
        "Make one slow blink and a small impatient weight shift while staying in place, then settle.",
    ),
    "sleepy" to listOf(
        "Blink slowly twice and let the head drift a little to one side, then straighten gently.",
        "Let the head nod forward once as if dozing, catch it smoothly and return to the original gaze.",
    ),
    "typing_reaction" to listOf(
        "Quickly notice the near foreground with the eyes, lean slightly toward it as if reading, then ease back.",
        "Glance down at the typing, give one tiny acknowledgment nod with the face clear, then return the eyes to the viewer.",
    ),
)

internal val chatReactionVariantActions = chatReactionVariantGoals.flatMap { (action, goals) ->
    goals.indices.map { index -> "${action}_${index + 2}" }
}.toSet()

internal val chatReactionActions = baseChatReactionActions + chatReactionVariantActions

internal fun chatReactionBase(action: String): String =
    if (action in chatReactionVariantActions) action.substringBeforeLast('_') else action

internal fun chatReactionVariantGoal(action: String): String? =
    if (action in chatReactionVariantActions) {
        chatReactionVariantGoals.getValue(chatReactionBase(action))[action.last().digitToInt() - 2]
    } else null
