package io.github.keplersj.selkie.link

import io.github.keplersj.selkie.usb.UsbBridge
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** One USB device as `usb-list` reports it. */
data class UsbListed(
    val bus: Int, val dev: Int, val vendorId: Int, val productId: Int, val allowed: Boolean,
    val manufacturer: String? = null, val product: String? = null, val serial: String? = null,
)

/**
 * The guest's `droidc usb list` and `droidc usb ask` (droidc's `docs/android-integration.md`): which
 * devices Android has and whether Selkie was granted each, and Android's prompt for one that wasn't.
 */
object UsbRequests {
    fun handle(bridge: UsbBridge?, m: GuestLinkMessage, send: (String) -> Unit) {
        val id = m.body["id"]?.jsonPrimitive?.longOrNull ?: return
        when {
            bridge == null || !bridge.available -> send(AdbRequests.refuse(id, "no-usb", "This device can't host USB devices"))
            !bridge.allowed -> send(AdbRequests.refuse(id, "not-allowed",
                "Selkie shares no devices while an unsigned image is installed"))
            m.kind == "usb-list" -> send(listReply(id, bridge.listed()))
            m.kind == "usb-ask" -> {
                val bus = m.body["bus"]?.jsonPrimitive?.intOrNull
                val dev = m.body["dev"]?.jsonPrimitive?.intOrNull
                if (bus == null || dev == null) send(AdbRequests.refuse(id, "bad-request", "usb-ask needs bus and dev"))
                else bridge.askFor(bus, dev) { answer ->
                    send(if (answer == null) AdbRequests.refuse(id, "gone", "That device is no longer plugged in")
                    else askReply(id, answer))
                }
            }
            else -> AdbRequests.unhandled(m)?.let(send)
        }
    }

    fun listReply(id: Long, devices: List<UsbListed>): String = buildJsonObject {
        put("kind", "reply"); put("id", id); put("ok", true)
        put("devices", buildJsonArray {
            for (d in devices) add(buildJsonObject {
                put("bus", d.bus); put("dev", d.dev); put("vendor_id", d.vendorId); put("product_id", d.productId)
                put("allowed", d.allowed)
                // omitted rather than null or empty, as droidc asks
                d.manufacturer?.takeIf { it.isNotBlank() }?.let { put("manufacturer", it) }
                d.product?.takeIf { it.isNotBlank() }?.let { put("product", it) }
                d.serial?.takeIf { it.isNotBlank() }?.let { put("serial", it) }
            })
        })
    }.toString()

    fun askReply(id: Long, allowed: Boolean): String = buildJsonObject {
        put("kind", "reply"); put("id", id); put("ok", true); put("allowed", allowed)
    }.toString()
}
