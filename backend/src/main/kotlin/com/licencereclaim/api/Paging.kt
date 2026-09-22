package com.licencereclaim.api

/**
 * Shared pagination bounds for every paginated endpoint in this package (the seat list and the
 * evidence bundle) -- a size this large or larger is silently clamped down to it, never
 * honoured, so an unbounded query string can never turn one request into an unbounded result
 * set held fully in heap.
 */
const val MAX_PAGE_SIZE = 200

fun normalizedPage(page: Int): Int = page.coerceAtLeast(0)

fun normalizedSize(size: Int): Int = size.coerceIn(1, MAX_PAGE_SIZE)
