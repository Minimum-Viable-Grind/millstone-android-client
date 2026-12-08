package com.minimumviablegrind.millstone.org

import com.minimumviablegrind.millstone.domain.DiagnosticSeverity
import com.minimumviablegrind.millstone.domain.ImportDiagnostic
import com.minimumviablegrind.millstone.domain.TodoState
import java.util.Locale

internal data class LocatedText(val line: Int, val value: String)

internal class OrgHeading(
    val filename: String,
    val line: Int,
    val level: Int,
    val parentLine: Int?,
    val headingPath: List<String>,
    val title: String,
    val todo: TodoState?,
) {
    val description = mutableListOf<String>()
    val properties = linkedMapOf<String, Pair<String, LocatedText>>()
    val idClaims = mutableListOf<LocatedText>()
    val schedules = mutableListOf<LocatedText>()
    val deadlines = mutableListOf<Int>()
    val diagnostics = mutableListOf<ImportDiagnostic>()
    var hasPropertyDrawer = false

    fun error(code: String, message: String, line: Int = this.line) {
        diagnostics += ImportDiagnostic(DiagnosticSeverity.Error, code, message, filename, line)
    }
}

internal class OrgFileReader(
    private val filename: String,
    private val diagnostics: MutableList<ImportDiagnostic>,
) {
    private val headings = mutableListOf<OrgHeading>()
    private val ancestors = ArrayDeque<OrgHeading>()
    private val blocks = ArrayDeque<Block>()
    private var drawer: Drawer? = null
    private var commentLevel: Int? = null

    fun read(text: String): List<OrgHeading> {
        text.lineSequence().forEachIndexed { index, line -> readLine(index + 1, line) }
        closeUnterminatedDrawer()
        blocks.firstOrNull()?.let { block ->
            diagnostics += ImportDiagnostic(
                DiagnosticSeverity.Warning, "unclosed_block", "Unclosed Org block; its contents were ignored",
                filename, block.line,
            )
        }
        return headings
    }

    private fun readLine(number: Int, line: String) {
        val content = line.trim(' ', '\t')
        val block = blocks.lastOrNull()
        if (block != null) {
            if (block.name == blockName(content, BLOCK_END, DYNAMIC_END)) {
                blocks.removeLast()
            } else if (block.name !in LITERAL_BLOCKS) {
                startBlock(number, content)
            }
            return
        }
        if (startBlock(number, content)) {
            drawer?.takeIf(Drawer::properties)?.owner?.error(
                "malformed_property", "Blocks are not allowed inside a property drawer", number,
            )
            return
        }
        val headline = HEADLINE.matchEntire(line)
        if (headline != null) {
            readHeadline(number, headline.groupValues[1].length, headline.groupValues[2].trim())
            return
        }
        if (commentLevel != null) return

        val openDrawer = drawer
        if (openDrawer != null) {
            when {
                content.equals(":END:", ignoreCase = true) -> drawer = null
                openDrawer.properties && openDrawer.owner != null -> readProperty(openDrawer.owner, number, line)
            }
            return
        }
        val heading = ancestors.lastOrNull()
        if (DRAWER_MARKER.matches(content)) {
            openDrawer(number, content, heading)
        } else if (heading != null && !isIgnoredLine(content)) {
            if (!readPlanning(heading, number, content)) heading.description += line
        }
    }

    private fun readHeadline(number: Int, level: Int, text: String) {
        closeUnterminatedDrawer()
        val ignoredLevel = commentLevel
        if (ignoredLevel != null && level > ignoredLevel) return
        commentLevel = null
        while (ancestors.lastOrNull()?.let { it.level >= level } == true) ancestors.removeLast()

        val keyword = TODO_KEYWORD.find(text)
        val title = if (keyword == null) text else text.drop(keyword.value.length)
        if (COMMENT_KEYWORD.containsMatchIn(title)) {
            commentLevel = level
            return
        }
        val todo = when (keyword?.groupValues?.get(1)) {
            "TODO" -> TodoState.Todo
            "DONE" -> TodoState.Done
            else -> null
        }
        val heading = OrgHeading(
            filename, number, level, ancestors.lastOrNull()?.line, ancestors.map(OrgHeading::title), title, todo,
        )
        headings += heading
        ancestors.addLast(heading)
    }

    private fun startBlock(number: Int, content: String): Boolean {
        val name = blockName(content, BLOCK_BEGIN, DYNAMIC_BEGIN) ?: return false
        blocks.addLast(Block(name, number))
        return true
    }

    private fun openDrawer(number: Int, marker: String, heading: OrgHeading?) {
        if (marker.equals(":END:", ignoreCase = true)) {
            heading?.error("unexpected_drawer_end", "Drawer end without an open drawer", number)
            return
        }
        val properties = marker.equals(":PROPERTIES:", ignoreCase = true)
        if (properties && heading != null) {
            if (heading.hasPropertyDrawer) {
                heading.error("duplicate_property_drawer", "Only one property drawer is allowed per heading", number)
            }
            heading.hasPropertyDrawer = true
        }
        drawer = Drawer(number, properties, heading)
    }

    private fun closeUnterminatedDrawer() {
        val open = drawer ?: return
        if (open.owner != null) {
            open.owner.error("unclosed_drawer", "Drawer must end before the next heading or end of file", open.line)
        } else {
            diagnostics += ImportDiagnostic(
                DiagnosticSeverity.Warning, "unclosed_drawer", "Unclosed file-level drawer", filename, open.line,
            )
        }
        drawer = null
    }

    private fun readProperty(heading: OrgHeading, line: Int, text: String) {
        val match = PROPERTY.matchEntire(text.trimStart(' ', '\t'))
        if (match == null) {
            heading.error("malformed_property", "Expected a property in :KEY: value form", line)
            return
        }
        val key = match.groupValues[1]
        val canonicalKey = key.uppercase(Locale.ROOT)
        val value = LocatedText(line, match.groupValues[2])
        if (canonicalKey == "PROPERTIES") {
            heading.error("malformed_property", "Nested property drawer", line)
            return
        }
        if (canonicalKey == "ID") heading.idClaims += value
        if (heading.properties.putIfAbsent(canonicalKey, key to value) != null) {
            heading.error("duplicate_property", "Property $key is already declared on this heading", line)
        }
    }

    private fun readPlanning(heading: OrgHeading, line: Int, content: String): Boolean {
        if (PLANNING_MARKER.matchAt(content, 0) == null) return false
        val markers = PLANNING_MARKER.findAll(content).toList()
        for ((index, marker) in markers.withIndex()) {
            when (marker.groupValues[1]) {
                "SCHEDULED" -> {
                    val end = markers.getOrNull(index + 1)?.range?.first ?: content.length
                    heading.schedules += LocatedText(line, content.substring(marker.range.last + 1, end).trim())
                }
                "DEADLINE" -> heading.deadlines += line
            }
        }
        return true
    }

    private fun isIgnoredLine(content: String): Boolean =
        content == "#" || content.startsWith("# ") || content.startsWith("#\t") || content.startsWith("#+")

    private fun blockName(content: String, regular: Regex, dynamic: Regex): String? =
        regular.matchEntire(content)?.groupValues?.get(1)?.uppercase(Locale.ROOT)
            ?: ":".takeIf { dynamic.matches(content) }

    private data class Block(val name: String, val line: Int)
    private data class Drawer(val line: Int, val properties: Boolean, val owner: OrgHeading?)

    private companion object {
        val HEADLINE = Regex("""^(\*+)[ \t]+(.*)$""")
        val TODO_KEYWORD = Regex("""^(TODO|DONE)(?:[ \t]+|$)""")
        val COMMENT_KEYWORD = Regex("""^(?:\[#(?:[A-Z]|[0-9]+)\][ \t]+)?COMMENT(?:[ \t]+|$)""")
        val DRAWER_MARKER = Regex("""^:[A-Za-z0-9_-]+:$""")
        val PROPERTY = Regex("""^:([^:\s]+):(?:[ \t]+(.*))?$""")
        val PLANNING_MARKER = Regex("""(?<![^ \t])(SCHEDULED|DEADLINE|CLOSED):""")
        val BLOCK_BEGIN = Regex("""^#\+BEGIN_([A-Za-z0-9_-]+)(?:[ \t]+.*)?$""", RegexOption.IGNORE_CASE)
        val BLOCK_END = Regex("""^#\+END_([A-Za-z0-9_-]+)$""", RegexOption.IGNORE_CASE)
        val DYNAMIC_BEGIN = Regex("""^#\+BEGIN:(?:[ \t]+.*)?$""", RegexOption.IGNORE_CASE)
        val DYNAMIC_END = Regex("""^#\+END:$""", RegexOption.IGNORE_CASE)
        val LITERAL_BLOCKS = setOf("COMMENT", "EXAMPLE", "EXPORT", "SRC")
    }
}
