package dev.moduled.manager.ui

import android.app.Application
import android.graphics.Typeface
import android.text.Spanned
import android.text.TextPaint
import android.text.style.MetricAffectingSpan
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.ResourceFont
import androidx.compose.ui.unit.Density
import dev.moduled.manager.R
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class ScreenTitleTest {
    @Test fun englishTitleUsesGoogleSansFlex() {
        val title = screenTitleText("Settings")
        assertEquals("Settings", title.text)
        assertEquals(GoogleSansFlexTitleFamily, title.spanStyles.single().item.fontFamily)
    }

    @Test fun russianAndUkrainianTitlesUseGoogleSans() {
        for (text in listOf("Настройки", "Обновления", "Діагностика", "Дозволи", "ҐЄІЇґєіїЁё")) {
            val title = screenTitleText(text)
            assertEquals(text, title.text)
            assertEquals(GoogleSansTitleFamily, title.spanStyles.single().item.fontFamily)
        }
    }

    @Test fun mixedTitlesSelectTheFontForEachScript() {
        val text = "Модули TikTok — Каталог"
        val title = screenTitleText(text)
        assertEquals(text, title.text)
        assertEquals(listOf("Модули", " TikTok — ", "Каталог"), title.spanStyles.map { text.substring(it.start, it.end) })
        assertEquals(listOf(GoogleSansTitleFamily, GoogleSansFlexTitleFamily, GoogleSansTitleFamily), title.spanStyles.map { it.item.fontFamily })
    }

    @Test fun combiningMarksAndSupplementaryCharactersKeepValidRanges() {
        val text = "И\u0306 🧩 TikTok"
        val runs = titleFontRuns(text)
        assertEquals(TitleFontRun(0, 2, true), runs.first())
        assertEquals(TitleFontRun(2, text.length, false), runs.last())
        assertTrue(titleFontRuns("").isEmpty())
    }

    @Test
    @OptIn(ExperimentalTextApi::class)
    fun variableFontsDeclareTheExistingTitleWeights() {
        for ((family, resource) in listOf(GoogleSansTitleFamily to R.font.google_sans, GoogleSansFlexTitleFamily to R.font.google_sans_flex)) {
            val fonts = family as androidx.compose.ui.text.font.FontListFontFamily
            assertEquals(listOf(FontWeight.Normal, FontWeight.Medium, FontWeight.SemiBold, FontWeight.Bold), fonts.fonts.map { it.weight })
            assertTrue(fonts.fonts.all { (it as ResourceFont).resId == resource })
            for (font in fonts.fonts) {
                val settings = (font as ResourceFont).variationSettings.settings
                val weight = settings.single { it.axisName == "wght" }
                assertEquals(font.weight.weight.toFloat(), weight.toVariationValue(Density(1f)), 0f)
            }
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun nativeToolbarTitlesUseTheSameScriptRunsAndKeepBoldWeight() {
        val context = RuntimeEnvironment.getApplication()
        val text = "Модули TikTok"
        val styled = ScreenTitleFonts.styledTitle(context, text) as Spanned
        assertEquals(text, styled.toString())
        val spans = styled.getSpans(0, styled.length, MetricAffectingSpan::class.java)
        assertEquals(2, spans.size)
        assertEquals("Модули", styled.subSequence(styled.getSpanStart(spans[0]), styled.getSpanEnd(spans[0])).toString())
        val paint = TextPaint().apply { typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD) }
        spans[0].updateMeasureState(paint)
        assertEquals(700, paint.typeface.weight)
        spans[1].updateDrawState(paint)
        assertEquals(700, paint.typeface.weight)
    }
}
