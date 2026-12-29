package ru.rainedev.sirinmusic.data

/** 1 ГБ в лимите кеша считается как 1024³ байт. */
const val CACHE_LIMIT_GB_BYTES: Long = 1024L * 1024 * 1024
const val CACHE_LIMIT_MIN_GB: Double = 0.1
const val CACHE_LIMIT_MAX_GB: Double = 512.0

fun cacheLimitGbText(bytes: Long): String {
    if (bytes <= 0L) return ""
    val gb = bytes.toDouble() / CACHE_LIMIT_GB_BYTES
    val rounded = kotlin.math.round(gb * 10.0) / 10.0
    return if (rounded == rounded.toLong().toDouble()) rounded.toLong().toString()
    else rounded.toString()
}

fun parseCacheLimitGb(text: String): Long? {
    val gb = text.trim().replace(',', '.').toDoubleOrNull() ?: return null
    if (!gb.isFinite() || gb < CACHE_LIMIT_MIN_GB || gb > CACHE_LIMIT_MAX_GB) return null
    return (gb * CACHE_LIMIT_GB_BYTES).toLong().coerceAtLeast(1L)
}
