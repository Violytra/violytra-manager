package app.violytra.manager.domain.manager

import android.util.Log
import app.violytra.manager.domain.repository.RestRepository
import app.violytra.manager.network.dto.PhoenixArtifact
import app.violytra.manager.network.dto.PhoenixChannel
import app.violytra.manager.network.dto.PhoenixFeed
import app.violytra.manager.network.utils.dataOrNull

/**
 * Fetches Violytra Phoenix artifact feed for the selected release channel.
 * This is groundwork for Phoenix beta/stable install support in the manager.
 */
class PhoenixFeedManager(
    private val repo: RestRepository,
    private val prefs: PreferenceManager,
) {

    var feed: PhoenixFeed? = null
        private set

    suspend fun load(feedUrl: String = DEFAULT_FEED_URL): PhoenixFeed? {
        val result = repo.getPhoenixFeed(feedUrl).dataOrNull
        if (result != null) {
            feed = result
        } else {
            Log.w(TAG, "Failed to fetch Phoenix feed from $feedUrl")
        }
        return result
    }

    fun selectedChannel(): PhoenixChannel? {
        val channelName = prefs.releaseChannel.name.lowercase()
        return feed?.channels?.get(channelName)
    }

    fun artifactFor(abi: String): PhoenixArtifact? {
        return selectedChannel()?.artifacts?.get(abi)
    }

    companion object {
        const val TAG = "PhoenixFeedManager"
        // TODO: replace with final Violytra-controlled Phoenix feed URL.
        const val DEFAULT_FEED_URL = "https://assets.violytra.app/phoenix/version.json"
    }
}
