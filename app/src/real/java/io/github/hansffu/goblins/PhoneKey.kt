package io.github.hansffu.goblins

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.jcraft.jsch.Identity
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.security.*
import java.security.interfaces.RSAPublicKey
import java.util.Base64

internal const val PREFIX = "goblins-phone-"
internal fun keyStore() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

internal fun authorizedKey(public: RSAPublicKey, alias: String): String {
    require(alias.matches(Regex("goblins-phone-[a-zA-Z0-9-]+")))
    val encoded = Base64.getEncoder().encodeToString(blob(public))
    return "ssh-rsa $encoded $alias"
}

internal fun phonePublicKey(alias: String, create: Boolean): String {
    require(alias.startsWith(PREFIX))
    val keys = keyStore()
    val existing = keys.getCertificate(alias)?.publicKey
    if (existing != null) {
        check(keys.getKey(alias, null) is PrivateKey)
        return authorizedKey(existing as RSAPublicKey, alias)
    }
    check(create && !keys.containsAlias(alias))
    val public = KeyPairGenerator.getInstance("RSA", "AndroidKeyStore").run {
        initialize(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN)
            .setKeySize(3072)
            .setDigests(KeyProperties.DIGEST_SHA256, KeyProperties.DIGEST_SHA512)
            .setSignaturePaddings(KeyProperties.SIGNATURE_PADDING_RSA_PKCS1)
            .build())
        generateKeyPair().public
    }
    return authorizedKey(public as RSAPublicKey, alias)
}

private fun fields(vararg values: ByteArray) = ByteArrayOutputStream().apply {
    DataOutputStream(this).use { output ->
        for (value in values) {
            output.writeInt(value.size)
            output.write(value)
        }
    }
}.toByteArray()

private fun blob(key: RSAPublicKey) =
    fields("ssh-rsa".toByteArray(), key.publicExponent.toByteArray(), key.modulus.toByteArray())

internal class PhoneKey(private val alias: String, private val pair: KeyPair) : Identity {
    constructor(alias: String, keys: KeyStore) : this(alias,
        KeyPair(keys.getCertificate(alias).publicKey, keys.getKey(alias, null) as PrivateKey))

    override fun getName() = alias
    override fun getAlgName() = "ssh-rsa"
    override fun isEncrypted() = false
    override fun setPassphrase(passphrase: ByteArray?) = false
    override fun clear() = Unit
    override fun getPublicKeyBlob() = blob(pair.public as RSAPublicKey)
    override fun getSignature(data: ByteArray): ByteArray? = null
    override fun getSignature(data: ByteArray, alg: String): ByteArray? {
        val algorithm = when (alg) {
            "rsa-sha2-256" -> "SHA256withRSA"
            "rsa-sha2-512" -> "SHA512withRSA"
            else -> return null
        }
        val signer = Signature.getInstance(algorithm)
        signer.initSign(pair.private)
        signer.update(data)
        return fields(alg.toByteArray(), signer.sign())
    }
}
