package dev.hardline.net

import dev.hardline.core.Keys
import dev.hardline.core.Settings
import org.apache.commons.net.ftp.FTP
import org.apache.commons.net.ftp.FTPClient
import org.apache.commons.net.ftp.FTPSClient
import java.io.InputStream
import java.net.URI
import java.security.cert.CertificateException
import java.util.Properties
import javax.activation.DataHandler
import javax.mail.Authenticator
import javax.mail.Message
import javax.mail.PasswordAuthentication
import javax.mail.Session
import javax.mail.Transport
import javax.mail.internet.InternetAddress
import javax.mail.internet.MimeBodyPart
import javax.mail.internet.MimeMessage
import javax.mail.internet.MimeMultipart
import javax.mail.util.ByteArrayDataSource
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLHandshakeException

/** How an upload went. [confirmed] means that the server reported the size of the file that was sent. */
class UploadResult(val failure: String?, val confirmed: Boolean)

/** Uploads finished files to the FTP or FTPS server from settings. */
object FtpUploader {
    private fun connect(settings: Settings): Pair<FTPClient, String> {
        val uri = URI(settings[Keys.ftpUrl].trim())
        val secure = uri.scheme.equals("ftps", true)
        val client = if (secure) ftpsClient() else FTPClient()
        client.connectTimeout = 10_000
        try {
            client.connect(uri.host, if (uri.port > 0) uri.port else 21)
        } catch (e: SSLHandshakeException) {
            runCatching { client.disconnect() }
            throw if (generateSequence<Throwable>(e) { it.cause }.take(10).any { it is CertificateException }) e
            else IllegalStateException("${e.message}. The server may not offer TLS 1.2, which FTPS needs.", e)
        }
        client.soTimeout = 30_000
        val user = settings[Keys.ftpUser].ifEmpty { "anonymous" }
        check(client.login(user, settings[Keys.ftpPassword])) { "Login refused: ${client.replyString.trim()}" }
        if (client is FTPSClient) { client.execPBSZ(0); client.execPROT("P") }
        client.enterLocalPassiveMode()
        client.setFileType(FTP.BINARY_FILE_TYPE)
        return client to (uri.path ?: "")
    }

    /**
     * TLS 1.3 servers send session tickets over the data connection, which commons-net never reads.
     * Closing a connection with unread data resets it, and the end of the upload is lost.
     */
    internal fun ftpsClient() = FTPSClient().apply {
        enabledProtocols = SSLContext.getDefault().defaultSSLParameters.protocols.filter { it != "TLSv1.3" }.toTypedArray()
    }

    internal fun store(client: FTPClient, name: String, data: InputStream, size: Long): UploadResult {
        check(client.storeFile(name, data)) { "Upload refused: ${client.replyString.trim()}" }
        return confirm(size, runCatching { client.getSize(name) }.getOrNull())
    }

    /** What the server's answer to SIZE, or null, says about an upload of [sent] bytes (negative if unknown). */
    internal fun confirm(sent: Long, reported: String?): UploadResult {
        val size = reported?.trim()?.toLongOrNull()
        return if (size == null || sent < 0) UploadResult(null, false)
        else if (size == sent) UploadResult(null, true)
        else UploadResult("The server has $size of $sent bytes", false)
    }

    /** Checks the connection; returns null when it works, otherwise the reason. */
    fun verify(settings: Settings): String? = runCatching {
        val (client, path) = connect(settings)
        try {
            if (path.length > 1) check(client.changeWorkingDirectory(path)) { "Folder $path not found" }
        } finally {
            runCatching { client.logout() }
            client.disconnect()
        }
    }.exceptionOrNull()?.let(::reason)

    /** Uploads [size] bytes (negative if unknown) under [name]. */
    fun upload(settings: Settings, name: String, data: InputStream, size: Long): UploadResult = runCatching {
        val (client, path) = connect(settings)
        try {
            if (path.length > 1) {
                if (!client.changeWorkingDirectory(path)) { client.makeDirectory(path); client.changeWorkingDirectory(path) }
            }
            store(client, name, data, size)
        } finally {
            runCatching { client.logout() }
            client.disconnect()
        }
    }.getOrElse { UploadResult(reason(it), false) }
}

/** What to tell the user about [e]. */
internal fun reason(e: Throwable): String = e.message ?: e.javaClass.simpleName

/** Sends notification e-mails through the SMTP server from settings. */
object Mailer {
    private fun session(settings: Settings): Session {
        val security = settings[Keys.smtpSecurity]
        val props = Properties().apply {
            put("mail.smtp.host", settings[Keys.smtpServer].trim())
            put("mail.smtp.port", settings[Keys.smtpPort].toString())
            put("mail.smtp.connectiontimeout", "10000")
            put("mail.smtp.timeout", "20000")
            put("mail.smtp.auth", settings[Keys.smtpUser].isNotEmpty().toString())
            if (security == 1) put("mail.smtp.starttls.enable", "true")
            if (security == 2) put("mail.smtp.ssl.enable", "true")
        }
        val user = settings[Keys.smtpUser]
        val password = settings[Keys.smtpPassword]
        return Session.getInstance(props, object : Authenticator() {
            override fun getPasswordAuthentication() = PasswordAuthentication(user, password)
        })
    }

    /** Sends a message with an optional JPEG attachment; returns null on success, otherwise the reason. */
    fun send(settings: Settings, subject: String, text: String, jpeg: ByteArray? = null, attachmentName: String = "snapshot.jpg"): String? = runCatching {
        val to = settings[Keys.mailTo].trim()
        check(to.isNotEmpty() && settings[Keys.smtpServer].isNotBlank()) { "Mail settings are incomplete" }
        val from = settings[Keys.smtpUser].takeIf { '@' in it } ?: to
        val message = MimeMessage(session(settings)).apply {
            setFrom(InternetAddress(from))
            setRecipients(Message.RecipientType.TO, InternetAddress.parse(to))
            setSubject(subject, "UTF-8")
            val body = MimeMultipart()
            body.addBodyPart(MimeBodyPart().apply { setText(text, "UTF-8") })
            if (jpeg != null) body.addBodyPart(MimeBodyPart().apply {
                dataHandler = DataHandler(ByteArrayDataSource(jpeg, "image/jpeg"))
                fileName = attachmentName
            })
            setContent(body)
        }
        Transport.send(message)
    }.exceptionOrNull()?.let { it.message ?: it.javaClass.simpleName }
}
