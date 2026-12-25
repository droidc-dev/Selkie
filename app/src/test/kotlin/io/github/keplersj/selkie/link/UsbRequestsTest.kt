package io.github.keplersj.selkie.link

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UsbRequestsTest {
    @Test fun `a list reply carries each device as droidc reads it`() {
        val reply = Json.parseToJsonElement(UsbRequests.listReply(7, listOf(
            UsbListed(1, 5, 0x18d1, 0x4ee0, allowed = true, manufacturer = "Google", product = "Pixel", serial = "ABC"),
            UsbListed(1, 6, 0x0781, 0x5581, allowed = false, manufacturer = " ", product = null),
        ))).jsonObject
        assertEquals("reply", reply["kind"]!!.jsonPrimitive.content)
        assertEquals(7, reply["id"]!!.jsonPrimitive.int)
        assertTrue(reply["ok"]!!.jsonPrimitive.boolean)
        val (a, b) = reply["devices"]!!.jsonArray.map { it.jsonObject }
        assertEquals(0x18d1, a["vendor_id"]!!.jsonPrimitive.int)
        assertEquals(0x4ee0, a["product_id"]!!.jsonPrimitive.int)
        assertEquals(5, a["dev"]!!.jsonPrimitive.int)
        assertTrue(a["allowed"]!!.jsonPrimitive.boolean)
        assertEquals("ABC", a["serial"]!!.jsonPrimitive.content)
        assertFalse(b["allowed"]!!.jsonPrimitive.boolean)
        // blank or missing strings are left out, not sent as null or empty
        assertEquals(setOf("bus", "dev", "vendor_id", "product_id", "allowed"), b.keys)
    }

    @Test fun `an ask reply says what the person answered`() {
        val no = Json.parseToJsonElement(UsbRequests.askReply(3, false)).jsonObject
        assertTrue(no["ok"]!!.jsonPrimitive.boolean)
        assertFalse(no["allowed"]!!.jsonPrimitive.boolean)
    }
}
