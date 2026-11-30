package com.dom.wikiedge.storage

/**
 * A curated offline knowledge bank shelf hosted on the public Kiwix web library
 * (`https://library.kiwix.org`). Opens directly in the phone's browser so users can download
 * any `.zim` file straight into `Download/` with zero Kiwix app required and zero `INTERNET`
 * permission in WikiEdge.
 */
data class ZimCatalogShelf(
    val id: String,
    val title: String,
    val badge: String,
    val typicalSize: String,
    val description: String,
    val downloadTip: String,
    val browseUrl: String,
    val isQuickStarter: Boolean = false,
)

/**
 * Pure-JVM catalog of evergreen Kiwix web library shelves encouraging users to plug in any
 * offline `.zim` source as an AI knowledge bank — from quick starter packs and Wikipedia to
 * WikiMed, repair manuals, travel guides, coding docs, and books.
 *
 * Uses stable `library.kiwix.org` filtered views rather than hardcoded dated `.zim` filenames
 * (which expire when Kiwix rotates monthly builds).
 */
object ZimCatalog {

    const val KIWIX_LIBRARY_ALL_URL: String = "https://library.kiwix.org/#lang=eng"
    const val KIWIX_PLAY_STORE_URI: String = "market://details?id=org.kiwix.kiwixmobile"
    const val KIWIX_PLAY_STORE_WEB_URL: String = "https://play.google.com/store/apps/details?id=org.kiwix.kiwixmobile"
    const val KIWIX_FDROID_URL: String = "https://f-droid.org/packages/org.kiwix.kiwixmobile/"

    val QUICK_STARTER_SIMPLE_WIKI = ZimCatalogShelf(
        id = "simple-wikipedia",
        title = "Quick Starter · Simple Wikipedia",
        badge = "Fastest test",
        typicalSize = "~150 MB – 600 MB",
        description = "Compact English encyclopedia — downloads in seconds so you can test cited offline answers right away.",
        downloadTip = "Look for \"mini\" or \"nopic\" (text-only) and tap Download.",
        browseUrl = "https://library.kiwix.org/#lang=eng&category=wikipedia&q=simple",
        isQuickStarter = true,
    )

    val WIKIMED = ZimCatalogShelf(
        id = "wikimed",
        title = "Medical & First Aid (WikiMed)",
        badge = "Health",
        typicalSize = "~400 MB – 2 GB",
        description = "Offline clinical & emergency medical reference from WikiProject Medicine — great for cross-checking health questions.",
        downloadTip = "Pick \"nopic\" (no images) for a much smaller, fast text archive.",
        browseUrl = "https://library.kiwix.org/#lang=eng&q=wikimed",
    )

    val WIKIPEDIA_EN = ZimCatalogShelf(
        id = "wikipedia-en",
        title = "English Wikipedia",
        badge = "General",
        typicalSize = "~1.2 GB (mini) – 55 GB (nopic)",
        description = "Millions of encyclopedia articles offline. \"mini\" covers intros (~1.2 GB); \"nopic\" has full text without pictures.",
        downloadTip = "Avoid \"maxi\" (100+ GB with photos) — WikiEdge only needs text.",
        browseUrl = "https://library.kiwix.org/#lang=eng&category=wikipedia",
    )

    val IFIXIT = ZimCatalogShelf(
        id = "ifixit",
        title = "Repair & How-To Guides (iFixit)",
        badge = "DIY & Repair",
        typicalSize = "~500 MB – 3 GB",
        description = "Step-by-step teardown, hardware, appliance, and electronics repair guides you can query offline.",
        downloadTip = "Choose \"nopic\" for smaller downloads if you only need text steps.",
        browseUrl = "https://library.kiwix.org/#lang=eng&category=ifixit",
    )

    val WIKIVOYAGE = ZimCatalogShelf(
        id = "wikivoyage",
        title = "Offline Travel Guides (Wikivoyage)",
        badge = "Travel",
        typicalSize = "~250 MB – 1 GB",
        description = "Worldwide destination, transit, safety, and local phrase guides that work with zero signal.",
        downloadTip = "Tap Download on the English \"nopic\" or \"maxi\" edition.",
        browseUrl = "https://library.kiwix.org/#lang=eng&category=wikivoyage",
    )

    val STACK_EXCHANGE = ZimCatalogShelf(
        id = "stack-exchange",
        title = "Tech, Science & Coding Q&A",
        badge = "Stack Exchange",
        typicalSize = "~50 MB – 5 GB each",
        description = "Offline Q&A banks for programming, Linux, electronics, woodworking, cooking, DIY, and more.",
        downloadTip = "Search any topic (e.g. \"superuser\", \"diy\", \"cooking\") and pick \"nopic\".",
        browseUrl = "https://library.kiwix.org/#lang=eng&category=stack_exchange",
    )

    val GUTENBERG = ZimCatalogShelf(
        id = "gutenberg",
        title = "Books & Reference Library",
        badge = "Books",
        typicalSize = "~100 MB – 60 GB",
        description = "Public-domain classics, field manuals, and reference books from Project Gutenberg and Wikibooks.",
        downloadTip = "Smaller topical subsets download quickly in your browser.",
        browseUrl = "https://library.kiwix.org/#lang=eng&category=gutenberg",
    )

    val ALL_SHELVES: List<ZimCatalogShelf> = listOf(
        QUICK_STARTER_SIMPLE_WIKI,
        WIKIMED,
        WIKIPEDIA_EN,
        IFIXIT,
        WIKIVOYAGE,
        STACK_EXCHANGE,
        GUTENBERG,
    )

    /**
     * Compact starter subset shown prominently in onboarding before the "Explore more sources" list.
     */
    val FEATURED_SHELVES: List<ZimCatalogShelf> = listOf(
        QUICK_STARTER_SIMPLE_WIKI,
        WIKIMED,
        WIKIPEDIA_EN,
        IFIXIT,
    )
}
