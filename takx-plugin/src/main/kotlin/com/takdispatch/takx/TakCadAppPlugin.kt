package com.takdispatch.takx

import com.atakmap.commoncommo.CoTMessageListener
import gov.tak.api.comms.commo.ICommonCommoManager
import gov.takx.api.annotation.InvokeOnEDT
import gov.takx.api.notification.INotificationService
import gov.takx.api.notification.Notification
import gov.takx.api.plugin.annotations.AppPlugin
import gov.takx.api.plugin.annotations.PluginDescriptor
import gov.takx.api.plugin.annotations.PluginSpecification
import gov.takx.api.plugin.app.AAppPlugin
import gov.takx.api.plugin.support.SupportedPlatformVersion
import gov.takx.api.ui.ComponentPosition
import gov.takx.api.ui.IUISpaceManager
import gov.takx.platform.ui.ComponentDescriptorBuilder
import jakarta.inject.Inject
import java.net.URL

@AppPlugin(
    spec = PluginSpecification(
        family = "com.takdispatch.takx",
        type = "TAK CAD App Plugin",
        version = "1.0.0",
        iconPath = "icons/tak-cad.png",
        minimumSupportedVersion = SupportedPlatformVersion.V5_8
    ),
    descriptor = PluginDescriptor(
        name = "TAK CAD",
        description = "Computer-Aided Dispatch (CoT) for TAKX",
        longDescription = "Cross-platform TAK CAD dispatcher strip and personnel roster over Cursor-on-Target (CoT) for ATAK, WinTAK, and TAKX."
    )
)
open class TakCadAppPlugin @Inject constructor(
    private val commonCommoManager: ICommonCommoManager?,
    private val uiSpaceManager: IUISpaceManager?,
    private val notificationService: INotificationService?
) : AAppPlugin() {

    // Non-private no-arg constructor required by JBoss Weld CDI client proxy
    protected constructor() : this(null, null, null)

    companion object {
        @JvmField
        val ICON_URL: URL? = TakCadAppPlugin::class.java.classLoader.getResource("icons/tak-cad.png")
    }

    private val store = TakxDispatchStore(
        onPublishCot = { xml ->
            runCatching { commonCommoManager?.broadcastCoT(xml) }
        },
        onEmergencyAlert = { evt ->
            runCatching {
                notificationService?.show(
                    Notification("SOS: ${evt.incident.id} (${evt.incident.category}) — ${evt.incident.notes ?: ""}", Notification.Type.Error)
                )
            }
        }
    )

    private val cotListener = CoTMessageListener { cotMessage, _ ->
        if (!cotMessage.isNullOrBlank()) {
            store.ingestCotXml(cotMessage)
        }
    }

    private var panel: TakCadPanel? = null

    @InvokeOnEDT
    override fun start() {
        commonCommoManager?.addCotMessageListener(cotListener)

        if (panel == null) {
            val ui = uiSpaceManager ?: return
            val cadPanel = TakCadPanel(store)
            val descriptor = ComponentDescriptorBuilder(cadPanel, "TAK CAD")
                .setTooltipText("TAK CAD — Панель диспетчера (CoT)")
                .setComponentPosition(ComponentPosition.BOTTOM)
                .setToolbarButtonVisible(true)
                .setCloseable(false)
                .apply {
                    if (ICON_URL != null) setIcon(ICON_URL)
                }
                .build()
            ui.addComponent(descriptor, cadPanel)
            ui.showComponent(cadPanel)
            panel = cadPanel
        }
    }

    @InvokeOnEDT
    override fun stop() {
        commonCommoManager?.removeCotMessageListener(cotListener)
        panel?.let { p ->
            runCatching { uiSpaceManager?.removeComponent(p) }
            p.disposePanel()
        }
        panel = null
    }

    @InvokeOnEDT
    override fun shutdown() {
        stop()
    }
}
