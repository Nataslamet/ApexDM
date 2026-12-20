package com.apexdm.app

/**
 * Parser subtitle SRT & WebVTT murni (tanpa dependensi Android)
 * agar bisa diuji di harness JVM.
 */
object Subtitle {

    data class Cue(val startMs: Long, val endMs: Long, val text: String)

    private val TIME_RE = Regex(
        """(?:(\d+):)?(\d{1,2}):(\d{2})[,.](\d{1,3})""")
    private val TAG_RE = Regex("""<[^>]*>""")
    private val ASS_TAG_RE = Regex("""\{\\[^}]*\}""")

    /** "00:01:23,456" / "01:23.456" / "1:02:03.5" -> milidetik; gagal -> null. */
    private fun parseTime(s: String): Long? {
        val m = TIME_RE.find(s.trim()) ?: return null
        val h = m.groupValues[1].toLongOrNull() ?: 0L
        val min = m.groupValues[2].toLongOrNull() ?: return null
        val sec = m.groupValues[3].toLongOrNull() ?: return null
        val frac = m.groupValues[4].padEnd(3, '0').take(3).toLongOrNull() ?: 0L
        return ((h * 60 + min) * 60 + sec) * 1000 + frac
    }

    private fun cleanText(raw: String): String {
        var t = raw
        t = ASS_TAG_RE.replace(t, "")
        t = TAG_RE.replace(t, "")
        t = t.replace("&nbsp;", " ")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&apos;", "'")
            .replace("&amp;", "&")
        return t.lines().map { it.trim() }.filter { it.isNotEmpty() }
            .joinToString("\n").trim()
    }

    /**
     * Parse isi file .srt atau .vtt menjadi daftar cue terurut waktu mulai.
     * Blok NOTE/STYLE/REGION (VTT), nomor urut (SRT), identifier cue (VTT),
     * dan pengaturan posisi setelah timestamp akhir diabaikan.
     */
    fun parse(text: String): List<Cue> {
        val normalized = text.removePrefix("\uFEFF")
            .replace("\r\n", "\n").replace('\r', '\n')
        val blocks = normalized.split(Regex("""\n[ \t]*\n"""))
        val cues = mutableListOf<Cue>()
        for (block in blocks) {
            val lines = block.lines().map { it.trim() }.filter { it.isNotEmpty() }
            if (lines.isEmpty()) continue
            val first = lines[0].uppercase()
            if (first.startsWith("WEBVTT") || first == "NOTE" ||
                first.startsWith("NOTE ") || first == "STYLE" || first == "REGION") {
                // Header WEBVTT bisa menempel satu blok dengan cue pertama
                // bila tidak ada baris kosong; tangani dengan lanjut memindai.
                if (!first.startsWith("WEBVTT")) continue
            }
            val arrowIdx = lines.indexOfFirst { it.contains("-->") }
            if (arrowIdx < 0) continue
            val parts = lines[arrowIdx].split("-->")
            if (parts.size < 2) continue
            val start = parseTime(parts[0]) ?: continue
            // Timestamp akhir bisa diikuti pengaturan VTT (align:, position:, dll).
            val end = parseTime(parts[1].trim().substringBefore(' ')
                .substringBefore('\t')) ?: continue
            if (end <= start) continue
            val body = cleanText(lines.drop(arrowIdx + 1).joinToString("\n"))
            if (body.isEmpty()) continue
            cues.add(Cue(start, end, body))
        }
        return cues.sortedBy { it.startMs }
    }

    /** Teks cue yang aktif pada [posMs], atau null bila tidak ada. */
    fun cueAt(cues: List<Cue>, posMs: Long): String? {
        if (cues.isEmpty() || posMs < 0) return null
        // Cue terakhir yang mulai <= posMs (binary search).
        var lo = 0
        var hi = cues.size - 1
        var idx = -1
        while (lo <= hi) {
            val mid = (lo + hi) / 2
            if (cues[mid].startMs <= posMs) { idx = mid; lo = mid + 1 }
            else hi = mid - 1
        }
        if (idx < 0) return null
        // Cue bisa tumpang tindih: mundur sampai ketemu yang masih aktif.
        var i = idx
        while (i >= 0) {
            val c = cues[i]
            if (posMs < c.endMs) return c.text
            // Cue-cue sebelumnya berakhir <= awal cue ini pada file normal;
            // berhenti bila sudah jauh di belakang agar tidak memindai semua.
            if (c.endMs <= posMs && idx - i > 8) break
            i--
        }
        return null
    }
}
