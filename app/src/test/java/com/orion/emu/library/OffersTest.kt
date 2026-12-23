package com.orion.emu.library

import com.orion.emu.contents.ContentProfile
import com.orion.emu.contents.RemoteList
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OffersTest {
    private val sha = "a".repeat(64)
    private val other = "b".repeat(64)

    private fun asset(vararg urls: String, size: Long = 100, hash: String = sha) = Asset(urls.toList(), size, hash)

    private fun wine(
        name: String, standard: Boolean = false, prefix: Asset? = null, needsApp: Int = 0, rollout: Int = 100, withdrawn: Boolean = false,
        type: String = "Proton",
    ) = Part(type, name, 1, asset("https://dl.example/$name.tzst", "https://mirror.example/$name.tzst"), prefix, "Good", needsApp, 0, standard, rollout, withdrawn)

    private fun manifest(vararg parts: Part) = Manifest(1, "dev", 0, 0, null, 22, emptyList(), parts.toList())

    @Test fun anOfferCarriesWhatItsFileMustBe() {
        val list = manifest(wine("proton-11", standard = true, prefix = asset("https://dl.example/p.tzst", size = 50, hash = other)))
            .offers(setOf("Proton", "Wine"), app = 21, bucket = 0).toString()
        val offer = RemoteList.read(list).single()
        assertEquals(ContentProfile.ContentType.CONTENT_TYPE_PROTON, offer.type)
        assertEquals("https://dl.example/proton-11.tzst", offer.remoteUrl)
        assertEquals(listOf("https://mirror.example/proton-11.tzst"), offer.alternates)
        assertEquals(sha, offer.sha256)
        assertEquals(100L, offer.size)
        assertEquals("https://dl.example/p.tzst", offer.prefixUrl)
        assertEquals(other, offer.prefixSha256)
        assertEquals(50L, offer.prefixSize)
        assertTrue(offer.recommended)
    }

    @Test fun aListWithoutHashesStillReadsAndIsNotChecked() {
        val offer = RemoteList.read("""[{"type":"Proton","verName":"x","remoteUrl":"https://a.example/x.tzst"}]""").single()
        assertNull(offer.sha256)
        assertEquals(0L, offer.size)
        assertTrue(offer.alternates.orEmpty().isEmpty())
    }

    @Test fun aBadHashIsNotTrusted() {
        val offer = RemoteList.read("""[{"type":"Proton","verName":"x","remoteUrl":"https://a.example/x.tzst","sha256":"nothex"}]""").single()
        assertNull(offer.sha256)
    }

    @Test fun anAddressThatIsNotHttpsIsNeverAnAlternate() {
        val offer = RemoteList.read("""[{"type":"Proton","verName":"x","remoteUrl":"https://a.example/x.tzst","alternates":["http://b.example/x","https://c.example/x"]}]""").single()
        assertEquals(listOf("https://c.example/x"), offer.alternates)
    }

    @Test fun withdrawnAndNotYetRolledOutPartsAreLeftOut() {
        val all = manifest(wine("old", withdrawn = true), wine("slow", rollout = 10), wine("fine"))
        val names = { bucket: Int -> RemoteList.read(all.offers(setOf("Proton"), 21, bucket).toString()).map { it.verName } }
        assertEquals(listOf("fine"), names(50))
        assertEquals(listOf("slow", "fine"), names(5))
    }

    @Test fun aPartForANewerOrionIsLeftOut() {
        val all = manifest(wine("needs-newer", needsApp = 30), wine("fine"))
        assertEquals(listOf("fine"), RemoteList.read(all.offers(setOf("Proton"), 21, 0).toString()).map { it.verName })
    }

    @Test fun onlyTheAskedForTypesAreOffered() {
        val all = manifest(wine("a", type = "Proton"), wine("b", type = "DXVK"))
        assertEquals(listOf("a"), RemoteList.read(all.offers(setOf("Proton", "Wine"), 21, 0).toString()).map { it.verName })
    }

    @Test fun box64ecContentTypeParsesInRemoteLists() {
        val offer = RemoteList.read("""[{"type":"Box64EC","verName":"0.3.7-ec","verCode":1,"remoteUrl":"https://a.example/box64ec.wcp"}]""").single()
        assertEquals(ContentProfile.ContentType.CONTENT_TYPE_BOX64EC, offer.type)
        assertEquals("0.3.7-ec", offer.verName)
    }
}
