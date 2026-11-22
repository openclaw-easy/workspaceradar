package com.licencereclaim.persistence

import com.licencereclaim.auth.GrantFeature
import com.licencereclaim.auth.OAuthController
import org.springframework.jdbc.core.simple.JdbcClient
import java.io.ByteArrayOutputStream
import java.io.ObjectOutputStream
import java.util.UUID

/**
 * Final review M-4: a session holding one pending grant mark for [GrantFeature], serialised as Spring Session JDBC stores it, for the
 * rollback tests. [remaining] lists which of the given sessions still hold their attribute; [drop] removes them.
 */
object RollbackGrantMarks {
    fun serialised(tenantId: UUID, feature: GrantFeature, returnPath: String = "/security"): ByteArray = ByteArrayOutputStream().also { out ->
        ObjectOutputStream(out).use { it.writeObject(OAuthController.GrantMark(tenantId, "st", returnPath, feature)) }
    }.toByteArray()

    fun session(jdbc: JdbcClient, id: String, bytes: ByteArray) {
        jdbc.sql(
            """insert into spring_session (primary_id, session_id, creation_time, last_access_time, max_inactive_interval, expiry_time, principal_name)
               values (?, ?, 0, 0, 1800, 9999999999999, null)""",
        ).params(id, "s-$id").update()
        jdbc.sql("insert into spring_session_attributes (session_primary_id, attribute_name, attribute_bytes) values (?, 'oauth_grants', ?)").params(id, bytes).update()
    }

    fun remaining(jdbc: JdbcClient, ids: List<String>): List<String> =
        jdbc.sql("select session_primary_id from spring_session_attributes where session_primary_id = any(?) order by session_primary_id")
            .param(ids.toTypedArray()).query(String::class.java).list().map { it.trim() }

    fun drop(jdbc: JdbcClient, ids: List<String>) {
        jdbc.sql("delete from spring_session where primary_id = any(?)").param(ids.toTypedArray()).update()
    }
}
