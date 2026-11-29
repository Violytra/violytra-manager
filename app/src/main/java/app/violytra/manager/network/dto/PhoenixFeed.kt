package app.violytra.manager.network.dto

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class PhoenixFeed(
    val format: Int = 1,
    val product: String = "violytra-phoenix",
    val channels: Map<String, PhoenixChannel> = emptyMap()
)

@Serializable
data class PhoenixChannel(
    val version: String = "",
    val code: Long = 0,
    val notes: String? = null,
    @SerialName("package_name") val packageName: String? = null,
    val artifacts: Map<String, PhoenixArtifact> = emptyMap()
)

@Serializable
data class PhoenixArtifact(
    val url: String = "",
    val sha256: String = "",
    val size: Long = 0
)
