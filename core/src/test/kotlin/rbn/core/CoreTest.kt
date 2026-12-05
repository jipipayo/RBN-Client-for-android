package rbn.core

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.ServerSocket
import java.time.Instant
import kotlin.concurrent.thread

// NOTE: the sample lines are hand written. Replace them with captured RBN output.
private const val CW = "DX de DL8LAS-#:  14025.0  EA4ABC         CW    15 dB  22 WPM  CQ      1439Z"
private const val FT8 = "DX de W3LPL-1-#: 14074.0  K1ABC          FT8   -10 dB  CQ      1439Z"
private val NOW: Instant = Instant.parse("2026-12-04T14:40:00Z")

class ParserTest {
    @Test fun parsesCw() {
        val s = SpotParser.parse(CW, NOW)!!
        assertEquals("DL8LAS", s.spotter)
        assertEquals("EA4ABC", s.dx)
        assertEquals(Band.B20, s.band)
        assertEquals(15, s.snrDb)
        assertEquals(22, s.speed)
        assertEquals("CQ", s.type)
        assertEquals(Instant.parse("2026-12-04T14:39:00Z"), s.time)
    }

    @Test fun parsesDigitalWithoutSpeed() {
        val s = SpotParser.parse(FT8, NOW)!!
        assertEquals("W3LPL", s.spotter)
        assertEquals(-10, s.snrDb)
        assertNull(s.speed)
        assertNotNull(SpotParser.parse(FT8.replace("FT8", "FT4"), NOW))
    }

    @Test fun spotBeforeMidnightBelongsToYesterday() {
        val s = SpotParser.parse(CW.replace("1439Z", "2359Z"), Instant.parse("2026-12-05T00:00:30Z"))!!
        assertEquals(Instant.parse("2026-12-04T23:59:00Z"), s.time)
    }

    @Test fun rejectsOtherText() {
        assertNull(SpotParser.parse("Please enter your call:"))
        assertNull(SpotParser.parse(CW.replace("1439Z", "2599Z")))
    }
}

class CtyTest {
    private val cty = CtyDatabase.parse(
        """
        Spain:                    14:  37:  EU:   40.32:     3.43:    -1.0:  EA:
            AM,EA,EB,=ED1XYZ(14)[37];
        Canary Islands:           33:  36:  AF:   28.32:    15.85:     0.0:  EA8:
            AM8,EA8,EB8;
        Fed. Rep. of Germany:     14:  28:  EU:   51.00:   -10.00:    -1.0:  DL:
            DA,DL;
        """.trimIndent()
    )

    @Test fun longestPrefixAndPortable() {
        assertEquals("Spain", cty.lookup("EA4ABC")?.name)
        assertEquals("Canary Islands", cty.lookup("EA8ABC")?.name)
        assertEquals("Canary Islands", cty.lookup("EA8/DL1ABC")?.name)
        assertEquals("Spain", cty.lookup("EA4ABC/P")?.name)
        assertEquals("Spain", cty.lookup("ED1XYZ")?.name)
        assertNull(cty.lookup("DL1ABC/MM"))
        assertNull(cty.lookup("ZZ1ZZ"))
    }

    @Test fun flag() {
        assertEquals("🇪🇸", Flags.parse("EA\tES").emoji(cty.lookup("EA4ABC")!!))
    }
}

class BundledDataTest {
    // Gradle runs tests from the module directory.
    private fun asset(name: String) = java.io.File("../app/src/main/assets/$name").readText()

    @Test fun readsBundledFiles() {
        val cty = CtyDatabase.parse(asset("cty.dat"))
        val flags = Flags.parse(asset("itu_iso_mapping.txt"))
        assertEquals("Spain", cty.lookup("EA4ABC")?.name)
        assertEquals("Canary Islands", cty.lookup("EA8/DL1ABC")?.name)
        assertEquals("United States", cty.lookup("W3LPL")?.name)
        fun flag(call: String) = flags.emoji(cty.lookup(call)!!)
        assertEquals("\uD83C\uDDEA\uD83C\uDDF8", flag("EA4ABC"))
        val black = "\uD83C\uDFF4"
        listOf("G4ABC", "GM3XYZ", "GW3XYZ").forEach { assertTrue(flag(it)!!.startsWith(black)) }
        // The mapping lists "IB;ES" for the Balearics, and IB has no flag emoji.
        assertEquals("\uD83C\uDDEA\uD83C\uDDF8", flag("EA6N"))
        assertEquals("\uD83C\uDDEE\uD83C\uDDE8", flag("EA8ABC"))
    }

    @Test fun translatesEveryEntity() {
        val names = parseEntityNames(asset("entity_names_es.txt"))
        val primaries = asset("cty.dat").split(';').map { it.split(':') }
            .filter { it.size >= 9 }.map { it[7].trim() }.filterNot { it.startsWith("*") }
        assertEquals(emptyList<String>(), primaries.filterNot { it in names })
        val cty = CtyDatabase.parse(asset("cty.dat"), names)
        assertEquals("Islas Baleares", cty.lookup("EA6N")?.name)
        assertEquals("Estados Unidos", cty.lookup("W3LPL")?.name)
    }
}

class GroupAndFilterTest {
    private val a = SpotParser.parse(CW, NOW)!!

    @Test fun groupsSameSignal() {
        val other = a.copy(spotter = "K1TTT", frequencyKhz = 14025.2, snrDb = 30)
        val far = a.copy(frequencyKhz = 14030.0)
        val groups = SpotGrouper.group(listOf(a, far, other))
        assertEquals(2, groups.size)
        assertEquals(2, groups[0].spotterCount)
        assertEquals(30, groups[0].bestSnrDb)
    }

    @Test fun listsSpottersByStrength() {
        val strong = a.copy(spotter = "K1TTT", snrDb = a.snrDb + 20)
        val newer = a.copy(snrDb = a.snrDb + 1)
        val group = SpotGrouper.group(listOf(a, strong, newer)).single()
        assertEquals(listOf(strong, newer), group.latestBySnr)
    }

    @Test fun recognizesOwnStation() {
        assertTrue(StationMatch.isStation("EA4ABC", "ea4abc"))
        assertTrue(StationMatch.isStation("EA4ABC/P", "EA4ABC"))
        assertTrue(StationMatch.isStation("F/EA4ABC", "EA4ABC/M"))
        assertTrue(!StationMatch.isStation("EA4ABCD", "EA4ABC"))
        assertTrue(!StationMatch.isStation("EA4ABC", ""))
    }

    @Test fun searchesByPrefix() {
        assertTrue(StationMatch.startsWith("EA6XX", "ea6"))
        assertTrue(StationMatch.startsWith("DL1ABC/EA6", "EA6"))
        assertTrue(StationMatch.startsWith("EA6/DL1ABC", "EA6/DL"))
        assertTrue(StationMatch.startsWith("K1TTT", " "))
        assertTrue(!StationMatch.startsWith("K1TTT", "TTT"))
    }

    @Test fun suspectsCutOffCallsigns() {
        fun heard(dx: String, vararg spotters: String) = spotters.map { a.copy(dx = dx, spotter = it) }
        fun hint(spots: List<Spot>) = SpotGrouper.group(spots).let { groups ->
            SpotGrouper.completionOf(groups.single { it.dx == "KA2D" }, groups)
        }
        val short = heard("KA2D", "K1TTT")
        val long = heard("KA2DDX", "W1AW", "W3LPL", "K3LR")
        assertEquals("KA2DDX", hint(short + long))
        // Too few reports of the longer call, or several of the shorter one.
        assertEquals(null, hint(short + long.take(2)))
        assertEquals(null, hint(heard("KA2D", "K1TTT", "VE3EID") + long))
        // Another frequency, or a portable suffix.
        assertEquals(null, hint(short + long.map { it.copy(frequencyKhz = it.frequencyKhz + 1) }))
        assertEquals(null, hint(short + long.map { it.copy(dx = "KA2D/P") }))
    }

    @Test fun keepsRecentItems() {
        val buffer = RecentBuffer<Int>(maxAgeMillis = 100, maxSize = 3)
        buffer.add(1, 0)
        buffer.add(2, 50)
        assertEquals(listOf(1, 2), buffer.items(100))
        assertEquals(listOf(2), buffer.items(101))
        (3..5).forEach { buffer.add(it, 110) }
        assertEquals(listOf(3, 4, 5), buffer.items(110))
        assertEquals(emptyList<Int>(), buffer.items(211))
    }

    @Test fun filters() {
        assertTrue(SpotFilter().matches(a) { null })
        assertTrue(!SpotFilter(hiddenBands = setOf(Band.B20)).matches(a) { null })
        assertTrue(!SpotFilter(hiddenDxContinents = setOf("EU")).matches(a) { "EU" })
    }

    @Test fun filtersChosenSpotters() {
        assertTrue(SpotFilter(onlySpotters = setOf(a.spotter, "K1TTT")).matches(a) { null })
        assertTrue(!SpotFilter(onlySpotters = setOf("K1TTT")).matches(a) { null })
        // The continent filter still applies to a chosen spotter.
        assertTrue(!SpotFilter(onlySpotters = setOf(a.spotter), hiddenSpotterContinents = setOf("EU")).matches(a) { "EU" })
    }

    @Test fun filtersCwSpeed() {
        // The sample is 22 WPM; both limits are inclusive.
        assertTrue(SpotFilter(minWpm = 22, maxWpm = 22).matches(a) { null })
        assertTrue(!SpotFilter(minWpm = 23).matches(a) { null })
        assertTrue(!SpotFilter(maxWpm = 21).matches(a) { null })
        assertTrue(SpotFilter(minWpm = 30).matches(a.copy(mode = "RTTY")) { null })
    }

    @Test fun callsigns() {
        assertTrue(Callsigns.isValid("ea4abc"))
        assertTrue(!Callsigns.isValid("hello"))
    }
}

class ClientTest {
    @Test fun logsInReceivesAndReconnects() = runBlocking {
        ServerSocket(0).use { server ->
            val logins = mutableListOf<String>()
            thread(isDaemon = true) {
                repeat(2) {
                    server.accept().use { s ->
                        s.getOutputStream().write("Please enter your call: ".toByteArray())
                        logins += s.getInputStream().bufferedReader().readLine()
                        s.getOutputStream().write("Welcome\r\n$CW\r\n".toByteArray())
                        s.getOutputStream().flush()
                    }
                }
            }
            val client = RbnClient("EA4ABC", server.localPort, "127.0.0.1", initialBackoffMillis = 10)
            val events = withTimeout(5_000) { client.events().take(8).toList() }
            assertEquals(2, events.count { it is RbnEvent.Received })
            assertEquals(listOf("EA4ABC", "EA4ABC"), logins.toList())
        }
    }

    @Test fun cancelsWhileServerIsSilent() = runBlocking {
        ServerSocket(0).use { server ->
            val client = RbnClient("EA4ABC", server.localPort, "127.0.0.1")
            withTimeout(3_000) { client.events().first() }
            Unit
        }
    }
}
