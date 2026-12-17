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
    /** Monday of week 1, ISO date; cached to skip re-detection later. */
    val week1: String,
    /** Raw JSON of the final query, cached for instant startup. */
    val raw: String,
)

private data class QueryResult(val timetable: Timetable, val raw: String)

class TimetableRepository(private val persistence: CookiePersistence? = null) {
    private val cookieStore = mutableListOf<Cookie>()
    private val lock = Any()

    init {
        persistence?.load()?.let { cookieStore.addAll(it) }
    }

    private val cookieJar = object : CookieJar {
        override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
            synchronized(lock) {
                for (cookie in cookies) {
                    cookieStore.removeAll {
                        it.name == cookie.name &&
                            it.domain == cookie.domain &&
                            it.path == cookie.path
                    }
                    cookieStore.add(cookie)
                }
                persistence?.save(cookieStore.toList())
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
     * Loads a week.
     *
     * Fast path: cached semester still covers today and the session cookie is
     * alive -> a single POST, ~0.4s instead of the 3s OAuth redirect chain.
     * Empty [xnmOverride]/[xqmOverride] mean auto-detect.
     */
    fun load(
        oauthUrl: String,
        xnmOverride: String,
        xqmOverride: String,
        forcedWeek: Int?,
        cachedXnm: String,
        cachedXqm: String,
        cachedWeek1: String,
    ): LoadResult {
        return try {
            loadOnce(
                oauthUrl, xnmOverride, xqmOverride, forcedWeek,
                cachedXnm, cachedXqm, cachedWeek1,
            )
        } catch (e: TokenExpiredException) {
            // The token may just have failed transiently (expired cookie, flaky
            // redirect). Rebuild the session from scratch and try once more
            // before telling the user to re-import the token.
            Log.d(TAG, "token unusable (${e.message}), retrying from scratch")
            synchronized(lock) { cookieStore.clear() }
            persistence?.save(emptyList())
            loadOnce(
                oauthUrl, xnmOverride, xqmOverride, forcedWeek,
                cachedXnm, cachedXqm, cachedWeek1,
            )
        }
    }

    private fun loadOnce(
        oauthUrl: String,
        xnmOverride: String,
        xqmOverride: String,
        forcedWeek: Int?,
        cachedXnm: String,
        cachedXqm: String,
        cachedWeek1: String,
    ): LoadResult {
        val today = LocalDate.now()
        val override = if (xnmOverride.isNotBlank() && xqmOverride.isNotBlank()) {
            Semester(xnmOverride.trim(), xqmOverride.trim())
        } else {
            null
        }

        val cached = parseCached(cachedXnm, cachedXqm, cachedWeek1)
        val cacheMatches = cached != null &&
            (override == null ||
                (override.xnm == cached.first.xnm && override.xqm == cached.first.xqm)) &&
            !today.isBefore(cached.second) &&
            today.isBefore(cached.second.plusWeeks(20))

        var semester: Semester
        var week1: LocalDate
        var preFetched: QueryResult? = null

        if (cacheMatches) {
            semester = override ?: cached!!.first
            week1 = cached!!.second
            Log.d(TAG, "cache hit ${semester.xnm}/${semester.xqm} week1=$week1")
        } else if (override != null) {
            semester = override
            preFetched = queryWithRetry(oauthUrl, semester, 1)
            week1 = mondayOf(preFetched.timetable) ?: today
        } else {
            val html = openSession(oauthUrl)
            val page = parseSemester(html)
            val detected = detectByDate(page)
            if (detected != null) {
                semester = detected.first
                preFetched = detected.second
            } else {
                semester = page
                preFetched = queryWithRetry(oauthUrl, semester, 1)
            }
            week1 = mondayOf(preFetched.timetable) ?: today
            Log.d(TAG, "detected ${semester.xnm}/${semester.xqm} week1=$week1")
        }

        val week = forcedWeek
            ?: ((ChronoUnit.WEEKS.between(week1, today).toInt() + 1).coerceIn(1, 30))

        val data = if (forcedWeek == null && week == 1 && preFetched != null) {
            preFetched!!
        } else {
            queryWithRetry(oauthUrl, semester, week)
        }

        return LoadResult(
            timetable = data.timetable,
            semester = semester,
            week = week,
            week1 = week1.toString(),
            raw = data.raw,
        )
    }

    private fun parseCached(xnm: String, xqm: String, week1: String): Pair<Semester, LocalDate>? {
        if (xnm.isBlank() || xqm.isBlank() || week1.isBlank()) return null
        val monday = runCatching { LocalDate.parse(week1) }.getOrNull() ?: return null
        return Semester(xnm, xqm) to monday
    }

    private fun mondayOf(timetable: Timetable): LocalDate? =
        timetable.weekDates.firstOrNull()
            ?.let { runCatching { LocalDate.parse(it) }.getOrNull() }

    /** GET the OAuth URL, following redirects; returns the final page HTML. */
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

    private fun queryWithRetry(oauthUrl: String, semester: Semester, week: Int): QueryResult {
        if (synchronized(lock) { cookieStore.isEmpty() }) openSession(oauthUrl)
        return try {
            query(semester, week)
        } catch (e: TokenExpiredException) {
            Log.d(TAG, "session expired, re-minting")
            synchronized(lock) { cookieStore.clear() }
            persistence?.save(emptyList())
            openSession(oauthUrl)
            query(semester, week)
        }
    }

    private fun query(semester: Semester, week: Int): QueryResult {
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
            return QueryResult(parseTimetable(text), text)
        }
    }

    /**
     * The page's hidden xnm/xqm point at the default (often next) semester.
     * Pick the candidate whose week 1 range actually contains today.
     */
    private fun detectByDate(page: Semester): Pair<Semester, QueryResult>? {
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
            val result = try {
                query(candidate, 1)
            } catch (e: TokenExpiredException) {
                throw e
            } catch (e: Exception) {
                continue
            }
            val monday = mondayOf(result.timetable) ?: continue
            if (!today.isBefore(monday) && today.isBefore(monday.plusWeeks(20))) {
                Log.d(TAG, "detected by date ${candidate.xnm}/${candidate.xqm}")
                return candidate to result
            }
        }
        return null
    }

    /**
     * The timetable page carries the default semester in hidden inputs:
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
}

fun parseTimetable(text: String): Timetable {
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
                    adjusted = o.optInt("jxbsftkbj") == 1,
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