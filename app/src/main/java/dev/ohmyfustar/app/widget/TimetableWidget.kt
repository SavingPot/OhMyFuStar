package dev.ohmyfustar.app.widget

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.action.actionStartActivity
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.updateAll
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.width
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.ohmyfustar.app.MainActivity
import dev.ohmyfustar.app.R
import dev.ohmyfustar.app.data.AppPrefs
import dev.ohmyfustar.app.data.Course
import dev.ohmyfustar.app.data.PERIOD_TIMES
import dev.ohmyfustar.app.data.WEEKDAY_CN
import dev.ohmyfustar.app.data.parseTimetable
import java.time.LocalDate
import java.time.temporal.ChronoUnit

/** Today's courses, shared between the widget and its update path. */
data class WidgetData(
    val week: Int,
    val weekday: Int,
    val date: LocalDate,
    val courses: List<Course>,
)

fun loadWidgetData(context: Context): WidgetData {
    val today = LocalDate.now()
    val prefs = AppPrefs.get(context)
    val raw = prefs.getString("cache_json", null)
    val week1 = prefs.getString("cache_week1", null)
        ?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
    val timetable = raw?.let { runCatching { parseTimetable(it) }.getOrNull() }
    if (timetable == null || week1 == null) {
        return WidgetData(0, today.dayOfWeek.value, today, emptyList())
    }
    val week = (ChronoUnit.WEEKS.between(week1, today).toInt() + 1).coerceIn(1, 30)
    val courses = timetable.courses
        .filter { it.weekday == today.dayOfWeek.value && week in it.weeks }
        .sortedBy { it.startPeriod }
    return WidgetData(week, today.dayOfWeek.value, today, courses)
}

class TimetableWidget : GlanceAppWidget() {
    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val data = loadWidgetData(context)
        provideContent { WidgetContent(data) }
    }
}

class TimetableWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = TimetableWidget()
}

@Composable
private fun WidgetContent(data: WidgetData) {
    val text = ColorProvider(R.color.widget_text)
    val muted = ColorProvider(R.color.widget_muted)
    Column(
        modifier = GlanceModifier
            .fillMaxSize()
            .background(ColorProvider(R.color.widget_bg))
            .padding(12.dp)
            .clickable(actionStartActivity<MainActivity>()),
    ) {
        Row(verticalAlignment = Alignment.Vertical.CenterVertically) {
            Text(
                if (data.week > 0) "第 ${data.week} 周" else "课表",
                style = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.Bold, color = text),
            )
            if (data.week > 0) {
                val date = "%02d/%02d".format(data.date.monthValue, data.date.dayOfMonth)
                Text(
                    "  ${WEEKDAY_CN[data.weekday]} $date",
                    style = TextStyle(fontSize = 11.sp, color = muted),
                )
            }
        }
        Spacer(GlanceModifier.height(6.dp))
        if (data.courses.isEmpty()) {
            Text(
                if (data.week > 0) "今天没有课" else "打开 App 导入 token",
                style = TextStyle(fontSize = 12.sp, color = muted),
            )
        } else {
            data.courses.take(5).forEach { course ->
                Row(
                    modifier = GlanceModifier.fillMaxWidth().padding(top = 2.dp),
                    verticalAlignment = Alignment.Vertical.CenterVertically,
                ) {
                    Text(
                        PERIOD_TIMES.getOrNull(course.startPeriod - 1)?.first.orEmpty(),
                        modifier = GlanceModifier.width(42.dp),
                        style = TextStyle(fontSize = 11.sp, color = muted),
                    )
                    Text(
                        course.name,
                        maxLines = 1,
                        style = TextStyle(fontSize = 12.sp, color = text),
                    )
                    if (course.room.isNotBlank()) {
                        Text(
                            course.room,
                            maxLines = 1,
                            style = TextStyle(fontSize = 10.sp, color = muted),
                        )
                    }
                }
            }
        }
    }
}