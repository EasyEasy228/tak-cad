package com.takdispatch.takx

import com.takdispatch.core.models.IncidentCotEvent
import com.takdispatch.core.models.IncidentPriority
import com.takdispatch.core.models.IncidentState
import com.takdispatch.core.models.UnitStatus
import java.awt.*
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.time.Duration
import java.time.Instant
import javax.imageio.ImageIO
import javax.swing.*
import javax.swing.border.CompoundBorder
import javax.swing.border.EmptyBorder
import javax.swing.border.LineBorder
import javax.swing.table.DefaultTableModel

class TakCadPanel(
    private val store: TakxDispatchStore
) : JPanel(BorderLayout(0, 6)) {

    companion object {
        private val BG_DARK = Color(0x0E, 0x12, 0x1A)
        private val BG_CARD = Color(0x14, 0x1A, 0x26)
        private val BG_BTN = Color(0x20, 0x28, 0x36)
        private val BORDER_DEF = Color(0x2E, 0x3A, 0x4D)
        private val FG_MAIN = Color(0xE6, 0xED, 0xF3)
        private val FG_MUTED = Color(0x9B, 0xAA, 0xC0)
        private val ACCENT_BLUE = Color(0x3B, 0x82, 0xF6)
        private val ACCENT_GREEN = Color(0x22, 0xC5, 0x5E)
        private val ACCENT_AMBER = Color(0xF5, 0x9E, 0x0B)
        private val ACCENT_RED = Color(0xEF, 0x44, 0x44)
    }

    private var russian = true
    private val cardsStrip = JPanel().apply {
        layout = BoxLayout(this, BoxLayout.X_AXIS)
        background = BG_DARK
    }
    private val filterButtons = mutableMapOf<IncidentFilter, JButton>()
    private val meshButton = makeButton("MESH", BG_BTN, BORDER_DEF)
    private val langButton = makeButton("RU/EN", BG_BTN, BORDER_DEF)
    private var personnelFrame: JFrame? = null
    private var personnelTableModel: DefaultTableModel? = null
    private var latestSnapshot: TakxSnapshot = store.snapshot()
    private val refreshTimer = Timer(1000) { renderCards(latestSnapshot) }

    init {
        background = BG_DARK
        border = EmptyBorder(6, 8, 6, 8)
        preferredSize = Dimension(960, 220)

        add(buildTopBar(), BorderLayout.NORTH)

        val scroll = JScrollPane(
            cardsStrip,
            ScrollPaneConstants.VERTICAL_SCROLLBAR_NEVER,
            ScrollPaneConstants.HORIZONTAL_SCROLLBAR_AS_NEEDED
        ).apply {
            border = null
            viewport.background = BG_DARK
            horizontalScrollBar.unitIncrement = 24
        }
        add(scroll, BorderLayout.CENTER)

        store.addListener { snap ->
            latestSnapshot = snap
            SwingUtilities.invokeLater {
                renderCards(snap)
                renderPersonnel(snap)
                updateFilterStyles(snap.filter)
            }
        }
        refreshTimer.start()
    }

    fun disposePanel() {
        refreshTimer.stop()
        personnelFrame?.dispose()
        personnelFrame = null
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
            runCatching {
                val url = javaClass.classLoader.getResource("icons/tak-cad.png")
                if (url != null) {
                    val img = ImageIO.read(url).getScaledInstance(18, 18, Image.SCALE_SMOOTH)
                    icon = ImageIcon(img)
                    iconTextGap = 6
                }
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
            personnelBtn.text = t("Личный состав", "Personnel")
            renderCards(latestSnapshot)
        }

        right.add(createBtn)
        right.add(mergeBtn)
        right.add(meshButton)
        right.add(personnelBtn)
        right.add(langButton)

        bar.add(left, BorderLayout.WEST)
        bar.add(right, BorderLayout.EAST)
        return bar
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
        val elapsed = formatElapsed(inc.createdAtUtc)

        val card = JPanel(BorderLayout()).apply {
            background = BG_CARD
            preferredSize = Dimension(280, 152)
            maximumSize = Dimension(280, 160)
            minimumSize = Dimension(280, 145)
            border = LineBorder(if (selected) ACCENT_BLUE else BORDER_DEF, if (selected) 2 else 1, true)
            cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
            addMouseListener(object : MouseAdapter() {
                override fun mouseClicked(e: MouseEvent) {
                    store.selectIncident(inc.id)
                }
            })
        }

        val topAccent = JPanel().apply {
            background = accent
            preferredSize = Dimension(280, 4)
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
        headerRow.add(JLabel("${inc.id} • ${inc.category}").apply {
            foreground = Color.WHITE
            font = Font("Segoe UI", Font.BOLD, 12)
        }, BorderLayout.WEST)
        headerRow.add(JLabel(elapsed).apply {
            foreground = FG_MUTED
            font = Font("Segoe UI", Font.BOLD, 11)
        }, BorderLayout.EAST)
        body.add(headerRow)

        body.add(JLabel("${inc.state.wire}  [${inc.priority.wire}]").apply {
            foreground = accent
            font = Font("Segoe UI", Font.BOLD, 10)
            alignmentX = LEFT_ALIGNMENT
        })

        val notesText = inc.notes?.takeIf { it.isNotBlank() } ?: t("Без описания", "No notes")
        body.add(JLabel(notesText.take(44)).apply {
            foreground = FG_MAIN
            font = Font("Segoe UI", Font.PLAIN, 11)
            alignmentX = LEFT_ALIGNMENT
            border = EmptyBorder(2, 0, 2, 0)
        })

        val crew = if (inc.assignedUnits.isEmpty()) "—" else inc.assignedUnits.joinToString(", ") { store.resolveCallsign(it) }
        body.add(JLabel("${t("Экипажи", "Units")}: $crew").apply {
            foreground = Color(0x8F, 0xA3, 0xBF)
            font = Font("Segoe UI", Font.PLAIN, 10)
            alignmentX = LEFT_ALIGNMENT
            border = EmptyBorder(0, 0, 4, 0)
        })

        val actions = JPanel(FlowLayout(FlowLayout.LEFT, 4, 2)).apply {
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
            actions.add(makeSmallButton(t("Заметка", "Note"), BG_BTN, Color(0x38, 0xBD, 0xF8)) {
                val note = JOptionPane.showInputDialog(this, t("Добавить доклад/заметку:", "Add note:"), "TAK CAD", JOptionPane.PLAIN_MESSAGE)
                if (!note.isNullOrBlank()) store.addNote(inc.id, note)
            })
            actions.add(makeSmallButton(t("Закрыть", "Close"), Color(0x26, 0x13, 0x16), ACCENT_RED) {
                store.closeIncident(inc.id)
            })
        }
        body.add(actions)

        card.add(body, BorderLayout.CENTER)
        return card
    }

    private fun showCreateCallDialog() {
        val catBox = JComboBox(arrayOf("PATROL", "CONTACT", "MEDEVAC", "RESCUE", "OTHER"))
        val prioBox = JComboBox(arrayOf(IncidentPriority.NORMAL, IncidentPriority.URGENT, IncidentPriority.EMERGENCY))
        val latField = JTextField("55.7558")
        val lonField = JTextField("37.6173")
        val notesField = JTextField()

        val form = JPanel(GridLayout(0, 2, 6, 6)).apply {
            add(JLabel(t("Категория:", "Category:"))); add(catBox)
            add(JLabel(t("Приоритет:", "Priority:"))); add(prioBox)
            add(JLabel(t("Широта (Lat):", "Latitude:"))); add(latField)
            add(JLabel(t("Долгота (Lon):", "Longitude:"))); add(lonField)
            add(JLabel(t("Описание:", "Notes:"))); add(notesField)
        }

        val res = JOptionPane.showConfirmDialog(
            this, form, t("TAK CAD — Создать вызов", "TAK CAD — Create Call"),
            JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE
        )
        if (res == JOptionPane.OK_OPTION) {
            val lat = latField.text.trim().replace(',', '.').toDoubleOrNull() ?: 0.0
            val lon = lonField.text.trim().replace(',', '.').toDoubleOrNull() ?: 0.0
            store.createIncident(
                category = catBox.selectedItem as String,
                priority = prioBox.selectedItem as IncidentPriority,
                lat = lat,
                lon = lon,
                notes = notesField.text
            )
        }
    }

    private fun handleMerge() {
        val primaryId = latestSnapshot.selectedIncidentId
        if (primaryId == null) {
            JOptionPane.showMessageDialog(this, t("Сначала выберите основной инцидент кликом по карточке.", "Select a primary incident card first."), "TAK CAD", JOptionPane.INFORMATION_MESSAGE)
            return
        }
        val others = latestSnapshot.incidents
            .filter { it.incident.state != IncidentState.CLOSED && it.incident.id != primaryId }
            .map { it.incident.id }
            .toTypedArray()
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

    private fun showPersonnelWindow() {
        val existing = personnelFrame
        if (existing != null && existing.isDisplayable) {
            existing.toFront()
            return
        }
        val cols = arrayOf("UID", t("Позывной", "Callsign"), t("Отряд", "Squad"), t("Статус", "Status"), t("Вызов", "Incident"), t("АКБ", "Batt"))
        val model = object : DefaultTableModel(cols, 0) {
            override fun isCellEditable(row: Int, column: Int) = false
        }
        personnelTableModel = model

        val table = JTable(model).apply {
            background = BG_CARD
            foreground = FG_MAIN
            gridColor = BORDER_DEF
            rowHeight = 26
            selectionBackground = Color(0x1E, 0x2D, 0x45)
            selectionForeground = Color.WHITE
        }

        val assignBtn = makeButton(t("Назначить на выбранный вызов", "Assign to selected call"), Color(0x1D, 0x4E, 0xD8), ACCENT_BLUE).apply {
            addActionListener {
                val row = table.selectedRow
                val incId = latestSnapshot.selectedIncidentId
                if (row < 0 || incId == null) {
                    JOptionPane.showMessageDialog(this, t("Выберите инцидент в ленте и бойца в таблице.", "Select an incident and a unit."), "TAK CAD", JOptionPane.INFORMATION_MESSAGE)
                    return@addActionListener
                }
                val uid = model.getValueAt(row, 0) as String
                store.assignUnit(incId, uid)
            }
        }

        val frame = JFrame(t("TAK CAD — Личный состав", "TAK CAD — Personnel")).apply {
            defaultCloseOperation = WindowConstants.DISPOSE_ON_CLOSE
            setSize(760, 400)
            setLocationRelativeTo(this@TakCadPanel)
            contentPane.background = BG_DARK
            layout = BorderLayout(6, 6)
            add(JScrollPane(table), BorderLayout.CENTER)
            add(JPanel(FlowLayout(FlowLayout.RIGHT)).apply {
                background = BG_DARK
                add(assignBtn)
            }, BorderLayout.SOUTH)
        }
        personnelFrame = frame
        renderPersonnel(latestSnapshot)
        frame.isVisible = true
    }

    private fun renderPersonnel(snap: TakxSnapshot) {
        val model = personnelTableModel ?: return
        model.rowCount = 0
        for (u in snap.units) {
            val statusStr = when (u.dispatchUnit.status) {
                UnitStatus.PATROL -> t("ПАТРУЛЬ", "PATROL")
                UnitStatus.ASSIGNED -> t("НА ВЫЗОВЕ", "ASSIGNED")
                UnitStatus.INACTIVE -> t("НЕАКТИВЕН", "INACTIVE")
            }
            model.addRow(arrayOf(
                u.uid,
                u.callsign ?: u.uid,
                u.resolveSquadKey(),
                statusStr,
                u.dispatchUnit.incidentId ?: "—",
                u.dispatchUnit.battery?.let { "$it%" } ?: "—"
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

    private fun makeSmallButton(text: String, bg: Color, borderColor: Color, onClick: () -> Unit): JButton = JButton(text).apply {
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
