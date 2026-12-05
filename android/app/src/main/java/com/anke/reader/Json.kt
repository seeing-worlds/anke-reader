package com.anke.reader

import org.json.JSONArray
import org.json.JSONObject

/** org.json 的小工具：JSON 字面量转义 / 容错读取。 */
object Json {

    fun str(s: String?): String {
        if (s == null) return "null"
        val sb = StringBuilder(s.length + 16)
        sb.append('"')
        for (c in s) {
            when (c) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                '\b' -> sb.append("\\b")
                '\u000C' -> sb.append("\\f")
                else -> if (c < ' ') sb.append(String.format("\\u%04x", c.code)) else sb.append(c)
            }
        }
        sb.append('"')
        return sb.toString()
    }

    fun parse(text: String): JSONObject = JSONObject(text)

    fun optString(o: JSONObject?, key: String, def: String = ""): String {
        if (o == null || !o.has(key) || o.isNull(key)) return def
        return o.optString(key, def)
    }

    fun optLong(o: JSONObject?, key: String, def: Long = 0L): Long {
        if (o == null || !o.has(key) || o.isNull(key)) return def
        return o.optLong(key, def)
    }

    fun optInt(o: JSONObject?, key: String, def: Int = 0): Int {
        if (o == null || !o.has(key) || o.isNull(key)) return def
        return o.optInt(key, def)
    }

    fun optBool(o: JSONObject?, key: String, def: Boolean = false): Boolean {
        if (o == null || !o.has(key) || o.isNull(key)) return def
        return o.optBoolean(key, def)
    }
}
