package dev.moduled.manager.ui

import android.app.Application
import android.content.res.Configuration
import dev.moduled.manager.R
import dev.moduled.ui.Formatters
import java.util.Locale
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class LocalizedUiTest {
    private fun context(language: String): android.content.Context {
        val app = RuntimeEnvironment.getApplication()
        val configuration = Configuration(app.resources.configuration)
        configuration.setLocale(Locale.forLanguageTag(language))
        return app.createConfigurationContext(configuration)
    }

    @Test fun russianScreensErrorsAndNotificationsResolve() {
        val context = context("ru-RU")
        assertEquals("Настройки", context.getString(R.string.screen_settings))
        assertEquals("Сохранить APK", context.getString(R.string.patcher_save_apk))
        assertTrue(context.getString(R.string.patcher_error_apk_corrupt).contains("целостности"))
        assertEquals("Остановлено на 42%", context.getString(R.string.patcher_stopped_at, 42))
        assertEquals("Доступно обновление менеджера", context.getString(R.string.notification_manager_title))
        assertEquals("Сборка записей: 12/34", context.getString(R.string.patcher_stage_entries, "12/34"))
    }

    @Test fun ukrainianIncludesSharedDialogsAndHumanReadableValues() {
        val context = context("uk-UA")
        assertEquals("Налаштування", context.getString(R.string.screen_settings))
        assertEquals("Поділитися APK", context.getString(R.string.patcher_share_apk))
        assertEquals("Скасувати", context.getString(dev.moduled.ui.R.string.moduled_action_cancel))
        assertEquals("щойно", Formatters.humanAge(context, 1000))
        assertEquals("2 хв тому", Formatters.humanAge(context, 120000))
        assertTrue(Formatters.sizeWithBytes(context, 1024).endsWith("(1024 байт)"))
    }

    @Test fun englishAndUnsupportedLanguagesUseEnglishFallback() {
        for (language in listOf("en-US", "de-DE")) {
            val context = context(language)
            assertEquals("Settings", context.getString(R.string.screen_settings))
            assertEquals("Save APK", context.getString(R.string.patcher_save_apk))
            assertEquals("Choose app language", context.getString(R.string.settings_language_choose))
            assertEquals("2 min ago", Formatters.humanAge(context, 120000))
        }
    }
}
