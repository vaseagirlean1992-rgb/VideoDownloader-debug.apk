package com.example.cast

import android.content.Context
import android.net.Uri
import android.net.wifi.WifiManager
import android.util.Xml
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.io.StringReader
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.SocketTimeoutException
import java.net.URI
import java.util.concurrent.TimeUnit

data class CastDevice(
    val id: String,
    val name: String,
    val manufacturer: String,
    val modelName: String,
    val host: String,
    val avTransportControlUrl: String
) {
    val isSamsung: Boolean
        get() = name.contains("samsung", ignoreCase = true) ||
            manufacturer.contains("samsung", ignoreCase = true) ||
            modelName.contains("samsung", ignoreCase = true)
}

sealed class CastUiState {
    data object Idle : CastUiState()
    data object Scanning : CastUiState()
    data class DevicesReady(val devices: List<CastDevice>) : CastUiState()
    data class Connecting(val device: CastDevice) : CastUiState()
    data class Casting(val device: CastDevice, val isPaused: Boolean) : CastUiState()
    data class Error(val message: String) : CastUiState()
}

/**
 * Discovers DLNA/UPnP Smart TVs (Samsung Tizen, LG webOS, Sony, Philips, etc.)
 * on the local Wi-Fi network via SSDP and streams local MP4/MP3 files via AVTransport:1.
 */
class DlnaCastManager(private val context: Context) {

    private val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(6, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    }

    private var activeServer: LocalMediaHttpServer? = null

    suspend fun discoverDevices(timeoutMs: Long = 3200L): List<CastDevice> = withContext(Dispatchers.IO) {
        val wifiManager = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        val multicastLock = wifiManager?.createMulticastLock("vd_dlna_ssdp")?.apply {
            setReferenceCounted(false)
            runCatching { acquire() }
        }

        val locations = linkedSetOf<String>()
        try {
            val multicastAddr = InetAddress.getByName("239.255.255.250")
            DatagramSocket().use { socket ->
                socket.reuseAddress = true
                socket.broadcast = true
                socket.soTimeout = 450

                val searchTargets = listOf(
                    "urn:schemas-upnp-org:device:MediaRenderer:1",
                    "urn:schemas-upnp-org:service:AVTransport:1"
                )
                repeat(2) {
                    for (st in searchTargets) {
                        val payload = buildString {
                            append("M-SEARCH * HTTP/1.1\r\n")
                            append("HOST: 239.255.255.250:1900\r\n")
                            append("MAN: \"ssdp:discover\"\r\n")
                            append("MX: 2\r\n")
                            append("ST: $st\r\n\r\n")
                        }.toByteArray(Charsets.US_ASCII)
                        runCatching {
                            socket.send(DatagramPacket(payload, payload.size, InetSocketAddress(multicastAddr, 1900)))
                        }
                    }
                }

                val deadline = System.currentTimeMillis() + timeoutMs
                val recvBuf = ByteArray(4096)
                while (System.currentTimeMillis() < deadline) {
                    try {
                        val pkt = DatagramPacket(recvBuf, recvBuf.size)
                        socket.receive(pkt)
                        val resp = String(pkt.data, pkt.offset, pkt.length, Charsets.UTF_8)
                        val loc = extractLocationHeader(resp)
                        if (!loc.isNullOrBlank() && loc.startsWith("http://", ignoreCase = true)) {
                            locations.add(loc)
                        }
                    } catch (_: SocketTimeoutException) {
                        // continue until deadline
                    } catch (_: Exception) {
                        break
                    }
                }
            }
        } finally {
            runCatching {
                if (multicastLock?.isHeld == true) multicastLock.release()
            }
        }

        val devices = linkedMapOf<String, CastDevice>()
        for (loc in locations) {
            val dev = runCatching { fetchDeviceDescription(loc) }.getOrNull() ?: continue
            devices[dev.avTransportControlUrl] = dev
        }
        devices.values.sortedWith(
            compareByDescending<CastDevice> { it.isSamsung }
                .thenBy { it.name.lowercase() }
        )
    }

    suspend fun castMediaToDevice(
        device: CastDevice,
        localFile: File?,
        contentUri: Uri?,
        title: String,
        isAudio: Boolean
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            stopServer()
            val server = LocalMediaHttpServer(
                context = context.applicationContext,
                localFile = localFile,
                contentUri = contentUri,
                isAudio = isAudio
            )
            server.start()
            activeServer = server

            val lanIp = findReachableLanIp(device.host)
                ?: throw IllegalStateException("Wi-Fi IP unavailable. Connect phone and TV to the same Wi-Fi.")
            val streamUrl = server.buildUrl(lanIp)
            val escapedUrl = xmlEscape(streamUrl)
            val escapedTitle = xmlEscape(title.ifBlank { "Video" })
            val upnpClass = if (isAudio) "object.item.audioItem.musicTrack" else "object.item.videoItem.movie"
            val protocolInfo = if (isAudio) {
                "http-get:*:audio/mpeg:DLNA.ORG_PN=MP3;DLNA.ORG_OP=01;DLNA.ORG_CI=0"
            } else {
                "http-get:*:video/mp4:DLNA.ORG_OP=01;DLNA.ORG_CI=0;DLNA.ORG_FLAGS=01700000000000000000000000000000"
            }
            val didl = """
                <DIDL-Lite xmlns="urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/" xmlns:dc="http://purl.org/dc/elements/1.1/" xmlns:upnp="urn:schemas-upnp-org:metadata-1-0/upnp/">
                  <item id="0" parentID="-1" restricted="1">
                    <dc:title>$escapedTitle</dc:title>
                    <upnp:class>$upnpClass</upnp:class>
                    <res protocolInfo="$protocolInfo">$escapedUrl</res>
                  </item>
                </DIDL-Lite>
            """.trimIndent()

            // Best-effort stop previous playback before setting the new URI
            runCatching {
                sendSoapAction(
                    controlUrl = device.avTransportControlUrl,
                    action = "Stop",
                    bodyInner = "<InstanceID>0</InstanceID>"
                )
            }

            sendSoapAction(
                controlUrl = device.avTransportControlUrl,
                action = "SetAVTransportURI",
                bodyInner = "<InstanceID>0</InstanceID><CurrentURI>$escapedUrl</CurrentURI><CurrentURIMetaData>${xmlEscape(didl)}</CurrentURIMetaData>"
            )

            sendSoapAction(
                controlUrl = device.avTransportControlUrl,
                action = "Play",
                bodyInner = "<InstanceID>0</InstanceID><Speed>1</Speed>"
            )
        }
    }

    suspend fun pauseDevice(device: CastDevice): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            sendSoapAction(
                controlUrl = device.avTransportControlUrl,
                action = "Pause",
                bodyInner = "<InstanceID>0</InstanceID>"
            )
        }
    }

    suspend fun resumeDevice(device: CastDevice): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            sendSoapAction(
                controlUrl = device.avTransportControlUrl,
                action = "Play",
                bodyInner = "<InstanceID>0</InstanceID><Speed>1</Speed>"
            )
        }
    }

    suspend fun stopDevice(device: CastDevice?): Unit = withContext(Dispatchers.IO) {
        if (device != null) {
            runCatching {
                sendSoapAction(
                    controlUrl = device.avTransportControlUrl,
                    action = "Stop",
                    bodyInner = "<InstanceID>0</InstanceID>"
                )
            }
        }
        stopServer()
    }

    fun stopServer() {
        activeServer?.stop()
        activeServer = null
    }

    private fun sendSoapAction(controlUrl: String, action: String, bodyInner: String) {
        val serviceType = "urn:schemas-upnp-org:service:AVTransport:1"
        val envelope = """
            <?xml version="1.0" encoding="utf-8"?>
            <s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" s:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/">
              <s:Body>
                <u:$action xmlns:u="$serviceType">$bodyInner</u:$action>
              </s:Body>
            </s:Envelope>
        """.trimIndent()

        val req = Request.Builder()
            .url(controlUrl)
            .header("SOAPAction", "\"$serviceType#$action\"")
            .post(envelope.toRequestBody("text/xml; charset=\"utf-8\"".toMediaType()))
            .build()

        httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw IllegalStateException("TV returned HTTP ${resp.code} for $action")
            }
        }
    }

    private fun fetchDeviceDescription(locationUrl: String): CastDevice? {
        val req = Request.Builder().url(locationUrl).get().build()
        val xmlText = httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return null
            resp.body?.string()
        } ?: return null
        if (xmlText.length > 250_000) return null

        val parser = Xml.newPullParser()
        parser.setInput(StringReader(xmlText))

        var friendlyName = ""
        var manufacturer = ""
        var modelName = ""
        var udn = ""
        var insideService = false
        var currentServiceType = ""
        var currentControlUrl = ""
        var avTransportControlUrl = ""
        var currentTag = ""

        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> {
                    currentTag = parser.name?.substringAfter(':') ?: ""
                    if (currentTag.equals("service", ignoreCase = true)) {
                        insideService = true
                        currentServiceType = ""
                        currentControlUrl = ""
                    }
                }
                XmlPullParser.TEXT -> {
                    val txt = parser.text?.trim().orEmpty()
                    if (txt.isNotEmpty()) {
                        if (insideService) {
                            when (currentTag.lowercase()) {
                                "servicetype" -> currentServiceType = txt
                                "controlurl" -> currentControlUrl = txt
                            }
                        } else {
                            when (currentTag.lowercase()) {
                                "friendlyname" -> if (friendlyName.isEmpty()) friendlyName = txt
                                "manufacturer" -> if (manufacturer.isEmpty()) manufacturer = txt
                                "modelname" -> if (modelName.isEmpty()) modelName = txt
                                "udn" -> if (udn.isEmpty()) udn = txt
                            }
                        }
                    }
                }
                XmlPullParser.END_TAG -> {
                    val endName = parser.name?.substringAfter(':') ?: ""
                    if (endName.equals("service", ignoreCase = true)) {
                        if (currentServiceType.contains("AVTransport", ignoreCase = true) &&
                            currentControlUrl.isNotBlank() &&
                            avTransportControlUrl.isEmpty()
                        ) {
                            avTransportControlUrl = currentControlUrl
                        }
                        insideService = false
                    }
                    currentTag = ""
                }
            }
            event = parser.next()
        }

        if (avTransportControlUrl.isBlank()) return null
        val baseUri = URI(locationUrl)
        val resolvedControlUrl = baseUri.resolve(avTransportControlUrl).toString()
        if (!resolvedControlUrl.startsWith("http://", ignoreCase = true)) return null

        val host = baseUri.host.orEmpty()
        return CastDevice(
            id = udn.ifBlank { resolvedControlUrl },
            name = friendlyName.ifBlank { modelName.ifBlank { host } },
            manufacturer = manufacturer,
            modelName = modelName,
            host = host,
            avTransportControlUrl = resolvedControlUrl
        )
    }

    private fun extractLocationHeader(ssdpResponse: String): String? {
        for (line in ssdpResponse.lines()) {
            if (line.startsWith("LOCATION:", ignoreCase = true)) {
                return line.substringAfter(':').trim()
            }
        }
        return null
    }

    private fun findReachableLanIp(targetHost: String): String? {
        val targetPrefix = targetHost.split(".").take(3).joinToString(".")
        var fallbackIp: String? = null
        runCatching {
            val ifaces = NetworkInterface.getNetworkInterfaces() ?: return@runCatching
            while (ifaces.hasMoreElements()) {
                val iface = ifaces.nextElement()
                if (!iface.isUp || iface.isLoopback) continue
                val addrs = iface.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (addr is Inet4Address && !addr.isLoopbackAddress && addr.isSiteLocalAddress) {
                        val ip = addr.hostAddress ?: continue
                        if (targetPrefix.isNotEmpty() && ip.startsWith("$targetPrefix.")) {
                            return ip
                        }
                        if (iface.name.startsWith("wlan", ignoreCase = true) || fallbackIp == null) {
                            fallbackIp = ip
                        }
                    }
                }
            }
        }
        return fallbackIp
    }

    private fun xmlEscape(s: String): String = s
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&apos;")
}
