package dev.moduled.manager.ui

import dev.moduled.manager.R
import org.junit.Assert.*
import org.junit.Test

class SettingsNavigationTest {
    @Test fun everySectionHasOneDestinationAndItsOwnTitle() {
        assertEquals(6, SettingsSection.entries.size)
        assertEquals(6, SettingsSection.entries.map { it.route }.toSet().size)
        for (section in SettingsSection.entries) {
            assertEquals(section, SettingsSection.fromRoute(section.route))
            assertEquals(section.title, SettingsNavigation.title(section.route))
            assertEquals(1, SettingsNavigation.depth(section.route))
            assertEquals(SettingsNavigation.ROOT, SettingsNavigation.parent(section.route))
        }
    }

    @Test fun diagnosticsOpenedFromLogsReturnsThroughItsSection() {
        assertEquals(R.string.screen_diagnostics, SettingsNavigation.title(SettingsNavigation.LOG_DIAGNOSTICS))
        assertEquals(2, SettingsNavigation.depth(SettingsNavigation.LOG_DIAGNOSTICS))
        val parent = SettingsNavigation.parent(SettingsNavigation.LOG_DIAGNOSTICS)
        assertEquals(SettingsSection.LOGS.route, parent)
        assertEquals(SettingsNavigation.ROOT, SettingsNavigation.parent(parent))
    }

    @Test fun diagnosticsShortcutAndRootKeepTheirExistingBackBehavior() {
        assertEquals(SettingsNavigation.ROOT, SettingsNavigation.parent(SettingsNavigation.DIAGNOSTICS))
        assertEquals(R.string.screen_diagnostics, SettingsNavigation.title(SettingsNavigation.DIAGNOSTICS))
        assertEquals(1, SettingsNavigation.depth(SettingsNavigation.DIAGNOSTICS))
        assertEquals(0, SettingsNavigation.depth(SettingsNavigation.ROOT))
        assertEquals(R.string.screen_settings, SettingsNavigation.title(SettingsNavigation.ROOT))
        assertNull(SettingsSection.fromRoute("old-or-unknown-route"))
        assertEquals(R.string.screen_settings, SettingsNavigation.title("old-or-unknown-route"))
    }
}
