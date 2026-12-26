package com.fdbase.mobile.feature.tables

import com.fdbase.mobile.core.common.AppResult
import com.fdbase.mobile.core.model.CalendarFreeBusyResult
import com.fdbase.mobile.core.model.KbHealthOverview
import com.fdbase.mobile.core.model.KbProposalDecisionResult
import com.fdbase.mobile.core.model.KbProposalListResult
import com.fdbase.mobile.core.model.KbSearchHit
import com.fdbase.mobile.core.model.KbTaxonomyTerm
import com.fdbase.mobile.core.model.OntologyActionOutcome
import com.fdbase.mobile.core.model.OntologyObjectInstance
import com.fdbase.mobile.core.model.OntologyObjectQueryResult
import com.fdbase.mobile.core.model.OntologySchemaSummary
import com.fdbase.mobile.core.model.WorkspaceCalendarEvent
import com.fdbase.mobile.core.model.WorkspaceCalendarInfo
import com.fdbase.mobile.core.model.WorkspaceTableDetail
import com.fdbase.mobile.core.model.WorkspaceTableField
import com.fdbase.mobile.core.model.WorkspaceTableRecord
import com.fdbase.mobile.core.model.WorkspaceTableRecordQueryResult
import com.fdbase.mobile.core.model.WorkspaceTableSummary
import com.fdbase.mobile.core.model.WorkspaceTableView
import com.fdbase.mobile.core.network.ExpandedWorkspaceApiClient
import com.fdbase.mobile.core.network.ServerEndpoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
class TablesViewModelTest {
    private val testDispatcher = StandardTestDispatcher()
    private val endpoint = ServerEndpoint("srv_1", "https://tables.example.com")

    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @AfterEach
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `load selects first table, loads fields and records, toggles display mode, and inspects record`() = runTest {
        val vm = TablesViewModel(endpoint = endpoint, apiClient = FakeTablesApiClient())

        vm.load("ops")
        advanceUntilIdle()

        assertEquals("tbl_1", vm.uiState.value.selectedTableId)
        assertEquals(2, vm.uiState.value.fields.size)
        assertEquals(1, vm.uiState.value.records.size)
        assertEquals(TablesDisplayMode.CARDS, vm.uiState.value.displayMode)

        vm.toggleDisplayMode()
        assertEquals(TablesDisplayMode.COMPACT_GRID, vm.uiState.value.displayMode)

        vm.inspectRecord(vm.uiState.value.records.first())
        assertNotNull(vm.uiState.value.selectedRecord)
        vm.closeRecordInspector()
    }

    private class FakeTablesApiClient : ExpandedWorkspaceApiClient {
        override suspend fun listTables(endpoint: ServerEndpoint, spaceSlug: String) =
            AppResult.Success(listOf(WorkspaceTableSummary(id = "tbl_1", slug = "orders", name = "订单表")))

        override suspend fun getTableDetail(endpoint: ServerEndpoint, tableId: String) =
            AppResult.Success(
                WorkspaceTableDetail(
                    table = WorkspaceTableSummary(id = tableId, name = "订单表"),
                    fields = listOf(
                        WorkspaceTableField(id = "f1", fieldKey = "title", name = "名称", type = "text", position = 0),
                        WorkspaceTableField(id = "f2", fieldKey = "amount", name = "金额", type = "currency", position = 1),
                    ),
                    views = listOf(WorkspaceTableView(id = "v1", name = "全部", kind = "grid")),
                ),
            )

        override suspend fun queryTableRecords(endpoint: ServerEndpoint, tableId: String, search: String?, limit: Int, offset: Int) =
            AppResult.Success(
                WorkspaceTableRecordQueryResult(
                    items = listOf(
                        WorkspaceTableRecord(
                            id = "r1",
                            autoNumber = 1,
                            cells = mapOf("title" to "年度续约", "amount" to "12000"),
                        ),
                    ),
                    total = 1,
                ),
            )

        override suspend fun fetchKbHealth(endpoint: ServerEndpoint, spaceSlug: String) = AppResult.Success(KbHealthOverview())
        override suspend fun listKbTaxonomy(endpoint: ServerEndpoint, spaceSlug: String) = AppResult.Success(emptyList<KbTaxonomyTerm>())
        override suspend fun searchKb(endpoint: ServerEndpoint, spaceSlug: String, query: String, limit: Int) = AppResult.Success(emptyList<KbSearchHit>())
        override suspend fun listKbProposals(endpoint: ServerEndpoint, spaceSlug: String, status: String?, limit: Int) = AppResult.Success(KbProposalListResult())
        override suspend fun decideKbProposal(endpoint: ServerEndpoint, spaceSlug: String, proposalId: String, decision: String, note: String?) = AppResult.Success(KbProposalDecisionResult())
        override suspend fun listCalendars(endpoint: ServerEndpoint, spaceSlug: String?) = AppResult.Success(emptyList<WorkspaceCalendarInfo>())
        override suspend fun listCalendarEvents(endpoint: ServerEndpoint, spaceSlug: String?, startIso: String, endIso: String, timezone: String, limit: Int) = AppResult.Success(emptyList<WorkspaceCalendarEvent>())
        override suspend fun queryCalendarFreeBusy(endpoint: ServerEndpoint, calendarIds: List<String>, startIso: String, endIso: String, timezone: String) = AppResult.Success(CalendarFreeBusyResult())
        override suspend fun listOntologySchemas(endpoint: ServerEndpoint, spaceSlug: String) = AppResult.Success(emptyList<OntologySchemaSummary>())
        override suspend fun queryOntologyObjects(endpoint: ServerEndpoint, spaceSlug: String, namespace: String, objectType: String, limit: Int, offset: Int) = AppResult.Success(OntologyObjectQueryResult())
        override suspend fun getOntologyObject(endpoint: ServerEndpoint, spaceSlug: String, namespace: String, objectType: String, objectId: String) = error("unused")
        override suspend fun executeOntologyAction(endpoint: ServerEndpoint, spaceSlug: String, namespace: String, actionType: String, parameters: Map<String, String>, dryRun: Boolean, idempotencyKey: String?) = AppResult.Success(OntologyActionOutcome())
    }
}
