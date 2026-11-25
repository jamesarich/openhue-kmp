package io.openhue.kmp.cli

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.net.HttpURLConnection
import java.net.Socket
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Path
import java.security.cert.CertPathValidator
import java.security.cert.CertificateException
import java.security.cert.CertificateFactory
import java.security.cert.PKIXParameters
import java.security.cert.TrustAnchor
import java.security.cert.X509Certificate
import java.time.Duration
import javax.naming.ldap.LdapName
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.X509ExtendedTrustManager
import kotlin.io.path.createDirectories
import io.openhue.kmp.StoredBridge
import kotlin.io.path.writeText

/** Every rtype with a collection path in spec/openhue.yaml (`GET /clip/v2/resource/<rtype>`). */
private val COLLECTION_RTYPES = listOf(
    "device", "device_power", "light", "light_level", "motion", "grouped_light", "bridge", "bridge_home", "scene",
    "smart_scene", "room", "zone", "temperature", "button", "bell_button", "relative_rotary", "contact", "tamper",
    "camera_motion", "grouped_motion", "grouped_light_level", "convenience_area_motion", "security_area_motion",
    "motion_area_candidate", "motion_area_configuration", "zigbee_connectivity", "zgp_connectivity",
    "wifi_connectivity", "zigbee_device_discovery", "homekit", "matter", "matter_fabric", "entertainment",
    "entertainment_configuration", "speaker", "behavior_script", "behavior_instance", "geofence_client",
    "geolocation", "device_software_update", "service_group",
)

private val pretty = Json { prettyPrint = true }
private val CONNECT_TIMEOUT = Duration.ofSeconds(10)
private val REQUEST_TIMEOUT = Duration.ofSeconds(30)

fun defaultBridgeJson(): Path = Path.of(System.getProperty("user.home"), ".config", "openhue-kmp", "bridge.json")

/**
 * Records sanitized fixtures from [stored] into `outDir/<swversion>/`: one `<rtype>.json` per collection,
 * `resource.json`, `firmware.txt`, then `soft-off-write.json` from a brightness write to an off light.
 */
fun record(outDir: Path, stored: StoredBridge) {
    val bridge = Bridge(stored.host, stored.bridgeId, stored.credentials.appKey)
    val ids = IdMap(bridge.id)

    val swversion = Json.parseToJsonElement(bridge.get("/api/0/config", authenticated = false).body())
        .jsonObject.string("swversion")
    val dir = outDir.resolve(swversion).createDirectories()
    dir.resolve("firmware.txt").writeText("$swversion\n")

    for (rtype in COLLECTION_RTYPES + null) {
        val name = rtype ?: "resource"
        val response = bridge.get(if (rtype == null) "/clip/v2/resource" else "/clip/v2/resource/$rtype")
        if (response.statusCode() != HttpURLConnection.HTTP_OK) {
            println("skip $name: HTTP ${response.statusCode()}")
            continue
        }
        val body = sanitize(Json.parseToJsonElement(response.body()), ids)
        dir.resolve("$name.json").writeText(pretty.encodeToString(JsonElement.serializer(), body) + "\n")
        println("$name: ${body.jsonObject["data"]?.jsonArray?.size ?: 0} resources")
    }

    captureSoftOff(bridge, ids, dir)
    println("recorded into $dir")
}

/**
 * Writes the off light with the lowest id's current brightness back to it, so nothing visible changes, and saves the
 * bridge's status and sanitized body.
 */
private fun captureSoftOff(bridge: Bridge, ids: IdMap, dir: Path) {
    val lights = Json.parseToJsonElement(bridge.get("/clip/v2/resource/light").body()).jsonObject.data()
    val target = lights
        .filter { it.obj("on")?.get("on")?.jsonPrimitive?.booleanOrNull == false && it.obj("dimming") != null }
        .minByOrNull { it.string("id") }
    if (target == null) {
        println("soft-off: no off light with dimming; nothing captured")
        return
    }
    val id = target.string("id")
    val current = Json.parseToJsonElement(bridge.get("/clip/v2/resource/light/$id").body()).jsonObject.data().single()
    if (current.obj("on")?.get("on")?.jsonPrimitive?.booleanOrNull != false) {
        println("soft-off: light turned on before the write; nothing captured")
        return
    }
    val brightness = current.obj("dimming")?.get("brightness") ?: error("light $id has no dimming.brightness")
    val body = buildJsonObject { put("dimming", buildJsonObject { put("brightness", brightness) }) }
    val response = bridge.put("/clip/v2/resource/light/$id", body.toString())
    val saved = buildJsonObject {
        put("status", response.statusCode())
        put("body", sanitize(Json.parseToJsonElement(response.body()), ids))
    }
    dir.resolve("soft-off-write.json").writeText(pretty.encodeToString(JsonElement.serializer(), saved) + "\n")
    val errors = saved.getValue("body").jsonObject["errors"]?.jsonArray?.size
    println("soft-off: HTTP ${response.statusCode()}, $errors errors")
}

private class Bridge(val host: String, val id: String, private val appKey: String) {
    private val client = HttpClient.newBuilder()
        .version(HttpClient.Version.HTTP_1_1)
        .connectTimeout(CONNECT_TIMEOUT)
        .sslContext(SSLContext.getInstance("TLS").apply { init(null, arrayOf(BridgeTrustManager(id)), null) })
        .build()

    fun get(path: String, authenticated: Boolean = true): HttpResponse<String> =
        send(request(path, authenticated).GET().build())

    fun put(path: String, json: String): HttpResponse<String> =
        send(
            request(path, true).header("Content-Type", "application/json")
                .PUT(HttpRequest.BodyPublishers.ofString(json)).build()
        )

    private fun request(path: String, authenticated: Boolean): HttpRequest.Builder =
        HttpRequest.newBuilder(URI("https://$host$path")).timeout(REQUEST_TIMEOUT)
            .apply { if (authenticated) header("hue-application-key", appKey) }

    private fun send(request: HttpRequest): HttpResponse<String> =
        client.send(request, HttpResponse.BodyHandlers.ofString())
}

/**
 * The library's trust rule, restated with JDK APIs because its trust code is internal: the leaf must chain to a Hue
 * root and its CN must equal the bridge id, ignoring case. Being an [X509ExtendedTrustManager], it replaces the
 * JDK's hostname check, which an IP address with a CN-only leaf would fail.
 */
private class BridgeTrustManager(private val bridgeId: String) : X509ExtendedTrustManager() {
    private val factory = CertificateFactory.getInstance("X.509")
    private val roots = HUE_ROOTS.map { factory.generateCertificate(it.byteInputStream()) as X509Certificate }

    private fun verify(chain: Array<out X509Certificate>?) {
        val leaf = chain?.firstOrNull() ?: throw CertificateException("no server certificate")
        val params =
            PKIXParameters(roots.mapTo(HashSet()) { TrustAnchor(it, null) }).apply { isRevocationEnabled = false }
        CertPathValidator.getInstance("PKIX").validate(factory.generateCertPath(listOf(leaf)), params)
        val cn = LdapName(leaf.subjectX500Principal.name).rdns.lastOrNull { it.type.equals("CN", true) }?.value
        if (!bridgeId.equals(
                cn?.toString(),
                ignoreCase = true
            )
        ) throw CertificateException("leaf CN is not the bridge id")
    }

    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = verify(chain)
    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?, socket: Socket?) =
        verify(chain)

    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?, engine: SSLEngine?) =
        verify(chain)

    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?): Unit = reject()
    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?, socket: Socket?): Unit =
        reject()

    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?, engine: SSLEngine?): Unit =
        reject()

    override fun getAcceptedIssuers(): Array<X509Certificate> = roots.toTypedArray()

    private fun reject(): Nothing = throw CertificateException("client certificates are not trusted")
}

private fun JsonObject.string(key: String): String =
    (this[key] as? JsonPrimitive)?.content ?: error("missing \"$key\"")

private fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject

private fun JsonObject.data(): List<JsonObject> = getValue("data").jsonArray.map { it.jsonObject }

// The Hue bridge root CAs, the same PEMs as openhue's HueRootCertificates (from openhue-go certs.go, see NOTICE).
private val HUE_ROOTS = listOf(
    """-----BEGIN CERTIFICATE-----
MIICMjCCAdigAwIBAgIUO7FSLbaxikuXAljzVaurLXWmFw4wCgYIKoZIzj0EAwIw
OTELMAkGA1UEBhMCTkwxFDASBgNVBAoMC1BoaWxpcHMgSHVlMRQwEgYDVQQDDAty
b290LWJyaWRnZTAiGA8yMDE3MDEwMTAwMDAwMFoYDzIwMzgwMTE5MDMxNDA3WjA5
MQswCQYDVQQGEwJOTDEUMBIGA1UECgwLUGhpbGlwcyBIdWUxFDASBgNVBAMMC3Jv
b3QtYnJpZGdlMFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEjNw2tx2AplOf9x86
aTdvEcL1FU65QDxziKvBpW9XXSIcibAeQiKxegpq8Exbr9v6LBnYbna2VcaK0G22
jOKkTqOBuTCBtjAPBgNVHRMBAf8EBTADAQH/MA4GA1UdDwEB/wQEAwIBhjAdBgNV
HQ4EFgQUZ2ONTFrDT6o8ItRnKfqWKnHFGmQwdAYDVR0jBG0wa4AUZ2ONTFrDT6o8
ItRnKfqWKnHFGmShPaQ7MDkxCzAJBgNVBAYTAk5MMRQwEgYDVQQKDAtQaGlsaXBz
IEh1ZTEUMBIGA1UEAwwLcm9vdC1icmlkZ2WCFDuxUi22sYpLlwJY81Wrqy11phcO
MAoGCCqGSM49BAMCA0gAMEUCIEBYYEOsa07TH7E5MJnGw557lVkORgit2Rm1h3B2
sFgDAiEA1Fj/C3AN5psFMjo0//mrQebo0eKd3aWRx+pQY08mk48=
-----END CERTIFICATE-----
""",
    """-----BEGIN CERTIFICATE-----
MIIBzDCCAXOgAwIBAgICEAAwCgYIKoZIzj0EAwIwPDELMAkGA1UEBhMCTkwxFDAS
BgNVBAoMC1NpZ25pZnkgSHVlMRcwFQYDVQQDDA5IdWUgUm9vdCBDQSAwMTAgFw0y
NTAyMjUwMDAwMDBaGA8yMDUwMTIzMTIzNTk1OVowPDELMAkGA1UEBhMCTkwxFDAS
BgNVBAoMC1NpZ25pZnkgSHVlMRcwFQYDVQQDDA5IdWUgUm9vdCBDQSAwMTBZMBMG
ByqGSM49AgEGCCqGSM49AwEHA0IABFfOO0jfSAUXGQ9kjEDzyBrcMQ3ItyA5krE+
cyvb1Y3xFti7KlAad8UOnAx0FBLn7HZrlmIwm1QnX0fK3LPM13mjYzBhMB0GA1Ud
DgQWBBTF1pSpsCASX/z0VHLigxU2CAaqoTAfBgNVHSMEGDAWgBTF1pSpsCASX/z0
VHLigxU2CAaqoTAPBgNVHRMBAf8EBTADAQH/MA4GA1UdDwEB/wQEAwIBBjAKBggq
hkjOPQQDAgNHADBEAiAk7duT+IHbOGO4UUuGLAEpyYejGZK9Z7V9oSfnvuQ5BQIg
IYSgwwxHXm73/JgcU9lAM6c8Bmu3UE3kBIUwBs1qXFw=
-----END CERTIFICATE-----
""",
)
