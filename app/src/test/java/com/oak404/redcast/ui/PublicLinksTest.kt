package com.oak404.redcast.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PublicLinksTest {
    @Test
    fun onlyCanonicalPublicPagesRoundTrip() {
        for ((kind, path) in listOf(LinkKind.Clip to "watch", LinkKind.Creator to "users")) {
            val parsed = PublicLink.parse("https://redgifs.com/$path/Example_1-2/?tracking=drop#ignored")!!
            assertEquals(kind, parsed.kind)
            assertEquals("https://www.redgifs.com/$path/Example_1-2", parsed.url)
            assertEquals(parsed.key, PublicLink.parse(parsed.url)?.key)
        }
    }

    @Test
    fun rejectOtherHostsPathsAndEncodedIdentifiers() {
        for (url in listOf(
            "http://redgifs.com/watch/abc", "https://redgifs.com.evil.example/watch/abc",
            "https://www.redgifs.com@elsewhere.example/watch/abc", "https://test@redgifs.com/users/abc",
            "https://redgifs.com:8080/watch/abc", "https://media.redgifs.com/watch/abc",
            "https://redgifs.com/watch/a%2fb", "https://redgifs.com/users/../ab",
            "https://redgifs.com/watch/abc.mp4", "https://redgifs.com/watch/", "https://redgifs.com/users/.",
        )) assertNull(url, PublicLink.parse(url))
        assertNull(PublicLink.of(LinkKind.Creator, "name?token=private"))
        assertNull(PublicLink.of(LinkKind.Clip, "https://example.org"))
    }
}
