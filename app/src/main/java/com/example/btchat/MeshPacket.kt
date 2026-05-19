package com.example.btchat

import org.json.JSONObject
import java.util.UUID

// MESH PACKET DATA CLASS
data class MeshPacket(
    val messageId: String = UUID.randomUUID().toString(),
    val originId: String,
    val targetId: String,
    var ttl: Int,
    val payload: String
) {
    // SERIALIZATION SECTION
    fun toByteArray(): ByteArray {
        val jsonObject = JSONObject()
        jsonObject.put("messageId", messageId)
        jsonObject.put("originId", originId)
        jsonObject.put("targetId", targetId)
        jsonObject.put("ttl", ttl)
        jsonObject.put("payload", payload)

        return jsonObject.toString().toByteArray(Charsets.UTF_8)
    }

    // DESERIALIZATION SECTION
    companion object {
        fun fromByteArray(data: ByteArray): MeshPacket? {
            return try {
                val jsonString = String(data, Charsets.UTF_8)
                val jsonObject = JSONObject(jsonString)

                MeshPacket(
                    messageId = jsonObject.getString("messageId"),
                    originId = jsonObject.getString("originId"),
                    targetId = jsonObject.getString("targetId"),
                    ttl = jsonObject.getInt("ttl"),
                    payload = jsonObject.getString("payload")
                )
            } catch (e: Exception) {
                null
            }
        }
    }
}