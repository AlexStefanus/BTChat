package com.example.btchat.data

import androidx.room.Entity
import androidx.room.PrimaryKey

// DATA ENTITY SECTION
@Entity(tableName = "messages")
data class MessageEntity(
    @PrimaryKey val messageId: String,
    val senderId: String,
    val targetId: String,
    val isFromMe: Boolean,
    val payload: String,
    val timestamp: Long,
    val sentTimestamp: Long = 0L,
    val latency: Long = 0L,
    val initialTtl: Int = 3,
    val finalTtl: Int = 3
)
