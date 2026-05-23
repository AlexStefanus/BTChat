package com.example.btchat.data

import androidx.room.Entity
import androidx.room.PrimaryKey

// ENTITY SECTION
@Entity(tableName = "contacts")
data class ContactEntity(
    @PrimaryKey val nodeId: String,
    val displayName: String
)