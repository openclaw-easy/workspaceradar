package e2e

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper

/**
 * Google's partial-response `fields` parameter: `nextPageToken,users(id,primaryEmail)`, `items(id/time,events/name)`. The stub
 * applies it as Google does, because a mask that leaves out a field the parser reads would pass against a stub that ignored it.
 */
class FieldMask private constructor(private val children: Map<String, FieldMask>) {

    fun apply(node: JsonNode, json: ObjectMapper): JsonNode = when {
        children.isEmpty() -> node
        node.isArray -> json.createArrayNode().also { out -> node.forEach { out.add(apply(it, json)) } }
        node.isObject -> json.createObjectNode().also { out ->
            for ((name, child) in children) node[name]?.let { out.set<JsonNode>(name, child.apply(it, json)) }
        }
        else -> node
    }

    companion object {
        fun parse(text: String): FieldMask {
            val parser = Parser(text)
            val mask = parser.list()
            require(parser.atEnd()) { "unexpected text at ${parser.position} in fields=$text" }
            return mask
        }
    }

    private class Parser(private val s: String) {
        var position = 0
        fun atEnd() = position == s.length

        fun list(): FieldMask {
            val into = linkedMapOf<String, FieldMask>()
            item(into)
            while (peek() == ',') { position++; item(into) }
            return FieldMask(into)
        }

        private fun item(into: MutableMap<String, FieldMask>) {
            val start = position
            while (!atEnd() && s[position] !in ",()/") position++
            require(position > start) { "empty name at $start in fields=$s" }
            val name = s.substring(start, position)
            into[name] = when (peek()) {
                '/' -> { position++; FieldMask(linkedMapOf<String, FieldMask>().also { item(it) }) }
                '(' -> {
                    position++
                    list().also { require(peek() == ')') { "unclosed bracket in fields=$s" }; position++ }
                }
                else -> FieldMask(emptyMap())
            }.merged(into[name])
        }

        private fun peek() = s.getOrNull(position)

        private fun FieldMask.merged(other: FieldMask?): FieldMask =
            if (other == null) this else FieldMask(other.children + children)
    }
}
