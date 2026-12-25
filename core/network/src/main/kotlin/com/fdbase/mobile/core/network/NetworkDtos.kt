package com.fdbase.mobile.core.network

import com.fdbase.mobile.core.model.ApprovalItem
import com.fdbase.mobile.core.model.ApprovalStatus
import com.fdbase.mobile.core.model.ChatMessage
import com.fdbase.mobile.core.model.ConversationSummary
import com.fdbase.mobile.core.model.OrgSummary
import com.fdbase.mobile.core.model.PairCodeRedeemResult
import com.fdbase.mobile.core.model.UserProfile
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient

/**
 * Identifies a remote FDBase server instance for authenticated requests.
 */
data class ServerEndpoint(
    val serverId: String,
    val baseUrl: String,
)

/**
 * ETag-aware HTTP response envelope supporting `If-None-Match` / `304 Not Modified`.
 */
data class CachedResponse<T>(
    val value: T?,
    val etag: String?,
    val notModified: Boolean,
)

@Serializable
data class ServerHealthResponse(
    val status: String = "ok",
    val service: String? = null,
    val version: String? = null,
    val timestamp: String? = null,
)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class LoginRequest(
    val username: String,
    val password: String,
    @EncodeDefault
    @SerialName("client_type")
    val clientType: String = "mobile",
    @SerialName("device_name")
    val deviceName: String? = null,
    @EncodeDefault
    @SerialName("issue_desktop_token")
    val issueDesktopToken: Boolean = true,
) {
    override fun toString(): String =
        "LoginRequest(username=$username, password=[REDACTED], clientType=$clientType)"
}

@Serializable
data class LoginResponse(
    @SerialName("session_id")
    val sessionId: String? = null,
    @SerialName("expires_at")
    val expiresAt: String? = null,
    @SerialName("desktop_token")
    val desktopToken: String? = null,
    @SerialName("desktop_token_id")
    val desktopTokenId: String? = null,
    @SerialName("desktop_token_expires_at")
    val desktopTokenExpiresAt: String? = null,
    @SerialName("desktop_token_scopes")
    val desktopTokenScopes: List<String> = emptyList(),
    val user: UserProfile? = null,
    val org: OrgSummary? = null,
    @Transient
    val sessionCookie: String? = null,
) {
    override fun toString(): String =
        "LoginResponse(sessionId=${if (sessionId == null) "null" else "[REDACTED]"}, " +
            "desktopToken=${if (desktopToken == null) "null" else "[REDACTED]"}, " +
            "sessionCookie=${if (sessionCookie == null) "null" else "[REDACTED]"}, " +
            "user=${user?.username}, org=${org?.name})"
}

@Serializable
data class ActiveAuthSession(
    val id: String,
    @SerialName("device_name")
    val deviceName: String? = null,
    @SerialName("client_type")
    val clientType: String? = null,
    @SerialName("ip_address")
    val ipAddress: String? = null,
    @SerialName("user_agent")
    val userAgent: String? = null,
    @SerialName("created_at")
    val createdAt: String? = null,
    @SerialName("last_seen_at")
    val lastSeenAt: String? = null,
    @SerialName("expires_at")
    val expiresAt: String? = null,
    @SerialName("is_current")
    val isCurrent: Boolean = false,
)

@Serializable
data class PairCodePreviewRequest(
    val code: String,
) {
    override fun toString(): String = "PairCodePreviewRequest(code=[REDACTED])"
}

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class PairCodeRedeemRequest(
    val code: String,
    @SerialName("device_id")
    val deviceId: String,
    @SerialName("device_name")
    val deviceName: String,
    @EncodeDefault
    @SerialName("enroll_node")
    val enrollNode: Boolean = false,
) {
    override fun toString(): String =
        "PairCodeRedeemRequest(code=[REDACTED], deviceId=$deviceId, deviceName=$deviceName, enrollNode=$enrollNode)"
}

data class PairCodeRedeemResponse(
    val result: PairCodeRedeemResult,
    val sessionCookie: String? = null,
) {
    override fun toString(): String =
        "PairCodeRedeemResponse(result=$result, sessionCookie=${if (sessionCookie == null) "null" else "[REDACTED]"})"
}

@Serializable
data class DesktopExchangeRequest(
    val code: String,
    @SerialName("code_verifier")
    val codeVerifier: String,
    @SerialName("device_name")
    val deviceName: String? = null,
) {
    override fun toString(): String =
        "DesktopExchangeRequest(code=[REDACTED], codeVerifier=[REDACTED], deviceName=$deviceName)"
}

@Serializable
data class SpaceFileContent(
    val path: String = "",
    val name: String? = null,
    val content: String = "",
    @SerialName("mime_type")
    val mimeType: String? = null,
    @SerialName("size_bytes")
    val sizeBytes: Long = 0L,
    val etag: String? = null,
    @SerialName("updated_at")
    val updatedAt: String? = null,
)

@Serializable
data class CreateConversationRequest(
    val title: String? = null,
    @SerialName("space_slug")
    val spaceSlug: String? = null,
    val kind: String? = null,
    val mode: String? = null,
)

@Serializable
data class ConversationUnreadItem(
    @SerialName("conversation_id")
    val conversationId: String,
    @SerialName("unread_count")
    val unreadCount: Int = 0,
    @SerialName("unread_mentions_count")
    val unreadMentionsCount: Int = 0,
)

@Serializable
data class ConversationUnreadSummary(
    @SerialName("total_unread")
    val totalUnread: Int = 0,
    @SerialName("total_unread_mentions")
    val totalUnreadMentions: Int = 0,
    val items: List<ConversationUnreadItem> = emptyList(),
)

@Serializable
data class SendMessageRequest(
    val content: String,
    val message: String? = null,
    val mentions: List<String> = emptyList(),
    @SerialName("model_alias")
    val modelAlias: String? = null,
    val mode: String? = null,
)

@Serializable
data class AgentRunSummary(
    val id: String,
    val status: String = "running",
    @SerialName("started_at")
    val startedAt: String? = null,
)

@Serializable
data class SendMessageResult(
    val conversation: ConversationSummary? = null,
    val run: AgentRunSummary? = null,
    @SerialName("user_message")
    val userMessage: ChatMessage? = null,
    @SerialName("last_seq")
    val lastSeq: Long? = null,
)

@Serializable
data class MarkReadRequest(
    @SerialName("last_read_seq")
    val lastReadSeq: Long? = null,
    val seq: Long? = null,
)

@Serializable
data class ApprovalCountSummary(
    val count: Int = 0,
    val pending: Int = 0,
    val approved: Int = 0,
    val rejected: Int = 0,
    val cancelled: Int = 0,
    val expired: Int = 0,
    val total: Int = 0,
)

@Serializable
data class DecideApprovalResponse(
    val id: String? = null,
    val status: ApprovalStatus? = null,
    val approval: ApprovalItem? = null,
)
