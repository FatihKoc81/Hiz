package com.hizuyari

import org.junit.Assert.*
import org.junit.Test

class HizUpdaterTest {
    private val base = "https://github.com/FatihKoc81/Hiz/releases/download"
    private fun release(tag: String = "hiz-test-42", name: String = "Hiz-Test.apk",
                        url: String = "$base/$tag/$name", size: Long = 1000,
                        draft: Boolean = false, prerelease: Boolean = true) =
        """{"tag_name":"$tag","draft":$draft,"prerelease":$prerelease,"assets":[{"name":"$name","browser_download_url":"$url","size":$size}]}"""

    @Test fun exactOfficialReleaseOnly() {
        assertEquals(1042L, HizUpdater.parseRelease(release())!!.version)
        assertNull(HizUpdater.parseRelease(release(tag = "hiz-test-42-extra")))
        assertNull(HizUpdater.parseRelease(release(tag = "v42")))
        assertNull(HizUpdater.parseRelease(release(name = "Other.apk")))
        assertNull(HizUpdater.parseRelease(release(url = "https://example.org/Hiz-Test.apk")))
        assertNull(HizUpdater.parseRelease(release(size = 0)))
        assertNull(HizUpdater.parseRelease(release(draft = true)))
        assertNull(HizUpdater.parseRelease(release(prerelease = false)))
    }

    @Test fun redirectHostsAndHttps() {
        assertTrue(HizUpdater.trustedRedirect("https://release-assets.githubusercontent.com/github-release/a?token=fixture"))
        assertFalse(HizUpdater.trustedRedirect("http://github.com/x"))
        assertFalse(HizUpdater.trustedRedirect("https://github.com.evil/x"))
        assertFalse(HizUpdater.trustedRedirect("https://foreign@github.com/x"))
    }

    @Test fun packageVersionAndSignerMustMatch() {
        val signer = setOf("key")
        fun match(pkg: String = "com.fatih.hizasimi", code: Long = 1042, cert: Set<String> = signer) =
            HizUpdater.compatible("com.fatih.hizasimi", 1041, signer, pkg, code, cert, 1042)
        assertTrue(match())
        assertFalse(match(pkg = "com.other"))
        assertFalse(match(code = 1041))
        assertFalse(match(code = 1043))
        assertFalse(match(cert = setOf("different")))
        assertFalse(match(cert = emptySet()))
    }
}
