package com.lagradost.cloudstream3.utils

import android.content.Context
import android.content.SharedPreferences
import com.lagradost.cloudstream3.InternalAPI
import com.lagradost.cloudstream3.mvvm.logError
import com.lagradost.cloudstream3.utils.AppUtils.parseJson
import com.lagradost.cloudstream3.utils.AppUtils.toJsonLiteral

const val PREFERENCES_NAME = "rebuild_preference"

/** See CloudStreamApp.kt. Where extensions keep their own settings. */
@OptIn(InternalAPI::class)
object DataStore {
    val mapper = com.lagradost.cloudstream3.mapper

    fun Context.getSharedPrefs(): SharedPreferences = getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)

    /** The file androidx.preference uses. */
    fun Context.getDefaultSharedPrefs(): SharedPreferences =
        getSharedPreferences("${packageName}_preferences", Context.MODE_PRIVATE)

    fun getFolderName(folder: String, path: String): String = "${folder}/${path}"

    fun Context.getKeys(folder: String): List<String> {
        val prefix = folder.trimEnd('/') + "/"
        return getSharedPrefs().all.keys.filter { it.startsWith(prefix) }
    }

    fun Context.containsKey(folder: String, path: String): Boolean = containsKey(getFolderName(folder, path))
    fun Context.containsKey(path: String): Boolean = getSharedPrefs().contains(path)
    fun Context.removeKey(folder: String, path: String) = removeKey(getFolderName(folder, path))
    fun Context.removeKey(path: String) { getSharedPrefs().edit().remove(path).apply() }

    fun Context.removeKeys(folder: String): Int {
        val keys = getKeys(folder)
        getSharedPrefs().edit().apply { keys.forEach { remove(it) } }.apply()
        return keys.size
    }

    fun <T> Context.setKey(path: String, value: T) {
        try {
            getSharedPrefs().edit().putString(path, value?.toJsonLiteral()).apply()
        } catch (e: Exception) {
            logError(e)
        }
    }

    fun <T> Context.setKey(folder: String, path: String, value: T) = setKey(getFolderName(folder, path), value)

    fun <T : Any> Context.getKey(path: String, valueType: Class<T>): T? = try {
        getSharedPrefs().getString(path, null)?.let { parseJson(it, valueType.kotlin) }
    } catch (_: Exception) {
        null
    }

    inline fun <reified T : Any> String.toKotlinObject(): T = parseJson(this)
    fun <T : Any> String.toKotlinObject(valueType: Class<T>): T = parseJson(this, valueType.kotlin)

    inline fun <reified T : Any> Context.getKey(path: String, defVal: T?): T? {
        return try {
            val json: String = getSharedPrefs().getString(path, null) ?: return defVal
            parseJson<T>(json)
        } catch (_: Exception) {
            null
        }
    }

    inline fun <reified T : Any> Context.getKey(path: String): T? = getKey(path, null)
    inline fun <reified T : Any> Context.getKey(folder: String, path: String): T? = getKey(getFolderName(folder, path), null)
    inline fun <reified T : Any> Context.getKey(folder: String, path: String, defVal: T?): T? =
        getKey(getFolderName(folder, path), defVal) ?: defVal
}
