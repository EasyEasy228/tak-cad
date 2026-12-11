package com.takdispatch.atak.cot

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.os.BatteryManager
import com.atakmap.android.cot.CotMapComponent
import com.atakmap.android.cot.detail.CotDetailHandler
import com.atakmap.android.cot.detail.CotDetailManager
import com.atakmap.android.maps.MapGroup
import com.atakmap.android.maps.MapItem
import com.atakmap.android.maps.MapView
import com.atakmap.android.maps.PointMapItem
import com.atakmap.android.routes.Route
import com.atakmap.android.routes.RouteMapReceiver
import com.atakmap.android.routes.RouteNavigator
import com.atakmap.comms.CommsMapComponent
import com.atakmap.coremap.cot.event.CotDetail
import com.atakmap.coremap.cot.event.CotEvent
import com.atakmap.coremap.log.Log
import com.atakmap.coremap.maps.coords.GeoPoint as AtakGeoPoint
import com.atakmap.coremap.maps.coords.GeoPointMetaData
import com.takdispatch.atak.geo.GeofenceMonitor
import com.takdispatch.atak.storage.OfflineQueueStore
import java.util.UUID
import com.takdispatch.atak.state.DispatchStateStore
import com.takdispatch.core.models.DispatchUnit
import com.takdispatch.core.models.GeoPoint
import com.takdispatch.core.models.IncidentCotEvent
import com.takdispatch.core.models.IncidentState
import com.takdispatch.core.models.UnitCotEvent
import com.takdispatch.core.xml.CotXmlSerializer
import java.time.Duration
import java.time.Instant

data class RecentMapMarker(
    val uid: String,
    val title: String,
    val point: GeoPoint,
    val timestampMs: Long,
    val distanceMeters: Double?
)

class DispatchCotBridge(
    private val mapView: MapView,
    private val stateStore: DispatchStateStore,
    private val offlineQueue: OfflineQueueStore? = null
) {
    companion object {
        private const val TAG = "TakDispatchCotBridge"
    }

    private val incidentDetailHandler = object : CotDetailHandler("dispatch_incident") {
        override fun toItemMetadata(
            item: MapItem?,
            event: CotEvent,
            detail: CotDetail
        ): CommsMapComponent.ImportResult {
            val parsed = CotXmlSerializer.parseIncidentEvent(event.toString())
                ?: return CommsMapComponent.ImportResult.IGNORE
            stateStore.upsertRemoteIncident(parsed, deviceUid())
            if (parsed.incident.state == IncidentState.CLOSED) {
                clearIncidentRoute(parsed.incident.id)
                removeIncidentMarker(parsed.uid)
            }
            return CommsMapComponent.ImportResult.SUCCESS
        }

        override fun toCotDetail(
            item: MapItem?,
            event: CotEvent,
            detail: CotDetail
        ): Boolean = false
    }

    private val unitDetailHandler = object : CotDetailHandler("dispatch_unit") {
        override fun toItemMetadata(
            item: MapItem?,
            event: CotEvent,
            detail: CotDetail
        ): CommsMapComponent.ImportResult {
            val parsed = CotXmlSerializer.parseUnitEvent(event.toString())
                ?: return CommsMapComponent.ImportResult.IGNORE
            stateStore.upsertRemoteUnit(parsed)
            return CommsMapComponent.ImportResult.SUCCESS
        }

        override fun toCotDetail(
            item: MapItem?,
            event: CotEvent,
            detail: CotDetail
        ): Boolean {
            if (item != null && item.uid == deviceUid()) {
                val localUnit = stateStore.buildLocalDispatchUnit(readBatteryPercent())
                val child = CotDetail("dispatch_unit").apply {
                    setAttribute("status", localUnit.status.wire)
                    localUnit.incidentId?.let { setAttribute("incident_id", it) }
                    setAttribute("alert_radius_m", localUnit.alertRadiusMeters.toString())
                    localUnit.battery?.let { setAttribute("battery", it.toString()) }
                }
                detail.addChild(child)
                return true
            }
            return false
        }
    }

    fun register() {
        val mgr = CotDetailManager.getInstance()
        mgr.registerHandler(incidentDetailHandler)
        mgr.registerHandler(unitDetailHandler)
    }

    fun unregister() {
        val mgr = CotDetailManager.getInstance()
        mgr.unregisterHandler(incidentDetailHandler)
        mgr.unregisterHandler(unitDetailHandler)
    }

    fun deviceUid(): String = MapView.getDeviceUid() ?: "ANDROID-LOCAL"

    fun deviceCallsign(): String = mapView.deviceCallsign?.takeIf { it.isNotBlank() } ?: "EUD"

    fun currentGeoPoint(): GeoPoint {
        val p = mapView.selfMarker?.point ?: mapView.centerPoint?.get()
        return if (p != null && p.isValid) {
            GeoPoint(
                lat = p.latitude,
                lon = p.longitude,
                hae = if (p.altitude.isNaN()) 0.0 else p.altitude
            )
        } else {
            GeoPoint()
        }
    }

    fun distanceMetersTo(target: GeoPoint): Double? {
        val selfPt = mapView.selfMarker?.point ?: return null
        if (!selfPt.isValid) return null
        return selfPt.distanceTo(AtakGeoPoint(target.lat, target.lon))
    }

    @Volatile
    var compactMeshMode: Boolean = false

    fun publishIncident(evt: IncidentCotEvent) {
        val xml = CotXmlSerializer.serializeIncidentEvent(evt, compactMeshMode)
        dispatchRawXml(xml)
        if (evt.incident.state == IncidentState.CLOSED) {
            clearIncidentRoute(evt.incident.id)
            removeIncidentMarker(evt.uid)
            broadcastForceDeleteMarker(evt.uid)
        }
    }

    fun publishSelfStatus() {
        val now = Instant.now()
        val unit = stateStore.buildLocalDispatchUnit(readBatteryPercent())
        val evt = UnitCotEvent(
            uid = deviceUid(),
            type = "a-f-G-U-C",
            timeUtc = now,
            startUtc = now,
            staleUtc = now.plus(Duration.ofMinutes(5)),
            how = "m-g",
            point = currentGeoPoint(),
            callsign = deviceCallsign(),
            dispatchUnit = unit
        )
        val xml = CotXmlSerializer.serializeUnitEvent(evt)
        dispatchRawXml(xml)
    }

    fun launchNativeRoute(incident: IncidentCotEvent): Boolean {
        val selfPt = mapView.selfMarker?.point?.takeIf { it.isValid }
        val start = selfPt ?: mapView.centerPoint?.get() ?: return false
        val dest = AtakGeoPoint(incident.point.lat, incident.point.lon)
        if (!dest.isValid) return false

        return try {
            val receiver = RouteMapReceiver.getInstance() ?: return false
            val title = "DISPATCH: ${incident.incident.id}"

            // Replace any previous route for the same incident
            receiver.getRouteWithName(title)?.let { existing ->
                receiver.routeGroup?.removeItem(existing)
            }

            val route = receiver.getNewRoute(title) ?: return false
            route.title = title

            val startWp = Route.createWayPoint(GeoPointMetaData.wrap(start), UUID.randomUUID().toString())
            val endWp = Route.createWayPoint(GeoPointMetaData.wrap(dest), UUID.randomUUID().toString())
            route.addMarkers(0, listOf(startWp, endWp))

            receiver.routeGroup?.addItem(route)
            RouteNavigator.getInstance()?.startNavigating(route, 0)
            true
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to build native ATAK route", t)
            false
        }
    }

    fun clearIncidentRoute(incidentId: String) {
        try {
            val title = "DISPATCH: $incidentId"
            val nav = RouteNavigator.getInstance()
            if (nav != null && nav.isNavigating && nav.route?.title == title) {
                nav.stopNavigating()
            }
            val receiver = RouteMapReceiver.getInstance()
            val route = receiver?.getRouteWithName(title)
            if (route != null) {
                receiver.routeGroup?.removeItem(route)
                route.removeFromGroup()
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to clear route for $incidentId", t)
        }
    }

    fun removeIncidentMarker(incidentUid: String) {
        if (incidentUid.isBlank()) return
        try {
            val item = mapView.rootGroup?.deepFindUID(incidentUid)
            item?.removeFromGroup()
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to remove closed marker $incidentUid", t)
        }
    }

    private fun broadcastForceDeleteMarker(targetUid: String) {
        if (targetUid.isBlank()) return
        try {
            val now = Instant.now()
            val t = CotXmlSerializer.formatUtc(now)
            val s = CotXmlSerializer.formatUtc(now.plusSeconds(30))
            val delUid = "DELETE-${UUID.randomUUID().toString().replace("-", "").take(12)}"
            val xml = """<event version="2.0" uid="$delUid" type="t-x-d-d" time="$t" start="$t" stale="$s" how="h-g-i-g-o"><point lat="0" lon="0" hae="0" ce="9999999" le="9999999"/><detail><link uid="$targetUid" relation="none" type="none"/><__forcedelete/></detail></event>"""
            dispatchRawXml(xml)
        } catch (_: Throwable) {
        }
    }

    fun listRecentUserMarkers(limit: Int = 15): List<RecentMapMarker> {
        val root = mapView.rootGroup ?: return emptyList()
        val selfUid = deviceUid()
        val collected = mutableListOf<RecentMapMarker>()

        fun walk(group: MapGroup) {
            val grpName = group.friendlyName?.lowercase().orEmpty()
            if (grpName.contains("route") || grpName.contains("cursor on target") && grpName.contains("team")) return
            for (item in group.items) {
                if (item !is PointMapItem) continue
                val uid = item.uid ?: continue
                if (uid == selfUid || uid.startsWith("DISPATCH-") || uid.startsWith("SIM-")) continue
                val type = item.type.orEmpty()
                // Skip friendly SA personnel beacons, routes, and internal system items
                if (type.startsWith("a-f-") || type.startsWith("b-m-r") || type.startsWith("t-x-")) continue
                val pt = item.point ?: continue
                if (!pt.isValid) continue
                val title = item.title?.takeIf { it.isNotBlank() } ?: uid
                val ts = maxOf(
                    item.getMetaLong("creationTime", 0L),
                    item.getMetaLong("lastUpdateTime", 0L),
                    item.getMetaLong("cotTime", 0L)
                )
                val gp = GeoPoint(pt.latitude, pt.longitude, if (pt.altitude.isNaN()) 0.0 else pt.altitude)
                collected.add(
                    RecentMapMarker(
                        uid = uid,
                        title = title,
                        point = gp,
                        timestampMs = ts,
                        distanceMeters = distanceMetersTo(gp)
                    )
                )
            }
            for (child in group.childGroups) {
                walk(child)
            }
        }

        runCatching { walk(root) }
        return collected
            .distinctBy { it.uid }
            .sortedWith(compareByDescending<RecentMapMarker> { it.timestampMs }.thenBy { it.distanceMeters ?: Double.MAX_VALUE })
            .take(limit)
    }

    fun flushOfflineQueue() {
        val queue = offlineQueue ?: return
        val external = CotMapComponent.getExternalDispatcher() ?: return
        val pending = runCatching { queue.pendingEntries(50) }.getOrDefault(emptyList())
        for (record in pending) {
            val cotEvent = CotEvent.parse(record.xmlPayload)
            if (cotEvent == null || !cotEvent.isValid) {
                queue.markSent(record.id)
                continue
            }
            try {
                external.dispatch(cotEvent)
                queue.markSent(record.id)
            } catch (t: Throwable) {
                Log.w(TAG, "Offline queue flush paused on ${record.cotUid}", t)
                break
            }
        }
        runCatching { queue.pruneOldSent() }
    }

    fun syncLinkedIncidentPositions() {
        val snap = stateStore.snapshot()
        for (evt in snap.openIncidents) {
            val linkedUid = evt.incident.linkedUid ?: continue
            val item = mapView.rootGroup?.deepFindUID(linkedUid) as? PointMapItem ?: continue
            val p = item.point ?: continue
            if (!p.isValid) continue
            val targetPt = GeoPoint(p.latitude, p.longitude, if (p.altitude.isNaN()) 0.0 else p.altitude)
            if (GeofenceMonitor.haversineMeters(evt.point, targetPt) >= 15.0) {
                stateStore.updateIncidentLocation(evt.incident.id, targetPt)?.let { updated ->
                    publishIncident(updated)
                }
            }
        }
    }

    private fun dispatchRawXml(xml: String) {
        val cotEvent = CotEvent.parse(xml)
        if (cotEvent == null || !cotEvent.isValid) {
            Log.w(TAG, "Refusing to dispatch invalid CoT XML")
            return
        }
        try {
            CotMapComponent.getInternalDispatcher()?.dispatch(cotEvent)
            val external = CotMapComponent.getExternalDispatcher()
            if (external != null) {
                external.dispatch(cotEvent)
            } else {
                offlineQueue?.enqueue(cotEvent.uid ?: "UNKNOWN", xml)
            }
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to dispatch CoT event ${cotEvent.uid}; queuing offline", t)
            runCatching { offlineQueue?.enqueue(cotEvent.uid ?: "UNKNOWN", xml) }
        }
    }

    fun readBatteryPercent(): Int? {
        return try {
            val ctx: Context = mapView.context
            val intent = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
            val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
            if (level >= 0 && scale > 0) (level * 100) / scale else null
        } catch (_: Throwable) {
            null
        }
    }
}
