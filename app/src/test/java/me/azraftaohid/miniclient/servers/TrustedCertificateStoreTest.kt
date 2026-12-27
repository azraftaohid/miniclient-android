package me.azraftaohid.miniclient.servers

import java.util.Base64
import kotlinx.coroutines.flow.first
import me.azraftaohid.miniclient.core.ServerError
import me.azraftaohid.miniclient.protocol.CertificateAuthority
import me.azraftaohid.miniclient.protocol.serverErrorOf
import me.azraftaohid.miniclient.storage.whileFull
import me.azraftaohid.miniclient.storage.withStores
import okhttp3.tls.HeldCertificate
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TrustedCertificateStoreTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val noBackup get() = folder.root.resolve("no_backup")

    private fun <T> withStore(block: suspend (TrustedCertificateStore) -> T): T =
        withStores { block(TrustedCertificateStore(noBackup, it)) }

    private fun all() = withStore { it.certificates.first() }

    private fun newCa(name: String): HeldCertificate =
        HeldCertificate.Builder().certificateAuthority(0).commonName(name).build()

    @Test
    fun `certificates can be added from DER and PEM bundles and survive a restart`() {
        val ca1 = newCa("Home Root CA")
        val ca2 = newCa("Lab Root CA")
        val ca3 = newCa("Office Root CA")

        val derResult = withStore { it.add(ca1.certificate.encoded, addedAt = 100L) }
        val imported1 = derResult as CertificateImportResult.Imported
        assertEquals(1, imported1.added.size)
        assertEquals(0, imported1.duplicateCount)
        assertArrayEquals(ca1.certificate.encoded, imported1.added.single().encoded)
        assertEquals("Home Root CA", imported1.added.single().details.name)
        assertTrue(imported1.added.single().isCertificateAuthority)
        assertEquals(100L, imported1.added.single().addedAt)

        val bundle = (ca2.certificatePem() + "\n" + ca3.certificatePem()).toByteArray()
        val pemResult = withStore { it.add(bundle, addedAt = 200L) } as CertificateImportResult.Imported
        assertEquals(2, pemResult.added.size)
        assertEquals(0, pemResult.duplicateCount)

        val persisted = all()
        assertEquals(listOf("Home Root CA", "Lab Root CA", "Office Root CA"), persisted.map { it.details.name })
        assertEquals(listOf(100L, 200L, 200L), persisted.map { it.addedAt })
        assertTrue(noBackup.resolve(TrustedCertificateStore.PATH).isFile)
    }

    @Test
    fun `duplicate certificates are deduplicated across calls and within bundles`() {
        val ca1 = newCa("CA One")
        val ca2 = newCa("CA Two")

        // Same CA twice inside one bundle.
        val dupBundle = (ca1.certificatePem() + "\n" + ca1.certificatePem()).toByteArray()
        val first = withStore { it.add(dupBundle, addedAt = 1L) } as CertificateImportResult.Imported
        assertEquals(1, first.added.size)
        assertEquals(1, first.duplicateCount)

        // Adding DER of already-stored ca1 alongside new ca2.
        val second = withStore { it.add(ca1.certificate.encoded, addedAt = 2L) } as CertificateImportResult.Imported
        assertEquals(0, second.added.size)
        assertEquals(1, second.duplicateCount)

        val third = withStore {
            it.add((ca1.certificatePem() + "\n" + ca2.certificatePem()).toByteArray(), addedAt = 3L)
        } as CertificateImportResult.Imported
        assertEquals(1, third.added.size)
        assertEquals("CA Two", third.added.single().details.name)
        assertEquals(1, third.duplicateCount)

        assertEquals(listOf("CA One", "CA Two"), all().map { it.details.name })
    }

    @Test
    fun `certificates can be removed by id and removing a missing id does nothing`() {
        val ca1 = newCa("Keep")
        val ca2 = newCa("Remove")

        val imported = withStore {
            it.add((ca1.certificatePem() + "\n" + ca2.certificatePem()).toByteArray(), addedAt = 10L)
        } as CertificateImportResult.Imported
        val toRemove = imported.added[1]

        withStore {
            it.remove(toRemove.id)
            it.remove("non-existent-id")
        }

        val remaining = all()
        assertEquals(1, remaining.size)
        assertEquals("Keep", remaining.single().details.name)
    }

    @Test
    fun `invalid inputs are rejected without changing stored certificates`() {
        val ca = newCa("Existing CA")
        val leaf = HeldCertificate.Builder().commonName("Leaf").build()
        withStore { it.add(ca.certificate.encoded, addedAt = 1L) }

        val cases = listOf(
            ByteArray(0) to CertificateRejectionReason.EMPTY,
            ByteArray(CertificateAuthority.MAX_IMPORT_BYTES + 1) to CertificateRejectionReason.TOO_LARGE,
            ca.privateKeyPkcs8Pem().toByteArray() to CertificateRejectionReason.CONTAINS_PRIVATE_KEY,
            "not a cert".toByteArray() to CertificateRejectionReason.INVALID_CERTIFICATE,
            leaf.certificate.encoded to CertificateRejectionReason.NOT_A_CA,
        )
        for ((bytes, expectedReason) in cases) {
            val result = withStore { it.add(bytes) } as CertificateImportResult.Rejected
            assertEquals(expectedReason, result.reason)
            assertTrue(result.message.isNotBlank())
        }
        assertEquals(1, all().size)
    }

    @Test
    fun `a full disk fails with CannotStore and leaves existing certificates intact`() {
        val ca1 = newCa("Stored")
        val ca2 = newCa("New")
        withStore { it.add(ca1.certificate.encoded, addedAt = 1L) }

        noBackup.resolve(TrustedCertificateStore.PATH).whileFull {
            assertEquals(
                ServerError.CannotStore,
                serverErrorOf { withStore { it.add(ca2.certificate.encoded, addedAt = 2L) } },
            )
            assertEquals(
                ServerError.CannotStore,
                serverErrorOf { withStore { it.remove(all().single().id) } },
            )
        }
        assertEquals(listOf("Stored"), all().map { it.details.name })
    }

    @Test
    fun `a damaged file recovers to an empty list and saves a copy in damaged`() {
        val ca = newCa("Root")
        withStore { it.add(ca.certificate.encoded, addedAt = 1L) }

        val file = noBackup.resolve(TrustedCertificateStore.PATH)
        val cut = file.readText().dropLast(5)
        file.writeText(cut)

        assertEquals(emptyList<TrustedCertificate>(), all())
        val copy = noBackup.resolve("damaged").listFiles().orEmpty().single()
        assertTrue(copy.name.startsWith("${TrustedCertificateStore.PATH}-"))
        assertEquals(cut, copy.readText())
    }

    @Test
    fun `parseForImport previews new CAs without storing until add is called`() {
        val ca1 = newCa("Already Stored")
        val ca2 = newCa("New Root CA")
        withStore { it.add(ca1.certificate.encoded, addedAt = 1L) }

        val bundleBytes = (ca1.certificatePem() + "\n" + ca2.certificatePem() + "\n" + ca2.certificatePem()).toByteArray()
        val parsed = withStore { it.parseForImport(bundleBytes) } as CertificateParseResult.Ready
        assertEquals(listOf("New Root CA"), parsed.bundle.details.map { it.name })
        assertEquals(2, parsed.duplicateCount)
        // Previewing must not persist yet.
        assertEquals(listOf("Already Stored"), all().map { it.details.name })

        val added = withStore { it.add(parsed.bundle, addedAt = 2L) }
        assertEquals(1, added.added.size)
        assertEquals(listOf("Already Stored", "New Root CA"), all().map { it.details.name })
    }

    @Test
    fun `a tampered non-CA entry in storage is treated as damaged`() {
        val ca = newCa("Root")
        val leaf = HeldCertificate.Builder().commonName("Leaf").build()
        withStore { it.add(ca.certificate.encoded, addedAt = 1L) }

        val file = noBackup.resolve(TrustedCertificateStore.PATH)
        val leafB64 = Base64.getEncoder().encodeToString(leaf.certificate.encoded)
        file.writeText(file.readText().replace(Regex("\"certificate\":\"[^\"]+"), "\"certificate\":\"$leafB64"))

        assertEquals(emptyList<TrustedCertificate>(), all())
        assertEquals(1, noBackup.resolve("damaged").listFiles().orEmpty().size)
    }
}
