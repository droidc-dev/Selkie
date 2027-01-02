package dev.droidc.portal

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenUriTest {
    private fun body(s: String) = Json.parseToJsonElement(s).jsonObject

    @Test fun only_links_for_android_are_opened() {
        fun line(uri: String) = body("""{"uri":${JsonPrimitive(uri)}}""")
        assertEquals("https://example.org/a?b=1", OpenUri.uriFrom(line("https://example.org/a?b=1")))
        assertEquals("mailto:someone@example.org", OpenUri.uriFrom(line("mailto:someone@example.org")))
        assertEquals("GEO:40.7,-111.9", OpenUri.uriFrom(line("GEO:40.7,-111.9")))
        assertNull(OpenUri.uriFrom(line("file:///etc/passwd")))
        assertNull(OpenUri.uriFrom(line("intent://x#Intent;end")))
        assertNull(OpenUri.uriFrom(line("https:")))
        assertNull(OpenUri.uriFrom(line("https://a\nb")))
        assertNull(OpenUri.uriFrom(body("""{"kind":"open-uri"}""")))
    }

    @Test fun an_app_link_names_a_package_and_nothing_else() {
        assertEquals("org.example.app", OpenUri.packageFrom("android-app://org.example.app"))
        assertEquals("org.example.app", OpenUri.packageFrom("android-app://org.example.app/"))
        assertNull(OpenUri.packageFrom("android-app://org.example.app/http/evil.example/x"))
        assertNull(OpenUri.packageFrom("android-app://org.example.app#Intent;end"))
        assertNull(OpenUri.packageFrom("android-app://nodots"))
        assertNull(OpenUri.packageFrom("https://org.example.app"))
        assertTrue(OpenUri.allowed("android-app://org.example.app"))
        assertFalse(OpenUri.allowed("android-app://org.example.app?x=1"))
        assertTrue(OpenUri.allowed("https://example.org/a"))
        assertFalse(OpenUri.allowed("intent://x"))
    }
}
