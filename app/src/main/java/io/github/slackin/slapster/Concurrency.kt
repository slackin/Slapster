package io.github.slackin.slapster

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/** Runs [action] for every item, in order, with up to [count] at once. If one fails, the rest are cancelled. */
internal suspend fun <T> Collection<T>.forEachAtOnce(count: Int, action: suspend (T) -> Unit) = coroutineScope {
    val waiting = Channel<T>(Channel.UNLIMITED)
    this@forEachAtOnce.forEach { waiting.trySend(it) }
    waiting.close()
    repeat(minOf(count, size)) {
        launch {
            for (item in waiting) action(item)
        }
    }
}
