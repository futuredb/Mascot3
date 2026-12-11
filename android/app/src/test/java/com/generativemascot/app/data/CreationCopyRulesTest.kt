package com.generativemascot.app.data

import java.security.MessageDigest
import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

class CreationCopyRulesTest {
    @Test fun matchesLabForEveryPresetAndEveryManner() {
        val expected = listOf(
            "3cf15db1b4cff0275c52f60e0f3e38482ef8c9cad6a0510fd5f8d9f8a622b776",
            "e72d8956fe6890fbd21bebf49661ee2ab9665156d92604384c0d237fca62e611",
            "96f29f29c4222cc30ddc43f00c20a0710d86a43b925d6158702a508f1a632522",
            "2fd9d75188c430aa311596bef69dc4a442cc67c50baad6b81702ece82cab3322",
            "369aaed8a74a6f0d06e9a3cab6131b86dd3ee8193744629b7495a6dfa065f85d",
            "2074cb33fdcc42d44d8e76a04b3fb1bc77c843f2250c87fe0d065b1a397958e9",
            "16a92ae7b76aa8725f888bacd3224f681e4b2192a1ce7bada0029a3e6f879ed3",
            "4b718d2742b29d6e56a09d87569303765fdd7814fc6c8803b6539ef9da709e1b",
            "1c702acad45a6fa1dd3f78b7163b964ef000497832ce960524728b4eee22dd15",
            "e4015a7657feeba9784bc270594e460c7bcde4b19b24190ff79b30e6b7d260f3",
            "6d09d77d945d2349766bbd52730a6c69fce649228c688ea3773ccd96b0fd0d5f",
            "48f4452eab06b4543a3ac3f786ec19bcfbf65e1d16061707276a0f3473fb6ee2",
            "ac33b142fb2dc18e666ea9cae67a55301de6692f9e603695a4d82623329a2366",
            "546e6407bde5369e0ab8f7041cdad6ad0b7a926990d1670682f965082724f361",
            "cc96a895e049649364d8d7b4517a6d36daa989328dfa117273a3d04fbd983598",
            "db3905bef540d793e7acc979250b9715e14d165a2d6904dc009ac3d6cf96433a",
            "f9d2438e59e0e68e29902f2414b2612f755b51d29365485ac108064305311916",
            "773b32ca35b2861925217130753c98192fb535ba36cfe678bec2a279af5ef01f",
            "4cb1dff7f887235d8d23fcaf978ed11bb7db8fd8d89652f69eda42fee2927274",
            "740746d13122439c7add9679a0cea2f64d93bed8e9479f836b26ad676b7a02aa",
            "76374ea361a2884d261b0486ba2e5757701f9a625c825a967c68e82bf3acb939",
            "93889f4adf98a10764f319271a05a3586798109a6639f177aca87c48bb3143d9",
            "553d508313eb4361c787f41bd85fd2cfb2f06da9aab13b2ecfde53ed8b90e662",
            "83e66d767e2517550d5e37e1389edba262f7fdbd74aa2ee7601ea64ec9c66d62",
            "ec5b27625474dd2b453b0453096e3303db5a30459912c75fa2604876f82fbaab",
        )
        val profiles = (1..22).map { listOf(it) to emptyList<Int>() } +
            listOf(0, 50, 100).map { manner -> emptyList<Int>() to (List(6) { -1 } + manner) }
        val actual = profiles.map { (ids, overrides) ->
            hash(CreationCopyRules.prompt(ids, CreationCopyRules.derive(ids, overrides, Random(0))))
        }
        assertEquals(expected, actual)
    }

    @Test fun combinesConflictsAndKeepsManualOverrides() {
        val extremes = (0..60).map { seed ->
            CreationCopyRules.derive(listOf(1, 2), listOf(-1, -1, 100, -1), Random(seed))
        }
        assertEquals(setOf(0, 100), extremes.map { it[3] }.toSet())
        assertTrue(extremes.all { it[2] == 100 && it[6] == 50 })
    }

    @Test fun validatesMeaningLengthAndRoughWords() {
        assertNull(CreationCopyRules.validateAndLimit("Я люблю рассматривать звёзды.", 50))
        assertNotNull(CreationCopyRules.validateAndLimit("Я люблю рассматривать звёзды.", 100))
        val long = "Под тебя я всё перенастроил. " + "Сегодня бродим по свету. ".repeat(4)
        val fitted = requireNotNull(CreationCopyRules.validateAndLimit(long, 50))
        assertTrue(fitted.length <= 90 && fitted.endsWith("…"))
        assertTrue(CreationCopyRules.containsRoughWords("Вот блин!"))
        assertFalse(CreationCopyRules.containsRoughWords("Добавил блинчики."))
    }

    private fun hash(text: String): String = MessageDigest.getInstance("SHA-256")
        .digest(text.toByteArray()).joinToString("") { "%02x".format(it) }
}
