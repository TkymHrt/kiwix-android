package org.kiwix.kiwixmobile.core.main.reader

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import org.kiwix.kiwixmobile.core.R
import org.kiwix.kiwixmobile.core.main.KiwixWebView
import org.kiwix.kiwixmobile.core.reader.ZimFileReader
import org.kiwix.kiwixmobile.core.ui.models.ActionMenuItem
import kotlin.coroutines.resume

private const val IDLE_POLL_MS = 250L
private const val RECHECK_TICKS = 40
private const val DISCONNECT_TICKS = 32
private const val SCROLL_POLL_MS = 350L
private const val MAX_INPUT_LENGTH = 32_768

private fun KiwixWebView?.isTranslationSupported() = this?.context?.packageName == "dev.rodin.kiwix"

private fun CoreReaderViewModel.ReaderUiState.showsArticle() =
  !showNoBookOpenInReader && !showTabSwitcher && !shouldShowFullScreen

@Composable
internal fun ArticleTranslationBar(
  state: CoreReaderViewModel.ReaderUiState,
  toolbar: @Composable (List<ActionMenuItem>) -> Unit
) {
  var enabled by rememberSaveable { mutableStateOf(false) }
  var parallel by rememberSaveable { mutableStateOf(false) }
  val view = state.tabsState.currentWebView
  val revision = view?.articleRevision?.intValue ?: 0
  val visible = state.showsArticle()
  var entire by remember(view, revision, enabled) { mutableStateOf(false) }
  val all by rememberUpdatedState(entire)
  val paired by rememberUpdatedState(parallel)
  var status by remember(view, revision, enabled) { mutableStateOf(R.string.article_working) }
  var count by remember(view, revision, enabled) { mutableStateOf("") }
  val owner = LocalLifecycleOwner.current
  val ready = visible && view != null && revision != 0
  LaunchedEffect(view, parallel) {
    if (enabled) view?.evaluateJavascript("window.rodinReader?.mode($parallel)", null)
  }
  LaunchedEffect(view, revision, enabled, visible, owner) {
    if (!ready) return@LaunchedEffect
    owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
      if (!enabled) {
        view.translationTarget = null
        view.evaluateJavascript("window.rodinReader?.clear()", null)
      } else {
        try {
          status = R.string.article_working
          status = view.translateArticle({ paired }, { all }) { message, progress ->
            status = message
            count = progress
          }
        } catch (cancelled: CancellationException) {
          throw cancelled
        } catch (_: Exception) {
          status = R.string.article_failed
        }
      }
    }
  }
  KeepScreenOnDuringTranslation(view, visible && entire, status)
  Column {
    toolbar(translationActions(visible && view.isTranslationSupported(), enabled) { enabled = !enabled })
    if (enabled && visible && !state.findInPageUiState.visible) {
      TranslationControls(status, count, entire, parallel, { entire = !entire }, { parallel = !parallel })
    }
  }
}

@Composable
private fun translationActions(available: Boolean, enabled: Boolean, toggle: () -> Unit): List<ActionMenuItem> {
  if (!available) return emptyList()
  val label = if (enabled) R.string.article_stop else R.string.article_start
  return listOf(
    ActionMenuItem(
      contentDescription = label,
      iconButtonText = stringResource(label),
      testingTag = "articleTranslation",
      onClick = toggle
    )
  )
}

@Composable
private fun KeepScreenOnDuringTranslation(view: KiwixWebView?, active: Boolean, status: Int) {
  if (active && view != null && status == R.string.article_working) {
    DisposableEffect(view) {
      val keep = view.keepScreenOn
      view.keepScreenOn = true
      onDispose { view.keepScreenOn = keep }
    }
  }
}

@Composable
private fun TranslationControls(
  status: Int,
  count: String,
  entire: Boolean,
  parallel: Boolean,
  toggleEntire: () -> Unit,
  toggleParallel: () -> Unit
) {
  Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 12.dp)) {
    Text(
      stringResource(status) + count,
      style = MaterialTheme.typography.labelMedium,
      modifier = Modifier.weight(1f)
    )
    if (status == R.string.article_working || status == R.string.article_nearby) {
      TextButton(onClick = toggleEntire) {
        Text(stringResource(if (entire) R.string.article_limit else R.string.article_all))
      }
    }
    TextButton(onClick = toggleParallel) {
      Text(stringResource(if (parallel) R.string.article_only else R.string.article_parallel))
    }
  }
}

private suspend fun KiwixWebView.js(script: String): String =
  suspendCancellableCoroutine { continuation ->
    evaluateJavascript(script) { continuation.resume(it ?: "null") }
  }

private suspend fun KiwixWebView.translateArticle(
  parallel: () -> Boolean,
  entire: () -> Boolean,
  progress: (Int, String) -> Unit
): Int {
  val page = url.orEmpty().substringBefore('#')
  val info = articleInfo(page) ?: return R.string.article_none
  val session = ArticleSession(this, page, info)
  return session.run(parallel(), entire, progress)
}

private suspend fun KiwixWebView.articleInfo(page: String): JSONObject? {
  if (!page.startsWith(ZimFileReader.CONTENT_PREFIX)) return null
  val script = resources.openRawResource(R.raw.article_translation).bufferedReader().use { it.readText() }
  return js(script).takeUnless { it == "null" }?.let { JSONObject(it) }?.takeIf { it.getInt("size") > 0 }
}

private class ArticleSession(private val view: KiwixWebView, private val page: String, info: JSONObject) {
  private val language = info.getString("lang").substringBefore('-').lowercase()
  private val from = if (language == "en" || language == "ja") language else ""
  private val to = if (from == "ja") "en" else "ja"
  private val api = "window.rodinReader"
  private val same = "$api?.info.id === ${JSONObject.quote(info.getString("id"))}"
  private val total = info.getInt("size")
  private val article = "${view.archiveId}:$page"
  private var client: ParagraphClient? = null
  private var failed = false

  suspend fun run(parallel: Boolean, entire: () -> Boolean, progress: (Int, String) -> Unit): Int {
    view.translationTarget = to
    view.js("if ($same) $api.mode($parallel)")
    try {
      while (view.url?.substringBefore('#') == page) {
        val part = next(entire(), progress) ?: break
        if (part.optBoolean("idle")) {
          waitForScroll(entire)
        } else if (!translate(part)) {
          return R.string.article_model
        }
      }
    } finally {
      client?.close()
      view.evaluateJavascript("if ($same) $api.discard()", null)
    }
    return if (failed) R.string.article_partial else R.string.article_done
  }

  private suspend fun next(entire: Boolean, progress: (Int, String) -> Unit): JSONObject? {
    val counts = view.js("$same ? $api.counts() : null")
    if (counts == "null") return null
    val result = JSONObject(counts)
    failed = result.getInt("failed") > 0
    val count = "  ${result.getInt("done")} / $total"
    val json = view.js("$same ? $api.next($entire) : null")
    val part = json.takeUnless { it == "null" }?.let { JSONObject(it) }
    val status = when {
      part?.optBoolean("idle") != true -> R.string.article_working
      failed -> R.string.article_partial
      else -> R.string.article_nearby
    }
    progress(status, count)
    return part
  }

  private suspend fun waitForScroll(entire: () -> Boolean) {
    val position = view.scrollY
    var ticks = 0
    while (position == view.scrollY && !entire() && ticks < RECHECK_TICKS) {
      delay(IDLE_POLL_MS)
      if (++ticks == DISCONNECT_TICKS) {
        client?.close()
        client = null
      }
    }
  }

  private suspend fun translate(part: JSONObject): Boolean {
    val index = part.getInt("i")
    val source = part.getString("text")
    val reply = if (source.length <= MAX_INPUT_LENGTH) request(index, source) ?: return true else null
    val text = reply?.data?.getString("text").orEmpty()
    val modelMissing = reply?.data?.getString("error") == "model"
    if (!modelMissing) {
      if (text.isEmpty()) failed = true
      view.js("if ($same) $api.apply($index, ${JSONObject.quote(text)}, '$to')")
    }
    return !modelMissing
  }

  private suspend fun request(index: Int, source: String) = coroutineScope {
    val connection = client ?: ParagraphClient(view.context.applicationContext).also {
      client = it
      it.connect()
    }
    val start = view.scrollY
    val work = async {
      connection.translate(source, from, to, article) { prefix ->
        view.js("if ($same) $api.apply($index, ${JSONObject.quote(prefix)}, '$to', true)")
      }
    }
    while (!work.isCompleted && kotlin.math.abs(view.scrollY - start) < view.height * 2) {
      withTimeoutOrNull(SCROLL_POLL_MS) { work.await() }
    }
    if (work.isCompleted) {
      work.await()
    } else {
      work.cancel()
      view.js("if ($same) $api.discard($index)")
      null
    }
  }
}
