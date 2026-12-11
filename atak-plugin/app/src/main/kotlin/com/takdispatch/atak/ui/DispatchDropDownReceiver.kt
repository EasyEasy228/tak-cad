package com.takdispatch.atak.ui

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.*
import com.atakmap.android.dropdown.DropDown
import com.atakmap.android.dropdown.DropDownReceiver
import com.atakmap.android.maps.MapView
import com.takdispatch.atak.R
import com.takdispatch.atak.cot.DispatchCotBridge
import com.takdispatch.atak.i18n.StringsL10n
import com.takdispatch.atak.media.PhotoCompressor
import com.takdispatch.atak.sensor.ManDownMonitor
import com.takdispatch.atak.state.DispatchSnapshot
import com.takdispatch.atak.state.DispatchStateStore
import com.takdispatch.core.logic.EtaCalculator
import com.takdispatch.core.models.IncidentCotEvent
import com.takdispatch.core.models.IncidentPriority
import com.takdispatch.core.models.IncidentState
import java.io.File
import java.util.Locale

/**
 * Glove-friendly side panel (DropDownReceiver) with <= 4-5 interactive controls per tab:
 * 1) Active Incident: stage button (Принять / На месте / Завершить), Route button, 3 quick reports
 * 2) Open Calls: prioritized list with 1-tap self-assign
 * 3) Create Call: category, priority, notes, submit
 */
class DispatchDropDownReceiver(
    mapView: MapView,
    private val pluginContext: Context,
    private val stateStore: DispatchStateStore,
    private val cotBridge: DispatchCotBridge,
    private val manDownMonitor: ManDownMonitor? = null,
    private val onLanguageChanged: (() -> Unit)? = null
) : DropDownReceiver(mapView), DropDown.OnStateListener {

    companion object {
        const val SHOW_PLUGIN = "com.takdispatch.atak.SHOW_DISPATCH"
    }

    enum class Tab { ACTIVE, OPEN_CALLS, CREATE, DISPATCHER }

    private val isTabletMode: Boolean
        get() = mapView.context.resources.configuration.smallestScreenWidthDp >= 600

    private val mainHandler = Handler(Looper.getMainLooper())
    private var currentTab: Tab = Tab.ACTIVE
    private var rootView: LinearLayout? = null
    private var contentContainer: FrameLayout? = null
    private var tabActiveBtn: Button? = null
    private var tabOpenBtn: Button? = null
    private var tabCreateBtn: Button? = null
    private var tabDispatcherBtn: Button? = null
    private var latestSnapshot: DispatchSnapshot = stateStore.snapshot()

    private val stateListener: (DispatchSnapshot) -> Unit = { snap ->
        latestSnapshot = snap
        mainHandler.post {
            if (isVisible) renderCurrentTab()
        }
    }

    init {
        stateStore.addListener(stateListener)
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == SHOW_PLUGIN) {
            showPanel(Tab.ACTIVE)
        }
    }

    fun showPanel(initialTab: Tab? = null) {
        mainHandler.post {
            if (initialTab != null) currentTab = initialTab
            val view = rootView ?: buildRootView().also { rootView = it }
            renderCurrentTab()
            if (!isVisible) {
                showDropDown(view, HALF_WIDTH, FULL_HEIGHT, FULL_WIDTH, HALF_HEIGHT, false, this)
            }
        }
    }

    fun showActiveIncidentTab() = showPanel(Tab.ACTIVE)

    override fun disposeImpl() {
        stateStore.removeListener(stateListener)
    }

    override fun onDropDownSelectionRemoved() {}
    override fun onDropDownVisible(v: Boolean) {
        if (v) renderCurrentTab()
    }
    override fun onDropDownSizeChanged(width: Double, height: Double) {}
    override fun onDropDownClose() {}

    private fun buildRootView(): LinearLayout {
        val ctx = mapView.context
        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#14191F"))
            setPadding(dp(ctx, 12), dp(ctx, 12), dp(ctx, 12), dp(ctx, 12))
        }

        val headerRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(ctx, 8) }
        }
        val title = TextView(ctx).apply {
            text = "TAK CAD"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER_VERTICAL
            setStartIcon(this, R.drawable.ic_cad_shield, null, 20)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val meshBtn = Button(ctx).apply {
            text = "MESH"
            setTextColor(Color.parseColor("#E6EDF3"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            typeface = Typeface.DEFAULT_BOLD
            setStartIcon(this, R.drawable.ic_cad_radio, Color.parseColor("#E6EDF3"), 13)
            background = roundedBg(Color.parseColor("#202836"), dp(ctx, 5).toFloat(), Color.parseColor("#2E3A4D"))
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(ctx, 32)).apply { rightMargin = dp(ctx, 4) }
            setPadding(dp(ctx, 8), 0, dp(ctx, 8), 0)
            setOnClickListener {
                cotBridge.compactMeshMode = !cotBridge.compactMeshMode
                background = roundedBg(
                    Color.parseColor(if (cotBridge.compactMeshMode) "#B45309" else "#202836"),
                    dp(ctx, 5).toFloat(),
                    Color.parseColor(if (cotBridge.compactMeshMode) "#F59E0B" else "#2E3A4D")
                )
            }
        }
        val manDownBtn = Button(ctx).apply {
            text = "MD"
            setTextColor(Color.parseColor("#E6EDF3"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            typeface = Typeface.DEFAULT_BOLD
            setStartIcon(this, R.drawable.ic_cad_mandown, Color.parseColor("#E6EDF3"), 13)
            background = roundedBg(Color.parseColor("#202836"), dp(ctx, 5).toFloat(), Color.parseColor("#2E3A4D"))
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(ctx, 32)).apply { rightMargin = dp(ctx, 4) }
            setPadding(dp(ctx, 8), 0, dp(ctx, 8), 0)
            setOnClickListener {
                val md = manDownMonitor ?: return@setOnClickListener
                val on = md.setEnabled(!md.isEnabled)
                background = roundedBg(
                    Color.parseColor(if (on) "#B91C1C" else "#202836"),
                    dp(ctx, 5).toFloat(),
                    Color.parseColor(if (on) "#EF4444" else "#2E3A4D")
                )
                Toast.makeText(ctx, if (on) StringsL10n.t("Man Down ВКЛ (60с)", "Man Down ON (60s)") else StringsL10n.t("Man Down ВЫКЛ", "Man Down OFF"), Toast.LENGTH_SHORT).show()
            }
        }
        val langBtn = Button(ctx).apply {
            text = if (StringsL10n.isRussian) "RU/EN" else "EN/RU"
            setTextColor(Color.parseColor("#E6EDF3"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            typeface = Typeface.DEFAULT_BOLD
            background = roundedBg(Color.parseColor("#202836"), dp(ctx, 5).toFloat(), Color.parseColor("#3B82F6"))
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(ctx, 32))
            setPadding(dp(ctx, 8), 0, dp(ctx, 8), 0)
            setOnClickListener {
                StringsL10n.toggle(ctx)
                text = if (StringsL10n.isRussian) "RU/EN" else "EN/RU"
                onLanguageChanged?.invoke()
                renderCurrentTab()
            }
        }
        headerRow.addView(title)
        headerRow.addView(meshBtn)
        headerRow.addView(manDownBtn)
        headerRow.addView(langBtn)
        root.addView(headerRow)

        val tabRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(ctx, 10) }
        }

        tabActiveBtn = makeTabButton(ctx, "Инцидент") { currentTab = Tab.ACTIVE; renderCurrentTab() }
        tabOpenBtn = makeTabButton(ctx, "Вызовы") { currentTab = Tab.OPEN_CALLS; renderCurrentTab() }
        tabCreateBtn = makeTabButton(ctx, "Создать") { currentTab = Tab.CREATE; renderCurrentTab() }

        tabRow.addView(tabActiveBtn)
        tabRow.addView(tabOpenBtn)
        tabRow.addView(tabCreateBtn)
        if (isTabletMode) {
            tabDispatcherBtn = makeTabButton(ctx, "Диспетчер") { currentTab = Tab.DISPATCHER; renderCurrentTab() }
            tabRow.addView(tabDispatcherBtn)
        }
        root.addView(tabRow)

        val content = FrameLayout(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }
        contentContainer = content
        root.addView(content)

        return root
    }

    private fun renderCurrentTab() {
        updateTabStyles()
        val container = contentContainer ?: return
        container.removeAllViews()

        val view = when (currentTab) {
            Tab.ACTIVE -> buildActiveIncidentView()
            Tab.OPEN_CALLS -> buildOpenCallsView()
            Tab.CREATE -> buildCreateCallView()
            Tab.DISPATCHER -> buildTabletDispatcherView()
        }
        container.addView(view)
    }

    private fun updateTabStyles() {
        val ctx = mapView.context
        fun style(btn: Button?, active: Boolean) {
            btn ?: return
            btn.background = roundedBg(
                if (active) Color.parseColor("#21262D") else Color.parseColor("#161B22"),
                dp(ctx, 6).toFloat(),
                if (active) Color.parseColor("#58A6FF") else Color.parseColor("#30363D")
            )
            btn.setTextColor(if (active) Color.parseColor("#E6EDF3") else Color.parseColor("#8B949E"))
        }
        style(tabActiveBtn, currentTab == Tab.ACTIVE)
        style(tabOpenBtn, currentTab == Tab.OPEN_CALLS)
        style(tabCreateBtn, currentTab == Tab.CREATE)
        style(tabDispatcherBtn, currentTab == Tab.DISPATCHER)
        tabActiveBtn?.text = StringsL10n.t("Инцидент", "Incident")
        tabOpenBtn?.text = "${StringsL10n.t("Вызовы", "Calls")} (${latestSnapshot.openIncidents.size})"
        tabCreateBtn?.text = StringsL10n.t("Создать", "Create")
        tabDispatcherBtn?.text = StringsL10n.t("Диспетчер", "Dispatch")
    }

    private fun buildActiveIncidentView(): View {
        val ctx = mapView.context
        val scroll = ScrollView(ctx)
        val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(col)

        val active = latestSnapshot.activeIncident
        if (active == null) {
            col.addView(TextView(ctx).apply {
                text = "Нет активного инцидента.\nВыберите вызов во вкладке «Вызовы» или создайте новый."
                setTextColor(Color.parseColor("#B0BEC5"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                setPadding(0, dp(ctx, 20), 0, dp(ctx, 20))
            })
            col.addView(makeActionButton(ctx, "ОТКРЫТЬ СПИСОК ВЫЗОВОВ", Color.parseColor("#1E88E5")) {
                currentTab = Tab.OPEN_CALLS
                renderCurrentTab()
            })
            return scroll
        }

        val distMeters = cotBridge.distanceMetersTo(active.point)
        val distText = distMeters?.let { formatDistance(it) } ?: "—"
        val etaText = distMeters?.let { EtaCalculator.formatEta(EtaCalculator.estimateSeconds(it), StringsL10n.isRussian) } ?: "—"
        val header = TextView(ctx).apply {
            text = "${active.incident.id} • ${active.incident.category} [${active.incident.priority.wire}]"
            setTextColor(priorityColor(active.incident.priority))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            typeface = Typeface.DEFAULT_BOLD
        }
        val meta = TextView(ctx).apply {
            text = "${StringsL10n.t("Статус", "State")}: ${stateLabel(active.incident.state)}  |  $distText  |  ETA $etaText"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setPadding(0, dp(ctx, 4), 0, dp(ctx, 8))
        }
        val notes = TextView(ctx).apply {
            text = active.incident.notes ?: "Без описания"
            setTextColor(Color.parseColor("#CFD8DC"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setPadding(dp(ctx, 10), dp(ctx, 10), dp(ctx, 10), dp(ctx, 10))
            background = roundedBg(Color.parseColor("#1E262E"), dp(ctx, 8).toFloat())
        }
        col.addView(header)
        col.addView(meta)
        col.addView(notes)

        // Squad / assigned crew roster on this incident + latest dispatcher logs
        val myUid = cotBridge.deviceUid()
        if (active.incident.assignedUnits.isNotEmpty()) {
            val knownUnits = stateStore.snapshot().units
            val crewNames = active.incident.assignedUnits.map { uid ->
                val cs = knownUnits.firstOrNull { it.uid == uid }?.callsign ?: uid
                if (uid == myUid) "$cs (${StringsL10n.t("ВЫ", "YOU")})" else cs
            }
            val crewView = TextView(ctx).apply {
                text = "${StringsL10n.t("Отряд / Экипажи", "Squad / Crew")} (${crewNames.size}): ${crewNames.joinToString(", ")}"
                setTextColor(Color.parseColor("#93C5FD"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setPadding(dp(ctx, 8), dp(ctx, 6), dp(ctx, 8), dp(ctx, 6))
                background = roundedBg(Color.parseColor("#141A26"), dp(ctx, 6).toFloat(), Color.parseColor("#263244"))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(ctx, 6) }
            }
            col.addView(crewView)
        }
        if (active.incident.logs.isNotEmpty()) {
            val recentLogs = active.incident.logs.takeLast(2).joinToString("\n") { "• ${it.unit}: ${it.text}" }
            val logView = TextView(ctx).apply {
                text = recentLogs
                setTextColor(Color.parseColor("#9BAAC0"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setPadding(dp(ctx, 8), dp(ctx, 6), dp(ctx, 8), dp(ctx, 6))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(ctx, 4) }
            }
            col.addView(logView)
        }

        // Control 1: Single contextual stage button (Принять -> На месте -> Завершить)
        when (active.incident.state) {
            IncidentState.PENDING, IncidentState.UNVERIFIED -> {
                col.addView(makeActionButton(ctx, "ПРИНЯТЬ ВЫЗОВ", Color.parseColor("#2E7D32")) {
                    stateStore.acceptIncident(active.incident.id, cotBridge.deviceUid(), cotBridge.deviceCallsign())?.let {
                        cotBridge.publishIncident(it)
                        cotBridge.publishSelfStatus()
                        cotBridge.launchNativeRoute(it)
                    }
                })
            }
            IncidentState.EN_ROUTE -> {
                col.addView(makeActionButton(ctx, "НА МЕСТЕ (ON SCENE)", Color.parseColor("#EF6C00")) {
                    stateStore.markOnScene(active.incident.id, cotBridge.deviceCallsign())?.let {
                        cotBridge.publishIncident(it)
                    }
                })
            }
            IncidentState.ON_SCENE -> {
                col.addView(makeActionButton(ctx, "ЗАВЕРШИТЬ ИНЦИДЕНТ", Color.parseColor("#37474F")) {
                    stateStore.closeIncident(active.incident.id, cotBridge.deviceCallsign())?.let {
                        cotBridge.publishIncident(it)
                        cotBridge.publishSelfStatus()
                    }
                })
            }
            IncidentState.CLOSED -> {}
        }

        // Control 2: Native ATAK Route + Attach latest compressed photo (<=1024px)
        val utilRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(ctx, 8) }
        }
        val routeBtn = Button(ctx).apply {
            text = "МАРШРУТ"
            setTextColor(Color.parseColor("#E6EDF3"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.DEFAULT_BOLD
            setStartIcon(this, R.drawable.ic_cad_route, Color.parseColor("#38BDF8"), 16)
            setPadding(dp(ctx, 12), 0, dp(ctx, 12), 0)
            background = roundedBg(Color.parseColor("#161B22"), dp(ctx, 6).toFloat(), Color.parseColor("#0277BD"))
            layoutParams = LinearLayout.LayoutParams(0, dp(ctx, 48), 1f).apply { rightMargin = dp(ctx, 6) }
            setOnClickListener {
                val ok = cotBridge.launchNativeRoute(active)
                if (!ok) {
                    Toast.makeText(ctx, "Не удалось запустить маршрут ATAK", Toast.LENGTH_SHORT).show()
                }
            }
        }
        val photoBtn = Button(ctx).apply {
            text = "ФОТО (${active.incident.attachments.size})"
            setTextColor(Color.parseColor("#E6EDF3"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.DEFAULT_BOLD
            setStartIcon(this, R.drawable.ic_cad_camera, Color.parseColor("#60A5FA"), 16)
            setPadding(dp(ctx, 12), 0, dp(ctx, 12), 0)
            background = roundedBg(Color.parseColor("#161B22"), dp(ctx, 6).toFloat(), Color.parseColor("#3B82F6"))
            layoutParams = LinearLayout.LayoutParams(0, dp(ctx, 48), 1f)
            setOnClickListener {
                attachLatestPhotoToIncident(ctx, active.incident.id)
            }
        }
        utilRow.addView(routeBtn)
        utilRow.addView(photoBtn)
        col.addView(utilRow)

        // Controls 3-5: Quick reports (Контакт / Нужна помощь / Чисто)
        val reportsRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(ctx, 10) }
        }
        listOf(
            Triple("КОНТАКТ", "#B62324", R.drawable.ic_cad_target),
            Triple("ПОМОЩЬ", "#9E6A03", R.drawable.ic_cad_sos),
            Triple("ЧИСТО", "#2EA043", R.drawable.ic_cad_check)
        ).forEach { (label, borderHex, iconRes) ->
            val btn = Button(ctx).apply {
                text = label
                setTextColor(Color.parseColor("#E6EDF3"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                typeface = Typeface.DEFAULT_BOLD
                minHeight = dp(ctx, 48)
                setStartIcon(this, iconRes, Color.parseColor(borderHex), 14)
                setPadding(dp(ctx, 8), 0, dp(ctx, 8), 0)
                background = roundedBg(Color.parseColor("#161B22"), dp(ctx, 6).toFloat(), Color.parseColor(borderHex))
                layoutParams = LinearLayout.LayoutParams(0, dp(ctx, 48), 1f).apply {
                    rightMargin = dp(ctx, 4)
                }
                setOnClickListener {
                    stateStore.addQuickReport(active.incident.id, cotBridge.deviceCallsign(), label)?.let {
                        cotBridge.publishIncident(it)
                        Toast.makeText(ctx, "Доклад отправлен: $label", Toast.LENGTH_SHORT).show()
                    }
                }
            }
            reportsRow.addView(btn)
        }
        col.addView(reportsRow)

        return scroll
    }

    private fun buildOpenCallsView(): View {
        val ctx = mapView.context
        val scroll = ScrollView(ctx)
        val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(col)

        val open = latestSnapshot.openIncidents
        if (open.isEmpty()) {
            col.addView(TextView(ctx).apply {
                text = "Открытых вызовов нет."
                setTextColor(Color.parseColor("#B0BEC5"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                setPadding(0, dp(ctx, 20), 0, 0)
            })
            return scroll
        }

        for (evt in open) {
            val card = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(ctx, 10), dp(ctx, 10), dp(ctx, 10), dp(ctx, 10))
                background = roundedBg(Color.parseColor("#1E262E"), dp(ctx, 8).toFloat(), priorityColor(evt.incident.priority))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(ctx, 8) }
            }

            val dist = cotBridge.distanceMetersTo(evt.point)?.let { formatDistance(it) } ?: "—"
            card.addView(TextView(ctx).apply {
                text = "${evt.incident.id} • ${evt.incident.category} (${stateLabel(evt.incident.state)})"
                setTextColor(priorityColor(evt.incident.priority))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                typeface = Typeface.DEFAULT_BOLD
            })
            card.addView(TextView(ctx).apply {
                text = "${evt.incident.notes ?: "Без описания"}  |  $dist"
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setPadding(0, dp(ctx, 4), 0, dp(ctx, 6))
            })

            val myUid = cotBridge.deviceUid()
            val isMine = evt.incident.assignedUnits.contains(myUid)
            when {
                isMine -> {
                    card.addView(makeActionButton(ctx, "ОТКРЫТЬ (ВЫ НАЗНАЧЕНЫ)", Color.parseColor("#EF6C00")) {
                        currentTab = Tab.ACTIVE
                        renderCurrentTab()
                    })
                }
                evt.incident.assignedUnits.isNotEmpty() -> {
                    card.addView(makeActionButton(ctx, "ПРИСОЕДИНИТЬСЯ", Color.parseColor("#0277BD")) {
                        stateStore.acceptIncident(evt.incident.id, myUid, cotBridge.deviceCallsign())?.let {
                            cotBridge.publishIncident(it)
                            cotBridge.publishSelfStatus()
                            cotBridge.launchNativeRoute(it)
                            currentTab = Tab.ACTIVE
                            renderCurrentTab()
                        }
                    })
                }
                else -> {
                    card.addView(makeActionButton(ctx, "ПРИНЯТЬ", Color.parseColor("#2E7D32")) {
                        stateStore.acceptIncident(evt.incident.id, myUid, cotBridge.deviceCallsign())?.let {
                            cotBridge.publishIncident(it)
                            cotBridge.publishSelfStatus()
                            cotBridge.launchNativeRoute(it)
                            currentTab = Tab.ACTIVE
                            renderCurrentTab()
                        }
                    })
                }
            }
            col.addView(card)
        }

        return scroll
    }

    private fun buildCreateCallView(): View {
        val ctx = mapView.context
        val scroll = ScrollView(ctx)
        val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(col)

        val categories = listOf("PATROL", "CONTACT", "MEDEVAC", "RESCUE", "OTHER")
        var selectedCategory = categories[0]
        val catButtons = mutableListOf<Button>()

        fun refreshCategoryPills() {
            catButtons.forEachIndexed { idx, btn ->
                val active = categories[idx] == selectedCategory
                btn.background = roundedBg(
                    if (active) Color.parseColor("#3B82F6") else Color.parseColor("#202836"),
                    dp(ctx, 6).toFloat(),
                    if (active) Color.parseColor("#60A5FA") else Color.parseColor("#2E3A4D")
                )
                btn.setTextColor(if (active) Color.WHITE else Color.parseColor("#9BAAC0"))
            }
        }

        val catRow1 = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(ctx, 6) }
        }
        val catRow2 = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        categories.forEachIndexed { idx, cat ->
            val btn = Button(ctx).apply {
                text = cat
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                typeface = Typeface.DEFAULT_BOLD
                layoutParams = LinearLayout.LayoutParams(0, dp(ctx, 44), 1f).apply {
                    rightMargin = dp(ctx, 6)
                }
                setOnClickListener {
                    selectedCategory = cat
                    refreshCategoryPills()
                }
            }
            catButtons.add(btn)
            if (idx < 3) catRow1.addView(btn) else catRow2.addView(btn)
        }
        refreshCategoryPills()

        val priorities = listOf(
            IncidentPriority.NORMAL to StringsL10n.t("ОБЫЧНЫЙ", "NORMAL"),
            IncidentPriority.URGENT to StringsL10n.t("СРОЧНЫЙ", "URGENT")
        )
        var selectedPriority = IncidentPriority.NORMAL
        val prioButtons = mutableListOf<Button>()

        // Target location mode: Self GPS vs Recent User Markers / Map Center
        var useMapTarget = false
        var selectedMarker: com.takdispatch.atak.cot.RecentMapMarker? = null
        val targetButtons = mutableListOf<Button>()
        val targetInfoLabel = TextView(ctx).apply {
            setTextColor(Color.parseColor("#93C5FD"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(0, dp(ctx, 4), 0, dp(ctx, 4))
        }
        val markerListBox = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(ctx, 6) }
        }

        fun formatAge(tsMs: Long): String {
            if (tsMs <= 0L) return ""
            val sec = ((System.currentTimeMillis() - tsMs) / 1000L).coerceAtLeast(0L)
            return when {
                sec < 60 -> StringsL10n.t("${sec}с назад", "${sec}s ago")
                sec < 3600 -> StringsL10n.t("${sec / 60}м назад", "${sec / 60}m ago")
                else -> StringsL10n.t("${sec / 3600}ч назад", "${sec / 3600}h ago")
            }
        }

        fun resolveTarget(): Pair<com.takdispatch.core.models.GeoPoint, String?> {
            if (!useMapTarget) {
                return cotBridge.currentGeoPoint() to null
            }
            selectedMarker?.let { m ->
                return m.point to m.uid
            }
            val center = mapView.centerPoint?.get()
            return if (center != null && center.isValid) {
                com.takdispatch.core.models.GeoPoint(center.latitude, center.longitude, if (center.altitude.isNaN()) 0.0 else center.altitude) to null
            } else {
                cotBridge.currentGeoPoint() to null
            }
        }

        fun rebuildMarkerPicker() {
            markerListBox.removeAllViews()
            if (!useMapTarget) {
                markerListBox.visibility = View.GONE
                return
            }
            markerListBox.visibility = View.VISIBLE
            val markers = cotBridge.listRecentUserMarkers(10)

            // Option 0: Map Center
            val centerBtn = Button(ctx).apply {
                val active = selectedMarker == null
                text = StringsL10n.t("⊕ ЦЕНТР КАРТЫ", "⊕ MAP CENTER")
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(if (active) Color.WHITE else Color.parseColor("#9BAAC0"))
                background = roundedBg(
                    if (active) Color.parseColor("#1E3A5F") else Color.parseColor("#141A26"),
                    dp(ctx, 6).toFloat(),
                    if (active) Color.parseColor("#3B82F6") else Color.parseColor("#2E3A4D")
                )
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    dp(ctx, 40)
                ).apply { bottomMargin = dp(ctx, 4) }
                setOnClickListener {
                    selectedMarker = null
                    rebuildMarkerPicker()
                }
            }
            markerListBox.addView(centerBtn)

            if (markers.isEmpty()) {
                markerListBox.addView(TextView(ctx).apply {
                    text = StringsL10n.t("Нет пользовательских меток на карте", "No user markers on map")
                    setTextColor(Color.parseColor("#7D8FA8"))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    setPadding(dp(ctx, 4), dp(ctx, 4), dp(ctx, 4), dp(ctx, 4))
                })
            } else {
                for (m in markers) {
                    val active = selectedMarker?.uid == m.uid
                    val distStr = m.distanceMeters?.let {
                        if (it >= 1000.0) String.format(Locale.US, "%.1f км", it / 1000.0)
                        else String.format(Locale.US, "%.0f м", it)
                    } ?: ""
                    val ageStr = formatAge(m.timestampMs)
                    val metaSuffix = listOf(ageStr, distStr).filter { it.isNotBlank() }.joinToString(" • ")
                    val btn = Button(ctx).apply {
                        text = if (metaSuffix.isNotBlank()) "📍 ${m.title} ($metaSuffix)" else "📍 ${m.title}"
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                        isAllCaps = false
                        setTextColor(if (active) Color.WHITE else Color.parseColor("#CFD8DC"))
                        background = roundedBg(
                            if (active) Color.parseColor("#1E3A5F") else Color.parseColor("#141A26"),
                            dp(ctx, 6).toFloat(),
                            if (active) Color.parseColor("#3B82F6") else Color.parseColor("#2E3A4D")
                        )
                        layoutParams = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            dp(ctx, 42)
                        ).apply { bottomMargin = dp(ctx, 4) }
                        setOnClickListener {
                            selectedMarker = m
                            rebuildMarkerPicker()
                        }
                    }
                    markerListBox.addView(btn)
                }
            }

            val (pt, linkedUid) = resolveTarget()
            targetInfoLabel.text = if (linkedUid != null) {
                "${StringsL10n.t("Выбрана метка", "Selected marker")}: ${selectedMarker?.title ?: linkedUid} (${String.format(Locale.US, "%.5f, %.5f", pt.lat, pt.lon)})"
            } else {
                "${StringsL10n.t("Центр карты", "Map center")}: ${String.format(Locale.US, "%.5f, %.5f", pt.lat, pt.lon)}"
            }
        }

        fun refreshTargetPills() {
            val (pt, linkedUid) = resolveTarget()
            targetInfoLabel.text = if (!useMapTarget) {
                "${StringsL10n.t("Моя позиция", "My GPS")}: ${String.format(Locale.US, "%.5f, %.5f", pt.lat, pt.lon)}"
            } else if (linkedUid != null) {
                "${StringsL10n.t("Выбрана метка", "Selected marker")}: ${selectedMarker?.title ?: linkedUid} (${String.format(Locale.US, "%.5f, %.5f", pt.lat, pt.lon)})"
            } else {
                "${StringsL10n.t("Центр карты", "Map center")}: ${String.format(Locale.US, "%.5f, %.5f", pt.lat, pt.lon)}"
            }
            targetButtons.forEachIndexed { idx, btn ->
                val active = (idx == 1) == useMapTarget
                btn.background = roundedBg(
                    if (active) Color.parseColor("#3B82F6") else Color.parseColor("#202836"),
                    dp(ctx, 6).toFloat(),
                    if (active) Color.parseColor("#60A5FA") else Color.parseColor("#2E3A4D")
                )
                btn.setTextColor(if (active) Color.WHITE else Color.parseColor("#9BAAC0"))
            }
            rebuildMarkerPicker()
        }

        val targetRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        listOf(
            StringsL10n.t("НА СЕБЯ (GPS)", "MY GPS"),
            StringsL10n.t("ПО МЕТКЕ / КАРТЕ", "MARKER / MAP")
        ).forEachIndexed { idx, title ->
            val btn = Button(ctx).apply {
                text = title
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                typeface = Typeface.DEFAULT_BOLD
                layoutParams = LinearLayout.LayoutParams(0, dp(ctx, 44), 1f).apply {
                    if (idx == 0) rightMargin = dp(ctx, 6)
                }
                setOnClickListener {
                    useMapTarget = (idx == 1)
                    refreshTargetPills()
                }
            }
            targetButtons.add(btn)
            targetRow.addView(btn)
        }
        refreshTargetPills()

        fun refreshPriorityPills() {
            prioButtons.forEachIndexed { idx, btn ->
                val prio = priorities[idx].first
                val active = prio == selectedPriority
                val activeBg = if (prio == IncidentPriority.URGENT) "#B45309" else "#3B82F6"
                val activeBorder = if (prio == IncidentPriority.URGENT) "#F59E0B" else "#60A5FA"
                btn.background = roundedBg(
                    if (active) Color.parseColor(activeBg) else Color.parseColor("#202836"),
                    dp(ctx, 6).toFloat(),
                    if (active) Color.parseColor(activeBorder) else Color.parseColor("#2E3A4D")
                )
                btn.setTextColor(if (active) Color.WHITE else Color.parseColor("#9BAAC0"))
            }
        }

        val prioRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        priorities.forEach { (prio, title) ->
            val btn = Button(ctx).apply {
                text = title
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                typeface = Typeface.DEFAULT_BOLD
                layoutParams = LinearLayout.LayoutParams(0, dp(ctx, 44), 1f).apply {
                    rightMargin = dp(ctx, 6)
                }
                setOnClickListener {
                    selectedPriority = prio
                    refreshPriorityPills()
                }
            }
            prioButtons.add(btn)
            prioRow.addView(btn)
        }
        refreshPriorityPills()

        val notesInput = EditText(ctx).apply {
            hint = "Описание ситуации..."
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#6E8099"))
            minHeight = dp(ctx, 76)
            gravity = Gravity.TOP or Gravity.START
            background = roundedBg(Color.parseColor("#141A26"), dp(ctx, 6).toFloat(), Color.parseColor("#2E3A4D"))
            setPadding(dp(ctx, 10), dp(ctx, 10), dp(ctx, 10), dp(ctx, 10))
        }

        col.addView(label(ctx, StringsL10n.t("МЕСТО ВЫЗОВА", "CALL LOCATION")))
        col.addView(targetRow)
        col.addView(targetInfoLabel)
        col.addView(markerListBox)
        col.addView(label(ctx, StringsL10n.t("КАТЕГОРИЯ", "CATEGORY")))
        col.addView(catRow1)
        col.addView(catRow2)
        col.addView(label(ctx, StringsL10n.t("ПРИОРИТЕТ", "PRIORITY")))
        col.addView(prioRow)
        col.addView(label(ctx, StringsL10n.t("ОПИСАНИЕ", "DESCRIPTION")))
        col.addView(notesInput)

        col.addView(makeActionButton(ctx, StringsL10n.t("ОТПРАВИТЬ ЗАЯВКУ", "SUBMIT CALL"), Color.parseColor("#3B82F6")) {
            val (pt, linkedUid) = resolveTarget()
            val created = stateStore.createFieldCall(
                category = selectedCategory,
                priority = selectedPriority,
                notes = notesInput.text.toString().trim(),
                creatorUid = cotBridge.deviceUid(),
                creatorCallsign = cotBridge.deviceCallsign(),
                point = pt,
                linkedUid = linkedUid
            )
            cotBridge.publishIncident(created)
            Toast.makeText(ctx, "${StringsL10n.t("Заявка отправлена", "Call submitted")}: ${created.incident.id}", Toast.LENGTH_SHORT).show()
            currentTab = Tab.OPEN_CALLS
            renderCurrentTab()
        })

        return scroll
    }

    private fun buildTabletDispatcherView(): View {
        val ctx = mapView.context
        val scroll = ScrollView(ctx)
        val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(col)

        col.addView(label(ctx, "ПРЕМОДЕРАЦИЯ ЗАЯВОК"))
        val unverified = latestSnapshot.openIncidents.filter { it.incident.state == IncidentState.UNVERIFIED }
        if (unverified.isEmpty()) {
            col.addView(TextView(ctx).apply {
                text = "Нет заявок на проверке."
                setTextColor(Color.parseColor("#8B949E"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            })
        } else {
            for (evt in unverified) {
                val card = LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(ctx, 10), dp(ctx, 8), dp(ctx, 10), dp(ctx, 8))
                    background = roundedBg(Color.parseColor("#141A26"), dp(ctx, 6).toFloat(), Color.parseColor("#A855F7"))
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = dp(ctx, 8) }
                }
                card.addView(TextView(ctx).apply {
                    text = "${evt.incident.id} • ${evt.incident.category} — ${evt.incident.notes ?: "Без описания"}"
                    setTextColor(Color.WHITE)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                    typeface = Typeface.DEFAULT_BOLD
                })
                val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
                val approveBtn = Button(ctx).apply {
                    text = "ПОДТВЕРДИТЬ"
                    setTextColor(Color.WHITE)
                    background = roundedBg(Color.parseColor("#13251B"), dp(ctx, 6).toFloat(), Color.parseColor("#2EA043"))
                    layoutParams = LinearLayout.LayoutParams(0, dp(ctx, 44), 1f).apply { rightMargin = dp(ctx, 6) }
                    setOnClickListener {
                        stateStore.approveIncident(evt.incident.id, cotBridge.deviceCallsign())?.let {
                            cotBridge.publishIncident(it)
                        }
                    }
                }
                val rejectBtn = Button(ctx).apply {
                    text = "ОТКЛОНИТЬ"
                    setTextColor(Color.WHITE)
                    background = roundedBg(Color.parseColor("#261316"), dp(ctx, 6).toFloat(), Color.parseColor("#B62324"))
                    layoutParams = LinearLayout.LayoutParams(0, dp(ctx, 44), 1f)
                    setOnClickListener {
                        stateStore.rejectIncident(evt.incident.id, cotBridge.deviceCallsign())?.let {
                            cotBridge.publishIncident(it)
                        }
                    }
                }
                row.addView(approveBtn)
                row.addView(rejectBtn)
                card.addView(row)
                col.addView(card)
            }
        }

        col.addView(label(ctx, "ЛИЧНЫЙ СОСТАВ (${latestSnapshot.units.size})"))
        for (u in latestSnapshot.units) {
            col.addView(TextView(ctx).apply {
                text = "${u.callsign ?: u.uid}  |  ${u.dispatchUnit.status.wire}  |  АКБ ${u.dispatchUnit.battery ?: "—"}%"
                setTextColor(Color.parseColor("#CFD8DC"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setPadding(dp(ctx, 8), dp(ctx, 6), dp(ctx, 8), dp(ctx, 6))
                background = roundedBg(Color.parseColor("#141A26"), dp(ctx, 6).toFloat(), Color.parseColor("#2E3A4D"))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(ctx, 4) }
            })
        }

        return scroll
    }

    private fun attachLatestPhotoToIncident(ctx: Context, incidentId: String) {
        val searchDirs = listOf(
            File("/sdcard/DCIM/Camera"),
            File("/sdcard/atak/attachments"),
            File("/sdcard/Pictures")
        )
        val latest = searchDirs
            .filter { it.isDirectory }
            .flatMap { dir -> dir.listFiles()?.toList().orEmpty() }
            .filter { f -> f.isFile && (f.name.endsWith(".jpg", true) || f.name.endsWith(".jpeg", true) || f.name.endsWith(".png", true)) }
            .maxByOrNull { it.lastModified() }

        if (latest == null) {
            Toast.makeText(ctx, "Сначала сделайте фото камерой/GeoCam", Toast.LENGTH_SHORT).show()
            return
        }
        val outDir = File("/sdcard/atak/takdispatch/photos")
        val compressed = PhotoCompressor.compressFile(latest, outDir)
        if (compressed == null) {
            Toast.makeText(ctx, "Не удалось сжать фото", Toast.LENGTH_SHORT).show()
            return
        }
        stateStore.attachPhoto(incidentId, compressed, cotBridge.deviceCallsign())?.let { updated ->
            cotBridge.publishIncident(updated)
            Toast.makeText(ctx, "Фото сжато (≤1024px) и прикреплено: ${compressed.localHash}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun makeTabButton(ctx: Context, title: String, onClick: () -> Unit): Button {
        return Button(ctx).apply {
            text = title
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.DEFAULT_BOLD
            minHeight = dp(ctx, 48)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = dp(ctx, 4)
            }
            setOnClickListener { onClick() }
        }
    }

    private fun makeActionButton(ctx: Context, title: String, accentColor: Int, onClick: () -> Unit): Button {
        return Button(ctx).apply {
            text = title
            setTextColor(Color.parseColor("#E6EDF3"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.DEFAULT_BOLD
            background = roundedBg(Color.parseColor("#161B22"), dp(ctx, 6).toFloat(), accentColor)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(ctx, 50)
            ).apply { topMargin = dp(ctx, 8) }
            setOnClickListener { onClick() }
        }
    }

    private fun label(ctx: Context, text: String): TextView = TextView(ctx).apply {
        this.text = text
        setTextColor(Color.parseColor("#B0BEC5"))
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        setPadding(0, dp(ctx, 8), 0, dp(ctx, 4))
    }

    private fun stateLabel(state: IncidentState): String = when (state) {
        IncidentState.UNVERIFIED -> "На проверке"
        IncidentState.PENDING -> "Ожидает"
        IncidentState.EN_ROUTE -> "В пути"
        IncidentState.ON_SCENE -> "На месте"
        IncidentState.CLOSED -> "Завершён"
    }

    private fun priorityColor(p: IncidentPriority): Int = when (p) {
        IncidentPriority.EMERGENCY -> Color.parseColor("#FF5252")
        IncidentPriority.URGENT -> Color.parseColor("#FFB74D")
        IncidentPriority.NORMAL -> Color.parseColor("#64B5F6")
    }

    private fun formatDistance(meters: Double): String =
        if (meters >= 1000.0) String.format(Locale.US, "%.1f км", meters / 1000.0)
        else String.format(Locale.US, "%.0f м", meters)

    private fun dp(ctx: Context, value: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), ctx.resources.displayMetrics).toInt()

    private fun setStartIcon(view: TextView, resId: Int, tintColor: Int?, sizeDp: Int = 16) {
        runCatching {
            val drawable = pluginContext.resources.getDrawable(resId, pluginContext.theme)?.mutate() ?: return
            if (tintColor != null) drawable.setTint(tintColor)
            val px = dp(view.context, sizeDp)
            drawable.setBounds(0, 0, px, px)
            view.setCompoundDrawables(drawable, null, null, null)
            view.compoundDrawablePadding = dp(view.context, 5)
        }
    }

    private fun roundedBg(fillColor: Int, radiusPx: Float, strokeColor: Int? = null): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radiusPx
            setColor(fillColor)
            if (strokeColor != null) setStroke(2, strokeColor)
        }
    }
}
