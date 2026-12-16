package dev.ohmyfustar.app.data

import android.util.Log
import java.io.IOException
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.concurrent.TimeUnit
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject

const val TIMETABLE_ENDPOINT =
    "https://jwglxt.fjnu.edu.cn/jwglxt/kbcx/xskbcxMobile_cxXsgrkb.html"

private const val TIMETABLE_PAGE =
    "https://jwglxt.fjnu.edu.cn/jwglxt/kbcx/xskbcxMobile_cxTimeTableIndex.html"

private const val UA =
    "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/120 Mobile Safari/537.36"

private const val TAG = "OhMyFuStar"

class TokenExpiredException(message: String = "token expired") : IOException(message)

data class Semester(val xnm: String, val xqm: String)

data class LoadResult(
    val timetable: Timetable,
    val semester: Semester,
    val week: Int,
)

class TimetableRepository {
    private val cookieStore = mutableListOf<Cookie>()
    private val lock = Any()

    private val cookieJar = object : CookieJar {
        override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
            synchronized(lock) {
                Log.d(TAG, "cookie save ${url.host}: " + cookies.joinToString(",") { it.name })
                for (cookie in cookies) {
                    cookieStore.removeAll {
                        it.name == cookie.name &&
                            it.domain == cookie.domain &&
                            it.path == cookie.path
                    }
                    cookieStore.add(cookie)
                }
            }
        }

        override fun loadForRequest(url: HttpUrl): List<Cookie> = synchronized(lock) {
            val now = System.currentTimeMillis()
            cookieStore.removeAll { it.expiresAt < now }
            cookieStore.filter { it.matches(url) }
        }
    }

    private val client = OkHttpClient.Builder()
        .cookieJar(cookieJar)
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

    /**
     * Opens a jwglxt session from the workbench OAuth URL, detects the current
     * semester from the timetable page, then loads the requested/current week.
     *
     * Empty [xnm]/[xqm] mean auto-detect; non-empty values act as an override.
     */
    fun load(
        oauthUrl: String,
        xnmOverride: String,
        xqmOverride: String,
        forcedWeek: Int?,
    ): LoadResult {
        val html = openSession(oauthUrl)
        val pageSemester = parseSemester(html)
        Log.d(TAG, "page semester=${pageSemester.xnm}/${pageSemester.xqm}")

        val override = if (xnmOverride.isNotBlank() && xqmOverride.isNotBlank()) {
            Semester(xnmOverride.trim(), xqmOverride.trim())
        } else {
            null
        }

        if (override != null) {
            if (forcedWeek != null) {
                return LoadResult(query(override, forcedWeek), override, forcedWeek)
            }
            return finishWeek(query(override, 1), override)
        }

        val detected = detectByDate(pageSemester)
        val semester = detected?.first ?: pageSemester
        if (forcedWeek != null) {
            return LoadResult(query(semester, forcedWeek), semester, forcedWeek)
        }
        val first = detected?.second ?: query(semester, 1)
        return finishWeek(first, semester)
    }

    /**
     * The page's hidden xnm/xqm point at the default (often next) semester.
     * Pick the candidate whose week 1 range actually contains today.
     */
    private fun detectByDate(page: Semester): Pair<Semester, Timetable>? {
        val today = LocalDate.now()
        val nextYear = page.xnm.toIntOrNull()?.plus(1)?.toString()
        val candidates = buildList {
            add(page)
            add(Semester(page.xnm, "3"))
            add(Semester(page.xnm, "12"))
            add(Semester(page.xnm, "16"))
            if (nextYear != null) add(Semester(nextYear, "3"))
        }.distinct()

        for (candidate in candidates) {
            val timetable = runCatching { query(candidate, 1) }.getOrNull() ?: continue
            val monday = timetable.weekDates.firstOrNull()
                ?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
                ?: continue
            if (!today.isBefore(monday) && today.isBefore(monday.plusWeeks(20))) {
                Log.d(TAG, "detected semester by date: ${candidate.xnm}/${candidate.xqm}")
                return candidate to timetable
            }
        }
        return null
    }

    private fun finishWeek(first: Timetable, semester: Semester): LoadResult {
        val monday = first.weekDates.firstOrNull()?.let(LocalDate::parse)
        val week = monday
            ?.let { (ChronoUnit.WEEKS.between(it, LocalDate.now()).toInt() + 1).coerceIn(1, 30) }
            ?: 1
        val data = if (week == 1) first else query(semester, week)
        return LoadResult(data, semester, week)
    }

    /** GET the OAuth URL, following redirects, and return the final page HTML. */
    private fun openSession(oauthUrl: String): String {
        val request = Request.Builder().url(oauthUrl).header("User-Agent", UA).build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
            val finalUrl = response.request.url
            Log.d(TAG, "GET ${response.code} ${finalUrl.host}${finalUrl.encodedPath}")
            if (!finalUrl.toString().contains("xskbcxMobile_cxTimeTableIndex")) {
                throw TokenExpiredException(
                    "redirect -> ${finalUrl.host}${finalUrl.encodedPath} (${response.code})"
                )
            }
            return response.body?.string().orEmpty()
        }
    }

    private fun query(semester: Semester, week: Int): Timetable {
        val form = FormBody.Builder()
            .add("xnm", semester.xnm)
            .add("xqm", semester.xqm)
            .add("kblx", "1")
            .add("doType", "app")
            .add("zs", week.toString())
            .build()

        val request = Request.Builder()
            .url(TIMETABLE_ENDPOINT)
            .post(form)
            .header("User-Agent", UA)
            .header("Referer", TIMETABLE_PAGE)
            .build()

        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
            val text = response.body?.string().orEmpty()
            Log.d(
                TAG,
                "POST ${response.code} ct=${response.header("Content-Type")} len=${text.length}",
            )
            if (text.trimStart().startsWith("<")) {
                throw TokenExpiredException("html response from timetable api")
            }
            return parse(text)
        }
    }

    /**
     * The timetable page carries the server-side current semester in hidden
     * inputs:
     *   <input type="hidden" name="xnm" id="xnm_hide" value="2026">
     *   <input type="hidden" name="xqm" id="xqm_hide" value="3">
     */
    private fun parseSemester(html: String): Semester {
        fun hidden(id: String, name: String): String? =
            Regex("""id="$id"[^>]*value="([^"]+)"""")
                .find(html)?.groupValues?.get(1)
                ?: Regex("""name="$name"[^>]*value="([^"]+)"""")
                    .find(html)?.groupValues?.get(1)

        return Semester(
            xnm = hidden("xnm_hide", "xnm") ?: "",
            xqm = hidden("xqm_hide", "xqm") ?: "",
        )
    }

    private fun parse(text: String): Timetable {
        val root = JSONObject(text)
        val xs = root.optJSONObject("xsxx") ?: JSONObject()

        val dates = mutableListOf<String>()
        root.optJSONArray("rqazcList")?.let { arr ->
            for (i in 0 until arr.length()) {
                dates.add(arr.getJSONObject(i).optString("rq"))
            }
        }

        val courses = mutableListOf<Course>()
        val kb = root.optJSONArray("kbList")
        if (kb != null) {
            for (i in 0 until kb.length()) {
                val o = kb.getJSONObject(i)
                val jcs = o.optString("jcs")
                val digits = Regex("""(\d+)\s*-\s*(\d+)""").find(jcs)
                val start = (digits?.groupValues?.get(1) ?: jcs.takeWhile { it.isDigit() })
                    .toIntOrNull() ?: continue
                val end = digits?.groupValues?.get(2)?.toIntOrNull() ?: start
                courses.add(
                    Course(
                        name = o.optString("kcmc"),
                        weekday = o.optInt("xqj"),
                        startPeriod = start,
                        endPeriod = end,
                        weeks = parseWeeks(o.optString("zcd")),
                        room = o.optString("cdmc"),
                        teacher = o.optString("xm"),
                        className = o.optString("jxbmc"),
                    )
                )
            }
        }

        return Timetable(
            student = xs.optString("XM"),
            year = xs.optString("XNMC"),
            term = xs.optString("XQMMC"),
            weekDates = dates,
            courses = courses,
        )
    }
}