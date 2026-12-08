package com.minimumviablegrind.millstone.automation

internal sealed interface PlatformActionResult {
    data object Applied : PlatformActionResult
    data class Unavailable(val code: String) : PlatformActionResult
}

internal fun interface HomeWallpaperAction {
    suspend fun set(filename: String): PlatformActionResult
}

internal fun interface AudioPlaybackAction {
    suspend fun play(filename: String): PlatformActionResult
}
