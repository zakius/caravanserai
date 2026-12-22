package roma.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

/**
 * One finished listen, in original (not romanized) metadata so it matches Last.fm's database. [id] is the server's
 * song id, used for a Subsonic server's own scrobble.
 */
@Serializable
class Scrobble(val artist: String, val track: String, val album: String?, val timestamp: Long, val durationSec: Int, val id: String? = null)

/** Last.fm's rule: the track is longer than 30 s and was played for half its length or 4 minutes. */
fun shouldScrobble(durationSec: Int, playedSec: Int) = durationSec > 30 && playedSec >= minOf(durationSec / 2, 240)

/** Last.fm API calls. The user registers the key and secret; the session key comes from the browser auth flow. */
/** Last.fm accepts at most this many scrobbles in one request. */
private const val BATCH_SIZE = 50

class LastFm(private val apiKey: String, private val secret: String) {
    fun authUrl(callback: String) = "https://www.last.fm/api/auth/?api_key=$apiKey&cb=$callback"

    /** Trades the token from the auth callback for a session key. */
    fun session(token: String): String {
        val json = call(mapOf("method" to "auth.getSession", "token" to token))
        return json.jsonObject["session"]!!.jsonObject["key"]!!.jsonPrimitive.content
    }

    fun nowPlaying(sk: String, s: Scrobble) {
        val p = mutableMapOf("method" to "track.updateNowPlaying", "sk" to sk, "artist" to s.artist, "track" to s.track, "duration" to s.durationSec.toString())
        s.album?.let { p["album"] = it }
        call(p)
    }

    /** Sends up to [BATCH_SIZE] scrobbles in one request. */
    fun scrobble(sk: String, batch: List<Scrobble>) {
        require(batch.size <= BATCH_SIZE)
        call(batchParams(sk, batch))
    }

    fun batchParams(sk: String, batch: List<Scrobble>): Map<String, String> {
        val p = mutableMapOf("method" to "track.scrobble", "sk" to sk)
        batch.forEachIndexed { i, s ->
            p["artist[$i]"] = s.artist
            p["track[$i]"] = s.track
            p["timestamp[$i]"] = s.timestamp.toString()
            p["duration[$i]"] = s.durationSec.toString()
            s.album?.let { p["album[$i]"] = it }
        }
        return p
    }

    fun sign(params: Map<String, String>): String {
        val base = params.toSortedMap().entries.joinToString("") { it.key + it.value } + secret
        return MessageDigest.getInstance("MD5").digest(base.toByteArray()).joinToString("") { "%02x".format(it) }
    }

    private fun call(params: Map<String, String>): kotlinx.serialization.json.JsonElement {
        val all = params + ("api_key" to apiKey)
        val signed = all + ("api_sig" to sign(all)) + ("format" to "json")
        val form = signed.entries.joinToString("&") { (k, v) ->
            java.net.URLEncoder.encode(k, "UTF-8") + "=" + java.net.URLEncoder.encode(v, "UTF-8")
        }
        val headers = mapOf("Content-Type" to "application/x-www-form-urlencoded")
        val (code, body) = httpCall("https://ws.audioscrobbler.com/2.0/", form.toByteArray(), headers)
        val json = Json.parseToJsonElement(body)
        if (code !in 200..299 || json.jsonObject["error"] != null) {
            val message = json.jsonObject["message"]?.jsonPrimitive?.content ?: code
            error("Last.fm: $message")
        }
        return json
    }
}

/** Scrobbles waiting to be sent, kept in a file so they survive being offline and app restarts. */
class ScrobbleQueue(private val file: File) {
    // A separate lock from `this`, so add() never waits for a flush's network calls.
    private val flushing = java.util.concurrent.locks.ReentrantLock()

    @Synchronized fun add(s: Scrobble) = save(load() + s)

    /** Drops every play, one a running flush is sending included: it won't come back. */
    @Synchronized fun clear() {
        file.delete()
        cleared++
    }

    // How many times the queue was cleared, so a flush knows its batch is no longer at the front.
    private var cleared = 0

    @Synchronized fun load(): List<Scrobble> {
        if (!file.exists()) return emptyList()
        return runCatching { Json.decodeFromString<List<Scrobble>>(file.readText()) }.getOrDefault(emptyList())
    }

    // Through a file beside it, so an app killed while writing doesn't lose the queue.
    private fun save(list: List<Scrobble>) {
        val tmp = File(file.path + ".tmp")
        tmp.writeText(Json.encodeToString(list))
        Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE)
    }

    /**
     * Sends everything in batches of [BATCH_SIZE]. [send] returns how many of the batch's first plays are done with (accepted, or
     * dropped for good), which leave the queue; fewer than the batch, or a throw, stops the flush.
     */
    fun flush(send: (List<Scrobble>) -> Int) {
        // Two flushes at once would send a batch twice; the running one also sends what was added meanwhile.
        if (!flushing.tryLock()) return
        try {
            flushOnce(send)
        } finally {
            flushing.unlock()
        }
    }

    private fun flushOnce(send: (List<Scrobble>) -> Int) {
        while (true) {
            val (batch, clearedBefore) = synchronized(this) { load().take(BATCH_SIZE) to cleared }
            if (batch.isEmpty()) return
            val done = send(batch).coerceIn(0, batch.size)
            synchronized(this) {
                // What was added since belongs to another server, which [send] doesn't know.
                if (cleared != clearedBefore) return
                save(load().drop(done))
            }
            if (done < batch.size) return
        }
    }
}
