package me.azraftaohid.miniclient.storage

import java.io.File
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking

/**
 * Runs [block] with a scope for one or more stores, and closes them afterwards. A second call then sees
 * only what is on the disk, like the app after a restart.
 */
internal fun <T> withStores(block: suspend (CoroutineScope) -> T): T = runBlocking {
    val scope = JsonStore.defaultScope()
    try {
        block(scope)
    } finally {
        requireNotNull(scope.coroutineContext[Job]).cancelAndJoin()
    }
}

/** Takes the place of the Android Keystore, which the JVM does not have. */
internal fun newKey(): SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

/** Every file below this folder. */
internal fun File.allFiles(): List<File> = walkTopDown().filter { it.isFile }.toList()
