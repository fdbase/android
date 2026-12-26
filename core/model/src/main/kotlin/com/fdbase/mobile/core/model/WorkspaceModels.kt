package com.fdbase.mobile.core.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class SpaceSummary(
    val id: String,
    val slug: String,
    val name: String,
    val description: String? = null,
    val icon: String? = null,
    val role: String? = null,
    @SerialName("file_count")
    val fileCount: Int = 0,
    @SerialName("updated_at")
    val updatedAt: String? = null,
)

@Serializable
enum class FileTreeNodeKind {
    @SerialName("file")
    FILE,

    @SerialName("directory")
    DIRECTORY,
}

@Serializable
data class FileTreeNode(
    val path: String,
    val name: String,
    val kind: FileTreeNodeKind = FileTreeNodeKind.FILE,
    @SerialName("size_bytes")
    val sizeBytes: Long = 0L,
    @SerialName("mime_type")
    val mimeType: String? = null,
    @SerialName("updated_at")
    val updatedAt: String? = null,
    val children: List<FileTreeNode> = emptyList(),
)

@Serializable
data class SearchHit(
    val id: String,
    @SerialName("space_slug")
    val spaceSlug: String,
    val path: String? = null,
    val title: String,
    val snippet: String = "",
    @SerialName("resource_uri")
    val resourceUri: String? = null,
    val score: Double = 0.0,
    @SerialName("updated_at")
    val updatedAt: String? = null,
)

@Serializable
data class ConversationSummary(
    val id: String,
    val title: String,
    @SerialName("space_slug")
    val spaceSlug: String? = null,
    @SerialName("last_message_preview")
    val lastMessagePreview: String? = null,
    @SerialName("unread_count")
    val unreadCount: Int = 0,
    @SerialName("updated_at")
    val updatedAt: String? = null,
    @SerialName("is_pinned")
    val isPinned: Boolean = false,
)

@Serializable
enum class ChatMessageRole {
    @SerialName("user")
    USER,

    @SerialName("assistant")
    ASSISTANT,

    @SerialName("system")
    SYSTEM,

    @SerialName("tool")
    TOOL,
}

@Serializable
enum class ChatToolStepStatus {
    @SerialName("running")
    RUNNING,

    @SerialName("completed")
    COMPLETED,

    @SerialName("failed")
    FAILED,
}

@Serializable
data class ChatToolStep(
    val id: String,
    @SerialName("tool_name")
    val toolName: String,
    @SerialName("human_summary")
    val humanSummary: String,
    val status: ChatToolStepStatus = ChatToolStepStatus.RUNNING,
    @SerialName("duration_ms")
    val durationMs: Long? = null,
    @SerialName("input_preview")
    val inputPreview: String? = null,
    @SerialName("output_preview")
    val outputPreview: String? = null,
)

@Serializable
data class ChatMessage(
    val id: String,
    @SerialName("conversation_id")
    val conversationId: String,
    val role: ChatMessageRole,
    val content: String,
    val thinking: String? = null,
    @SerialName("tool_steps")
    val toolSteps: List<ChatToolStep> = emptyList(),
    @SerialName("created_at")
    val createdAt: String? = null,
    @SerialName("run_id")
    val runId: String? = null,
    @SerialName("is_streaming")
    val isStreaming: Boolean = false,
    val seq: Long? = null,
    @SerialName("sender_name")
    val senderName: String? = null,
)

@Serializable
data class SseFrame(
    val id: String? = null,
    val event: String = "message",
    val data: String = "",
    @SerialName("retry_ms")
    val retryMs: Long? = null,
    val seq: Long? = null,
)

@Serializable
enum class ApprovalRiskLevel {
    L0,
    L1,
    L2,
    L3,
}

@Serializable
enum class ApprovalStatus {
    @SerialName("pending")
    PENDING,

    @SerialName("approved")
    APPROVED,

    @SerialName("rejected")
    REJECTED,

    @SerialName("cancelled")
    CANCELLED,

    @SerialName("expired")
    EXPIRED,
}

@Serializable
data class ApprovalItem(
    val id: String,
    val title: String,
    @SerialName("context_summary")
    val contextSummary: String = "",
    @SerialName("risk_level")
    val riskLevel: ApprovalRiskLevel = ApprovalRiskLevel.L2,
    val status: ApprovalStatus = ApprovalStatus.PENDING,
    @SerialName("requested_by_name")
    val requestedByName: String? = null,
    @SerialName("space_slug")
    val spaceSlug: String? = null,
    @SerialName("action_uri")
    val actionUri: String? = null,
    val scope: List<String> = emptyList(),
    val parameters: Map<String, String> = emptyMap(),
    @SerialName("created_at")
    val createdAt: String? = null,
    @SerialName("expires_at")
    val expiresAt: String? = null,
)

@Serializable
enum class ApprovalDecisionAction {
    @SerialName("approve")
    APPROVE,

    @SerialName("reject")
    REJECT,
}

@Serializable
data class ApprovalDecision(
    val decision: ApprovalDecisionAction,
    val note: String? = null,
    val reason: String? = null,
    @SerialName("idempotency_key")
    val idempotencyKey: String? = null,
)

@Serializable
data class ApprovalTimelineEntry(
    val id: String,
    @SerialName("approval_id")
    val approvalId: String,
    @SerialName("actor_name")
    val actorName: String,
    val event: String,
    val note: String? = null,
    @SerialName("created_at")
    val createdAt: String,
)

@Serializable
data class DashboardOverview(
    @SerialName("pending_approvals_count")
    val pendingApprovalsCount: Int = 0,
    @SerialName("unread_conversations_count")
    val unreadConversationsCount: Int = 0,
    @SerialName("active_spaces_count")
    val activeSpacesCount: Int = 0,
    @SerialName("recent_spaces")
    val recentSpaces: List<SpaceSummary> = emptyList(),
    @SerialName("recent_approvals")
    val recentApprovals: List<ApprovalItem> = emptyList(),
)

@Serializable
data class ShellSetupStatus(
    val initialized: Boolean = true,
    @SerialName("setup_token_required")
    val setupTokenRequired: Boolean = false,
    val mode: String? = null,
    @SerialName("default_locale")
    val defaultLocale: String? = null,
)

@Serializable
data class ShellAuthMe(
    val user: UserProfile,
    val org: OrgSummary? = null,
    @SerialName("auth_method")
    val authMethod: AuthMethod = AuthMethod.BEARER,
    @SerialName("session_id")
    val sessionId: String? = null,
    @SerialName("has_password")
    val hasPassword: Boolean = false,
    @SerialName("must_change_password")
    val mustChangePassword: Boolean = false,
    val scopes: List<String> = emptyList(),
)

@Serializable
data class ShellBootstrap(
    val setup: ShellSetupStatus = ShellSetupStatus(),
    val brand: BrandConfig = BrandConfig(),
    val me: ShellAuthMe? = null,
    val spaces: List<SpaceSummary> = emptyList(),
    @SerialName("pending_approvals_count")
    val pendingApprovalsCount: Int = 0,
    val capabilities: Map<String, Boolean> = emptyMap(),
    val profile: String? = null,
    @SerialName("ui_manifest")
    val uiManifest: UiManifest = UiManifest(),
)
