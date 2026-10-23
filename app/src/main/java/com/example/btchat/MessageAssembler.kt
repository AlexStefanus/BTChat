package com.example.btchat

class MessageAssembler {

    // CACHE ID PESAN UNTUK DETEKSI PAKET DUPLIKAT (SESUAI PROPOSAL BAB 3.2.1)
    private val processedMessageIds = object : LinkedHashMap<String, Boolean>(100, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Boolean>?): Boolean {
            return size > 100
        }
    }

    @Synchronized
    fun isDuplicateOrMark(messageId: String): Boolean {
        if (processedMessageIds.containsKey(messageId)) {
            return true
        }
        processedMessageIds[messageId] = true
        return false
    }

    @Synchronized
    fun markAsProcessed(messageId: String) {
        processedMessageIds[messageId] = true
    }

    @Synchronized
    fun isAlreadyProcessed(messageId: String): Boolean {
        return processedMessageIds.containsKey(messageId)
    }
}
