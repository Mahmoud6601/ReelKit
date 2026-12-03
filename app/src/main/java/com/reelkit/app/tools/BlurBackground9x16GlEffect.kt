package com.reelkit.app.tools

import android.content.Context
import android.opengl.GLES20
import androidx.media3.common.VideoFrameProcessingException
import androidx.media3.common.util.GlProgram
import androidx.media3.common.util.GlUtil
import androidx.media3.common.util.Size
import androidx.media3.effect.BaseGlShaderProgram
import androidx.media3.effect.GlEffect
import androidx.media3.effect.GlShaderProgram

enum class VerticalBackgroundStyle {
    BLURRED_VIDEO,
    DARK_SOLID,
    CORAL_VIOLET_GRADIENT,
}

/** Builds a 9:16 canvas with a crisp, centered aspect-fit source over a styled background. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class BlurBackground9x16GlEffect(
    private val outputWidth: Int,
    private val style: VerticalBackgroundStyle,
) : GlEffect {
    init {
        require(outputWidth == 720 || outputWidth == 1080) { "Output width must be 720 or 1080" }
    }

    override fun toGlShaderProgram(context: Context, useHdr: Boolean): GlShaderProgram = try {
        BlurBackgroundShaderProgram(useHdr, outputWidth, style)
    } catch (error: GlUtil.GlException) {
        throw VideoFrameProcessingException(error)
    }

    private class BlurBackgroundShaderProgram(
        useHdr: Boolean,
        private val outputWidth: Int,
        style: VerticalBackgroundStyle,
    ) : BaseGlShaderProgram(useHdr, /* texturePoolCapacity= */ 1) {
        private val outputHeight = outputWidth * 16 / 9
        private val glProgram = GlProgram(VERTEX_SHADER, FRAGMENT_SHADER)
        private var foregroundBounds = floatArrayOf(0f, 0f, 1f, 1f)
        private var backgroundScale = floatArrayOf(1f, 1f)
        private var backgroundOffset = floatArrayOf(0f, 0f)
        private var blurStep = floatArrayOf(0f, 0f)
        private val styleId = style.ordinal

        override fun configure(inputWidth: Int, inputHeight: Int): Size {
            val safeWidth = inputWidth.coerceAtLeast(1)
            val safeHeight = inputHeight.coerceAtLeast(1)
            val sourceAspect = safeWidth.toFloat() / safeHeight
            val canvasAspect = outputWidth.toFloat() / outputHeight

            val foregroundWidth: Float
            val foregroundHeight: Float
            if (sourceAspect >= canvasAspect) {
                foregroundWidth = 1f
                foregroundHeight = canvasAspect / sourceAspect
            } else {
                foregroundWidth = sourceAspect / canvasAspect
                foregroundHeight = 1f
            }
            foregroundBounds = floatArrayOf(
                (1f - foregroundWidth) * 0.5f,
                (1f - foregroundHeight) * 0.5f,
                (1f + foregroundWidth) * 0.5f,
                (1f + foregroundHeight) * 0.5f,
            )

            if (sourceAspect >= canvasAspect) {
                val visibleWidth = canvasAspect / sourceAspect
                backgroundScale = floatArrayOf(visibleWidth, 1f)
                backgroundOffset = floatArrayOf((1f - visibleWidth) * 0.5f, 0f)
            } else {
                val visibleHeight = sourceAspect / canvasAspect
                backgroundScale = floatArrayOf(1f, visibleHeight)
                backgroundOffset = floatArrayOf(0f, (1f - visibleHeight) * 0.5f)
            }
            blurStep = floatArrayOf(14f / safeWidth, 14f / safeHeight)
            return Size(outputWidth, outputHeight)
        }

        override fun drawFrame(inputTexId: Int, presentationTimeUs: Long) {
            try {
                glProgram.use()
                glProgram.setSamplerTexIdUniform("uTexSampler", inputTexId, 0)
                glProgram.setIntUniform("uStyle", styleId)
                glProgram.setFloatsUniform("uForegroundBounds", foregroundBounds)
                glProgram.setFloatsUniform("uBackgroundScale", backgroundScale)
                glProgram.setFloatsUniform("uBackgroundOffset", backgroundOffset)
                glProgram.setFloatsUniform("uBlurStep", blurStep)
                glProgram.setBufferAttribute("aFramePosition", GlUtil.getNormalizedCoordinateBounds(), 4)
                glProgram.setBufferAttribute("aTexCoords", GlUtil.getTextureCoordinateBounds(), 4)
                glProgram.bindAttributesAndUniforms()
                GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
                GlUtil.checkGlError()
            } catch (error: GlUtil.GlException) {
                throw VideoFrameProcessingException(error, presentationTimeUs)
            }
        }

        override fun release() {
            try {
                super.release()
            } finally {
                try {
                    glProgram.delete()
                } catch (error: GlUtil.GlException) {
                    throw VideoFrameProcessingException(error)
                }
            }
        }

        companion object {
            private val VERTEX_SHADER = """
                #version 100
                attribute vec4 aFramePosition;
                attribute vec4 aTexCoords;
                varying mediump vec2 vTexCoord;
                void main() {
                    gl_Position = aFramePosition;
                    vTexCoord = aTexCoords.xy;
                }
            """.trimIndent()

            private val FRAGMENT_SHADER = """
                #version 100
                precision mediump float;
                uniform sampler2D uTexSampler;
                uniform int uStyle;
                uniform vec4 uForegroundBounds;
                uniform vec2 uBackgroundScale;
                uniform vec2 uBackgroundOffset;
                uniform vec2 uBlurStep;
                varying mediump vec2 vTexCoord;

                vec3 blurredBackground(vec2 uv) {
                    vec2 r = uBlurStep;
                    vec3 color = texture2D(uTexSampler, uv).rgb * 0.16;
                    color += texture2D(uTexSampler, uv + r * vec2( 0.45, 0.00)).rgb * 0.10;
                    color += texture2D(uTexSampler, uv + r * vec2(-0.45, 0.00)).rgb * 0.10;
                    color += texture2D(uTexSampler, uv + r * vec2( 0.00, 0.45)).rgb * 0.10;
                    color += texture2D(uTexSampler, uv + r * vec2( 0.00,-0.45)).rgb * 0.10;
                    color += texture2D(uTexSampler, uv + r * vec2( 0.32, 0.32)).rgb * 0.07;
                    color += texture2D(uTexSampler, uv + r * vec2(-0.32, 0.32)).rgb * 0.07;
                    color += texture2D(uTexSampler, uv + r * vec2( 0.32,-0.32)).rgb * 0.07;
                    color += texture2D(uTexSampler, uv + r * vec2(-0.32,-0.32)).rgb * 0.07;
                    color += texture2D(uTexSampler, uv + r * vec2( 1.00, 0.00)).rgb * 0.045;
                    color += texture2D(uTexSampler, uv + r * vec2(-1.00, 0.00)).rgb * 0.045;
                    color += texture2D(uTexSampler, uv + r * vec2( 0.00, 1.00)).rgb * 0.045;
                    color += texture2D(uTexSampler, uv + r * vec2( 0.00,-1.00)).rgb * 0.045;
                    color += texture2D(uTexSampler, uv + r * vec2( 0.70, 0.70)).rgb * 0.03;
                    color += texture2D(uTexSampler, uv + r * vec2(-0.70, 0.70)).rgb * 0.03;
                    color += texture2D(uTexSampler, uv + r * vec2( 0.70,-0.70)).rgb * 0.03;
                    color += texture2D(uTexSampler, uv + r * vec2(-0.70,-0.70)).rgb * 0.03;
                    return color / 1.14;
                }

                void main() {
                    vec2 uv = vTexCoord;
                    vec2 bgUv = uv * uBackgroundScale + uBackgroundOffset;
                    vec3 background;
                    if (uStyle == 0) {
                        background = blurredBackground(bgUv) * 0.55;
                    } else if (uStyle == 1) {
                        background = vec3(0.035, 0.035, 0.045);
                    } else {
                        float gradient = smoothstep(0.0, 1.0, uv.y);
                        background = mix(vec3(0.96, 0.30, 0.38), vec3(0.33, 0.18, 0.58), gradient);
                    }

                    vec2 rectSize = uForegroundBounds.zw - uForegroundBounds.xy;
                    vec2 foregroundUv = (uv - uForegroundBounds.xy) / rectSize;
                    float edgeDistance = min(min(foregroundUv.x, 1.0 - foregroundUv.x),
                                             min(foregroundUv.y, 1.0 - foregroundUv.y));
                    float mask = step(0.0, edgeDistance);
                    vec3 foreground = texture2D(uTexSampler, clamp(foregroundUv, 0.0, 1.0)).rgb;
                    float border = smoothstep(0.0, 0.018, edgeDistance);
                    foreground *= mix(0.72, 1.0, border);
                    gl_FragColor = vec4(mix(background, foreground, mask), 1.0);
                }
            """.trimIndent()
        }
    }
}
