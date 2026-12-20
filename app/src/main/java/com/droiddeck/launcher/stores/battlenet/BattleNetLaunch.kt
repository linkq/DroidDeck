package com.droiddeck.launcher.stores.battlenet

import android.content.Context
import com.droiddeck.launcher.frontend.AddedGames
import com.droiddeck.launcher.runtime.BattleNet
import com.droiddeck.launcher.stores.Store
import com.droiddeck.launcher.stores.StoreGameSidecar
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * What a Blizzard game started without the Battle.net app needs: the app's launch options for the
 * game (`HKCU\Software\Blizzard Entertainment\Battle.net\Launch Options\<code>`), every value the
 * app writes there, the protected ones protected for the prefix's Windows user the way Wine's DPAPI
 * protects them. A game's sign-in code reads them all and fails on one that is missing.
 */
object BattleNetLaunch {
    /** The entropy the Battle.net app passes to CryptProtectData for its protected launch options. */
    internal val ENTROPY = byteArrayOf(
        0xc8.toByte(), 0x76, 0xf4.toByte(), 0xae.toByte(), 0x4c, 0x95.toByte(), 0x2e, 0xfe.toByte(),
        0xf2.toByte(), 0xfa.toByte(), 0x0f, 0x54, 0x19, 0xc0.toByte(), 0x9c.toByte(), 0x43,
    )
    private val USER = Regex("^[A-Za-z0-9_.-]{1,64}$")

    internal fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(Locale.ROOT, it) }

    /** The launch options, as `[name, "sz" | "hex", value]`, in the order the Battle.net app writes them. */
    internal fun values(ticket: String, email: String, country: String, locale: String, user: String, now: Long): JSONArray {
        fun protect(text: String) = hex(WineDpapi.protect(text.toByteArray(Charsets.UTF_8), ENTROPY, user))
        val accountId = ticket.substringAfterLast('-').trimStart('0').ifEmpty { "0" }
        val region = BattleNetAuth.regionOf(ticket).uppercase(Locale.ROOT)
        val state = "{\"account_country\":${JSONObject.quote(country)},\"account_id\":$accountId,\"game_account\":{\"has_game_time\":false," +
            "\"id\":0,\"is_trial\":false,\"name\":\"\",\"region\":\"\"},\"igr_detected\":false,\"ratings_board_min_age\":0,\"timestamp\":$now}"
        val out = JSONArray()
        fun put(name: String, type: String, value: String) = out.put(JSONArray().put(name).put(type).put(value))
        put("ACCOUNT", "hex", protect(email))
        put("ACCOUNT_STATE", "hex", protect(state))
        put("ACCOUNT_TS", "sz", now.toString())
        put("CONNECTION_STRING", "sz", "")
        put("GAME_ACCOUNT", "sz", "")
        put("LAUNCH_64BIT", "sz", "false")
        put("LOCALE", "sz", locale)
        put("LOCALE_AUDIO", "sz", locale)
        put("REGION", "sz", region)
        put("WEB_TOKEN", "hex", protect(ticket))
        return out
    }

    private val REGIONS = setOf("us", "eu", "kr", "cn")
    private val LOCALE = Regex("^[a-z]{2}[A-Z]{2}$")

    fun prepare(context: Context, request: JSONObject): JSONObject {
        val app = context.applicationContext
        val id = request.optString("id")
        val title = BattleNet.title(id) ?: return JSONObject().put("ok", false).put("reason", "unknown-game")
        val user = request.optString("user").takeIf { USER.matches(it) } ?: "steamuser"
        val account = BattleNetAuth.account(app) ?: return JSONObject().put("ok", false).put("reason", "signed-out")
        val folder = AddedGames.hostPath(app, request.optString("folder"))?.takeIf { it.isDirectory }
            ?: return JSONObject().put("ok", false).put("reason", "no-installation")
        val prefix = request.optString("prefix")
        if (prefix != BattleNet.APP_ID.toString() &&
            prefix != com.droiddeck.launcher.session.SessionPrefs.storedAddedGameAppId(app, folder.absolutePath)?.toString())
            return JSONObject().put("ok", false).put("reason", "no-installation")
        val sidecar = StoreGameSidecar.read(folder)?.takeIf {
            it.store == Store.BATTLENET && BattleNet.sameTitle(it.id, title.uid) &&
                (it.isInstalled || it.state == StoreGameSidecar.STATE_UPDATING)
        } ?: return JSONObject().put("ok", false).put("reason", "no-installation")
        val recorded = sidecar.extra[BattleNetDownload.REGION]?.lowercase(Locale.ROOT)?.takeIf { it in REGIONS }
            ?: return JSONObject().put("ok", false).put("reason", "no-region")
        val requested = request.optString("region").lowercase(Locale.ROOT)
        if (requested.isNotEmpty() && requested != recorded) return JSONObject().put("ok", false).put("reason", "region-mismatch")
        val region = recorded
        val game = BattleNet.identity(title, region)
        val ticket = BattleNetAuth.launchTicket(account, game.code, region) ?: return JSONObject().put("ok", false).put("reason", "no-ticket")
        val locale = sidecar.extra[BattleNetDownload.LOCALE]?.takeIf { LOCALE.matches(it) }
            ?: request.optString("locale").takeIf { LOCALE.matches(it) }
            ?: if (region == "cn") "zhCN" else BattleNetInstall.localeTag(app)
        val country = account.country.ifEmpty { if (region == "cn") "CHN" else BattleNetInstall.country(Locale.getDefault()).first }
        val values = values(ticket, account.email, country, locale, user, System.currentTimeMillis() / 1000)
        val key = launchKey(game)
        val own = if (BattleNetAuth.ticket(account, region, game.code) != null) "its own ticket" else "no ticket of its own yet, the newest kept"
        com.droiddeck.launcher.stores.StoresState.logLine("battlenet: launch options for $key ready (${values.length()} values, $own)")
        return JSONObject().put("ok", true).put("code", key).put("values", values).put("keys", appKey(values))
    }

    /** China's Diablo III signs in as D3CN, but the game reads its launch options from D3. */
    private fun launchKey(game: BattleNet.Title): String = if (game.code == "D3CN") "D3" else game.code

    /** The Battle.net app's own launch options key, which also carries the region connection strings. */
    internal fun appKey(values: JSONArray): JSONArray {
        val region = (0 until values.length()).map { values.getJSONArray(it) }.firstOrNull { it.getString(0) == "REGION" }
        val bna = JSONArray()
        for ((code, host) in CONNECTION_STRINGS) bna.put(JSONArray().put("CONNECTION_STRING_$code").put("sz").put(host))
        if (region != null) bna.put(JSONArray().put("REGION").put("sz").put(region.getString(2)))
        return JSONArray().put(JSONObject().put("code", APP_CODE).put("values", bna))
    }

    private val CONNECTION_STRINGS = linkedMapOf(
        "US" to "us.actual.battle.net",
        "EU" to "eu.actual.battle.net",
        "KR" to "kr.actual.battle.net",
        "CN" to "cn.actual.battlenet.com.cn",
    )

    private const val APP_CODE = "BNA"
}
