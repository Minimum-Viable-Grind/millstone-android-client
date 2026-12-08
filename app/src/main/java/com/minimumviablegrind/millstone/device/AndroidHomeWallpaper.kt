package com.minimumviablegrind.millstone.device

import android.Manifest
import android.app.WallpaperManager
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.minimumviablegrind.millstone.automation.HomeWallpaperAction
import com.minimumviablegrind.millstone.automation.PlatformActionResult
import com.minimumviablegrind.millstone.sync.AssetDirectory
import com.minimumviablegrind.millstone.sync.AssetReader
import com.minimumviablegrind.millstone.sync.AssetUnavailable
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible

internal enum class WallpaperAccess { Allowed, Unsupported, Denied }

internal interface WallpaperBackend {
    fun access(): WallpaperAccess
    fun set(bitmap: Bitmap, which: Int): Int
}

internal class AndroidWallpaperBackend(private val context: Context) : WallpaperBackend {
    private val manager get() = context.getSystemService(WallpaperManager::class.java)

    override fun access(): WallpaperAccess {
        val service = manager ?: return WallpaperAccess.Unsupported
        return try {
            when {
                !service.isWallpaperSupported -> WallpaperAccess.Unsupported
                context.checkSelfPermission(Manifest.permission.SET_WALLPAPER) != PackageManager.PERMISSION_GRANTED ||
                    !service.isSetWallpaperAllowed -> WallpaperAccess.Denied
                else -> WallpaperAccess.Allowed
            }
        } catch (_: SecurityException) {
            WallpaperAccess.Denied
        }
    }

    override fun set(bitmap: Bitmap, which: Int): Int {
        if (context.checkSelfPermission(Manifest.permission.SET_WALLPAPER) != PackageManager.PERMISSION_GRANTED) {
            throw SecurityException("Wallpaper permission unavailable")
        }
        return manager?.setBitmap(bitmap, null, false, which) ?: 0
    }
}

internal class AndroidHomeWallpaper(
    private val assets: AssetReader,
    private val backend: WallpaperBackend,
    private val io: CoroutineDispatcher,
) : HomeWallpaperAction {
    override suspend fun set(treeUri: String, filename: String): PlatformActionResult {
        return try {
            val caller = currentCoroutineContext()
            runInterruptible(io) { backend.access() }.failure()?.let { return it }
            val bytes = assets.read(treeUri, AssetDirectory.Wallpapers, filename, MAX_BYTES)
            runInterruptible(io) {
                val bounds = BitmapFactory.Options().also { it.inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                if (bounds.outMimeType !in FORMATS || bounds.outWidth <= 0 || bounds.outHeight <= 0) {
                    return@runInterruptible denied("invalid_wallpaper_image")
                }
                if (bounds.outWidth > 4096 || bounds.outHeight > 4096 ||
                    bounds.outWidth.toLong() * bounds.outHeight > 8_388_608L
                ) return@runInterruptible denied("wallpaper_dimensions_exceeded")

                val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                    ?: return@runInterruptible denied("invalid_wallpaper_image")
                try {
                    backend.access().failure()?.let { return@runInterruptible it }
                    caller.ensureActive()
                    if (backend.set(bitmap, WallpaperManager.FLAG_SYSTEM) > 0) {
                        PlatformActionResult.Applied
                    } else denied("wallpaper_set_failed")
                } finally {
                    bitmap.recycle()
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (problem: AssetUnavailable) {
            denied(problem.code)
        } catch (_: SecurityException) {
            denied("wallpaper_not_allowed")
        } catch (_: IOException) {
            denied("wallpaper_set_failed")
        } catch (_: RuntimeException) {
            denied("wallpaper_set_failed")
        }
    }

    private fun WallpaperAccess.failure() = when (this) {
        WallpaperAccess.Allowed -> null
        WallpaperAccess.Unsupported -> denied("wallpaper_unsupported")
        WallpaperAccess.Denied -> denied("wallpaper_not_allowed")
    }

    private fun denied(code: String) = PlatformActionResult.Unavailable(code)

    private companion object {
        const val MAX_BYTES = 8 * 1024 * 1024
        val FORMATS = setOf("image/jpeg", "image/png", "image/webp")
    }
}
