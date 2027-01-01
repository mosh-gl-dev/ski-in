package app.skiin.core.packs

/**
 * Resuming a cut file download (v2/server/README.md, "Resume"): the phone keeps the raw gzip bytes it has and asks
 * for the rest with `Range: bytes=N-` and `If-Range: <the ETag of the first part>`. The server answers 206 with the
 * rest, 200 with the whole file when it changed meanwhile, or 416 when N is past the end.
 */
object PackResume {
    /** What to do with an answer. */
    enum class Step {
        /** 206 from where the kept part ends: add the body to it. */
        Append,

        /** 200: the whole file (new, or changed since the first part): start the kept part again. */
        Restart,

        /** The kept part is already the whole file. */
        Complete,

        /** 304: the file on the phone is the server's. */
        Same,

        /** Anything else: a failure of this try. */
        Fail,
    }

    /** The request headers for a file of which [kept] bytes are on the phone with ETag [etag] (bare, no quotes). */
    fun headers(kept: Long, etag: String, have: String?): Map<String, String> = buildMap {
        // the gzip bytes as stored: a client that unpacks by itself could not resume
        put("Accept-Encoding", "gzip")
        if (kept > 0 && etag.isNotEmpty()) {
            put("Range", "bytes=$kept-")
            put("If-Range", "\"$etag\"")
        } else if (!have.isNullOrEmpty()) {
            put("If-None-Match", "\"$have\"")
        }
    }

    /** The step for answer [code] with its `Content-Range` header, when [kept] bytes are kept. */
    fun step(code: Int, contentRange: String?, kept: Long): Step = when (code) {
        200 -> Step.Restart
        206 -> if (start(contentRange) == kept) Step.Append else Step.Fail
        304 -> Step.Same
        // "bytes */<total>": the kept part is complete only when it is exactly the total
        416 -> if (kept > 0 && total(contentRange) == kept) Step.Complete else Step.Fail
        else -> Step.Fail
    }

    /** The total size of `Content-Range: bytes a-b/total` (or the star form of a 416), -1 when it is not given. */
    fun total(contentRange: String?): Long =
        contentRange?.substringAfterLast('/', "")?.trim()?.toLongOrNull() ?: -1L

    /** The first byte of `Content-Range: bytes a-b/total`, -1 for none. */
    fun start(contentRange: String?): Long {
        val r = contentRange?.trim()?.removePrefix("bytes")?.trim() ?: return -1L
        return r.substringBefore('-', "").toLongOrNull() ?: -1L
    }
}
