package com.oak404.redcast.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.PersistableBundle
import android.widget.Toast
import androidx.compose.foundation.combinedClickable
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import com.oak404.redcast.data.Gif
import java.net.URI

internal enum class LinkKind(val path: String) { Clip("watch"), Creator("users") }

internal class PublicLink private constructor(val kind: LinkKind, val key: String) {
    val url get() = "https://www.redgifs.com/${kind.path}/$key"

    companion object {
        private val keyPattern = Regex("[A-Za-z0-9_-]{1,128}")
        fun of(kind: LinkKind, key: String): PublicLink? =
            if (keyPattern.matches(key)) PublicLink(kind, key) else null

        fun parse(text: String): PublicLink? {
            if (text.length > 2048) return null
            val uri = runCatching { URI(text) }.getOrNull() ?: return null
            if (uri.scheme != "https" || uri.rawAuthority?.lowercase() !in
                setOf("redgifs.com", "www.redgifs.com")) return null
            val parts = uri.rawPath.removePrefix("/").removeSuffix("/").split('/')
            if (parts.size != 2) return null
            val kind = LinkKind.entries.firstOrNull { it.path == parts[0] } ?: return null
            return of(kind, parts[1])
        }
    }
}

internal val Gif.clipLink get() = PublicLink.of(LinkKind.Clip, id)
internal val Gif.creatorLink get() = PublicLink.of(LinkKind.Creator, userName)

internal fun PublicLink.share(context: Context) {
    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, url)
    context.startActivity(Intent.createChooser(send, null))
}

internal fun PublicLink.copyLink(context: Context) {
    val clip = ClipData.newPlainText("Redcast link", url)
    // Suppress the system clipboard preview where supported.
    clip.description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
    context.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
    if (android.os.Build.VERSION.SDK_INT < 33) Toast.makeText(context, "Link copied", Toast.LENGTH_SHORT).show()
}

@Composable
internal fun Modifier.galleryActions(gif: Gif, open: () -> Unit): Modifier {
    var menu by remember(gif.id) { mutableStateOf(false) }
    val context = LocalContext.current
    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
        gif.clipLink?.let { link ->
            DropdownMenuItem(text = { Text("Share clip") }, onClick = { menu = false; link.share(context) })
            DropdownMenuItem(text = { Text("Copy link") }, onClick = { menu = false; link.copyLink(context) })
        }
        gif.creatorLink?.let { link ->
            DropdownMenuItem(text = { Text("Share creator") }, onClick = { menu = false; link.share(context) })
        }
    }
    return combinedClickable(onClick = open, onLongClickLabel = "Share or copy link", onLongClick = { menu = true })
}
