package dev.ohmyfustar.app.data

import android.util.Log
import java.io.IOException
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

private const val UA =
    "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/120 Mobile Safari/537.36"

private const val TAG = "OhMyFuStar"

class TokenExpiredException(message: String = "token expired") : IOException(message)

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
     * Mints a fresh jwglxt session from the workbench OAuth URL, then queries
     * the timetable. Throws [TokenExpiredException] when the URL no longer leads
     * to the timetable page.
     */
    fun fetch(oauthUrl: String, xnm: String, xqm: String, week: Int): Timetable {
        val open = Request.Builder().url(oauthUrl).header("User-Agent", UA).build()
        client.newCall(open).execute().use { response ->
            if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
            val finalUrl = response.request.url
            Log.d(TAG, "GET ${response.code} ${finalUrl.host}${finalUrl.encodedPath}")
            if (!finalUrl.toString().contains("xskbcxMobile_cxTimeTableIndex")) {
                throw TokenExpiredException(
                    "redirect -> ${finalUrl.host}${finalUrl.encodedPath} (${response.code})"
                )
            }
        }

        val form = FormBody.Builder()
            .add("xnm", xnm)
            .add("xqm", xqm)
            .add("kblx", "1")
            .add("doType", "app")
            .add("zs", week.toString())
            .build()

        val request = Request.Builder()
            .url(TIMETABLE_ENDPOINT)
            .post(form)
            .header("User-Agent", UA)
            .header(
                "Referer",
                "https://jwglxt.fjnu.edu.cn/jwglxt/kbcx/xskbcxMobile_cxTimeTableIndex.html",
            )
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