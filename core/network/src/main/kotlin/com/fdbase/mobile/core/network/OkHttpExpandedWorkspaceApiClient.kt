package com.fdbase.mobile.core.network

import com.fdbase.mobile.core.common.AppDispatchers
import com.fdbase.mobile.core.common.AppResult
import com.fdbase.mobile.core.common.ErrorLocale
import com.fdbase.mobile.core.common.ErrorRecoveryAction
import com.fdbase.mobile.core.common.HumanError
import com.fdbase.mobile.core.model.CalendarBusyInterval
import com.fdbase.mobile.core.model.CalendarFreeBusyResult
import com.fdbase.mobile.core.model.KbHealthOverview
import com.fdbase.mobile.core.model.KbProposal
import com.fdbase.mobile.core.model.KbProposalDecisionResult
import com.fdbase.mobile.core.model.KbProposalListResult
import com.fdbase.mobile.core.model.KbSearchHit
import com.fdbase.mobile.core.model.KbTaxonomyTerm
import com.fdbase.mobile.core.model.OntologyActionEffectItem
import com.fdbase.mobile.core.model.OntologyActionOutcome
import com.fdbase.mobile.core.model.OntologyActionParamDef
import com.fdbase.mobile.core.model.OntologyActionTypeDef
import com.fdbase.mobile.core.model.OntologyLinkTypeDef
import com.fdbase.mobile.core.model.OntologyObjectInstance
import com.fdbase.mobile.core.model.OntologyObjectLineage
import com.fdbase.mobile.core.model.OntologyObjectQueryResult
import com.fdbase.mobile.core.model.OntologyObjectTypeDef
import com.fdbase.mobile.core.model.OntologyPropertyDef
import com.fdbase.mobile.core.model.OntologySchemaSummary
import com.fdbase.mobile.core.model.OntologyStagingDiffItem
import com.fdbase.mobile.core.model.OntologyValidationErrorItem
import com.fdbase.mobile.core.model.ProblemError
import com.fdbase.mobile.core.model.WorkspaceCalendarEvent
import com.fdbase.mobile.core.model.WorkspaceCalendarInfo
import com.fdbase.mobile.core.model.WorkspaceTableDetail
import com.fdbase.mobile.core.model.WorkspaceTableField
import com.fdbase.mobile.core.model.WorkspaceTableRecord
import com.fdbase.mobile.core.model.WorkspaceTableRecordQueryResult
import com.fdbase.mobile.core.model.WorkspaceTableSummary
import com.fdbase.mobile.core.model.WorkspaceTableView
import com.fdbase.mobile.core.security.CredentialVault
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * OkHttp 5 implementation of [ExpandedWorkspaceApiClient] reusing origin-bucketed OkHttpClient,
 * SPKI pinning, single-flight HTTP 401 refresh gate, and fail-closed `sanitizePathSegment`.
 */
class OkHttpExpandedWorkspaceApiClient(
    private val httpClient: OkHttpClient,
    private val credentialVault: CredentialVault,
    private val json: Json = FdbNetworkJson.instance,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val errorLocale: ErrorLocale = ErrorLocale.ZH,
    private val unauthorizedHandler: UnauthorizedHandler = UnauthorizedHandler { false },
) : ExpandedWorkspaceApiClient {

    constructor(
        httpClient: OkHttpClient,
        credentialVault: CredentialVault,
        dispatchers: AppDispatchers,
        json: Json = FdbNetworkJson.instance,
        errorLocale: ErrorLocale = ErrorLocale.ZH,
        unauthorizedHandler: UnauthorizedHandler = UnauthorizedHandler { false },
    ) : this(
        httpClient = httpClient,
        credentialVault = credentialVault,
        json = json,
        ioDispatcher = dispatchers.io,
        errorLocale = errorLocale,
        unauthorizedHandler = unauthorizedHandler,
    )

    private val authLocks = ConcurrentHashMap<String, SingleFlightAuthGate>()

    // =========================================================================
    // 1. Knowledge Base (/api/v1/spaces/{slug}/kb/*)
    // =========================================================================

    override suspend fun fetchKbHealth(
        endpoint: ServerEndpoint,
        spaceSlug: String,
    ): AppResult<KbHealthOverview> {
        val cleanSlug = sanitizeOrFail(spaceSlug, "space_slug") ?: return validationError("Invalid space_slug")
        return executeAuthenticated(
            endpoint = endpoint,
            pathSegments = listOf("api", "v1", "spaces", cleanSlug, "kb", "health"),
            method = "GET",
            parser = { body, _ -> json.decodeFromString(KbHealthOverview.serializer(), body) },
        )
    }

    override suspend fun listKbTaxonomy(
        endpoint: ServerEndpoint,
        spaceSlug: String,
    ): AppResult<List<KbTaxonomyTerm>> {
        val cleanSlug = sanitizeOrFail(spaceSlug, "space_slug") ?: return validationError("Invalid space_slug")
        return executeAuthenticated(
            endpoint = endpoint,
            pathSegments = listOf("api", "v1", "spaces", cleanSlug, "kb", "taxonomy"),
            method = "GET",
            parser = { body, _ -> decodeListFromKey(body, KbTaxonomyTerm.serializer(), "items") },
        )
    }

    override suspend fun searchKb(
        endpoint: ServerEndpoint,
        spaceSlug: String,
        query: String,
        limit: Int,
    ): AppResult<List<KbSearchHit>> {
        val cleanSlug = sanitizeOrFail(spaceSlug, "space_slug") ?: return validationError("Invalid space_slug")
        val payload = KbSearchRequestDto(
            query = query.trim(),
            q = query.trim(),
            limit = limit.coerceIn(1, 50),
        )
        return executeAuthenticated(
            endpoint = endpoint,
            pathSegments = listOf("api", "v1", "spaces", cleanSlug, "kb", "search"),
            method = "POST",
            bodyJson = json.encodeToString(KbSearchRequestDto.serializer(), payload),
            parser = { body, _ -> decodeListFromKey(body, KbSearchHit.serializer(), "items") },
        )
    }

    override suspend fun listKbProposals(
        endpoint: ServerEndpoint,
        spaceSlug: String,
        status: String?,
        limit: Int,
    ): AppResult<KbProposalListResult> {
        val cleanSlug = sanitizeOrFail(spaceSlug, "space_slug") ?: return validationError("Invalid space_slug")
        val params = buildMap {
            status?.trim()?.takeIf { it.isNotEmpty() }?.let { put("status", it) }
            put("limit", limit.coerceIn(1, 100).toString())
        }
        return executeAuthenticated(
            endpoint = endpoint,
            pathSegments = listOf("api", "v1", "spaces", cleanSlug, "kb", "proposals"),
            method = "GET",
            queryParams = params,
            parser = { body, _ -> json.decodeFromString(KbProposalListResult.serializer(), body) },
        )
    }

    override suspend fun decideKbProposal(
        endpoint: ServerEndpoint,
        spaceSlug: String,
        proposalId: String,
        decision: String,
        note: String?,
    ): AppResult<KbProposalDecisionResult> {
        val cleanSlug = sanitizeOrFail(spaceSlug, "space_slug") ?: return validationError("Invalid space_slug")
        val cleanId = sanitizeOrFail(proposalId, "proposal_id") ?: return validationError("Invalid proposal_id")
        val normalizedDecision = when (decision.trim().lowercase()) {
            "approve", "approved" -> "approved"
            "reject", "rejected" -> "rejected"
            else -> return validationError("Invalid proposal decision")
        }
        val payload = KbDecideProposalRequestDto(
            decision = normalizedDecision,
            note = note?.trim()?.takeIf { it.isNotEmpty() },
        )
        return executeAuthenticated(
            endpoint = endpoint,
            pathSegments = listOf("api", "v1", "spaces", cleanSlug, "kb", "proposals", cleanId, "decide"),
            method = "POST",
            bodyJson = json.encodeToString(KbDecideProposalRequestDto.serializer(), payload),
            parser = { body, _ ->
                if (body.isBlank()) {
                    KbProposalDecisionResult(applied = true)
                } else {
                    json.decodeFromString(KbProposalDecisionResult.serializer(), body)
                }
            },
        )
    }

    // =========================================================================
    // 2. Tables (/api/v1/spaces/{slug}/tables & /api/v1/tables/{id}/*)
    // =========================================================================

    override suspend fun listTables(
        endpoint: ServerEndpoint,
        spaceSlug: String,
    ): AppResult<List<WorkspaceTableSummary>> {
        val cleanSlug = sanitizeOrFail(spaceSlug, "space_slug") ?: return validationError("Invalid space_slug")
        return executeAuthenticated(
            endpoint = endpoint,
            pathSegments = listOf("api", "v1", "spaces", cleanSlug, "tables"),
            method = "GET",
            parser = { body, _ -> decodeListFromKey(body, WorkspaceTableSummary.serializer(), "items") },
        )
    }

    override suspend fun getTableDetail(
        endpoint: ServerEndpoint,
        tableId: String,
    ): AppResult<WorkspaceTableDetail> {
        val cleanId = sanitizeOrFail(tableId, "table_id") ?: return validationError("Invalid table_id")
        return executeAuthenticated(
            endpoint = endpoint,
            pathSegments = listOf("api", "v1", "tables", cleanId),
            method = "GET",
            parser = { body, _ -> decodeTableDetail(body) },
        )
    }

    override suspend fun queryTableRecords(
        endpoint: ServerEndpoint,
        tableId: String,
        search: String?,
        limit: Int,
        offset: Int,
    ): AppResult<WorkspaceTableRecordQueryResult> {
        val cleanId = sanitizeOrFail(tableId, "table_id") ?: return validationError("Invalid table_id")
        val payload = TableRecordQueryRequestDto(
            search = search?.trim()?.takeIf { it.isNotEmpty() },
            limit = limit.coerceIn(1, 200),
            offset = offset.coerceAtLeast(0),
        )
        return executeAuthenticated(
            endpoint = endpoint,
            pathSegments = listOf("api", "v1", "tables", cleanId, "records", "query"),
            method = "POST",
            bodyJson = json.encodeToString(TableRecordQueryRequestDto.serializer(), payload),
            parser = { body, _ -> decodeTableRecordQueryResult(body) },
        )
    }

    // =========================================================================
    // 3. Workspace Calendar (/api/v1/ext/routes/workspace-calendar/*)
    // =========================================================================

    override suspend fun listCalendars(
        endpoint: ServerEndpoint,
        spaceSlug: String?,
    ): AppResult<List<WorkspaceCalendarInfo>> {
        val cleanSlug = spaceSlug?.trim()?.takeIf { it.isNotEmpty() }?.let {
            sanitizeOrFail(it, "space_slug") ?: return validationError("Invalid space_slug")
        }
        val segments = OkHttpFdbaseApiClient.resolveExtensionRouteSegments(
            slug = ExpandedWorkspaceApiClient.CALENDAR_PLUGIN_SLUG,
            path = "calendars",
        )
        val params = buildMap {
            if (cleanSlug != null) put("space_slug", cleanSlug)
        }
        return executeAuthenticated(
            endpoint = endpoint,
            pathSegments = segments,
            method = "GET",
            queryParams = params,
            pluginUnavailableFallback = ::calendarPluginUnavailableError,
            parser = { body, _ -> decodeListFromKey(body, WorkspaceCalendarInfo.serializer(), "calendars", "items") },
        )
    }

    override suspend fun listCalendarEvents(
        endpoint: ServerEndpoint,
        spaceSlug: String?,
        startIso: String,
        endIso: String,
        timezone: String,
        limit: Int,
    ): AppResult<List<WorkspaceCalendarEvent>> {
        val cleanSlug = spaceSlug?.trim()?.takeIf { it.isNotEmpty() }?.let {
            sanitizeOrFail(it, "space_slug") ?: return validationError("Invalid space_slug")
        }
        val segments = OkHttpFdbaseApiClient.resolveExtensionRouteSegments(
            slug = ExpandedWorkspaceApiClient.CALENDAR_PLUGIN_SLUG,
            path = "events",
        )
        val params = buildMap {
            if (cleanSlug != null) put("space_slug", cleanSlug)
            put("start", startIso.trim())
            put("end", endIso.trim())
            put("timezone", timezone.ifBlank { "UTC" })
            put("limit", limit.coerceIn(1, 200).toString())
        }
        return executeAuthenticated(
            endpoint = endpoint,
            pathSegments = segments,
            method = "GET",
            queryParams = params,
            pluginUnavailableFallback = ::calendarPluginUnavailableError,
            parser = { body, _ -> decodeListFromKey(body, WorkspaceCalendarEvent.serializer(), "events", "items") },
        )
    }

    override suspend fun queryCalendarFreeBusy(
        endpoint: ServerEndpoint,
        calendarIds: List<String>,
        startIso: String,
        endIso: String,
        timezone: String,
    ): AppResult<CalendarFreeBusyResult> {
        val segments = OkHttpFdbaseApiClient.resolveExtensionRouteSegments(
            slug = ExpandedWorkspaceApiClient.CALENDAR_PLUGIN_SLUG,
            path = "freebusy",
        )
        val payload = CalendarFreeBusyRequestDto(
            calendarIds = calendarIds.filter { it.isNotBlank() }.takeIf { it.isNotEmpty() },
            start = startIso.trim(),
            end = endIso.trim(),
            timezone = timezone.ifBlank { "UTC" },
        )
        return executeAuthenticated(
            endpoint = endpoint,
            pathSegments = segments,
            method = "POST",
            bodyJson = json.encodeToString(CalendarFreeBusyRequestDto.serializer(), payload),
            pluginUnavailableFallback = ::calendarPluginUnavailableError,
            parser = { body, _ -> decodeFreeBusyResult(body) },
        )
    }

    // =========================================================================
    // 4. Ontology (/api/v1/ontology/spaces/{slug}/*)
    // =========================================================================

    override suspend fun listOntologySchemas(
        endpoint: ServerEndpoint,
        spaceSlug: String,
    ): AppResult<List<OntologySchemaSummary>> {
        val cleanSlug = sanitizeOrFail(spaceSlug, "space_slug") ?: return validationError("Invalid space_slug")
        return executeAuthenticated(
            endpoint = endpoint,
            pathSegments = listOf("api", "v1", "ontology", "spaces", cleanSlug, "schemas"),
            method = "GET",
            parser = { body, _ -> decodeOntologySchemas(body) },
        )
    }

    override suspend fun queryOntologyObjects(
        endpoint: ServerEndpoint,
        spaceSlug: String,
        namespace: String,
        objectType: String,
        limit: Int,
        offset: Int,
    ): AppResult<OntologyObjectQueryResult> {
        val cleanSlug = sanitizeOrFail(spaceSlug, "space_slug") ?: return validationError("Invalid space_slug")
        val cleanNs = sanitizeOrFail(namespace, "namespace") ?: return validationError("Invalid namespace")
        val cleanType = sanitizeOrFail(objectType, "object_type") ?: return validationError("Invalid object_type")
        val payload = OntologyObjectQueryRequestDto(
            limit = limit.coerceIn(1, 100),
            offset = offset.coerceAtLeast(0),
        )
        return executeAuthenticated(
            endpoint = endpoint,
            pathSegments = listOf(
                "api", "v1", "ontology", "spaces", cleanSlug,
                "namespaces", cleanNs, "objects", cleanType, "query",
            ),
            method = "POST",
            bodyJson = json.encodeToString(OntologyObjectQueryRequestDto.serializer(), payload),
            parser = { body, _ -> decodeOntologyObjectQueryResult(body, cleanNs, cleanType) },
        )
    }

    override suspend fun getOntologyObject(
        endpoint: ServerEndpoint,
        spaceSlug: String,
        namespace: String,
        objectType: String,
        objectId: String,
    ): AppResult<OntologyObjectInstance> {
        val cleanSlug = sanitizeOrFail(spaceSlug, "space_slug") ?: return validationError("Invalid space_slug")
        val cleanNs = sanitizeOrFail(namespace, "namespace") ?: return validationError("Invalid namespace")
        val cleanType = sanitizeOrFail(objectType, "object_type") ?: return validationError("Invalid object_type")
        val cleanObjId = sanitizeOrFail(objectId, "object_id") ?: return validationError("Invalid object_id")
        return executeAuthenticated(
            endpoint = endpoint,
            pathSegments = listOf(
                "api", "v1", "ontology", "spaces", cleanSlug,
                "namespaces", cleanNs, "objects", cleanType, cleanObjId,
            ),
            method = "GET",
            parser = { body, _ ->
                val obj = json.parseToJsonElement(body.trim()) as? JsonObject
                    ?: throw IllegalStateException("Invalid ontology object payload")
                parseOntologyObjectInstance(obj, cleanNs, cleanType)
            },
        )
    }

    override suspend fun executeOntologyAction(
        endpoint: ServerEndpoint,
        spaceSlug: String,
        namespace: String,
        actionType: String,
        parameters: Map<String, String>,
        dryRun: Boolean,
        idempotencyKey: String?,
    ): AppResult<OntologyActionOutcome> {
        val cleanSlug = sanitizeOrFail(spaceSlug, "space_slug") ?: return validationError("Invalid space_slug")
        val cleanNs = sanitizeOrFail(namespace, "namespace") ?: return validationError("Invalid namespace")
        val cleanAction = sanitizeOrFail(actionType, "action_type") ?: return validationError("Invalid action_type")

        val paramJsonObj = JsonObject(parameters.mapValues { (_, v) -> JsonPrimitive(v) })
        val payload = OntologyActionExecuteRequestDto(
            dryRun = dryRun,
            parameters = paramJsonObj,
        )
        val extraHeaders = buildMap {
            idempotencyKey?.trim()?.takeIf { it.isNotEmpty() }?.let { put("Idempotency-Key", it) }
        }
        return executeAuthenticated(
            endpoint = endpoint,
            pathSegments = listOf(
                "api", "v1", "ontology", "spaces", cleanSlug,
                "namespaces", cleanNs, "actions", cleanAction, "execute",
            ),
            method = "POST",
            bodyJson = json.encodeToString(OntologyActionExecuteRequestDto.serializer(), payload),
            extraHeaders = extraHeaders,
            parser = { body, response -> decodeOntologyActionOutcome(body, response.code, cleanNs, cleanAction) },
        )
    }

    // =========================================================================
    // HTTP Execution Core
    // =========================================================================

    private suspend fun <T> executeAuthenticated(
        endpoint: ServerEndpoint,
        pathSegments: List<String>,
        method: String,
        queryParams: Map<String, String> = emptyMap(),
        bodyJson: String? = null,
        extraHeaders: Map<String, String> = emptyMap(),
        pluginUnavailableFallback: ((Int) -> HumanError)? = null,
        parser: (String, Response) -> T,
    ): AppResult<T> = withContext(ioDispatcher) {
        try {
            val url = buildUrl(endpoint.baseUrl, pathSegments, queryParams)
            val gate = authLocks.computeIfAbsent(endpoint.serverId) { SingleFlightAuthGate() }
            var attempt = 0
            while (true) {
                val generation = gate.generation.get()
                val request = buildRequest(url, method, bodyJson, endpoint, extraHeaders)
                httpClient.newCall(request).execute().use { response ->
                    val status = response.code
                    if (status == 401 && attempt == 0) {
                        val recovered = gate.handleUnauthorized(generation) {
                            unauthorizedHandler.onUnauthorized(endpoint.serverId)
                        }
                        if (recovered) {
                            attempt++
                            continue
                        }
                    }
                    val bodyText = response.body.string()
                    if (response.isSuccessful) {
                        return@withContext AppResult.Success(parser(bodyText, response))
                    }
                    if ((status == 404 || status == 501) && pluginUnavailableFallback != null) {
                        return@withContext AppResult.Failure(pluginUnavailableFallback(status))
                    }
                    val failure = NetworkErrorMapper.parseHttpFailure(
                        status = status,
                        contentType = response.header("Content-Type"),
                        body = bodyText,
                        json = json,
                    )
                    return@withContext AppResult.Failure(NetworkErrorMapper.toHumanError(failure, errorLocale))
                }
            }
            @Suppress("UNREACHABLE_CODE")
            AppResult.Failure(NetworkErrorMapper.toHumanError(IllegalStateException("Unreachable"), errorLocale))
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            AppResult.Failure(NetworkErrorMapper.toHumanError(t, errorLocale))
        }
    }

    private suspend fun buildRequest(
        url: HttpUrl,
        method: String,
        bodyJson: String?,
        endpoint: ServerEndpoint,
        extraHeaders: Map<String, String>,
    ): Request {
        val builder = Request.Builder()
            .url(url)
            .header("Accept", "application/json, application/problem+json")
            .header("Origin", extractOrigin(url))

        val credentials = credentialVault.readCredentials(endpoint.serverId)
        val bearer = credentials?.bearerToken?.trim()?.takeIf { it.isNotEmpty() }
        val cookie = credentials?.sessionCookie?.trim()?.takeIf { it.isNotEmpty() }
        when {
            bearer != null -> builder.header("Authorization", "Bearer $bearer")
            cookie != null -> builder.header(
                "Cookie",
                if (cookie.contains("=")) cookie else "${OkHttpFdbaseApiClient.SESSION_COOKIE_NAME}=$cookie",
            )
        }
        for ((k, v) in extraHeaders) {
            builder.header(k, v)
        }
        val requestBody = bodyJson?.toRequestBody(JSON_MEDIA_TYPE)
        when (method) {
            "GET" -> builder.get()
            "DELETE" -> if (requestBody != null) builder.delete(requestBody) else builder.delete()
            "POST" -> builder.post(requestBody ?: "{}".toRequestBody(JSON_MEDIA_TYPE))
            "PUT" -> builder.put(requestBody ?: "{}".toRequestBody(JSON_MEDIA_TYPE))
            "PATCH" -> builder.patch(requestBody ?: "{}".toRequestBody(JSON_MEDIA_TYPE))
            else -> builder.method(method, requestBody)
        }
        return builder.build()
    }

    private fun buildUrl(
        baseUrl: String,
        pathSegments: List<String>,
        queryParams: Map<String, String>,
    ): HttpUrl {
        val parsed = baseUrl.trim().trimEnd('/').toHttpUrlOrNull()
            ?: throw IllegalArgumentException("Invalid base URL")
        val builder = parsed.newBuilder()
        for (segment in pathSegments) {
            builder.addPathSegment(segment)
        }
        for ((key, value) in queryParams) {
            builder.addQueryParameter(key, value)
        }
        return builder.build()
    }

    private fun extractOrigin(url: HttpUrl): String {
        val defaultPort = (url.scheme == "https" && url.port == 443) || (url.scheme == "http" && url.port == 80)
        return if (defaultPort) "${url.scheme}://${url.host}" else "${url.scheme}://${url.host}:${url.port}"
    }

    private fun sanitizeOrFail(raw: String, label: String): String? =
        runCatching { OkHttpFdbaseApiClient.sanitizePathSegment(raw, label) }.getOrNull()

    private fun validationError(title: String): AppResult.Failure =
        AppResult.Failure(
            NetworkErrorMapper.toHumanError(
                ApiProblemException(
                    ProblemError(
                        code = "validation_failed",
                        status = 422,
                        title = title,
                    ),
                ),
                errorLocale,
            ),
        )

    private fun calendarPluginUnavailableError(status: Int): HumanError =
        when (errorLocale) {
            ErrorLocale.ZH -> HumanError(
                title = "当前工作区尚未启用日程扩展",
                message = "管理员在工作区安装并启用日程扩展后，即可在此查看日程与忙闲状态。",
                recoveryAction = ErrorRecoveryAction.CONTACT_ADMIN,
                diagnostic = "${ExpandedWorkspaceApiClient.CALENDAR_PLUGIN_UNAVAILABLE_DIAGNOSTIC}: status=$status",
            )
            ErrorLocale.EN -> HumanError(
                title = "Calendar extension is not enabled",
                message = "Ask your workspace administrator to install and enable the calendar extension.",
                recoveryAction = ErrorRecoveryAction.CONTACT_ADMIN,
                diagnostic = "${ExpandedWorkspaceApiClient.CALENDAR_PLUGIN_UNAVAILABLE_DIAGNOSTIC}: status=$status",
            )
        }

    // =========================================================================
    // Defensive JSON Decoders
    // =========================================================================

    private fun <T> decodeListFromKey(
        raw: String,
        serializer: kotlinx.serialization.KSerializer<T>,
        vararg keys: String,
    ): List<T> {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return emptyList()
        val element = json.parseToJsonElement(trimmed)
        val array = when (element) {
            is JsonArray -> element
            is JsonObject -> keys.firstNotNullOfOrNull { element[it] as? JsonArray } ?: return emptyList()
            else -> return emptyList()
        }
        return json.decodeFromJsonElement(ListSerializer(serializer), array)
    }

    private fun decodeTableDetail(raw: String): WorkspaceTableDetail {
        val obj = json.parseToJsonElement(raw.trim()) as? JsonObject
            ?: throw IllegalStateException("Invalid table detail payload")
        val tableObj = obj["table"] as? JsonObject ?: obj
        val table = json.decodeFromJsonElement(WorkspaceTableSummary.serializer(), tableObj)
        val fields = (obj["fields"] as? JsonArray)?.let {
            json.decodeFromJsonElement(ListSerializer(WorkspaceTableField.serializer()), it)
        }.orEmpty().sortedBy { it.position }
        val views = (obj["views"] as? JsonArray)?.let {
            json.decodeFromJsonElement(ListSerializer(WorkspaceTableView.serializer()), it)
        }.orEmpty().sortedBy { it.position }
        return WorkspaceTableDetail(table = table, fields = fields, views = views)
    }

    private fun decodeTableRecordQueryResult(raw: String): WorkspaceTableRecordQueryResult {
        val obj = json.parseToJsonElement(raw.trim()) as? JsonObject
            ?: return WorkspaceTableRecordQueryResult()
        val fields = (obj["fields"] as? JsonArray)?.let {
            json.decodeFromJsonElement(ListSerializer(WorkspaceTableField.serializer()), it)
        }.orEmpty().sortedBy { it.position }
        val items = (obj["items"] as? JsonArray)?.mapNotNull { item ->
            val recObj = item as? JsonObject ?: return@mapNotNull null
            val id = recObj["id"]?.asStringOrNull() ?: return@mapNotNull null
            WorkspaceTableRecord(
                id = id,
                tableId = recObj["table_id"]?.asStringOrNull().orEmpty(),
                spaceId = recObj["space_id"]?.asStringOrNull().orEmpty(),
                autoNumber = recObj["auto_number"]?.asLongOrNull() ?: 0L,
                cells = flattenJsonObject(recObj["data"] as? JsonObject),
                computed = flattenJsonObject(recObj["computed"] as? JsonObject),
                locked = recObj["locked"]?.asBooleanOrNull() ?: false,
                updatedAt = recObj["updated_at"]?.asStringOrNull().orEmpty(),
                updatedBy = recObj["updated_by"]?.asStringOrNull(),
            )
        }.orEmpty()
        return WorkspaceTableRecordQueryResult(
            fields = fields,
            items = items,
            nextCursor = obj["next_cursor"]?.asStringOrNull()?.takeIf { it.isNotBlank() },
            total = obj["total"]?.asIntOrNull() ?: items.size,
        )
    }

    private fun decodeFreeBusyResult(raw: String): CalendarFreeBusyResult {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return CalendarFreeBusyResult()
        return json.decodeFromString(CalendarFreeBusyResult.serializer(), trimmed)
    }

    private fun decodeOntologySchemas(raw: String): List<OntologySchemaSummary> {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return emptyList()
        val element = json.parseToJsonElement(trimmed)
        val array = when (element) {
            is JsonArray -> element
            is JsonObject -> (element["items"] ?: element["schemas"]) as? JsonArray ?: return emptyList()
            else -> return emptyList()
        }
        return array.mapNotNull { item ->
            val obj = item as? JsonObject ?: return@mapNotNull null
            val ns = obj["namespace"]?.asStringOrNull()?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val schemaDoc = (obj["effective_schema"] as? JsonObject)
                ?: (obj["base_schema"] as? JsonObject)
                ?: obj
            OntologySchemaSummary(
                id = obj["id"]?.asStringOrNull().orEmpty(),
                namespace = ns,
                spaceSlug = obj["space_slug"]?.asStringOrNull().orEmpty(),
                schemaVersion = obj["schema_version"]?.asStringOrNull().orEmpty(),
                version = obj["version"]?.asIntOrNull() ?: 1,
                status = obj["status"]?.asStringOrNull() ?: "active",
                objectTypes = parseObjectTypes(schemaDoc["object_types"]),
                actionTypes = parseActionTypes(schemaDoc["action_types"]),
                linkTypes = parseLinkTypes(schemaDoc["link_types"]),
            )
        }
    }

    private fun parseObjectTypes(element: JsonElement?): List<OntologyObjectTypeDef> {
        val entries: List<Pair<String?, JsonObject>> = when (element) {
            is JsonArray -> element.mapNotNull { (it as? JsonObject)?.let { o -> null to o } }
            is JsonObject -> element.entries.mapNotNull { (k, v) -> (v as? JsonObject)?.let { o -> k to o } }
            else -> emptyList()
        }
        return entries.mapNotNull { (mapKey, obj) ->
            val name = obj["name"]?.asStringOrNull()?.takeIf { it.isNotBlank() } ?: mapKey ?: return@mapNotNull null
            val props = parsePropertyDefs(obj["properties"])
            OntologyObjectTypeDef(
                name = name,
                displayName = obj["display_name"]?.asStringOrNull()
                    ?: obj["title"]?.asStringOrNull()
                    ?: name,
                description = obj["description"]?.asStringOrNull().orEmpty(),
                primaryKey = obj["primary_key"]?.asStringOrNull() ?: "id",
                properties = props,
            )
        }
    }

    private fun parsePropertyDefs(element: JsonElement?): List<OntologyPropertyDef> {
        val entries: List<Pair<String?, JsonObject>> = when (element) {
            is JsonArray -> element.mapNotNull { (it as? JsonObject)?.let { o -> null to o } }
            is JsonObject -> element.entries.mapNotNull { (k, v) -> (v as? JsonObject)?.let { o -> k to o } }
            else -> emptyList()
        }
        return entries.mapNotNull { (mapKey, obj) ->
            val name = obj["name"]?.asStringOrNull()?.takeIf { it.isNotBlank() } ?: mapKey ?: return@mapNotNull null
            OntologyPropertyDef(
                name = name,
                type = obj["type"]?.asStringOrNull() ?: "string",
                description = obj["description"]?.asStringOrNull().orEmpty(),
                required = obj["required"]?.asBooleanOrNull() ?: false,
            )
        }
    }

    private fun parseActionTypes(element: JsonElement?): List<OntologyActionTypeDef> {
        val entries: List<Pair<String?, JsonObject>> = when (element) {
            is JsonArray -> element.mapNotNull { (it as? JsonObject)?.let { o -> null to o } }
            is JsonObject -> element.entries.mapNotNull { (k, v) -> (v as? JsonObject)?.let { o -> k to o } }
            else -> emptyList()
        }
        return entries.mapNotNull { (mapKey, obj) ->
            val name = obj["name"]?.asStringOrNull()?.takeIf { it.isNotBlank() } ?: mapKey ?: return@mapNotNull null
            val params = parseActionParamDefs(obj["parameters"] ?: obj["params"])
            OntologyActionTypeDef(
                name = name,
                displayName = obj["display_name"]?.asStringOrNull()
                    ?: obj["title"]?.asStringOrNull()
                    ?: name,
                description = obj["description"]?.asStringOrNull().orEmpty(),
                riskLevel = obj["risk_level"]?.asStringOrNull()
                    ?: obj["risk"]?.asStringOrNull()
                    ?: "l1",
                targetObjectType = obj["target_object_type"]?.asStringOrNull()
                    ?: obj["object_type"]?.asStringOrNull(),
                parameters = params,
            )
        }
    }

    private fun parseActionParamDefs(element: JsonElement?): List<OntologyActionParamDef> {
        val entries: List<Pair<String?, JsonObject>> = when (element) {
            is JsonArray -> element.mapNotNull { (it as? JsonObject)?.let { o -> null to o } }
            is JsonObject -> element.entries.mapNotNull { (k, v) -> (v as? JsonObject)?.let { o -> k to o } }
            else -> emptyList()
        }
        return entries.mapNotNull { (mapKey, obj) ->
            val name = obj["name"]?.asStringOrNull()?.takeIf { it.isNotBlank() } ?: mapKey ?: return@mapNotNull null
            OntologyActionParamDef(
                name = name,
                type = obj["type"]?.asStringOrNull() ?: "string",
                description = obj["description"]?.asStringOrNull().orEmpty(),
                required = obj["required"]?.asBooleanOrNull() ?: false,
                defaultValue = obj["default"]?.asStringOrNull() ?: obj["default_value"]?.asStringOrNull(),
            )
        }
    }

    private fun parseLinkTypes(element: JsonElement?): List<OntologyLinkTypeDef> {
        val entries: List<Pair<String?, JsonObject>> = when (element) {
            is JsonArray -> element.mapNotNull { (it as? JsonObject)?.let { o -> null to o } }
            is JsonObject -> element.entries.mapNotNull { (k, v) -> (v as? JsonObject)?.let { o -> k to o } }
            else -> emptyList()
        }
        return entries.mapNotNull { (mapKey, obj) ->
            val name = obj["name"]?.asStringOrNull()?.takeIf { it.isNotBlank() } ?: mapKey ?: return@mapNotNull null
            OntologyLinkTypeDef(
                name = name,
                fromType = obj["from_type"]?.asStringOrNull() ?: obj["source"]?.asStringOrNull().orEmpty(),
                toType = obj["to_type"]?.asStringOrNull() ?: obj["target"]?.asStringOrNull().orEmpty(),
            )
        }
    }

    private fun decodeOntologyObjectQueryResult(
        raw: String,
        fallbackNs: String,
        fallbackType: String,
    ): OntologyObjectQueryResult {
        val obj = json.parseToJsonElement(raw.trim()) as? JsonObject
            ?: return OntologyObjectQueryResult(namespace = fallbackNs, objectType = fallbackType)
        val ns = obj["namespace"]?.asStringOrNull()?.ifBlank { fallbackNs } ?: fallbackNs
        val type = obj["object_type"]?.asStringOrNull()?.ifBlank { fallbackType } ?: fallbackType
        val items = (obj["items"] as? JsonArray)?.mapNotNull { item ->
            (item as? JsonObject)?.let { parseOntologyObjectInstance(it, ns, type) }
        }.orEmpty()
        return OntologyObjectQueryResult(
            namespace = ns,
            objectType = type,
            ontologyUri = obj["ontology_uri"]?.asStringOrNull().orEmpty(),
            backingKind = obj["backing_kind"]?.asStringOrNull().orEmpty(),
            total = obj["total"]?.asIntOrNull() ?: items.size,
            hasMore = obj["has_more"]?.asBooleanOrNull() ?: false,
            items = items,
        )
    }

    private fun parseOntologyObjectInstance(
        obj: JsonObject,
        fallbackNs: String,
        fallbackType: String,
    ): OntologyObjectInstance {
        val id = obj["id"]?.asStringOrNull().orEmpty()
        val lineageObj = obj["lineage"] as? JsonObject
        val lineage = lineageObj?.let {
            OntologyObjectLineage(
                sourceSystem = it["source_system"]?.asStringOrNull().orEmpty(),
                sourceTable = it["source_table"]?.asStringOrNull().orEmpty(),
                sourcePk = it["source_pk"]?.asStringOrNull().orEmpty(),
                syncedAt = it["synced_at"]?.asStringOrNull().orEmpty(),
            )
        }
        return OntologyObjectInstance(
            id = id,
            title = obj["title"]?.asStringOrNull().orEmpty(),
            namespace = obj["namespace"]?.asStringOrNull()?.ifBlank { fallbackNs } ?: fallbackNs,
            objectType = obj["object_type"]?.asStringOrNull()?.ifBlank { fallbackType } ?: fallbackType,
            uri = obj["uri"]?.asStringOrNull().orEmpty(),
            ontologyUri = obj["ontology_uri"]?.asStringOrNull().orEmpty(),
            backingKind = obj["backing_kind"]?.asStringOrNull().orEmpty(),
            backingUri = obj["backing_uri"]?.asStringOrNull().orEmpty(),
            properties = flattenJsonObject(obj["properties"] as? JsonObject),
            lineage = lineage,
            updatedAt = obj["updated_at"]?.asStringOrNull().orEmpty(),
        )
    }

    private fun decodeOntologyActionOutcome(
        raw: String,
        statusCode: Int,
        fallbackNs: String,
        fallbackAction: String,
    ): OntologyActionOutcome {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) {
            return OntologyActionOutcome(
                actionType = fallbackAction,
                namespace = fallbackNs,
                status = if (statusCode == 202) "pending_approval" else "succeeded",
                requiresApproval = statusCode == 202,
            )
        }
        val parsed = json.decodeFromString(OntologyActionOutcome.serializer(), trimmed)
        return if (parsed.status.isBlank() && statusCode == 202) {
            parsed.copy(status = "pending_approval", requiresApproval = true)
        } else {
            parsed
        }
    }

    private fun flattenJsonObject(obj: JsonObject?): Map<String, String> {
        if (obj == null) return emptyMap()
        return buildMap {
            for ((k, v) in obj) {
                val rendered = when (v) {
                    is JsonPrimitive -> v.contentOrNull.orEmpty()
                    is JsonArray -> v.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.joinToString(", ")
                    is JsonObject -> v.toString()
                }
                if (rendered.isNotBlank()) {
                    put(k, rendered)
                }
            }
        }
    }

    private fun JsonElement.asStringOrNull(): String? = (this as? JsonPrimitive)?.contentOrNull
    private fun JsonElement.asBooleanOrNull(): Boolean? = (this as? JsonPrimitive)?.booleanOrNull
    private fun JsonElement.asIntOrNull(): Int? = (this as? JsonPrimitive)?.intOrNull
    private fun JsonElement.asLongOrNull(): Long? = (this as? JsonPrimitive)?.longOrNull

    private class SingleFlightAuthGate {
        private val mutex = Mutex()
        val generation = AtomicLong(0L)
        @Volatile
        private var lastResult: Boolean = false

        suspend fun handleUnauthorized(
            seenGeneration: Long,
            action: suspend () -> Boolean,
        ): Boolean = mutex.withLock {
            if (generation.get() != seenGeneration) {
                return@withLock lastResult
            }
            val result = action()
            lastResult = result
            generation.incrementAndGet()
            result
        }
    }

    @Serializable
    private data class KbSearchRequestDto(
        val query: String,
        val q: String,
        val limit: Int,
    )

    @Serializable
    private data class KbDecideProposalRequestDto(
        val decision: String,
        val note: String? = null,
    )

    @Serializable
    private data class TableRecordQueryRequestDto(
        val search: String? = null,
        val limit: Int = 50,
        val offset: Int = 0,
    )

    @Serializable
    private data class CalendarFreeBusyRequestDto(
        @SerialName("calendar_ids")
        val calendarIds: List<String>? = null,
        val start: String,
        val end: String,
        val timezone: String,
    )

    @Serializable
    private data class OntologyObjectQueryRequestDto(
        val limit: Int = 50,
        val offset: Int = 0,
    )

    @Serializable
    private data class OntologyActionExecuteRequestDto(
        @SerialName("dry_run")
        val dryRun: Boolean = false,
        val parameters: JsonObject = JsonObject(emptyMap()),
    )

    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    }
}
