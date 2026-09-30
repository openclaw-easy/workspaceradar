package com.licencereclaim.api

/**
 * Shared pagination bounds for every paginated endpoint in this package (the seat list and the
 * evidence bundle) -- a size this large or larger is silently clamped down to it, never
 * honoured, so an unbounded query string can never turn one request into an unbounded result
 * set held fully in heap.
 */
const val MAX_PAGE_SIZE = 200

/** The last page whose offset (`page * MAX_PAGE_SIZE`) still fits in an Int. A larger page
 *  number used to overflow into a negative SQL OFFSET and a 500. */
const val MAX_PAGE = Int.MAX_VALUE / MAX_PAGE_SIZE

fun normalizedPage(page: Int): Int = page.coerceIn(0, MAX_PAGE)

fun normalizedSize(size: Int): Int = size.coerceIn(1, MAX_PAGE_SIZE)
