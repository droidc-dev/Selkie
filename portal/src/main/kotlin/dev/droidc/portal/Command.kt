package dev.droidc.portal

import java.io.File

/** A `droidc` command in the container, ready to run: what the host's own engine makes of it. */
class Command(val argv: List<String>, val env: Map<String, String>) {
    /** What it says goes to the end of [log]; its output and input are the caller's. */
    fun process(log: File): ProcessBuilder = ProcessBuilder(argv)
        .redirectError(ProcessBuilder.Redirect.appendTo(log))
        .apply { environment().apply { clear(); putAll(env) } }
}
