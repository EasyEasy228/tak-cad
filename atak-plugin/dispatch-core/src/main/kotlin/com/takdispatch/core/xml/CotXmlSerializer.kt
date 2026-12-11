package com.takdispatch.core.xml

import com.takdispatch.core.models.*
import org.w3c.dom.Document
import org.w3c.dom.Element
import org.xml.sax.InputSource
import java.io.StringReader
import java.io.StringWriter
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory
import javax.xml.transform.OutputKeys
import javax.xml.transform.TransformerFactory
import javax.xml.transform.dom.DOMSource
import javax.xml.transform.stream.StreamResult

object CotXmlSerializer {

    private const val MAX_XML_CHARS = 256_000
    private const val MAX_ATTACHMENTS = 32
    private const val MAX_LOGS = 200
    private const val MAX_EXTRA_ATTRS = 64

    private val isoUtcFormatter: DateTimeFormatter =
        DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss'Z'").withZone(ZoneOffset.UTC)

    private val knownMedevacAttrs = setOf(
        "title", "freq", "urgent", "priority", "routine",
        "equipment_none", "security", "hlz_marking", "terrain_none"
    )

    fun formatUtc(instant: Instant): String =
        isoUtcFormatter.format(instant.truncatedTo(ChronoUnit.SECONDS))

    fun parseUtc(raw: String?, fallback: Instant): Instant {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty()) return fallback
        return runCatching { Instant.parse(text) }.getOrElse { fallback }
    }

    fun serializeIncidentEvent(evt: IncidentCotEvent, compactMesh: Boolean = false): String {
        val doc = newDocument()
        val uid = evt.uid.ifBlank { IncidentCotEvent.buildUid(evt.incident.id) }
        val type = evt.type.ifBlank { IncidentCotEvent.resolveCotType(evt.incident.priority, evt.incident.state) }

        val incEl = doc.createElement("dispatch_incident").apply {
            setAttribute("id", evt.incident.id)
            setAttribute("category", evt.incident.category)
            setAttribute("priority", evt.incident.priority.wire)
            setAttribute("state", evt.incident.state.wire)
            setAttribute("creator_uid", evt.incident.creatorUid)

            evt.incident.linkedUid?.takeIf { it.isNotBlank() }?.let {
                setAttribute("linked_uid", it)
            }

            val assigned = evt.incident.assignedUnits
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinct()
            if (assigned.isNotEmpty()) {
                setAttribute("assigned_units", assigned.joinToString(","))
            }

            setAttribute("created_at", formatUtc(evt.incident.createdAtUtc))
            evt.incident.updatedAtUtc?.let { setAttribute("updated_at", formatUtc(it)) }
            evt.incident.notes?.let { setAttribute("notes", it) }
            evt.incident.videoUrl?.takeIf { it.isNotBlank() }?.let { setAttribute("video_url", it) }

            if (!compactMesh && evt.incident.attachments.isNotEmpty()) {
                val attachmentsEl = doc.createElement("attachments")
                for (photo in evt.incident.attachments) {
                    val photoEl = doc.createElement("photo")
                    photoEl.setAttribute("url", photo.url)
                    photoEl.setAttribute("local_hash", photo.localHash)
                    attachmentsEl.appendChild(photoEl)
                }
                appendChild(attachmentsEl)
            }

            if (!compactMesh && evt.incident.logs.isNotEmpty()) {
                val logsEl = doc.createElement("logs")
                for (log in evt.incident.logs) {
                    val entryEl = doc.createElement("entry")
                    entryEl.setAttribute("time", log.time)
                    entryEl.setAttribute("unit", log.unit)
                    entryEl.setAttribute("text", log.text)
                    logsEl.appendChild(entryEl)
                }
                appendChild(logsEl)
            }
        }

        val detailEl = doc.createElement("detail")
        if (evt.callsign.isNotEmpty()) {
            val contactEl = doc.createElement("contact")
            contactEl.setAttribute("callsign", evt.callsign)
            detailEl.appendChild(contactEl)
        }
        detailEl.appendChild(incEl)

        evt.medevac?.let { m ->
            val medEl = doc.createElement("medevac").apply {
                setAttribute("title", m.title)
                m.freq?.takeIf { it.isNotBlank() }?.let { setAttribute("freq", it) }
                setAttribute("urgent", m.urgent.toString())
                setAttribute("priority", m.priority.toString())
                setAttribute("routine", m.routine.toString())
                setAttribute("equipment_none", if (m.equipmentNone) "true" else "false")
                setAttribute("security", m.security.toString())
                setAttribute("hlz_marking", m.hlzMarking.toString())
                setAttribute("terrain_none", if (m.terrainNone) "true" else "false")
                for ((k, v) in m.extraAttributes) {
                    if (k !in knownMedevacAttrs) setAttribute(k, v)
                }
            }
            detailEl.appendChild(medEl)
        }

        val root = buildEventElement(
            doc, uid, type, evt.timeUtc, evt.startUtc, evt.staleUtc, evt.how, evt.point, detailEl
        )
        doc.appendChild(root)
        return documentToString(doc)
    }

    fun parseIncidentEvent(xml: String): IncidentCotEvent? {
        if (xml.isBlank()) return null
        val doc = parseDocumentOrNull(xml) ?: return null
        val root = doc.documentElement ?: return null
        if (root.tagName != "event") return null

        val detail = firstChildElement(root, "detail") ?: return null
        val incEl = firstChildElement(detail, "dispatch_incident") ?: return null
        val id = incEl.getAttribute("id").trim()
        if (id.isEmpty()) return null

        val expectedUid = IncidentCotEvent.buildUid(id)
        val rawUid = attrOrNull(root, "uid")?.trim()
        if (!rawUid.isNullOrEmpty() && rawUid != expectedUid) {
            return null
        }

        val now = Instant.now()
        val timeUtc = parseUtc(attrOrNull(root, "time"), now)
        val startUtc = parseUtc(attrOrNull(root, "start"), timeUtc)
        val staleUtc = parseUtc(attrOrNull(root, "stale"), timeUtc.plus(Duration.ofHours(6)))
        val point = parsePoint(firstChildElement(root, "point"))
        val callsign = firstChildElement(detail, "contact")?.let { attrOrNull(it, "callsign") }.orEmpty()

        val assignedUnits = attrOrNull(incEl, "assigned_units")
            ?.split(',')
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() }
            ?.distinct()
            ?: emptyList()

        val updatedAtUtc = attrOrNull(incEl, "updated_at")
            ?.takeIf { it.isNotBlank() }
            ?.let { parseUtc(it, timeUtc) }

        val attachments = mutableListOf<IncidentPhoto>()
        firstChildElement(incEl, "attachments")?.let { attEl ->
            for (photoEl in childElements(attEl, "photo").take(MAX_ATTACHMENTS)) {
                attachments.add(
                    IncidentPhoto(
                        url = attrOrNull(photoEl, "url").orEmpty(),
                        localHash = attrOrNull(photoEl, "local_hash").orEmpty()
                    )
                )
            }
        }

        val logs = mutableListOf<IncidentLogEntry>()
        firstChildElement(incEl, "logs")?.let { logsEl ->
            for (entryEl in childElements(logsEl, "entry").take(MAX_LOGS)) {
                logs.add(
                    IncidentLogEntry(
                        time = attrOrNull(entryEl, "time").orEmpty(),
                        unit = attrOrNull(entryEl, "unit").orEmpty(),
                        text = attrOrNull(entryEl, "text").orEmpty()
                    )
                )
            }
        }

        val medevac = firstChildElement(detail, "medevac")?.let { medEl ->
            val extras = linkedMapOf<String, String>()
            val attrs = medEl.attributes
            for (i in 0 until attrs.length) {
                if (extras.size >= MAX_EXTRA_ATTRS) break
                val node = attrs.item(i)
                if (node.nodeName !in knownMedevacAttrs) {
                    extras[node.nodeName] = node.nodeValue
                }
            }
            MedevacData(
                title = attrOrNull(medEl, "title").orEmpty(),
                freq = attrOrNull(medEl, "freq"),
                urgent = attrOrNull(medEl, "urgent")?.toIntOrNull() ?: 1,
                priority = attrOrNull(medEl, "priority")?.toIntOrNull() ?: 0,
                routine = attrOrNull(medEl, "routine")?.toIntOrNull() ?: 0,
                equipmentNone = attrOrNull(medEl, "equipment_none")?.toBooleanStrictOrNull() ?: true,
                security = attrOrNull(medEl, "security")?.toIntOrNull() ?: 0,
                hlzMarking = attrOrNull(medEl, "hlz_marking")?.toIntOrNull() ?: 3,
                terrainNone = attrOrNull(medEl, "terrain_none")?.toBooleanStrictOrNull() ?: true,
                extraAttributes = extras
            )
        }

        return IncidentCotEvent(
            uid = expectedUid,
            type = attrOrNull(root, "type") ?: IncidentCotEvent.TYPE_NORMAL,
            timeUtc = timeUtc,
            startUtc = startUtc,
            staleUtc = staleUtc,
            how = attrOrNull(root, "how") ?: "h-g-i-g-o",
            point = point,
            callsign = callsign,
            incident = DispatchIncident(
                id = id,
                category = attrOrNull(incEl, "category") ?: "OTHER",
                priority = IncidentPriority.fromWire(attrOrNull(incEl, "priority")),
                state = IncidentState.fromWire(attrOrNull(incEl, "state")),
                creatorUid = attrOrNull(incEl, "creator_uid").orEmpty(),
                linkedUid = emptyToNull(attrOrNull(incEl, "linked_uid")),
                assignedUnits = assignedUnits,
                createdAtUtc = parseUtc(attrOrNull(incEl, "created_at"), timeUtc),
                updatedAtUtc = updatedAtUtc,
                notes = if (incEl.hasAttribute("notes")) incEl.getAttribute("notes") else null,
                videoUrl = emptyToNull(attrOrNull(incEl, "video_url")),
                attachments = attachments,
                logs = logs
            ),
            medevac = medevac
        )
    }

    fun serializeUnitEvent(evt: UnitCotEvent): String {
        val doc = newDocument()
        val detailEl = doc.createElement("detail")
        evt.callsign?.takeIf { it.isNotBlank() }?.let { cs ->
            val contactEl = doc.createElement("contact")
            contactEl.setAttribute("callsign", cs)
            detailEl.appendChild(contactEl)
        }
        detailEl.appendChild(buildDispatchUnitElement(doc, evt.dispatchUnit))

        val root = buildEventElement(
            doc, evt.uid, evt.type, evt.timeUtc, evt.startUtc, evt.staleUtc, evt.how, evt.point, detailEl
        )
        doc.appendChild(root)
        return documentToString(doc)
    }

    fun attachDispatchUnitToEventXml(existingCotEventXml: String, unit: DispatchUnit): String {
        require(existingCotEventXml.isNotBlank()) { "Existing CoT event XML cannot be empty." }
        val doc = parseDocumentOrNull(existingCotEventXml)
            ?: throw IllegalArgumentException("Invalid CoT event XML.")
        val root = doc.documentElement ?: throw IllegalStateException("Missing root <event> element.")
        val detail = firstChildElement(root, "detail") ?: doc.createElement("detail").also { root.appendChild(it) }

        for (existing in childElements(detail, "dispatch_unit")) {
            detail.removeChild(existing)
        }
        detail.appendChild(buildDispatchUnitElement(doc, unit))
        return documentToString(doc)
    }

    fun parseUnitEvent(xml: String): UnitCotEvent? {
        if (xml.isBlank()) return null
        val doc = parseDocumentOrNull(xml) ?: return null
        val root = doc.documentElement ?: return null
        if (root.tagName != "event") return null

        val detail = firstChildElement(root, "detail") ?: return null
        val unitEl = firstChildElement(detail, "dispatch_unit") ?: return null

        val now = Instant.now()
        val timeUtc = parseUtc(attrOrNull(root, "time"), now)

        val groupEl = firstChildElement(detail, "__group")
        return UnitCotEvent(
            uid = attrOrNull(root, "uid").orEmpty(),
            type = attrOrNull(root, "type") ?: "a-f-G-U-C",
            timeUtc = timeUtc,
            startUtc = parseUtc(attrOrNull(root, "start"), timeUtc),
            staleUtc = parseUtc(attrOrNull(root, "stale"), timeUtc.plus(Duration.ofMinutes(5))),
            how = attrOrNull(root, "how") ?: "m-g",
            point = parsePoint(firstChildElement(root, "point")),
            callsign = emptyToNull(firstChildElement(detail, "contact")?.let { attrOrNull(it, "callsign") }),
            teamName = emptyToNull(groupEl?.let { attrOrNull(it, "name") }),
            teamRole = emptyToNull(groupEl?.let { attrOrNull(it, "role") }),
            dispatchUnit = DispatchUnit(
                status = UnitStatus.fromWire(attrOrNull(unitEl, "status")),
                incidentId = emptyToNull(attrOrNull(unitEl, "incident_id")),
                alertRadiusMeters = attrOrNull(unitEl, "alert_radius_m")?.toIntOrNull()
                    ?: DispatchUnit.DEFAULT_ALERT_RADIUS_METERS,
                battery = attrOrNull(unitEl, "battery")?.toIntOrNull()
            )
        )
    }

    private fun buildDispatchUnitElement(doc: Document, unit: DispatchUnit): Element {
        return doc.createElement("dispatch_unit").apply {
            setAttribute("status", unit.status.wire)
            unit.incidentId?.takeIf { it.isNotBlank() }?.let { setAttribute("incident_id", it) }
            setAttribute("alert_radius_m", unit.alertRadiusMeters.toString())
            unit.battery?.let { setAttribute("battery", it.toString()) }
        }
    }

    private fun buildEventElement(
        doc: Document,
        uid: String,
        type: String,
        timeUtc: Instant,
        startUtc: Instant,
        staleUtc: Instant,
        how: String,
        point: GeoPoint,
        detailEl: Element
    ): Element {
        val pointEl = doc.createElement("point").apply {
            setAttribute("lat", point.lat.toString())
            setAttribute("lon", point.lon.toString())
            setAttribute("hae", point.hae.toString())
            setAttribute("ce", point.ce.toString())
            setAttribute("le", point.le.toString())
        }
        return doc.createElement("event").apply {
            setAttribute("version", "2.0")
            setAttribute("uid", uid)
            setAttribute("type", type)
            setAttribute("time", formatUtc(timeUtc))
            setAttribute("start", formatUtc(startUtc))
            setAttribute("stale", formatUtc(staleUtc))
            setAttribute("how", how)
            appendChild(pointEl)
            appendChild(detailEl)
        }
    }

    private fun parsePoint(pointEl: Element?): GeoPoint {
        if (pointEl == null) return GeoPoint()
        return GeoPoint(
            lat = attrOrNull(pointEl, "lat")?.toDoubleOrNull() ?: 0.0,
            lon = attrOrNull(pointEl, "lon")?.toDoubleOrNull() ?: 0.0,
            hae = attrOrNull(pointEl, "hae")?.toDoubleOrNull() ?: 0.0,
            ce = attrOrNull(pointEl, "ce")?.toDoubleOrNull() ?: 10.0,
            le = attrOrNull(pointEl, "le")?.toDoubleOrNull() ?: 10.0
        )
    }

    fun buildForceDeleteXml(targetUid: String, now: Instant = Instant.now()): String {
        val doc = newDocument()
        val delUid = "DELETE-${java.util.UUID.randomUUID().toString().replace("-", "").take(12)}"
        val detailEl = doc.createElement("detail").apply {
            val linkEl = doc.createElement("link").apply {
                setAttribute("uid", targetUid)
                setAttribute("relation", "none")
                setAttribute("type", "none")
            }
            appendChild(linkEl)
            appendChild(doc.createElement("__forcedelete"))
        }
        val root = buildEventElement(
            doc = doc,
            uid = delUid,
            type = "t-x-d-d",
            timeUtc = now,
            startUtc = now,
            staleUtc = now.plusSeconds(30),
            how = "h-g-i-g-o",
            point = GeoPoint(0.0, 0.0, 0.0, 9999999.0, 9999999.0),
            detailEl = detailEl
        )
        doc.appendChild(root)
        return documentToString(doc)
    }

    private fun newDocument(): Document = newBuilderFactory().newDocumentBuilder().newDocument()

    private fun parseDocumentOrNull(xml: String): Document? {
        if (xml.length > MAX_XML_CHARS) return null
        if (xml.contains("<!DOCTYPE", ignoreCase = true) || xml.contains("<!ENTITY", ignoreCase = true)) return null
        return runCatching {
            val builder = newBuilderFactory().newDocumentBuilder()
            builder.setErrorHandler(null)
            builder.parse(InputSource(StringReader(xml)))
        }.getOrNull()
    }

    private fun newBuilderFactory(): DocumentBuilderFactory {
        return DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = false
            runCatching { isExpandEntityReferences = false }
            runCatching { isXIncludeAware = false }
            runCatching { setFeature("http://javax.xml.XMLConstants/feature/secure-processing", true) }
            runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
            runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
            runCatching { setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
            runCatching { setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false) }
            runCatching { setAttribute("http://javax.xml.XMLConstants/property/accessExternalDTD", "") }
            runCatching { setAttribute("http://javax.xml.XMLConstants/property/accessExternalSchema", "") }
        }
    }

    private fun documentToString(doc: Document): String {
        val transformer = TransformerFactory.newInstance().newTransformer().apply {
            setOutputProperty(OutputKeys.ENCODING, "UTF-8")
            setOutputProperty(OutputKeys.INDENT, "yes")
        }
        val writer = StringWriter()
        transformer.transform(DOMSource(doc), StreamResult(writer))
        return writer.toString()
    }

    private fun firstChildElement(parent: Element, tagName: String): Element? {
        val nodes = parent.childNodes
        for (i in 0 until nodes.length) {
            val n = nodes.item(i)
            if (n is Element && n.tagName == tagName) return n
        }
        return null
    }

    private fun childElements(parent: Element, tagName: String): List<Element> {
        val result = mutableListOf<Element>()
        val nodes = parent.childNodes
        for (i in 0 until nodes.length) {
            val n = nodes.item(i)
            if (n is Element && n.tagName == tagName) result.add(n)
        }
        return result
    }

    private fun attrOrNull(el: Element, name: String): String? =
        if (el.hasAttribute(name)) el.getAttribute(name) else null

    private fun emptyToNull(raw: String?): String? =
        raw?.trim()?.takeIf { it.isNotEmpty() }
}
