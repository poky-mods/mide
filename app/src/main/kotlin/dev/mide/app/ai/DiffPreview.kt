package dev.mide.app.ai

/** Compact LCS-based unified diff used for approval sheets. */
object DiffPreview {
    private const val MAX_LINES = 600
    private const val MAX_CHARS = 4000

    fun unified(old: String, new: String, path: String): String {
        if (old == new) return "(no changes)"
        val a = old.lineSequence().take(MAX_LINES).toList()
        val b = new.lineSequence().take(MAX_LINES).toList()
        val oldTruncated = old.lineSequence().count() > MAX_LINES
        val newTruncated = new.lineSequence().count() > MAX_LINES

        val ops = lcsOps(a, b)
        val firstChange = ops.indexOfFirst { it.kind != ' ' }
        if (firstChange < 0) return "(no changes)"
        val start = maxOf(0, firstChange - 2)
        val visible = ops.subList(start, ops.size)
        val oldStart = 1 + ops.take(start).count { it.kind != '+' }
        val newStart = 1 + ops.take(start).count { it.kind != '-' }
        val oldCount = visible.count { it.kind != '+' }
        val newCount = visible.count { it.kind != '-' }

        val out = StringBuilder("--- a/$path\n+++ b/$path\n")
        out.append("@@ -$oldStart,$oldCount +$newStart,$newCount @@\n")
        val limit = MAX_CHARS - 160
        for (op in visible) {
            val line = when (op.kind) {
                ' ' -> " ${op.text}\n"
                '-' -> "-${op.text}\n"
                else -> "+${op.text}\n"
            }
            if (out.length + line.length > limit) {
                out.append("... [diff preview truncated]")
                return out.toString()
            }
            out.append(line)
        }
        if (oldTruncated || newTruncated) out.append("... [file preview limited to $MAX_LINES lines]\n")
        return out.toString().take(MAX_CHARS)
    }

    private data class Op(val kind: Char, val text: String)

    /** Standard LCS dynamic program on bounded line counts. */
    private fun lcsOps(a: List<String>, b: List<String>): List<Op> {
        val n = a.size
        val m = b.size
        val dp = Array(n + 1) { IntArray(m + 1) }
        for (i in n - 1 downTo 0) {
            for (j in m - 1 downTo 0) {
                dp[i][j] = if (a[i] == b[j]) dp[i + 1][j + 1] + 1
                else maxOf(dp[i + 1][j], dp[i][j + 1])
            }
        }
        val ops = ArrayList<Op>(n + m)
        var i = 0
        var j = 0
        while (i < n && j < m) {
            when {
                a[i] == b[j] -> {
                    ops += Op(' ', a[i])
                    i++
                    j++
                }
                dp[i + 1][j] >= dp[i][j + 1] -> {
                    ops += Op('-', a[i])
                    i++
                }
                else -> {
                    ops += Op('+', b[j])
                    j++
                }
            }
        }
        while (i < n) ops += Op('-', a[i++])
        while (j < m) ops += Op('+', b[j++])
        return ops
    }
}
