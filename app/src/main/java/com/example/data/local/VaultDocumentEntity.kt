package com.example.data.local

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "vault_documents")
data class VaultDocumentEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val title: String,
    val encryptedFilePath: String,
    val encryptedThumbPath: String = "",
    val originalFileSizeBytes: Long = 0,
    val pageCount: Int = 0,
    val folderCategory: String = "Vault",
    val author: String = "",
    val subject: String = "",
    val keywords: String = "",
    val addedTimestamp: Long = System.currentTimeMillis(),
    val lastAccessedTimestamp: Long = System.currentTimeMillis()
)
