package vade.ui.admin

import vade.ui.pages.real.RealSkillsSource
import vade.ui.pages.skills.SkillStatus
import vade.ui.pages.skills.SkillsState

/** The caller owns a new, empty HTTPS fixture. These bytes never come from a repository or external service. */
internal suspend fun verifySignedSkillFlow(owner: WorkspaceAdminAccess, current: () -> Boolean) {
    check(owner.address.startsWith("https://127.0.0.1:"))
    val api = owner.api
    val form = SkillInstallForm(checkNotNull(api.skillInstall), current = current)
    val name = "local-proof"
    val document = """
        ---
        name: $name
        description: Synthetic review document
        when_to_use: Only when reviewing the local fixture
        triggers: ["local-proof"]
        ---

        ## When to Use
        - Local verification.

        ## Procedure
        1. Read the first marker.

        ## Pitfalls
        - Do not run anything.

        ## Verification
        - Confirm the marker.
    """.trimIndent()
    fun <T> AdminResult<T>.expect(): T = checkNotNull((this as? AdminResult.Ok<T>)?.value) {
        "local skills fixture: ${this::class.simpleName}"
    }
    try {
        check(api.listSkills().expect().items.isEmpty())
        form.inspect(checkNotNull(SkillImport.document(document)))
        check(form.canPropose && form.preview?.name == name && form.preview?.conflict == false)
        check(api.listSkills().expect().items.isEmpty())
        form.propose()
        check(form.confirmation != null)
        form.confirm()
        val pending = checkNotNull(form.pending) { form.notice.orEmpty() }
        check(pending.revision == 0 && pending.status == "pending")
        check(api.listSkills().expect().items.single().status == "pending")
        val reviewed = api.getSkill(name).expect()
        check(reviewed.pending_revision == 0 && reviewed.pending_diff.orEmpty().contains("first marker"))
        val review = SkillReviewForm(checkNotNull(api.skillInstall), name, reviewed.pending_revision, current)
        review.load()
        check(review.canApprove && review.canReject)
        review.propose(true)
        check(review.decision != null && api.listSkills().expect().items.single().status == "pending")
        review.confirm()
        check(review.success)
        review.dispose()
        val approved = api.listSkills().expect().items.single()
        check(approved.status == "active" && approved.revision == 1)
        form.inspect(checkNotNull(SkillImport.document(document.replace("first marker", "second marker"))))
        check(form.canPropose && form.preview?.conflict == true)
        form.propose(); form.confirm()
        val proposed = checkNotNull(form.pending) { form.notice.orEmpty() }
        check(proposed.revision > approved.revision)
        val overlaid = api.getSkill(name).expect()
        check(overlaid.body.contains("first marker") && overlaid.pending_diff.orEmpty().contains("second marker"))
        check(overlaid.pending_revision == proposed.revision)
        val source = RealSkillsSource(api)
        source.refresh()
        source.setEnabled(name, false)
        check((source.skills.value as SkillsState.Loaded).skills.map { it.status }.toSet() ==
            setOf(SkillStatus.Disabled, SkillStatus.Pending))
        source.setEnabled(name, true)
        check((source.skills.value as SkillsState.Loaded).skills.map { it.status }.toSet() ==
            setOf(SkillStatus.Enabled, SkillStatus.Pending))
        val outdated = SkillReviewForm(checkNotNull(api.skillInstall), name, 0, current)
        outdated.load()
        check(outdated.detail == null && !outdated.canApprove)
        outdated.dispose()
        val fresh = SkillReviewForm(checkNotNull(api.skillInstall), name, proposed.revision, current)
        fresh.load()
        fresh.propose(false, "local test: keep first version")
        check(fresh.decision != null)
        fresh.confirm()
        check(fresh.success)
        fresh.dispose()
        val kept = api.getSkill(name).expect()
        check(kept.pending_revision == null && kept.body.contains("first marker") && kept.status == "active")
        println("Signed skills: preview, separate pending, r0 approval, independent toggle and reviewed update rejection")
    } finally {
        form.dispose()
    }
}
