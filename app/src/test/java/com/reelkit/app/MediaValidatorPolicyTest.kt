package com.reelkit.app

import com.reelkit.app.media.MediaValidator
import org.junit.Assert.*
import org.junit.Test

class MediaValidatorPolicyTest {
    @Test fun allowsSmallFilesWhenDiskHasEnoughForFileEvenBelow16Mb() {
        assertTrue(MediaValidator.hasEnoughSpace(availableBytes = 4L * 1024 * 1024, requiredBytes = 1L * 1024 * 1024))
        assertFalse(MediaValidator.hasEnoughSpace(availableBytes = 500_000L, requiredBytes = 1L * 1024 * 1024))
    }

    @Test fun budgetsInputPlusEstimatedOutputSize() {
        assertTrue(MediaValidator.hasEnoughSpaceForOutput(availableBytes = 25L * 1024 * 1024, inputSizeBytes = 15L * 1024 * 1024, estimatedOutputBytes = 10L * 1024 * 1024))
        assertFalse(MediaValidator.hasEnoughSpaceForOutput(availableBytes = 20L * 1024 * 1024, inputSizeBytes = 15L * 1024 * 1024, estimatedOutputBytes = 10L * 1024 * 1024))
    }
}
