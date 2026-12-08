package com.minimumviablegrind.millstone.automation

internal sealed interface PlatformActionResult {
    data object Applied : PlatformActionResult
    data class Unavailable(val code: String) : PlatformActionResult
}

internal fun interface HomeWallpaperAction {
    suspend fun set(treeUri: String, filename: String): PlatformActionResult
}

internal fun interface AudioPlaybackAction {
    suspend fun play(treeUri: String, filename: String): PlatformActionResult
}
