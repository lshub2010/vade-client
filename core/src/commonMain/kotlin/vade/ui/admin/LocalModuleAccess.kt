package vade.ui.admin

/** Only a pinned device owner supplies this capability. The installer UI exists on native JVM only. */
class LocalModuleAccess internal constructor(internal val client: AdminClient)
