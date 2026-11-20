package com.licencereclaim.dns

/** Spec 2026-11-20 §3.2: the primary domain's MX. Only [NONE] is a gap; [UNKNOWN] is no answer, never "missing". */
enum class MxStatus { GOOGLE, OTHER, NULL_MX, NONE, UNKNOWN }

/** Gaps: [MULTIPLE], [PASS_ALL], [NONE]. [NOT_DIRECT]: no Google mechanism at the top level; includes are not followed. */
enum class SpfStatus { MULTIPLE, PASS_ALL, GOOGLE, NOT_DIRECT, NONE, UNKNOWN }

/** Gaps: [MULTIPLE], [INVALID], [NONE]. [MONITOR] is `p=none`, Google's own starting advice: shown, not a gap. */
enum class DmarcStatus { MULTIPLE, INVALID, MONITOR, ENFORCED, NONE, UNKNOWN }

/** Never a gap (ruling 416): only Google's default selector is looked up, and the prefix can be changed. */
enum class DkimStatus { FOUND, EMPTY_KEY, NOT_AT_DEFAULT, UNKNOWN }
