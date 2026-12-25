package eu.cleargallery.app.core.clean

private const val QUICKTIME = "qt  "

/** More than any real file has. */
private const val MAX_BRANDS = 1000

/**
 * The names in `ftyp` that say which rules a file follows and nothing about who made it. Cameras put
 * their own there too, such as CAEP (Canon), niko, pana, caqv (Casio) and XAVC (Sony).
 */
private val neutralBrands = setOf(
    // MP4 and its codecs.
    "isom", "iso2", "iso3", "iso4", "iso5", "iso6", "iso7", "iso8", "iso9", "isoa", "isob", "isoc",
    "mp41", "mp42", "avc1", "hvc1", "av01", "dby1", QUICKTIME, "M4V ", "M4A ",
    // Streaming.
    "dash", "msdh", "msix", "cmfc", "cmf2",
    // Phones: 3GPP and 3GPP2.
    "3gp1", "3gp2", "3gp3", "3gp4", "3gp5", "3gp6", "3gp7", "3gp8", "3gp9", "3gr6", "3gr7", "3gr9", "3gs6", "3gs7", "3gs9",
    "3ge6", "3ge7", "3ge9", "3gg6", "3gg9", "3gf9", "3gh9", "3gm9", "3gt8", "3gt9", "3g2a", "3g2b", "3g2c",
    // HEIF and AVIF.
    "heic", "heix", "heim", "heis", "hevc", "hevx", "hevm", "hevs", "mif1", "mif2", "msf1", "miaf", "MiPr", "MiHB", "MiHE", "MiHA",
    "1pic", "tmap", "avif", "avis", "avio", "MA1A", "MA1B",
    // QuickTime fills its list with zeros.
    "\u0000\u0000\u0000\u0000",
)

/**
 * Overwrites every brand in [kind], the `ftyp`, that is not known to be neutral with [neutral], and
 * the version of the first one with 0. A QuickTime file stays one: some readers go by the first brand.
 */
internal fun BoxFile.cleanBrands(kind: Box, neutral: String) {
    val size = kind.end - kind.payload
    if (size < 8 || size % 4 != 0L || size > 4 * MAX_BRANDS) throw NotCleanable("unknown brands")
    val fields = fields(kind)
    val major = fields.text(4)
    fields.skip(4)
    val compatible = List((size / 4 - 2).toInt()) { fields.text(4) }
    val first = when {
        major in neutralBrands -> major
        QUICKTIME in compatible -> QUICKTIME
        else -> neutral
    }
    val names = compatible.joinToString("") { if (it in neutralBrands) it else neutral }
    write(kind.payload, "$first\u0000\u0000\u0000\u0000$names".toByteArray(Charsets.ISO_8859_1))
}
