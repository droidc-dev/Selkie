package io.github.keplersj.selkie.service

import com.termux.terminal.TerminalSession
import com.termux.terminal.TerminalSessionClient
import io.github.keplersj.selkie.proot.Invocation

/**
 * A terminal running [inv]. Termux executes the first parameter and passes `args` on as the child's
 * whole argv, so the program is named in both. Without it the next argument becomes argv[0] and is
 * never read as an option.
 */
internal fun terminalSession(inv: Invocation, cwd: String, transcriptRows: Int, client: TerminalSessionClient) =
    TerminalSession(inv.argv.first(), cwd, inv.argv.toTypedArray(), inv.envArray, transcriptRows, client)
