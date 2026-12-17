package dev.ohmyfustar.app.data

data class Course(
    val name: String,
    val weekday: Int,
    val startPeriod: Int,
    val endPeriod: Int,
    val weeks: List<Int>,
    val room: String,
    val teacher: String,
    val className: String,
    val adjusted: Boolean = false,
    val adjustNote: String = "",
)

data class Timetable(
    val student: String,
    val year: String,
    val term: String,
    val weekDates: List<String>,
    val courses: List<Course>,
)

val PERIOD_TIMES: List<Pair<String, String>> = listOf(
    "08:20" to "09:05",
    "09:15" to "10:00",
    "10:20" to "11:05",
    "11:15" to "12:00",
    "14:00" to "14:45",
    "14:55" to "15:40",
    "15:50" to "16:35",
    "16:45" to "17:30",
    "18:30" to "19:15",
    "19:25" to "20:10",
    "20:20" to "21:05",
    "21:15" to "22:00",
)

val WEEKDAY_CN = listOf("", "周一", "周二", "周三", "周四", "周五", "周六", "周日")

fun parseWeeks(zcd: String): List<Int> {
    val result = sortedSetOf<Int>()
    val cleaned = zcd.replace("周", "").replace("第", "")
        .replace("(", "").replace(")", "")
        .replace("（", "").replace("）", "")
    val range = Regex("""^(\d+)-(\d+)([单双])?$""")
    val single = Regex("""^(\d+)([单双])?$""")
    for (raw in cleaned.split(',', '，', '、')) {
        val token = raw.trim()
        if (token.isEmpty()) continue
        val m = range.find(token)
        if (m != null) {
            val a = m.groupValues[1].toInt()
            val b = m.groupValues[2].toInt()
            val parity = m.groupValues[3]
            for (w in a..b) {
                if (parity == "单" && w % 2 == 0) continue
                if (parity == "双" && w % 2 == 1) continue
                result.add(w)
            }
            continue
        }
        val s = single.find(token)
        if (s != null) result.add(s.groupValues[1].toInt())
    }
    return result.toList()
}

fun timeRange(course: Course): String {
    val start = PERIOD_TIMES.getOrNull(course.startPeriod - 1)?.first ?: ""
    val end = PERIOD_TIMES.getOrNull(course.endPeriod - 1)?.second ?: ""
    return "$start-$end"
}