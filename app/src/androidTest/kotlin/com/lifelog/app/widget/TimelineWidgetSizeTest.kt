package com.lifelog.app.widget

import android.appwidget.AppWidgetHostView
import android.content.Context
import android.os.Build
import android.os.Parcel
import android.view.View
import android.view.ViewGroup
import android.widget.RemoteViews
import android.widget.TextView
import androidx.glance.GlanceId
import androidx.glance.GlanceTheme
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.compose
import androidx.glance.appwidget.provideContent
import androidx.glance.material3.ColorProviders
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lifelog.app.domain.WidgetRowBudget
import com.lifelog.app.domain.WidgetRows
import com.lifelog.app.domain.model.EventEntry
import com.lifelog.app.domain.model.EventField
import com.lifelog.app.domain.model.FieldType
import com.lifelog.app.domain.model.FieldValue
import com.lifelog.app.ui.theme.DarkColorScheme
import com.lifelog.app.ui.theme.LightColorScheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Holds [WidgetRowBudget]'s estimate against the updates Glance really builds: a full Timeline
 * widget must stay small enough to reach the launcher.
 */
@RunWith(AndroidJUnit4::class)
class TimelineWidgetSizeTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    /** The widget's content with given rows, at the widget's own sizes. */
    private class Filled(private val rows: WidgetRows, private val filterMode: String) : GlanceAppWidget() {
        override val sizeMode: SizeMode = TimelineWidget().sizeMode
        override suspend fun provideGlance(context: Context, id: GlanceId) = provideContent {
            GlanceTheme(colors = ColorProviders(light = LightColorScheme, dark = DarkColorScheme)) {
                TimelineWidgetContent(rows, filterMode, "Portfolio", "Finance", 1L, COLOR, "star")
            }
        }
    }

    private fun fitted(fieldCount: Int, note: String, filterMode: String, entryCount: Int = 50): WidgetRows {
        val fields = List(fieldCount) {
            EventField(id = it + 1L, eventTypeId = 1, name = "Field $it", type = FieldType.NUMERIC, unit = "kg")
        }
        val entries = List(entryCount) { i ->
            EventEntry(
                id = (entryCount - i).toLong(),
                eventTypeId = 1,
                eventTypeName = "Portfolio",
                eventTypeCategory = "Finance",
                eventTypeColor = COLOR,
                fieldValues = fields.associate { it.id to FieldValue.Numeric(i + it.id / 100.0) },
                note = note
            )
        }
        return TimelineWidget.fitRows(entries, mapOf(1L to fields), filterMode)
    }

    private fun compose(rows: WidgetRows, filterMode: String): RemoteViews =
        runBlocking { Filled(rows, filterMode).compose(context) }

    private fun assertFits(fieldCount: Int, note: String = "ok") {
        // Android 12 and older do not send the rows in the update.
        assumeTrue(Build.VERSION.SDK_INT > Build.VERSION_CODES.S)
        for (mode in listOf(TimelineWidget.FILTER_ALL, TimelineWidget.FILTER_TAG, TimelineWidget.FILTER_EVENT)) {
            val rows = fitted(fieldCount, note, mode)
            val parcel = Parcel.obtain()
            val size = try {
                compose(rows, mode).writeToParcel(parcel, 0)
                parcel.dataSize()
            } finally {
                parcel.recycle()
            }
            val what = "$mode, $fieldCount fields: ${rows.rows.size} rows, $size bytes"
            assertTrue(what, size <= WidgetRowBudget.MAX_UPDATE_BYTES)
            // And not far under it, or entries that fit are left out.
            assertTrue(what, rows.rows.size == 50 || size > WidgetRowBudget.MAX_UPDATE_BYTES * 3 / 4)
        }
    }

    @Test fun twoFields() = assertFits(2)
    @Test fun threeFields() = assertFits(3)
    @Test fun tenFields() = assertFits(10)
    @Test fun veryManyFields() = assertFits(60)
    @Test fun longLatinNotes() = assertFits(2, "A long note. ".repeat(200))
    @Test fun longBengaliNotes() = assertFits(2, "\u0995\u09BE\u099C ".repeat(500))
    @Test fun longEmojiNotes() = assertFits(2, "\uD83D\uDE00".repeat(500))

    /** Glance draws ten children of a Column and drops the rest without a word. */
    @Test
    fun everyFieldAndTheNoteAreDrawn() {
        assumeTrue(Build.VERSION.SDK_INT > Build.VERSION_CODES.S)
        val mode = TimelineWidget.FILTER_ALL
        val remoteViews = compose(fitted(WidgetRowBudget.MAX_LINES, "the note", mode, entryCount = 1), mode)
        val texts = mutableListOf<String>()
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val host = AppWidgetHostView(context) // the only parent a widget list fills itself in
            val view = remoteViews.apply(context, host)
            host.addView(view)
            host.measure(
                View.MeasureSpec.makeMeasureSpec(1_000, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(20_000, View.MeasureSpec.EXACTLY)
            )
            host.layout(0, 0, 1_000, 20_000)
            collectTexts(host, texts)
        }
        val expected = List(WidgetRowBudget.MAX_LINES) { "Field $it" } + "the note"
        assertEquals(expected, texts.filter { it in expected })
    }

    private fun collectTexts(view: View, into: MutableList<String>) {
        if (view is TextView) into += view.text.toString()
        if (view is ViewGroup) for (i in 0 until view.childCount) collectTexts(view.getChildAt(i), into)
    }

    private companion object {
        const val COLOR = -8336444
    }
}
