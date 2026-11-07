package com.licencereclaim.mail

/** SES replaces the Message-ID we set with its own; this is the header value the recipient's client sees. */
object SesMessageIds {
    fun header(providerId: String): String = "<$providerId@eu-west-1.amazonses.com>"
}
