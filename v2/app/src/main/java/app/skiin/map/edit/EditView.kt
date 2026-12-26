package app.skiin.map.edit

/**
 * What the screen shows, for the AI edit: how wide the view is ([spanM], metres across) and which way it looks
 * ([headingDeg], compass degrees). With it "a bit / some / a lot" follow the zoom and "left / right / up the
 * screen" follow the camera; without it the edit assumes 600 m and north up.
 */
data class EditView(val spanM: Double, val headingDeg: Double) {
    companion object {
        /** From the 3D camera: Map3DController.look() gives distanceM and headingDeg. */
        fun fromCamera(distanceM: Double, headingDeg: Double) = EditView(distanceM * EditConst.SPAN_PER_DISTANCE, headingDeg)
    }
}
