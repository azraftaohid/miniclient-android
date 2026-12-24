package me.azraftaohid.miniclient.contract

import java.io.File
import java.util.concurrent.TimeUnit
import me.azraftaohid.miniclient.core.RemotePath
import me.azraftaohid.miniclient.core.Sorting
import me.azraftaohid.miniclient.core.TypedAddress
import me.azraftaohid.miniclient.protocol.HttpClients
import me.azraftaohid.miniclient.protocol.Listing
import me.azraftaohid.miniclient.protocol.MiniserveApi
import me.azraftaohid.miniclient.protocol.ServerAccess
import me.azraftaohid.miniclient.protocol.ServerPage
import okhttp3.tls.HeldCertificate

/** A server whose root is known, as after connecting to it. */
internal class Connection(val api: MiniserveApi, val listing: Listing) {
    suspend fun list(folder: RemotePath, sorting: Sorting = Sorting()): Listing =
        api.openFolder(folder, sorting).asFolder()
}

/** @param path the path of the server's address, encoded and without a slash at the start */
internal fun MiniserveProcess.access(path: String = "", user: String = "", password: String = ""): ServerAccess {
    val typed = requireNotNull(TypedAddress.parseOrNull("$baseUrl/$path"))
    return ServerAccess(typed.withScheme(requireNotNull(typed.scheme)), user, password)
}

internal fun MiniserveProcess.api(path: String = "", user: String = "", password: String = ""): MiniserveApi =
    MiniserveApi(HttpClients(), access(path, user, password))

/** Opens the address, which must be a folder, and learns the server's root from its page. */
internal suspend fun MiniserveProcess.connect(path: String = "", user: String = "", password: String = ""): Connection {
    val listing = api(path, user, password).openAddress().asFolder()
    return Connection(MiniserveApi(HttpClients(), access(path, user, password), listing.root), listing)
}

internal fun ServerPage.asFolder(): Listing =
    (this as? ServerPage.Folder)?.listing ?: throw AssertionError("Not a folder: $this")

/** The route that `--random-route` chose. The server prints it while it starts. */
internal fun MiniserveProcess.randomRoute(): String {
    val address = Regex(Regex.escape(baseUrl) + """/(\w+)""")
    val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
    while (System.nanoTime() < deadline) {
        address.find(output())?.let { return it.groupValues[1] }
        Thread.sleep(50)
    }
    throw AssertionError("The server did not print its address:\n${output()}")
}

internal fun pathOf(vararg names: String) = RemotePath(names.toList())

/** Writes a file, and creates its folder if needed. */
internal fun File.write(path: String, content: String = "hello\n"): File =
    resolve(path).apply { parentFile?.mkdirs() }.apply { writeText(content) }

/** miniserve cannot read the elliptic curve keys that [HeldCertificate] writes. */
internal fun serverCertificate(): HeldCertificate.Builder = HeldCertificate.Builder().rsa2048()

/** Writes the certificate and its key into [folder], and returns the options that make miniserve use them. */
internal fun HeldCertificate.writeTo(folder: File): Array<String> {
    val certificate = folder.write("cert.pem", certificatePem())
    val key = folder.write("key.pem", privateKeyPkcs8Pem())
    return arrayOf("--tls-cert", certificate.path, "--tls-key", key.path)
}
