package com.reelkit.app.tools

import android.net.Uri
import androidx.compose.runtime.Composable
import com.reelkit.app.di.AppContainer
import com.reelkit.app.ui.navigation.ReelKitRoute

@Composable
fun StatusSplitterScreen(container: AppContainer, initialUri: Uri?, onBack: () -> Unit) =
    StudioToolScreen(ReelKitRoute.StatusSplitter, container, initialUri, onBack)

@Composable
fun VideoCompressorScreen(container: AppContainer, initialUri: Uri?, onBack: () -> Unit) =
    StudioToolScreen(ReelKitRoute.VideoCompressor, container, initialUri, onBack)

@Composable
fun AudioExtractorScreen(container: AppContainer, initialUri: Uri?, onBack: () -> Unit) =
    StudioToolScreen(ReelKitRoute.AudioExtractor, container, initialUri, onBack)

@Composable
fun VerticalBlurScreen(container: AppContainer, initialUri: Uri?, onBack: () -> Unit) =
    StudioToolScreen(ReelKitRoute.VerticalBlur, container, initialUri, onBack)

@Composable
fun QuickEditScreen(container: AppContainer, initialUri: Uri?, onBack: () -> Unit) =
    StudioToolScreen(ReelKitRoute.QuickEdit, container, initialUri, onBack)

@Composable
fun FrameGrabberScreen(container: AppContainer, initialUri: Uri?, onBack: () -> Unit) =
    StudioToolScreen(ReelKitRoute.FrameGrabber, container, initialUri, onBack)
