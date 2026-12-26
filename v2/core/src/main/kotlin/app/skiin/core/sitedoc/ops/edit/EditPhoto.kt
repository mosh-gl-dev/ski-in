package app.skiin.core.sitedoc.ops.edit

import app.skiin.core.sitedoc.ops.JMap

/**
 * One photo sent with an edit request (stage 12, "edit from a photo"): a lift board, a sign, a hut. [data] is the
 * base64 of the image bytes, no line breaks. The phone sends a re-encoded JPEG: decoding and encoding again drops
 * every EXIF field, so the GPS position, the time and the camera model of the original never leave the phone.
 * The server forwards it to the model and keeps it nowhere. [fromGallery]: picked, not taken now; it goes out as
 * `context.photo = "gallery"` (else "camera"), so the model does not take the phone's position as where it was taken.
 */
class EditPhoto(val mediaType: String, val data: String, val fromGallery: Boolean = false) {
    init {
        require(mediaType in EditConst.PHOTO_TYPES) { "media type $mediaType" }
        require(data.isNotEmpty() && data.length <= EditConst.PHOTO_MAX_CHARS) { "photo of ${data.length} base64 characters" }
    }

    fun json(): JMap = linkedMapOf("media_type" to mediaType, "data" to data)

    /** Never the bytes: a log line or a crash report must not carry the photo. */
    override fun toString() = "EditPhoto($mediaType, ${data.length} chars)"
}
