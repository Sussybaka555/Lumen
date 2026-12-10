package com.subhashh.lumen.data

/**
 * Works out which app a screenshot came from, so the Screenshots page can be filtered by app and
 * show "WhatsApp" instead of a filename. Pure Kotlin: no Android calls, so all of it is testable.
 */
object ScreenshotApps {

    /** Screenshots whose app could not be worked out. Not a label: the UI shows them as "Other". */
    const val Unknown = ""

    /** Where the app is obvious from its package name. Keys are lowercase package ids. */
    private val packages = mapOf(
        "com.instagram.android" to "Instagram",
        "com.instagram.lite" to "Instagram",
        "com.whatsapp" to "WhatsApp",
        "com.whatsapp.w4b" to "WhatsApp Business",
        "com.google.android.youtube" to "YouTube",
        "com.google.android.gm" to "Gmail",
        "com.google.android.apps.maps" to "Maps",
        "com.google.android.apps.photos" to "Photos",
        "com.google.android.apps.docs" to "Drive",
        "com.google.android.dialer" to "Phone",
        "com.google.android.apps.messaging" to "Messages",
        "com.google.android.apps.nbu.files" to "Files",
        "com.google.android.keep" to "Keep Notes",
        "com.google.android.calendar" to "Calendar",
        "com.google.android.apps.googleassistant" to "Assistant",
        "com.android.chrome" to "Chrome",
        "com.chrome.beta" to "Chrome",
        "com.android.vending" to "Play Store",
        "com.android.settings" to "Settings",
        "com.android.camera" to "Camera",
        "com.android.camera2" to "Camera",
        "com.android.documentsui" to "Files",
        "com.android.mms" to "Messages",
        "com.google.android.deskclock" to "Clock",
        "com.twitter.android" to "X",
        "com.x.android" to "X",
        "com.facebook.katana" to "Facebook",
        "com.facebook.orca" to "Messenger",
        "com.facebook.lite" to "Facebook",
        "org.telegram.messenger" to "Telegram",
        "org.telegram.plus" to "Telegram",
        "com.snapchat.android" to "Snapchat",
        "com.discord" to "Discord",
        "com.zhiliaoapp.musically" to "TikTok",
        "com.ss.android.ugc.trill" to "TikTok",
        "com.netflix.mediaclient" to "Netflix",
        "com.spotify.music" to "Spotify",
        "com.reddit.frontpage" to "Reddit",
        "com.pinterest" to "Pinterest",
        "com.linkedin.android" to "LinkedIn",
        "com.amazon.mShop.android.shopping" to "Amazon",
        "com.slack" to "Slack",
        "us.zoom.videomeetings" to "Zoom",
        "com.microsoft.teams" to "Teams",
        "com.duolingo" to "Duolingo",
        "com.ubercab" to "Uber",
        "com.paytm" to "Paytm",
        "com.phonepe.app" to "PhonePe",
        "com.google.android.apps.nbu.paisa.user" to "Google Pay",
        "com.swiggy.android" to "Swiggy",
        "com.application.zomato" to "Zomato",
        "com.flipkart.android" to "Flipkart",
        "com.myntra.android" to "Myntra",
        "com.google.android.googlequicksearchbox" to "Google",
        "com.jio.media.jiobeats" to "JioSaavn",
        "com.gaana" to "Gaana",
        "com.microsoft.office.outlook" to "Outlook",
        "com.microsoft.office.word" to "Word",
        "com.adobe.reader" to "Adobe Acrobat",
        "tv.twitch.android.app" to "Twitch",
        "com.quora.android" to "Quora",
        "com.tinder" to "Tinder",
        "com.bsb.hike" to "hike",
        "com.google.android.apps.youtube.music" to "YouTube Music",
        "com.google.android.apps.podcasts" to "Podcasts",
        "com.google.android.keep.notes" to "Keep Notes",
        "com.github.android" to "GitHub",
        "com.valvesoftware.android.steam.community" to "Steam",
        "com.epicgames.epicgames" to "Epic Games",
        "com.mojang.minecraftpe" to "Minecraft",
        "io.termux" to "Termux",
        "com.termux" to "Termux",
    )

    /** Words a filename or OCR text might use, mapped to the same labels. */
    private val words = mapOf(
        "instagram" to "Instagram",
        "insta" to "Instagram",
        "whatsapp" to "WhatsApp",
        "whats app" to "WhatsApp",
        "youtube" to "YouTube",
        "chrome" to "Chrome",
        "gmail" to "Gmail",
        "twitter" to "X",
        "facebook" to "Facebook",
        "messenger" to "Messenger",
        "telegram" to "Telegram",
        "snapchat" to "Snapchat",
        "snap" to "Snapchat",
        "discord" to "Discord",
        "tiktok" to "TikTok",
        "netflix" to "Netflix",
        "spotify" to "Spotify",
        "reddit" to "Reddit",
        "pinterest" to "Pinterest",
        "linkedin" to "LinkedIn",
        "amazon" to "Amazon",
        "flipkart" to "Flipkart",
        "myntra" to "Myntra",
        "swiggy" to "Swiggy",
        "zomato" to "Zomato",
        "paytm" to "Paytm",
        "phonepe" to "PhonePe",
        "phone pe" to "PhonePe",
        "google pay" to "Google Pay",
        "gpay" to "Google Pay",
        "uber" to "Uber",
        "slack" to "Slack",
        "zoom" to "Zoom",
        "teams" to "Teams",
        "duolingo" to "Duolingo",
        "maps" to "Maps",
        "settings" to "Settings",
        "camera" to "Camera",
        "messages" to "Messages",
        "files" to "Files",
        "notes" to "Keep Notes",
        "github" to "GitHub",
        "steam" to "Steam",
        "termux" to "Termux",
        "outlook" to "Outlook",
        "twitch" to "Twitch",
        "quora" to "Quora",
        "tinder" to "Tinder",
    )

    /** Words that are never an app name on their own: what every screenshot's name already says. */
    private val noise = setOf(
        "screenshot", "screenshots", "screen", "shot", "capture", "image", "img", "photo",
        "picture", "pic", "sc", "snip", "copy", "edited", "new", "final",
    )

    /** Package names that mean "somebody else's screen" rather than an app you can name. */
    private val nobody = setOf("android", "com.android.systemui", "com.android.launcher", "com.android.launcher3")

    /**
     * The app behind a MediaStore OWNER_PACKAGE_NAME. Unknown packages still get a readable name
     * from their last segment, so a niche app shows as "Awesomeapp" rather than vanishing.
     */
    fun fromPackage(packageName: String?): String? {
        val raw = packageName?.trim().orEmpty()
        if (raw.isEmpty() || raw in nobody || raw.startsWith("com.android.launcher")) return null
        packages[raw]?.let { return it }
        // Package ids are dot-separated and the last part names the app; the earlier parts are
        // the vendor, which is not what someone reading the chip wants.
        val last = raw.substringAfterLast('.').lowercase()
        if (last.isEmpty() || last in noise) return null
        // Lumen's own screenshots: the app is Lumen, which is meaningless as a filter.
        if (raw == LumenPackage) return null
        return last.replace('_', ' ').replace('-', ' ').split(' ')
            .filter { it.isNotEmpty() }
            .joinToString(" ") { word -> word[0].uppercase() + word.substring(1) }
    }

    /**
     * The app named in a screenshot's filename — "_com.instagram.android", "_Instagram",
     * "Screenshot_WhatsApp_2024-05-01" all work. Null when the name is only dates and words like
     * "Screenshot".
     */
    fun fromFileName(fileName: String): String? {
        if (fileName.isEmpty()) return null
        val stem = fileName.substringBeforeLast('.').lowercase()
        if (stem.isEmpty()) return null
        // Some launchers append the package id, underscores and all: read that first.
        val run = Regex("[a-z][a-z0-9_]*(?:\\.[a-z0-9_]+){2,}")
        for (match in run.findAll(stem)) {
            fromPackage(match.value)?.let { return it }
        }
        // Then any words that happen to name an app, longest first so "google pay" beats "pay".
        for (word in words.keys.sortedByDescending { it.length }) {
            if (containsWord(stem, word)) return words[word]
        }
        return null
    }

    /**
     * The best label available: the owner package, then the filename, then what OCR read off the
     * screen. [Unknown] when nothing knows.
     */
    fun label(packageName: String?, fileName: String, ocrText: String? = null): String =
        fromPackage(packageName)
            ?: fromFileName(fileName)
            ?: ocrText?.let(::fromText)
            ?: Unknown

    /**
     * The app whose name appears in text read off the screen. A weak hint, so it only answers on
     * a clear whole-word match: an app's own name in its own UI is usually somewhere on screen.
     */
    fun fromText(text: String): String? {
        val hay = text.lowercase()
        if (hay.isBlank()) return null
        for (word in words.keys.sortedByDescending { it.length }) {
            if (containsWord(hay, word)) return words[word]
        }
        return null
    }

    /** True when [word] sits in [hay] with no letter or digit touching either end. */
    private fun containsWord(hay: String, word: String): Boolean {
        var from = 0
        while (true) {
            val at = hay.indexOf(word, from)
            if (at < 0) return false
            val before = at == 0 || !hay[at - 1].isLetterOrDigit()
            val end = at + word.length
            val after = end == hay.length || !hay[end].isLetterOrDigit()
            if (before && after) return true
            from = at + 1
        }
    }

    private const val LumenPackage = "com.subhashh.lumen.alt"
}
