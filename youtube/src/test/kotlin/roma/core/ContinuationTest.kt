package roma.core

import com.metrolist.innertube.models.response.BrowseResponse
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.serialization.json.Json

class ContinuationTest {
    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false }
    private val song = """{"musicResponsiveListItemRenderer":{"flexColumns":[]}}"""

    private fun read(response: String): Pair<Int, String?> {
        val (contents, next) = json.decodeFromString<BrowseResponse>(response).continued()
        return contents.count { it.musicResponsiveListItemRenderer != null } to next
    }

    @Test fun appendedItems() {
        val token = """{"continuationItemRenderer":{"continuationEndpoint":{"continuationCommand":{"token":"NEXT"}}}}"""
        // Another action may come before the one with the songs.
        val page = """{"onResponseReceivedActions":[{},{"appendContinuationItemsAction":{"continuationItems":[$song,$song,$token]}}]}"""
        assertEquals(2 to "NEXT", read(page))
        assertEquals(1 to null, read("""{"onResponseReceivedActions":[{"appendContinuationItemsAction":{"continuationItems":[$song]}}]}"""))
    }

    @Test fun shelfContinuation() {
        val next = """"continuations":[{"nextContinuationData":{"continuation":"NEXT"}}]"""
        assertEquals(2 to "NEXT", read("""{"continuationContents":{"musicPlaylistShelfContinuation":{"contents":[$song,$song],$next}}}"""))
    }
}
