package com.licencereclaim.google

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper

/**
 * Groups audit spec (2026-11-21) §3.2, ruling 957: a member is reduced, inside the client, to what a finding needs. Its address
 * becomes its domain; its id stays in memory for the seat match only and is never recorded. The recorded `members.list` body is
 * rebuilt from the reduced members, without id or address, so `scan_evidence` keeps no outside person and no member address.
 */
object GroupsEvidence {
    private val json = ObjectMapper()
    private const val UNREADABLE_NOTE = """{"omitted":"Google's answer could not be read, so it was not kept"}"""
    private val WORD = Regex("[A-Z_]{1,32}")
    private val DOMAIN = Regex("[a-z0-9.-]{1,253}")
    private val ID = Regex("[A-Za-z0-9_-]{1,64}")

    /** The lower-cased domain of an address, or null when it has none of a sane shape. */
    fun domainOf(address: String?): String? =
        address?.trim()?.lowercase()?.substringAfterLast('@', "")?.takeIf { it.isNotEmpty() && it.matches(DOMAIN) && '.' in it }

    /** One member as the client keeps it (never the address). */
    fun member(n: JsonNode): GroupMember {
        fun word(name: String) = n[name]?.takeIf { it.isTextual }?.asText()?.trim()?.uppercase()?.takeIf { it.matches(WORD) }
        val type = word("type")
        return GroupMember(
            id = n["id"]?.takeIf { it.isTextual }?.asText()?.trim()?.takeIf { it.matches(ID) },
            domain = if (type == GroupsRead.TYPE_CUSTOMER) null else domainOf(n["email"]?.takeIf { it.isTextual }?.asText()),
            role = word("role"), type = type, status = word("status"),
        )
    }

    /** A `members.list` page as recorded: each member's role, type, status and domain, and whether another page followed. */
    fun members(body: String): String {
        val root = runCatching { json.readTree(body) }.getOrNull()?.takeIf { it.isObject } ?: return UNREADABLE_NOTE
        val members = root["members"]?.takeIf { it.isArray }?.map { member(it) }.orEmpty()
        val out = json.createObjectNode()
        val arr = out.putArray("members")
        members.forEach { m ->
            arr.addObject().apply {
                m.role?.let { put("role", it) }; m.type?.let { put("type", it) }; m.status?.let { put("status", it) }; m.domain?.let { put("domain", it) }
            }
        }
        out.put("morePages", root["nextPageToken"]?.isTextual == true)
        out.put("note", "member ids and addresses are not kept (groups audit ruling 957)")
        return json.writeValueAsString(out)
    }
}
