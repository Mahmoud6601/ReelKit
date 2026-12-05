package com.reelkit.app

import com.reelkit.app.links.PublicLinkExtractor as Parser
import org.junit.Assert.*
import org.junit.Test

class LinkExtractorParserTest {
    @Test fun tiktokNestedAndEscapedJson() {
        assertEquals("https://cdn.test/t.mp4?a=1&b=2", Parser.parseTikTokHtmlOrJson("""{"itemInfo":{"itemStruct":{"video":{"playAddr":"https:\/\/cdn.test\/t.mp4?a=1\u0026b=2"}}}}"""))
        assertEquals("https://cdn.test/download", Parser.parseTikTokHtmlOrJson("""{"downloadAddr":"https://cdn.test/download"}"""))
    }
    @Test fun instagramJsonAndHtml() {
        assertEquals("https://cdn.test/i.mp4", Parser.parseInstagramHtmlOrJson("""{"graphql":{"shortcode_media":{"video_url":"https://cdn.test/i.mp4"}}}"""))
        assertEquals("https://cdn.test/i.mp4?a=1&b=2", Parser.parseInstagramHtmlOrJson("""<meta property="og:video" content="https://cdn.test/i.mp4?a=1&amp;b=2">"""))
    }
    @Test fun redditListingJsonAndMissingMedia() {
        val fixture = """[{"data":{"children":[{"data":{"secure_media":{"reddit_video":{"fallback_url":"https://v.redd.it/id/DASH_720.mp4","dash_url":"https://v.redd.it/id/DASHPlaylist.mpd"}}}}]}}]"""
        assertEquals("https://v.redd.it/id/DASH_720.mp4" to "https://v.redd.it/id/DASHPlaylist.mpd", Parser.parseRedditJson(fixture))
        assertEquals(null to null, Parser.parseRedditJson("{}"))
        assertEquals(null to null, Parser.parseRedditJson("broken"))
    }
    @Test fun facebookOgVideo() {
        assertEquals("https://cdn.test/fb.mp4", Parser.parseFacebookHtml("""<html><meta property="og:video" content="https://cdn.test/fb.mp4"></html>"""))
        assertEquals("https://cdn.test/hd", Parser.parseFacebookHtml("""{"browser_native_hd_url":"https://cdn.test/hd"}"""))
    }
    @Test fun twitterSyndicationAndPinterest() {
        assertEquals("https://cdn.test/x.mp4", Parser.parseTwitterJsonOrHtml("""{"video":{"variants":[{"type":"video/mp4","src":"https://cdn.test/x.mp4"}]}}"""))
        assertEquals("https://cdn.test/playback", Parser.parseTwitterJsonOrHtml("""{"playbackUrl":"https://cdn.test/playback"}"""))
        assertEquals("https://cdn.test/p.mp4", Parser.parsePinterestHtmlOrJson("""<script type="application/ld+json">{"contentUrl":"https://cdn.test/p.mp4"}</script>"""))
        assertEquals("https://cdn.test/pin", Parser.parsePinterestHtmlOrJson("""{"videos":[{"url":"https://cdn.test/pin"}]}"""))
    }
    @Test fun absentOrNonHttpMediaReturnsNull() {
        val parsers = listOf(Parser::parseTikTokHtmlOrJson, Parser::parseInstagramHtmlOrJson, Parser::parseFacebookHtml, Parser::parseTwitterJsonOrHtml, Parser::parsePinterestHtmlOrJson)
        parsers.forEach { parse ->
            listOf("", "<html>login required</html>", "{}", """{"contentUrl":"javascript:alert(1)"}""").forEach { assertNull(parse(it)) }
        }
    }
    @Test fun redditJsonUrlPreservesQueryParamsAndFragments() {
        assertEquals(
            "https://www.reddit.com/r/videos/comments/abc/post.json?utm_source=share#top",
            Parser.buildRedditJsonUrl("https://www.reddit.com/r/videos/comments/abc/post/?utm_source=share#top"),
        )
        assertEquals(
            "https://www.reddit.com/r/videos/comments/abc/post.json?context=3",
            Parser.buildRedditJsonUrl("https://www.reddit.com/r/videos/comments/abc/post.json?context=3"),
        )
    }

    @Test fun tiktokRehydrationScriptAndUnicodeEscapes() {
        val html = """
            <html><head><script id="__UNIVERSAL_DATA_FOR_REHYDRATION__" type="application/json">
            {"__DEFAULT_SCOPE__":{"webapp.video-detail":{"itemInfo":{"itemStruct":{"video":{"playAddr":"https:\u002F\u002Fv16-webapp-prime.tiktok.com\u002Fvideo\u002Ftos\u002Fclip\u002F?a=1988\u0026mime_type=video_mp4"}}}}}}
            </script></head></html>
        """.trimIndent()
        assertEquals(
            "https://v16-webapp-prime.tiktok.com/video/tos/clip/?a=1988&mime_type=video_mp4",
            Parser.parseTikTokHtmlOrJson(html),
        )
    }

    @Test fun instagramEmbedEscapedJsonAndUrlBuilders() {
        val html = """<script>require("TimeSlice").guard({"video_url":"https:\/\/instagram.fcai1-2.fna.fbcdn.net\/o1\/v\/reel.mp4?_nc_cat=101\u0026oe=123"});</script>"""
        assertEquals("https://instagram.fcai1-2.fna.fbcdn.net/o1/v/reel.mp4?_nc_cat=101&oe=123", Parser.parseInstagramHtmlOrJson(html))

        assertEquals(
            listOf(
                "https://www.instagram.com/reel/DgRxtvDB1yD/embed/captioned/",
                "https://www.instagram.com/p/DgRxtvDB1yD/embed/captioned/",
                "https://www.instagram.com/reel/DgRxtvDB1yD/?igsh=abc",
            ),
            Parser.buildInstagramEmbedUrls("https://www.instagram.com/reel/DgRxtvDB1yD/?igsh=abc"),
        )
        assertEquals(
            listOf("https://www.instagram.com/share/v/xyz/"),
            Parser.buildInstagramEmbedUrls("https://www.instagram.com/share/v/xyz/"),
        )
    }

    @Test fun facebookPrefersHdOverSdInHtml() {
        val html = """<html><script>var data={"browser_native_sd_url":"https:\/\/video.fbcdn.net\/sd.mp4?a=1\u0026b=2","browser_native_hd_url":"https:\/\/video.fbcdn.net\/hd.mp4?a=1\u0026b=2"};</script></html>"""
        assertEquals("https://video.fbcdn.net/hd.mp4?a=1&b=2", Parser.parseFacebookHtml(html))
    }

    @Test fun twitterPicksHighestBitrateMp4VariantAndComputesToken() {
        val json = """
            {"mediaDetails":[{"video_info":{"variants":[
              {"content_type":"application/x-mpegURL","url":"https://video.twimg.com/clip.m3u8"},
              {"bitrate":432000,"content_type":"video/mp4","url":"https://video.twimg.com/low.mp4"},
              {"bitrate":2176000,"content_type":"video/mp4","url":"https://video.twimg.com/high.mp4"}
            ]}}]}
        """.trimIndent()
        assertEquals("https://video.twimg.com/high.mp4", Parser.parseTwitterJsonOrHtml(json))
        assertTrue(Parser.computeTwitterSyndicationToken("1629112594366197761").isNotBlank())
    }

    @Test fun extractsPublicPhotosAcrossAllPlatformsWithoutLogin() {
        val igEmbed = """<html><img class="EmbeddedMediaImage" src="https://instagram.fcai1-2.fna.fbcdn.net/v/photo.jpg?_nc_cat=101&amp;oe=ABC" /></html>"""
        assertEquals(
            "https://instagram.fcai1-2.fna.fbcdn.net/v/photo.jpg?_nc_cat=101&oe=ABC",
            Parser.parseInstagramImageHtmlOrJson(igEmbed),
        )

        val ttSlideshow = """
            <script id="__UNIVERSAL_DATA_FOR_REHYDRATION__" type="application/json">
            {"__DEFAULT_SCOPE__":{"webapp.video-detail":{"itemInfo":{"itemStruct":{"imagePost":{"images":[{"imageURL":{"urlList":["https://p16-sign.tiktokcdn-us.com/tos-useast5/slide1.jpeg?x=1"]}}]}}}}}}
            </script>
        """.trimIndent()
        assertEquals("https://p16-sign.tiktokcdn-us.com/tos-useast5/slide1.jpeg?x=1", Parser.parseTikTokImageHtmlOrJson(ttSlideshow))

        val fbPhoto = """{"viewer_image":{"height":1080,"width":1080,"uri":"https:\/\/scontent.xx.fbcdn.net\/v\/t39.30808-6\/photo.jpg?a=1\u0026b=2"}}"""
        assertEquals("https://scontent.xx.fbcdn.net/v/t39.30808-6/photo.jpg?a=1&b=2", Parser.parseFacebookImageHtml(fbPhoto))

        val twPhoto = """{"photos":[{"url":"https://pbs.twimg.com/media/BhxWutnCEAAtEQ6.jpg"}]}"""
        assertEquals("https://pbs.twimg.com/media/BhxWutnCEAAtEQ6.jpg", Parser.parseTwitterImageJsonOrHtml(twPhoto))

        val pinCssPolluted = """.btn{background:url(https://i.pinimg.com/originals/d5/3b/01/d53b014d86a6b6761bf649a0ed813c2b.png)}.x{}"""
        assertEquals("https://i.pinimg.com/originals/d5/3b/01/d53b014d86a6b6761bf649a0ed813c2b.png", Parser.parsePinterestImageHtmlOrJson(pinCssPolluted))

        val redditPhoto = """[{"data":{"children":[{"data":{"url_overridden_by_dest":"https://i.redd.it/sample123.jpg"}}]}}]"""
        assertEquals("https://i.redd.it/sample123.jpg", Parser.parseRedditImageJsonOrHtml(redditPhoto))
    }
}
