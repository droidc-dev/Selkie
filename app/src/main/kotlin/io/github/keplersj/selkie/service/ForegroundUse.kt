package io.github.keplersj.selkie.service

/**
 * What Selkie's foreground service declares to Android while it runs: always "special use" (a Linux
 * environment), plus the microphone and the camera while a container is using them, so they keep
 * working once Selkie leaves the screen and Android's own indicators and the notification say so.
 * The values are `ServiceInfo.FOREGROUND_SERVICE_TYPE_*`.
 */
object ForegroundUse {
    const val SPECIAL_USE = 1 shl 30
    const val MICROPHONE = 1 shl 7
    const val CAMERA = 1 shl 6
    const val MEDIA_PROJECTION = 1 shl 5

    /** The types for [sdk]: none before Android 14 named them this way; the capture types only while in use. */
    fun types(sdk: Int, microphone: Boolean, camera: Boolean, screen: Boolean = false): Int = when {
        sdk < 34 -> 0
        else -> SPECIAL_USE or (if (microphone) MICROPHONE else 0) or (if (camera) CAMERA else 0) or
            (if (screen) MEDIA_PROJECTION else 0)
    }

    /** What the ongoing notification adds, such as `Microphone and camera in use`, or null. */
    fun text(microphone: Boolean, camera: Boolean, screen: Boolean): String? =
        listOfNotNull(text(microphone, camera), "Sharing the screen".takeIf { screen }).joinToString(" · ").ifEmpty { null }

    fun text(microphone: Boolean, camera: Boolean): String? = when {
        microphone && camera -> "Microphone and camera in use"
        microphone -> "Microphone in use"
        camera -> "Camera in use"
        else -> null
    }
}
