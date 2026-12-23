package com.overdrive.app.ui.fragment

internal object ProjectionAppListPolicy {
    /**
     * Decides whether a cluster-apps fetch result should replace the spinner's
     * currently loaded list.
     *
     * - `fetchedPackages == null` means the HTTP call timed out or failed:
     *   never wipe an already-populated picker.
     * - An empty fetched list while we already have apps is treated as a
     *   transient daemon startup/restart gap rather than every app being
     *   uninstalled on a BYD head unit.
     */
    @JvmStatic
    fun shouldReplaceAppList(
        currentPackages: List<String>,
        fetchedPackages: List<String>?
    ): Boolean {
        if (fetchedPackages == null) return false
        if (fetchedPackages.isEmpty() && currentPackages.isNotEmpty()) return false
        return true
    }
}
