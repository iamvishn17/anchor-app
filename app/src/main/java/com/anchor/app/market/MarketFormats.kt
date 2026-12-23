package com.anchor.app.market

import java.math.BigInteger
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject

/** Every number in a version, without the zeros at its end: 1.2 equals 1.2.0 and 1.10 is newer than 1.9. */
internal fun compareVersions(left: String, right: String): Int {
    fun key(text: String) = Regex("\\d+").findAll(text).map { BigInteger(it.value) }.toList().dropLastWhile { it.signum() == 0 }
    val a = key(left)
    val b = key(right)
    for (index in 0 until maxOf(a.size, b.size)) {
        val order = a.getOrElse(index) { BigInteger.ZERO }.compareTo(b.getOrElse(index) { BigInteger.ZERO })
        if (order != 0) return order
    }
    return 0
}

/** The fingerprint of a package's contents. Windows builds exactly the same one. */
internal fun contentHash(manifest: JSONObject): String {
    val copy = JSONObject(manifest.toString())
    copy.remove("signature")
    val files = manifest.optJSONArray("files") ?: JSONArray()
    val pairs = (0 until files.length()).map { files.getJSONObject(it) }
        .map { it.getString("path") to it.getString("sha256") }.sortedWith(compareBy({ it.first }, { it.second }))
    copy.put("files", JSONArray().apply { pairs.forEach { put(JSONArray().put(it.first).put(it.second)) } })
    val text = StringBuilder().also { canonical(copy, it) }.toString()
    return MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
}

private fun canonical(value: Any?, out: StringBuilder) {
    when (value) {
        null, JSONObject.NULL -> out.append("null")
        is JSONObject -> {
            out.append('{')
            value.keys().asSequence().sorted().forEachIndexed { index, key ->
                if (index > 0) out.append(',')
                text(key, out); out.append(':'); canonical(value.get(key), out)
            }
            out.append('}')
        }
        is JSONArray -> {
            out.append('[')
            for (index in 0 until value.length()) { if (index > 0) out.append(','); canonical(value.get(index), out) }
            out.append(']')
        }
        is String -> text(value, out)
        else -> out.append(value.toString())
    }
}

private fun text(value: String, out: StringBuilder) {
    out.append('"')
    for (char in value) when (char) {
        '"' -> out.append("\\\""); '\\' -> out.append("\\\\")
        '\n' -> out.append("\\n"); '\r' -> out.append("\\r"); '\t' -> out.append("\\t")
        '\b' -> out.append("\\b"); '\u000c' -> out.append("\\f")
        else -> if (char in ' '..'~') out.append(char) else out.append("\\u").append("%04x".format(char.code))
    }
    out.append('"')
}
