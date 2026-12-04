package com.hinnka.mycamera.data

import com.google.gson.Gson
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser

/** A RAW tuning document keeps its text so editing a setting need not rewrite the other fields. */
internal class RawTuningJsonc private constructor(
    private val source: String,
    val root: JsonObject,
    private val layout: ValueSpan,
    private val comments: List<Span>,
) {
    /** Rename direct keys in a scope without reformatting the associated comments or values. */
    fun renameKeys(scope: String, names: Map<String, String>, gson: Gson): RawTuningJsonc {
        val members = layout.objectSpan?.members?.lastOrNull { it.name == scope }
            ?.value?.objectSpan?.members ?: return this
        val renamed = members.filter { it.name in names }
        if (renamed.isEmpty()) return this
        val updated = StringBuilder(source)
        for (member in renamed.asReversed()) {
            updated.replace(member.start, quotedEnd(source, member.start), gson.toJson(names.getValue(member.name)))
        }
        return parse(updated.toString())
    }

    fun write(values: JsonObject, gson: Gson): String {
        val edits = mutableListOf<Edit>()
        collectEdits(root, values, layout, depth = 0, edits, gson)
        return StringBuilder(source).apply {
            // At the same offset, apply later insertions first to retain their requested order.
            edits.asReversed().sortedByDescending(Edit::start).forEach {
                replace(it.start, it.end, it.text)
            }
        }.toString()
    }

    private fun collectEdits(
        old: JsonElement,
        new: JsonElement,
        span: ValueSpan,
        depth: Int,
        edits: MutableList<Edit>,
        gson: Gson,
    ) {
        if (old == new) return
        val objectSpan = span.objectSpan
        if (!old.isJsonObject || !new.isJsonObject || objectSpan == null) {
            edits += Edit(span.start, span.end, commentsIn(span.start, span.end) + gson.toJson(new))
            return
        }

        val changes = new.asJsonObject
        val inserted = changes.entrySet().filter { !old.asJsonObject.has(it.key) }
        val lastRetained = objectSpan.members.indexOfLast { changes.has(it.name) }
        val lastMemberByName = objectSpan.members.withIndex().associate { (index, member) -> member.name to index }
        for ((index, member) in objectSpan.members.withIndex()) {
            val desired = changes[member.name]?.takeIf { lastMemberByName[member.name] == index }
            if (desired == null) {
                edits += Edit(member.start, member.value.end, commentsIn(member.start, member.value.end))
                member.comma?.let { edits += Edit(it, it + 1, "") }
                continue
            }

            collectEdits(old.asJsonObject[member.name], desired, member.value, depth + 1, edits, gson)
            val needsComma = index < lastRetained || inserted.isNotEmpty()
            val comma = member.comma
            if (needsComma && comma == null) {
                edits += Edit(member.value.end, member.value.end, ",")
            } else if (!needsComma && comma != null) {
                edits += Edit(comma, comma + 1, "")
            }
        }

        if (inserted.isNotEmpty()) {
            val close = objectSpan.close
            val lineStart = source.lastIndexOf('\n', close - 1) + 1
            val closeIndent = source.substring(lineStart, close)
            val ownLine = closeIndent.all { it == ' ' || it == '\t' }
            val indent = if (ownLine) closeIndent else "  ".repeat(depth)
            val fieldIndent = "$indent  "
            val members = inserted.joinToString(",\n") { (name, value) ->
                val encodedValue = gson.toJson(value).replace("\n", "\n$fieldIndent")
                "$fieldIndent${gson.toJson(name)}: $encodedValue"
            }
            val newline = if ("\r\n" in source) "\r\n" else "\n"
            val text = if (ownLine) "$members\n" else "\n$members\n$indent"
            val insertion = if (ownLine) lineStart else close
            edits += Edit(insertion, insertion, text.replace("\n", newline))
        }
    }

    private fun commentsIn(start: Int, end: Int): String = comments.asSequence()
        .filter { it.start >= start && it.end <= end }
        .joinToString(separator = "") { source.substring(it.start, it.end) + "\n" }

    private data class Span(val start: Int, val end: Int)
    private data class Edit(val start: Int, val end: Int, val text: String)
    private data class ValueSpan(val start: Int, val end: Int, val objectSpan: ObjectSpan? = null)
    private data class ObjectSpan(val members: List<Member>, val close: Int)
    private data class Member(val name: String, val start: Int, val value: ValueSpan, val comma: Int?)

    private class LayoutReader(private val json: String) {
        private var offset = 0

        fun value(): ValueSpan {
            skipWhitespace()
            val start = offset
            val objectSpan = when (json[offset]) {
                '{' -> readObject()
                '[' -> {
                    offset++
                    skipWhitespace()
                    while (json[offset] != ']') {
                        value()
                        skipWhitespace()
                        if (json[offset] != ',') break
                        offset++
                        skipWhitespace()
                    }
                    expect(']')
                    null
                }
                '"' -> {
                    offset = quotedEnd(json, offset)
                    null
                }
                else -> {
                    while (offset < json.length && !json[offset].isWhitespace() && json[offset] !in ",]}") offset++
                    null
                }
            }
            return ValueSpan(start, offset, objectSpan)
        }

        private fun readObject(): ObjectSpan {
            offset++
            val members = mutableListOf<Member>()
            skipWhitespace()
            while (json[offset] != '}') {
                skipWhitespace()
                val start = offset
                offset = quotedEnd(json, offset)
                val name = JsonParser.parseString(json.substring(start, offset)).asString
                expect(':')
                val value = value()
                skipWhitespace()
                val comma = offset.takeIf { json[it] == ',' }
                members += Member(name, start, value, comma)
                if (comma == null) break
                offset++
                skipWhitespace()
            }
            val close = offset
            expect('}')
            return ObjectSpan(members, close)
        }

        private fun expect(character: Char) {
            skipWhitespace()
            require(json[offset] == character) { "Invalid RAW tuning document" }
            offset++
        }

        private fun skipWhitespace() {
            while (offset < json.length && json[offset].isWhitespace()) offset++
        }
    }

    companion object {
        fun parse(source: String): RawTuningJsonc {
            val comments = mutableListOf<Span>()
            val json = StringBuilder(source)
            if (source.startsWith('\uFEFF')) json.setCharAt(0, ' ')
            var offset = 0
            while (offset < source.length) {
                if (source[offset] == '"') {
                    offset = quotedEnd(source, offset)
                    continue
                }
                val end = when {
                    source.startsWith("//", offset) -> {
                        var lineEnd = offset + 2
                        while (lineEnd < source.length && source[lineEnd] !in "\r\n") lineEnd++
                        lineEnd
                    }
                    source.startsWith("/*", offset) -> {
                        val close = source.indexOf("*/", offset + 2)
                        require(close >= 0) { "Unterminated RAW tuning comment" }
                        close + 2
                    }
                    else -> {
                        offset++
                        continue
                    }
                }
                comments += Span(offset, end)
                for (i in offset until end) {
                    if (source[i] !in "\r\n") json.setCharAt(i, ' ')
                }
                offset = end
            }

            val text = json.toString()
            val root = parseRawTuningObject(withoutTrailingCommas(text))
            return RawTuningJsonc(source, root, LayoutReader(text).value(), comments)
        }

        private fun withoutTrailingCommas(json: String): String {
            val result = StringBuilder(json)
            var offset = 0
            while (offset < json.length) {
                when (json[offset]) {
                    '"' -> {
                        offset = quotedEnd(json, offset)
                        continue
                    }
                    ',' -> {
                        var next = offset + 1
                        while (next < json.length && json[next].isWhitespace()) next++
                        if (next < json.length && json[next] in "]}") {
                            result.setCharAt(offset, ' ')
                        }
                    }
                }
                offset++
            }
            return result.toString()
        }

        private fun quotedEnd(text: String, start: Int): Int {
            require(text[start] == '"') { "Invalid RAW tuning string" }
            var cursor = start + 1
            while (cursor < text.length) {
                when (text[cursor]) {
                    '"' -> return cursor + 1
                    '\\' -> cursor += 2
                    else -> cursor++
                }
            }
            error("Unterminated RAW tuning string")
        }
    }
}
