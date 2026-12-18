package com.nuvio.app.features.updater

internal const val APPLE_RELEASE_FEED = "https://roostertv.nolanslab.cc/downloads/ios/info"
internal const val APPLE_RELEASES = "https://github.com/FutureLine67/RoosterTV-iOS/releases"

internal data class AppleRelease(val version: String, val build: Long, val downloadUrl: String) {
    fun isNewerThan(installedVersion: String, installedBuild: Long): Boolean {
        val remote = requireNotNull(VersionUtils.parse(version))
        val installed = requireNotNull(VersionUtils.parse(installedVersion))
        return remote > installed || (remote == installed && build > installedBuild)
    }
}

// Sideload clients install the URL we supply. Accept only the full IPA for this exact release.
internal fun validatedAppleRelease(tag: String, url: String): AppleRelease {
    val version = VersionUtils.normalize(tag)
    require(tag == "v$version" && VersionUtils.parse(version) != null)
    val prefix = "$APPLE_RELEASES/download/$tag/RoosterTV-$version-b"
    val suffix = "-release-ios-full-arm64-unsigned.ipa"
    require(url.startsWith(prefix) && url.endsWith(suffix))
    val build = url.removePrefix(prefix).removeSuffix(suffix).toLong()
    require(build > 0 && url == "$prefix$build$suffix")
    return AppleRelease(version, build, url)
}
