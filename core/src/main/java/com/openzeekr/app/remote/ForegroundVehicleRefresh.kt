package com.openzeekr.app.remote

import com.openzeekr.app.net.model.SwitchEvent
import java.net.URI
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update

/** Only a newly announced report should prompt a download. An unchanged timestamp on successive
 * heartbeats must not become a periodic vehicle read, even if the status endpoint is lagging. */
class VehicleReportHints {
    private var selection: String? = null
    private var latest: Long? = null

    fun hasNewReport(key: String, announced: Long?, displayed: Long?): Boolean {
        if (selection != key) {
            selection = key
            latest = null
        }
        if (announced == null) return false
        val previous = latest
        if (previous != null && announced <= previous) return false
        latest = announced
        return announced > (displayed ?: previous ?: announced)
    }
}

enum class VehicleReading { STATUS, CHARGE_LIMIT, SECURITY, FRIDGE }

/** A remote-control push tells us what to re-read. Its contents never set a displayed state. */
fun remotePushReadings(link: String?, event: SwitchEvent, vin: String): Set<VehicleReading> {
    if (vin.isBlank() || event.vins.singleOrNull() != vin || link == null) return emptySet()
    val uri = runCatching { URI(link) }.getOrNull() ?: return emptySet()
    if (!uri.scheme.equals("zeekr-overseas", ignoreCase = true)) return emptySet()
    val route = uri.path.orEmpty().trim('/').substringAfterLast('/').ifEmpty { uri.host.orEmpty() }
    if (!route.equals("deliverRemoteControlPush", ignoreCase = true)) return emptySet()
    return buildSet {
        if ("Fridge" in event.names) add(VehicleReading.FRIDGE)
        if (event.names.any { it in setOf("Sentry", "Visitor mode", "Glovebox lock") } ||
            event.reportCodes.any { it.startsWith("RSM_") }) add(VehicleReading.SECURITY)
        if ("Charging" in event.names || event.reportCodes.any { it.startsWith("RCS_") }) add(VehicleReading.CHARGE_LIMIT)
        if (isEmpty() || VehicleReading.CHARGE_LIMIT in this) add(VehicleReading.STATUS)
    }
}

/** Read once when observed, then only on a relevant event. StateFlow conflates events received
 * during a read. Cancelling the observer stops both queued reads and its in-flight request. */
class ForegroundVehicleRefresh {
    private val revisions = VehicleReading.entries.associateWith { MutableStateFlow(0L) }

    fun request(reading: VehicleReading) = revisions.getValue(reading).update { it + 1 }
    fun requestAll() = VehicleReading.entries.forEach(::request)

    suspend fun observe(reading: VehicleReading, read: suspend () -> Unit) {
        val revision = revisions.getValue(reading)
        while (currentCoroutineContext().isActive) {
            val before = revision.value
            read()
            revision.first { it != before }
            // A real event arrived. Group related notifications before the next read.
            delay(350L)
        }
    }
}
