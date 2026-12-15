package com.sdm.speeddownloadmanager.util

import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import androidx.core.content.FileProvider
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.annotation.Resetter
import org.robolectric.shadow.api.Shadow
import org.robolectric.util.ReflectionHelpers.ClassParameter
import org.xmlpull.v1.XmlPullParser
import java.io.File

/**
 * Workaround for two AndroidX `FileProvider` issues under Robolectric:
 * 1. `FileProvider.SimplePathStrategy.belongsToRoot()` hardcodes `'/'` when matching canonical
 *    paths, which fails on Windows JVM hosts where canonical paths use `'\\'`.
 * 2. `FileProvider.sCache` is a static `HashMap<String, PathStrategy>` keyed by authority that is
 *    never cleared between Robolectric tests sharing the same sandbox ClassLoader, even though
 *    Robolectric assigns a fresh temporary `cacheDir` to every test. On POSIX hosts (Linux/macOS),
 *    the first test caches its ephemeral `cacheDir` and every subsequent test fails with
 *    `IllegalArgumentException: Failed to find configured root that contains ...`.
 *
 * On POSIX hosts (including GitHub Actions Ubuntu CI), this shadow evicts the stale `sCache` entry
 * and delegates directly to the real [FileProvider.getUriForFile]. On Windows (or if `sCache`
 * cannot be cleared reflectively), it reads the exact `<provider>` authority and
 * `android.support.FILE_PROVIDER_PATHS` XML resource from the app manifest/resources and performs
 * the identical root-containment check using normalized path separators.
 */
@Suppress("unused")
@Implements(FileProvider::class)
class CrossPlatformFileProviderShadow {

    companion object {
        private const val META_DATA_FILE_PROVIDER_PATHS = "android.support.FILE_PROVIDER_PATHS"

        @Suppress("unused")
        @JvmStatic
        @Resetter
        fun reset() {
            clearFileProviderCache()
        }

        internal fun clearFileProviderCache(authority: String? = null): Boolean {
            return runCatching {
                val field = FileProvider::class.java.getDeclaredField("sCache")
                field.isAccessible = true
                @Suppress("UNCHECKED_CAST")
                val cache = field.get(null) as? MutableMap<String, *> ?: return false
                synchronized(cache) {
                    if (authority != null) {
                        cache.remove(authority)
                    } else {
                        cache.clear()
                    }
                }
                true
            }.getOrDefault(false)
        }

        @Suppress("unused")
        @JvmStatic
        @Implementation
        fun getUriForFile(context: Context, authority: String, file: File): Uri {
            if (File.separatorChar == '/' && clearFileProviderCache(authority)) {
                return Shadow.directlyOn(
                    FileProvider::class.java,
                    "getUriForFile",
                    ClassParameter.from(Context::class.java, context),
                    ClassParameter.from(String::class.java, authority),
                    ClassParameter.from(File::class.java, file)
                )
            }

            val providerInfo = context.packageManager.resolveContentProvider(
                authority,
                PackageManager.GET_META_DATA
            ) ?: throw IllegalArgumentException(
                "Couldn't find meta-data for provider with authority $authority"
            )

            val pathsResId = providerInfo.metaData?.getInt(META_DATA_FILE_PROVIDER_PATHS) ?: 0
            if (pathsResId == 0) {
                throw IllegalArgumentException(
                    "Missing $META_DATA_FILE_PROVIDER_PATHS meta-data for $authority"
                )
            }

            val roots = LinkedHashMap<String, File>()
            context.resources.getXml(pathsResId).use { parser ->
                var type = parser.next()
                while (type != XmlPullParser.END_DOCUMENT) {
                    if (type == XmlPullParser.START_TAG) {
                        val tag = parser.name
                        val name = parser.getAttributeValue(null, "name")
                        val path = parser.getAttributeValue(null, "path")
                        val baseDir: File? = when (tag) {
                            "root-path" -> File("/")
                            "files-path" -> context.filesDir
                            "cache-path" -> context.cacheDir
                            "external-files-path" -> context.getExternalFilesDir(null)
                            "external-cache-path" -> context.externalCacheDir
                            else -> null
                        }
                        if (baseDir != null && !name.isNullOrEmpty()) {
                            val target = if (path.isNullOrEmpty()) baseDir else File(baseDir, path)
                            roots[name] = target.canonicalFile
                        }
                    }
                    type = parser.next()
                }
            }

            val normalizedFilePath = file.canonicalPath.replace('\\', '/').trimEnd('/')
            var mostSpecific: Map.Entry<String, String>? = null
            for ((rootName, rootFile) in roots) {
                val normalizedRoot = rootFile.canonicalPath.replace('\\', '/').trimEnd('/')
                if (normalizedFilePath.startsWith("$normalizedRoot/") &&
                    (mostSpecific == null || normalizedRoot.length > mostSpecific.value.length)
                ) {
                    mostSpecific = java.util.AbstractMap.SimpleEntry(rootName, normalizedRoot)
                }
            }

            if (mostSpecific == null) {
                throw IllegalArgumentException(
                    "Failed to find configured root that contains ${file.canonicalPath}"
                )
            }

            val relativePath = normalizedFilePath.substring(mostSpecific.value.length + 1)
            val encodedPath = "${Uri.encode(mostSpecific.key)}/${Uri.encode(relativePath, "/")}"
            return Uri.Builder()
                .scheme("content")
                .authority(authority)
                .encodedPath(encodedPath)
                .build()
        }
    }
}
