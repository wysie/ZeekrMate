package com.openzeekr.app

import android.app.Activity
import android.content.Intent
import android.location.Geocoder
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import com.openzeekr.app.net.MapsLinkGuard
import com.openzeekr.app.remote.CallResult
import com.openzeekr.app.util.BoundedRead
import com.openzeekr.app.util.Logx
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Registers OpenZeekr as a navigation / location target. When the user picks OpenZeekr from a
 * map pin's share sheet, a `geo:` link, or a "navigate with" chooser, we parse the destination
 * and push it to the car's built-in nav (cloud [com.openzeekr.app.remote.NavRepository.sendToCar]).
 *
 * Confirm the destination and the selected vehicle before sending. Coordinates are raw WGS-84 — the server converts for the
 * car, so we never shift to GCJ02 here.
 */
class SendToCarActivity : Activity() {

    private data class Destination(val lat: Double, val lon: Double, val name: String, val address: String, val city: String)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val deps = (application as App).deps

        // Parse first, then ALWAYS ask for confirmation before pushing anything to the car — this
        // activity is exported, so without a prompt any app could fire a POI at the car silently.
        deps.appScope.launch {
            val dest = withContext(Dispatchers.IO) { runCatching { parseDestination(intent) }.getOrNull() }
            withContext(Dispatchers.Main) {
                if (dest == null) {
                    Toast.makeText(applicationContext, getString(R.string.send_car_unreadable),
                        Toast.LENGTH_SHORT).show()
                    finish(); return@withContext
                }
                if (isFinishing || isDestroyed) return@withContext
                val cfg = deps.config.current()
                val vin = cfg.vin
                if (vin.isBlank()) { toast(getString(R.string.send_car_choose_vehicle)); finish(); return@withContext }
                val target = cfg.carNickname.ifBlank { getString(R.string.send_car_brand) } + " · " + vin.takeLast(4)
                android.app.AlertDialog.Builder(this@SendToCarActivity)
                    .setTitle(getString(R.string.send_car_confirm, target))
                    .setMessage("${dest.name.take(100)}\n${dest.address.take(180)}\n${dest.lat}, ${dest.lon}")
                    .setPositiveButton(getString(R.string.send_car_send)) { _, _ ->
                        deps.appScope.launch {
                            when (val r = deps.nav.sendToCar(dest.lat, dest.lon, dest.name, dest.address, dest.city, vin)) {
                                is CallResult.Ok -> toast(getString(R.string.result_destination_queued))
                                is CallResult.Err -> toast(r.message)
                            }
                        }
                        finish()
                    }
                    .setNegativeButton(getString(R.string.nav_cancel)) { _, _ -> finish() }
                    .setOnCancelListener { finish() }
                    .show()
            }
        }
    }

    private suspend fun toast(msg: String) = withContext(Dispatchers.Main) {
        Toast.makeText(applicationContext, msg, Toast.LENGTH_SHORT).show()
    }

    /** Best-effort: pull WGS-84 lat/lon (+ optional label) out of whatever the picker handed us. */
    private fun parseDestination(intent: Intent): Destination? {
        // Candidate strings from the URI (geo:/google.navigation:) and/or the shared text (Maps
        // shares a place as multi-line text, often just a short link). Split text into lines/tokens
        // too, so a bare address line or an embedded URL can be picked out individually.
        // Gather every text blob the picker might carry: the URI (geo:/google.navigation:/https),
        // the shared EXTRA_TEXT, the EXTRA_SUBJECT (often the place name), and ClipData items — some
        // Maps/share flows put the payload in ClipData, not EXTRA_TEXT.
        when (intent.action) {
            Intent.ACTION_VIEW -> if (intent.scheme !in setOf("geo", "google.navigation")) return null
            Intent.ACTION_SEND -> if (intent.type != "text/plain") return null
            else -> return null
        }
        if ((intent.dataString?.length ?: 0) > 8192) return null
        val blobs = buildList {
            intent.data?.let { uri ->
                // Android only exposes query parameters on hierarchical URIs. For navigation
                // schemes, the encoded parameters are part of the opaque URI instead.
                val query = when {
                    uri.isHierarchical -> uri
                    uri.scheme.equals("geo", ignoreCase = true) -> {
                        val encodedQuery = uri.encodedSchemeSpecificPart?.substringAfter('?', "")
                        Uri.Builder().encodedQuery(encodedQuery).build()
                    }
                    uri.scheme.equals("google.navigation", ignoreCase = true) ->
                        Uri.Builder().encodedQuery(uri.encodedSchemeSpecificPart).build()
                    else -> null
                }
                query?.getQueryParameter("q")?.let { add(it) }
                query?.getQueryParameter("destination")?.let { add(it) }
                add(uri.schemeSpecificPart ?: uri.toString())
            }
            intent.dataString?.let { add(it) }
            intent.getStringExtra(Intent.EXTRA_TEXT)?.let { add(it) }
            intent.getStringExtra(Intent.EXTRA_SUBJECT)?.let { add(it) }
            intent.clipData?.let { cd ->
                if (cd.itemCount > 8) return null
                for (i in 0 until cd.itemCount) cd.getItemAt(i)?.text?.let {
                    if (it.length > 8192) return null
                    add(it.toString())
                }
            }
        }
        if (blobs.sumOf { it.length } > 32_768) return null
        Logx.d("sendToCar", "Received shared location input (" + blobs.size + " items).")
        // Explode each blob into whole lines (place-name line survives for labelling) + whitespace
        // tokens (an embedded URL gets isolated for expansion).
        val candidates = buildList {
            blobs.forEach { blob ->
                if (blob.isBlank()) return@forEach
                add(blob.trim())
                blob.split('\n').forEach { l -> if (l.isNotBlank()) add(l.trim()) }
                blob.split('\n', ' ', '\t').forEach { t -> if (t.isNotBlank()) add(t.trim()) }
            }
        }.distinct()

        // 1) Coordinates already present (geo:lat,lng, ?q=lat,lng, or @lat,lng inside a full maps URL).
        coordsIn(candidates)?.let { (lat, lon) -> return Destination(lat, lon, label(candidates), "", "") }

        // 2) A Google Maps link — usually a SHORT maps.app.goo.gl with no coords in the text. Follow
        //    its redirects and scan the resolved URL(s)/body for the place coordinates.
        candidates.firstOrNull { MapsLinkGuard.isExpandableMapsLink(it) }?.let { link ->
            val expanded = expandUrl(link)
            Logx.d("sendToCar", "Expanded a map link.")
            coordsInText(expanded)?.let { (lat, lon) -> return Destination(lat, lon, label(candidates), "", "") }
        }

        // 3) Fall back to geocoding a plain address line (skip URLs and coordinate strings).
        val addr = candidates.firstOrNull { it.isNotBlank() && !it.startsWith("http") && !hasCoord(it) && it.length > 3 }
        if (addr != null && Geocoder.isPresent()) {
            runCatching {
                @Suppress("DEPRECATION")
                Geocoder(this).getFromLocationName(addr, 1)?.firstOrNull()
            }.getOrNull()?.let { a ->
                return Destination(
                    a.latitude, a.longitude, a.featureName ?: a.thoroughfare ?: addr,
                    a.getAddressLine(0) ?: addr, a.locality ?: a.subAdminArea ?: "",
                )
            }
        }
        Logx.w("sendToCar", "Shared location could not be parsed.")
        return null
    }

    private fun coordsIn(candidates: List<String>): Pair<Double, Double>? {
        for (c in candidates) coordsInText(c)?.let { return it }
        return null
    }

    /** Scan [text] for a valid lat,lon — maps-specific markers first, then a generic decimal pair.
     *  Also tries a URL-decoded copy, since an EU consent redirect percent-encodes the real maps
     *  URL (with its `@lat,lng` / `!3d!4d`) inside a `continue=` param. */
    private fun coordsInText(text: String): Pair<Double, Double>? {
        scanCoords(text)?.let { return it }
        val decoded = runCatching { java.net.URLDecoder.decode(text, "UTF-8") }.getOrNull()
        if (decoded != null && decoded != text) scanCoords(decoded)?.let { return it }
        return null
    }

    private fun scanCoords(text: String): Pair<Double, Double>? {
        for (rx in coordPatterns) {
            for (m in rx.findAll(text)) {
                val lat = m.groupValues[1].toDoubleOrNull()
                val lon = m.groupValues[2].toDoubleOrNull()
                if (lat != null && lon != null && lat in -90.0..90.0 && lon in -180.0..180.0 && (lat != 0.0 || lon != 0.0))
                    return lat to lon
            }
        }
        return null
    }

    private fun hasCoord(s: String) = coordsInText(s) != null

    /** Best label: a `(Label)` parenthetical, else the first line that isn't a URL or bare coords. */
    private fun label(candidates: List<String>): String {
        candidates.forEach { c ->
            Regex("\\(([^)]+)\\)").find(c)?.groupValues?.getOrNull(1)?.let {
                val d = Uri.decode(it); if (d.isNotBlank() && !hasCoord(d)) return d
            }
        }
        return candidates.firstOrNull { it.isNotBlank() && !it.startsWith("http") && !hasCoord(it) && it.length in 2..80 }
            ?: getString(R.string.send_car_destination)
    }

    /** Follow a (short) maps link's redirects and return the URL chain + a slice of the final body,
     *  so [coordsInText] can find the place coordinates that the short link hides. */
    private fun expandUrl(start: String): String {
        val out = StringBuilder(start).append('\n')
        var url = start
        val deadline = System.nanoTime() + EXPAND_DEADLINE_MS * 1_000_000L
        runCatching {
            repeat(6) {
                if (System.nanoTime() - deadline >= 0) return@runCatching
                val hopUrl = MapsLinkGuard.safeHop(url) ?: return@runCatching
                val request = okhttp3.Request.Builder().url(hopUrl).get()
                    .header("User-Agent", "Mozilla/5.0 (Linux; Android)").build()
                val call = expandClient.newCall(request)
                call.timeout().deadlineNanoTime(deadline)
                val redirect = call.execute().use { response ->
                    out.append(response.request.url).append('\n')
                    if (response.code in 300..399) {
                        response.header("Location")
                    } else {
                        if (response.isSuccessful) {
                            response.body?.byteStream()?.let { stream ->
                                val body = BoundedRead.readCapped(stream, EXPAND_MAX_BYTES, deadline)
                                out.append(body.toString(Charsets.UTF_8).take(40_000))
                            }
                        }
                        null
                    }
                } ?: return@runCatching
                out.append(redirect).append('\n')
                url = hopUrl.resolve(redirect)?.toString() ?: return@runCatching
            }
        }
        return out.toString()
    }

    private companion object {
        private const val EXPAND_MAX_BYTES = 64 * 1024
        private const val EXPAND_DEADLINE_MS = 10_000L

        // Redirects are followed by hand so every hop is re-validated; NO_PROXY so the target host is
        // resolved by PublicOnlyDns here rather than by a proxy.
        private val expandClient by lazy {
            okhttp3.OkHttpClient.Builder()
                .dns(MapsLinkGuard.PublicOnlyDns)
                .proxy(java.net.Proxy.NO_PROXY)
                .followRedirects(false).followSslRedirects(false)
                .connectTimeout(6, java.util.concurrent.TimeUnit.SECONDS)
                .readTimeout(6, java.util.concurrent.TimeUnit.SECONDS)
                .build()
        }

        // Ordered: the maps "data"/`@`/query markers point at the PLACE; the generic pair is a last
        // resort (≥2 decimals, so it ignores zoom levels / version-like numbers).
        private val coordPatterns = listOf(
            Regex("[!/]3d(-?\\d{1,3}\\.\\d+)[!/]4d(-?\\d{1,3}\\.\\d+)"),
            Regex("@(-?\\d{1,3}\\.\\d+),(-?\\d{1,3}\\.\\d+)"),
            Regex("[?&](?:q|ll|sll|daddr|destination|center)=(-?\\d{1,3}\\.\\d+),\\s*(-?\\d{1,3}\\.\\d+)"),
            Regex("(-?\\d{1,3}\\.\\d{2,}),\\s*(-?\\d{1,3}\\.\\d{2,})"),
        )
    }
}
