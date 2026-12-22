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
