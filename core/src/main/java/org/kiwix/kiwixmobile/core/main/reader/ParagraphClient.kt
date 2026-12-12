package org.kiwix.kiwixmobile.core.main.reader

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeoutOrNull

/** Bound only while the visible reader is requesting translations. */
internal class ParagraphClient(private val context: Context) : ServiceConnection, AutoCloseable {
  private val connected = CompletableDeferred<Messenger>()

  // Each preview replaces the previous one. A slow WebView needs only the latest snapshot.
  private val replies = Channel<Message>(Channel.CONFLATED)
  private var bound = false
  private var sequence = 0
  private val target = "dev.rodin.mt"
  private val receiver = Messenger(
    Handler(Looper.getMainLooper()) { message ->
      if (message.arg1 == sequence) replies.trySend(Message.obtain(message))
      true
    }
  )

  override fun onServiceConnected(name: ComponentName, binder: IBinder) {
    connected.complete(Messenger(binder))
  }

  override fun onServiceDisconnected(name: ComponentName) {
    connected.cancel()
    replies.close()
  }

  override fun onBindingDied(name: ComponentName) = onServiceDisconnected(name)
  override fun onNullBinding(name: ComponentName) = onServiceDisconnected(name)

  suspend fun connect() {
    check(context.packageManager.checkSignatures(context.packageName, target) == PackageManager.SIGNATURE_MATCH)
    val intent = Intent().setClassName(target, "$target.TranslationService")
    bound = context.bindService(intent, this, Context.BIND_AUTO_CREATE)
    check(bound && withTimeoutOrNull(CONNECT_TIMEOUT_MS) { connected.await() } != null)
  }

  suspend fun translate(
    source: String,
    from: String,
    to: String,
    article: String,
    preview: suspend (String) -> Unit
  ): Message {
    val service = connected.await()
    val id = ++sequence
    val request = Message.obtain(null, 1, id, 0)
    request.replyTo = receiver
    request.data.putString("text", source)
    request.data.putString("from", from)
    request.data.putString("to", to)
    request.data.putString("article", article)
    request.data.putBoolean("stream", true)
    service.send(request)
    var finished = false
    try {
      val result = checkNotNull(
        withTimeoutOrNull(TRANSLATE_TIMEOUT_MS) {
          var reply = replies.receive()
          while (reply.arg1 != id || reply.what == PREVIEW) {
            if (reply.arg1 == id) preview(reply.data.getString("text").orEmpty())
            reply = replies.receive()
          }
          reply
        }
      )
      finished = true
      return result
    } finally {
      if (!finished) {
        val cancel = Message.obtain(null, 2, id, 0)
        cancel.replyTo = receiver
        runCatching { service.send(cancel) }
      }
    }
  }

  override fun close() {
    if (bound) context.unbindService(this)
    bound = false
    replies.close()
  }

  private companion object {
    const val PREVIEW = 5
    const val CONNECT_TIMEOUT_MS = 10_000L
    const val TRANSLATE_TIMEOUT_MS = 180_000L
  }
}
