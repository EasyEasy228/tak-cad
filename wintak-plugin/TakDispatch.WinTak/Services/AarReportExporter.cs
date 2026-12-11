using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.IO;
using System.Linq;
using System.Net;
using System.Text;

namespace TakDispatch.WinTak.Services
{
    public static class AarReportExporter
    {
        public static string ExportHtmlReport(
            IEnumerable<IncidentCardVm> active,
            IEnumerable<IncidentCardVm> archived,
            IEnumerable<UnitRowVm> units,
            bool russian)
        {
            var dir = Path.Combine(
                Environment.GetFolderPath(Environment.SpecialFolder.ApplicationData),
                "WinTAK",
                "TakCad",
                "reports");
            Directory.CreateDirectory(dir);
            var filePath = Path.Combine(dir, $"TAK_CAD_AAR_{DateTime.Now:yyyyMMdd_HHmmss}.html");

            var activeList = active.ToList();
            var archivedList = archived.ToList();
            var unitList = units.ToList();
            var allIncidents = activeList.Concat(archivedList).ToList();

            var sb = new StringBuilder();
            sb.AppendLine("<!DOCTYPE html><html lang=\"" + (russian ? "ru" : "en") + "\"><head><meta charset=\"UTF-8\">");
            sb.AppendLine("<title>TAK CAD — After Action Report (AAR)</title>");
            sb.AppendLine("<style>");
            sb.AppendLine("body{font-family:'Segoe UI',Arial,sans-serif;background:#0e121a;color:#e6edf3;margin:24px;}");
            sb.AppendLine(".hdr{display:flex;justify-content:space-between;align-items:center;border-bottom:2px solid #3b82f6;padding-bottom:12px;margin-bottom:20px;}");
            sb.AppendLine(".cards{display:flex;gap:12px;margin-bottom:20px;}.kpi{background:#141a26;border:1px solid #2a3548;border-radius:8px;padding:12px 18px;}");
            sb.AppendLine(".kpi b{font-size:22px;display:block;color:#60a5fa;}");
            sb.AppendLine("table{width:100%;border-collapse:collapse;background:#141a26;margin-bottom:22px;}");
            sb.AppendLine("th,td{border:1px solid #2a3548;padding:8px 10px;text-align:left;vertical-align:top;font-size:13px;}");
            sb.AppendLine("th{background:#202836;color:#9baac0;} .btn{background:#2563eb;color:#fff;border:none;padding:8px 14px;border-radius:6px;cursor:pointer;font-weight:bold;}");
            sb.AppendLine(".log{font-size:12px;color:#cbd5e1;margin:2px 0;}");
            sb.AppendLine("@media print{body{background:#fff;color:#000;} .kpi,table,th,td{background:#fff;color:#000;border-color:#999;} .btn{display:none;}}");
            sb.AppendLine("</style></head><body>");

            sb.AppendLine("<div class=\"hdr\"><div>");
            sb.AppendLine($"<h1 style=\"margin:0\">TAK CAD — {(russian ? "Отчёт по операции (AAR)" : "After Action Report (AAR)")}</h1>");
            sb.AppendLine($"<div style=\"color:#9baac0;font-size:13px\">{(russian ? "Сформировано" : "Generated")}: {DateTime.Now:yyyy-MM-dd HH:mm:ss}</div>");
            sb.AppendLine("</div><button class=\"btn\" onclick=\"window.print()\">" + (russian ? "Печать / Сохранить в PDF" : "Print / Save as PDF") + "</button></div>");

            sb.AppendLine("<div class=\"cards\">");
            sb.AppendLine($"<div class=\"kpi\"><b>{allIncidents.Count}</b>{(russian ? "Всего инцидентов" : "Total Incidents")}</div>");
            sb.AppendLine($"<div class=\"kpi\"><b>{activeList.Count}</b>{(russian ? "Активных" : "Active")}</div>");
            sb.AppendLine($"<div class=\"kpi\"><b>{archivedList.Count}</b>{(russian ? "Завершённых" : "Closed")}</div>");
            sb.AppendLine($"<div class=\"kpi\"><b>{unitList.Count}</b>{(russian ? "Экипажей на связи" : "Units Tracked")}</div>");
            sb.AppendLine("</div>");

            sb.AppendLine($"<h2>{(russian ? "Журнал инцидентов" : "Incident Log")}</h2>");
            sb.AppendLine("<table><thead><tr>");
            sb.AppendLine($"<th>ID</th><th>{(russian ? "Категория / Приоритет" : "Category / Priority")}</th><th>{(russian ? "Статус" : "State")}</th><th>{(russian ? "Координаты" : "Coordinates")}</th><th>{(russian ? "Экипажи" : "Units")}</th><th>{(russian ? "Описание и доклады" : "Notes & Logs")}</th>");
            sb.AppendLine("</tr></thead><tbody>");

            foreach (var inc in allIncidents)
            {
                var logsHtml = string.Join("", inc.Model.Incident.Logs.Select(l =>
                    $"<div class=\"log\">[{WebUtility.HtmlEncode(l.Time)}] <b>{WebUtility.HtmlEncode(l.Unit)}</b>: {WebUtility.HtmlEncode(l.Text)}</div>"));
                sb.AppendLine("<tr>");
                sb.AppendLine($"<td><b>{WebUtility.HtmlEncode(inc.Id)}</b><br/><span style=\"font-size:11px;color:#9baac0\">{inc.Model.Incident.CreatedAtUtc:HH:mm:ss}Z</span></td>");
                sb.AppendLine($"<td>{WebUtility.HtmlEncode(inc.Category)}<br/><span style=\"color:{inc.AccentHex}\">{inc.Priority}</span></td>");
                sb.AppendLine($"<td>{WebUtility.HtmlEncode(inc.StateLabel)}</td>");
                sb.AppendLine($"<td>{inc.Model.Point.Lat:F5}, {inc.Model.Point.Lon:F5}</td>");
                sb.AppendLine($"<td>{WebUtility.HtmlEncode(inc.AssignedSummary)}</td>");
                sb.AppendLine($"<td><div>{WebUtility.HtmlEncode(inc.Notes)}</div>{logsHtml}</td>");
                sb.AppendLine("</tr>");
            }
            sb.AppendLine("</tbody></table></body></html>");

            File.WriteAllText(filePath, sb.ToString(), Encoding.UTF8);
            try
            {
                Process.Start(new ProcessStartInfo(filePath) { UseShellExecute = true });
            }
            catch { }
            return filePath;
        }
    }
}
