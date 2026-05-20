package com.example.btchat

class MessageAssembler {

    // STATE VARIABLES
    private val messageBuffer = mutableMapOf<String, MutableMap<Int, String>>()
    private val processedMessageIds = object : LinkedHashMap<String, Boolean>(100, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Boolean>?): Boolean {
            return size > 100
        }
    }

    // ASSEMBLY LOGIC
    fun processIncomingChunk(packet: MeshPacket): String? {
        if (processedMessageIds.containsKey(packet.messageId)) return null

        if (packet.totalChunks <= 1) {
            processedMessageIds[packet.messageId] = true
            return packet.payload
        }

        val chunks = messageBuffer.getOrPut(packet.messageId) { mutableMapOf() }
        chunks[packet.chunkIndex] = packet.payload

        if (chunks.size == packet.totalChunks) {
            val fullMessage = buildString {
                for (i in 0 until packet.totalChunks) {
                    append(chunks[i] ?: "")
                }
            }
            messageBuffer.remove(packet.messageId)
            processedMessageIds[packet.messageId] = true
            return fullMessage
        }

        return null
    }

    fun isAlreadyProcessed(messageId: String): Boolean {
        return processedMessageIds.containsKey(messageId)
    }
}