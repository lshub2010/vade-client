package vade.ui.admin

/** A specific authenticated owner. Rebinding replaces this instance, not the data socket. */
class WorkspaceAdminAccess internal constructor(
    val address: String,
    val deviceId: String?,
    val api: AdminApi,
)
