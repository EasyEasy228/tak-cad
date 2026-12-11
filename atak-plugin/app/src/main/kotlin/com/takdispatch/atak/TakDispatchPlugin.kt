package com.takdispatch.atak

import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import com.atak.plugins.impl.PluginContextProvider
import com.atakmap.android.ipc.AtakBroadcast
import com.atakmap.android.maps.MapView
import com.takdispatch.atak.cot.DispatchCotBridge
import com.takdispatch.atak.geo.GeofenceEvent
import com.takdispatch.atak.geo.GeofenceMonitor
import com.takdispatch.atak.i18n.StringsL10n
import com.takdispatch.atak.sensor.ManDownMonitor
import com.takdispatch.atak.state.DispatchSnapshot
import com.takdispatch.atak.state.DispatchStateStore
import com.takdispatch.atak.storage.OfflineQueueStore
import com.takdispatch.atak.ui.DispatchDropDownReceiver
import com.takdispatch.atak.ui.DispatchHudOverlay
import com.takdispatch.atak.ui.RadialMenuIntegration
import com.takdispatch.core.models.IncidentCotEvent
import gov.tak.api.plugin.IPlugin
import gov.tak.api.plugin.IServiceController
import gov.tak.api.ui.IHostUIService
import gov.tak.api.ui.ToolbarItem
import gov.tak.api.ui.ToolbarItemAdapter
import gov.tak.platform.marshal.MarshalManager

class TakDispatchPlugin(
    private val serviceController: IServiceController
) : IPlugin {

    private val pluginContext: Context?
    private val uiService: IHostUIService? = serviceController.getService(IHostUIService::class.java)
    private var toolbarItem: ToolbarItem? = null

    private val stateStore = DispatchStateStore()
    private val geofenceMonitor = GeofenceMonitor()
    private val mainHandler = Handler(Looper.getMainLooper())
    private var offlineQueue: OfflineQueueStore? = null
    private var manDownMonitor: ManDownMonitor? = null
    private var cotBridge: DispatchCotBridge? = null
    private var radialMenu: RadialMenuIntegration? = null
    private var hudOverlay: DispatchHudOverlay? = null
    private var dropDownReceiver: DispatchDropDownReceiver? = null
    private var hudStateListener: ((DispatchSnapshot) -> Unit)? = null
    private var remoteAssignedListener: ((IncidentCotEvent) -> Unit)? = null
    private var remoteReleasedListener: ((String, Boolean) -> Unit)? = null

    private val statusHeartbeat = object : Runnable {
        override fun run() {
            cotBridge?.publishSelfStatus()
            cotBridge?.flushOfflineQueue()
            mainHandler.postDelayed(this, 15_000L)
        }
    }

    private val geofenceLoop = object : Runnable {
        override fun run() {
            val bridge = cotBridge
            if (bridge != null) {
                val selfPos = bridge.currentGeoPoint()
                val snap = stateStore.snapshot()
                for (ev in geofenceMonitor.evaluate(selfPos, bridge.deviceUid(), snap)) {
                    when (ev) {
                        is GeofenceEvent.AutoOnScene -> {
                            stateStore.markOnScene(ev.incidentId, bridge.deviceCallsign())?.let { updated ->
                                bridge.publishIncident(updated)
                                MapView.getMapView()?.context?.let { c ->
                                    Toast.makeText(c, "АВТО-ПРИБЫТИЕ (50м): ${ev.incidentId} → НА МЕСТЕ", Toast.LENGTH_LONG).show()
                                }
                            }
                        }
                        is GeofenceEvent.PatrolPerimeterWarning -> {
                            MapView.getMapView()?.context?.let { c ->
                                Toast.makeText(
                                    c,
                                    "ВНИМАНИЕ: периметр ${ev.incidentId} (${ev.category}, ${ev.distanceMeters.toInt()}м)",
                                    Toast.LENGTH_LONG
                                ).show()
                            }
                        }
                    }
                }
                bridge.syncLinkedIncidentPositions()
            }
            mainHandler.postDelayed(this, 5_000L)
        }
    }

    init {
        val ctxProvider = serviceController.getService(PluginContextProvider::class.java)
        pluginContext = ctxProvider?.pluginContext?.also { ctx ->
            ctx.setTheme(R.style.ATAKPluginTheme)
        }

        pluginContext?.let { ctx ->
            val iconDrawable = ctx.resources.getDrawable(R.drawable.ic_cad_toolbar, ctx.theme)
            val bitmap = MarshalManager.marshal(
                iconDrawable,
                android.graphics.drawable.Drawable::class.java,
                gov.tak.api.commons.graphics.Bitmap::class.java
            )
            toolbarItem = ToolbarItem.Builder(ctx.getString(R.string.app_name), bitmap)
                .setListener(object : ToolbarItemAdapter() {
                    override fun onClick(item: ToolbarItem) {
                        AtakBroadcast.getInstance().sendBroadcast(Intent(DispatchDropDownReceiver.SHOW_PLUGIN))
                    }
                })
                .setIdentifier(ctx.packageName)
                .build()
        }
    }

    override fun onStart() {
        val mapView = MapView.getMapView() ?: return
        val ctx = pluginContext ?: mapView.context

        StringsL10n.init(mapView.context)
        toolbarItem?.let { uiService?.addToolbarItem(it) }

        val queue = OfflineQueueStore(mapView.context).also { offlineQueue = it }
        val bridge = DispatchCotBridge(mapView, stateStore, queue).also {
            it.register()
            cotBridge = it
        }

        val md = ManDownMonitor(mapView.context) {
            mainHandler.post { showManDownCountdown(mapView, bridge) }
        }.also { manDownMonitor = it }

        val receiver = DispatchDropDownReceiver(
            mapView = mapView,
            pluginContext = ctx,
            stateStore = stateStore,
            cotBridge = bridge,
            manDownMonitor = md,
            onLanguageChanged = { hudOverlay?.render(stateStore.snapshot()) }
        ).also {
            dropDownReceiver = it
        }
        val filter = AtakBroadcast.DocumentedIntentFilter().apply {
            addAction(DispatchDropDownReceiver.SHOW_PLUGIN, "Open TAK Dispatch side panel")
        }
        AtakBroadcast.getInstance().registerReceiver(receiver, filter)

        // Radial menu integration disabled per UX feedback (marker picker moved to Create Call tab sorted by recency)
        radialMenu = null

        val hud = DispatchHudOverlay(
            mapView = mapView,
            onStatusTap = {
                if (stateStore.toggleInactivePatrol()) {
                    bridge.publishSelfStatus()
                } else {
                    receiver.showActiveIncidentTab()
                }
            },
            onSosTriggered = {
                val sos = stateStore.triggerSos(
                    creatorUid = bridge.deviceUid(),
                    callerCallsign = bridge.deviceCallsign(),
                    point = bridge.currentGeoPoint()
                )
                bridge.publishIncident(sos)
                bridge.publishSelfStatus()
                Toast.makeText(mapView.context, "SOS ОТПРАВЛЕН (${sos.incident.id})", Toast.LENGTH_LONG).show()
                receiver.showActiveIncidentTab()
            }
        ).also {
            it.attach()
            hudOverlay = it
        }

        val listener: (DispatchSnapshot) -> Unit = { snap -> hud.render(snap) }
        hudStateListener = listener
        stateStore.addListener(listener)

        val assignedCb: (IncidentCotEvent) -> Unit = { assigned ->
            mainHandler.post {
                val distStr = bridge.distanceMetersTo(assigned.point)?.let {
                    if (it >= 1000.0) String.format(java.util.Locale.US, "%.1f км", it / 1000.0)
                    else String.format(java.util.Locale.US, "%.0f м", it)
                } ?: "—"
                try {
                    AlertDialog.Builder(mapView.context)
                        .setTitle("НАЗНАЧЕН ВЫЗОВ: ${assigned.incident.id}")
                        .setMessage("${assigned.incident.category} [${assigned.incident.priority.wire}]\nДистанция: $distStr\n\n${assigned.incident.notes ?: "Без описания"}")
                        .setCancelable(false)
                        .setPositiveButton("ПРИНЯТЬ") { _, _ ->
                            stateStore.acceptIncident(assigned.incident.id, bridge.deviceUid(), bridge.deviceCallsign())?.let {
                                bridge.publishIncident(it)
                                bridge.publishSelfStatus()
                                bridge.launchNativeRoute(it)
                            }
                            receiver.showActiveIncidentTab()
                        }
                        .setNegativeButton("ОТКЛОНИТЬ") { _, _ ->
                            bridge.clearIncidentRoute(assigned.incident.id)
                            stateStore.declineIncident(assigned.incident.id, bridge.deviceUid(), bridge.deviceCallsign())?.let {
                                bridge.publishIncident(it)
                                bridge.publishSelfStatus()
                            }
                            Toast.makeText(mapView.context, "Вызов ${assigned.incident.id} отклонён", Toast.LENGTH_SHORT).show()
                        }
                        .show()
                } catch (_: Throwable) {
                    Toast.makeText(
                        mapView.context,
                        "ДИСПЕТЧЕР НАЗНАЧИЛ: ${assigned.incident.id} (${assigned.incident.category})",
                        Toast.LENGTH_LONG
                    ).show()
                    bridge.publishSelfStatus()
                    bridge.launchNativeRoute(assigned)
                    receiver.showActiveIncidentTab()
                }
            }
        }
        remoteAssignedListener = assignedCb
        stateStore.addRemoteAssignedListener(assignedCb)

        val releasedCb: (String, Boolean) -> Unit = { incId, wasClosed ->
            mainHandler.post {
                bridge.clearIncidentRoute(incId)
                bridge.publishSelfStatus()
                val msg = if (wasClosed) {
                    StringsL10n.t("Вызов $incId закрыт — маршрут очищен", "Incident $incId closed — route cleared")
                } else {
                    StringsL10n.t("Диспетчер снял вас с вызова $incId", "Dispatcher unassigned you from $incId")
                }
                Toast.makeText(mapView.context, msg, Toast.LENGTH_LONG).show()
            }
        }
        remoteReleasedListener = releasedCb
        stateStore.addRemoteReleasedListener(releasedCb)

        mainHandler.removeCallbacks(statusHeartbeat)
        mainHandler.postDelayed(statusHeartbeat, 3_000L)
        mainHandler.removeCallbacks(geofenceLoop)
        mainHandler.postDelayed(geofenceLoop, 5_000L)
    }

    override fun onStop() {
        mainHandler.removeCallbacks(statusHeartbeat)
        mainHandler.removeCallbacks(geofenceLoop)

        manDownMonitor?.stop()
        manDownMonitor = null

        radialMenu?.unregister()
        radialMenu = null

        remoteAssignedListener?.let { stateStore.removeRemoteAssignedListener(it) }
        remoteAssignedListener = null
        remoteReleasedListener?.let { stateStore.removeRemoteReleasedListener(it) }
        remoteReleasedListener = null

        hudStateListener?.let { stateStore.removeListener(it) }
        hudStateListener = null

        hudOverlay?.detach()
        hudOverlay = null

        dropDownReceiver?.let {
            AtakBroadcast.getInstance().unregisterReceiver(it)
            it.dispose()
        }
        dropDownReceiver = null

        cotBridge?.unregister()
        cotBridge = null

        offlineQueue?.close()
        offlineQueue = null

        toolbarItem?.let { uiService?.removeToolbarItem(it) }
    }

    private fun showManDownCountdown(mapView: MapView, bridge: DispatchCotBridge) {
        var cancelled = false
        val autoSosTask = Runnable {
            if (!cancelled) {
                val sos = stateStore.triggerSos(
                    creatorUid = bridge.deviceUid(),
                    callerCallsign = bridge.deviceCallsign(),
                    point = bridge.currentGeoPoint()
                )
                bridge.publishIncident(sos)
                bridge.publishSelfStatus()
                Toast.makeText(mapView.context, StringsL10n.t("MAN DOWN: SOS ОТПРАВЛЕН!", "MAN DOWN: SOS SENT!"), Toast.LENGTH_LONG).show()
            }
        }
        mainHandler.postDelayed(autoSosTask, 15_000L)
        try {
            AlertDialog.Builder(mapView.context)
                .setTitle(StringsL10n.t("MAN DOWN — НЕТ ДВИЖЕНИЯ", "MAN DOWN — NO MOTION"))
                .setMessage(StringsL10n.t("Автоматический SOS через 15 секунд!", "Automatic SOS in 15 seconds!"))
                .setCancelable(false)
                .setPositiveButton(StringsL10n.t("Я В ПОРЯДКЕ (ОТМЕНА)", "I AM OK (CANCEL)")) { _, _ ->
                    cancelled = true
                    mainHandler.removeCallbacks(autoSosTask)
                    manDownMonitor?.resetAlert()
                }
                .show()
        } catch (_: Throwable) {
            // If dialog cannot be shown, countdown still fires auto-SOS
        }
    }
}
