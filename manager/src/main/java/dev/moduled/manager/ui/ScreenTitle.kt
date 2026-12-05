package dev.moduled.manager.ui

import android.content.Context
import android.graphics.Typeface
import android.text.Spannable
import android.text.SpannableString
import android.text.TextPaint
import android.text.style.MetricAffectingSpan
import androidx.annotation.FontRes
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.core.content.res.ResourcesCompat
import com.google.android.material.appbar.MaterialToolbar
import dev.moduled.manager.R

/** Local fonts for screen titles; body text keeps the current Material typography. */
internal val GoogleSansTitleFamily = titleFontFamily(R.font.google_sans)
internal val GoogleSansFlexTitleFamily = titleFontFamily(R.font.google_sans_flex)

@OptIn(ExperimentalTextApi::class)
private fun titleFontFamily(@FontRes resource: Int) = FontFamily(
    listOf(FontWeight.Normal, FontWeight.Medium, FontWeight.SemiBold, FontWeight.Bold).map { weight ->
        Font(
            resource,
            weight = weight,
            variationSettings = FontVariation.Settings(FontVariation.weight(weight.weight)),
        )
    },
)

internal data class TitleFontRun(val start: Int, val end: Int, val cyrillic: Boolean)

/** Choose by Unicode script, including mixed titles and Cyrillic combining marks. */
internal fun titleFontRuns(text: String): List<TitleFontRun> {
    if (text.isEmpty()) return emptyList()
    val runs = mutableListOf<TitleFontRun>()
    var start = 0
    var offset = 0
    var previousCyrillic = false
    while (offset < text.length) {
        val codePoint = text.codePointAt(offset)
        val script = Character.UnicodeScript.of(codePoint)
        val cyrillic = script == Character.UnicodeScript.CYRILLIC ||
            (script == Character.UnicodeScript.INHERITED && previousCyrillic)
        if (offset > start && cyrillic != previousCyrillic) {
            runs += TitleFontRun(start, offset, previousCyrillic)
            start = offset
        }
        previousCyrillic = cyrillic
        offset += Character.charCount(codePoint)
    }
    runs += TitleFontRun(start, text.length, previousCyrillic)
    return runs
}

internal fun screenTitleText(text: String): AnnotatedString = buildAnnotatedString {
    append(text)
    titleFontRuns(text).forEach { run ->
        addStyle(
            SpanStyle(fontFamily = if (run.cyrillic) GoogleSansTitleFamily else GoogleSansFlexTitleFamily),
            run.start,
            run.end,
        )
    }
}

/** Inherits each app bar's existing size, weight, color and collapsed/expanded style. */
@Composable
internal fun ScreenTitle(
    text: String,
    maxLines: Int = Int.MAX_VALUE,
    overflow: TextOverflow = TextOverflow.Clip,
) {
    Text(
        text = remember(text) { screenTitleText(text) },
        maxLines = maxLines,
        overflow = overflow,
    )
}

/** Apply the same per-script choice to screens using the native View toolbar. */
object ScreenTitleFonts {
    @JvmStatic
    fun applyTo(toolbar: MaterialToolbar) {
        toolbar.title = styledTitle(toolbar.context, toolbar.title ?: "")
    }

    internal fun styledTitle(context: Context, text: CharSequence): CharSequence {
        val result = SpannableString(text)
        titleFontRuns(text.toString()).forEach { run ->
            val resource = if (run.cyrillic) R.font.google_sans else R.font.google_sans_flex
            val typeface = requireNotNull(ResourcesCompat.getFont(context, resource))
            result.setSpan(TitleTypefaceSpan(typeface), run.start, run.end, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        return result
    }

    private class TitleTypefaceSpan(private val font: Typeface) : MetricAffectingSpan() {
        override fun updateDrawState(paint: TextPaint) = applyTypeface(paint)
        override fun updateMeasureState(paint: TextPaint) = applyTypeface(paint)

        private fun applyTypeface(paint: TextPaint) {
            val previous = paint.typeface
            paint.typeface = Typeface.create(font, previous?.weight ?: 400, previous?.isItalic ?: false)
        }
    }
}
