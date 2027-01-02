package io.github.keplersj.selkie.platform

import dev.droidc.portal.Command
import io.github.keplersj.selkie.proot.Invocation

/** This command, as the portal library (:portal) runs one. */
fun Invocation.command(): Command = Command(argv, env)
