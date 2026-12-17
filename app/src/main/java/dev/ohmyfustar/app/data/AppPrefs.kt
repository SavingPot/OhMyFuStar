@file:Suppress("DEPRECATION") // AndroidX has not shipped a drop-in replacement yet.

package dev.ohmyfustar.app.data

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey

/**
 * All app state (token, cookies, timetable cache, reminder settings) lives in
 * [EncryptedSharedPreferences]. Older builds used a plaintext file with the same
 * name; it is migrated on first access and then erased.
 */
@Suppress("DEPRECATION") // AndroidX has not shipped a drop-in replacement yet.
object AppPrefs {
    const val NAME = "ohmyfustar"
    private const val SECURE_NAME = "ohmyfustar_secure"
    private const val TAG = "OhMyFuStar"

    @Volatile
    private var cached: SharedPreferences? = null

    fun get(context: Context): SharedPreferences = cached ?: synchronized(this) {
        cached ?: open(context.applicationContext).also { cached = it }
    }

    private fun open(context: Context): SharedPreferences {
        val secure = try {
            create(context)
        } catch (e: Exception) {
            // Key store unavailable / corrupted: keep working on plaintext rather
            // than losing the token entirely.
            Log.w(TAG, "encrypted prefs unavailable, using plaintext", e)
            return context.getSharedPreferences(NAME, Context.MODE_PRIVATE)
        }
        migrate(context, secure)
        return secure
    }

    private fun create(context: Context): SharedPreferences {
        val key = MasterKey.Builder(context)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        return EncryptedSharedPreferences.create(
            context,
            SECURE_NAME,
            key,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )
    }

    private fun migrate(context: Context, secure: SharedPreferences) {
        val legacy = context.getSharedPreferences(NAME, Context.MODE_PRIVATE)
        val entries = runCatching { legacy.all }.getOrNull().orEmpty()
        if (entries.isEmpty()) return

        if (secure.contains("oauth_url") || secure.contains("cache_json")) {
            // Already migrated, just drop the plaintext copy.
            legacy.edit().clear().apply()
            return
        }

        val editor = secure.edit()
        entries.forEach { (key, value) ->
            when (value) {
                is String -> editor.putString(key, value)
                is Int -> editor.putInt(key, value)
                is Long -> editor.putLong(key, value)
                is Float -> editor.putFloat(key, value)
                is Boolean -> editor.putBoolean(key, value)
                is Set<*> -> {
                    @Suppress("UNCHECKED_CAST")
                    editor.putStringSet(key, value as Set<String>)
                }
            }
        }
        if (editor.commit()) {
            legacy.edit().clear().apply()
            Log.d(TAG, "migrated ${entries.size} prefs to encrypted storage")
        }
    }
}