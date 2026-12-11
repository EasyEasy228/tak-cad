package com.takdispatch.atak.ui

import android.content.Context
import android.widget.Toast
import com.atakmap.android.maps.MapItem
import com.atakmap.android.maps.MapView
import com.atakmap.android.maps.PointMapItem
import com.atakmap.android.maps.Shape
import com.atakmap.android.menu.MapMenuButtonWidget
import com.atakmap.android.menu.MapMenuHandler
import com.atakmap.android.menu.MapMenuReceiver
import com.atakmap.android.menu.MapMenuWidget
import com.atakmap.coremap.maps.assets.Icon as AtakIcon
import com.takdispatch.atak.R
import com.takdispatch.atak.cot.DispatchCotBridge
import com.takdispatch.atak.state.DispatchStateStore
import com.takdispatch.core.models.GeoPoint
import com.takdispatch.core.models.IncidentPriority
import gov.tak.api.commons.graphics.IIcon
import gov.tak.api.widgets.IMapMenuButtonWidget
import gov.tak.platform.marshal.MarshalManager

/**
 * Adds a "Create Call" button into ATAK's radial menu for any marker, shape, or friendly unit (a-f-*),
 * linking the created incident dynamically via linked_uid.
 */
class RadialMenuIntegration(
    private val mapView: MapView,
    private val pluginContext: Context,
    private val stateStore: DispatchStateStore,
    private val cotBridge: DispatchCotBridge,
    private val onCallCreated: () -> Unit
) : MapMenuHandler {

    fun register() {
        MapMenuReceiver.getInstance()?.registerMapMenuHandler(this)
    }

    fun unregister() {
        MapMenuReceiver.getInstance()?.unregisterMapMenuHandler(this)
    }

    override fun updateMenu(item: MapItem?, menuWidget: MapMenuWidget?) {
        if (item == null || menuWidget == null) return
        val uid = item.uid?.takeIf { it.isNotBlank() } ?: return
        if (uid.startsWith("DISPATCH-")) return

        val point = extractGeoPoint(item) ?: return
        val label = item.title?.takeIf { it.isNotBlank() } ?: uid

        // Copy verified background & geometry from an existing sibling button so GLMapMenuButtonWidget never NPEs
        val template = menuWidget.childWidgets
            ?.filterIsInstance<MapMenuButtonWidget>()
            ?.firstOrNull { it.widgetBackground != null && it.widgetIcon != null }
            ?: return

        val bg = template.widgetBackground ?: return
        val icon: IIcon = runCatching {
            val uri = "android.resource://${pluginContext.packageName}/${R.drawable.ic_cad_toolbar}"
            AtakIcon.Builder()
                .setImageUri(0, uri)
                .setSize(32, 32)
                .setAnchor(16, 16)
                .build() as IIcon
        }.getOrNull() ?: template.widgetIcon ?: return

        runCatching {
            val btn = MapMenuButtonWidget(mapView.context).apply {
                setWidgetBackground(bg)
                setWidgetIcon(icon)
                setButtonSize(template.buttonSpan, template.buttonWidth)
                setOrientation(template.orientationAngle, template.orientationRadius)
                setOnButtonClickHandler(object : IMapMenuButtonWidget.OnButtonClickHandler {
                    override fun isSupported(target: Any?): Boolean = true
                    override fun performAction(target: Any?) {
                        val created = stateStore.createFieldCall(
                            category = "PATROL",
                            priority = IncidentPriority.NORMAL,
                            notes = "Цель: $label",
                            creatorUid = cotBridge.deviceUid(),
                            creatorCallsign = cotBridge.deviceCallsign(),
                            point = point,
                            linkedUid = uid
                        )
                        cotBridge.publishIncident(created)
                        MapMenuReceiver.getInstance()?.hideMenu()
                        Toast.makeText(
                            mapView.context,
                            "Создан вызов ${created.incident.id} ($label)",
                            Toast.LENGTH_SHORT
                        ).show()
                        onCallCreated()
                    }
                })
            }
            menuWidget.addWidget(btn)
            // Force MapMenuWidget to recalculate equal angular wedges for all N buttons
            val covered = if (menuWidget.coveredAngle > 0f) menuWidget.coveredAngle else 360f
            menuWidget.setCoveredAngle(covered)
        }
    }

    private fun extractGeoPoint(item: MapItem): GeoPoint? {
        return when (item) {
            is PointMapItem -> {
                val p = item.point
                if (p != null && p.isValid) GeoPoint(p.latitude, p.longitude, if (p.altitude.isNaN()) 0.0 else p.altitude)
                else null
            }
            is Shape -> {
                val p = item.center?.get()
                if (p != null && p.isValid) GeoPoint(p.latitude, p.longitude, if (p.altitude.isNaN()) 0.0 else p.altitude)
                else null
            }
            else -> null
        }
    }
}
