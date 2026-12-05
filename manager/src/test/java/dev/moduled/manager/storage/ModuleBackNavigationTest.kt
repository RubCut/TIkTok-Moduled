package dev.moduled.manager.storage

import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.Role
import dev.moduled.manager.R
import dev.moduled.manager.TModulesApplication
import dev.moduled.manager.ui.MainActivity
import dev.moduled.manager.ui.SettingsSection
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

/** Exercises the real Compose screens locally, not an installed TikTok or device. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = TModulesApplication::class, qualifiers = "w411dp-h1600dp")
@LooperMode(LooperMode.Mode.PAUSED)
@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
class ModuleBackNavigationTest {
    private lateinit var activity: MainActivity
    private lateinit var controller: org.robolectric.android.controller.ActivityController<MainActivity>

    @Before fun setUp() {
        val app = RuntimeEnvironment.getApplication() as TModulesApplication
        val zip = TestModulePackage.buildValid(app.cacheDir, "back-test.zip", "test.navigation", "1", 1,
            "country=US\n".toByteArray())
        val installed = ModuleStore(app.modulesRoot()).install(InstallRequest.fromFile(zip).build())
        assertTrue(installed.errorMessage(), installed.isOk())
        controller = Robolectric.buildActivity(MainActivity::class.java).setup().visible()
        activity = controller.get()
        settle()
    }

    @After fun tearDown() {
        if (::controller.isInitialized) controller.pause().stop().destroy()
    }

    private fun settle() {
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
    }

    private fun roots(view: View): List<RootForTest> = when (view) {
        is RootForTest -> listOf(view)
        is ViewGroup -> (0 until view.childCount).flatMap { roots(view.getChildAt(it)) }
        else -> emptyList()
    }

    private fun flatten(node: SemanticsNode): List<SemanticsNode> =
        listOf(node) + node.children.flatMap(::flatten)

    private fun nodes(): List<SemanticsNode> = roots(activity.window.decorView).flatMap {
        it.measureAndLayoutForTest()
        flatten(it.semanticsOwner.rootSemanticsNode)
    }

    private fun texts() = nodes().flatMap { node ->
        node.config.getOrElse(SemanticsProperties.Text) { emptyList() }.map { it.text }
    }

    private fun click(label: String) {
        var node: SemanticsNode? = null
        await {
            val matches = nodes().filter { node ->
                node.config.contains(SemanticsActions.OnClick) && (
                    node.config.getOrElse(SemanticsProperties.Text) { emptyList() }.any { it.text == label } ||
                        node.config.getOrElse(SemanticsProperties.ContentDescription) { emptyList() }.contains(label))
            }
            // Start-screen choices can share labels with the navigation tabs.
            node = matches.firstOrNull { it.config.contains(SemanticsProperties.Role) && it.config[SemanticsProperties.Role] == Role.Tab }
                ?: matches.firstOrNull()
            node != null
        }
        assertTrue(node!!.config[SemanticsActions.OnClick].action!!.invoke())
        settle()
    }

    private fun await(condition: () -> Boolean) {
        val deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos()
        while (!condition() && System.nanoTime() < deadline) {
            settle()
            Thread.sleep(10) // Allow real Dispatchers.IO work to post to the paused main looper.
        }
        assertTrue("Condition not reached; visible text: ${texts()}", condition())
    }

    private fun openEditor() {
        click(activity.getString(R.string.screen_modules))
        click(activity.getString(R.string.screen_module_card))
        settle()
        click(activity.getString(R.string.card_open_editor))
        await { texts().contains(activity.getString(R.string.editor_save)) }
    }

    @Test fun toolbarAndSystemBackFollowTheCurrentTabAcrossRepeatedVisits() {
        openEditor()
        click(activity.getString(R.string.cd_back))
        await { texts().contains(activity.getString(R.string.card_open_editor)) }
        click(activity.getString(R.string.cd_back))
        assertTrue(texts().contains(activity.getString(R.string.modules_install_file)))
        assertFalse(activity.isFinishing)
        click(activity.getString(R.string.screen_module_card))
        click(activity.getString(R.string.card_open_editor))
        await { texts().contains(activity.getString(R.string.editor_save)) }
        activity.onBackPressedDispatcher.onBackPressed()
        settle()
        await { texts().contains(activity.getString(R.string.card_open_editor)) }
        activity.onBackPressedDispatcher.onBackPressed()
        settle()
        assertTrue(texts().contains(activity.getString(R.string.modules_install_file)))
        assertFalse(activity.isFinishing)

        // Keep these visits in one composition: the bug is a stale callback after
        // changing tabs, not navigation from a freshly constructed detail screen.
        click(activity.getString(R.string.screen_settings))
        click(activity.getString(R.string.settings_section_access))
        activity.onBackPressedDispatcher.onBackPressed()
        settle()
        await { texts().contains(activity.getString(R.string.settings_section_appearance)) }

        click(activity.getString(R.string.screen_modules))
        click(activity.getString(R.string.screen_module_card))
        click(activity.getString(R.string.card_open_editor))
        await { texts().contains(activity.getString(R.string.editor_save)) }
        click(activity.getString(R.string.screen_main))
        click(activity.getString(R.string.screen_modules))
        await { texts().contains(activity.getString(R.string.editor_save)) }
        click(activity.getString(R.string.cd_back))
        await { texts().contains(activity.getString(R.string.card_open_editor)) }
        activity.onBackPressedDispatcher.onBackPressed()
        settle()
        await { texts().contains(activity.getString(R.string.modules_install_file)) }
        assertFalse(activity.isFinishing)
        settingsSectionsKeepTheirDescriptionsAndNestedBackStack()
        reorganizedUpdateSwitchesPersistIndependently()
        selectStartScreenAndOpenNewSession()
    }

    private fun selectStartScreenAndOpenNewSession() {
        click(activity.getString(R.string.screen_settings))
        click(activity.getString(R.string.settings_section_behavior))
        await { texts().contains(activity.getString(R.string.settings_start_screen)) }
        val label = activity.getString(R.string.screen_modules)
        val choice = nodes().first { node ->
            node.config.contains(SemanticsProperties.Role) && node.config[SemanticsProperties.Role] == Role.RadioButton &&
                node.config.contains(SemanticsActions.OnClick) &&
                flatten(node).any { child -> child.config.getOrElse(SemanticsProperties.Text) { emptyList() }.any { it.text == label } }
        }
        assertTrue(choice.config[SemanticsActions.OnClick].action!!.invoke())
        settle()
        val app = RuntimeEnvironment.getApplication() as TModulesApplication
        assertTrue(app.settings().startScreen() == SettingsStore.StartScreen.MODULES)
        assertTrue(texts().contains(activity.getString(R.string.settings_section_behavior)))
        controller.pause().stop().destroy()
        controller = Robolectric.buildActivity(MainActivity::class.java).setup().visible()
        activity = controller.get()
        await { texts().contains(activity.getString(R.string.modules_install_file)) }
    }

    // Keep settings visits in the same Compose host as the existing tab/back regression.
    private fun settingsSectionsKeepTheirDescriptionsAndNestedBackStack() {
        click(activity.getString(R.string.screen_settings))
        for (section in SettingsSection.entries) {
            await { texts().contains(activity.getString(section.summary)) }
            click(activity.getString(section.title))
            assertTrue(texts().contains(activity.getString(section.title)))
            click(activity.getString(R.string.cd_back))
            await { texts().contains(activity.getString(R.string.settings_index_note)) }
        }
        click(activity.getString(R.string.settings_section_logs))
        await { texts().contains(activity.getString(R.string.settings_log_privacy_unavailable)) }
        assertTrue(texts().contains(activity.getString(R.string.settings_auto_copy_unavailable)))
        val disabled = nodes().filter { it.config.contains(SemanticsProperties.Disabled) }
        assertTrue(disabled.count { it.config.getOrElse(SemanticsProperties.Role) { Role.Button } == Role.RadioButton } >= 3)
        assertTrue(disabled.any { it.config.getOrElse(SemanticsProperties.Role) { Role.Button } == Role.Switch })
        click(activity.getString(R.string.screen_diagnostics))
        await { texts().contains(activity.getString(R.string.diagnostics_crash_coverage)) }
        activity.onBackPressedDispatcher.onBackPressed()
        settle()
        await { texts().contains(activity.getString(R.string.settings_log_privacy_unavailable)) }
        click(activity.getString(R.string.screen_diagnostics))
        click(activity.getString(R.string.action_close))
        await { texts().contains(activity.getString(R.string.settings_log_privacy_unavailable)) }
        activity.onBackPressedDispatcher.onBackPressed()
        settle()
        await { texts().contains(activity.getString(R.string.settings_index_note)) }
        assertFalse(activity.isFinishing)
    }

    private fun reorganizedUpdateSwitchesPersistIndependently() {
        val settings = (activity.application as TModulesApplication).settings()
        val managerChecks = settings.autoCheckUpdates()
        val moduleChecks = settings.notifyModuleUpdates()
        val tikTokChecks = settings.notifyTikTokUpdates()
        val catalogRefresh = settings.autoRefreshCatalog()
        click(activity.getString(R.string.screen_settings))
        click(activity.getString(R.string.settings_section_updates))
        await { texts().contains(activity.getString(R.string.settings_updates_independent_note)) }
        click(activity.getString(R.string.settings_auto_updates))
        click(activity.getString(R.string.settings_auto_catalog))
        assertTrue(settings.autoCheckUpdates() != managerChecks)
        assertTrue(settings.autoRefreshCatalog() != catalogRefresh)
        assertTrue(settings.notifyModuleUpdates() == moduleChecks)
        assertTrue(settings.notifyTikTokUpdates() == tikTokChecks)
        click(activity.getString(R.string.cd_back))
        click(activity.getString(R.string.settings_notifications))
        click(activity.getString(R.string.notifications_modules))
        assertTrue(settings.notifyModuleUpdates() != moduleChecks)
        assertTrue(settings.notifyTikTokUpdates() == tikTokChecks)
        assertTrue(settings.autoCheckUpdates() != managerChecks)
        click(activity.getString(R.string.cd_back))
        click(activity.getString(R.string.settings_section_updates))
        click(activity.getString(R.string.settings_auto_updates))
        assertTrue(settings.autoCheckUpdates() == managerChecks)
        assertTrue(settings.autoRefreshCatalog() != catalogRefresh)
        click(activity.getString(R.string.cd_back))
        await { texts().contains(activity.getString(R.string.settings_index_note)) }
    }
}
