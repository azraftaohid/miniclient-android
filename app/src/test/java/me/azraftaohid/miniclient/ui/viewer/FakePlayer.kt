package me.azraftaohid.miniclient.ui.viewer

import androidx.media3.common.FlagSet
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import java.lang.reflect.Proxy
import java.util.concurrent.CopyOnWriteArrayList

/** Stands in for ExoPlayer, which does not run on the JVM. */
internal class FakePlayer {
    private val listeners = CopyOnWriteArrayList<Player.Listener>()

    @Volatile
    private var error: PlaybackException? = null

    @Volatile
    var releases = 0
        private set

    val player: Player =
        Proxy.newProxyInstance(Player::class.java.classLoader, arrayOf(Player::class.java)) { proxy, method, arguments ->
            when (method.name) {
                "addListener" -> listeners.add(arguments[0] as Player.Listener).let { }
                "removeListener" -> listeners.remove(arguments[0]).let { }
                "release" -> releases++.let { }
                "getPlayerError" -> error
                "getCurrentTracks" -> Tracks.EMPTY
                "equals" -> proxy === arguments[0]
                "hashCode" -> System.identityHashCode(proxy)
                "toString" -> "FakePlayer"
                else -> throw UnsupportedOperationException(method.name)
            }
        } as Player

    fun fail(code: Int) {
        error = PlaybackException(null, null, code)
        listeners.forEach { it.onEvents(player, Player.Events(FlagSet.Builder().build())) }
    }
}
