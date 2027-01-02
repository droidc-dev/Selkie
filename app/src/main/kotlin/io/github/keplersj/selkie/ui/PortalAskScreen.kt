package io.github.keplersj.selkie.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import io.github.keplersj.selkie.link.AndroidState
import io.github.keplersj.selkie.link.PortalAsks
import io.github.keplersj.selkie.link.PortalAsks.Reply

/** The words of the portal's questions. An app's name and what it opens are the container's own. */
internal object PortalAskText {
    fun wallpaper(container: String) = "Let a Linux app in $container change your wallpaper?"
    const val WALLPAPER_DETAIL = "It can set a picture on the home screen and the lock screen now, and again later " +
        "without asking."
    const val LOCATION_FOOT = "Android asks next, if it hasn't allowed Selkie the location yet. You can change your " +
        "answer in Selkie, under Android permissions."
    const val OPEN_WITH = "Open with which Linux app?"
    fun asked(app: String?, container: String) =
        if (app == null) "$container doesn't say which." else "$app, as $container calls it."
}

/** A portal's question for a Linux app in a container. The answers wake as the camera's do. */
@Composable
fun PortalAskScreen(q: PortalAsks.Question, onReply: (Reply) -> Unit, awake: Boolean = false) {
    when (val r = q.request) {
        is PortalAsks.ChooseApp -> ChooseAppAsk(q, r, onReply, awake)
        is PortalAsks.Access -> if (r.what == PortalAsks.What.Location) LocationAsk(q, onReply, awake) else WallpaperAsk(q, onReply, awake)
    }
}

@Composable
private fun LocationAsk(q: PortalAsks.Question, onReply: (Reply) -> Unit, awake: Boolean) {
    val a = AndroidState.Access.Location
    AskPage(q, SelkieIcons.Device,
        title = if (q.sealed) StateAccessText.askSealed(a, q.container) else StateAccessText.ask(a),
        body = if (q.sealed) StateAccessText.detailSealed(a, q.container) else StateAccessText.detail(a), awake = awake) { ready ->
        AskedBy(q)
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Answer("Allow", AskShapes.first, ready) { onReply(Reply.Allow) }
            Answer("Only until everything stops", AskShapes.middle, ready) { onReply(Reply.ThisTime) }
            Answer("Don't allow", AskShapes.last, ready) { onReply(Reply.Deny) }
        }
        MutedText(PortalAskText.LOCATION_FOOT)
    }
}

@Composable
private fun WallpaperAsk(q: PortalAsks.Question, onReply: (Reply) -> Unit, awake: Boolean) {
    AskPage(q, SelkieIcons.Device, title = PortalAskText.wallpaper(q.container), body = PortalAskText.WALLPAPER_DETAIL,
        awake = awake) { ready ->
        AskedBy(q)
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Answer("Allow", AskShapes.first, ready) { onReply(Reply.Allow) }
            Answer("Don't allow", AskShapes.last, ready) { onReply(Reply.Deny) }
        }
    }
}

@Composable
private fun ChooseAppAsk(q: PortalAsks.Question, r: PortalAsks.ChooseApp, onReply: (Reply) -> Unit, awake: Boolean) {
    AskPage(q, SelkieIcons.Apps, title = PortalAskText.OPEN_WITH,
        body = r.opens ?: "An app in ${q.container} is opening something.", awake = awake) { ready ->
        Group {
            for (app in r.apps) GroupItem(app.name,
                supporting = if (app.id == r.last) "Your usual choice" else null,
                leading = { Icon(SelkieIcons.Open, contentDescription = null) },
                onClick = { if (ready) onReply(Reply.App(app.id)) })
        }
        Answer("Cancel", AskShapes.whole, ready) { onReply(Reply.Dismissed) }
        AskedBy(q)
    }
}

@Composable
private fun AskedBy(q: PortalAsks.Question) {
    Group {
        DetailItem("Asked by", listOfNotNull(q.container, q.image).joinToString(" · "))
        GroupItem("Which program asked", supporting = PortalAskText.asked(q.request.app, q.container), muted = true)
    }
}
