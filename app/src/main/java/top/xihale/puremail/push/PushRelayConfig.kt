package top.xihale.puremail.push

import kotlinx.serialization.Serializable

/**
 * Transport mechanism used by a user's self-hosted PureMail Push Relay.
 */
@Serializable
enum class PushTransportMode {
    /** UnifiedPush distributor (ntfy, Sunup, NextPush, etc.) delivering zero-knowledge wake-ups. */
    UNIFIED_PUSH,

    /** Direct self-hosted webhook / wake-up relay endpoint. */
    WEBHOOK_POLL,
}

/**
 * User configuration for connecting PureMail to a self-hosted push relay server.
 * PureMail itself does not host or operate any push relay infrastructure.
 */
@Serializable
data class PushRelayConfig(
    val enabled: Boolean = false,
    val serverUrl: String = "",
    val mode: PushTransportMode = PushTransportMode.UNIFIED_PUSH,
    val unifiedPushEndpoint: String = "",
    val syncedAccountIds: Set<String> = emptySet(),
)
