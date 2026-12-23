package com.overdrive.app.ui

import com.overdrive.app.ui.fragment.ProjectionAppListPolicy
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProjectionAppListPolicyTest {

    @Test
    fun failedFetchNeverReplacesExistingOrEmptyList() {
        assertFalse(ProjectionAppListPolicy.shouldReplaceAppList(listOf("com.autonavi.amapauto"), null))
        assertFalse(ProjectionAppListPolicy.shouldReplaceAppList(emptyList(), null))
    }

    @Test
    fun emptyFetchDoesNotWipeAlreadyLoadedApps() {
        assertFalse(
            ProjectionAppListPolicy.shouldReplaceAppList(
                listOf("com.autonavi.amapauto"),
                emptyList()
            )
        )
    }

    @Test
    fun emptyFetchAllowedForInitialEmptyState() {
        assertTrue(ProjectionAppListPolicy.shouldReplaceAppList(emptyList(), emptyList()))
    }

    @Test
    fun nonEmptyFetchReplacesCurrentList() {
        assertTrue(
            ProjectionAppListPolicy.shouldReplaceAppList(
                emptyList(),
                listOf("com.autonavi.amapauto")
            )
        )
        assertTrue(
            ProjectionAppListPolicy.shouldReplaceAppList(
                listOf("com.autonavi.amapauto"),
                listOf("com.netease.cloudmusic")
            )
        )
    }
}
