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
    val latency: Long = 0L
)
