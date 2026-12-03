package com.reelkit.app.ui.navigation

sealed class ReelKitRoute(val path: String) {
    data object Home : ReelKitRoute("home")
    data object Tools : ReelKitRoute("tools")
    data object Library : ReelKitRoute("library")
    data object Vault : ReelKitRoute("vault")
    data object Settings : ReelKitRoute("settings")
    data object LinkSaver : ReelKitRoute("tool/link-saver")
    data object StatusSplitter : ReelKitRoute("tool/status-splitter")
    data object VideoCompressor : ReelKitRoute("tool/video-compressor")
    data object AudioExtractor : ReelKitRoute("tool/audio-extractor")
    data object VerticalBlur : ReelKitRoute("tool/vertical-blur")
    data object QuickEdit : ReelKitRoute("tool/quick-edit")
    data object FrameGrabber : ReelKitRoute("tool/frame-grabber")
    data object StatusSaver : ReelKitRoute("tool/status-saver")
    data object StickerMaker : ReelKitRoute("tool/sticker-maker")
    data object VoiceTools : ReelKitRoute("tool/voice-tools")
}
