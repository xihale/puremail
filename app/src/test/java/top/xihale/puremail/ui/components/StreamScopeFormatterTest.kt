package top.xihale.puremail.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import top.xihale.puremail.core.Category
import top.xihale.puremail.core.StreamScopeKind

class StreamScopeFormatterTest {

    @Test
    fun formatsStreamPrefixByStrippingPrefix() {
        assertEquals(
            FormattedScopeValue.Plain("alerts@example.com"),
            StreamScopeFormatter.parse(StreamScopeKind.STREAM, "stream:alerts@example.com"),
        )
        assertEquals(
            FormattedScopeValue.Plain("billing@example.org"),
            StreamScopeFormatter.parse(StreamScopeKind.STREAM, "  STREAM: billing@example.org  "),
        )
    }

    @Test
    fun formatsListPrefixAsMailingList() {
        assertEquals(
            FormattedScopeValue.MailingList("dev.lists.example.org"),
            StreamScopeFormatter.parse(StreamScopeKind.STREAM, "list:dev.lists.example.org"),
        )
        assertEquals(
            FormattedScopeValue.MailingList("rust-users.example.net"),
            StreamScopeFormatter.parse(StreamScopeKind.STREAM, "  LIST:rust-users.example.net "),
        )
    }

    @Test
    fun formatsPipeDelimitedStreamKeyResolverSenderKeys() {
        assertEquals(
            FormattedScopeValue.Plain("billing@example.com"),
            StreamScopeFormatter.parse(
                StreamScopeKind.STREAM,
                "sender:billing@example.com|transactions|auto+bulk",
            ),
        )
        assertEquals(
            FormattedScopeValue.Plain("newsletter@example.org"),
            StreamScopeFormatter.parse(
                StreamScopeKind.STREAM,
                "sender:newsletter@example.org|updates|bulk+1click|stem:weekly-digest",
            ),
        )
        assertEquals(
            FormattedScopeValue.Plain("noreply@example.com"),
            StreamScopeFormatter.parse(StreamScopeKind.STREAM, "sender:noreply@example.com"),
        )
    }

    @Test
    fun formatsUnknownSenderKeysToUnknownSenderModel() {
        assertEquals(
            FormattedScopeValue.UnknownSender,
            StreamScopeFormatter.parse(StreamScopeKind.STREAM, "sender:unknown"),
        )
        assertEquals(
            FormattedScopeValue.UnknownSender,
            StreamScopeFormatter.parse(
                StreamScopeKind.STREAM,
                "sender:unknown|updates|auto|stem:weekly-notice",
            ),
        )
        assertEquals(
            FormattedScopeValue.UnknownSender,
            StreamScopeFormatter.parse(StreamScopeKind.STREAM, "  SENDER:UNKNOWN  "),
        )
    }

    @Test
    fun formatsRustSenderTopicStreamKeys() {
        assertEquals(
            FormattedScopeValue.SenderTopic("alerts@example.com", "security-alert"),
            StreamScopeFormatter.parse(
                StreamScopeKind.STREAM,
                "sender:alerts@example.com#security-alert",
            ),
        )
        assertEquals(
            FormattedScopeValue.Plain("alerts@example.com"),
            StreamScopeFormatter.parse(StreamScopeKind.STREAM, "sender:alerts@example.com#"),
        )
    }

    @Test
    fun formatsAllFourCategoriesCaseInsensitively() {
        assertEquals(
            FormattedScopeValue.CategoryLabel(Category.PRIMARY),
            StreamScopeFormatter.parse(StreamScopeKind.CATEGORY, "primary"),
        )
        assertEquals(
            FormattedScopeValue.CategoryLabel(Category.TRANSACTIONS),
            StreamScopeFormatter.parse(StreamScopeKind.CATEGORY, "Transactions"),
        )
        assertEquals(
            FormattedScopeValue.CategoryLabel(Category.UPDATES),
            StreamScopeFormatter.parse(StreamScopeKind.CATEGORY, "  UPDATES "),
        )
        assertEquals(
            FormattedScopeValue.CategoryLabel(Category.PROMOTIONS),
            StreamScopeFormatter.parse(StreamScopeKind.CATEGORY, "promotions"),
        )
    }

    @Test
    fun leavesSenderAndDomainTrimmedAsIs() {
        assertEquals(
            FormattedScopeValue.Plain("maya@design.studio"),
            StreamScopeFormatter.parse(StreamScopeKind.SENDER, "  maya@design.studio  "),
        )
        assertEquals(
            FormattedScopeValue.Plain("design.studio"),
            StreamScopeFormatter.parse(StreamScopeKind.DOMAIN, " design.studio "),
        )
    }

    @Test
    fun handlesMalformedBlankAndFuturePrefixFallbacksSafely() {
        assertEquals(
            FormattedScopeValue.Plain(""),
            StreamScopeFormatter.parse(StreamScopeKind.STREAM, "   "),
        )
        assertEquals(
            FormattedScopeValue.Plain("stream:"),
            StreamScopeFormatter.parse(StreamScopeKind.STREAM, "stream:"),
        )
        assertEquals(
            FormattedScopeValue.Plain("list:"),
            StreamScopeFormatter.parse(StreamScopeKind.STREAM, "list:   "),
        )
        assertEquals(
            FormattedScopeValue.Plain("sender:"),
            StreamScopeFormatter.parse(StreamScopeKind.STREAM, "sender:"),
        )
        assertEquals(
            FormattedScopeValue.Plain("sender:|updates|auto"),
            StreamScopeFormatter.parse(StreamScopeKind.STREAM, "sender:|updates|auto"),
        )
        assertEquals(
            FormattedScopeValue.Plain("sender:#topic"),
            StreamScopeFormatter.parse(StreamScopeKind.STREAM, "sender:#topic"),
        )
        assertEquals(
            FormattedScopeValue.Plain("topic:releases"),
            StreamScopeFormatter.parse(StreamScopeKind.STREAM, "  topic:releases  "),
        )
        assertEquals(
            FormattedScopeValue.Plain("custom_category"),
            StreamScopeFormatter.parse(StreamScopeKind.CATEGORY, "  custom_category "),
        )
    }

    @Test
    fun parsesCategoryFromStreamKeyResolverKeys() {
        assertEquals(
            Category.TRANSACTIONS,
            StreamScopeFormatter.parseCategoryFromStreamKey("sender:receipts@shop.example|transactions|auto"),
        )
        assertEquals(
            Category.PROMOTIONS,
            StreamScopeFormatter.parseCategoryFromStreamKey("sender:unknown|PROMOTIONS|mkt+1click|stem:sale"),
        )
        assertNull(StreamScopeFormatter.parseCategoryFromStreamKey("list:dev.lists.example.org"))
        assertNull(StreamScopeFormatter.parseCategoryFromStreamKey("sender:alerts@example.com#security"))
        assertNull(StreamScopeFormatter.parseCategoryFromStreamKey("sender:alerts@example.com|unknown|auto"))
        assertNull(StreamScopeFormatter.parseCategoryFromStreamKey(null))
    }
}
