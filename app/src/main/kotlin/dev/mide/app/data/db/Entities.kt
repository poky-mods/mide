package dev.mide.app.data.db

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(tableName = "projects")
data class ProjectEntity(
    @PrimaryKey val id: String,
    val name: String,
    val treeUri: String,
    val realPath: String?,
    val source: String, // SAF_FOLDER | GITHUB_CLONE | TERMUX_WORKSPACE
    val repoFullName: String?,
    val branch: String?,
    val lastSyncAt: Long = 0L,
    val createdAt: Long = System.currentTimeMillis(),
)

@Entity(tableName = "conversations")
data class ConversationEntity(
    @PrimaryKey val id: String,
    val projectId: String,
    val title: String,
    val updatedAt: Long = System.currentTimeMillis(),
)

@Entity(
    tableName = "chat_messages",
    indices = [Index("conversationId")],
)
data class ChatMessageEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val conversationId: String,
    val role: String, // user | assistant | tool | system
    val content: String,
    val toolName: String? = null,
    val toolArgs: String? = null,
    val toolResult: String? = null,
    val toolApproved: Boolean? = null,
    val toolCallsJson: String? = null,
    val toolCallId: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
)
