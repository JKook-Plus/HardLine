package dev.hardline.net

import dev.hardline.core.Keys
import dev.hardline.core.Settings
import org.apache.commons.net.ftp.FTP
import org.apache.commons.net.ftp.FTPClient
import org.apache.commons.net.ftp.FTPSClient
import org.apache.commons.net.util.TrustManagerUtils
import java.io.InputStream
import java.net.Socket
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
import javax.net.ssl.SSLSocket

/** How an upload went. [confirmed] means that the server reported the size of the file that was sent. */
class UploadResult(val failure: String?, val confirmed: Boolean)

/** Uploads finished files to the FTP or FTPS server from settings. */
object FtpUploader {
    private fun connect(settings: Settings): Pair<FTPClient, String> {
        val uri = URI(settings[Keys.ftpUrl].trim())
        val secure = uri.scheme.equals("ftps", true)
        val client = if (secure) ftpsClient(settings[Keys.ftpAnyCertificate]) else FTPClient()
        client.connectTimeout = 10_000
        try {
            client.connect(uri.host, if (uri.port > 0) uri.port else 21)
        } catch (e: SSLHandshakeException) {
            runCatching { client.disconnect() }
            throw IllegalStateException(
                if (refusedCertificate(e)) "$CERTIFICATE If it is your own server, turn on \"Accept any certificate\" in the FTP settings."
                else "${e.message}. The server may not offer TLS 1.2, which FTPS needs.", e,
            )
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
    internal fun ftpsClient(anyCertificate: Boolean) = (if (anyCertificate) FTPSClient() else StrictFtpsClient()).apply {
        enabledProtocols = SSLContext.getDefault().defaultSSLParameters.protocols.filter { it != "TLSv1.3" }.toTypedArray()
        // Null stands for the trust manager of the system. The default of commons-net trusts every server.
        trustManager = if (anyCertificate) TrustManagerUtils.getAcceptAllTrustManager() else null
        isEndpointCheckingEnabled = !anyCertificate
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

/** commons-net compares the name on the control connection only, so the data connection must show the same certificate. */
private class StrictFtpsClient : FTPSClient() {
    override fun _openDataConnection_(command: String, arg: String?): Socket? {
        val data = super._openDataConnection_(command, arg) ?: return null
        if (!sameServer(_socket_ as? SSLSocket, data as? SSLSocket)) {
            data.close()
            throw SSLHandshakeException("The data connection leads to another server").apply { initCause(CertificateException()) }
        }
        return data
    }
}

/** Whether both connections ended their handshake with the same certificate. */
internal fun sameServer(control: SSLSocket?, data: SSLSocket?): Boolean =
    control != null && data != null && control.session.peerCertificates.first() == data.session.peerCertificates.first()

private const val CERTIFICATE = "The certificate of the server is not trusted, has expired or is for another name."

/** Whether [e] comes from a refused certificate. JavaMail reports a wrong name as a plain IOException. */
internal fun refusedCertificate(e: Throwable) = generateSequence(e) { it.cause }.take(10)
    .any { it is CertificateException || it.message?.startsWith("Can't verify identity of server") == true }

/** What to tell the user about [e]. */
internal fun reason(e: Throwable): String = if (refusedCertificate(e) && e !is IllegalStateException) CERTIFICATE else e.message ?: e.javaClass.simpleName

/** Sends notification e-mails through the SMTP server from settings. */
object Mailer {
    internal fun properties(server: String, port: Int, security: Int, signIn: Boolean) =
        Properties().apply {
            put("mail.smtp.host", server)
            put("mail.smtp.port", port.toString())
            put("mail.smtp.connectiontimeout", "10000")
            put("mail.smtp.timeout", "20000")
            put("mail.smtp.auth", signIn.toString())
            if (security == 1) {
                put("mail.smtp.starttls.enable", "true")
                put("mail.smtp.starttls.required", "true")
            }
            if (security == 2) put("mail.smtp.ssl.enable", "true")
            put("mail.smtp.ssl.checkserveridentity", "true")
        }

    private fun session(settings: Settings): Session {
        val user = settings[Keys.smtpUser]
        val props = properties(settings[Keys.smtpServer].trim(), settings[Keys.smtpPort], settings[Keys.smtpSecurity], user.isNotEmpty())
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
    }.exceptionOrNull()?.let(::reason)
}
