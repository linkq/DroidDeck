package com.droiddeck.launcher.stores.battlenet

import com.droiddeck.launcher.runtime.BattleNet
import com.droiddeck.launcher.stores.CatalogItem
import com.droiddeck.launcher.stores.InstalledStoreGame
import com.droiddeck.launcher.stores.Store
import com.droiddeck.launcher.stores.StoreGameSidecar
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
class BattleNetNativeTest {
    private val ticket = "US-0123456789abcdef0123456789abcdef-123456789"

    @Test fun theLoginRedirectGivesTheTicket() {
        assertEquals(ticket, BattleNetAuth.ticket("http://localhost:0/?ST=$ticket&accountId=1"))
        assertNull(BattleNetAuth.ticket("http://localhost:0/?ST=not-a-ticket"))
        assertNull(BattleNetAuth.ticket("https://us.battle.net/?ST=$ticket"))
        assertEquals("us", BattleNetAuth.regionOf(ticket))
        assertEquals("eu", BattleNetAuth.regionOf("EU-" + ticket.drop(3)))
    }

    @Test fun theSignInPageIsTheRegionsOwn() {
        assertEquals("https://eu.battle.net/login/en/?externalChallenge=login&app=WoW", BattleNetAuth.loginUrl("eu", "WoW"))
        assertEquals("https://account.battlenet.com.cn/login/zh/?externalChallenge=login&app=Pro", BattleNetAuth.loginUrl("cn", "Pro"))
        assertEquals("https://account.battlenet.com.cn/login/zh/?externalChallenge=login&app=D3", BattleNetAuth.loginUrl("cn", "D3CN"))
        assertEquals("https://us.battle.net/login/en/?externalChallenge=login&app=D3CN", BattleNetAuth.loginUrl("us", "D3CN"))
        assertEquals("eu", BattleNetAuth.defaultRegion(Locale.GERMANY))
        assertEquals("kr", BattleNetAuth.defaultRegion(Locale.TAIWAN))
        assertEquals("us", BattleNetAuth.defaultRegion(Locale.US))
        assertEquals("cn", BattleNetAuth.defaultRegion(Locale.CHINA))
    }

    @Test fun theAccountPageIsTheRegionsOwn() {
        assertEquals("https://account.battle.net/oauth2/authorization/account-settings", BattleNetAuth.accountPageUrl("eu"))
        assertEquals("https://account.battlenet.com.cn/oauth2/authorization/account-settings", BattleNetAuth.accountPageUrl("cn"))
        assertEquals(
            "https://account.battlenet.com.cn/login/zh/?externalChallenge=login&app=WoW",
            BattleNetBackend.loginFlow(null, "cn", "UA").startUrl,
        )
        assertEquals("https://account.battle.net/oauth2/authorization/account-settings", BattleNetBackend.loginFlow(null, "eu", "UA").startUrl)
        assertTrue(BattleNetLibrary.onAccountPage("https://account.battlenet.com.cn/overview"))
        assertTrue(BattleNetLibrary.onAccountPage("https://account.battlenet.com.cn/", root = true))
        assertFalse(BattleNetLibrary.onAccountPage("https://account.battlenet.com.cn/login/zh/"))
        assertTrue(BattleNetLibrary.onAccountPage("https://account.battle.net/overview"))
    }

    @Test fun anAccountPageUrlWithUnescapedCharactersIsStillRecognised() {
        assertTrue(BattleNetLibrary.onAccountPage("https://account.battlenet.com.cn/overview?x=a|b c"))
    }

    @Test fun aStaleShortcutDoesNotOfferAnotherGamesSidecarForRemoval() {
        val folder = java.nio.file.Files.createTempDirectory("removal-stale").toFile()
        try {
            StoreGameSidecar(Store.BATTLENET, "wow", "World of Warcraft", "Wow.exe").write(folder)
            val shortcut = com.droiddeck.launcher.frontend.Library.SteamGame(
                1, "Diablo III", null, com.droiddeck.launcher.frontend.Library.ADDED,
                gameFiles = folder, source = Store.BATTLENET.id, storeId = "diablo3",
            )
            assertNull(com.droiddeck.launcher.frontend.GameRemoval.storeGame(shortcut))
        } finally {
            folder.deleteRecursively()
        }
    }

    @Test fun aWineDpapiBlobRoundTripsOnlyForItsUserAndEntropy() {
        val blob = WineDpapi.protect(ticket.toByteArray(), BattleNetLaunch.ENTROPY, "steamuser")
        assertArrayEquals(ticket.toByteArray(), WineDpapi.unprotect(blob, BattleNetLaunch.ENTROPY, "steamuser"))
        assertNull(WineDpapi.unprotect(blob, BattleNetLaunch.ENTROPY, "root"))
        assertNull(WineDpapi.unprotect(blob, null, "steamuser"))
        assertEquals("Wine Crypt32 ok", String(blob, 4, 15))
        assertEquals(1, blob[0].toInt())
    }

    @Test fun aBlobMatchesTheOneWineDecrypts() {
        val blob = WineDpapi.protect(ticket.toByteArray(), BattleNetLaunch.ENTROPY, "steamuser", ByteArray(16) { it.toByte() })
        assertEquals(
            "0100000057696e652043727970743332206f6b000100000057696e652043727970743332206f6b0000000000020000000000036600" +
                "00a80000001000000057696e652043727970743332206f6b000000000004800000a000000010000000000102030405060708090a0b0c0d" +
                "0e0f30000000631b1adb6eb6af073cfaadf8512936ff95c41d600f5cbb7504c049523069c5c4918c559442369783a09d47bf1ba7b4e1" +
                "14000000cae97b7c7bb62d1f4e58e1516c2815dec036f243",
            BattleNetLaunch.hex(blob),
        )
    }

    @Test fun theLaunchOptionsAreTheOnesTheBattleNetAppWrites() {
        val values = BattleNetLaunch.values(ticket, "a@b.c", "USA", "enUS", "steamuser", 1797000000L)
        val rows = (0 until values.length()).map { values.getJSONArray(it) }
        assertEquals(listOf("ACCOUNT", "ACCOUNT_STATE", "ACCOUNT_TS", "CONNECTION_STRING", "GAME_ACCOUNT", "LAUNCH_64BIT", "LOCALE",
            "LOCALE_AUDIO", "REGION", "WEB_TOKEN"), rows.map { it.getString(0) })
        fun plain(name: String): String {
            val row = rows.first { it.getString(0) == name }
            assertEquals("hex", row.getString(1))
            val bytes = row.getString(2).chunked(2).map { it.toInt(16).toByte() }.toByteArray()
            return String(WineDpapi.unprotect(bytes, BattleNetLaunch.ENTROPY, "steamuser")!!)
        }
        assertEquals(ticket, plain("WEB_TOKEN"))
        assertEquals("a@b.c", plain("ACCOUNT"))
        val state = JSONObject(plain("ACCOUNT_STATE"))
        assertEquals(123456789L, state.getLong("account_id"))
        assertEquals("USA", state.getString("account_country"))
        assertEquals("US", rows.first { it.getString(0) == "REGION" }.getString(2))
        assertEquals("", rows.first { it.getString(0) == "CONNECTION_STRING" }.getString(2))
        val cn = BattleNetLaunch.values("CN-" + ticket.drop(3), "a@b.c", "CHN", "zhCN", "steamuser", 1797000000L)
        val cnRows = (0 until cn.length()).map { cn.getJSONArray(it) }
        assertEquals("CN", cnRows.first { it.getString(0) == "REGION" }.getString(2))
        assertEquals("", cnRows.first { it.getString(0) == "CONNECTION_STRING" }.getString(2))
        val app = BattleNetLaunch.appKey(values).getJSONObject(0)
        assertEquals("BNA", app.getString("code"))
        assertEquals(
            "[[\"CONNECTION_STRING_US\",\"sz\",\"us.actual.battle.net\"],[\"CONNECTION_STRING_EU\",\"sz\",\"eu.actual.battle.net\"]," +
                "[\"CONNECTION_STRING_KR\",\"sz\",\"kr.actual.battle.net\"],[\"CONNECTION_STRING_CN\",\"sz\",\"cn.actual.battlenet.com.cn\"]," +
                "[\"REGION\",\"sz\",\"US\"]]",
            app.getJSONArray("values").toString(),
        )
    }

    @Test fun theKeyIsTheHashExpandedLikeCryptDeriveKey() {
        val key = WineDpapi.key("steamuser", ByteArray(16), null)
        assertEquals(24, key.size)
        val sha = java.security.MessageDigest.getInstance("SHA-1")
        sha.update("steamuser".toByteArray() + 0)
        sha.update("I'm hunting wabbits".toByteArray())
        sha.update(ByteArray(16))
        val hash = sha.digest()
        val pad = ByteArray(64) { 0x36 }.also { p -> hash.forEachIndexed { i, b -> p[i] = (p[i].toInt() xor b.toInt()).toByte() } }
        assertArrayEquals(java.security.MessageDigest.getInstance("SHA-1").digest(pad), key.copyOf(20))
    }

    @Test fun launchesFollowTheProductConfiguration() {
        val sc2 = BattleNetDownload.launchOf(
            BattleNet.title("s2")!!,
            JSONObject().put("exe", "Support64/SC2Switcher_x64.exe").put("sso", "-sso=1").put("args", JSONArray().put("-launch")),
        )
        assertEquals("Support64/SC2Switcher_x64.exe", sc2.exe)
        assertEquals("", sc2.workdir)
        assertEquals(listOf("-sso=1", "-launch", "-uid", "s2"), sc2.args)
        val wow = BattleNetDownload.launchOf(BattleNet.title("wow")!!, JSONObject().put("exe", "Wow.exe").put("subfolder", "_retail_"))
        assertEquals("_retail_/Wow.exe", wow.exe)
        assertEquals("_retail_", wow.workdir)
        assertEquals(listOf("-launcherlogin", "-uid", "wow"), wow.args)
        val d4 = BattleNetDownload.launchOf(
            BattleNet.title("fenris")!!,
            JSONObject().put("exe", "Diablo IV.exe").put("args", JSONArray().put("-nostreamline").put("-sso").put("-launch")),
        )
        assertEquals(listOf("-nostreamline", "-sso", "-launch", "-uid", "fenris"), d4.args)
        assertEquals(listOf("-launcherlogin", "-uid", "wowf"), BattleNetDownload.launchOf(BattleNet.title("wow_forever")!!, JSONObject()).args)
        val sc = BattleNetDownload.launchOf(BattleNet.title("s1")!!,
            JSONObject().put("exe", "x86_64/StarCraft.exe").put("exe32", "x86/StarCraft.exe").put("args", JSONArray().put("-launch")))
        assertEquals("x86/StarCraft.exe", sc.exe)
        assertEquals(listOf("-launch", "-uid", "s1"), sc.args)
    }

    private val context get() = org.robolectric.RuntimeEnvironment.getApplication()

    private fun launchRequest(id: String, region: String, requested: String = region, prefix: String = BattleNet.APP_ID.toString()): JSONObject {
        val title = BattleNet.title(id)!!
        val folder = java.io.File(com.droiddeck.launcher.runtime.LinuxRuntime.rootDir(context), "root/Games/Battle.net/$id").apply { mkdirs() }
        StoreGameSidecar(
            Store.BATTLENET, title.uid, title.name, "Game.exe",
            extra = mapOf(BattleNetDownload.REGION to region, BattleNetDownload.LOCALE to "zhCN"),
        ).write(folder)
        return JSONObject().put("id", id).put("region", requested).put("user", "steamuser")
            .put("folder", "/root/Games/Battle.net/$id").put("prefix", prefix)
    }

    @Test fun aLaunchAcceptsTheGamesOwnSteamPrefix() {
        assertTrue(BattleNetAuth.save(context, ticket, "S2"))
        val request = launchRequest("s2", "us")
        val folder = java.io.File(com.droiddeck.launcher.runtime.LinuxRuntime.rootDir(context), "root/Games/Battle.net/s2")
        com.droiddeck.launcher.session.SessionPrefs.addedGameAppId(context, folder.absolutePath, 2319320915L)
        request.put("prefix", "2319320915")
        assertTrue(BattleNetLaunch.prepare(context, request).optBoolean("ok"))
    }

    @Test fun anUpdatingInstallationStillGetsItsLaunchOptions() {
        assertTrue(BattleNetAuth.save(context, ticket, "S2"))
        val request = launchRequest("s2", "us")
        val folder = java.io.File(com.droiddeck.launcher.runtime.LinuxRuntime.rootDir(context), "root/Games/Battle.net/s2")
        StoreGameSidecar.read(folder)!!.copy(state = StoreGameSidecar.STATE_UPDATING).write(folder)
        assertTrue(BattleNetLaunch.prepare(context, request).optBoolean("ok"))
        StoreGameSidecar.read(folder)!!.copy(state = StoreGameSidecar.STATE_INSTALLING).write(folder)
        assertEquals("no-installation", BattleNetLaunch.prepare(context, request).getString("reason"))
    }

    @Test fun aSignInOlderThanOneAlreadyKeptIsRefused() {
        val base = System.nanoTime()
        assertTrue(BattleNetAuth.save(context, ticket, "WoW", claim = base + 2))
        val other = "US-fedcba9876543210fedcba9876543210-123456789"
        assertEquals(false, BattleNetAuth.save(context, other, "WoW", claim = base + 1))
        assertEquals(ticket, BattleNetAuth.account(context)!!.tickets["us:WoW"]!!.first)
    }

    @Test fun ticketsAreKeptPerRegionAndCode() {
        val suffix = ticket.substringAfterLast('-')
        val cn = "CN-fedcba9876543210fedcba9876543210-$suffix"
        assertTrue(BattleNetAuth.save(context, ticket, "S2"))
        assertTrue(BattleNetAuth.save(context, cn, "S2"))
        val account = BattleNetAuth.account(context)!!
        assertEquals(ticket, BattleNetAuth.ticket(account, "us", "S2")!!.first)
        assertEquals(cn, BattleNetAuth.ticket(account, "cn", "S2")!!.first)
        assertNull(BattleNetAuth.ticket(account, "eu", "S2"))
    }

    @Test fun ticketsAlsoKeepThePlainCodeKeyAnOlderLauncherReads() {
        val other = "US-fedcba9876543210fedcba9876543210-123456789"
        assertTrue(BattleNetAuth.save(context, ticket, "WoW"))
        assertTrue(BattleNetAuth.save(context, other, "S1"))
        val raw = com.droiddeck.launcher.stores.StoreAccounts.read(context, Store.BATTLENET)!!.getJSONObject("tickets")
        assertEquals(ticket, raw.getJSONObject("WoW").getString("st"))
        assertEquals(other, raw.getJSONObject("S1").getString("st"))
        assertEquals(ticket, raw.getJSONObject("us:WoW").getString("st"))
    }

    @Test fun theNewerPlainTicketAliasWinsOverAStaleRegionalTicket() {
        assertTrue(BattleNetAuth.save(context, ticket, "S2"))
        val raw = com.droiddeck.launcher.stores.StoreAccounts.read(context, Store.BATTLENET)!!
        val tickets = raw.getJSONObject("tickets")
        val newer = "US-fedcba9876543210fedcba9876543210-123456789"
        tickets.put("S2", JSONObject().put("st", newer).put("at", tickets.getJSONObject("S2").getLong("at") + 1000))
        com.droiddeck.launcher.stores.StoreAccounts.write(context, Store.BATTLENET, raw)
        val account = BattleNetAuth.account(context)!!
        assertEquals(newer, BattleNetAuth.ticket(account, "us", "S2")!!.first)
    }

    @Test fun savingATicketMigratesALegacyPlainTicketBeforeReplacingTheAlias() {
        assertTrue(BattleNetAuth.save(context, ticket, "S2"))
        val raw = com.droiddeck.launcher.stores.StoreAccounts.read(context, Store.BATTLENET)!!
        raw.getJSONObject("tickets").remove("us:S2")
        com.droiddeck.launcher.stores.StoreAccounts.write(context, Store.BATTLENET, raw)
        val cn = "CN-fedcba9876543210fedcba9876543210-123456789"
        assertTrue(BattleNetAuth.save(context, cn, "S2"))
        val account = BattleNetAuth.account(context)!!
        assertEquals(ticket, BattleNetAuth.ticket(account, "us", "S2")!!.first)
        assertEquals(cn, BattleNetAuth.ticket(account, "cn", "S2")!!.first)
    }

    @Test fun aGameNeedsATicketFromItsOwnRegion() {
        val suffix = ticket.substringAfterLast('-')
        val cn = "CN-fedcba9876543210fedcba9876543210-$suffix"
        assertTrue(BattleNetAuth.save(context, ticket, "S2"))
        val folder = java.nio.file.Files.createTempDirectory("s2").toFile()
        try {
            fun game(region: String) = InstalledStoreGame(
                StoreGameSidecar(
                    Store.BATTLENET, "s2", "StarCraft II", "SC2.exe",
                    extra = mapOf(BattleNetDownload.PRODUCT to "s2c", BattleNetDownload.REGION to region),
                ),
                folder,
            )
            assertTrue(BattleNetBackend.needsTicket(context, game("cn")))
            assertFalse(BattleNetBackend.needsTicket(context, game("us")))
            assertTrue(BattleNetAuth.save(context, cn, "S2"))
            assertFalse(BattleNetBackend.needsTicket(context, game("cn")))
            assertFalse(BattleNetBackend.needsTicket(context, game("us")))
        } finally {
            folder.deleteRecursively()
        }
    }

    @Test fun launchOptionsTakeATicketFromTheRequestedRegion() {
        val suffix = ticket.substringAfterLast('-')
        val cn = "CN-fedcba9876543210fedcba9876543210-$suffix"
        assertTrue(BattleNetAuth.save(context, ticket, "S2"))
        assertTrue(BattleNetAuth.save(context, cn, "WoW"))
        val answer = BattleNetLaunch.prepare(context, launchRequest("s2", "cn"))
        assertTrue(answer.optBoolean("ok"))
        val values = answer.getJSONArray("values")
        val rows = (0 until values.length()).map { values.getJSONArray(it) }
        val token = rows.first { it.getString(0) == "WEB_TOKEN" }
        val decoded = String(WineDpapi.unprotect(token.getString(2).chunked(2).map { it.toInt(16).toByte() }.toByteArray(), BattleNetLaunch.ENTROPY, "steamuser")!!)
        assertEquals(cn, decoded)
        assertEquals("CN", rows.first { it.getString(0) == "REGION" }.getString(2))
    }

    @Test fun aLaunchIsRefusedForAnotherPrefixRegionOrMissingInstall() {
        assertTrue(BattleNetAuth.save(context, ticket, "S2"))
        assertEquals("no-installation", BattleNetLaunch.prepare(context, launchRequest("s2", "us", prefix = "1")).getString("reason"))
        assertEquals("region-mismatch", BattleNetLaunch.prepare(context, launchRequest("s2", "us", requested = "cn")).getString("reason"))
        assertEquals("no-installation", BattleNetLaunch.prepare(context, JSONObject().put("id", "s2").put("user", "steamuser")).getString("reason"))
        val folder = java.io.File(com.droiddeck.launcher.runtime.LinuxRuntime.rootDir(context), "root/Games/Battle.net/s2")
        StoreGameSidecar(Store.BATTLENET, "s2", "StarCraft II", "SC2.exe").write(folder)
        val request = JSONObject().put("id", "s2").put("user", "steamuser").put("region", "us")
            .put("folder", "/root/Games/Battle.net/s2").put("prefix", BattleNet.APP_ID.toString())
        assertEquals("no-region", BattleNetLaunch.prepare(context, request).getString("reason"))
        folder.deleteRecursively()
        assertEquals("no-installation", BattleNetLaunch.prepare(context, request).getString("reason"))
    }

    @Test fun theLaunchTicketComesFromTheRequestedRegion() {
        val us = "US-aa-1" to 5L
        val cn = "CN-cc-1" to 9L
        val account = BattleNetAuth.Account("cn", "1", "A#1", mapOf("us:S2" to us, "cn:WoW" to cn))
        assertEquals("US-aa-1", BattleNetAuth.launchTicket(account, "S2", "us"))
        assertEquals("CN-cc-1", BattleNetAuth.launchTicket(account, "S2", "cn"))
        assertNull(BattleNetAuth.launchTicket(account, "S2", "kr"))
    }

    @Test fun accountPageReadsAreBoundToTheSavedAccount() {
        assertTrue(BattleNetLibrary.webAccountMatches("123456789", "123456789"))
        assertTrue(BattleNetLibrary.webAccountMatches("00123", "123"))
        assertFalse(BattleNetLibrary.webAccountMatches("123456789", "987654321"))
        assertFalse(BattleNetLibrary.webAccountMatches("", "123"))
        assertFalse(BattleNetLibrary.webAccountMatches("123", null))
        assertFalse(BattleNetLibrary.webAccountMatches(null, "123"))
    }

    @Test fun aProfileReadForAnEarlierAccountIsNotKeptForTheNext() {
        val base = System.nanoTime()
        BattleNetAuth.save(context, ticket, "WoW", battleTag = "First#1", claim = base + 1)
        val readUnder = BattleNetAuth.generation
        BattleNetAuth.save(context, "US-fedcba9876543210fedcba9876543210-987654321", "WoW", battleTag = "Second#2", claim = base + 2)
        BattleNetAuth.rememberProfile(context, readUnder, "First#1", "first@example.com", "USA")
        val account = BattleNetAuth.account(context)!!
        assertEquals("Second#2", account.battleTag)
        assertEquals("", account.email)
    }

    @Test fun theLaunchTicketComesFromTheSnapshotItIsGiven() {
        val account = BattleNetAuth.Account("us", "1", "A#1", mapOf("WoW" to ("US-aa-1" to 5L), "S1" to ("US-bb-1" to 9L)))
        assertEquals("US-aa-1", BattleNetAuth.launchTicket(account, "WoW"))
        assertEquals("US-bb-1", BattleNetAuth.launchTicket(account, "D3"))
    }

    @Test fun theLoginEndsOnlyOnTheDocumentedEndpoint() {
        assertEquals(true, BattleNetAuth.isRedirect("http://localhost:0/?ST=$ticket"))
        assertEquals(false, BattleNetAuth.isRedirect("http://localhost:8080/?ST=$ticket"))
        assertEquals(false, BattleNetAuth.isRedirect("http://localhost.example.com:0/?ST=$ticket"))
        assertEquals(false, BattleNetAuth.isRedirect("https://localhost:0/?ST=$ticket"))
        assertNull(BattleNetAuth.ticket("http://localhost:8080/?ST=$ticket"))
    }

    @Test fun anOwnedClassicEntitlementIsMatchedToAClassicTitle() {
        val codes = BattleNetLibrary.titles("""{"classicGames":[{"localizedGameName":"World of Warcraft Classic"}]}""").map { it.code }
        assertEquals(listOf("WoWC"), codes)
    }

    @Test fun aRootWhoseBuildInfoCannotBeReadIsNotTakenForASingleProduct() {
        val dir = java.nio.file.Files.createTempDirectory("wow").toFile()
        assertEquals(false, BattleNetInstall.sharedRoot(dir))
        java.io.File(dir, ".build.info").writeText("")
        assertTrue(BattleNetInstall.sharedRoot(dir))
        java.io.File(dir, ".build.info").writeText("Branch!STRING:0|Active!DEC:1\nus|1\n")
        assertTrue(BattleNetInstall.sharedRoot(dir))
        java.io.File(dir, ".build.info").writeText("Branch!STRING:0|Product!STRING:0\nus|\n")
        assertTrue(BattleNetInstall.sharedRoot(dir))
        java.io.File(dir, ".build.info").writeText("Branch!STRING:0|Product!STRING:0\nus|wow\nus|\n")
        assertTrue(BattleNetInstall.sharedRoot(dir))
        java.io.File(dir, ".build.info").writeText("Branch!STRING:0|Product!STRING:0\nus|wow\neu|wow\n")
        assertEquals(false, BattleNetInstall.sharedRoot(dir))
        dir.deleteRecursively()
    }

    @Test fun anUpdateNamedByTheRequestNeedsTheInstalledBranchEvenWithoutABuildInfo() {
        val dir = java.nio.file.Files.createTempDirectory("upd").toFile()
        val fresh = CatalogItem(Store.BATTLENET, "wow", "World of Warcraft", null)
        assertEquals(false, BattleNetDownload.needsInstalledBranch(fresh, dir, false))
        val update = BattleNetInstall.updateItem(InstalledStoreGame(StoreGameSidecar(Store.BATTLENET, "wow", "World of Warcraft", "Wow.exe"), dir), "wow_enus")
        assertTrue(BattleNetDownload.needsInstalledBranch(update, dir, false))
        assertTrue(BattleNetDownload.needsInstalledBranch(fresh, dir, true))
        java.io.File(dir, ".build.info").writeText("x")
        assertTrue(BattleNetDownload.needsInstalledBranch(fresh, dir, false))
        dir.deleteRecursively()
    }

    @Test fun anUpdateQueuedAgainstOurRecordStaysAnEngineUpdate() {
        val dir = java.nio.file.Files.createTempDirectory("eng").toFile()
        val agent = StoreGameSidecar(Store.BATTLENET, "wow", "World of Warcraft", "")
        assertEquals(false, BattleNetInstall.isEngineUpdate(BattleNetInstall.updateItem(InstalledStoreGame(agent, dir), "wow_enus")))
        val ours = agent.copy(exe = "Wow.exe", extra = mapOf(BattleNetDownload.PRODUCT to "wow"))
        // The marker comes from the entry the update started from, not from what the folder holds when it is queued.
        assertTrue(BattleNetInstall.isEngineUpdate(BattleNetInstall.updateItem(InstalledStoreGame(ours, dir), "wow_enus")))
        dir.deleteRecursively()
    }

    @Test fun anotherGamesRecordIsNotSwitchedToUpdating() {
        val dir = java.nio.file.Files.createTempDirectory("rec").toFile()
        StoreGameSidecar(Store.BATTLENET, "wow", "World of Warcraft", "Wow.exe").write(dir)
        assertEquals(false, com.droiddeck.launcher.stores.StoreInstalls.markUpdatingChecked(dir) { it.id == "s2" })
        assertTrue(StoreGameSidecar.read(dir)!!.isInstalled)
        assertTrue(com.droiddeck.launcher.stores.StoreInstalls.markUpdatingChecked(dir) { it.id == "wow" })
        assertEquals(StoreGameSidecar.STATE_UPDATING, StoreGameSidecar.read(dir)!!.state)
        dir.deleteRecursively()
    }

    @Test fun theInstalledLanguageIsReadFromTheActiveRowsTags() {
        val table = "Branch!STRING:0|Active!DEC:1|Tags!STRING:0\neu|0|Windows x86_64 EU? enUS speech?\neu|1|Windows x86_64 EU? deDE speech?:Windows x86_64 EU? deDE text?\n"
        assertEquals("deDE", BattleNetInstall.localeOf(table))
        assertNull(BattleNetInstall.localeOf("Branch!STRING:0|Active!DEC:1\neu|1\n"))
    }

    @Test fun aWowForeverEntitlementIsNotAlsoRetail() {
        val codes = BattleNetLibrary.titles(listOf("World of Warcraft: Forever")).map { it.code }
        assertEquals(listOf("WoWF"), codes)
    }

    @Test fun theInstalledBranchIsReadWithoutAValidBuildKey() {
        assertEquals("eu", BattleNetInstall.branchOf("Branch!STRING:0|Active!DEC:1|Build Key!HEX:16\neu|1|nothex\n"))
        assertNull(BattleNetInstall.branchOf("Active!DEC:1\n1\n"))
    }

    @Test fun anInstallOfARootWithTwoProductsStaysWithTheAgent() {
        val dir = java.nio.file.Files.createTempDirectory("wow").toFile()
        java.io.File(dir, ".build.info").writeText("Branch!STRING:0|Active!DEC:1|Build Key!HEX:16|Product!STRING:0\nus|1|a|wow\nus|1|b|wow_classic\n")
        assertTrue(BattleNetInstall.sharedRoot(dir))
        java.io.File(dir, ".build.info").writeText("Branch!STRING:0|Active!DEC:1|Build Key!HEX:16|Product!STRING:0\nus|1|a|hsb\n")
        assertEquals(false, BattleNetInstall.sharedRoot(dir))
        dir.deleteRecursively()
    }

    @Test fun accountPagesAreMatchedToInstallableTitles() {
        val body = """{"gameAccounts":[{"localizedGameName":"StarCraft II","gameAccountStatus":"Good"},{"localizedGameName":"Overwatch®"},
            {"localizedGameName":"World of Warcraft®"}],"classicGames":[{"localizedGameName":"Diablo III"}]}"""
        val codes = BattleNetLibrary.titles(body).map { it.code }.toSet()
        assertTrue("S2" in codes)
        assertTrue("Pro" in codes)
        assertTrue("WoW" in codes)
        assertTrue("D3" in codes)
        assertTrue("S1" !in codes)
    }

    @Test fun chineseAccountNamesAreMatchedToTheirStoreTitles() {
        val body = """{"gameAccounts":[{"localizedGameName":"魔兽世界®"},{"localizedGameName":"守望先锋"},
            {"localizedGameName":"暗黑破坏神® III"},{"localizedGameName":"星际争霸II"},{"localizedGameName":"炉石传说"},
            {"localizedGameName":"暗黑破坏神：不朽"}],"classicGames":[{"localizedGameName":"魔兽世界：经典怀旧服"}]}"""
        val titles = BattleNetLibrary.titles(body)
        val codes = titles.map { it.code }.toSet()
        assertTrue("WoW" in codes)
        assertTrue("WoWC" in codes)
        assertTrue("Pro" in codes)
        assertTrue("D3" in codes)
        assertTrue("S2" in codes)
        assertTrue("WTCG" in codes)
        assertTrue("ANBS" in codes)
        assertEquals("d3", titles.first { it.code == "D3" }.product)
    }

    @Test fun chineseClassicNamesAllMatchTheClassicTitle() {
        for (name in listOf(
            "魔兽世界：经典怀旧服", "魔獸世界：經典懷舊服", "魔兽世界（经典怀旧服）",
            "魔兽世界：经典旧世", "魔獸世界：經典舊世", "魔兽世界：周年纪念版", "魔獸世界：週年紀念版",
        )) {
            assertEquals(name, listOf("WoWC"), BattleNetLibrary.titles("""{"classicGames":[{"localizedGameName":"${name}"}]}""").map { it.code })
        }
    }

    @Test fun aChinaGameSignsInWithTheRegionOfItsOwnCode() {
        assertTrue(BattleNetAuth.save(context, ticket, "WoW"))
        assertEquals("us", BattleNetAuth.account(context)!!.region)
        val folder = java.nio.file.Files.createTempDirectory("d3").toFile()
        try {
            val game = InstalledStoreGame(
                StoreGameSidecar(
                    Store.BATTLENET, "diablo3", "Diablo III", "Diablo III64.exe",
                    extra = mapOf(BattleNetDownload.REGION to "cn"),
                ),
                folder,
            )
            BattleNetBackend.signInFor(context, game)
            val intent = org.robolectric.Shadows.shadowOf(context).nextStartedActivity
            assertEquals("D3CN", intent.getStringExtra(com.droiddeck.launcher.stores.StoreLoginActivity.EXTRA_BNET_CODE))
            assertEquals("cn", intent.getStringExtra(com.droiddeck.launcher.stores.StoreLoginActivity.EXTRA_BNET_REGION))
        } finally {
            folder.deleteRecursively()
        }
    }

    @Test fun theChinaSignInRegionIsKeptAndPersistedFromTheTicket() {
        BattleNetAuth.setSignInRegion(context, "eu")
        assertEquals("eu", BattleNetAuth.signInRegion(context))
        BattleNetAuth.setSignInRegion(context, "xx")
        assertEquals("eu", BattleNetAuth.signInRegion(context))
        BattleNetAuth.save(context, "CN-0123456789abcdef0123456789abcdef-123456789", "WoW")
        assertEquals("cn", BattleNetAuth.signInRegion(context))
    }

    @Test fun theChinaTicketSessionClearsCookiesOnItsOwnDomain() {
        val lines = com.droiddeck.launcher.stores.WebCookies.expired(
            "SID=abc; OTHER=def", BattleNetAuth.ticketCookieDomain("cn"), listOf("/"), BattleNetAuth.host("cn"),
        )
        assertTrue(lines.any { it.contains("Domain=.battlenet.com.cn") })
        assertTrue(lines.any { it.contains("Domain=account.battlenet.com.cn") })
        assertEquals("us.battle.net", BattleNetAuth.ticketCookieDomain("us"))
    }

    @Test fun chinaLaunchesUseTheChinaUidAndCode() {
        assertEquals("d3cn", BattleNetDownload.launchUid(BattleNet.title("diablo3")!!, "cn"))
        assertEquals("osic", BattleNetDownload.launchUid(BattleNet.title("osi")!!, "cn"))
        assertEquals("s2_cn", BattleNetDownload.launchUid(BattleNet.title("s2")!!, "cn"))
        assertEquals("anbs_cn", BattleNetDownload.launchUid(BattleNet.title("anbs")!!, "cn"))
        assertEquals("diablo3", BattleNetDownload.launchUid(BattleNet.title("diablo3")!!, "us"))
        val d3 = BattleNetDownload.launchOf(BattleNet.title("diablo3")!!, JSONObject().put("exe", "Diablo III.exe"), "cn")
        assertEquals(listOf("-uid", "d3cn"), d3.args)
    }

    @Test fun chinaDiabloLaunchOptionsGoUnderTheKeyTheGameReads() {
        val ticket = "CN-0123456789abcdef0123456789abcdef-987654321"
        assertTrue(BattleNetAuth.save(context, ticket, "D3CN"))
        val answer = BattleNetLaunch.prepare(context, launchRequest("diablo3", "cn"))
        assertTrue(answer.optBoolean("ok"))
        assertEquals("D3", answer.getString("code"))
        val values = answer.getJSONArray("values")
        val rows = (0 until values.length()).map { values.getJSONArray(it) }
        assertEquals("zhCN", rows.first { it.getString(0) == "LOCALE" }.getString(2))
        assertEquals("zhCN", rows.first { it.getString(0) == "LOCALE_AUDIO" }.getString(2))
        assertEquals("CN", rows.first { it.getString(0) == "REGION" }.getString(2))
        assertEquals("", rows.first { it.getString(0) == "CONNECTION_STRING" }.getString(2))
        val app = answer.getJSONArray("keys").getJSONObject(0)
        assertEquals("BNA", app.getString("code"))
        assertTrue(app.getJSONArray("values").toString().contains("[\"CONNECTION_STRING_CN\",\"sz\",\"cn.actual.battlenet.com.cn\"]"))
        val state = rows.first { it.getString(0) == "ACCOUNT_STATE" }
        val decoded = String(WineDpapi.unprotect(state.getString(2).chunked(2).map { it.toInt(16).toByte() }.toByteArray(), BattleNetLaunch.ENTROPY, "steamuser")!!)
        assertEquals("CHN", JSONObject(decoded).getString("account_country"))
    }
}
