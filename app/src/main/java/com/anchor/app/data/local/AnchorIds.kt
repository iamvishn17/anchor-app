package com.anchor.app.data.local

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.UUID

object AnchorIds {
    private val namespace = UUID.fromString("3f9c2a10-7d4e-4b8a-9a61-5c2e8f0b7d13")
    fun installedAppRecordId(appId: String): String {
        val ns = ByteBuffer.allocate(16).order(ByteOrder.BIG_ENDIAN)
            .putLong(namespace.mostSignificantBits).putLong(namespace.leastSignificantBits).array()
        val hash = MessageDigest.getInstance("SHA-1").digest(ns + appId.toByteArray(Charsets.UTF_8))
        hash[6] = ((hash[6].toInt() and 0x0f) or 0x50).toByte()
        hash[8] = ((hash[8].toInt() and 0x3f) or 0x80).toByte()
        val bytes = ByteBuffer.wrap(hash.copyOfRange(0, 16)).order(ByteOrder.BIG_ENDIAN)
        return UUID(bytes.long, bytes.long).toString()
    }
}
