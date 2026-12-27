package me.azraftaohid.miniclient.ui.settings

import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import me.azraftaohid.miniclient.core.ServerError
import me.azraftaohid.miniclient.servers.TrustedCertificateStore
import me.azraftaohid.miniclient.storage.SettingsStore
import me.azraftaohid.miniclient.storage.whileFull
import me.azraftaohid.miniclient.storage.withStores
import okhttp3.tls.HeldCertificate
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class CertificatesViewModelTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val noBackup get() = folder.root.resolve("no_backup")

    @Before
    fun setMain() = Dispatchers.setMain(Dispatchers.Unconfined)

    @After
    fun resetMain() = Dispatchers.resetMain()

    private fun newCa(name: String): HeldCertificate =
        HeldCertificate.Builder().certificateAuthority(0).commonName(name).build()

    private fun test(
        files: Map<String, () -> InputStream?> = emptyMap(),
        block: suspend (CertificatesViewModel, TrustedCertificateStore) -> Unit,
    ) = withStores { scope ->
        val store = TrustedCertificateStore(noBackup, scope)
        val settings = SettingsStore(folder.root.resolve("files"), noBackup, scope)
        val viewModel = CertificatesViewModel(
            store = store,
            settings = settings,
            openCertificate = { uri -> files[uri]?.invoke() },
            ioDispatcher = Dispatchers.Unconfined,
        )
        block(viewModel, store)
    }

    private suspend fun CertificatesViewModel.awaitState(predicate: (CertificatesState) -> Boolean): CertificatesState =
        withTimeout(5_000) { state.first(predicate) }

    @Test
    fun `imports single PEM, multi-cert PEM, and DER CAs after confirmation`() {
        val caPem = newCa("Home Root CA")
        val caBundle1 = newCa("Lab Root CA")
        val caBundle2 = newCa("Office Root CA")
        val caDer = newCa("DER Root CA")

        val files = mapOf<String, () -> InputStream?>(
            "content://single-pem" to { ByteArrayInputStream(caPem.certificatePem().toByteArray()) },
            "content://multi-pem" to {
                ByteArrayInputStream((caBundle1.certificatePem() + "\n" + caBundle2.certificatePem()).toByteArray())
            },
            "content://single-der" to { ByteArrayInputStream(caDer.certificate.encoded) },
        )

        test(files) { viewModel, store ->
            viewModel.awaitState { it.certificates != null }

            // Single PEM
            viewModel.importFromUri("content://single-pem")
            val pending1 = viewModel.awaitState { it.pendingImport != null }.pendingImport!!
            assertEquals(listOf("Home Root CA"), pending1.certificates.map { it.name })
            assertEquals(0, pending1.duplicateCount)
            assertEquals(emptyList<String>(), store.certificates.first().map { it.details.name })

            viewModel.confirmImport()
            viewModel.awaitState { it.pendingImport == null && it.certificates?.size == 1 }

            // Multi-cert PEM bundle
            viewModel.importFromUri("content://multi-pem")
            val pending2 = viewModel.awaitState { it.pendingImport != null }.pendingImport!!
            assertEquals(listOf("Lab Root CA", "Office Root CA"), pending2.certificates.map { it.name })

            viewModel.confirmImport()
            viewModel.awaitState { it.pendingImport == null && it.certificates?.size == 3 }

            // Single DER
            viewModel.importFromUri("content://single-der")
            val pending3 = viewModel.awaitState { it.pendingImport != null }.pendingImport!!
            assertEquals(listOf("DER Root CA"), pending3.certificates.map { it.name })

            viewModel.confirmImport()
            val finalState = viewModel.awaitState { it.pendingImport == null && it.certificates?.size == 4 }
            assertEquals(
                listOf("Home Root CA", "Lab Root CA", "Office Root CA", "DER Root CA"),
                finalState.certificates!!.map { it.details.name },
            )
        }
    }

    @Test
    fun `cancelling import confirmation leaves stored certificates unchanged`() {
        val ca = newCa("Cancelled CA")
        test(mapOf("content://ca" to { ByteArrayInputStream(ca.certificatePem().toByteArray()) })) { viewModel, store ->
            viewModel.awaitState { it.certificates != null }

            viewModel.importFromUri("content://ca")
            val pending = viewModel.awaitState { it.pendingImport != null }
            assertEquals(listOf("Cancelled CA"), pending.pendingImport!!.certificates.map { it.name })

            viewModel.cancelImport()
            val afterCancel = viewModel.awaitState { it.pendingImport == null }
            assertEquals(emptyList<String>(), afterCancel.certificates!!.map { it.details.name })
            assertTrue(store.certificates.first().isEmpty())
        }
    }

    @Test
    fun `rejects garbage, empty, oversized, private key, non-CA leaf, and unreadable files`() {
        val ca = newCa("CA With Key")
        val leaf = HeldCertificate.Builder().commonName("server.local").build()
        var bytesReadFromHugeStream = 0
        val hugeStream = {
            object : InputStream() {
                private var remaining = 2 * 1024 * 1024
                override fun read(): Int {
                    if (remaining <= 0) return -1
                    remaining--
                    bytesReadFromHugeStream++
                    return 'A'.code
                }

                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    if (remaining <= 0) return -1
                    val toRead = minOf(len, remaining)
                    b.fill('A'.code.toByte(), off, off + toRead)
                    remaining -= toRead
                    bytesReadFromHugeStream += toRead
                    return toRead
                }
            }
        }

        val files = mapOf<String, () -> InputStream?>(
            "content://garbage" to { ByteArrayInputStream("definitely not a certificate".toByteArray()) },
            "content://empty" to { ByteArrayInputStream(ByteArray(0)) },
            "content://huge" to hugeStream,
            "content://pem-key" to { ByteArrayInputStream(ca.privateKeyPkcs8Pem().toByteArray()) },
            "content://der-key" to { ByteArrayInputStream(ca.keyPair.private.encoded) },
            "content://leaf" to { ByteArrayInputStream(leaf.certificatePem().toByteArray()) },
            "content://unreadable" to { throw IOException("permission revoked") },
            "content://missing" to { null },
        )

        test(files) { viewModel, store ->
            viewModel.awaitState { it.certificates != null }

            for (uri in listOf("content://garbage", "content://empty", "content://pem-key", "content://der-key", "content://unreadable", "content://missing")) {
                viewModel.importFromUri(uri)
                val s = viewModel.awaitState { !it.isImporting && it.notice != null }
                assertNull("Expected no pending import for $uri", s.pendingImport)
                assertTrue("Expected error notice for $uri", s.notice!!.isError)
                viewModel.dismissNotice()
                viewModel.awaitState { it.notice == null }
            }

            // Oversized stream stops at MAX_IMPORT_BYTES + 1 and does not read 2 MiB into memory.
            viewModel.importFromUri("content://huge")
            val hugeState = viewModel.awaitState { !it.isImporting && it.notice != null }
            assertNull(hugeState.pendingImport)
            val hugeNotice = requireNotNull(hugeState.notice)
            assertTrue(hugeNotice.isError)
            assertTrue(hugeNotice.message.contains("64 KiB"))
            assertEquals(TrustedCertificateStore.MAX_IMPORT_BYTES + 1, bytesReadFromHugeStream)

            // Non-CA leaf cert explains self-signed server cert approval flow.
            viewModel.importFromUri("content://leaf")
            val leafState = viewModel.awaitState { !it.isImporting && it.notice != null }
            assertNull(leafState.pendingImport)
            val leafNotice = requireNotNull(leafState.notice)
            assertTrue(leafNotice.isError)
            assertTrue(leafNotice.message.contains("connecting", ignoreCase = true))

            assertTrue(store.certificates.first().isEmpty())
        }
    }

    @Test
    fun `handles all-duplicate and partial-duplicate imports cleanly`() {
        val ca1 = newCa("Existing CA")
        val ca2 = newCa("Additional CA")
        val files = mapOf<String, () -> InputStream?>(
            "content://dup-single" to { ByteArrayInputStream(ca1.certificatePem().toByteArray()) },
            "content://dup-bundle" to {
                ByteArrayInputStream((ca1.certificatePem() + "\n" + ca1.certificatePem()).toByteArray())
            },
            "content://mixed-bundle" to {
                ByteArrayInputStream((ca1.certificatePem() + "\n" + ca2.certificatePem()).toByteArray())
            },
        )

        test(files) { viewModel, store ->
            store.add(ca1.certificate.encoded, addedAt = 1L)
            viewModel.awaitState { it.certificates?.size == 1 }

            // Single already-stored CA -> informational notice, no dialog.
            viewModel.importFromUri("content://dup-single")
            val singleDup = viewModel.awaitState { !it.isImporting && it.notice != null }
            assertNull(singleDup.pendingImport)
            val singleDupNotice = requireNotNull(singleDup.notice)
            assertFalse(singleDupNotice.isError)
            assertTrue(singleDupNotice.message.contains("already trusted", ignoreCase = true))

            // Multi-entry bundle where every entry is already stored -> informational notice.
            viewModel.importFromUri("content://dup-bundle")
            val multiDup = viewModel.awaitState { !it.isImporting && it.notice != null }
            assertNull(multiDup.pendingImport)
            val multiDupNotice = requireNotNull(multiDup.notice)
            assertFalse(multiDupNotice.isError)
            assertTrue(multiDupNotice.message.contains("already trusted", ignoreCase = true))

            // Mixed bundle -> dialog shows only new CA with duplicateCount = 1.
            viewModel.importFromUri("content://mixed-bundle")
            val mixed = viewModel.awaitState { it.pendingImport != null }
            val mixedPending = requireNotNull(mixed.pendingImport)
            assertEquals(listOf("Additional CA"), mixedPending.certificates.map { it.name })
            assertEquals(1, mixedPending.duplicateCount)

            viewModel.confirmImport()
            val afterConfirm = viewModel.awaitState { it.pendingImport == null && it.certificates?.size == 2 }
            assertEquals(listOf("Existing CA", "Additional CA"), afterConfirm.certificates!!.map { it.details.name })
        }
    }

    @Test
    fun `removing a certificate requires confirmation and updates the store`() {
        val ca1 = newCa("Keep CA")
        val ca2 = newCa("Delete CA")

        test { viewModel, store ->
            store.add((ca1.certificatePem() + "\n" + ca2.certificatePem()).toByteArray(), addedAt = 1L)
            val initial = viewModel.awaitState { it.certificates?.size == 2 }
            val target = initial.certificates!!.last()

            viewModel.askToRemove(target)
            assertEquals(target, viewModel.awaitState { it.removing != null }.removing)

            viewModel.cancelRemove()
            assertNull(viewModel.awaitState { it.removing == null }.removing)
            assertEquals(2, store.certificates.first().size)

            viewModel.askToRemove(target)
            viewModel.awaitState { it.removing == target }
            viewModel.confirmRemove()
            val after = viewModel.awaitState { it.removing == null && it.certificates?.size == 1 }
            assertEquals(listOf("Keep CA"), after.certificates!!.map { it.details.name })
        }
    }

    @Test
    fun `full disk reports CannotStore on confirmImport and confirmRemove`() {
        val existingCa = newCa("Stored CA")
        val newCa = newCa("New CA")
        val files = mapOf<String, () -> InputStream?>(
            "content://new" to { ByteArrayInputStream(newCa.certificatePem().toByteArray()) },
        )

        test(files) { viewModel, store ->
            store.add(existingCa.certificate.encoded, addedAt = 1L)
            val loaded = viewModel.awaitState { it.certificates?.size == 1 }
            val storedCert = loaded.certificates!!.single()

            noBackup.resolve(TrustedCertificateStore.PATH).whileFull {
                runBlocking {
                    viewModel.importFromUri("content://new")
                    assertNotNull(viewModel.awaitState { it.pendingImport != null }.pendingImport)
                    viewModel.confirmImport()
                    withTimeout(5_000) { viewModel.problem.first { it == ServerError.CannotStore } }
                    viewModel.onProblemShown()
                    assertNull(viewModel.problem.value)

                    viewModel.askToRemove(storedCert)
                    viewModel.awaitState { it.removing == storedCert }
                    viewModel.confirmRemove()
                    withTimeout(5_000) { viewModel.problem.first { it == ServerError.CannotStore } }
                    viewModel.onProblemShown()
                    assertNull(viewModel.problem.value)
                }
            }

            assertEquals(listOf("Stored CA"), store.certificates.first().map { it.details.name })
        }
    }
}
