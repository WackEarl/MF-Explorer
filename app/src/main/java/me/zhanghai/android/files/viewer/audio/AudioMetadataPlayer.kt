/*
 * Copyright (c) 2026 WackEarl
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.audio

import androidx.annotation.OptIn
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import java.lang.reflect.InvocationHandler
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.lang.reflect.Proxy

/**
 * The player that the session shows to its controllers: [player] with the metadata that
 * [AudioMetadataMerge] makes of what it reports.
 *
 * The getter alone is not enough: the session does not ask for the metadata again when it hears
 * that it changed, it takes the one that the event carries, and a [ForwardingPlayer] passes that
 * on as it is. So the listeners that the session adds are wrapped, and the wrapper merges the
 * metadata of the event. Other events go through as they are, and the player of `onEvents` is
 * this player, which the [ForwardingPlayer] already takes care of.
 *
 * A change from one item to the next is also told as a change of the metadata, even where the
 * player says nothing of it: the tags of two files without tags are the same to
 * [MediaMetadata.equals], which leaves the extras (the fallback) out, so the player does not see
 * a change and the controllers would keep the file name and the cover of the item before.
 *
 * The wrapper finds `onMediaMetadataChanged` and `onMediaItemTransition` by their names, which
 * R8 must not change: see the keep rule in `proguard-rules.pro` and
 * `.github/scripts/check-r8-listener-names.sh`, which the release smoke test runs.
 */
@OptIn(UnstableApi::class)
class AudioMetadataPlayer(player: Player) : ForwardingPlayer(player) {
    private val listeners = mutableMapOf<Player.Listener, Player.Listener>()

    override fun getMediaMetadata(): MediaMetadata =
        AudioMetadataMerge.forDisplay(super.getMediaMetadata())

    override fun addListener(listener: Player.Listener) {
        if (listeners.containsKey(listener)) {
            return
        }
        val wrapper = MergingListener(listener) { super.getMediaMetadata() }.asListener()
        listeners[listener] = wrapper
        super.addListener(wrapper)
    }

    override fun removeListener(listener: Player.Listener) {
        listeners.remove(listener)?.let { super.removeListener(it) }
    }

    /**
     * Passes every call to [delegate], the metadata of a change merged. It is a proxy because
     * `Player.Listener` has a default method for each event and Kotlin's delegation does not pass
     * those on: a wrapper made with it would swallow all events but the ones it overrides.
     */
    private class MergingListener(
        private val delegate: Player.Listener,
        private val currentMetadata: () -> MediaMetadata
    ) : InvocationHandler {
        fun asListener(): Player.Listener =
            Proxy.newProxyInstance(
                Player.Listener::class.java.classLoader,
                arrayOf(Player.Listener::class.java),
                this
            ) as Player.Listener

        override fun invoke(proxy: Any, method: Method, args: Array<out Any?>?): Any? {
            val arguments = args.orEmpty()
            return when {
                // The session compares and removes its listeners by identity of the wrapper.
                method.name == "equals" && arguments.size == 1 -> proxy === arguments[0]
                method.name == "hashCode" && arguments.isEmpty() -> System.identityHashCode(proxy)
                method.name == "toString" && arguments.isEmpty() -> "Merging($delegate)"
                method.name == "onMediaMetadataChanged" && arguments.size == 1 -> {
                    delegate.onMediaMetadataChanged(AudioMetadataMerge.forDisplay(arguments[0] as MediaMetadata))
                    null
                }
                method.name == "onMediaItemTransition" && arguments.size == 2 ->
                    call(method, arguments).also {
                        delegate.onMediaMetadataChanged(AudioMetadataMerge.forDisplay(currentMetadata()))
                    }
                else -> call(method, arguments)
            }
        }

        // The spread copies an array of a few elements, once per event.
        @Suppress("SpreadOperator")
        private fun call(method: Method, arguments: Array<out Any?>): Any? =
            try {
                method.invoke(delegate, *arguments)
            } catch (e: InvocationTargetException) {
                throw e.cause ?: e
            }
    }
}
