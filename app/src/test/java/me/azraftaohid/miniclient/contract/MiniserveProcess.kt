package me.azraftaohid.miniclient.contract

import java.io.Closeable
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.decodeCertificatePem

/** The two supported servers, in the order in which `MINISERVE_BINS` lists them. */
enum class MiniserveVersion(val versionOutput: String) {
    FORK("miniserve 0.35.0-azraftaohid.5"),
    UPSTREAM("miniserve 0.35.0");

    /** Fails, and never skips, if the binary is missing. A skipped contract test would look like a pass. */
    fun binary(): File = miniserveBinaries(System.getenv(BINS_VARIABLE))[ordinal]
}

/** A real miniserve that serves one disposable folder on a loopback port until it is closed. */
class MiniserveProcess private constructor(
    private val process: Process,
    port: Int,
    certificate: File?,
    private val log: File,
) : Closeable {

    /** Without a trailing slash. */
    val baseUrl: String = "${if (certificate != null) "https" else "http"}://$LOOPBACK:$port"

    /** Only asks whether the server is up, so it does not check the host name. */
    private val healthcheckClient = OkHttpClient.Builder().callTimeout(1, TimeUnit.SECONDS).apply {
        if (certificate == null) return@apply
        val trust = HandshakeCertificates.Builder()
            .addTrustedCertificate(certificate.readText().decodeCertificatePem())
            .build()
        sslSocketFactory(trust.sslSocketFactory(), trust.trustManager).hostnameVerifier { _, _ -> true }
    }.build()

    // Also stops the server if the test JVM is stopped before `close` runs.
    private val shutdownHook = Thread { process.destroyForcibly() }

    init {
        Runtime.getRuntime().addShutdownHook(shutdownHook)
    }

    val isAlive: Boolean get() = process.isAlive

    /** Everything the server has printed so far. */
    fun output(): String = log.readText()

    override fun close() {
        process.destroy()
        if (!process.waitFor(5, TimeUnit.SECONDS)) {
            process.destroyForcibly()
            process.waitFor(5, TimeUnit.SECONDS)
        }
        // Throws if the JVM is already shutting down, and then the hook does its work anyway.
        runCatching { Runtime.getRuntime().removeShutdownHook(shutdownHook) }
        log.delete()
    }

    private fun awaitHealthy(healthcheckUrl: String) {
        val deadline = System.nanoTime() + STARTUP_TIMEOUT_NANOS
        var lastProblem: String? = null
        while (System.nanoTime() < deadline) {
            if (!process.isAlive) {
                throw AssertionError("miniserve exited with ${process.exitValue()} while starting:\n${output()}")
            }
            val problem = healthProblem(healthcheckUrl)
            // Checked again after the answer, in case another process answered on this port.
            if (problem == null && process.isAlive) return
            lastProblem = problem
            Thread.sleep(50)
        }
        throw AssertionError("miniserve was not ready within 30 seconds ($lastProblem):\n${output()}")
    }

    /** Returns null if the server is ready. */
    private fun healthProblem(url: String): String? {
        val request = Request.Builder().url(url).header("Connection", "close").build()
        return try {
            healthcheckClient.newCall(request).execute().use { if (it.code == 200) null else "status ${it.code}" }
        } catch (e: IOException) {
            e.toString()
        }
    }

    companion object {
        const val HEALTHCHECK_PATH = "/__miniserve_internal/healthcheck"
        private const val LOOPBACK = "127.0.0.1"
        private const val START_ATTEMPTS = 3
        private val STARTUP_TIMEOUT_NANOS = TimeUnit.SECONDS.toNanos(30)

        /** Starts [version] on [folder] and returns once it answers. [options] are passed on as they are. */
        fun start(version: MiniserveVersion, folder: File, vararg options: String): MiniserveProcess {
            val binary = version.binary()
            repeat(START_ATTEMPTS - 1) {
                try {
                    return launch(binary, folder, options)
                } catch (e: AssertionError) {
                    // Another process can take the free port before miniserve binds it.
                    if (e.message?.contains("Failed to bind") != true) throw e
                }
            }
            return launch(binary, folder, options)
        }

        private fun launch(binary: File, folder: File, options: Array<out String>): MiniserveProcess {
            val port = ServerSocket(0, 1, InetAddress.getByName(LOOPBACK)).use { it.localPort }
            val log = File.createTempFile("miniserve-", ".log")
            // The folder comes first. After `-u`, which takes an optional value, it would be read as that value.
            val command = listOf(binary.path, folder.path, "-i", LOOPBACK, "-p", "$port") + options
            val process = ProcessBuilder(command)
                .redirectErrorStream(true)
                .redirectOutput(log)
                .apply { environment().keys.removeAll { it.startsWith("MINISERVE_") } }
                .start()
            val server = MiniserveProcess(process, port, valueOf("--tls-cert", options)?.let(::File), log)
            try {
                // A route prefix, unlike a random route, also applies to the healthcheck.
                val prefix = valueOf("--route-prefix", options)?.let { "/$it" }.orEmpty()
                server.awaitHealthy(server.baseUrl + prefix + HEALTHCHECK_PATH)
            } catch (e: Throwable) {
                server.close()
                throw e
            }
            return server
        }

        private fun valueOf(option: String, options: Array<out String>): String? =
            options.indexOf(option).takeIf { it >= 0 }?.let { options[it + 1] }
    }
}

private const val BINS_VARIABLE = "MINISERVE_BINS"

/** Parses `<fork binary>:<upstream binary>`. */
internal fun miniserveBinaries(value: String?): List<File> {
    val usage = "Set $BINS_VARIABLE=<fork binary>:<upstream binary>. " +
        "See docs/TARGET_BLUEPRINT.md, section 7.1."
    if (value.isNullOrBlank()) throw AssertionError("$BINS_VARIABLE is not set. $usage")

    val binaries = value.split(File.pathSeparatorChar).map(::File)
    if (binaries.size != MiniserveVersion.entries.size) {
        throw AssertionError("$BINS_VARIABLE must list exactly two binaries, but is \"$value\". $usage")
    }
    binaries.forEach {
        if (!it.isFile) throw AssertionError("$BINS_VARIABLE names \"$it\", which does not exist. $usage")
        if (!it.canExecute()) throw AssertionError("$BINS_VARIABLE names \"$it\", which is not executable. $usage")
    }
    return binaries
}
