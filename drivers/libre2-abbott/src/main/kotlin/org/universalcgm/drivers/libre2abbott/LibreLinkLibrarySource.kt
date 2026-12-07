package org.universalcgm.drivers.libre2abbott

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream

/**
 * Extracts Abbott's `libDataProcessing.so` from the LibreLink app installed
 * on the same phone — the same distribution model Juggluco uses
 * (getlibrary.java, GPL-3.0): the proprietary Abbott binary is never
 * downloaded or shipped by this app; it is copied out of the user's own
 * LibreLink installation for personal use.
 *
 * LibreLink package names all start with `com.freestylelibre` (regional
 * variants: `.app.ru`, `.app.de`, `.app.uk`, Libre 3: `3.app.*`). The library
 * lives at `lib/<abi>/libDataProcessing.so` inside the APK (or one of its
 * split APKs on modern installs).
 */
object LibreLinkLibrarySource {

    private const val ABI = "arm64-v8a"
    private const val LIB_ENTRY = "lib/$ABI/libDataProcessing.so"
    private const val OUTPUT_NAME = "libDataProcessing.so"

    /** Every LibreLink package name starts with this (regional variants, Libre 3). */
    private const val PACKAGE_PREFIX = "com.freestylelibre"

    /** Where the extracted binary is copied (caller passes it to [AbbottBridge.openLibrary]). */
    fun targetFile(context: Context): File = File(context.filesDir, OUTPUT_NAME)

    /**
     * Extracts the library from any installed LibreLink app. Returns the
     * extracted file, or null when no LibreLink with a bundled
     * `libDataProcessing.so` (for this ABI) is installed.
     */
    fun extract(context: Context): File? {
        val target = targetFile(context)
        if (target.exists() && target.length() > 0) return target

        for (app in visibleLibreLinkPackages(context)) {
            val apkPaths = buildList {
                app.sourceDir?.let { add(it) }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                    app.splitPublicSourceDirs?.let { addAll(it) }
                }
            }
            for (apk in apkPaths) {
                if (unzipEntry(File(apk), LIB_ENTRY, target)) {
                    return target
                }
            }
        }
        return null
    }

    /**
     * Every LibreLink-family package the package manager currently lets this app SEE.
     * On Android 11+ (API 30) that is not "everything installed": without a `<queries>`
     * declaration in the manifest the list comes back empty even with LibreLink
     * installed — a visibility problem, not a missing app (owner report 2026-12-07:
     * `ble.abbott_no_librelink` while LibreLink itself showed correct values).
     */
    fun visibleLibreLinkPackages(context: Context): List<ApplicationInfo> {
        val pm = context.packageManager
        val candidates = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getInstalledPackages(PackageManager.PackageInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                pm.getInstalledPackages(0)
            }
        } catch (_: SecurityException) {
            null
        } ?: return emptyList()
        return candidates.mapNotNull { info ->
            val name = info.packageName
            if (name != null && name.startsWith(PACKAGE_PREFIX) && info.applicationInfo != null) {
                info.applicationInfo
            } else {
                null
            }
        }
    }

    /** Removes a previously extracted library (e.g. when the sensor flow is disabled). */
    fun remove(context: Context) {
        targetFile(context).delete()
    }

    /**
     * Copies one zip entry to [target]; true when the entry existed and was
     * non-empty. Port of Juggluco getlibrary.java's unzipper.
     */
    private fun unzipEntry(apk: File, entryName: String, target: File): Boolean {
        if (!apk.isFile) return false
        try {
            ZipInputStream(FileInputStream(apk).buffered()).use { zip ->
                var entry: ZipEntry? = zip.nextEntry
                while (entry != null) {
                    if (entry.name == entryName && entry.size > 0) {
                        target.parentFile?.mkdirs()
                        FileOutputStream(target).use { out ->
                            zip.copyTo(out)
                        }
                        return target.length() > 0
                    }
                    entry = zip.nextEntry
                }
            }
        } catch (_: IOException) {
            return false
        }
        return false
    }
}
