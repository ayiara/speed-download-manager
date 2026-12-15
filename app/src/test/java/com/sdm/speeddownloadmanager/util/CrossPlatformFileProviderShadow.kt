package com.sdm.speeddownloadmanager.util

import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import androidx.core.content.FileProvider
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadow.api.Shadow
import org.robolectric.util.ReflectionHelpers.ClassParameter
import org.xmlpull.v1.XmlPullParser
import java.io.File

/**
 * Workaround for AndroidX `FileProvider.SimplePathStrategy.belongsToRoot()` hardcoding `'/'`
 * when matching canonical paths on Windows JVM hosts under Robolectric.
 *
 * On POSIX hosts (Linux/macOS, including GitHub Actions CI), delegates directly to the real
 * [FileProvider.getUriForFile]. On Windows, reads the exact `<provider>` authority and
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
        @Implementation
        fun getUriForFile(context: Context, authority: String, file: File): Uri {
            if (File.separatorChar == '/') {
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
