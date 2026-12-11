package com.takdispatch.takx

import com.takdispatch.core.models.IncidentCotEvent
import com.takdispatch.core.models.IncidentPriority
import com.takdispatch.core.models.IncidentState
import com.takdispatch.core.models.UnitStatus
import java.awt.*
import java.awt.event.KeyAdapter
import java.awt.event.KeyEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.net.URI
import java.time.Duration
import java.time.Instant
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import javax.imageio.ImageIO
import javax.swing.*
import javax.swing.border.CompoundBorder
import javax.swing.border.EmptyBorder
import javax.swing.border.LineBorder
import javax.swing.table.DefaultTableModel

class TakCadPanel(
    private val store: TakxDispatchStore
) : JPanel(BorderLayout(0, 5)) {

    companion object {
        private val BG_DARK = Color(0x0E, 0x12, 0x1A)
        private val BG_CARD = Color(0x14, 0x1A, 0x26)
        private val BG_BTN = Color(0x20, 0x28, 0x36)
        private val BORDER_DEF = Color(0x2E, 0x3A, 0x4D)
        private val FG_MAIN = Color(0xE6, 0xED, 0xF3)
        private val FG_MUTED = Color(0x9B, 0xAA, 0xC0)
        private val ACCENT_BLUE = Color(0x3B, 0x82, 0xF6)
        private val ACCENT_CYAN = Color(0x38, 0xBD, 0xF8)
        private val ACCENT_GREEN = Color(0x22, 0xC5, 0x5E)
        private val ACCENT_AMBER = Color(0xF5, 0x9E, 0x0B)
        private val ACCENT_RED = Color(0xEF, 0x44, 0x44)
        private val ACCENT_PURPLE = Color(0xA8, 0x55, 0xF7)
        private val CLOCK_FMT = DateTimeFormatter.ofPattern("HH:mm:ss")
    }

    private var russian = true
    private val squadBarPanel = JPanel(FlowLayout(FlowLayout.LEFT, 5, 0)).apply {
        background = BG_DARK
    }
    private val cardsStrip = JPanel().apply {
        layout = BoxLayout(this, BoxLayout.X_AXIS)
        background = BG_DARK
    }
    private val filterButtons = mutableMapOf<IncidentFilter, JButton>()
    private val meshButton = makeButton("MESH", BG_BTN, BORDER_DEF)
    private val langButton = makeButton("RU/EN", BG_BTN, BORDER_DEF)
    private var personnelFrame: JFrame? = null
    private var personnelTableModel: DefaultTableModel? = null
    private var wallboardFrame: JFrame? = null
    private var wallboardCardsPanel: JPanel? = null
    private var wallboardFeedPanel: JPanel? = null
    private var wallboardStatsLabel: JLabel? = null
    private var wallboardClockLabel: JLabel? = null
    private var wallboardShowArchive = false
    private var latestSnapshot: TakxSnapshot = store.snapshot()
    private val appIconImage: Image? = runCatching {
        javaClass.classLoader.getResource("icons/tak-cad.png")?.let { ImageIO.read(it) }
    }.getOrNull()

    private val refreshTimer = Timer(1000) {
        renderCards(latestSnapshot)
        renderPersonnel(latestSnapshot)
        renderWallboard(latestSnapshot)
    }

    init {
        background = BG_DARK
        border = EmptyBorder(6, 8, 6, 8)
        preferredSize = Dimension(1080, 235)

        val northWrap = JPanel(BorderLayout(0, 4)).apply {
            background = BG_DARK
            add(buildTopBar(), BorderLayout.NORTH)
            add(squadBarPanel, BorderLayout.SOUTH)
        }
        add(northWrap, BorderLayout.NORTH)

        val scroll = JScrollPane(
            cardsStrip,
            ScrollPaneConstants.VERTICAL_SCROLLBAR_NEVER,
            ScrollPaneConstants.HORIZONTAL_SCROLLBAR_AS_NEEDED
        ).apply {
            border = null
            viewport.background = BG_DARK
            horizontalScrollBar.unitIncrement = 26
        }
        add(scroll, BorderLayout.CENTER)

        store.addListener { snap ->
            latestSnapshot = snap
            SwingUtilities.invokeLater {
                renderSquadBar(snap)
                renderCards(snap)
                renderPersonnel(snap)
                renderWallboard(snap)
                updateFilterStyles(snap.filter)
            }
        }
        refreshTimer.start()
    }

    fun disposePanel() {
        refreshTimer.stop()
        personnelFrame?.dispose()
        personnelFrame = null
        wallboardFrame?.dispose()
        wallboardFrame = null
    }

    private fun t(ru: String, en: String): String = if (russian) ru else en

    private fun buildTopBar(): JPanel {
        val bar = JPanel(BorderLayout(8, 0)).apply {
            background = BG_DARK
        }

        val left = JPanel(FlowLayout(FlowLayout.LEFT, 4, 0)).apply {
            background = BG_DARK
        }

        val titleLabel = JLabel("TAK CAD").apply {
            foreground = FG_MAIN
            font = Font("Segoe UI", Font.BOLD, 13)
            appIconImage?.let {
                icon = ImageIcon(it.getScaledInstance(18, 18, Image.SCALE_SMOOTH))
                iconTextGap = 6
            }
            border = EmptyBorder(0, 0, 0, 8)
        }
        left.add(titleLabel)

        val filters = listOf(
            IncidentFilter.ALL to Pair("Все", "All"),
            IncidentFilter.UNVERIFIED to Pair("Проверка", "Review"),
            IncidentFilter.UNASSIGNED to Pair("Свободные", "Open"),
            IncidentFilter.ASSIGNED to Pair("В работе", "Active"),
            IncidentFilter.EMERGENCY to Pair("SOS", "SOS"),
            IncidentFilter.ARCHIVE to Pair("Архив", "Archive")
        )
        for ((f, labels) in filters) {
            val btn = makeButton(t(labels.first, labels.second), BG_BTN, BORDER_DEF)
            btn.addActionListener { store.setFilter(f) }
            filterButtons[f] = btn
            left.add(btn)
        }

        val right = JPanel(FlowLayout(FlowLayout.RIGHT, 4, 0)).apply {
            background = BG_DARK
        }

        val createBtn = makeButton("+ Вызов", Color(0x14, 0x53, 0x2D), ACCENT_GREEN).apply {
            addActionListener { showCreateCallDialog() }
        }
        val mergeBtn = makeButton("Объединить", BG_BTN, ACCENT_AMBER).apply {
            addActionListener { handleMerge() }
        }
        meshButton.addActionListener {
            val on = store.toggleCompactMesh()
            meshButton.background = if (on) Color(0xB4, 0x53, 0x09) else BG_BTN
            meshButton.border = buttonBorder(if (on) ACCENT_AMBER else BORDER_DEF)
        }
        val aarBtn = makeButton("AAR", BG_BTN, ACCENT_PURPLE).apply {
            addActionListener { handleExportAar() }
        }
        val wallboardBtn = makeButton("Табло (ТВ)", Color(0x1E, 0x3A, 0x5F), ACCENT_CYAN).apply {
            addActionListener { showWallboardWindow() }
        }
        val personnelBtn = makeButton("Личный состав", Color(0x1D, 0x4E, 0xD8), ACCENT_BLUE).apply {
            addActionListener { showPersonnelWindow() }
        }
        langButton.addActionListener {
            russian = !russian
            langButton.text = if (russian) "RU/EN" else "EN/RU"
            filterButtons[IncidentFilter.ALL]?.text = t("Все", "All")
            filterButtons[IncidentFilter.UNVERIFIED]?.text = t("Проверка", "Review")
            filterButtons[IncidentFilter.UNASSIGNED]?.text = t("Свободные", "Open")
            filterButtons[IncidentFilter.ASSIGNED]?.text = t("В работе", "Active")
            filterButtons[IncidentFilter.ARCHIVE]?.text = t("Архив", "Archive")
            createBtn.text = t("+ Вызов", "+ Call")
            mergeBtn.text = t("Объединить", "Merge")
            wallboardBtn.text = t("Табло (ТВ)", "Wallboard")
            personnelBtn.text = t("Личный состав", "Personnel")
            renderCards(latestSnapshot)
            renderPersonnel(latestSnapshot)
            renderWallboard(latestSnapshot)
        }

        right.add(createBtn)
        right.add(mergeBtn)
        right.add(meshButton)
        right.add(aarBtn)
        right.add(wallboardBtn)
        right.add(personnelBtn)
        right.add(langButton)

        bar.add(left, BorderLayout.WEST)
        bar.add(right, BorderLayout.EAST)
        return bar
    }

    private fun renderSquadBar(snap: TakxSnapshot) {
        squadBarPanel.removeAll()
        for (sq in snap.squadBar) {
            val dotColor = when {
                sq.patrolCount > 0 -> ACCENT_GREEN
                sq.assignedCount > 0 -> ACCENT_BLUE
                else -> FG_MUTED
            }
            val pill = makeSmallButton("● ${sq.summary}", BG_CARD, Color(0x26, 0x32, 0x44)) {
                showPersonnelWindow()
            }.apply {
                foreground = dotColor
            }
            squadBarPanel.add(pill)
        }
        squadBarPanel.revalidate()
        squadBarPanel.repaint()
    }

    private fun updateFilterStyles(active: IncidentFilter) {
        for ((f, btn) in filterButtons) {
            val selected = f == active
            btn.background = if (selected) ACCENT_BLUE else BG_BTN
            btn.border = buttonBorder(if (selected) Color(0x60, 0xA5, 0xFA) else BORDER_DEF)
        }
    }

    private fun renderCards(snap: TakxSnapshot) {
        cardsStrip.removeAll()
        val items = snap.visibleIncidents
        if (items.isEmpty()) {
            cardsStrip.add(JLabel(t("  Нет инцидентов в выбранном фильтре", "  No incidents in current filter")).apply {
                foreground = FG_MUTED
                font = Font("Segoe UI", Font.PLAIN, 12)
            })
        } else {
            for (evt in items) {
                cardsStrip.add(buildIncidentCard(evt, evt.incident.id == snap.selectedIncidentId))
                cardsStrip.add(Box.createHorizontalStrut(8))
            }
        }
        cardsStrip.revalidate()
        cardsStrip.repaint()
    }

    private fun buildIncidentCard(evt: IncidentCotEvent, selected: Boolean): JPanel {
        val inc = evt.incident
        val accent = when {
            inc.state == IncidentState.CLOSED -> FG_MUTED
            inc.priority == IncidentPriority.EMERGENCY -> ACCENT_RED
            inc.priority == IncidentPriority.URGENT -> ACCENT_AMBER
            else -> ACCENT_BLUE
        }
        val ageSec = Duration.between(inc.createdAtUtc, Instant.now()).seconds.coerceAtLeast(0)
        val isNoAckAlert = inc.state != IncidentState.CLOSED && inc.assignedUnits.isEmpty() && ageSec >= 60
        val isEscalation = inc.state != IncidentState.CLOSED && inc.priority == IncidentPriority.EMERGENCY && inc.assignedUnits.isEmpty()
        val borderColor = when {
            selected -> ACCENT_BLUE
            isEscalation -> ACCENT_RED
            isNoAckAlert -> ACCENT_AMBER
            else -> BORDER_DEF
        }
        val borderWidth = if (selected || isEscalation || isNoAckAlert) 2 else 1

        val card = JPanel(BorderLayout()).apply {
            background = BG_CARD
            preferredSize = Dimension(300, 166)
            maximumSize = Dimension(300, 174)
            minimumSize = Dimension(300, 155)
            border = LineBorder(borderColor, borderWidth, true)
            cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
            addMouseListener(object : MouseAdapter() {
                override fun mouseClicked(e: MouseEvent) {
                    store.selectIncident(inc.id)
                    if (e.clickCount == 2) showIncidentDetails(evt)
                }
            })
        }

        val topAccent = JPanel().apply {
            background = accent
            preferredSize = Dimension(300, 4)
        }
        card.add(topAccent, BorderLayout.NORTH)

        val body = JPanel().apply {
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
            background = BG_CARD
            border = EmptyBorder(6, 8, 6, 8)
        }

        val headerRow = JPanel(BorderLayout()).apply {
            background = BG_CARD
            alignmentX = LEFT_ALIGNMENT
        }
        headerRow.add(plainLabel("${inc.id} • ${inc.category}").apply {
            foreground = Color.WHITE
            font = Font("Segoe UI", Font.BOLD, 12)
        }, BorderLayout.WEST)
        headerRow.add(plainLabel(formatElapsed(inc.createdAtUtc)).apply {
            foreground = FG_MUTED
            font = Font("Segoe UI", Font.BOLD, 11)
        }, BorderLayout.EAST)
        body.add(headerRow)

        body.add(plainLabel("${inc.state.wire}  [${inc.priority.wire}]").apply {
            foreground = accent
            font = Font("Segoe UI", Font.BOLD, 10)
            alignmentX = LEFT_ALIGNMENT
        })

        val notesText = inc.notes?.takeIf { it.isNotBlank() } ?: t("Без описания", "No notes")
        body.add(plainLabel(notesText.take(46)).apply {
            foreground = FG_MAIN
            font = Font("Segoe UI", Font.PLAIN, 11)
            alignmentX = LEFT_ALIGNMENT
            border = EmptyBorder(2, 0, 1, 0)
        })

        inc.logs.lastOrNull()?.let { lastLog ->
            body.add(plainLabel("[${lastLog.time}] ${lastLog.unit}: ${lastLog.text}".take(46)).apply {
                foreground = ACCENT_CYAN
                font = Font("Segoe UI", Font.BOLD, 10)
                alignmentX = LEFT_ALIGNMENT
            })
        }

        val crew = if (inc.assignedUnits.isEmpty()) "—" else inc.assignedUnits.joinToString(", ") { store.resolveCallsign(it) }
        body.add(plainLabel("${t("Экипажи", "Units")}: $crew").apply {
            foreground = Color(0x8F, 0xA3, 0xBF)
            font = Font("Segoe UI", Font.PLAIN, 10)
            alignmentX = LEFT_ALIGNMENT
            border = EmptyBorder(2, 0, 4, 0)
        })

        val actions = JPanel(FlowLayout(FlowLayout.LEFT, 3, 2)).apply {
            background = BG_CARD
            alignmentX = LEFT_ALIGNMENT
        }
        if (inc.state == IncidentState.UNVERIFIED) {
            actions.add(makeSmallButton(t("Одобрить", "Approve"), Color(0x13, 0x25, 0x1B), ACCENT_GREEN) {
                store.approveIncident(inc.id)
            })
            actions.add(makeSmallButton(t("Отклонить", "Reject"), Color(0x26, 0x13, 0x16), ACCENT_RED) {
                store.rejectIncident(inc.id)
            })
        } else if (inc.state != IncidentState.CLOSED) {
            actions.add(makeSmallButton(t("Назначить", "Assign"), BG_BTN, ACCENT_BLUE) {
                val cs = store.assignBestPatrol(inc.id)
                if (cs == null) {
                    JOptionPane.showMessageDialog(this, t("Нет свободных экипажей в патруле.", "No available patrol units."), "TAK CAD", JOptionPane.INFORMATION_MESSAGE)
                }
            })
            if (inc.assignedUnits.isNotEmpty()) {
                actions.add(makeSmallButton(t("Снять", "Unassign"), Color(0x26, 0x1E, 0x13), ACCENT_AMBER) {
                    val lastUid = inc.assignedUnits.last()
                    store.unassignUnit(inc.id, lastUid)
                })
            }
            actions.add(makeSmallButton(t("Заметка", "Note"), BG_BTN, ACCENT_CYAN) {
                val note = JOptionPane.showInputDialog(this, t("Добавить доклад/заметку:", "Add note:"), "TAK CAD", JOptionPane.PLAIN_MESSAGE)
                if (!note.isNullOrBlank()) store.addNote(inc.id, note)
            })
            actions.add(makeSmallButton(t("Закрыть", "Close"), Color(0x26, 0x13, 0x16), ACCENT_RED) {
                store.closeIncident(inc.id)
            })
            inc.videoUrl?.takeIf { it.isNotBlank() }?.let { url ->
                actions.add(makeSmallButton(t("Видео", "Video"), BG_BTN, ACCENT_CYAN) {
                    parseSafeVideoUri(url)?.let { safeUri ->
                        runCatching { Desktop.getDesktop().browse(safeUri) }
                    }
                })
            }
        }
        body.add(actions)

        card.add(body, BorderLayout.CENTER)
        return card
    }

    private fun showIncidentDetails(evt: IncidentCotEvent) {
        val inc = evt.incident
        val logsText = if (inc.logs.isEmpty()) "—" else inc.logs.joinToString("\n") { "[${it.time}] ${it.unit}: ${it.text}" }
        val text = """
            ID: ${inc.id}  |  ${inc.category}  |  ${inc.priority.wire}  |  ${inc.state.wire}
            Координаты: ${"%.5f".format(evt.point.lat)}, ${"%.5f".format(evt.point.lon)}
            Экипажи: ${inc.assignedUnits.joinToString(", ") { store.resolveCallsign(it) }.ifBlank { "—" }}
            Описание: ${inc.notes ?: "—"}

            Логи:
            $logsText
        """.trimIndent()
        val area = JTextArea(text, 14, 52).apply {
            isEditable = false
            background = BG_CARD
            foreground = FG_MAIN
            font = Font("Consolas", Font.PLAIN, 12)
        }
        JOptionPane.showMessageDialog(this, JScrollPane(area), "TAK CAD — ${inc.id}", JOptionPane.PLAIN_MESSAGE)
    }

    private fun handleExportAar() {
        runCatching {
            val file = TakxAarExporter.exportHtml(latestSnapshot.incidents) { store.resolveCallsign(it) }
            if (Desktop.isDesktopSupported()) {
                Desktop.getDesktop().browse(file.toURI())
            }
            JOptionPane.showMessageDialog(this, "${t("AAR сохранён:", "AAR saved:")}\n${file.absolutePath}", "TAK CAD", JOptionPane.INFORMATION_MESSAGE)
        }.onFailure { ex ->
            JOptionPane.showMessageDialog(this, "Ошибка экспорта AAR: ${ex.message}", "TAK CAD", JOptionPane.ERROR_MESSAGE)
        }
    }

    private fun showCreateCallDialog() {
        val catBox = JComboBox(arrayOf("PATROL", "CONTACT", "MEDEVAC", "RESCUE", "OTHER"))
        val prioBox = JComboBox(arrayOf(IncidentPriority.NORMAL, IncidentPriority.URGENT, IncidentPriority.EMERGENCY))
        val latField = JTextField("55.7558")
        val lonField = JTextField("37.6173")
        val notesField = JTextField()

        val unitItems = latestSnapshot.units.map { "${it.callsign ?: it.uid} (${it.dispatchUnit.status.wire})" to it.uid }
        val unitList = JList(unitItems.map { it.first }.toTypedArray()).apply {
            selectionMode = ListSelectionModel.MULTIPLE_INTERVAL_SELECTION
            visibleRowCount = 4
        }

        val form = JPanel(BorderLayout(0, 8)).apply {
            val fields = JPanel(GridLayout(0, 2, 6, 6)).apply {
                add(JLabel(t("Категория:", "Category:"))); add(catBox)
                add(JLabel(t("Приоритет:", "Priority:"))); add(prioBox)
                add(JLabel(t("Широта (Lat):", "Latitude:"))); add(latField)
                add(JLabel(t("Долгота (Lon):", "Longitude:"))); add(lonField)
                add(JLabel(t("Описание:", "Notes:"))); add(notesField)
            }
            add(fields, BorderLayout.NORTH)
            if (unitItems.isNotEmpty()) {
                val assignPanel = JPanel(BorderLayout(0, 4)).apply {
                    add(JLabel(t("Назначить экипажи (Ctrl+клик):", "Assign units (Ctrl+click):")), BorderLayout.NORTH)
                    add(JScrollPane(unitList), BorderLayout.CENTER)
                }
                add(assignPanel, BorderLayout.CENTER)
            }
        }

        val res = JOptionPane.showConfirmDialog(
            this, form, t("TAK CAD — Создать вызов", "TAK CAD — Create Call"),
            JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE
        )
        if (res == JOptionPane.OK_OPTION) {
            val lat = latField.text.trim().replace(',', '.').toDoubleOrNull() ?: 0.0
            val lon = lonField.text.trim().replace(',', '.').toDoubleOrNull() ?: 0.0
            val selectedUids = unitList.selectedIndices.toList().mapNotNull { idx -> unitItems.getOrNull(idx)?.second }
            store.createIncident(
                category = catBox.selectedItem as String,
                priority = prioBox.selectedItem as IncidentPriority,
                lat = lat,
                lon = lon,
                notes = notesField.text,
                initialUnitUids = selectedUids
            )
        }
    }

    private fun handleMerge() {
        val primaryId = latestSnapshot.selectedIncidentId
        if (primaryId == null) {
            JOptionPane.showMessageDialog(this, t("Сначала выберите основной инцидент кликом по карточке.", "Select a primary incident card first."), "TAK CAD", JOptionPane.INFORMATION_MESSAGE)
            return
        }
        val others = latestSnapshot.activeIncidents.filter { it.incident.id != primaryId }.map { it.incident.id }.toTypedArray()
        if (others.isEmpty()) {
            JOptionPane.showMessageDialog(this, t("Нет других активных инцидентов для объединения.", "No other active incidents to merge."), "TAK CAD", JOptionPane.INFORMATION_MESSAGE)
            return
        }
        val dupId = JOptionPane.showInputDialog(
            this, t("Выберите дубль для объединения в $primaryId:", "Select duplicate to merge into $primaryId:"),
            "TAK CAD", JOptionPane.PLAIN_MESSAGE, null, others, others.first()
        ) as? String ?: return
        store.mergeDuplicate(primaryId, dupId)
    }

    private fun showWallboardWindow() {
        val existing = wallboardFrame
        if (existing != null && existing.isDisplayable) {
            existing.toFront()
            return
        }
        val cardsGrid = JPanel(FlowLayout(FlowLayout.LEFT, 12, 12)).apply {
            background = Color(0x0B, 0x0F, 0x17)
        }
        val feedBox = JPanel().apply {
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
            background = BG_CARD
        }
        val statsLbl = JLabel().apply {
            foreground = ACCENT_CYAN
            font = Font("Segoe UI", Font.BOLD, 13)
        }
        val clockLbl = JLabel(CLOCK_FMT.format(LocalTime.now())).apply {
            foreground = FG_MAIN
            font = Font("Segoe UI", Font.BOLD, 18)
        }

        wallboardCardsPanel = cardsGrid
        wallboardFeedPanel = feedBox
        wallboardStatsLabel = statsLbl
        wallboardClockLabel = clockLbl

        val frame = JFrame(t("TAK CAD — Табло вызовов (ТВ)", "TAK CAD — Incident Wallboard (TV)")).apply {
            defaultCloseOperation = WindowConstants.DISPOSE_ON_CLOSE
            setSize(1240, 740)
            setLocationRelativeTo(this@TakCadPanel)
            appIconImage?.let { iconImage = it }
            contentPane.background = Color(0x0B, 0x0F, 0x17)
            layout = BorderLayout(10, 10)
        }

        val btnActive = makeButton(t("АКТИВНЫЕ", "ACTIVE"), ACCENT_BLUE, Color(0x60, 0xA5, 0xFA))
        val btnArchive = makeButton(t("АРХИВ", "ARCHIVE"), BG_BTN, BORDER_DEF)
        btnActive.addActionListener {
            wallboardShowArchive = false
            btnActive.background = ACCENT_BLUE
            btnArchive.background = BG_BTN
            renderWallboard(latestSnapshot)
        }
        btnArchive.addActionListener {
            wallboardShowArchive = true
            btnArchive.background = ACCENT_BLUE
            btnActive.background = BG_BTN
            renderWallboard(latestSnapshot)
        }

        val toggleFullscreen = {
            val isMax = (frame.extendedState and Frame.MAXIMIZED_BOTH) != 0 && frame.isUndecorated
            frame.dispose()
            frame.isUndecorated = !isMax
            frame.extendedState = if (!isMax) Frame.MAXIMIZED_BOTH else Frame.NORMAL
            frame.isVisible = true
        }
        val btnFs = makeButton("ТВ / F11", BG_BTN, ACCENT_CYAN).apply {
            addActionListener { toggleFullscreen() }
        }
        frame.addKeyListener(object : KeyAdapter() {
            override fun keyPressed(e: KeyEvent) {
                if (e.keyCode == KeyEvent.VK_F11 || (e.keyCode == KeyEvent.VK_ESCAPE && frame.isUndecorated)) {
                    toggleFullscreen()
                }
            }
        })

        val header = JPanel(BorderLayout(12, 0)).apply {
            background = BG_CARD
            border = CompoundBorder(LineBorder(BORDER_DEF, 1, true), EmptyBorder(10, 14, 10, 14))
            add(JPanel(FlowLayout(FlowLayout.LEFT, 10, 0)).apply {
                background = BG_CARD
                add(JLabel("TAK CAD • ${t("ТАБЛО ВЫЗОВОВ", "WALLBOARD")}").apply {
                    foreground = Color.WHITE
                    font = Font("Segoe UI", Font.BOLD, 18)
                })
                add(btnActive)
                add(btnArchive)
            }, BorderLayout.WEST)
            add(JPanel(FlowLayout(FlowLayout.RIGHT, 14, 0)).apply {
                background = BG_CARD
                add(statsLbl)
                add(clockLbl)
                add(btnFs)
            }, BorderLayout.EAST)
        }

        val feedContainer = JPanel(BorderLayout(0, 6)).apply {
            background = BG_CARD
            preferredSize = Dimension(320, 600)
            border = CompoundBorder(LineBorder(BORDER_DEF, 1, true), EmptyBorder(10, 10, 10, 10))
            add(JLabel(t("ЛЕНТА ДОКЛАДОВ (LIVE)", "LIVE REPORTS FEED")).apply {
                foreground = FG_MAIN
                font = Font("Segoe UI", Font.BOLD, 13)
            }, BorderLayout.NORTH)
            add(JScrollPane(feedBox).apply {
                border = null
                viewport.background = BG_CARD
            }, BorderLayout.CENTER)
        }

        frame.add(header, BorderLayout.NORTH)
        frame.add(JScrollPane(cardsGrid).apply {
            border = null
            viewport.background = Color(0x0B, 0x0F, 0x17)
        }, BorderLayout.CENTER)
        frame.add(feedContainer, BorderLayout.EAST)

        wallboardFrame = frame
        renderWallboard(latestSnapshot)
        frame.isVisible = true
    }

    private fun renderWallboard(snap: TakxSnapshot) {
        val frame = wallboardFrame ?: return
        if (!frame.isDisplayable) return
        val cards = wallboardCardsPanel ?: return
        val feed = wallboardFeedPanel ?: return

        wallboardClockLabel?.text = CLOCK_FMT.format(LocalTime.now())
        val patrolCount = snap.units.count { it.dispatchUnit.status == UnitStatus.PATROL }
        wallboardStatsLabel?.text = "${t("Активных", "Active")}: ${snap.activeIncidents.size}   •   ${t("Патруль", "Patrol")}: $patrolCount   •   ${t("Архив", "Archive")}: ${snap.archivedIncidents.size}"

        cards.removeAll()
        val list = if (wallboardShowArchive) snap.archivedIncidents else snap.activeIncidents
        for (evt in list) {
            cards.add(buildIncidentCard(evt, evt.incident.id == snap.selectedIncidentId))
        }
        cards.revalidate()
        cards.repaint()

        feed.removeAll()
        for (r in snap.liveReports) {
            val row = JPanel(BorderLayout()).apply {
                background = BG_DARK
                border = CompoundBorder(LineBorder(Color(0x23, 0x2D, 0x3F), 1, true), EmptyBorder(5, 8, 5, 8))
                maximumSize = Dimension(300, 56)
                add(plainLabel("${r.incidentId} • ${r.unit}  [${r.time}]").apply {
                    foreground = Color(0x93, 0xC5, 0xFD)
                    font = Font("Segoe UI", Font.BOLD, 11)
                }, BorderLayout.NORTH)
                add(plainLabel(r.text.take(40)).apply {
                    foreground = if (r.priority == IncidentPriority.EMERGENCY) ACCENT_RED else FG_MAIN
                    font = Font("Segoe UI", Font.PLAIN, 12)
                }, BorderLayout.CENTER)
            }
            feed.add(row)
            feed.add(Box.createVerticalStrut(5))
        }
        feed.revalidate()
        feed.repaint()
    }

    private fun showPersonnelWindow() {
        val existing = personnelFrame
        if (existing != null && existing.isDisplayable) {
            existing.toFront()
            return
        }
        val cols = arrayOf(
            "UID",
            t("Позывной", "Callsign"),
            t("Отряд", "Squad"),
            t("Статус", "Status"),
            t("Вызов", "Incident"),
            t("Дистанция", "Dist"),
            "ETA",
            t("АКБ", "Batt"),
            t("Пинг", "Ping")
        )
        val model = object : DefaultTableModel(cols, 0) {
            override fun isCellEditable(row: Int, column: Int) = false
        }
        personnelTableModel = model

        val table = JTable(model).apply {
            background = BG_CARD
            foreground = FG_MAIN
            gridColor = BORDER_DEF
            rowHeight = 28
            selectionBackground = Color(0x1E, 0x2D, 0x45)
            selectionForeground = Color.WHITE
        }

        val frame = JFrame(t("TAK CAD — Личный состав", "TAK CAD — Personnel")).apply {
            defaultCloseOperation = WindowConstants.DISPOSE_ON_CLOSE
            setSize(940, 440)
            setLocationRelativeTo(this@TakCadPanel)
            appIconImage?.let { iconImage = it }
            contentPane.background = BG_DARK
            layout = BorderLayout(6, 6)
        }

        val chkTopmost = JCheckBox(t("Поверх окон", "Always on top")).apply {
            background = BG_DARK
            foreground = FG_MUTED
            addActionListener { frame.isAlwaysOnTop = isSelected }
        }

        val assignBtn = makeButton(t("Назначить на выбранный вызов", "Assign to selected call"), Color(0x1D, 0x4E, 0xD8), ACCENT_BLUE).apply {
            addActionListener {
                val row = table.selectedRow
                val incId = latestSnapshot.selectedIncidentId
                if (row < 0 || incId == null) {
                    JOptionPane.showMessageDialog(frame, t("Выберите инцидент в ленте и бойца в таблице.", "Select an incident and a unit."), "TAK CAD", JOptionPane.INFORMATION_MESSAGE)
                    return@addActionListener
                }
                val uid = model.getValueAt(row, 0) as String
                store.assignUnit(incId, uid)
            }
        }
        val unassignBtn = makeButton(t("Снять с вызова", "Unassign"), Color(0x26, 0x1E, 0x13), ACCENT_AMBER).apply {
            addActionListener {
                val row = table.selectedRow
                if (row < 0) return@addActionListener
                val uid = model.getValueAt(row, 0) as String
                val incId = (model.getValueAt(row, 4) as? String)?.takeIf { it != "—" }
                    ?: latestSnapshot.selectedIncidentId
                    ?: return@addActionListener
                store.unassignUnit(incId, uid)
            }
        }

        val topBar = JPanel(BorderLayout()).apply {
            background = BG_DARK
            border = EmptyBorder(6, 8, 2, 8)
            add(JLabel(t("TAK CAD — ЛИЧНЫЙ СОСТАВ", "TAK CAD — PERSONNEL")).apply {
                foreground = FG_MAIN
                font = Font("Segoe UI", Font.BOLD, 14)
            }, BorderLayout.WEST)
            add(chkTopmost, BorderLayout.EAST)
        }

        frame.add(topBar, BorderLayout.NORTH)
        frame.add(JScrollPane(table), BorderLayout.CENTER)
        frame.add(JPanel(FlowLayout(FlowLayout.RIGHT, 6, 6)).apply {
            background = BG_DARK
            add(assignBtn)
            add(unassignBtn)
        }, BorderLayout.SOUTH)

        personnelFrame = frame
        renderPersonnel(latestSnapshot)
        frame.isVisible = true
    }

    private fun renderPersonnel(snap: TakxSnapshot) {
        val model = personnelTableModel ?: return
        val selInc = snap.selectedIncident
        model.rowCount = 0
        for (u in snap.units) {
            val statusStr = when (u.dispatchUnit.status) {
                UnitStatus.PATROL -> t("ПАТРУЛЬ", "PATROL")
                UnitStatus.ASSIGNED -> t("НА ВЫЗОВЕ", "ASSIGNED")
                UnitStatus.INACTIVE -> t("НЕАКТИВЕН", "INACTIVE")
            }
            val distMeters = selInc?.let { store.distanceMeters(u.point, it.point) }
            val distStr = distMeters?.let {
                if (it >= 1000.0) String.format("%.1f %s", it / 1000.0, t("км", "km"))
                else String.format("%.0f %s", it, t("м", "m"))
            } ?: "—"
            val etaStr = distMeters?.let { store.formatEta(it, russian) } ?: "—"
            val pingStr = store.formatAge(u.timeUtc, russian)

            model.addRow(arrayOf(
                u.uid,
                u.callsign ?: u.uid,
                u.resolveSquadKey(),
                statusStr,
                u.dispatchUnit.incidentId ?: "—",
                distStr,
                etaStr,
                u.dispatchUnit.battery?.let { "$it%" } ?: "—",
                pingStr
            ))
        }
    }

    private fun formatElapsed(created: Instant): String {
        val sec = Duration.between(created, Instant.now()).seconds.coerceAtLeast(0)
        return String.format("%02d:%02d", sec / 60, sec % 60)
    }

    private fun makeButton(text: String, bg: Color, borderColor: Color): JButton = JButton(text).apply {
        background = bg
        foreground = FG_MAIN
        font = Font("Segoe UI", Font.BOLD, 11)
        isFocusPainted = false
        isOpaque = true
        border = buttonBorder(borderColor)
        cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
    }

    private fun plainLabel(text: String): JLabel = JLabel(text).apply {
        putClientProperty("html.disable", true)
    }

    private fun parseSafeVideoUri(raw: String): URI? = runCatching {
        val uri = URI(raw.trim())
        val scheme = uri.scheme?.lowercase() ?: return null
        if (scheme !in setOf("http", "https", "rtsp", "rtsps")) return null
        if (uri.host.isNullOrBlank()) return null
        uri
    }.getOrNull()

    private fun makeSmallButton(text: String, bg: Color, borderColor: Color, onClick: () -> Unit): JButton = JButton(text).apply {
        putClientProperty("html.disable", true)
        background = bg
        foreground = FG_MAIN
        font = Font("Segoe UI", Font.BOLD, 10)
        isFocusPainted = false
        isOpaque = true
        border = CompoundBorder(LineBorder(borderColor, 1, true), EmptyBorder(2, 6, 2, 6))
        cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
        addActionListener { onClick() }
    }

    private fun buttonBorder(color: Color) =
        CompoundBorder(LineBorder(color, 1, true), EmptyBorder(4, 9, 4, 9))
}
