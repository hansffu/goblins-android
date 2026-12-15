package io.github.hansffu.goblins

import com.jcraft.jsch.JSch
import java.io.DataInputStream
import java.security.Signature
import java.util.Base64
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test

class PhoneKeyTest {
    @Test fun phoneSignsWithoutExportingAndCanRemoveItsKey() {
        val alias = PREFIX + UUID.randomUUID()
        val backend = Backend()
        try {
            val line = backend.publicKey(alias, create = true)
            val keys = keyStore()
            assertNull(keys.getKey(alias, null).encoded)
            val identity = PhoneKey(alias, keys)
            JSch().addIdentity(identity, null)
            assertEquals("ssh-rsa ${Base64.getEncoder().encodeToString(identity.publicKeyBlob)} $alias", line)
            assertEquals(line, backend.publicKey(alias, create = false))
            val data = "local test".toByteArray()
            val result = DataInputStream(identity.getSignature(data, "rsa-sha2-512")!!.inputStream())
            assertEquals("rsa-sha2-512", result.readNBytes(result.readInt()).decodeToString())
            val verify = Signature.getInstance("SHA512withRSA")
            verify.initVerify(keys.getCertificate(alias))
            verify.update(data)
            assertTrue(verify.verify(result.readNBytes(result.readInt())))
        } finally {
            backend.delete(alias)
        }
        assertTrue(runCatching { backend.publicKey(alias, create = false) }.isFailure)
        assertFalse(keyStore().containsAlias(alias))
    }
}
