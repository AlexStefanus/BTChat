package com.example.btchat

import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.spec.ECGenParameterSpec
import java.security.spec.X509EncodedKeySpec
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

class CryptoManager {

    // CONSTANTS SECTION
    private val EC_ALGORITHM = "EC"
    private val EC_CURVE_NAME = "secp256r1"
    private val KEY_AGREEMENT_ALGORITHM = "ECDH"
    private val AES_ALGORITHM = "AES"
    private val ENCRYPTION_TRANSFORMATION = "AES/GCM/NoPadding"
    private val GCM_IV_LENGTH = 12
    private val GCM_TAG_LENGTH = 128

    // KEY GENERATION SECTION
    fun generateKeyPair(): KeyPair {
        val keyPairGenerator = KeyPairGenerator.getInstance(EC_ALGORITHM)
        val ecSpec = ECGenParameterSpec(EC_CURVE_NAME)
        keyPairGenerator.initialize(ecSpec, SecureRandom())
        return keyPairGenerator.generateKeyPair()
    }

    // SHARED SECRET LOGIC SECTION
    fun generateSharedSecret(privateKey: PrivateKey, peerPublicKeyBytes: ByteArray): SecretKey {
        val keyFactory = KeyFactory.getInstance(EC_ALGORITHM)
        val x509KeySpec = X509EncodedKeySpec(peerPublicKeyBytes)
        val peerPublicKey = keyFactory.generatePublic(x509KeySpec)

        val keyAgreement = KeyAgreement.getInstance(KEY_AGREEMENT_ALGORITHM)
        keyAgreement.init(privateKey)
        keyAgreement.doPhase(peerPublicKey, true)
        val sharedSecretBytes = keyAgreement.generateSecret()

        val sha256 = MessageDigest.getInstance("SHA-256")
        val derivedKeyBytes = sha256.digest(sharedSecretBytes)

        return SecretKeySpec(derivedKeyBytes, AES_ALGORITHM)
    }

    // ENCRYPTION SECTION
    fun encrypt(plaintext: ByteArray, secretKey: SecretKey): ByteArray {
        val cipher = Cipher.getInstance(ENCRYPTION_TRANSFORMATION)
        val iv = ByteArray(GCM_IV_LENGTH)
        SecureRandom().nextBytes(iv)
        val parameterSpec = GCMParameterSpec(GCM_TAG_LENGTH, iv)

        cipher.init(Cipher.ENCRYPT_MODE, secretKey, parameterSpec)
        val ciphertext = cipher.doFinal(plaintext)

        val encryptedData = ByteArray(iv.size + ciphertext.size)
        System.arraycopy(iv, 0, encryptedData, 0, iv.size)
        System.arraycopy(ciphertext, 0, encryptedData, iv.size, ciphertext.size)

        return encryptedData
    }

    // DECRYPTION SECTION
    fun decrypt(encryptedData: ByteArray, secretKey: SecretKey): ByteArray {
        val iv = ByteArray(GCM_IV_LENGTH)
        System.arraycopy(encryptedData, 0, iv, 0, iv.size)

        val ciphertextLength = encryptedData.size - iv.size
        val ciphertext = ByteArray(ciphertextLength)
        System.arraycopy(encryptedData, iv.size, ciphertext, 0, ciphertextLength)

        val cipher = Cipher.getInstance(ENCRYPTION_TRANSFORMATION)
        val parameterSpec = GCMParameterSpec(GCM_TAG_LENGTH, iv)
        cipher.init(Cipher.DECRYPT_MODE, secretKey, parameterSpec)

        return cipher.doFinal(ciphertext)
    }
}