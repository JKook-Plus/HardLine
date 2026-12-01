package dev.hardline.net

import org.apache.commons.net.ftp.FTPClient
import org.apache.commons.net.ftp.FTPSClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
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
            .invoke(FtpUploader.ftpsClient()) as Array<*>
        assertFalse("TLSv1.3" in protocols)
        assertEquals(true, "TLSv1.2" in protocols)
    }
}
