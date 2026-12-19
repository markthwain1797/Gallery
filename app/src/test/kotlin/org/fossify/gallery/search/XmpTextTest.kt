package org.fossify.gallery.search

import org.junit.Assert.assertEquals
import org.junit.Test

class XmpTextTest {
    @Test
    fun readsTitleDescriptionKeywordsAndPlaces() {
        val xmp = """
            <x:xmpmeta><rdf:RDF><rdf:Description>
              <dc:title><rdf:Alt><rdf:li xml:lang="x-default">Holiday</rdf:li></rdf:Alt></dc:title>
              <dc:description><rdf:Alt><rdf:li xml:lang="x-default">Anna &amp; Ben at the lake</rdf:li></rdf:Alt></dc:description>
              <dc:subject><rdf:Bag><rdf:li>lake</rdf:li><rdf:li>family</rdf:li></rdf:Bag></dc:subject>
              <photoshop:City>Z&#252;rich</photoshop:City>
              <dc:creator><rdf:Seq><rdf:li>Someone Else</rdf:li></rdf:Seq></dc:creator>
            </rdf:Description></rdf:RDF></x:xmpmeta>
        """.trimIndent()
        assertEquals("Holiday\nAnna & Ben at the lake\nlake\nfamily\nZürich", XmpText.extract(xmp))
    }

    @Test
    fun nothingToReadGivesAnEmptyString() {
        assertEquals("", XmpText.extract("<x:xmpmeta><rdf:RDF/></x:xmpmeta>"))
        assertEquals("", XmpText.extract(""))
    }

    @Test
    fun duplicatesAreKeptOnce() {
        val xmp = "<dc:title><rdf:Alt><rdf:li>A</rdf:li></rdf:Alt></dc:title><dc:description><rdf:Alt><rdf:li>A</rdf:li></rdf:Alt></dc:description>"
        assertEquals("A", XmpText.extract(xmp))
    }
}
