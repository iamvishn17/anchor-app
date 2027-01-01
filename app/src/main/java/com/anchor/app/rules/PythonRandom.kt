package com.anchor.app.rules

import java.security.MessageDigest

/**
 * Python's random.Random(text), as far as Tasks needs it. The PC chooses a habit's random days with it,
 * so the phone has to get the same numbers. Do not replace it with kotlin.random.
 */
internal class PythonRandom(text: String) {
    private val mt = IntArray(624)
    private var index = 624

    init {
        val raw = text.toByteArray(Charsets.UTF_8)
        // Python seeds with the text followed by its SHA-512, read as one large number. Words go in lowest first.
        val all = (raw + MessageDigest.getInstance("SHA-512").digest(raw)).dropWhile { it == 0.toByte() }.toByteArray()
        val key = IntArray((all.size + 3) / 4) { word ->
            var value = 0
            for (i in 0..3) {
                val at = all.size - 1 - (word * 4 + i)
                if (at >= 0) value = value or ((all[at].toInt() and 0xff) shl (8 * i))
            }
            value
        }
        seed(key)
    }

    private fun seed(key: IntArray) {
        mt[0] = 19650218
        for (i in 1 until 624) mt[i] = 1812433253 * (mt[i - 1] xor (mt[i - 1] ushr 30)) + i
        var i = 1
        var j = 0
        repeat(maxOf(624, key.size)) {
            mt[i] = (mt[i] xor ((mt[i - 1] xor (mt[i - 1] ushr 30)) * 1664525)) + key[j] + j
            i++; j++
            if (i >= 624) { mt[0] = mt[623]; i = 1 }
            if (j >= key.size) j = 0
        }
        repeat(623) {
            mt[i] = (mt[i] xor ((mt[i - 1] xor (mt[i - 1] ushr 30)) * 1566083941)) - i
            i++
            if (i >= 624) { mt[0] = mt[623]; i = 1 }
        }
        mt[0] = Int.MIN_VALUE
    }

    private fun next(): Int {
        if (index >= 624) {
            for (k in 0 until 624) {
                val y = (mt[k] and Int.MIN_VALUE) or (mt[(k + 1) % 624] and Int.MAX_VALUE)
                mt[k] = mt[(k + 397) % 624] xor (y ushr 1) xor (if (y and 1 != 0) 0x9908b0df.toInt() else 0)
            }
            index = 0
        }
        var y = mt[index++]
        y = y xor (y ushr 11)
        y = y xor ((y shl 7) and 0x9d2c5680.toInt())
        y = y xor ((y shl 15) and 0xefc60000.toInt())
        return y xor (y ushr 18)
    }

    /** A number from 0 until n, for small n. */
    private fun below(n: Int): Int {
        val bits = 32 - Integer.numberOfLeadingZeros(n)
        while (true) { val r = next() ushr (32 - bits); if (r < n) return r }
    }

    /** random.sample(range(size), count) for size up to 21, which covers a week. */
    fun sample(size: Int, count: Int): List<Int> {
        val pool = IntArray(size) { it }
        return List(count) { i -> val j = below(size - i); val picked = pool[j]; pool[j] = pool[size - i - 1]; picked }
    }
}

/** The random days of one week of a habit: positions 0 to 6 from the first day of that week. */
internal fun randomDays(habitId: String, week: Int, count: Int): List<Int> {
    val dice = PythonRandom("$habitId:$week")
    var best = emptyList<Int>()
    var fewest = 99
    repeat(12) {
        val days = dice.sample(7, count).sorted()
        val pairs = days.zipWithNext().count { (a, b) -> b - a == 1 }
        if (pairs < fewest) { best = days; fewest = pairs }
    }
    return best
}
