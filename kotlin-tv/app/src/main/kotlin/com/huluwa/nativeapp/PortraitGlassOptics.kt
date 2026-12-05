// SPDX-License-Identifier: GPL-3.0-only
package com.huluwa.nativeapp

import android.graphics.Canvas
import android.graphics.RectF
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import android.util.Log
import android.view.View
import androidx.annotation.RequiresApi
import kotlin.math.ceil

/** 隔离 Android 13 的图形类型，旧系统继续使用原有的位图模糊。 */
internal interface PortraitGlassOptics {
    fun capture(content: View, width: Int, height: Int, offsetX: Float, offsetY: Float, background: Int)
    fun drawShell(canvas: Canvas, dark: Boolean): Boolean
    fun drawDroplet(canvas: Canvas, bounds: RectF, amount: Float, dark: Boolean): Boolean
    fun release()
}

internal fun createPortraitGlassOptics(density: Float): PortraitGlassOptics? {
    if (Build.VERSION.SDK_INT < 33) return null
    return try {
        ShaderPortraitGlassOptics(density)
    } catch (error: RuntimeException) {
        Log.w("PortraitGlass", "液态玻璃着色器初始化失败，使用软件模糊", error)
        null
    }
}

/** 仅录制导航后方的小块硬件图层，外壳模糊与水滴清晰折射共用同一份背景。 */
@RequiresApi(33)
private class ShaderPortraitGlassOptics(private val density: Float) : PortraitGlassOptics {
    private val scale = (1.5f / density).coerceIn(.45f, .75f)
    private val padding = 24f * density
    private val source = RenderNode("导航玻璃背景")
    private val shell = RenderNode("导航磨砂外壳")
    private val droplet = RenderNode("导航折射水滴")
    private val shellShader = RuntimeShader(SHELL_SHADER)
    private val dropletShader = RuntimeShader(DROPLET_SHADER)
    private val dropletBlur = RenderEffect.createBlurEffect(
        3f * density * scale, 3f * density * scale, Shader.TileMode.CLAMP,
    )
    private var width = 0
    private var height = 0
    private var recorded = false
    private var shellDark: Boolean? = null
    private var dropletDark: Boolean? = null
    private val lastDroplet = RectF()
    private var lastAmount = -1f

    override fun capture(content: View, width: Int, height: Int, offsetX: Float, offsetY: Float, background: Int) {
        val bufferWidth = ceil((width + padding * 2f) * scale).toInt().coerceAtLeast(1)
        val bufferHeight = ceil((height + padding * 2f) * scale).toInt().coerceAtLeast(1)
        val resized = this.width != width || this.height != height || !recorded
        if (resized) {
            this.width = width
            this.height = height
            for (node in arrayOf(source, shell, droplet)) {
                node.setPosition(0, 0, bufferWidth, bufferHeight)
                node.setClipToBounds(true)
            }
            shellDark = null
            dropletDark = null
            lastAmount = -1f
        }
        val recording = source.beginRecording(bufferWidth, bufferHeight)
        try {
            recording.drawColor(background)
            recording.scale(scale, scale)
            recording.translate(padding + offsetX, padding + offsetY)
            content.draw(recording)
        } finally {
            source.endRecording()
        }
        if (resized) {
            // 背景先完成首次录制，输出节点再引用它，避免首帧引用空的显示列表。
            recordSourceReference(shell, bufferWidth, bufferHeight)
            recordSourceReference(droplet, bufferWidth, bufferHeight)
        }
        recorded = true
    }

    private fun recordSourceReference(node: RenderNode, width: Int, height: Int) {
        val recording = node.beginRecording(width, height)
        try {
            recording.drawRenderNode(source)
        } finally {
            node.endRecording()
        }
    }

    override fun drawShell(canvas: Canvas, dark: Boolean): Boolean {
        if (!recorded || !canvas.isHardwareAccelerated) return false
        if (shellDark != dark) {
            shellShader.setFloatUniform("origin", padding * scale, padding * scale)
            shellShader.setFloatUniform("size", width * scale, height * scale)
            shellShader.setFloatUniform("bevel", 9.5f * density * scale)
            shellShader.setFloatUniform("bend", 15f * density * scale)
            shellShader.setFloatUniform("dark", if (dark) 1f else 0f)
            val blur = 11f * density * scale
            shell.setRenderEffect(RenderEffect.createChainEffect(
                RenderEffect.createRuntimeShaderEffect(shellShader, "scene"),
                RenderEffect.createBlurEffect(blur, blur, Shader.TileMode.CLAMP),
            ))
            shellDark = dark
        }
        drawNode(canvas, shell)
        return true
    }

    override fun drawDroplet(canvas: Canvas, bounds: RectF, amount: Float, dark: Boolean): Boolean {
        if (!recorded || !canvas.isHardwareAccelerated || amount < .01f) return false
        if (bounds != lastDroplet || amount != lastAmount || dropletDark != dark) {
            dropletShader.setFloatUniform("origin", (padding + bounds.left) * scale, (padding + bounds.top) * scale)
            dropletShader.setFloatUniform("size", bounds.width() * scale, bounds.height() * scale)
            dropletShader.setFloatUniform("bevel", 12f * density * scale)
            dropletShader.setFloatUniform("bend", 16f * density * scale)
            dropletShader.setFloatUniform("pixel", density * scale)
            dropletShader.setFloatUniform("amount", amount.coerceIn(0f, 1f))
            dropletShader.setFloatUniform("dark", if (dark) 1f else 0f)
            // 水滴也做轻度磨砂，避免清晰的海报和页面文字重新穿透菜单。
            droplet.setRenderEffect(RenderEffect.createChainEffect(
                RenderEffect.createRuntimeShaderEffect(dropletShader, "scene"),
                dropletBlur,
            ))
            lastDroplet.set(bounds)
            lastAmount = amount
            dropletDark = dark
        }
        drawNode(canvas, droplet)
        return true
    }

    private fun drawNode(canvas: Canvas, node: RenderNode) {
        val save = canvas.save()
        try {
            canvas.translate(-padding, -padding)
            canvas.scale(1f / scale, 1f / scale)
            canvas.drawRenderNode(node)
        } finally {
            // 驱动拒绝硬件效果时也恢复坐标，保证同帧的软件回退正常绘制。
            canvas.restoreToCount(save)
        }
    }

    override fun release() {
        source.discardDisplayList()
        shell.discardDisplayList()
        droplet.discardDisplayList()
        shell.setRenderEffect(null)
        droplet.setRenderEffect(null)
        recorded = false
        shellDark = null
        dropletDark = null
        lastAmount = -1f
    }
}

/** 保留边缘折射和少量背景色，较厚的主题色遮罩保证菜单对比度。 */
private const val SHELL_SHADER = """
uniform shader scene;
uniform float2 origin;
uniform float2 size;
uniform float bevel;
uniform float bend;
uniform float dark;

float3 capsule(float2 p, float2 halfSize) {
    float r = min(halfSize.x, halfSize.y);
    float2 q = abs(p) - halfSize + r;
    float2 outside = max(q, 0.0);
    float lengthOutside = length(outside);
    float distance = lengthOutside + min(max(q.x, q.y), 0.0) - r;
    float2 direction = float2(p.x < 0.0 ? -1.0 : 1.0, p.y < 0.0 ? -1.0 : 1.0);
    float2 normal = lengthOutside > 0.0001 ? direction * outside / lengthOutside
        : (q.x > q.y ? float2(direction.x, 0.0) : float2(0.0, direction.y));
    return float3(distance, normal);
}

half4 main(float2 coord) {
    float2 p = coord - origin - size * 0.5;
    float3 edge = capsule(p, size * 0.5);
    if (edge.x > 1.0) return half4(0.0);
    float rim = clamp(1.0 + edge.x / max(bevel, 1.0), 0.0, 1.0);
    float curve = rim * rim * rim;
    float2 shift = -p * float2(0.008, 0.025) - edge.yz * curve * bend;
    float3 color = float3(scene.eval(coord + shift).rgb);
    if (curve > 0.12) {
        color.r = float(scene.eval(coord + shift * (1.0 + 0.08 * curve)).r);
        color.b = float(scene.eval(coord + shift * (1.0 - 0.08 * curve)).b);
    }
    float brightness = dot(color, float3(0.2126, 0.7152, 0.0722));
    color = clamp(mix(float3(brightness), color, 1.08), 0.0, 1.0);
    float3 tint = dark > 0.5 ? float3(0.10, 0.115, 0.135) : float3(0.965, 0.975, 0.985);
    // 海报无论明暗都只保留少量环境色，菜单底板保持稳定亮度。
    float tintAlpha = dark > 0.5 ? mix(0.86, 0.92, brightness) : mix(0.92, 0.86, brightness);
    color = mix(color, tint, tintAlpha);
    float highlight = max(dot(edge.yz, float2(-0.55, -0.835)), 0.0);
    color += float3(pow(rim, 6.0) * highlight * highlight * 0.24);
    return half4(clamp(color, 0.0, 1.0), 1.0);
}
"""

/** 水滴保留轻微放大与弯曲，使用独立磨砂遮罩，拖动时也维持文字可读性。 */
private const val DROPLET_SHADER = """
uniform shader scene;
uniform float2 origin;
uniform float2 size;
uniform float bevel;
uniform float bend;
uniform float pixel;
uniform float amount;
uniform float dark;

float3 capsule(float2 p, float2 halfSize) {
    float r = min(halfSize.x, halfSize.y);
    float2 q = abs(p) - halfSize + r;
    float2 outside = max(q, 0.0);
    float lengthOutside = length(outside);
    float distance = lengthOutside + min(max(q.x, q.y), 0.0) - r;
    float2 direction = float2(p.x < 0.0 ? -1.0 : 1.0, p.y < 0.0 ? -1.0 : 1.0);
    float2 normal = lengthOutside > 0.0001 ? direction * outside / lengthOutside
        : (q.x > q.y ? float2(direction.x, 0.0) : float2(0.0, direction.y));
    return float3(distance, normal);
}

half4 main(float2 coord) {
    float2 p = coord - origin - size * 0.5;
    float3 edge = capsule(p, size * 0.5);
    float shadowDistance = capsule(p - float2(0.0, 1.8 * pixel), size * 0.5).x;
    float shadow = pow(clamp(1.0 - max(shadowDistance, 0.0) / max(7.0 * pixel, 1.0), 0.0, 1.0), 3.0);
    shadow *= amount * (dark > 0.5 ? 0.28 : 0.10);
    if (edge.x > 1.0) return half4(0.0, 0.0, 0.0, shadow);
    float depth = max(-edge.x, 0.0);
    float rim = clamp(1.0 - depth / max(bevel, 1.0), 0.0, 1.0);
    float curve = rim * rim * rim;
    float2 shift = (-p * 0.055 - edge.yz * curve * bend) * amount;
    float3 color = float3(scene.eval(coord + shift).rgb);
    float dispersion = 0.10 * curve * amount;
    if (dispersion > 0.01) {
        color.r = float(scene.eval(coord + shift * (1.0 + dispersion)).r);
        color.b = float(scene.eval(coord + shift * (1.0 - dispersion)).b);
    }
    float brightness = dot(color, float3(0.2126, 0.7152, 0.0722));
    color = clamp(mix(float3(brightness), color, 1.08), 0.0, 1.0);
    // 选中水滴同样使用较厚的遮罩，不能在交互时变成透明窗口。
    float3 tint = dark > 0.5 ? float3(0.17, 0.19, 0.22) : float3(0.91, 0.93, 0.95);
    color = mix(color, tint, dark > 0.5 ? 0.84 : 0.88);
    float directional = max(dot(edge.yz, float2(-0.5, -0.866)), 0.0);
    float opposite = max(dot(edge.yz, float2(0.5, 0.866)), 0.0);
    float hairline = 1.0 - smoothstep(0.0, max(pixel, 0.5), depth);
    float shine = (pow(rim, 6.0) * 0.28 + hairline * 0.48) * (directional * directional + opposite * opposite * 0.48 + 0.10);
    color += float3(shine * amount);
    color -= float3(pow(rim, 6.0) * max(edge.z, 0.0) * 0.07 * amount);
    float alpha = (1.0 - smoothstep(-0.8, 0.8, edge.x)) * smoothstep(0.0, 0.18, amount);
    return half4(clamp(color, 0.0, 1.0) * alpha, alpha + shadow * (1.0 - alpha));
}
"""
