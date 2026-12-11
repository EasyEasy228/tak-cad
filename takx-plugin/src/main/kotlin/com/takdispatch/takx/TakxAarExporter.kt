package com.takdispatch.takx

import com.takdispatch.core.models.IncidentCotEvent
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

object TakxAarExporter {

    private val fileTs = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").withZone(ZoneId.systemDefault())
    private val humanTs = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneId.systemDefault())

    fun exportHtml(incidents: List<IncidentCotEvent>, resolveCallsign: (String) -> String): File {
        val dir = File(System.getProperty("user.home"), "Documents/TAK-CAD-AAR")
        dir.mkdirs()
        val out = File(dir, "AAR-${fileTs.format(Instant.now())}.html")

        val sb = StringBuilder()
        sb.appendLine("<!DOCTYPE html><html lang='ru'><head><meta charset='utf-8'/>")
        sb.appendLine("<title>TAK CAD — After-Action Report (AAR)</title>")
        sb.appendLine("<style>")
        sb.appendLine("body{font-family:'Segoe UI',Arial,sans-serif;background:#0e121a;color:#e6edf3;margin:24px;}")
        sb.appendLine("h1{margin:0 0 6px;color:#fff;} .meta{color:#9baac0;margin-bottom:20px;font-size:13px;}")
        sb.appendLine(".card{background:#141a26;border:1px solid #2e3a4d;border-radius:8px;padding:14px;margin-bottom:14px;}")
        sb.appendLine(".hdr{font-weight:700;font-size:15px;color:#fff;} .badge{display:inline-block;padding:2px 8px;border-radius:4px;font-size:11px;margin-left:8px;}")
        sb.appendLine(".EMERGENCY{background:#7f1d1d;color:#fecaca;} .URGENT{background:#78350f;color:#fde68a;} .NORMAL{background:#1e3a8a;color:#bfdbfe;}")
        sb.appendLine(".sub{color:#93c5fd;font-size:12px;margin:6px 0;} .notes{color:#cfd8dc;margin:6px 0;}")
        sb.appendLine("ul{margin:6px 0 0 18px;padding:0;color:#cbd5e1;font-size:12px;}")
        sb.appendLine("</style></head><body>")
        sb.appendLine("<h1>TAK CAD — After-Action Report (AAR)</h1>")
        sb.appendLine("<div class='meta'>Сформировано: ${humanTs.format(Instant.now())} &nbsp;|&nbsp; Всего инцидентов: ${incidents.size}</div>")

        for (evt in incidents.sortedByDescending { it.incident.createdAtUtc }) {
            val inc = evt.incident
            val crew = if (inc.assignedUnits.isEmpty()) "—" else inc.assignedUnits.joinToString(", ") { esc(resolveCallsign(it)) }
            sb.appendLine("<div class='card'>")
            sb.appendLine("<div class='hdr'>${esc(inc.id)} • ${esc(inc.category)} <span class='badge ${inc.priority.wire}'>${inc.priority.wire}</span> <span class='badge'>${inc.state.wire}</span></div>")
            sb.appendLine("<div class='sub'>Координаты: ${"%.5f".format(evt.point.lat)}, ${"%.5f".format(evt.point.lon)} &nbsp;|&nbsp; Создан: ${humanTs.format(inc.createdAtUtc)} &nbsp;|&nbsp; Экипажи: $crew</div>")
            if (!inc.notes.isNullOrBlank()) {
                sb.appendLine("<div class='notes'>${esc(inc.notes!!)}</div>")
            }
            if (inc.logs.isNotEmpty()) {
                sb.appendLine("<ul>")
                for (l in inc.logs) {
                    sb.appendLine("<li><b>[${esc(l.time)}] ${esc(l.unit)}:</b> ${esc(l.text)}</li>")
                }
                sb.appendLine("</ul>")
            }
            sb.appendLine("</div>")
        }

        sb.appendLine("</body></html>")
        out.writeText(sb.toString(), Charsets.UTF_8)
        return out
    }

    private fun esc(s: String): String =
        s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
}
