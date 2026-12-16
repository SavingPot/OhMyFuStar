package dev.ohmyfustar.app.data

import okhttp3.Cookie
import org.json.JSONArray
import org.json.JSONObject

/** Lets the repository persist session cookies across app restarts. */
interface CookiePersistence {
    fun load(): List<Cookie>
    fun save(cookies: List<Cookie>)
}

object CookieCodec {
    fun encode(cookies: List<Cookie>): String {
        val arr = JSONArray()
        for (c in cookies) {
            arr.put(
                JSONObject().apply {
                    put("name", c.name)
                    put("value", c.value)
                    put("domain", c.domain)
                    put("path", c.path)
                    put("expiresAt", c.expiresAt)
                    put("secure", c.secure)
                    put("httpOnly", c.httpOnly)
                    put("hostOnly", c.hostOnly)
                }
            )
        }
        return arr.toString()
    }

    fun decode(raw: String?): List<Cookie> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            val now = System.currentTimeMillis()
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    val builder = Cookie.Builder()
                        .name(o.getString("name"))
                        .value(o.getString("value"))
                        .path(o.getString("path"))
                        .expiresAt(o.getLong("expiresAt"))
                    if (o.optBoolean("hostOnly")) {
                        builder.hostOnlyDomain(o.getString("domain"))
                    } else {
                        builder.domain(o.getString("domain"))
                    }
                    if (o.optBoolean("secure")) builder.secure()
                    if (o.optBoolean("httpOnly")) builder.httpOnly()
                    val cookie = builder.build()
                    if (cookie.expiresAt > now) add(cookie)
                }
            }
        }.getOrDefault(emptyList())
    }
}