package vade.android.integration

import vade.ui.admin.AdminApi
import vade.ui.admin.AdminResult
import vade.ui.admin.MemoryQuery

/** Rebinding an admin must not tear down a streaming conversation. Never retry a write to a
 * different endpoint: resolve the owner once and discard responses from a retired binding. */
internal class CurrentAdmin(private val current: () -> AdminApi?) : AdminApi {
    override val writable: Boolean get() = current()?.writable == true

    private suspend fun <T> call(block: suspend (AdminApi) -> AdminResult<T>): AdminResult<T> {
        val owner = current() ?: return AdminResult.Unauthorized
        val response = block(owner)
        return if (owner === current()) response else AdminResult.Unauthorized
    }

    override suspend fun listSkills() = call { it.listSkills() }
    // Document upload must stay pinned to the exact owner displayed by the skill screen.
    // Do not expose preview through this dynamic chat adapter.
    override suspend fun getSkill(name: String) = call { it.getSkill(name) }
    override suspend fun setSkillStatus(name: String, status: String) = call { it.setSkillStatus(name, status) }
    override suspend fun approveSkill(name: String, revision: Int) = call { it.approveSkill(name, revision) }
    override suspend fun rejectSkill(name: String, revision: Int, reason: String) =
        call { it.rejectSkill(name, revision, reason) }
    override suspend fun rollbackSkill(name: String, toRevision: Int) = call { it.rollbackSkill(name, toRevision) }
    override suspend fun listMemory(query: MemoryQuery) = call { it.listMemory(query) }
    override suspend fun promoteMemory(id: String) = call { it.promoteMemory(id) }
    override suspend fun archiveMemory(id: String, reason: String) = call { it.archiveMemory(id, reason) }
    override suspend fun restoreMemory(id: String) = call { it.restoreMemory(id) }
}
