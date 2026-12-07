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
import kotlin.math.roundToInt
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

    @Test fun readsBundledNodes() {
        val text = asset("node_locators.txt")
        val lines = text.lines().filter { it.isNotBlank() && !it.startsWith("#") }
        assertTrue(lines.size > 250)
        assertEquals(emptyList<String>(), lines.filter { Maidenhead.toLatLon(it.split(" ").getOrElse(1) { "" }) == null })
        val nodes = NodeLocations.parse(text)
        assertEquals(Maidenhead.toLatLon("IN73CI"), nodes["EA1URA"])
        assertEquals(Maidenhead.toLatLon("EM28QP"), nodes["AC0C"])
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

class LocationTest {
    private val a = SpotParser.parse(CW, NOW)!!

    @Test fun readsLocators() {
        val centre = Maidenhead.toLatLon("IN80")!!
        assertEquals(40.5, centre.lat, 0.001)
        assertEquals(-3.0, centre.lon, 0.001)
        val sub = Maidenhead.toLatLon("jn58td")!!
        assertEquals(48.146, sub.lat, 0.001)
        assertEquals(11.625, sub.lon, 0.001)
        assertTrue(Maidenhead.isValid(" IN80dm "))
        listOf("", "IN8", "IN80d", "ZZ99", "IN80ZZ", "1N80").forEach { assertEquals(null, Maidenhead.toLatLon(it)) }
    }

    @Test fun measuresDistance() {
        val km = Geo.distanceKm(Maidenhead.toLatLon("IN80")!!, Maidenhead.toLatLon("JN58TD")!!)
        assertEquals(1437.0, km, 2.0)
        assertEquals(0.0, Geo.distanceKm(Maidenhead.toLatLon("IN80")!!, Maidenhead.toLatLon("IN80")!!), 0.001)
    }

    @Test fun readsNodeList() {
        val nodes = NodeLocations.parse("# comment\nEA1URA IN73CI\nAC0C-1 EM28QP\nBAD XX00\n\nK3LR  FN20")
        // The numbered node is listed twice: as AC0C-1 and as AC0C.
        assertEquals(4, nodes.size)
        assertEquals(Maidenhead.toLatLon("EM28QP"), nodes["AC0C"])
        assertEquals(Maidenhead.toLatLon("EM28QP"), nodes["ac0c-1"])
        assertEquals(Maidenhead.toLatLon("FN20"), nodes["K3LR"])
        assertEquals(null, nodes["BAD"])
        assertEquals(null, nodes["W1AW"])
    }

    @Test fun findsNearbySpotters() {
        val nodes = NodeLocations.parse("EA1URA IN73CI\nEA2CW IN83MG\nDF7GB JN49CX\nK3LR FN20")
        val spots = listOf("DF7GB", "EA2CW", "K3LR", "NOPOS", "EA1URA", "EA2CW").mapIndexed { i, call ->
            a.copy(spotter = call, snrDb = 10 + i)
        }
        val group = SpotGrouper.group(spots).single()
        val me = Maidenhead.toLatLon("IN80")!!
        val near = NearbySpotters.of(group, nodes, me, 600)
        // Closest first, one report per receiver, the latest of each.
        assertEquals(listOf("EA2CW", "EA1URA"), near.map { it.spot.spotter })
        assertEquals(15, near[0].spot.snrDb)
        assertTrue(near.all { it.distanceKm in 1..600 })
        assertEquals(listOf("DF7GB", "EA1URA", "EA2CW"), NearbySpotters.of(group, nodes, me, 2000).map { it.spot.spotter }.sorted())
    }
}

class ReceiverMapTest {
    private val a = SpotParser.parse(CW, NOW)!!
    private val me = Maidenhead.toLatLon("IN70RU")!!

    @Test fun keepsDistanceAndDirection() {
        val rome = LatLon(41.9, 12.5)
        val p = Azimuthal.project(me, rome)
        assertEquals(Geo.distanceKm(me, rome), p.distanceKm, 0.001)
        assertEquals(p.distanceKm, Math.hypot(p.east, p.north), 0.01)
        // Rome is to the east of Avila, a little north.
        assertTrue(p.east > 1000 && p.north > 0)
        val centre = Azimuthal.project(me, me)
        assertEquals(0.0, centre.distanceKm, 0.001)
        assertTrue(Azimuthal.project(me, LatLon(60.0, me.lon)).north > 2000)
    }

    @Test fun picksTheRadius() {
        assertEquals(500, ReceiverMaps.radiusFor(300.0))
        assertEquals(3000, ReceiverMaps.radiusFor(2654.0))
        assertEquals(8000, ReceiverMaps.radiusFor(6100.0))
        assertEquals(20000, ReceiverMaps.radiusFor(19000.0))
        // The scale bar is always shorter than the map is wide.
        listOf(500, 1000, 2000, 6000, 20000).forEach { assertTrue(ReceiverMaps.scaleFor(it) < it) }
        assertEquals(2500, ReceiverMaps.scaleFor(6000))
    }

    @Test fun centresOnTheWholeSet() {
        val tokyo = LatLon(35.7, 139.7)
        val c = MapCenter.of(listOf(me, tokyo))
        // Two points: the middle is the same distance from both.
        assertEquals(Geo.distanceKm(c, me), Geo.distanceKm(c, tokyo), 150.0)
        assertEquals(Geo.distanceKm(me, tokyo) / 2, Geo.distanceKm(c, me), 150.0)
        // A crowd on one side does not pull the middle away from the far point.
        val crowd = List(30) { LatLon(50.0, 10.0) }
        val c2 = MapCenter.of(listOf(me, tokyo) + crowd)
        assertEquals(Geo.distanceKm(c2, me), Geo.distanceKm(c2, tokyo), 300.0)
        assertEquals(me, MapCenter.of(listOf(me)))
    }

    @Test fun readsTheBundledCoast() {
        val text = java.io.File("../app/src/main/assets/coast.txt").readText()
        val coast = Coastline.parse(text)
        val lines = coast.project(me)
        assertTrue(lines.size > 500)
        assertTrue(lines.all { it.size >= 4 && it.size % 2 == 0 })
        // Iberia is drawn around the centre: some point of some line lies within 300 km.
        assertTrue(lines.any { l -> (l.indices step 2).any { Math.hypot(l[it], l[it + 1]) < 300 } })
        assertEquals(emptyList<DoubleArray>(), Coastline.parse("# only a comment\nbad 1,2").project(me))
    }

    @Test fun placesTheReceivers() {
        val nodes = NodeLocations.parse("EA2CW IN83MG\nDF7GB JN49CX\nK3LR FN20")
        val spots = listOf("DF7GB", "EA2CW", "NOPOS", "K3LR").mapIndexed { i, call -> a.copy(spotter = call, snrDb = 10 + i) }
        val map = ReceiverMaps.of(SpotGrouper.group(spots).single(), nodes, null, me)!!
        assertEquals(setOf("DF7GB", "EA2CW", "K3LR"), map.dots.map { it.callsign }.toSet())
        // Everything fits: the user and every receiver are inside the circle.
        val all = map.dots + map.me
        assertTrue(all.all { Math.hypot(it.east, it.north) <= map.radiusKm })
        assertEquals(0, map.me.km)
        assertEquals(Geo.distanceKm(me, nodes["K3LR"]!!).roundToInt(), map.dots.single { it.callsign == "K3LR" }.km)
        assertEquals(emptyList<DoubleArray>(), map.coast)
        assertEquals(null, ReceiverMaps.of(SpotGrouper.group(listOf(a.copy(spotter = "NOPOS"))).single(), nodes, null, me))
    }

    @Test fun placesTheStation() {
        val nodes = NodeLocations.parse("EA2CW IN83MG")
        val group = SpotGrouper.group(listOf(a.copy(spotter = "EA2CW"))).single()
        val tokyo = LatLon(35.7, 139.7)
        val map = ReceiverMaps.of(group, nodes, null, me, tokyo)!!
        val station = map.station!!
        assertEquals(group.dx, station.callsign)
        assertEquals(Geo.distanceKm(me, tokyo).roundToInt(), station.km)
        // The map is centred between the user and the station, so it can be much tighter than around the user.
        assertTrue(map.radiusKm < Geo.distanceKm(me, tokyo))
        assertTrue((map.dots + map.me + station).all { Math.hypot(it.east, it.north) <= map.radiusKm })
        // With no receiver known, the station alone still makes a map.
        assertNotNull(ReceiverMaps.of(SpotGrouper.group(listOf(a.copy(spotter = "NOPOS"))).single(), nodes, null, me, tokyo)?.station)
    }

    @Test fun followsTheGreatCircle() {
        val a = LatLon(40.9, -4.5)
        val b = LatLon(35.7, 139.7)
        val way = GreatCircle.between(a, b)
        assertEquals(a.lat, way.first().lat, 1e-6)
        assertEquals(b.lon, way.last().lon, 1e-6)
        assertTrue(way.size > 10)
        // Every point is on the shortest way: the two parts add up to the whole distance.
        val whole = Geo.distanceKm(a, b)
        assertTrue(way.all { Math.abs(Geo.distanceKm(a, it) + Geo.distanceKm(it, b) - whole) < 1.0 })
        // To Tokyo the shortest way goes over the north, not along the parallel.
        assertTrue(way.maxOf { it.lat } > 60)
        assertEquals(listOf(a, a), GreatCircle.between(a, a))
        assertEquals(2, GreatCircle.between(LatLon(0.0, 0.0), LatLon(0.0, 180.0)).size)
    }

    @Test fun drawsTheRoutesFromTheStation() {
        val nodes = NodeLocations.parse("EA2CW IN83MG\nDF7GB JN49CX")
        val spots = listOf("DF7GB", "EA2CW").map { a.copy(spotter = it) }
        val group = SpotGrouper.group(spots).single()
        val tokyo = LatLon(35.7, 139.7)
        val map = ReceiverMaps.of(group, nodes, null, me, tokyo)!!
        assertEquals(map.dots.size, map.routes.size)
        map.routes.forEachIndexed { i, route ->
            // Each route starts at the station and ends at its receiver.
            assertEquals(map.station!!.east, route[0], 0.5)
            assertEquals(map.dots[i].north, route[route.size - 1], 0.5)
        }
        // With no station position the routes start at the user.
        val noStation = ReceiverMaps.of(group, nodes, null, me)!!
        assertEquals(noStation.me.east, noStation.routes[0][0], 0.5)
    }

    @Test fun countsTheReceiversWithoutPosition() {
        val nodes = NodeLocations.parse("EA2CW IN83MG")
        val spots = listOf("DF7GB", "EA2CW").map { a.copy(spotter = it) }
        val map = ReceiverMaps.of(SpotGrouper.group(spots).single(), nodes, null, me, LatLon(50.0, 30.0))!!
        assertEquals(1, map.dots.size)
        assertEquals(1, map.unlocated)
    }

    @Test fun readsEntityPositions() {
        val cty = CtyDatabase.parse(java.io.File("../app/src/main/assets/cty.dat").readText())
        val spain = cty.lookup("EA4ABC")!!.position!!
        // cty.dat counts longitude to the west; the entity comes out in the usual way.
        assertEquals(40.0, spain.lat, 3.0)
        assertTrue(spain.lon in -8.0..0.0)
        assertTrue(cty.lookup("JA1ABC")!!.position!!.lon > 120)
        assertEquals(LatLon(41.9, 12.43), CtyDatabase.parse("Sov Mil Order of Malta: 15: 28: EU: 41.90: -12.43: -1.0: 1A:\n    1A;").lookup("1A0KM")!!.position)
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

    @Test fun suspectsCallsignsWithTheFirstLetterLost() {
        fun heard(dx: String, vararg spotters: String) = spotters.map { a.copy(dx = dx, spotter = it) }
        fun hint(short: String, spots: List<Spot>) = SpotGrouper.group(spots).let { groups ->
            SpotGrouper.completionOf(groups.single { it.dx == short }, groups)
        }
        val long = heard("EI2HI", "W1AW", "W3LPL", "K3LR")
        assertEquals("EI2HI", hint("I2HI", heard("I2HI", "K1TTT") + long))
        // A country prefix is another operator, and very short calls match too much.
        assertEquals(null, hint("I2HI", heard("I2HI", "K1TTT") + long.map { it.copy(dx = "EA/I2HI") }))
        assertEquals(null, hint("2HI", heard("2HI", "K1TTT") + long))
        // Too many letters lost to be a copying mistake.
        assertEquals(null, hint("I2HI", heard("I2HI", "K1TTT") + long.map { it.copy(dx = "XXXI2HI") }))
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
