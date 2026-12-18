import com.sun.management.OperatingSystemMXBean
import io.openhue.kmp.HueClient
import io.openhue.kmp.StoredBridge
import io.openhue.kmp.entertainment.FrameSource
import io.openhue.kmp.entertainment.play
import io.openhue.kmp.entertainment.streamEntertainment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.IOException
import java.lang.management.ManagementFactory
import java.util.concurrent.atomic.AtomicReference
import kotlin.time.Duration.Companion.seconds

private data class Sample(val cpu: Double, val time: Long = System.nanoTime())

private const val SAMPLE_MS = 250L
private const val STALE_NS = 8_000_000_000L
private const val RETRY_SECONDS = 3
private const val CPU_FIELDS = 8
private const val IDLE = 3
private const val IO_WAIT = 4
private val spaces = Regex("\\s+")

private data class Counters(val total: Long, val idle: Long) {
    fun since(old: Counters): Double? {
        val elapsed = total - old.total
        if (elapsed <= 0 || idle < old.idle) return null
        return (1.0 - (idle - old.idle).toDouble() / elapsed).coerceIn(0.0, 1.0)
    }
}

private fun counters(line: String): Counters? {
    if (!line.startsWith("cpu ")) return null
    // Linux already counts guest time in user and nice.
    val ticks = line.trim().split(spaces).drop(1).take(CPU_FIELDS).map { it.toLongOrNull() ?: return null }
    if (ticks.size < CPU_FIELDS) return null
    return Counters(ticks.sum(), ticks[IDLE] + ticks[IO_WAIT])
}

private class RemoteCpu(private val host: String) {
    private val latest = AtomicReference<Sample?>()
    private val process = AtomicReference<Process?>()

    fun load(): Double? = latest.get()?.takeIf { System.nanoTime() - it.time < STALE_NS }?.cpu

    fun stop() {
        process.getAndSet(null)?.destroyForcibly()
    }

    suspend fun poll() {
        while (currentCoroutineContext().isActive) {
            try {
                collect()
            } catch (e: IOException) {
                System.err.println(e.message)
            }
            delay(RETRY_SECONDS.seconds)
        }
    }

    private suspend fun collect() {
        val ssh = ProcessBuilder(
            "ssh", "-n", "-o", "BatchMode=yes", "-o", "ConnectTimeout=4",
            "-o", "ServerAliveInterval=3", "-o", "ServerAliveCountMax=2",
            host, "while head -1 /proc/stat; do sleep 0.25; done",
        ).redirectError(ProcessBuilder.Redirect.INHERIT).start()
        process.set(ssh)
        try {
            currentCoroutineContext().ensureActive()
            var last: Counters? = null
            ssh.inputStream.bufferedReader().useLines { lines ->
                for (line in lines) {
                    val current = counters(line) ?: continue
                    last?.let { current.since(it) }?.let { latest.set(Sample(it)) }
                    last = current
                }
            }
        } finally {
            stop()
        }
    }
}

@Suppress("MagicNumber") // Palette stops and response times.
private class Meter {
    private val palette = listOf(
        listOf(.04, .10, .34), listOf(.02, .46, .44), listOf(.83, .34, .03), listOf(.90, .045, .02),
    )
    private val neutral = listOf(.20, .17, .14)
    private var target: Double? = null
    private var load = 0.0
    private var rgb = neutral

    fun sample(cpu: Double?) {
        target = cpu
    }

    fun advance(dtMs: Double): List<Double> {
        val cpu = target
        val timeTo90 = if (cpu != null && cpu > load) 600.0 else 2500.0
        val weight = 1 - Math.pow(0.1, dtMs / timeTo90)
        load += ((cpu ?: 0.0) - load) * weight
        val color = if (cpu == null) neutral else {
            val level = cpu * palette.lastIndex
            val low = level.toInt().coerceAtMost(palette.lastIndex - 1)
            palette[low].zip(palette[low + 1]) { a, b -> a + (b - a) * (level - low) }
        }
        rgb = rgb.zip(color) { a, b -> a + (b - a) * weight }
        return rgb
    }
}

internal suspend fun workload(bridge: StoredBridge, seconds: Long) {
    val localName = System.getenv("OPENHUE_LOCAL_HOST") ?: "MacBook"
    val areaName = System.getenv("OPENHUE_WORKLOAD_AREA") ?: "Basement"
    val groups = readGroups()
    val remote = (groups.values.toSet() - localName).associateWith { RemoteCpu(it) }
    HueClient(bridge.address(), bridge.credentials).use { client ->
        val areas = client.entertainmentConfigurations.list()
        val area = areas.singleOrNull { it.metadata?.name == areaName || it.id == areaName }
            ?: error("Expected one entertainment area matching $areaName")
        check(areas.none { it.status?.value == "active" }) { "Hue Sync is busy" }
        val channels = area.channels.orEmpty()
        val services = channels.associate { channel ->
            val id = requireNotNull(channel.channelId)
            val service = requireNotNull(channel.members?.singleOrNull()?.service?.rid) {
                "Channel $id must have exactly one member"
            }
            id to service
        }
        require(
            services.size == channels.size && services.size == groups.size &&
                services.values.toSet() == groups.keys
        ) {
            "Expected one distinct workload service per channel. Area services: $services"
        }
        val mapping = services.mapValues { groups.getValue(it.value) }
        val source = workloadSource(mapping, localName, remote)
        client.streamEntertainment(bridge.host, bridge.credentials.clientKey, area.id) {
            withTimeoutOrNull<Unit>(seconds.seconds) {
                val jobs = remote.values.map { cpu -> launch(Dispatchers.IO) { cpu.poll() } }
                try {
                    play(source)
                } finally {
                    jobs.forEach { it.cancel() }
                    remote.values.forEach { it.stop() }
                }
            }
            Unit
        }
        println("Workload stream stopped")
    }
}

private fun readGroups(): Map<String, String> {
    val file = File(System.getProperty("user.home"), ".config/openhue-kmp/workload.txt")
    val groups = mutableMapOf<String, String>()
    val alias = Regex("[a-zA-Z0-9][a-zA-Z0-9._-]*")
    file.readLines().forEachIndexed { index, line ->
        if (line.isBlank()) return@forEachIndexed
        val fields = line.trim().split(spaces)
        require(fields.size >= 2 && alias.matches(fields[1])) { "Expected service ID and host at line ${index + 1}" }
        require(groups.put(fields[0], fields[1]) == null) { "Duplicate service at line ${index + 1}" }
    }
    require(groups.isNotEmpty()) { "Empty workload mapping" }
    return groups
}

private fun workloadSource(
    mapping: Map<Int, String>,
    localName: String,
    remote: Map<String, RemoteCpu>,
): FrameSource {
    val meters = mapping.values.toSet().associateWith { Meter() }
    val local = if (localName in meters) ManagementFactory.getOperatingSystemMXBean() as OperatingSystemMXBean else null
    var tick = -1L
    var previousMs = 0L
    return FrameSource { frame, elapsed ->
        val ms = elapsed.inWholeMilliseconds
        if (ms / SAMPLE_MS != tick) {
            tick = ms / SAMPLE_MS
            meters.forEach { (name, meter) ->
                val cpu = if (name == localName) local?.cpuLoad?.takeIf { it in 0.0..1.0 } else remote[name]?.load()
                meter.sample(cpu)
            }
        }
        val colors = meters.mapValues { it.value.advance((ms - previousMs).toDouble()) }
        previousMs = ms
        mapping.forEach { (channel, host) ->
            val (r, g, b) = colors.getValue(host)
            frame.set(channel, r, g, b)
        }
    }
}
