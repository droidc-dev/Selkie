package io.github.keplersj.selkie.service

internal fun cpuGroupWarning(cpuset: String?): String? =
    if (cpuset?.trim() == "/background") "Selkie is in Android's background CPU group; speed may be reduced"
    else null

internal fun cpuGroupNotificationText(text: String, warning: String?): String =
    listOfNotNull(warning, text).joinToString(" · ")
