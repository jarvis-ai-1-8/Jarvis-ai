package ai.skydive.agent.automation

import ai.skydive.agent.accessibility.UiNodeSnapshot

/** Keep numbered references tied to one control even if a new scan changes list order or maxNodes shrinks. */
internal class TargetIds {
    private var next = 1L
    private var owner = ""
    private val previous = LinkedHashMap<UiNodeSnapshot, String>(128, 0.75f, true)

    @Synchronized fun assign(pkg: String, nodes: List<UiNodeSnapshot>): List<UiNodeSnapshot> {
        if (owner != pkg) {
            previous.clear()
            owner = pkg
        }
        val used = HashSet<String>(nodes.size)
        val result = nodes.map { node ->
            val key = node.copy(id = "")
            val existing = previous[key]?.takeUnless { it in used }
            val id = existing ?: "#P${next++}"
            used.add(id)
            previous[key] = id
            node.copy(id = id)
        }
        while (previous.size > MAX_TRACKED) {
            val oldest = previous.entries.iterator()
            if (!oldest.hasNext()) break
            oldest.next()
            oldest.remove()
        }
        return result
    }

    private companion object {
        const val MAX_TRACKED = 400
    }
}

internal object TapTarget {
    // Strip only standard Android role, position announcements, and numeric item-count badges — never action words.
    private val role = Regex("""(?i)(?:,? (?:button|icon|tab|option|menu item|बटन|टैब|ऑप्शन|विकल्प)|, (?:selected|not selected|[0-9]+ of [0-9]+))+$""")
    private val syntheticId = Regex("""^#P\d+$""")
    private val numericBadgeTail = Regex("""(?i)(?:\n|\s*[,•·]\s*|\s+\()\s*[0-9०-९,]+(?:\s*(?:new|unread|items?|files?|फ़ाइलें|फाइलें|photos?|videos?))?\)?$""")
    private val numericOnly = Regex("""^[0-9०-९,.\s]+$""")
    fun name(text: String) = text.trim().lowercase().replace(role, "").trim()
    private fun baseName(text: String): String {
        val cleaned = name(text)
        return cleaned.replace(numericBadgeTail, "").trim().replace(role, "").trim()
    }
    fun isSyntheticId(label: String): Boolean = syntheticId.matches(label.trim())
    private val idPrefix = Regex("""^(?:btn|button|tab|icon|menu item|action) """)
    private fun idName(n:UiNodeSnapshot) = name(n.viewIdResourceName.substringAfterLast('/').replace('_',' ')).replaceFirst(idPrefix,"")
    private fun matchesText(n: UiNodeSnapshot, want: String): Boolean =
        if (n.label.isNotBlank()) name(n.label) == want || baseName(n.label) == want
        else if (n.hint.isNotBlank()) name(n.hint) == want || baseName(n.hint) == want
        else idName(n) == want
    private fun encloses(outer: UiNodeSnapshot, inner: UiNodeSnapshot): Boolean =
        outer.leftPx <= inner.leftPx && outer.topPx <= inner.topPx &&
            outer.rightPx >= inner.rightPx && outer.bottomPx >= inner.bottomPx
    private fun area(n: UiNodeSnapshot): Long =
        (n.rightPx - n.leftPx).coerceAtLeast(0).toLong() * (n.bottomPx - n.topPx).coerceAtLeast(0).toLong()
    private fun innermostIfNested(candidates: List<UiNodeSnapshot>): UiNodeSnapshot? {
        if (candidates.isEmpty()) return null
        val distinct = candidates.distinct()
        if (distinct.size == 1) return distinct[0]
        val smallest = distinct.minByOrNull(::area) ?: return null
        val smallestArea = area(smallest)
        return if (distinct.all { it == smallest || (area(it) > smallestArea && encloses(it, smallest)) }) smallest else null
    }

    fun named(nodes: List<UiNodeSnapshot>, requested: String): List<UiNodeSnapshot> {
        val want = baseName(requested).ifEmpty { name(requested) }
        if (want.isEmpty()) return emptyList()
        val direct = nodes.filter { n ->
            n.clickable && !n.password && !n.editable && !n.scrollable && matchesText(n, want)
        }
        if (direct.isNotEmpty()) return direct
        // When a label lives on a non-clickable TextView inside a clickable card/row, resolve its enclosing button.
        val childHits = nodes.filter { n ->
            !n.clickable && !n.password && !n.editable && !n.scrollable && matchesText(n, want)
        }
        if (childHits.isEmpty()) return emptyList()
        return childHits.mapNotNull { child ->
            val parents = nodes.filter { p ->
                p.clickable && !p.password && !p.editable && !p.scrollable &&
                    encloses(p, child) &&
                    (p.label.isBlank() || numericOnly.matches(p.label.trim()) || agrees(p, want)) &&
                    (!ScreenCommands.isChatControl(want) || !ScreenCommands.shared(p))
            }
            innermostIfNested(parents)
        }.distinct()
    }

    fun contains(n: UiNodeSnapshot, x: Float, y: Float) =
        x >= n.leftPx && x < n.rightPx && y >= n.topPx && y < n.bottomPx

    fun agrees(n: UiNodeSnapshot, label: String): Boolean {
        if (n.password) return false
        if (label.isBlank()) return n.label.isNotBlank() || n.hint.isNotBlank() || n.viewIdResourceName.isNotBlank()
        if (isSyntheticId(label)) return n.clickable || n.label.isNotBlank() || n.hint.isNotBlank() || n.viewIdResourceName.isNotBlank()
        val wanted = baseName(label).ifEmpty { name(label) }
        if (wanted.isBlank()) return false
        if (ScreenCommands.isSend(label)) return ScreenCommands.sendControl(n.viewIdResourceName, n.label, "")
        if (n.label.isNotBlank()) {
            if (name(n.label) == name(label) || baseName(n.label) == wanted) return true
            if (numericOnly.matches(n.label.trim())) {
                return (n.hint.isNotBlank() && (name(n.hint) == wanted || baseName(n.hint) == wanted)) ||
                    idName(n) == wanted
            }
            return false
        }
        return if (n.hint.isNotBlank()) name(n.hint) == wanted || baseName(n.hint) == wanted else idName(n) == wanted
    }

    fun at(nodes: List<UiNodeSnapshot>, x: Float, y: Float, label: String): UiNodeSnapshot? {
        val hits = nodes.filter { contains(it, x, y) }
        if (hits.any { it.password }) return null
        val directClickable = hits.filter { it.clickable && !it.scrollable && agrees(it, label) }
        innermostIfNested(directClickable)?.let { return it }
        if (label.isNotBlank() && !isSyntheticId(label)) {
            val child = innermostIfNested(hits.filter { !it.clickable && !it.scrollable && !it.editable && agrees(it, label) })
                ?: return null
            val parents = hits.filter { p ->
                p.clickable && !p.scrollable && !p.editable && encloses(p, child) &&
                    (p.label.isBlank() || numericOnly.matches(p.label.trim()) || agrees(p, label))
            }
            return innermostIfNested(parents)
        }
        return null
    }
}
