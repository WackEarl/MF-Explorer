/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.ftp.client

import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.asn1.x509.Extension
import org.bouncycastle.asn1.x509.GeneralName
import org.bouncycastle.asn1.x509.GeneralNames
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.Date
import javax.net.ServerSocketFactory
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext

/** Creates TLS server sockets with a new self-signed certificate for 127.0.0.1. */
fun createTestTlsServerSocketFactory(): ServerSocketFactory {
    val keyPair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
    val name = X500Name("CN=127.0.0.1")
    val now = Instant.now()
    val certificate = JcaX509v3CertificateBuilder(
        name, BigInteger.ONE, Date.from(now.minus(1, ChronoUnit.DAYS)),
        Date.from(now.plus(1, ChronoUnit.DAYS)), name, keyPair.public
    )
        .addExtension(
            Extension.subjectAlternativeName, false,
            GeneralNames(GeneralName(GeneralName.iPAddress, "127.0.0.1"))
        )
        .build(JcaContentSignerBuilder("SHA256withRSA").build(keyPair.private))
        .let { JcaX509CertificateConverter().getCertificate(it) }
    val password = CharArray(0)
    val keyStore = KeyStore.getInstance("PKCS12").apply {
        load(null, null)
        setKeyEntry("server", keyPair.private, password, arrayOf(certificate))
    }
    val keyManagers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
        .apply { init(keyStore, password) }
        .keyManagers
    return SSLContext.getInstance("TLS")
        .apply { init(keyManagers, null, null) }
        .serverSocketFactory
}
