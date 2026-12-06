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
                "https://www.instagram.com/reel/DgRxtvDB1yD/",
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
        val dash = Parser.parseFacebookBestDash(fbDash, sdkInt = 34)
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

    @Test fun doubleEscapesDoNotLeaveBackslashesInSignedUrls() {
        assertEquals("https://cdn.test/v.mp4?a=1&b=2/c=d?q=%<>" , Parser.unescapeUrl("""https:\\/\\/cdn.test/v.mp4?a=1\\u0026b=2\\u002Fc\\u003Dd\\u003Fq\\u003D\\u0025\\u003C\\u003E"""))
    }

    @Test fun contextJsonAndDataSjsCarryInstagramDash() {
        val manifest = """<MPD><Period><AdaptationSet mimeType="video/mp4"><Representation codecs="avc1.640028" width="1080" height="1920" bandwidth="5000000"><BaseURL>https://cdn.test/1080.mp4?a=1&amp;b=2</BaseURL></Representation><Representation codecs="vp09" width="2160" height="3840"><BaseURL>https://cdn.test/vp9.mp4</BaseURL></Representation></AdaptationSet><AdaptationSet mimeType="audio/mp4"><Representation codecs="mp4a.40.42" bandwidth="256000"><BaseURL>https://cdn.test/xhe.m4a</BaseURL></Representation><Representation codecs="mp4a.40.2" bandwidth="128000"><BaseURL>https://cdn.test/aac.m4a</BaseURL></Representation></AdaptationSet></Period></MPD>"""
        val payload = kotlinx.serialization.json.buildJsonObject { put("video_dash_manifest", kotlinx.serialization.json.JsonPrimitive(manifest)) }.toString()
        val wrapped = kotlinx.serialization.json.buildJsonObject { put("contextJSON", kotlinx.serialization.json.JsonPrimitive(payload)) }
        val body = "<script type=\"application/json\" data-sjs>$wrapped</script>"
        val dash = Parser.parseFacebookBestDash(body)
        assertEquals("https://cdn.test/1080.mp4?a=1&b=2", dash?.first)
        assertEquals("https://cdn.test/aac.m4a", dash?.second)
        assertEquals("1080p Full HD", dash?.third)
    }

    @Test fun instagramV1CarouselUsesOriginalImagesAndHighestVideoType() {
        val body = """<script type="application/json" data-sjs>{"items":[{"carousel_media":[{"image_versions2":{"candidates":[{"width":150,"height":150,"url":"https://cdn.test/small.jpg"},{"width":2000,"height":3000,"url":"https://cdn.test/original.jpg"}]}},{"video_versions":[{"type":102,"url":"https://cdn.test/low.mp4"},{"type":101,"url":"https://cdn.test/high.mp4"},{"type":103,"url":"https://cdn.test/mid.mp4"}]}]}]}</script>"""
        val items = Parser.parseInstagramCarouselItems(body, "sessionid=test")
        assertEquals(2, items.size)
        assertEquals("https://cdn.test/original.jpg", items[0].mediaUrl)
        assertEquals("https://cdn.test/high.mp4", items[1].mediaUrl)
        assertEquals(ExtractedMediaKind.VIDEO, items[1].mediaKind)
    }

    @Test fun gatedVideoPathsRequireSnifferInsteadOfThumbnail() {
        listOf("/reel/abc", "/reels/abc", "/tv/abc", "/video/1", "/videos/1", "/watch?v=1", "/share/v/1", "/share/r/1").forEach {
            assertTrue(it, Parser.isDefinitelyVideoUrl("https://www.facebook.com$it", LinkPlatform.FACEBOOK))
        }
        assertTrue(Parser.isDefinitelyVideoUrl("https://fb.watch/abc", LinkPlatform.FACEBOOK))
        assertTrue(Parser.isDefinitelyVideoUrl("https://v.redd.it/abc", LinkPlatform.REDDIT))
        assertFalse(Parser.isDefinitelyVideoUrl("https://instagram.com/p/abc", LinkPlatform.INSTAGRAM))
    }

    @Test fun tiktokMissingDimensionsInferGearBeforeCodecPreference() {
        val body = """{"bitrateInfo":[{"GearName":"normal_540_h264","Bitrate":9000000,"CodecType":"h264","PlayAddr":{"Width":0,"Height":0,"UrlList":["https://cdn.test/540.mp4"]}},{"GearName":"normal_1080_h265","Bitrate":1000000,"CodecType":"hevc","PlayAddr":{"UrlList":["https://cdn.test/1080.mp4"]}}]}"""
        assertEquals("https://cdn.test/1080.mp4" to "1080p Full HD", Parser.parseTikTokBestVideo(body))
    }

    @Test fun allPlatformProfilesExcludePostAndServicePaths() {
        val profiles = mapOf(LinkPlatform.INSTAGRAM to "https://instagram.com/alice/reels/", LinkPlatform.TIKTOK to "https://tiktok.com/@alice", LinkPlatform.X_TWITTER to "https://x.com/alice", LinkPlatform.REDDIT to "https://reddit.com/u/alice", LinkPlatform.PINTEREST to "https://pinterest.com/alice/", LinkPlatform.FACEBOOK to "https://facebook.com/alice")
        profiles.forEach { (platform, url) -> assertEquals(url, "alice", ProfileMediaExtractor.detectProfileTarget(url, platform)?.username) }
        mapOf(LinkPlatform.X_TWITTER to listOf("i", "explore", "home", "search", "hashtag", "alice/status/123"), LinkPlatform.REDDIT to listOf("r/pics", "comments/1", "s/1"), LinkPlatform.PINTEREST to listOf("pin/1", "search", "ideas"), LinkPlatform.FACEBOOK to listOf("share/1", "reels", "watch", "videos", "groups", "story.php")).forEach { (platform, paths) ->
            paths.forEach { path -> val host = profiles.getValue(platform).substringBefore("/alice").substringBefore("/u/"); assertNull(path, ProfileMediaExtractor.detectProfileTarget("$host/$path", platform)) }
        }
        assertNotNull(ProfileMediaExtractor.detectProfileTarget("https://instagram.com/alice/tagged/", LinkPlatform.INSTAGRAM))
        val target = ProfileMediaExtractor.detectProfileTarget("https://instagram.com/stories/highlights/123/", LinkPlatform.INSTAGRAM)!!
        val bundle = ProfileMediaExtractor.unauthenticatedHighlight(target)!!
        assertEquals("highlight:123", bundle.directHighlightId)
        assertTrue(bundle.storiesRequireLogin && bundle.highlightsRequireLogin)
        assertFalse(bundle.isLoggedIn)
    }

    @Test fun muxerPreservesBFramesAndRejectsDuplicateAudioTimestamps() {
        val muxer = com.reelkit.app.links.FastMp4Muxer
        assertTrue(muxer.shouldWriteSample(100, 1000, 3000, true))
        assertTrue(muxer.shouldWriteSample(100, 3000, 3000, true))
        assertFalse(muxer.shouldWriteSample(100, 3000, 3000, false))
        assertFalse(muxer.shouldWriteSample(100, -1, 3000, true))
        assertFalse(muxer.shouldWriteSample(0, 4000, 3000, true))
        assertTrue(muxer.shouldWriteSample(100, 4000, 3000, false))
    }

    @Test fun photoPickerAndCollectionUrisCannotBecomeDeleteRequests() {
        val saver = com.reelkit.app.media.MediaStoreSaver
        listOf("/picker/0/com.android.providers.media.photopicker/media/123", "/external/images/media", "/external/images/media/not-an-id", "/external/images/media/1/2").forEach { assertFalse(saver.isDirectMediaStoreItem("media", it)) }
        assertFalse(saver.isDirectMediaStoreItem("other.provider", "/external/images/media/123"))
        assertTrue(saver.isDirectMediaStoreItem("media", "/external/images/media/123"))
        assertTrue(saver.isDirectMediaStoreItem("media", "/external_primary/video/media/456"))
        assertTrue(saver.isDirectMediaStoreItem("media", "/external/audio/media/789"))
    }

    @Test fun redditGalleryAndTwitterMixedMediaPreserveAllItems() {
        val reddit = """{"is_gallery":true,"gallery_data":{"items":[{"media_id":"a"},{"media_id":"b"}]},"media_metadata":{"a":{"s":{"u":"https://i.redd.it/a.jpg?a=1&amp;b=2"}},"b":{"s":{"mp4":"https://v.redd.it/b.mp4"}}}}"""
        assertEquals(2, Parser.parseSupplementalItems(reddit, LinkPlatform.REDDIT).size)
        val twitter = """{"media_extended":[{"type":"image","url":"https://pbs.twimg.com/media/a.jpg"},{"type":"video","url":"https://video.twimg.com/b.mp4","size":{"width":1920,"height":1080}}]}"""
        val items = Parser.parseSupplementalItems(twitter, LinkPlatform.X_TWITTER)
        assertEquals(2, items.size)
        assertTrue(items[0].mediaUrl.contains("name=orig"))
        assertEquals("1080p Full HD", items[1].qualityLabel)
    }

    @Test fun dashAv1RequiresApi34AndNoCompatibleHdStream() {
        val av1 = """{"representations":[{"mime_type":"video/mp4","codecs":"av01","width":2160,"height":3840,"base_url":"https://cdn.test/av1.mp4"}]}"""
        assertNull(Parser.parseFacebookBestDash(av1, sdkInt = 33))
        assertEquals("https://cdn.test/av1.mp4", Parser.parseFacebookBestDash(av1, sdkInt = 34)?.first)
        val compatible = av1.replace("}]}", """},{"mime_type":"video/mp4","codecs":"avc1.640028","width":720,"height":1280,"base_url":"https://cdn.test/avc.mp4"}]}""")
        assertEquals("https://cdn.test/avc.mp4", Parser.parseFacebookBestDash(compatible, sdkInt = 34)?.first)
    }

    @Test fun snifferPrefersHdPriorityWhenCdnOmitsLength() {
        val picker = com.reelkit.app.links.SnifferCandidatePicker
        val low = com.reelkit.app.links.SnifferCandidatePicker.MediaCandidate("https://cdn.test/sd.mp4", priority = 10)
        val high = com.reelkit.app.links.SnifferCandidatePicker.MediaCandidate("https://cdn.test/hd.mp4", priority = 100)
        assertEquals(high.url, picker.pickBest(listOf(low, high)))
        assertEquals(high.url, picker.pickBest(listOf(high, low)))
        assertEquals(low.url, picker.pickBest(listOf(high, low.copy(contentLength = 2000))))
    }

    private fun dashPost(id: String, prefix: String, bandwidth: Int = 96000): String = """{"id":"$id","representations":[{"mime_type":"video/mp4","codecs":"avc1","width":1080,"height":1920,"bandwidth":$bandwidth,"base_url":"https://cdn.test/${prefix}_video.mp4"},{"mime_type":"audio/mp4","codecs":"mp4a.40.2","bandwidth":$bandwidth,"base_url":"https://cdn.test/${prefix}_audio_${bandwidth / 1000}k.mp4"}]}"""

    @Test fun targetReelNeverBorrowsSuggestedAudio() {
        val target = dashPost("111222333", "target")
        val suggested = dashPost("999888777", "suggested", 192000)
        listOf("[$target,$suggested]", "[$suggested,$target]").forEach { body ->
            val result = Parser.parseFacebookBestDash(body, targetId = "111222333")!!
            assertEquals("https://cdn.test/target_video.mp4", result.first)
            assertEquals("https://cdn.test/target_audio_96k.mp4", result.second)
        }
        assertEquals("https://cdn.test/target_video.mp4", Parser.parseFacebookBestDash("[$target,$suggested]")?.first)
    }

    private fun mpd(prefix: String, bandwidth: Int, id: String = ""): String = """<MPD FBManifestIdentifier="$id"><Period><AdaptationSet mimeType="video/mp4"><Representation codecs="avc1" width="1080" height="1920" bandwidth="$bandwidth"><BaseURL>https://cdn.test/${prefix}_video.mp4</BaseURL></Representation></AdaptationSet><AdaptationSet mimeType="audio/mp4"><Representation codecs="mp4a.40.2" bandwidth="$bandwidth"><BaseURL>https://cdn.test/${prefix}_audio.mp4</BaseURL></Representation></AdaptationSet></Period></MPD>"""

    @Test fun anonymousManifestsKeepFirstPostAndItsOwnAudio() {
        val body = mpd("first", 96000) + mpd("second", 192000)
        val result = Parser.parseFacebookBestDash(body, targetId = "unknown")!!
        assertEquals("https://cdn.test/first_video.mp4", result.first)
        assertEquals("https://cdn.test/first_audio.mp4", result.second)
        assertEquals("https://cdn.test/second_video.mp4", Parser.parseFacebookBestDash(mpd("first", 96000) + mpd("second", 192000, "wanted"), targetId = "wanted")?.first)
    }

    @Test fun looseAdaptationSetsCannotContributeAudio() {
        val body = mpd("first", 96000) + """<AdaptationSet mimeType="audio/mp4"><Representation codecs="mp4a.40.2" bandwidth="999999"><BaseURL>https://cdn.test/unrelated.mp4</BaseURL></Representation></AdaptationSet>"""
        assertEquals("https://cdn.test/first_audio.mp4", Parser.parseFacebookBestDash(body)?.second)
    }

    @Test fun instagramShortcodeScopesProgressiveAndDash() {
        val target = """{"shortcode":"ABC_xyz","video_versions":[{"width":720,"height":1280,"url":"https://cdn.test/target.mp4"}],"video_url":"https://cdn.test/target.mp4","dash":${dashPost("12", "target")}}"""
        val other = """{"shortcode":"OTHER","video_versions":[{"width":2160,"height":3840,"url":"https://cdn.test/other.mp4"}],"video_url":"https://cdn.test/other.mp4","dash":${dashPost("99", "other", 192000)}}"""
        val body = "[$other,$target]"
        assertEquals("https://cdn.test/target.mp4", Parser.parseInstagramBestVideo(body, "ABC_xyz")?.first)
        assertEquals("https://cdn.test/target.mp4", Parser.progressiveFallback(body, LinkPlatform.INSTAGRAM, "ABC_xyz"))
        assertEquals("https://cdn.test/target_video.mp4", Parser.parseFacebookBestDash(body, targetId = "ABC_xyz")?.first)
        assertEquals("https://cdn.test/target.mp4", Parser.parseInstagramBestVideo("[$target,$other]", "missing")?.first)
    }

    @Test fun postIdsComeFromUrlOrCanonicalMetadata() {
        listOf("reel/111222333", "reels/111222333", "videos/111222333", "watch?v=111222333", "story.php?story_fbid=111222333", "photo?fbid=111222333").forEach {
            assertEquals("111222333", Parser.extractTargetPostId("https://facebook.com/$it", platform = LinkPlatform.FACEBOOK))
        }
        assertEquals("ABC_xyz", Parser.extractTargetPostId("https://instagram.com/reel/ABC_xyz/embed", platform = LinkPlatform.INSTAGRAM))
        assertEquals("ABC_xyz", Parser.extractTargetPostId("https://instagram.com/reel/embed", """<meta property="og:url" content="https://instagram.com/p/ABC_xyz/">""", LinkPlatform.INSTAGRAM))
        assertNull(Parser.extractTargetPostId("https://instagram.com/alice", platform = LinkPlatform.INSTAGRAM))
    }

    @Test fun jsonOwnerPairsSiblingAudioAndSkipsIncompatibleGroups() {
        val first = dashPost("first", "first").replace("avc1", "vp09")
        val target = """{"code":"target","container":{"representations":[{"mime_type":"video/mp4","codecs":"avc1","width":720,"height":1280,"base_url":"https://cdn.test/video.mp4"}],"audio_representations":[{"mime_type":"audio/mp4","codecs":"mp4a.40.2","base_url":"https://cdn.test/audio.mp4"}]}}"""
        val result = Parser.parseFacebookBestDash("[$first,$target]", targetId = "target")!!
        assertEquals("https://cdn.test/video.mp4", result.first)
        assertEquals("https://cdn.test/audio.mp4", result.second)
    }

    @Test fun videoOnlyPrimaryDoesNotBorrowSuggestedAudio() {
        val primary = """{"representations":[{"mime_type":"video/mp4","codecs":"avc1","width":720,"height":1280,"base_url":"https://cdn.test/primary.mp4"}]}"""
        val result = Parser.parseFacebookBestDash("[$primary,${dashPost("suggested", "suggested")}]", targetId = "unknown")!!
        assertEquals("https://cdn.test/primary.mp4", result.first)
        assertNull(result.second)
    }

    @Test fun jsonManifestUsesAncestorShortcodeAndDeduplicatesInlineMpd() {
        val manifest = mpd("target", 96000)
        val json = kotlinx.serialization.json.buildJsonObject {
            put("shortcode", kotlinx.serialization.json.JsonPrimitive("target"))
            put("video", kotlinx.serialization.json.buildJsonObject { put("video_dash_manifest", kotlinx.serialization.json.JsonPrimitive(manifest)) })
        }
        val body = mpd("suggested", 192000) + "<script>$json</script>" + manifest
        assertEquals("https://cdn.test/target_audio.mp4", Parser.parseFacebookBestDash(body, targetId = "target")?.second)
    }
}
