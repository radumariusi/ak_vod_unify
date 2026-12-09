package ro.ak.vodunify.core.tmdb

/** URL-uri imagini TMDb. Mărimile sunt alese pentru TV 1080p și telefoane. */
object TmdbImages {
    private const val BASE = "https://image.tmdb.org/t/p/"

    fun poster(path: String?) = url("w342", path)
    fun posterLarge(path: String?) = url("w500", path)
    fun backdrop(path: String?) = url("w1280", path)
    fun still(path: String?) = url("w300", path)
    fun profile(path: String?) = url("w185", path)
    fun profileLarge(path: String?) = url("h632", path)
    /** Rezoluție HD w500 pentru claritate optimă pe Android TV și ecrane de înaltă densitate. */
    fun logo(path: String?) = url("w500", path)

    /** Pe TV avatarul e mic (~184px): păstrăm w185; pe telefon folosim h632. */
    fun profileFor(url: String?, isTv: Boolean): String? =
        if (isTv) url?.replace("/t/p/h632/", "/t/p/w185/") else url

    /** Sigla unui titlu (logo-ul cu numele), destul de clară pe TV. */
    fun titleLogo(path: String?) = url("w500", path)

    fun url(size: String, path: String?): String? =
        path?.takeIf { it.isNotBlank() }?.let { BASE + size + (if (it.startsWith("/")) it else "/$it") }
}
