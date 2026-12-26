package app.skiin.core.globe

import app.skiin.core.sites.Site

/** A catalogue site for the globe tests: only what the globe reads (names, country, centre, piste km). */
internal fun site(id: String, en: String, lat: Double, lon: Double, km: Double = 0.0, he: String = "", country: String = "AT"): Site =
    Site(id = id, en = en, he = he, countries = listOf(country), lat = lat, lon = lon, outline = emptyList(), km = km)

/** A phone screen in portrait, 1080 x 2280, looking at a place. */
internal fun phoneCam(lat: Double = 46.0, lon: Double = 10.0, zoom: Double = 1.0): GlobeCamera = GlobeCamera().apply {
    w = 1080; h = 2280
    this.lat = lat; this.lon = lon; this.zoom = zoom
}
