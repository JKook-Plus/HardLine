package dev.hardline.net

import org.apache.commons.net.ftp.FTPClient
import org.apache.commons.net.ftp.FTPSClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.security.cert.CertificateException
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import kotlin.concurrent.thread

class UploadsTest {
    private fun result(sent: Long, reported: String?) = FtpUploader.confirm(sent, reported).let { it.failure to it.confirmed }

    @Test
    fun onlyAMatchingSizeConfirmsAnUpload() {
        assertEquals(null to true, result(400_366, "400366\r\n"))
        assertEquals(null to false, result(400_366, null))
        assertEquals(null to false, result(-1, "400366"))
    }

    @Test
    fun aShortFileOnTheServerIsAFailure() {
        val (failure, confirmed) = result(400_366, "40960")
        assertNotNull(failure)
        assertEquals(false, confirmed)
        assertNull(result(0, "0").first)
    }

    /** Takes one upload, answers "226" whatever happened and [size] to SIZE (null: not supported). */
    private fun store(size: String?): UploadResult {
        val loopback = InetAddress.getLoopbackAddress()
        ServerSocket(0, 1, loopback).use { control ->
            thread(isDaemon = true) {
                control.accept().use { c ->
                    val passive = ServerSocket(0, 1, loopback)
                    fun say(line: String) = c.getOutputStream().write("$line\r\n".toByteArray())
                    say("220 ready")
                    c.getInputStream().bufferedReader().forEachLine { line ->
                        when (line.substringBefore(' ')) {
                            "PASV" -> say("227 ok (127,0,0,1,${passive.localPort shr 8},${passive.localPort and 255})")
                            "STOR" -> {
                                say("150 go")
                                passive.accept().use { it.getInputStream().readBytes() }
                                say("226 done")
                            }
                            "SIZE" -> say(if (size == null) "502 no" else "213 $size")
                            else -> say("200 ok")
                        }
                    }
                }
            }
            val client = FTPClient()
            client.connect(loopback, control.localPort)
            client.enterLocalPassiveMode()
            return try {
                FtpUploader.store(client, "a.mp4", ByteArray(1000).inputStream(), 1000)
            } finally {
                client.disconnect()
            }
        }
    }

    @Test
    fun theServerIsAskedHowMuchArrived() {
        assertEquals(null to true, store("1000").let { it.failure to it.confirmed })
        assertEquals(null to false, store(null).let { it.failure to it.confirmed })
        assertNotNull(store("400").failure)
    }

    /** Whoever reads the data connection to its end would be fine, but commons-net does not. */
    @Test
    fun ftpsDoesNotOfferTls13() {
        val protocols = FTPSClient::class.java.getDeclaredMethod("getProtocols").apply { isAccessible = true }
            .invoke(FtpUploader.ftpsClient(anyCertificate = false)) as Array<*>
        assertFalse("TLSv1.3" in protocols)
        assertEquals(true, "TLSv1.2" in protocols)
    }

    @Test
    fun ftpsChecksTheCertificateUnlessToldOtherwise() {
        val strict = FtpUploader.ftpsClient(anyCertificate = false)
        assertNull(strict.trustManager)
        assertTrue(strict.isEndpointCheckingEnabled)
        val lax = FtpUploader.ftpsClient(anyCertificate = true)
        assertNotNull(lax.trustManager)
        assertFalse(lax.isEndpointCheckingEnabled)
    }

    /** Without PROT P, or with an attacker in between, the data connection is not the same TLS server. */
    @Test
    fun anUnencryptedDataConnectionIsAnotherServer() {
        (SSLSocketFactory.getDefault().createSocket() as SSLSocket).use { control ->
            assertFalse(sameServer(control, null))
            assertFalse(sameServer(null, control))
        }
    }

    @Test
    fun startTlsIsNeverSkipped() {
        val p = Mailer.properties("mail.example", 587, 1, true)
        assertEquals("true", p["mail.smtp.starttls.required"])
        assertEquals("true", p["mail.smtp.ssl.checkserveridentity"])
        assertEquals(null, Mailer.properties("mail.example", 25, 0, true)["mail.smtp.starttls.required"])
        assertEquals("true", Mailer.properties("mail.example", 465, 2, true)["mail.smtp.ssl.enable"])
    }

    @Test
    fun rtmpsComparesTheServerName() {
        (SSLSocketFactory.getDefault().createSocket() as SSLSocket).use {
            it.checkServerName()
            assertEquals("HTTPS", it.sslParameters.endpointIdentificationAlgorithm)
        }
    }

    @Test
    fun aRefusedCertificateIsExplained() {
        val refused = SSLHandshakeException("no").apply { initCause(CertificateException("no")) }
        val wrongName = RuntimeException("Could not connect to SMTP host", IOException("Can't verify identity of server: mail.example"))
        for (e in listOf(refused, wrongName)) assertTrue(reason(e).startsWith("The certificate of the server"))
        assertEquals("Login refused", reason(IllegalStateException("Login refused")))
    }
}
