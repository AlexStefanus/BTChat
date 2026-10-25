package com.example.btchat.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

// DAO INTERFACE SECTION
@Dao
interface MessageDao {

    // INSERT OPERATIONS SECTION
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertMessage(message: MessageEntity)

    // QUERY OPERATIONS SECTION
    @Query("SELECT * FROM messages ORDER BY timestamp ASC")
    fun getAllMessages(): Flow<List<MessageEntity>>

    @Query("SELECT * FROM messages WHERE targetId = :targetId OR senderId = :targetId OR targetId = 'BROADCAST' ORDER BY timestamp ASC")
    fun getMessagesForConversation(targetId: String): Flow<List<MessageEntity>>

    @Query("SELECT * FROM messages WHERE targetId IN (:ids) OR senderId IN (:ids) OR targetId = 'BROADCAST' ORDER BY timestamp ASC")
    fun getMessagesForConversation(ids: List<String>): Flow<List<MessageEntity>>

    @Query("SELECT * FROM messages WHERE messageId = :messageId LIMIT 1")
    suspend fun getMessageById(messageId: String): MessageEntity?

    @Query("UPDATE messages SET latency = :latency WHERE messageId = :messageId")
    suspend fun updateMessageLatency(messageId: String, latency: Long)

    // DELETE OPERATIONS SECTION
    @Query("DELETE FROM messages WHERE targetId IN (:ids) OR senderId IN (:ids)")
    suspend fun deleteConversation(ids: List<String>)

    @Query("DELETE FROM messages")
    suspend fun clearAllMessages()

    // MIGRATION OPERATIONS SECTION (Mencegah pesan tertinggal di MAC acak)
    @Query("UPDATE messages SET targetId = :nodeId WHERE targetId = :macAddress")
    suspend fun migrateMacTargetToNodeId(macAddress: String, nodeId: String)

    @Query("UPDATE messages SET senderId = :nodeId WHERE senderId = :macAddress")
    suspend fun migrateMacSenderToNodeId(macAddress: String, nodeId: String)
}
