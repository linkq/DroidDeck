package com.droiddeck.launcher.stores.battlenet

import com.droiddeck.launcher.runtime.BattleNet
import com.droiddeck.launcher.stores.CatalogItem
import com.droiddeck.launcher.stores.InstalledStoreGame
import com.droiddeck.launcher.stores.Store
import com.droiddeck.launcher.stores.StoreGameSidecar
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.io.File
import java.nio.file.Files
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class BattleNetInstallTest {
    private val buildInfo = """
        Branch!STRING:0|Active!DEC:1|Build Key!HEX:16|CDN Key!HEX:16|Install Key!HEX:16|IM Size!DEC:4|Version!STRING:0|Product!STRING:0
        eu|0|11111111111111111111111111111111|db0583272ed15286569b5f24ce516876|||16.1.1.1|gryphon
        us|1|e474008a3535d8ea978949a90d9873e6|db0583272ed15286569b5f24ce516876|||16.1.2.119725|gryphon
    """.trimIndent()

    private val versions = """
        Region!STRING:0|BuildConfig!HEX:16|CDNConfig!HEX:16|KeyRing!HEX:16|BuildId!DEC:4|VersionsName!String:0|ProductConfig!HEX:16
        ## seqn = 4048130
        us|f00d008a3535d8ea978949a90d9873e6|db0583272ed15286569b5f24ce516876||119800|16.1.3.119800|f6a454799d25791e5a37a7547d75ce49
        eu|e474008a3535d8ea978949a90d9873e6|db0583272ed15286569b5f24ce516876||119725|16.1.2.119725|f6a454799d25791e5a37a7547d75ce49
    """.trimIndent()

    @Test fun theActiveRowGivesTheRegionAndBuildOnDisk() {
        assertEquals("us" to "e474008a3535d8ea978949a90d9873e6", BattleNetInstall.buildKey(buildInfo))
        assertNull(BattleNetInstall.buildKey("Branch!STRING:0|Active!DEC:1\n"))
        assertNull(BattleNetInstall.buildKey("Branch!STRING:0|Active!DEC:1|Build Key!HEX:16\nus|1|not-a-key\n"))
    }

    @Test fun theLiveBuildIsReadForTheSameRegion() {
        assertEquals("f00d008a3535d8ea978949a90d9873e6", BattleNetInstall.latestBuild(versions, "us"))
        assertEquals("e474008a3535d8ea978949a90d9873e6", BattleNetInstall.latestBuild(versions, "eu"))
        assertNull(BattleNetInstall.latestBuild(versions, "kr"))
        assertNull(BattleNetInstall.latestBuild("", "us"))
    }

    @Test fun theVersionServiceIsBlizzardsChineseOneForChina() {
        assertEquals("https://us.version.battle.net/v2/products/wow/versions", BattleNetInstall.versionsUrl("us", "wow"))
        assertEquals("https://cn.version.battlenet.com.cn/v2/products/d3cn/versions", BattleNetInstall.versionsUrl("cn", "d3cn"))
    }

    @Test fun theDeviceLanguagePicksABlizzardLocale() {
        assertEquals("enUS", BattleNetInstall.locale(Locale.US))
        assertEquals("enGB", BattleNetInstall.locale(Locale.UK))
        assertEquals("enUS", BattleNetInstall.locale(Locale("en", "AU")))
        assertEquals("deDE", BattleNetInstall.locale(Locale.GERMANY))
        assertEquals("ptBR", BattleNetInstall.locale(Locale("pt", "BR")))
        assertEquals("ptPT", BattleNetInstall.locale(Locale("pt", "PT")))
        assertEquals("zhTW", BattleNetInstall.locale(Locale.forLanguageTag("zh-Hant-HK")))
        assertEquals("zhCN", BattleNetInstall.locale(Locale.SIMPLIFIED_CHINESE))
        assertEquals("enUS", BattleNetInstall.locale(Locale("nl", "NL")))
    }

    @Test fun theCountryIsSentInBothForms() {
        assertEquals("DEU" to "DE", BattleNetInstall.country(Locale.GERMANY))
        assertEquals("USA" to "US", BattleNetInstall.country(Locale("en")))
    }

    @Test fun theInstallUsesTheAccountRegionNotTheDeviceCountry() {
        assertEquals("CHN" to "US", BattleNetInstall.installLocale("us", Locale.CHINA))
        assertEquals("CHN" to "CN", BattleNetInstall.installLocale("cn", Locale.US))
        assertEquals("USA" to "EU", BattleNetInstall.installLocale("eu", Locale.US))
    }

    @Test fun everyStoreTitleWithAProductInstallsHeadless() {
        val products = BattleNet.TITLES.mapNotNull { it.product }
        assertTrue(products.all { Regex("[a-z0-9_]{1,32}").matches(it) })
        assertTrue(BattleNetInstall.headless(CatalogItem(Store.BATTLENET, "gryphon", "Warcraft Rumble", null)))
        assertEquals("hsb", BattleNetInstall.product("hs_beta"))
        assertEquals("d3", BattleNetInstall.product("diablo3_enus"))
        assertEquals("d3cn", BattleNetInstall.product("d3cn"))
        assertEquals("osic", BattleNetInstall.product("osic"))
        assertEquals("s2c", BattleNetInstall.product("s2_cn"))
        assertEquals("anbs", BattleNetInstall.product("anbs_cn"))
        assertEquals("d3cn", BattleNetInstall.product("diablo3", "cn"))
        assertEquals("osic", BattleNetInstall.product("osi", "cn"))
        assertEquals("s2c", BattleNetInstall.product("s2", "cn"))
        assertEquals("anbs", BattleNetInstall.product("anbs", "cn"))
        assertEquals("d3", BattleNetInstall.product("diablo3", "us"))
        assertTrue(BattleNetInstall.headless(CatalogItem(Store.BATTLENET, "d3cn", "Diablo III", null)))
        assertFalse(BattleNetInstall.headless(CatalogItem(Store.EPIC, "gryphon", "Warcraft Rumble", null)))
    }

    @Test fun foreverUsesTheDesktopClientsInstallUid() {
        val item = CatalogItem(Store.BATTLENET, "wow_forever", "World of Warcraft: Forever", null)
        assertEquals("wowf", BattleNetInstall.agentInstallUid(item))
        assertEquals("wow_forever", BattleNet.title("wowf")?.uid)
        assertEquals("wow_forever", BattleNetInstall.agentInstallUid(
            item.copy(extra = mapOf(BattleNetInstall.INSTALL_UID to "wow_forever")),
        ))
        assertEquals("hs_beta", BattleNetInstall.agentInstallUid(
            CatalogItem(Store.BATTLENET, "hs_beta", "Hearthstone", null),
        ))
    }

    @Test fun aCheckThatCouldNotRunIsTriedAgainNextTime() {
        val folder = Files.createTempDirectory("bnet").toFile()
        try {
            BattleNetInstall.check("gryphon", folder, false)
            BattleNetInstall.checks.submit {}.get()
            assertFalse(synchronized(BattleNetInstall.checkedAt) {
                BattleNetInstall.updateKey("gryphon", folder) in BattleNetInstall.checkedAt
            })
        } finally {
            folder.deleteRecursively()
        }
    }

    @Test fun aFailedVersionCheckKeepsAKnownUpdateAndTriesAgain() {
        val folder = Files.createTempDirectory("bnet").toFile()
        val key = BattleNetInstall.updateKey("gryphon", folder)
        try {
            File(folder, BattleNetInstall.BUILD_INFO).writeText(buildInfo)
            BattleNetInstall.updates[key] = true
            BattleNetInstall.check("gryphon", folder, true) { throw java.io.IOException("offline") }
            BattleNetInstall.checks.submit {}.get()
            ShadowLooper.idleMainLooper()
            assertEquals(true, BattleNetInstall.updates[key])
            assertFalse(synchronized(BattleNetInstall.checkedAt) { key in BattleNetInstall.checkedAt })
        } finally {
            BattleNetInstall.updates.remove(key)
            synchronized(BattleNetInstall.checkedAt) { BattleNetInstall.checkedAt.remove(key) }
            folder.deleteRecursively()
        }
    }

    @Test fun anUpToDateVersionCheckClearsAKnownUpdate() {
        val folder = Files.createTempDirectory("bnet").toFile()
        val key = BattleNetInstall.updateKey("gryphon", folder)
        try {
            File(folder, BattleNetInstall.BUILD_INFO).writeText(buildInfo)
            BattleNetInstall.updates[key] = true
            BattleNetInstall.check("gryphon", folder, true) { versions.replace("f00d008a3535d8ea978949a90d9873e6", "e474008a3535d8ea978949a90d9873e6") }
            BattleNetInstall.checks.submit {}.get()
            ShadowLooper.idleMainLooper()
            assertNull(BattleNetInstall.updates[key])
            assertTrue(synchronized(BattleNetInstall.checkedAt) { key in BattleNetInstall.checkedAt })
        } finally {
            BattleNetInstall.updates.remove(key)
            synchronized(BattleNetInstall.checkedAt) { BattleNetInstall.checkedAt.remove(key) }
            folder.deleteRecursively()
        }
    }

    @Test fun aLocalBuildChangeDuringACheckRechecksTheNewBuild() {
        val folder = Files.createTempDirectory("bnet").toFile()
        val key = BattleNetInstall.updateKey("gryphon", folder)
        try {
            val file = File(folder, BattleNetInstall.BUILD_INFO)
            file.writeText(buildInfo)
            BattleNetInstall.updates[key] = true
            var fetches = 0
            BattleNetInstall.check("gryphon", folder, true) {
                fetches++
                file.writeText(buildInfo.replace("e474008a3535d8ea978949a90d9873e6", "a".repeat(32)))
                versions
            }
            BattleNetInstall.checks.submit {}.get()
            ShadowLooper.idleMainLooper()
            assertEquals(2, fetches)
            assertEquals(true, BattleNetInstall.updates[key])
            assertTrue(synchronized(BattleNetInstall.checkedAt) { key in BattleNetInstall.checkedAt })
        } finally {
            BattleNetInstall.updates.remove(key)
            synchronized(BattleNetInstall.checkedAt) { BattleNetInstall.checkedAt.remove(key) }
            folder.deleteRecursively()
        }
    }

    @Test fun aBuildThatKeepsChangingIsNotCheckedForever() {
        val folder = Files.createTempDirectory("bnet").toFile()
        val key = BattleNetInstall.updateKey("gryphon", folder)
        try {
            val file = File(folder, BattleNetInstall.BUILD_INFO)
            file.writeText(buildInfo)
            BattleNetInstall.updates[key] = true
            var fetches = 0
            BattleNetInstall.check("gryphon", folder, true) {
                fetches++
                file.writeText(buildInfo.replace("e474008a3535d8ea978949a90d9873e6", (if (fetches == 1) "a" else "b").repeat(32)))
                versions
            }
            BattleNetInstall.checks.submit {}.get()
            ShadowLooper.idleMainLooper()
            assertEquals(2, fetches)
            assertNull(BattleNetInstall.updates[key])
            assertFalse(synchronized(BattleNetInstall.checkedAt) { key in BattleNetInstall.checkedAt })
        } finally {
            BattleNetInstall.updates.remove(key)
            synchronized(BattleNetInstall.checkedAt) { BattleNetInstall.checkedAt.remove(key) }
            folder.deleteRecursively()
        }
    }

    @Test fun updateStateIsSeparateForEachInstallFolder() {
        val one = Files.createTempDirectory("bnet-one").toFile()
        val two = Files.createTempDirectory("bnet-two").toFile()
        try {
            val first = BattleNetInstall.updateKey("diablo3", one)
            val second = BattleNetInstall.updateKey("diablo3", two)
            assertFalse(first == second)
            BattleNetInstall.updates[first] = true
            assertNull(BattleNetInstall.updates[second])
            BattleNetInstall.updates.remove(first)
        } finally {
            one.deleteRecursively()
            two.deleteRecursively()
        }
    }

    @Test fun theAgentStatusPicksTheDownloadStep() {
        assertEquals(BattleNetInstall.Step.PREPARING, BattleNetInstall.step(1008, 0, 0, 0))
        assertEquals(BattleNetInstall.Step.PREPARING, BattleNetInstall.step(1003, 500, 0, 0))
        assertEquals(BattleNetInstall.Step.DOWNLOADING, BattleNetInstall.step(1003, 500, 31405777, 6746574227))
        assertEquals(BattleNetInstall.Step.APPLYING, BattleNetInstall.step(1003, 500, 6746574227, 6746574227))
        assertEquals(BattleNetInstall.Step.APPLYING, BattleNetInstall.step(1003, 2000, 1, 9))
        assertEquals(BattleNetInstall.Step.APPLYING, BattleNetInstall.step(1004, 1000, 0, 0))
    }

    @Test fun anUpdateFallbackWithoutARegistrationKeepsAKnownUpdate() {
        val folder = Files.createTempDirectory("bnet").toFile()
        val key = BattleNetInstall.updateKey("wow", folder)
        val game = InstalledStoreGame(StoreGameSidecar(Store.BATTLENET, "wow", "World of Warcraft", "Wow.exe"), folder)
        try {
            BattleNetInstall.updates[key] = true
            BattleNetInstall.updateAgent(org.robolectric.RuntimeEnvironment.getApplication(), game)
            assertTrue(BattleNetInstall.updates[key] == true)
        } finally {
            BattleNetInstall.updates.remove(key)
            folder.deleteRecursively()
        }
    }

    @Test fun cancellingAnAttemptThatNeverRanLeavesItsFolderAlone() {
        val folder = Files.createTempDirectory("bnet-cancel").toFile()
        val item = CatalogItem(Store.BATTLENET, "wow_classic", "World of Warcraft Classic", null)
        val cleanup = BattleNetInstall.Cleanup().apply {
            effectiveUid = "wow_classic"
            registrationsBefore = emptySet()
            agentStarted = true
        }
        try {
            BattleNetInstaller(org.robolectric.RuntimeEnvironment.getApplication(), item, folder, false, cleanup).cancel(deleteFiles = true)
            assertTrue(folder.isDirectory)
        } finally {
            folder.deleteRecursively()
        }
    }

    @Test fun cancellingBeforeTheAgentStartsDropsTheAttemptsOwnInstallingRecord() {
        val folder = Files.createTempDirectory("bnet-cancel-record").toFile()
        val item = CatalogItem(Store.BATTLENET, "diablo3", "Diablo III", null)
        val cleanup = BattleNetInstall.Cleanup().apply { createdInstallingSidecar = true }
        val installer = BattleNetInstaller(org.robolectric.RuntimeEnvironment.getApplication(), item, folder, false, cleanup)
        StoreGameSidecar(
            Store.BATTLENET, "diablo3", "Diablo III", "", state = StoreGameSidecar.STATE_INSTALLING,
            extra = mapOf(BattleNetDownload.REGION to "cn"),
        ).write(folder)
        try {
            val active = BattleNetInstaller::class.java.getDeclaredField("active").apply { isAccessible = true }.get(installer)
                as java.util.concurrent.atomic.AtomicBoolean
            active.set(true)
            val threads = com.droiddeck.launcher.stores.StoreInstalls.collectingDiscards { installer.cancel(deleteFiles = true) }
            val ended = BattleNetInstaller::class.java.getDeclaredField("ended").apply { isAccessible = true }.get(installer)
                as java.util.concurrent.CountDownLatch
            ended.countDown()
            threads.forEach { it.join(5000) }
            assertNull(StoreGameSidecar.read(folder))
        } finally {
            folder.deleteRecursively()
        }
    }

    @Test fun cancellingBeforeTheAgentStartsKeepsAPreexistingInstallingRecord() {
        val folder = Files.createTempDirectory("bnet-cancel-existing").toFile()
        val item = CatalogItem(Store.BATTLENET, "diablo3", "Diablo III", null)
        val installer = BattleNetInstaller(org.robolectric.RuntimeEnvironment.getApplication(), item, folder, false)
        StoreGameSidecar(
            Store.BATTLENET, "diablo3", "Diablo III", "", state = StoreGameSidecar.STATE_INSTALLING,
            extra = mapOf(BattleNetDownload.REGION to "cn"),
        ).write(folder)
        try {
            val active = BattleNetInstaller::class.java.getDeclaredField("active").apply { isAccessible = true }.get(installer)
                as java.util.concurrent.atomic.AtomicBoolean
            active.set(true)
            val threads = com.droiddeck.launcher.stores.StoreInstalls.collectingDiscards { installer.cancel(deleteFiles = true) }
            val ended = BattleNetInstaller::class.java.getDeclaredField("ended").apply { isAccessible = true }.get(installer)
                as java.util.concurrent.CountDownLatch
            ended.countDown()
            threads.forEach { it.join(5000) }
            assertEquals("cn", StoreGameSidecar.read(folder)?.extra?.get(BattleNetDownload.REGION))
        } finally {
            folder.deleteRecursively()
        }
    }

    @Test fun cancellingAfterTheAgentStartsWithoutANewRegistrationDropsTheAttemptsInstallingRecord() {
        val folder = Files.createTempDirectory("bnet-cancel-started").toFile()
        val item = CatalogItem(Store.BATTLENET, "diablo3", "Diablo III", null)
        val cleanup = BattleNetInstall.Cleanup().apply {
            createdInstallingSidecar = true
            agentStarted = true
            registrationsBefore = emptySet()
            effectiveUid = "d3cn"
        }
        val installer = BattleNetInstaller(org.robolectric.RuntimeEnvironment.getApplication(), item, folder, false, cleanup)
        StoreGameSidecar(
            Store.BATTLENET, "diablo3", "Diablo III", "", state = StoreGameSidecar.STATE_INSTALLING,
            extra = mapOf(BattleNetDownload.REGION to "cn"),
        ).write(folder)
        try {
            val active = BattleNetInstaller::class.java.getDeclaredField("active").apply { isAccessible = true }.get(installer)
                as java.util.concurrent.atomic.AtomicBoolean
            active.set(true)
            val threads = com.droiddeck.launcher.stores.StoreInstalls.collectingDiscards { installer.cancel(deleteFiles = true) }
            val ended = BattleNetInstaller::class.java.getDeclaredField("ended").apply { isAccessible = true }.get(installer)
                as java.util.concurrent.CountDownLatch
            ended.countDown()
            threads.forEach { it.join(5000) }
            assertNull(StoreGameSidecar.read(folder))
        } finally {
            folder.deleteRecursively()
        }
    }

    @Test fun cancellingAfterAFailedAttemptLeavesItsFolderAlone() {
        val folder = Files.createTempDirectory("bnet-failed").toFile()
        val item = CatalogItem(Store.BATTLENET, "wow_classic", "World of Warcraft Classic", null)
        val installer = BattleNetInstaller(org.robolectric.RuntimeEnvironment.getApplication(), item, folder, false)
        try {
            runCatching { installer.run(com.droiddeck.launcher.stores.download.DownloadQueue.JobHandle("k", java.util.concurrent.atomic.AtomicBoolean(false))) }
            installer.cancel(deleteFiles = true)
            assertTrue(folder.isDirectory)
        } finally {
            folder.deleteRecursively()
        }
    }

    @Test fun cancellationCleanupIsCollectedByStoreInstalls() {
        val folder = Files.createTempDirectory("bnet-cancel-collect").toFile()
        val item = CatalogItem(Store.BATTLENET, "wow_classic", "World of Warcraft Classic", null)
        val installer = BattleNetInstaller(org.robolectric.RuntimeEnvironment.getApplication(), item, folder, false)
        try {
            val active = BattleNetInstaller::class.java.getDeclaredField("active").apply { isAccessible = true }.get(installer)
                as java.util.concurrent.atomic.AtomicBoolean
            active.set(true)
            val threads = com.droiddeck.launcher.stores.StoreInstalls.collectingDiscards { installer.cancel(deleteFiles = true) }
            assertEquals(1, threads.size)
            val ended = BattleNetInstaller::class.java.getDeclaredField("ended").apply { isAccessible = true }.get(installer)
                as java.util.concurrent.CountDownLatch
            ended.countDown()
            threads.forEach { it.join(5000) }
        } finally {
            folder.deleteRecursively()
        }
    }

    @Test fun aSavedUpdateComesBackAsAnUpdateOfItsOwnFolder() {
        val folder = File("/data/Games/Stores/Battle.net/World of Warcraft")
        val game = InstalledStoreGame(StoreGameSidecar(Store.BATTLENET, "wow", "World of Warcraft", "Wow.exe"), folder)
        val item = BattleNetInstall.updateItem(game, "wow_enus")
        assertEquals("wow_enus", item.extra[BattleNetInstall.INSTALL_UID])
        assertEquals(folder.canonicalPath, BattleNetInstall.updateFolder(item)!!.canonicalPath)
        assertEquals(folder.canonicalPath, File(item.extra[BattleNetInstall.AGENT_FOLDER]!!).canonicalPath)
        assertNull(BattleNetInstall.updateFolder(CatalogItem(Store.BATTLENET, "wow", "World of Warcraft", null)))
    }

    @Test fun anInstallingSidecarPinsTheAgentInstallRegion() {
        val folder = Files.createTempDirectory("bnet-agent-region").toFile()
        val title = BattleNet.title("diablo3")!!
        try {
            StoreGameSidecar(Store.BATTLENET, "diablo3", "Diablo III", "", state = StoreGameSidecar.STATE_INSTALLING).write(folder)
            assertNull(BattleNetInstall.installingRegion(folder, title))
            BattleNetDownload.pinInstallingRegion(folder, title, "cn")
            assertEquals("cn", BattleNetInstall.installingRegion(folder, title))
            StoreGameSidecar(Store.EPIC, "diablo3", "Diablo III", "", state = StoreGameSidecar.STATE_INSTALLING).write(folder)
            assertFalse(BattleNetInstall.ownsInstallingSidecar(StoreGameSidecar.read(folder)!!, title))
        } finally {
            folder.deleteRecursively()
        }
    }
}
