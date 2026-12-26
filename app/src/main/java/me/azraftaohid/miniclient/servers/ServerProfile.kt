package me.azraftaohid.miniclient.servers

import java.util.UUID
import kotlinx.serialization.Serializable
import me.azraftaohid.miniclient.core.ServerAddress
import me.azraftaohid.miniclient.protocol.ApprovedCertificate

/**
 * A saved server. Its password is only in [PasswordStore] (`INV-1`).
 *
 * @property id never changes, and is the only thing that identifies a server. Two servers may have the
 *   same address, for example with different accounts (`A-14`).
 * @property user empty if the server needs none
 * @property createdAt in milliseconds since 1970, like [lastConnectedAt]
 * @property lastConnectedAt null if the server was never opened
 */
@Serializable
data class ServerProfile(
    val id: String,
    val name: String,
    val address: ServerAddress,
    val user: String = "",
    val approvedCertificate: ApprovedCertificate? = null,
    val createdAt: Long,
    val lastConnectedAt: Long? = null,
) {
    val hasPinnedCertificate: Boolean get() = approvedCertificate != null

    companion object {
        fun newId(): String = UUID.randomUUID().toString()
    }
}
