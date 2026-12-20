package app.siphondsp.amp

/**
 * Speaker roles as the amp's own app handles them: which roles can't sit beside each other, and the
 * crossover and input mix it gives an output when its role changes.
 */
object AmpRoles {
    /** Roles that cover others: FL MID/TW covers FL TW and FL MID, and so on (the amp app's tables). */
    private val covers: Map<Int, Set<Int>> = mapOf(
        4 to setOf(1, 2, 5), 5 to setOf(2, 3), 6 to setOf(1, 2, 3, 4, 5),
        10 to setOf(7, 8, 11), 11 to setOf(8, 9), 12 to setOf(7, 8, 9, 10, 11),
        15 to setOf(13, 14), 18 to setOf(16, 17), 21 to setOf(19, 20),
    )

    /** Two outputs can't have roles [a] and [b] at once: the same role, or one covering the other. */
    fun conflicts(a: Int, b: Int): Boolean =
        a > 0 && b > 0 && (a == b || covers[a]?.contains(b) == true || covers[b]?.contains(a) == true)

    /** Whether [output] may take [role] beside the other outputs' [roles]. Unused (0) always may. */
    fun allowed(roles: List<Int>, output: Int, role: Int): Boolean =
        roles.indices.none { it != output && conflicts(roles[it], role) }

    /** [out] with the crossover and input mix the amp's app sets for [role]. */
    fun withDefaults(out: AmpOutput, role: Int): AmpOutput {
        val (hp, lp) = crossover(role)
        return out.copy(
            hpFreq = hp.first, hpType = 0, hpSlope = hp.second,
            lpFreq = lp.first, lpType = 0, lpSlope = lp.second,
            mix = mix(role),
        )
    }

    /** (high pass Hz, slope), (low pass Hz, slope); slope 8 is off. */
    private fun crossover(role: Int): Pair<Pair<Int, Int>, Pair<Int, Int>> = when (role) {
        1, 7, 13, 16, 19 -> (4000 to 3) to (20000 to 8) // tweeters
        2, 8 -> (500 to 3) to (3500 to 3) // mids
        3, 9, 14, 17 -> (50 to 3) to (400 to 3) // woofers
        4, 10 -> (500 to 3) to (20000 to 8) // mid/tweeter
        5, 11, 20 -> (60 to 2) to (3000 to 1) // mid/woofer
        22, 23, 24 -> (20 to 8) to (80 to 3) // subs
        25, 26 -> (5000 to 3) to (6000 to 3) // surrounds
        else -> (80 to 3) to (20000 to 8) // full range, unused
    }

    /** The amp app's default input mix for [role]: left, right or both sides of every input pair. */
    private fun mix(role: Int): List<Int> = List(Dtx480e.MIXER_INPUTS) { i ->
        val input = i + 1
        when (role) {
            1, 2, 3, 4, 5, 6, 13, 14, 22, 25 -> if (input == 1 || (input >= 5 && input % 2 == 1)) 100 else 0
            7, 8, 9, 10, 11, 12, 16, 17, 23, 26 -> if (input == 2 || (input >= 6 && input % 2 == 0)) 100 else 0
            15 -> if (input >= 3 && input % 2 == 1) 100 else 0
            18 -> if (input >= 4 && input % 2 == 0) 100 else 0
            19, 20, 21, 24 -> if (input == 3 || input == 4) 0 else 50
            else -> 0
        }
    }
}
