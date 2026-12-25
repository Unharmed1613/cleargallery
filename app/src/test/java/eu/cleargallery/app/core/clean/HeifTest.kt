package eu.cleargallery.app.core.clean

import java.io.File
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

private val EMPTY_EXIF = join(be32(0), ascii("MM"), be16(42), be32(8), be16(0), be32(0))

class HeifTest {
    @get:Rule val folder = TemporaryFolder()

    private fun clean(data: ByteArray) = cleanedInPlace(File(folder.root, "file"), data, ::cleanHeif)
    private fun refused(data: ByteArray) {
        assertThrows(NotCleanable::class.java) { clean(data) }
    }

    /** An item with its data; [method] 0 is in the file, 1 in `idat`. */
    private class Item(val id: Int, val type: String, val data: ByteArray, val method: Int = 0)

    private class Extent(val offset: Long, val length: Long)
    private class Place(val id: Int, val method: Int, val extents: List<Extent>, val base: Long = 0, val reference: Int = 0)

    private fun infe(id: Int, type: String, version: Int = 2) =
        fullBox("infe", version, if (version == 3) be32(id) else be16(id), be16(0), ascii(type), ascii("$SECRET\u0000application/rdf+xml\u0000"))

    private fun iinf(vararg entries: ByteArray) = fullBox("iinf", 0, be16(entries.size), *entries)
    private fun pitm(id: Int) = fullBox("pitm", 0, be16(id))

    private fun iloc(version: Int, places: List<Place>, width: Int = 4, baseWidth: Int = 4): ByteArray {
        fun number(value: Long, width: Int) = if (width == 8) be64(value) else if (width == 4) be32(value.toInt()) else ByteArray(0)
        val items = places.map { place ->
            join(
                if (version == 2) be32(place.id) else be16(place.id),
                if (version == 0) ByteArray(0) else be16(place.method),
                be16(place.reference), number(place.base, baseWidth), be16(place.extents.size),
                *place.extents.map { join(number(it.offset, width), number(it.length, width)) }.toTypedArray(),
            )
        }
        val count = if (version == 2) be32(places.size) else be16(places.size)
        return fullBox("iloc", version, bytes(width * 16 + width, baseWidth * 16), count, *items.toTypedArray())
    }

    private val grid = ascii("grid-8bt")
    private val exif = join(be32(6), ascii("Exif\u0000\u0000"), tiff(6))
    private val items = listOf(
        Item(1, "hvc1", ascii("tile one")),
        Item(2, "Exif", exif),
        Item(3, "grid", grid, method = 1),
        Item(4, "mime", ascii("<xmp>$SECRET</xmp>")),
        Item(5, "abcd", ascii(SECRET), method = 1),
        Item(6, "av01", ascii("tile two")),
        Item(7, "uri ", ascii(SECRET)),
    )
    private val properties = box("iprp", box("ipco", box("irot", bytes(1))), fullBox("ipma", 0, be32(0)))

    /** ftyp, mdat and meta; all data in the order of [items]. */
    private fun heif(
        items: List<Item> = this.items,
        version: Int = 1,
        width: Int = 4,
        baseWidth: Int = 4,
        base: Long = 0,
        primary: Int = 1,
        inMeta: ByteArray = ByteArray(0),
        properties: ByteArray = this.properties,
        change: (List<Place>) -> List<Place> = { it },
    ): ByteArray {
        val start = ftyp("heic")
        val ends = longArrayOf(start.size + 8L, 0)
        val places = items.map {
            val offset = ends[it.method]
            ends[it.method] += it.data.size.toLong()
            Place(it.id, it.method, listOf(Extent(offset - base, it.data.size.toLong())), base)
        }
        fun data(method: Int) = join(*items.filter { it.method == method }.map { it.data }.toTypedArray())
        val meta = fullBox(
            "meta", 0, hdlr("pict", SECRET), pitm(primary), iinf(*items.map { infe(it.id, it.type) }.toTypedArray()),
            iloc(version, change(places), width, baseWidth), properties, box("idat", data(1)), inMeta,
        )
        return join(start, box("mdat", data(0)), meta)
    }

    private fun expected(item: Item) = when {
        item.type in setOf("hvc1", "av01", "grid") -> item.data
        item.type == "Exif" && item.data.size >= 18 -> EMPTY_EXIF.copyOf(item.data.size)
        else -> ByteArray(item.data.size)
    }

    private fun check(file: ByteArray, items: List<Item> = this.items) {
        val result = clean(file)
        assertEquals(file.size, result.size)
        val data = ftyp("heic").size + 8
        val inFile = join(*items.filter { it.method == 0 }.map(::expected).toTypedArray())
        assertArrayEquals(inFile, result.copyOfRange(data, data + inFile.size))
        assertTrue(result.indexOf(box("idat", *items.filter { it.method == 1 }.map(::expected).toTypedArray())) > 0)
        assertTrue(result.indexOf(properties) > 0)
        assertFalse(SECRET in result)
    }

    @Test fun onlyThePictureStays() {
        check(heif())
        check(heif(version = 2))
        check(heif(width = 8, baseWidth = 8))
        check(heif(base = 20, items = items.filter { it.method == 0 }), items.filter { it.method == 0 })
        check(heif(baseWidth = 0))
        val inFile = items.filter { it.method == 0 }
        check(heif(version = 0, items = inFile), inFile)
    }

    @Test fun theBrandOfAMakerBecomesANeutralOne() {
        // As long as the one of heif().
        val rest = heif().let { it.copyOfRange(ftyp("heic").size, it.size) }
        val result = clean(join(ftyp("heic", 5, "CAEP"), rest))
        assertArrayEquals(ftyp("heic", 0, "mif1"), result.copyOf(ftyp("heic").size))
        for (brand in listOf("mif1", "miaf", "MiHB", "MiHE", "MiPr", "tmap", "avif", "MA1B")) {
            assertArrayEquals(ftyp("heic", 0, brand), clean(join(ftyp("heic", 0, brand), rest)).copyOf(ftyp("heic").size))
        }
    }

    @Test fun bytesThatNoItemNamesAreZero() {
        // The second item is not in the list of items any more, but its data is.
        val file = heif(change = { places -> places.filter { it.id !in setOf(2, 4, 5) } })
        val result = clean(file)
        assertFalse(SECRET in result)
        val inFile = items.filter { it.method == 0 }
        val at = ftyp("heic").size + 8
        val expected = join(*inFile.map { if (it.type == "Exif") ByteArray(it.data.size) else expected(it) }.toTypedArray())
        assertArrayEquals(expected, result.copyOfRange(at, at + expected.size))
        assertTrue(result.indexOf(box("idat", grid, ByteArray(SECRET.length))) > 0)
    }

    @Test fun aVideoAppendedToThePhotoIsCutOff() {
        val track = { type: String, at: Int ->
            box(
                "trak", fullBox("tkhd", 0, ByteArray(80)),
                box("mdia", fullBox("mdhd", 0, ByteArray(20)), hdlr(type, ""), box("minf", box("stbl", stbl(10, at)))),
            )
        }
        val at = ftyp("mp42").size + 8
        val moov = box("moov", fullBox("mvhd", 0, ByteArray(96)), track("vide", at), track("meta", at + 10))
        val video = join(ftyp("mp42"), box("mdat", ascii("VIDEOFRAMEGPS-SECRET")), moov)
        assertArrayEquals(clean(heif()), clean(join(heif(), video)))
        assertArrayEquals(clean(heif()), clean(join(heif(), video, video)))
        // Without a photo in front there is nothing to keep.
        refused(join(ftyp("heic"), video))
        refused(join(box("free"), heif()))
    }

    private fun stbl(size: Int, offset: Int) = join(
        fullBox("stsd", 0, be32(1), box("av01", ByteArray(78))), fullBox("stsc", 0, be32(1), be32(1), be32(1), be32(1)),
        fullBox("stsz", 0, be32(size), be32(1)), fullBox("stco", 0, be32(1), be32(offset)),
    )

    @Test fun onlyPropertiesOfThePictureStay() {
        fun iprp(vararg association: ByteArray, wide: Boolean = false, version: Int = 0): ByteArray {
            val container = box(
                "ipco", fullBox("ispe", 0, be32(3), be32(4)), fullBox("udes", 0, ascii(SECRET)), box("uuid", ByteArray(16) { 3 }, ascii(SECRET)),
                fullBox("altt", 0, ascii(SECRET)), box("irot", bytes(1)), fullBox("crtt", 0, ascii(SECRET)),
            )
            return box("iprp", container, box("ipma", bytes(version, 0, 0, if (wide) 1 else 0), be32(association.size), *association))
        }
        val cleaned = box(
            "ipco", fullBox("ispe", 0, be32(3), be32(4)), box("udes", ByteArray(4 + SECRET.length)), box("uuid", ByteArray(16 + SECRET.length)),
            box("altt", ByteArray(4 + SECRET.length)), box("irot", bytes(1)), box("crtt", ByteArray(4 + SECRET.length)),
        )
        // Essential ones have the highest bit; item 1 is a picture, item 2 is Exif.
        val accepted = listOf(
            iprp(join(be16(1), bytes(3, 0x81, 2, 0x85))),
            iprp(join(be16(1), bytes(2), be16(0x8001), be16(2)), wide = true),
            iprp(join(be32(1), bytes(2, 0x81, 2)), version = 1),
            iprp(join(be16(2), bytes(1, 0x82))),
        )
        for (properties in accepted) {
            val result = clean(heif(properties = properties))
            assertTrue(result.indexOf(cleaned) > 0)
            assertFalse(SECRET in result)
        }
        refused(heif(properties = iprp(join(be16(1), bytes(2, 0x81, 0x82)))))
        refused(heif(properties = iprp(join(be16(1), bytes(1), be16(0x8003)), wide = true)))
        refused(heif(properties = iprp(join(be32(1), bytes(1, 0x86)), version = 1)))
        refused(heif(properties = iprp(join(be16(1), bytes(1, 7)))))
    }

    @Test fun theCameraOfAPictureIn3dStays() {
        val container = box("ipco", fullBox("cmin", 0, ascii("inner")), fullBox("cmex", 0, ascii("outer")))
        val properties = box("iprp", container, fullBox("ipma", 0, be32(1), be16(1), bytes(2, 0x81, 0x82)))
        assertTrue(clean(heif(properties = properties)).indexOf(properties) > 0)
    }

    @Test fun aReferenceToAnUnknownItemIsRefused() {
        fun iref(type: String, from: Int, vararg to: Int) =
            fullBox("iref", 0, box(type, be16(from), be16(to.size), *to.map(::be16).toTypedArray()))
        for (type in listOf("dimg", "auxl", "thmb", "cdsc")) {
            refused(heif(inMeta = iref(type, 1, 6, 5)))
            refused(heif(inMeta = iref(type, 1, 99)))
            check(heif(inMeta = iref(type, 3, 1, 6)))
            check(heif(inMeta = iref(type, 1, 2, 4, 7)))
            // From what goes to the picture.
            check(heif(inMeta = iref(type, 5, 1)))
        }
        refused(heif(inMeta = fullBox("iref", 1, box("dimg", be32(1), be16(1), be32(5)))))
        check(heif(inMeta = fullBox("iref", 1, box("dimg", be32(3), be16(1), be32(1)))))
    }

    @Test fun aJpegItemMustNotHoldMetadata() {
        fun file(data: ByteArray) = heif(listOf(Item(1, "jpeg", data)))
        val profile = icc(1, 1, "profile")
        val adobe = segment(0xEE, join(ascii("Adobe"), ByteArray(7)))
        for (good in listOf(jpeg(), jpeg(jfif(), profile, adobe))) {
            val result = clean(file(good))
            val at = ftyp("heic").size + 8
            assertArrayEquals(good, result.copyOfRange(at, at + good.size))
        }
        refused(file(jpeg(exifSegment(tiff(6)))))
        refused(file(jpeg(segment(0xE1, ascii("http://ns.adobe.com/xap/1.0/\u0000")))))
        refused(file(jpeg(segment(0xE2, ascii("MPF\u0000 $SECRET")))))
        refused(file(jpeg(segment(0xEE, ascii(SECRET)))))
        refused(file(jpeg(segment(0xFE, ascii(SECRET)))))
        refused(file(join(jpeg(), ascii(SECRET))))
        refused(file(ascii("no JPEG")))
        // In two parts, of which the second has the comment.
        val split = { data: ByteArray ->
            heif(listOf(Item(1, "jpeg", data))) { places ->
                val whole = places[0].extents[0]
                listOf(Place(1, 0, listOf(Extent(whole.offset, 3), Extent(whole.offset + 3, whole.length - 3))))
            }
        }
        clean(split(jpeg()))
        refused(split(jpeg(segment(0xFE, ascii(SECRET)))))
    }

    @Test fun dataInOtherFilesIsRefused() {
        fun dinf(entry: ByteArray) = heif(inMeta = box("dinf", fullBox("dref", 0, be32(1), entry)))
        check(dinf(box("url ", be32(1))))
        refused(dinf(box("url ", be32(0), ascii("http://"))))
        refused(dinf(box("url ", be32(1), ascii("C:/Users"))))
    }

    @Test fun shortExifDataIsZero() {
        for (size in listOf(17, 18)) {
            val short = listOf(Item(1, "hvc1", ascii("tile")), Item(2, "Exif", ByteArray(size) { 1 }))
            check(heif(short), short)
        }
    }

    @Test fun dataInSeveralExtents() {
        val split = heif { places ->
            places.map { place ->
                if (place.id != 2) return@map place
                val whole = place.extents.single()
                Place(place.id, 0, listOf(Extent(whole.offset, 5), Extent(whole.offset + 5, 7), Extent(whole.offset + 12, whole.length - 12)))
            }
        }
        check(split)
    }

    @Test fun aLengthOfZeroReachesTheEnd() {
        // Exif at the end of idat, and an mdat at the end of the file.
        val inData = listOf(Item(1, "hvc1", ascii("tile")), Item(3, "grid", grid, 1), Item(2, "Exif", exif, 1))
        val open = { places: List<Place> ->
            places.map { if (it.id == 2) Place(2, it.method, listOf(Extent(it.extents[0].offset, 0))) else it }
        }
        check(heif(inData, change = open), inData)

        fun atEnd(at: Long) = join(
            ftyp("heic"),
            fullBox(
                "meta", 0, hdlr("pict", ""), pitm(1), iinf(infe(1, "hvc1"), infe(2, "mime")),
                iloc(0, listOf(Place(1, 0, listOf(Extent(at, 4))), Place(2, 0, listOf(Extent(at + 4, 0))))),
            ),
            box("mdat", ascii("tile$SECRET")),
        )
        val at = atEnd(0).size - 4L - SECRET.length
        val result = clean(atEnd(at))
        assertArrayEquals(join(ascii("tile"), ByteArray(SECRET.length)), result.copyOfRange(at.toInt(), result.size))
        // In front of other data it would reach into that.
        refused(heif(change = open))
    }

    @Test fun otherBoxesAndTheVideoOfAMovingPhotoGo() {
        val file = join(heif(inMeta = box("uuid", ascii(SECRET))), box("mpvd", ascii(SECRET)), box("free", ascii(SECRET)))
        check(file)
        assertTrue(clean(file).indexOf(box("free", ByteArray(SECRET.length))) > 0)
        // What is no box at the end is cut off.
        assertArrayEquals(clean(heif()), clean(join(heif(), ascii("SEFH $SECRET"))))
    }

    @Test fun aSequenceKeepsItsPictures() {
        val at = ftyp("avis").size + 8
        fun trak(type: String, offset: Int, vararg more: ByteArray) = box(
            "trak", fullBox("tkhd", 0, ByteArray(80)), *more,
            box("mdia", fullBox("mdhd", 0, be32(77), be32(77), ByteArray(12)), hdlr(type, SECRET), box("minf", box("stbl", stbl(4, offset)))),
        )
        val reference = box("tref", box("auxl", be32(1)))
        fun file(metadataAt: Int) = join(
            ftyp("avis"), box("mdat", ascii("tilemaskGPS!")),
            fullBox("meta", 0, hdlr("pict", ""), pitm(1), iinf(infe(1, "av01")), iloc(0, listOf(Place(1, 0, listOf(Extent(at.toLong(), 4)))))),
            box("moov", fullBox("mvhd", 0, ByteArray(96)), trak("pict", at), trak("auxv", at + 4, reference), trak("meta", metadataAt), box("udta", ascii(SECRET))),
        )
        val result = clean(file(at + 8))
        assertArrayEquals(join(ascii("tilemask"), ByteArray(4)), result.copyOfRange(at, at + 12))
        assertTrue(result.indexOf(reference) > 0)
        assertFalse(SECRET in result)
        // Samples of the metadata in the data of a picture.
        refused(file(at + 2))
    }

    private fun changed(id: Int, change: (Place) -> Place) =
        refused(heif { places -> places.map { if (it.id == id) change(it) else it } })

    @Test fun placesThatAreNotKnownAreRefused() {
        changed(2) { Place(2, 2, it.extents) }
        changed(2) { Place(2, 0, it.extents, reference = 1) }
        // Outside of mdat and idat, in the file and in idat.
        changed(2) { Place(2, 0, listOf(Extent(0, 8))) }
        changed(2) { Place(2, 0, listOf(Extent(1_000_000, 8))) }
        changed(2) { Place(2, 0, listOf(Extent(it.extents[0].offset, -1))) }
        changed(5) { Place(5, 1, listOf(Extent(8, 100))) }
        // Into the picture, from both sides.
        changed(4) { Place(4, 0, listOf(Extent(it.extents[0].offset, it.extents[0].length + 1))) }
        changed(4) { Place(4, 0, listOf(Extent(ftyp("heic").size + 8L + 7, 20))) }
        // The same item twice, an unknown version or width.
        refused(heif { it + it[0] })
        refused(heif(version = 3))
        refused(heif(width = 2))
    }

    @Test fun otherStructuresAreRefused() {
        refused(ftyp("heic"))
        refused(join(ftyp("heic"), box("mdat", ascii("data"))))
        refused(heif(primary = 2))
        refused(heif(primary = 99))
        refused(heif().let { it.copyOf(it.size - 4) })
        refused(join(heif(), box("moof")))
        val place = Place(1, 0, listOf(Extent(ftyp("heic").size + 8L, 4)))
        fun meta(vararg parts: ByteArray) = refused(join(ftyp("heic"), box("mdat", ascii("data")), fullBox("meta", 0, *parts)))
        meta(pitm(1), iloc(0, listOf(place)))
        meta(pitm(1), iinf(infe(1, "hvc1")))
        meta(iinf(infe(1, "hvc1")), iloc(0, listOf(place)))
        meta(pitm(1), iinf(infe(1, "hvc1", version = 0)), iloc(0, listOf(place)))
        meta(pitm(1), iinf(infe(1, "hvc1"), infe(1, "Exif")), iloc(0, listOf(place)))
    }

    @Test(timeout = 5000) fun absurdCountsEndQuickly() {
        // Extents that take no room in the table: 65535 for each 6 bytes.
        val item = { id: Int -> join(be16(id), be16(0), be16(-1)) }
        val table = fullBox("iloc", 0, bytes(0, 0), be16(60_000), *Array(60_000) { item(it) })
        refused(join(ftyp("heic"), box("mdat", ascii("data")), fullBox("meta", 0, pitm(1), iinf(infe(1, "hvc1")), table)))
        // One and the same range many times.
        val data = ftyp("heic").size + 8L
        val places = List(60_000) { Place(it + 2, 0, listOf(Extent(data + 4, 4_000_000))) }
        clean(
            join(
                ftyp("heic"), box("mdat", ascii("tile"), ByteArray(4_000_000)),
                fullBox("meta", 0, pitm(1), iinf(infe(1, "hvc1")), iloc(0, listOf(Place(1, 0, listOf(Extent(data, 4)))) + places)),
            ),
        )
    }
}
