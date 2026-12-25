package com.vinnovateit.latch.core.stats

import com.vinnovateit.latch.core.model.PortalSessionRecord
import com.vinnovateit.latch.core.mp.JOutputStream as OutputStream
import com.vinnovateit.latch.core.mp.KSimpleDateFormat as SimpleDateFormat
import com.vinnovateit.latch.core.mp.KDate as Date
import com.vinnovateit.latch.core.mp.KLocale as Locale
import com.vinnovateit.latch.core.mp.formatUs
import com.vinnovateit.latch.core.mp.wrapReportSink

/**
 * Exports the session history as a single, small HTML file: one sortable
 * table, a black-and-white Latch mark, no bundled fonts (system stack only)
 * and no colour. It stays readable on a phone or in print; sorting is a
 * few lines of inline JavaScript with no external dependencies.
 */
fun generatePortalHtmlReport(
    sessions: List<PortalSessionRecord>,
    outputStream: Any,
    appVersion: String,
    userId: String? = ""
) {
    val writer = wrapReportSink(outputStream)
    val dateFormat = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
    val generatedAt = dateFormat.format(Date())
    val sessionUnit = if (sessions.size == 1) "session" else "sessions"
    val totalBytes = sessions.sumOf { if (it.totalBytes > 0) it.totalBytes else (it.uploadBytes + it.downloadBytes) }
    val totalDuration = formatDurationWords(sessions.sumOf { it.durationMillis })

    val rowsHtml = buildString {
        sessions.forEach { s ->
            val login = if (s.loginTime > 0) dateFormat.format(Date(s.loginTime)) else "-"
            val logout = if (s.logoutTime > 0) dateFormat.format(Date(s.logoutTime)) else "-"
            val duration = s.durationFormatted.ifBlank { formatDurationWords(s.durationMillis) }
            val total = if (s.totalBytes > 0) s.totalBytes else (s.uploadBytes + s.downloadBytes)
            appendLine(
                "<tr>" +
                    "<td data-v=\"${s.loginTime}\">${escapeHtml(login)}</td>" +
                    "<td data-v=\"${s.logoutTime}\">${escapeHtml(logout)}</td>" +
                    "<td data-v=\"${s.durationMillis}\">${escapeHtml(duration)}</td>" +
                    "<td data-v=\"${escapeHtml(s.location.ifBlank { "Unknown" })}\">${escapeHtml(s.location.ifBlank { "Unknown" })}</td>" +
                    "<td data-v=\"${s.uploadBytes}\">${formatBytes(s.uploadBytes)}</td>" +
                    "<td data-v=\"${s.downloadBytes}\">${formatBytes(s.downloadBytes)}</td>" +
                    "<td data-v=\"$total\"><strong>${formatBytes(total)}</strong></td>" +
                    "</tr>"
            )
        }
        if (sessions.isEmpty()) {
            appendLine("<tr><td colspan=\"7\" class=\"empty\">No session data available.</td></tr>")
        }
    }

    val html = """<!DOCTYPE html>
<html lang="en">
<head>
<meta charset="UTF-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>Latch Session Report</title>
<style>
*{box-sizing:border-box;margin:0}
body{font:15px/1.5 system-ui,-apple-system,"Segoe UI",sans-serif;color:#111;padding:16px}
main{max-width:960px;margin:0 auto}
header{display:flex;align-items:center;gap:12px;border-bottom:1px solid #111;padding-bottom:12px;margin-bottom:16px}
h1{font-size:18px}
.meta{color:#555;font-size:13px}
.scroll{overflow-x:auto;border:1px solid #111}
table{width:100%;border-collapse:collapse;font-size:13px}
th,td{padding:8px 12px;text-align:left;border-bottom:1px solid #999;white-space:nowrap}
th{cursor:pointer;user-select:none;border-bottom:1px solid #111}
th:hover{background:#eee}
th[aria-sort]{font-weight:800}
tbody tr:last-child td{border-bottom:none}
.empty{text-align:center;color:#555;padding:24px}
@media(max-width:600px){body{padding:8px;font-size:14px}h1{font-size:16px}}
@media print{body{padding:0}.scroll{overflow:visible;border-color:#000}}
</style>
</head>
<body>
<main>
<header>
<svg width="42" height="30" viewBox="0 0 50 36" role="img" aria-label="Latch">
<path d="M 17.96 23.886 L 22.941 28.654 L 17.839 33.361 C 16.024 34.959 13.707 34.99 11.64 34.339 C 10.925 34.113 10.3 33.674 9.758 33.155 C 6.525 30.057 5.381 28.706 2.368 25.228 C 2.154 24.981 1.956 24.719 1.788 24.439 C -0.224 21.083 -0.416 18.358 0.605 13.134 C 0.711 12.591 0.889 12.061 1.156 11.575 C 2.619 8.908 4.817 6.413 9.354 1.823 C 9.783 1.39 10.269 1.007 10.819 0.744 C 13.281 -0.431 14.9 -0.158 17.596 1.169 L 28.95 12.113 C 29.214 12.366 29.43 12.668 29.573 13.005 C 31.041 16.474 30.533 18.28 29.349 21.152 C 25.189 17.183 18.659 11.282 18.659 11.282 C 17.979 10.873 14.194 9.674 12.19 11.859 C 10.186 14.045 8.413 19.978 12.706 23.369 C 14.34 24.65 15.522 24.68 17.96 23.886 Z" fill="#111"/>
<path d="M 15.033 27.516 C 17.671 29.149 19.348 29.308 22.352 28.062 L 20.196 25.982 C 18.953 24.784 17.966 23.839 17.945 23.891 C 16.24 24.465 15.451 24.466 14.061 24.053 C 12.964 23.61 12.454 23.215 11.692 22.292 L 10.842 21.199 L 11.389 22.383 C 12.302 24.577 13.058 25.713 15.033 27.516 Z" fill="#111"/>
<path d="M 15.519 10.63 C 13.119 10.925 12.128 11.445 10.934 13.85 C 11.427 12.316 11.847 11.464 12.908 9.962 C 14.912 7.205 16.061 6.311 18.162 6.166 C 20.883 5.84 22.377 6.348 24.995 8.261 L 29.247 12.391 C 30.828 15.317 30.982 17.509 29.346 21.164 L 20.774 13.211 C 18.782 11.296 17.615 10.669 15.519 10.63 Z" fill="#111"/>
<path d="M 31.368 12.114 L 26.387 7.346 L 31.489 2.639 C 33.623 0.761 36.448 1.048 38.748 2.062 C 42.466 5.583 43.608 6.901 46.555 10.304 L 46.671 10.438 C 47.077 10.907 47.457 11.402 47.762 11.942 C 49.473 14.966 49.686 17.564 48.864 22.117 C 48.676 23.161 48.338 24.178 47.792 25.087 C 46.397 27.405 44.341 29.736 40.555 33.588 C 39.743 34.414 38.833 35.172 37.75 35.582 C 36.243 36.152 35.01 36.121 33.514 35.599 C 32.299 35.175 31.261 34.377 30.335 33.485 L 20.378 23.888 C 20.114 23.633 19.898 23.332 19.755 22.995 C 18.288 19.526 18.795 17.72 19.979 14.848 C 24.139 18.817 30.669 24.718 30.669 24.718 C 31.349 25.128 35.134 26.326 37.138 24.141 C 39.143 21.955 40.915 16.022 36.622 12.631 C 34.988 11.35 33.806 11.32 31.368 12.114 Z" fill="#111"/>
<path d="M 26.994 7.938 L 31.355 12.136 C 33.06 11.563 33.925 11.571 35.315 11.984 C 36.413 12.428 36.874 12.786 37.636 13.708 L 38.486 14.802 L 37.94 13.617 C 37.026 11.424 36.27 10.287 34.295 8.485 C 31.657 6.852 29.998 6.692 26.994 7.938 Z" fill="#111"/>
<path d="M 33.803 25.408 C 36.203 25.112 37.195 24.532 38.389 22.127 C 37.895 23.66 37.475 24.512 36.415 26.014 C 34.41 28.771 33.261 29.665 31.161 29.811 C 28.439 30.137 26.945 29.628 24.327 27.715 L 20.075 23.585 C 18.273 20.781 18.436 18.436 19.924 14.808 L 28.582 22.8 C 30.573 24.715 31.707 25.369 33.803 25.408 Z" fill="#111"/>
</svg>
<div>
<h1>Latch Session Report</h1>
<div class="meta">${sessions.size} $sessionUnit · ${formatBytes(totalBytes)} · $totalDuration${if (userId.isNullOrBlank()) "" else " · user ${escapeHtml(userId)}"} · v${escapeHtml(appVersion)} · ${escapeHtml(generatedAt)}</div>
</div>
</header>
<div class="scroll">
<table>
<thead>
<tr><th data-k="0">Login</th><th data-k="1">Logout</th><th data-k="2">Duration</th><th data-k="3">Location</th><th data-k="4">Upload</th><th data-k="5">Download</th><th data-k="6">Total</th></tr>
</thead>
<tbody>
$rowsHtml</tbody>
</table>
</div>
</main>
<script>
document.querySelectorAll("th[data-k]").forEach(function(th){
th.addEventListener("click",function(){
var t=th.closest("table"),k=+th.dataset.k,asc=th.getAttribute("aria-sort")!=="ascending",rows=[].slice.call(t.tBodies[0].rows);
t.querySelectorAll("th[data-k]").forEach(function(o){o.removeAttribute("aria-sort")});
th.setAttribute("aria-sort",asc?"ascending":"descending");
rows.sort(function(a,b){var x=a.cells[k].dataset.v,y=b.cells[k].dataset.v,nx=parseFloat(x),ny=parseFloat(y);
var c=(!isNaN(nx)&&!isNaN(ny))?nx-ny:String(x).localeCompare(String(y));return asc?c:-c});
rows.forEach(function(r){t.tBodies[0].appendChild(r)});
});
});
</script>
</body>
</html>"""

    writer.write(html)
    writer.flush()
    writer.close()
}

private fun formatBytes(bytes: Long): String {
    return when {
        bytes >= 1024L * 1024L * 1024L -> formatUs("%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0))
        bytes >= 1024L * 1024L -> formatUs("%.2f MB", bytes / (1024.0 * 1024.0))
        bytes >= 1024L -> formatUs("%.2f KB", bytes / (1024.0 * 1024.0))
        else -> "$bytes B"
    }
}

private fun escapeHtml(text: String): String {
    return text.replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&#39;")
}
