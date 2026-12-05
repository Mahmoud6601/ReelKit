package com.reelkit.app

import com.reelkit.app.links.ExtractedMediaKind
import com.reelkit.app.links.LinkPlatform
import com.reelkit.app.links.ProfileMediaExtractor
import com.reelkit.app.links.ProfileSection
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
        assertEquals("https://pbs.twimg.com/media/BhxWutnCEAAtEQ6.jpg?name=orig", Parser.parseTwitterImageJsonOrHtml(twPhoto))

        val pinCssPolluted = """.btn{background:url(https://i.pinimg.com/originals/d5/3b/01/d53b014d86a6b6761bf649a0ed813c2b.png)}.x{}"""
        assertEquals("https://i.pinimg.com/originals/d5/3b/01/d53b014d86a6b6761bf649a0ed813c2b.png", Parser.parsePinterestImageHtmlOrJson(pinCssPolluted))

        val redditPhoto = """[{"data":{"children":[{"data":{"url_overridden_by_dest":"https://i.redd.it/sample123.jpg"}}]}}]"""
        assertEquals("https://i.redd.it/sample123.jpg", Parser.parseRedditImageJsonOrHtml(redditPhoto))
    }

    @Test fun qualityLaddersPickHighestResolutionAcrossPlatforms() {
        // Facebook DASH picks 1096x1078 + audio/mp4 even when nested "segments":[...] arrays appear inside each representation
        val fbDash = """{"representations":[
            {"representation_id":"1v","mime_type":"video/mp4","codecs":"av01","base_url":"https://video.fbcdn.net/720.mp4","bandwidth":150000,"width":732,"height":720,"segments":[{"start":0,"end":826}]},
            {"representation_id":"2v","mime_type":"video/mp4","codecs":"av01","base_url":"https://video.fbcdn.net/1080.mp4","bandwidth":420000,"width":1096,"height":1078,"segments":[{"start":0,"end":826}]},
            {"representation_id":"3a","mime_type":"audio/mp4","codecs":"mp4a.40.5","base_url":"https://video.fbcdn.net/audio.mp4","bandwidth":55000,"width":0,"height":0,"segments":[{"start":0,"end":826}]}
        ]}"""
        val dash = Parser.parseFacebookBestDash(fbDash)
        assertNotNull(dash)
        assertEquals("https://video.fbcdn.net/1080.mp4", dash!!.first)
        assertEquals("https://video.fbcdn.net/audio.mp4", dash.second)
        assertEquals("1080p Full HD", dash.third)

        // Instagram srcset picks 1080w over 480w and 320w
        val igSrcset = """<img class="EmbeddedMediaImage" srcset="https://cdn.test/320.jpg 320w, https://cdn.test/1080.jpg 1080w, https://cdn.test/480.jpg 480w" src="https://cdn.test/320.jpg" />"""
        assertEquals("https://cdn.test/1080.jpg", Parser.parseInstagramImageHtmlOrJson(igSrcset))

        // Twitter variants sort by pixel area (1920x1080) over 640x360
        val twJson = """{"video_info":{"variants":[
            {"bitrate":5000000,"content_type":"video/mp4","url":"https://video.twimg.com/ext_tw_video/1/pu/vid/640x360/low.mp4"},
            {"bitrate":2176000,"content_type":"video/mp4","url":"https://video.twimg.com/ext_tw_video/1/pu/vid/1920x1080/fullhd.mp4"}
        ]}}"""
        val twBest = Parser.parseTwitterBestVideo(twJson)
        assertEquals("https://video.twimg.com/ext_tw_video/1/pu/vid/1920x1080/fullhd.mp4", twBest?.first)
        assertEquals("1080p Full HD", twBest?.second)

        // Multi-photo tweet returns all photos upgraded to ?name=orig
        val twMulti = """{"photos":[
            {"url":"https://pbs.twimg.com/media/A1.jpg","width":1200,"height":1600},
            {"url":"https://pbs.twimg.com/media/B2.jpg","width":2048,"height":1152}
        ]}"""
        val items = Parser.parseTwitterAllImages(twMulti)
        assertEquals(2, items.size)
        assertEquals("https://pbs.twimg.com/media/A1.jpg?name=orig", items[0].mediaUrl)
        assertEquals("https://pbs.twimg.com/media/B2.jpg?name=orig", items[1].mediaUrl)

        // TikTok bitrateInfo picks 1080x1920 over 540x960
        val ttJson = """{"bitrateInfo":[
            {"Bitrate":600000,"CodecType":"h264","PlayAddr":{"Width":540,"Height":960,"UrlList":["https://cdn.tiktok.com/540.mp4"]}},
            {"Bitrate":1800000,"CodecType":"h264","PlayAddr":{"Width":1080,"Height":1920,"UrlList":["https://cdn.tiktok.com/1080.mp4"]}}
        ]}"""
        val ttBest = Parser.parseTikTokBestVideo(ttJson)
        assertEquals("https://cdn.tiktok.com/1080.mp4", ttBest?.first)
        assertEquals("1080p Full HD", ttBest?.second)
    }

    @Test fun profileDetectionAndExtractionSupportIgStoriesHighlightsAndTikTok() {
        val igProf = ProfileMediaExtractor.detectProfileTarget("https://www.instagram.com/instagram/", LinkPlatform.INSTAGRAM)
        assertEquals("instagram", igProf?.username)
        assertEquals(ProfileSection.AVATAR, igProf?.initialSection)

        val igStory = ProfileMediaExtractor.detectProfileTarget("https://www.instagram.com/stories/instagram/123/", LinkPlatform.INSTAGRAM)
        assertEquals(ProfileSection.STORIES, igStory?.initialSection)

        val igHighlight = ProfileMediaExtractor.detectProfileTarget("https://www.instagram.com/stories/highlights/17890/", LinkPlatform.INSTAGRAM)
        assertEquals(ProfileSection.HIGHLIGHTS, igHighlight?.initialSection)
        assertEquals("highlight:17890", igHighlight?.directHighlightId)

        assertNull(ProfileMediaExtractor.detectProfileTarget("https://www.instagram.com/reel/DgRxtvDB1yD/", LinkPlatform.INSTAGRAM))
        assertNull(ProfileMediaExtractor.detectProfileTarget("https://youtu.be/abc", LinkPlatform.INSTAGRAM))

        val ttProf = ProfileMediaExtractor.detectProfileTarget("https://www.tiktok.com/@creator.name", LinkPlatform.TIKTOK)
        assertEquals("creator.name", ttProf?.username)

        val authJson = """{"data":{"user":{"id":"99","username":"alice","full_name":"Alice","profile_pic_url_hd":"https://cdn.test/hd_avatar.jpg","edge_owner_to_timeline_media":{"edges":[{"node":{"shortcode":"ABC1234","is_video":true,"display_url":"https://cdn.test/p.jpg","dimensions":{"width":1080,"height":1920}}}]}}}}"""
        val (uid, bundle) = ProfileMediaExtractor.parseInstagramAuthProfileJson(authJson, "alice", "sessionid=xyz")
        assertEquals("99", uid)
        assertEquals("https://cdn.test/hd_avatar.jpg", bundle?.avatarUrl)
        assertEquals(1, bundle?.posts?.size)
        assertEquals(ExtractedMediaKind.VIDEO, bundle?.posts?.first()?.mediaKind)

        val embedHtml = """{"full_name":"Instagram","profile_pic_url":"https:\/\/scontent.cdninstagram.com\/v\/t51\/a_s150x150.jpg","graphql_media":[{"shortcode_media":{"shortcode":"DgdXP7MBPFz","is_video":true,"dimensions":{"height":1920,"width":1080},"display_url":"https:\/\/instagram.fbcdn.net\/v\/thumb.jpg"}}]}"""
        val pubBundle = ProfileMediaExtractor.parseInstagramPublicEmbedProfile(embedHtml, "instagram")
        assertNotNull(pubBundle)
        assertEquals("https://scontent.cdninstagram.com/v/t51/a_s150x150.jpg", pubBundle?.avatarUrl)
        assertEquals(1, pubBundle?.posts?.size)
        assertEquals("1080p Full HD", pubBundle?.posts?.first()?.qualityLabel)
    }
}
