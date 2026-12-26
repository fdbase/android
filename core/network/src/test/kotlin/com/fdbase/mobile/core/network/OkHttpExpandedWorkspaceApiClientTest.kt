package com.fdbase.mobile.core.network

import com.fdbase.mobile.core.common.AppResult
import com.fdbase.mobile.core.common.ErrorRecoveryAction
import com.fdbase.mobile.core.security.ServerCredentials
import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.Headers.Companion.headersOf
import okhttp3.OkHttpClient
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

class OkHttpExpandedWorkspaceApiClientTest {

    private lateinit var server: MockWebServer
    private lateinit var vault: InMemoryCredentialVault
    private lateinit var client: OkHttpExpandedWorkspaceApiClient
    private lateinit var endpoint: ServerEndpoint

    @BeforeEach
    fun setUp() {
        server = MockWebServer()
        server.start()
        vault = InMemoryCredentialVault()
        client = OkHttpExpandedWorkspaceApiClient(
            httpClient = OkHttpClient(),
            credentialVault = vault,
        )
        endpoint = ServerEndpoint(
            serverId = "srv_1",
            baseUrl = server.url("/").toString().trimEnd('/'),
        )
    }

    @AfterEach
    fun tearDown() {
        server.close()
    }

    private fun jsonResponse(code: Int, body: String): MockResponse = MockResponse(
        code = code,
        headers = headersOf("Content-Type", "application/json"),
        body = body,
    )

    @Test
    fun `KB endpoints parse health, taxonomy, search, proposals, and decide cleanly`() = runTest {
        vault.saveCredentials(endpoint.serverId, ServerCredentials(bearerToken = "tok_kb"))

        server.enqueue(
            jsonResponse(
                200,
                """{"space_slug":"eng","total_docs":24,"published_docs":20,"freshness_rate":92,"pending_proposals_count":2}""",
            ),
        )
        val health = client.fetchKbHealth(endpoint, "eng")
        assertTrue(health is AppResult.Success)
        assertEquals(92, (health as AppResult.Success).value.freshnessRate)
        val req1 = server.takeRequest()
        assertEquals("GET", req1.method)
        assertEquals("/api/v1/spaces/eng/kb/health", req1.target)
        assertEquals("Bearer tok_kb", req1.headers["Authorization"])

        server.enqueue(
            jsonResponse(
                200,
                """{"space":"eng","items":[{"id":"tax_1","slug":"runbooks","name":"运维手册","sort_order":1}]}""",
            ),
        )
        val taxonomy = client.listKbTaxonomy(endpoint, "eng")
        assertEquals(1, (taxonomy as AppResult.Success).value.size)
        assertEquals("/api/v1/spaces/eng/kb/taxonomy", server.takeRequest().target)

        server.enqueue(
            jsonResponse(
                200,
                """{"query":"deploy","items":[{"chunk_id":"c1","heading_path":"Deploy > Canary","snippet":"Use canary rollout","source_uri":"fdb://eng/files/deploy.md","score":0.95}]}""",
            ),
        )
        val hits = client.searchKb(endpoint, "eng", "deploy", limit = 10)
        assertEquals(1, (hits as AppResult.Success).value.size)
        val searchReq = server.takeRequest()
        assertEquals("POST", searchReq.method)
        assertEquals("/api/v1/spaces/eng/kb/search", searchReq.target)

        server.enqueue(
            jsonResponse(
                200,
                """{"space_slug":"eng","total":1,"pending_count":1,"proposals":[{"id":"prop_1","title":"补充发布回滚步骤","status":"pending","risk_level":"l1","target_rel_path":"docs/release.md"}]}""",
            ),
        )
        val proposals = client.listKbProposals(endpoint, "eng")
        assertEquals(1, (proposals as AppResult.Success).value.pendingCount)
        assertTrue(server.takeRequest().target.startsWith("/api/v1/spaces/eng/kb/proposals"))

        server.enqueue(
            jsonResponse(
                200,
                """{"applied":true,"conflict":false,"proposal":{"id":"prop_1","status":"approved"}}""",
            ),
        )
        val decided = client.decideKbProposal(endpoint, "eng", "prop_1", "approved", "LGTM")
        assertTrue((decided as AppResult.Success).value.applied)
        assertEquals("/api/v1/spaces/eng/kb/proposals/prop_1/decide", server.takeRequest().target)
    }

    @Test
    fun `Tables endpoints parse table list, detail fields+views, and queried records`() = runTest {
        vault.saveCredentials(endpoint.serverId, ServerCredentials(bearerToken = "tok_tbl"))

        server.enqueue(
            jsonResponse(
                200,
                """{"items":[{"id":"tbl_1","slug":"orders","name":"订单台账","description":"月度订单"}]}""",
            ),
        )
        val tables = client.listTables(endpoint, "sales")
        assertEquals("订单台账", (tables as AppResult.Success).value.first().name)
        assertEquals("/api/v1/spaces/sales/tables", server.takeRequest().target)

        server.enqueue(
            jsonResponse(
                200,
                """{"table":{"id":"tbl_1","name":"订单台账"},"fields":[{"id":"f1","field_key":"customer","name":"客户","type":"text","position":0},{"id":"f2","field_key":"amount","name":"金额","type":"currency","position":1}],"views":[{"id":"v1","name":"全部订单","kind":"grid","position":0}]}""",
            ),
        )
        val detail = client.getTableDetail(endpoint, "tbl_1")
        assertEquals(2, (detail as AppResult.Success).value.fields.size)
        assertEquals(1, detail.value.views.size)
        assertEquals("/api/v1/tables/tbl_1", server.takeRequest().target)

        server.enqueue(
            jsonResponse(
                200,
                """{"total":1,"items":[{"id":"rec_1","auto_number":101,"data":{"customer":"星河科技","amount":4800},"computed":{}}]}""",
            ),
        )
        val records = client.queryTableRecords(endpoint, "tbl_1", search = "星河")
        assertEquals("4800", (records as AppResult.Success).value.items.first().cells["amount"])
        assertEquals("/api/v1/tables/tbl_1/records/query", server.takeRequest().target)
    }

    @Test
    fun `Calendar endpoints parse events, freebusy, and degrade gracefully on 404 or 501`() = runTest {
        vault.saveCredentials(endpoint.serverId, ServerCredentials(bearerToken = "tok_cal"))

        server.enqueue(
            jsonResponse(
                200,
                """{"calendars":[{"id":"cal_1","name":"研发日程","color_token":"accent","timezone":"Asia/Shanghai"}]}""",
            ),
        )
        val cals = client.listCalendars(endpoint, "eng")
        assertEquals("研发日程", (cals as AppResult.Success).value.first().name)
        assertEquals("/api/v1/ext/routes/workspace-calendar/calendars?space_slug=eng", server.takeRequest().target)

        server.enqueue(
            jsonResponse(
                200,
                """{"events":[{"id":"ev_1","occurrence_id":"occ_1","calendar_id":"cal_1","title":"架构评审","start_utc":"2026-12-26T02:00:00Z","end_utc":"2026-12-26T03:00:00Z"}]}""",
            ),
        )
        val events = client.listCalendarEvents(
            endpoint = endpoint,
            spaceSlug = "eng",
            startIso = "2026-12-26T00:00:00Z",
            endIso = "2026-12-27T00:00:00Z",
            timezone = "Asia/Shanghai",
        )
        assertEquals("架构评审", (events as AppResult.Success).value.first().title)
        assertTrue(server.takeRequest().target.startsWith("/api/v1/ext/routes/workspace-calendar/events"))

        server.enqueue(
            jsonResponse(
                200,
                """{"start":"2026-12-26T00:00:00Z","end":"2026-12-27T00:00:00Z","timezone":"Asia/Shanghai","merged_busy":[{"start_utc":"2026-12-26T02:00:00Z","end_utc":"2026-12-26T03:00:00Z"}]}""",
            ),
        )
        val fb = client.queryCalendarFreeBusy(
            endpoint = endpoint,
            calendarIds = listOf("cal_1"),
            startIso = "2026-12-26T00:00:00Z",
            endIso = "2026-12-27T00:00:00Z",
            timezone = "Asia/Shanghai",
        )
        assertEquals(1, (fb as AppResult.Success).value.mergedBusy.size)
        assertEquals("/api/v1/ext/routes/workspace-calendar/freebusy", server.takeRequest().target)

        // 404 plugin not installed fallback
        server.enqueue(jsonResponse(404, """{"code":"not_found"}"""))
        val missing = client.listCalendars(endpoint, "eng")
        assertTrue(missing is AppResult.Failure)
        val err = (missing as AppResult.Failure).error
        assertEquals(ErrorRecoveryAction.CONTACT_ADMIN, err.recoveryAction)
        assertTrue(err.diagnostic.orEmpty().contains(ExpandedWorkspaceApiClient.CALENDAR_PLUGIN_UNAVAILABLE_DIAGNOSTIC))
    }

    @Test
    fun `Ontology endpoints parse schemas, objects, and action execution with Idempotency-Key`() = runTest {
        vault.saveCredentials(endpoint.serverId, ServerCredentials(bearerToken = "tok_ont"))

        server.enqueue(
            jsonResponse(
                200,
                """{"items":[{"id":"sch_1","namespace":"crm","space_slug":"sales","version":2,"effective_schema":{"object_types":[{"name":"Customer","display_name":"客户","properties":[{"name":"tier","type":"string"}]}],"action_types":[{"name":"upgrade_tier","display_name":"升级等级","risk_level":"l2","target_object_type":"Customer","parameters":[{"name":"tier","type":"string","required":true}]}]}}]}""",
            ),
        )
        val schemas = client.listOntologySchemas(endpoint, "sales")
        val schema = (schemas as AppResult.Success).value.first()
        assertEquals("crm", schema.namespace)
        assertEquals("Customer", schema.objectTypes.first().name)
        assertTrue(schema.actionTypes.first().isHighRisk)
        assertEquals("/api/v1/ontology/spaces/sales/schemas", server.takeRequest().target)

        server.enqueue(
            jsonResponse(
                200,
                """{"namespace":"crm","object_type":"Customer","total":1,"items":[{"id":"cust_1","title":"北辰制造","properties":{"tier":"Pro"}}]}""",
            ),
        )
        val objects = client.queryOntologyObjects(endpoint, "sales", "crm", "Customer")
        assertEquals("北辰制造", (objects as AppResult.Success).value.items.first().title)
        assertEquals("/api/v1/ontology/spaces/sales/namespaces/crm/objects/Customer/query", server.takeRequest().target)

        server.enqueue(
            jsonResponse(
                200,
                """{"id":"cust_1","title":"北辰制造","properties":{"tier":"Pro"},"lineage":{"source_system":"erp","source_table":"customers"}}""",
            ),
        )
        val detail = client.getOntologyObject(endpoint, "sales", "crm", "Customer", "cust_1")
        assertEquals("erp", (detail as AppResult.Success).value.lineage?.sourceSystem)
        assertEquals("/api/v1/ontology/spaces/sales/namespaces/crm/objects/Customer/cust_1", server.takeRequest().target)

        server.enqueue(
            jsonResponse(
                202,
                """{"execution_id":"exec_1","status":"pending_approval","requires_approval":true,"approval_id":"apr_42"}""",
            ),
        )
        val exec = client.executeOntologyAction(
            endpoint = endpoint,
            spaceSlug = "sales",
            namespace = "crm",
            actionType = "upgrade_tier",
            parameters = mapOf("tier" to "Enterprise"),
            dryRun = false,
            idempotencyKey = "idem_123",
        )
        assertTrue((exec as AppResult.Success).value.isPendingApproval)
        assertEquals("apr_42", exec.value.approvalId)
        val execReq = server.takeRequest()
        assertEquals("/api/v1/ontology/spaces/sales/namespaces/crm/actions/upgrade_tier/execute", execReq.target)
        assertEquals("idem_123", execReq.headers["Idempotency-Key"])
    }

    @Test
    fun `path traversal segments are rejected fail-closed before HTTP call`() = runTest {
        val res = client.fetchKbHealth(endpoint, "../secret")
        assertTrue(res is AppResult.Failure)
        assertEquals(0, server.requestCount)
    }
}
