// Tchello Icons 0.1.1 · family profile · Material Symbols (Apache 2.0) and original artwork.
// Catalog SHA-256: 487278ff0a44a9c00603eebe2cae301ef446b04bc032f35c7f49e2ba1a621ee7
// Keep the original path at rest. The caller owns time, selection, press and reduced motion.
package br.com.tchello.pace

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path

internal class FamilyGlyph(val slot: Int) {
    val durationMs: Int get() = durationMs(slot)
    private val layers = geometry(slot)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()

    @Suppress("UNUSED_PARAMETER") // No mirrored paths in this profile.
    fun draw(canvas: Canvas, sizePx: Float, color: Int, progress: Float, rtl: Boolean = false) {
        if (sizePx <= 0f) return
        val t = if (progress > 0f && progress < 1f) progress else 0f
        val save = canvas.save()
        try {
            val scale = sizePx / 24f
            canvas.scale(scale, scale)
            paint.color = color
            for (layer in layers) {
                val angles = layer.angles
                if (angles != null && t != 0f) canvas.rotate(sample(angles, t), 12f, 12f)
                paint.style = if (layer.width == 0f) Paint.Style.FILL else Paint.Style.STROKE
                paint.strokeWidth = layer.width
                paint.strokeCap = layer.cap
                paint.strokeJoin = Paint.Join.ROUND
                layer.trace(path, t)
                canvas.drawPath(path, paint)
            }
        } finally {
            canvas.restoreToCount(save)
        }
    }

    // One track per distinct coordinate curve. Interpolate in place, with no parsing during draw.
    private class Layer(
        val width: Float, val cap: Paint.Cap, val angles: FloatArray?,
        private val ops: String, private val indices: IntArray, private val tracks: Array<FloatArray>
    ) {
        private val values = FloatArray(tracks.size)
        fun trace(path: Path, t: Float) {
            for (i in tracks.indices) values[i] = sample(tracks[i], t)
            path.rewind()
            var j = 0
            for (op in ops) {
                when (op) {
                    'M' -> path.moveTo(values[indices[j++]], values[indices[j++]])
                    'L' -> path.lineTo(values[indices[j++]], values[indices[j++]])
                    'Q' -> path.quadTo(values[indices[j++]], values[indices[j++]],
                        values[indices[j++]], values[indices[j++]])
                    'C' -> path.cubicTo(values[indices[j++]], values[indices[j++]],
                        values[indices[j++]], values[indices[j++]], values[indices[j++]], values[indices[j++]])
                    'Z' -> path.close()
                }
            }
        }
    }

    companion object {
        private fun sample(track: FloatArray, t: Float): Float {
            if (track.size == 1 || t == 0f) return track[0]
            val frame = t * track.lastIndex
            val i = frame.toInt().coerceAtMost(track.lastIndex - 1)
            return track[i] + (track[i + 1] - track[i]) * (frame - i)
        }

        fun durationMs(slot: Int): Int = when (slot) {
            0 -> 640 // manager_speed
            1 -> 570 // manager_bar_chart
            2 -> 560 // manager_dns
            3 -> 470 // campus_md_settings
            else -> error("Unknown dock slot: $slot")
        }

        private fun geometry(slot: Int): Array<Layer> = when (slot) {
            0 -> arrayOf(layerManagerSpeed0())
            1 -> arrayOf(layerManagerBarChart0())
            2 -> arrayOf(layerManagerDns0())
            3 -> arrayOf(layerCampusMdSettings0())
            else -> error("Unknown dock slot: $slot")
        }

        private fun layerManagerSpeed0() = Layer(
            0.0f, Paint.Cap.BUTT, null,
            "MQQLQQLQQZMQQQQQQQQQQQQQQQQLZ",
            intArrayOf(0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16, 17, 18, 19, 20, 21, 22, 23, 24, 25, 26, 27, 0, 1, 28, 29, 30, 29, 31, 32, 33, 34, 35, 36, 37, 38, 39, 40, 41, 42, 41, 43, 41, 44, 45, 46, 47, 48, 49, 50, 51, 52, 53, 54, 55, 56, 57, 56, 58, 56, 59, 60, 61, 62, 63, 64, 65, 66, 67, 68, 69, 70, 71, 72, 73, 74, 75, 76, 77, 78, 79, 36, 65, 34, 80, 32, 81, 29, 82, 29, 28, 29),
            layerManagerSpeed0Part0() +
                layerManagerSpeed0Part1() +
                layerManagerSpeed0Part2()
        )

        private fun layerManagerSpeed0Part0() = arrayOf(
            floatArrayOf(10.45f, 10.7275f, 11.5417f, 12.6495f, 13.5257f, 13.9048f, 13.9079f, 13.6747f, 13.1541f, 12.3658f, 11.497f, 10.7917f, 10.3805f, 10.2564f, 10.3056f, 10.3979f, 10.45f),
            floatArrayOf(15.5f, 15.7416f, 16.1077f, 16.0569f, 15.5247f, 15.012f, 15.0061f, 15.3594f, 15.8223f, 16.1257f, 16.0975f, 15.7867f, 15.4247f, 15.2698f, 15.3347f, 15.4442f, 15.5f),
            floatArrayOf(11.075f, 11.4496f, 12.4084f, 13.4878f, 14.1402f, 14.3067f, 14.3074f, 14.2204f, 13.8929f, 13.2343f, 12.3598f, 11.5319f, 10.9751f, 10.7884f, 10.8639f, 11.0004f, 11.075f),
            floatArrayOf(16.125f, 16.2513f, 16.2813f, 15.777f, 14.8894f, 14.2248f, 14.2177f, 14.6641f, 15.3372f, 15.9616f, 16.2895f, 16.2698f, 16.0787f, 15.9757f, 16.02f, 16.0909f, 16.125f),
            floatArrayOf(12.025f, 12.3794f, 13.1782f, 13.8787f, 14.0868f, 13.9781f, 13.976f, 14.0695f, 14.0491f, 13.7386f, 13.1413f, 12.4538f, 11.9258f, 11.7344f, 11.8128f, 11.9511f, 12.025f),
            floatArrayOf(16.0875f, 16.0529f, 15.7234f, 14.9103f, 13.9401f, 13.3326f, 13.3265f, 13.7254f, 14.3993f, 15.1556f, 15.7481f, 16.0377f, 16.0863f, 16.0707f, 16.0792f, 16.0871f, 16.0875f),
            floatArrayOf(12.975f, 13.3092f, 13.948f, 14.2696f, 14.0334f, 13.6495f, 13.6447f, 13.9186f, 14.2053f, 14.243f, 13.9228f, 13.3758f, 12.8766f, 12.6804f, 12.7617f, 12.9019f, 12.975f),
            floatArrayOf(16.05f, 15.8545f, 15.1655f, 14.0436f, 12.9909f, 12.4405f, 12.4354f, 12.7867f, 13.4615f, 14.3497f, 15.2066f, 15.8056f, 16.094f, 16.1657f, 16.1385f, 16.0832f, 16.05f),
            floatArrayOf(13.4f, 13.6176f, 13.9413f, 13.878f, 13.3764f, 12.9002f, 12.8947f, 13.2224f, 13.6551f, 13.9455f, 13.9326f, 13.658f, 13.3319f, 13.1916f, 13.2505f, 13.3496f, 13.4f),
            floatArrayOf(15.4f, 15.1417f, 14.3889f, 13.373f, 12.5768f, 12.2366f, 12.2338f, 12.4425f, 12.9134f, 13.6323f, 14.4301f, 15.0821f, 15.4649f, 15.5811f, 15.535f, 15.4487f, 15.4f),
            floatArrayOf(17.625f, 16.7062f, 13.9507f, 10.107f, 6.9817f, 5.5807f, 5.5689f, 6.4373f, 8.3196f, 11.1009f, 14.1036f, 16.4917f, 17.8525f, 18.2554f, 18.0963f, 17.7957f, 17.625f),
            floatArrayOf(9.075f, 8.1907f, 6.7826f, 6.7672f, 8.4581f, 10.1675f, 10.1873f, 9.0048f, 7.4922f, 6.5779f, 6.8257f, 8.0233f, 9.3477f, 9.9053f, 9.672f, 9.2771f, 9.075f),
            floatArrayOf(17.85f, 16.8685f, 13.9439f, 9.8944f, 6.628f, 5.1783f, 5.1662f, 6.0629f, 8.0226f, 10.9385f, 14.1056f, 16.6399f, 18.0939f, 18.5269f, 18.3557f, 18.033f, 17.85f),
            floatArrayOf(8.725f, 7.8076f, 6.3666f, 6.4096f, 8.239f, 10.0613f, 10.0824f, 8.8233f, 7.2009f, 6.1948f, 6.4096f, 7.6345f, 9.0088f, 9.59f, 9.3467f, 8.9353f, 8.725f),
            floatArrayOf(17.5625f, 16.5363f, 13.5452f, 9.5088f, 6.3453f, 4.9935f, 4.9825f, 5.8118f, 7.6827f, 10.539f, 13.7088f, 16.2995f, 17.8204f, 18.2822f, 18.0989f, 17.7558f, 17.5625f),
            floatArrayOf(8.4375f, 7.5731f, 6.2867f, 6.5383f, 8.5312f, 10.4235f, 10.4451f, 9.1431f, 7.424f, 6.2703f, 6.3213f, 7.4123f, 8.7079f, 9.2653f, 9.0315f, 8.6378f, 8.4375f),
            floatArrayOf(17.275f, 16.2041f, 13.1466f, 9.1231f, 6.0627f, 4.8086f, 4.7987f, 5.5608f, 7.3428f, 10.1395f, 13.3119f, 15.959f, 17.5469f, 18.0375f, 17.8421f, 17.4787f, 17.275f),
            floatArrayOf(8.15f, 7.3386f, 6.2068f, 6.6671f, 8.8235f, 10.7856f, 10.8078f, 9.4629f, 7.6471f, 6.3458f, 6.2329f, 7.1901f, 8.4071f, 8.9406f, 8.7163f, 8.3403f, 8.15f),
            floatArrayOf(16.925f, 15.8974f, 12.98f, 9.168f, 6.2935f, 5.1306f, 5.1215f, 5.8261f, 7.4921f, 10.1282f, 13.1373f, 15.6627f, 17.1866f, 17.6596f, 17.4711f, 17.1209f, 16.925f),
            floatArrayOf(8.375f, 7.6199f, 6.5881f, 7.0807f, 9.1697f, 11.0492f, 11.0704f, 9.7835f, 8.0355f, 6.7617f, 6.6106f, 7.4823f, 8.6152f, 9.1148f, 8.9045f, 8.5528f, 8.375f),
            floatArrayOf(10.6f, 10.3824f, 10.0587f, 10.122f, 10.6236f, 11.0998f, 11.1053f, 10.7776f, 10.3449f, 10.0545f, 10.0674f, 10.342f, 10.6681f, 10.8084f, 10.7495f, 10.6504f, 10.6f),
            floatArrayOf(12.6f, 12.8583f, 13.6111f, 14.627f, 15.4232f, 15.7634f, 15.7662f, 15.5575f, 15.0866f, 14.3677f, 13.5699f, 12.9179f, 12.5351f, 12.4189f, 12.465f, 12.5513f, 12.6f),
            floatArrayOf(9.95f, 9.8184f, 9.7672f, 10.2342f, 11.0844f, 11.7283f, 11.7352f, 11.3021f, 10.6536f, 10.06f, 9.7604f, 9.7984f, 9.9974f, 10.1021f, 10.0571f, 9.9849f, 9.95f),
            floatArrayOf(13.05f, 13.4122f, 14.346f, 15.4096f, 16.0656f, 16.243f, 16.2439f, 16.149f, 15.8144f, 15.1583f, 14.2985f, 13.492f, 12.9537f, 12.7741f, 12.8466f, 12.9781f, 13.05f),
            floatArrayOf(9.8875f, 9.9119f, 10.2211f, 11.0226f, 11.9978f, 12.6156f, 12.6219f, 12.2156f, 11.5344f, 10.7787f, 10.1973f, 9.925f, 9.8917f, 9.9133f, 9.9022f, 9.8901f, 9.8875f),
            floatArrayOf(13.9625f, 14.3221f, 15.14f, 15.8732f, 16.1128f, 16.0212f, 16.0192f, 16.1018f, 16.0609f, 15.7241f, 15.102f, 14.3978f, 13.8622f, 13.669f, 13.748f, 13.8878f, 13.9625f),
            floatArrayOf(9.825f, 10.0053f, 10.675f, 11.8111f, 12.9112f, 13.503f, 13.5085f, 13.129f, 12.4152f, 11.4973f, 10.6342f, 10.0515f, 9.7859f, 9.7244f, 9.7473f, 9.7954f, 9.825f),
            floatArrayOf(14.875f, 15.2319f, 15.9341f, 16.3368f, 16.1601f, 15.7993f, 15.7946f, 16.0547f, 16.3074f, 16.2899f, 15.9055f, 15.3037f, 14.7707f, 14.5639f, 14.6495f, 14.7975f, 14.875f),
            floatArrayOf(5.1f),
            floatArrayOf(20f),
            floatArrayOf(4.55f),
            floatArrayOf(4.0875f)
        )

        private fun layerManagerSpeed0Part1() = arrayOf(
            floatArrayOf(19.7625f),
            floatArrayOf(3.625f),
            floatArrayOf(19.525f),
            floatArrayOf(3.35f),
            floatArrayOf(19.05f),
            floatArrayOf(2.7f),
            floatArrayOf(17.875f),
            floatArrayOf(2.35f),
            floatArrayOf(16.6125f),
            floatArrayOf(2f),
            floatArrayOf(15.35f),
            floatArrayOf(14f),
            floatArrayOf(11.925f),
            floatArrayOf(2.7875f),
            floatArrayOf(10.1f),
            floatArrayOf(3.575f),
            floatArrayOf(8.275f),
            floatArrayOf(4.925f),
            floatArrayOf(6.925f),
            floatArrayOf(6.275f),
            floatArrayOf(5.575f),
            floatArrayOf(8.1f),
            floatArrayOf(4.7875f),
            floatArrayOf(9.925f),
            floatArrayOf(4f),
            floatArrayOf(12f),
            floatArrayOf(14.05f),
            floatArrayOf(15.85f),
            floatArrayOf(4.775f),
            floatArrayOf(17.65f),
            floatArrayOf(5.55f),
            floatArrayOf(19f)
        )

        private fun layerManagerSpeed0Part2() = arrayOf(
            floatArrayOf(6.8875f),
            floatArrayOf(20.35f),
            floatArrayOf(8.225f),
            floatArrayOf(21.15f),
            floatArrayOf(10.0125f),
            floatArrayOf(21.95f),
            floatArrayOf(11.8f),
            floatArrayOf(21.975f),
            floatArrayOf(13.85f),
            floatArrayOf(22f),
            floatArrayOf(15.225f),
            floatArrayOf(21.6625f),
            floatArrayOf(16.5375f),
            floatArrayOf(21.325f),
            floatArrayOf(17.85f),
            floatArrayOf(20.625f),
            floatArrayOf(19.8875f),
            floatArrayOf(19.425f),
            floatArrayOf(18.875f)
        )

        private fun layerManagerBarChart0() = Layer(
            0.0f, Paint.Cap.BUTT, null,
            "MQQLQQLQQLQQLZMQQLQQLQQLQQLZMQQLQQLQQLQQLZ",
            intArrayOf(0, 1, 2, 1, 3, 4, 5, 6, 5, 7, 5, 8, 5, 9, 3, 10, 2, 11, 0, 11, 12, 11, 13, 11, 14, 10, 1, 9, 1, 8, 1, 7, 1, 6, 14, 4, 13, 1, 12, 1, 0, 1, 15, 1, 16, 1, 17, 18, 19, 20, 19, 21, 19, 22, 19, 23, 17, 24, 16, 25, 15, 25, 26, 25, 27, 25, 28, 24, 29, 23, 29, 22, 29, 21, 29, 20, 28, 18, 27, 1, 26, 1, 15, 1, 30, 1, 31, 1, 32, 33, 34, 35, 34, 36, 34, 37, 34, 38, 32, 39, 31, 40, 30, 40, 41, 40, 42, 40, 43, 39, 44, 38, 44, 37, 44, 36, 44, 35, 43, 33, 42, 1, 41, 1, 30, 1),
            layerManagerBarChart0Part0() +
                layerManagerBarChart0Part1()
        )

        private fun layerManagerBarChart0Part0() = arrayOf(
            floatArrayOf(17f),
            floatArrayOf(20f),
            floatArrayOf(16.575f),
            floatArrayOf(16.2875f),
            floatArrayOf(19.7125f, 19.7125f, 19.7125f, 19.7125f, 19.6979f, 19.6307f, 19.5362f, 19.4451f, 19.3882f, 19.3827f, 19.4065f, 19.4558f, 19.5199f, 19.5883f, 19.6502f, 19.6952f, 19.7125f),
            floatArrayOf(16f),
            floatArrayOf(19.425f, 19.425f, 19.425f, 19.425f, 19.3959f, 19.2614f, 19.0724f, 18.8903f, 18.7764f, 18.7653f, 18.813f, 18.9116f, 19.0399f, 19.1765f, 19.3004f, 19.3903f, 19.425f),
            floatArrayOf(19f, 19f, 19f, 19f, 18.9494f, 18.7155f, 18.3868f, 18.0701f, 17.8721f, 17.8527f, 17.9357f, 18.1072f, 18.3302f, 18.5679f, 18.7833f, 18.9397f, 19f),
            floatArrayOf(14f, 14f, 14f, 14f, 13.6963f, 12.293f, 10.3209f, 8.4205f, 7.2324f, 7.1164f, 7.6143f, 8.643f, 9.9812f, 11.4073f, 12.7001f, 13.6381f, 14f),
            floatArrayOf(13.575f, 13.575f, 13.575f, 13.575f, 13.2498f, 11.7471f, 9.6353f, 7.6003f, 6.3281f, 6.2038f, 6.737f, 7.8386f, 9.2715f, 10.7987f, 12.183f, 13.1875f, 13.575f),
            floatArrayOf(13.2875f, 13.2875f, 13.2875f, 13.2875f, 12.9477f, 11.3778f, 9.1715f, 7.0454f, 5.7163f, 5.5865f, 6.1435f, 7.2944f, 8.7914f, 10.3869f, 11.8332f, 12.8827f, 13.2875f),
            floatArrayOf(13f, 13f, 13f, 13f, 12.6457f, 11.0085f, 8.7077f, 6.4905f, 5.1045f, 4.9691f, 5.55f, 6.7502f, 8.3113f, 9.9752f, 11.4834f, 12.5778f, 13f),
            floatArrayOf(19f),
            floatArrayOf(19.425f),
            floatArrayOf(19.7125f),
            floatArrayOf(11f),
            floatArrayOf(10.575f),
            floatArrayOf(10.2875f),
            floatArrayOf(19.7125f, 19.7125f, 19.7144f, 19.7407f, 19.7856f, 19.8338f, 19.8697f, 19.8792f, 19.8723f, 19.851f, 19.8205f, 19.7861f, 19.7532f, 19.7272f, 19.7135f, 19.7125f, 19.7125f),
            floatArrayOf(10f),
            floatArrayOf(19.425f, 19.425f, 19.4288f, 19.4813f, 19.5712f, 19.6675f, 19.7394f, 19.7585f, 19.7446f, 19.702f, 19.6409f, 19.5722f, 19.5065f, 19.4545f, 19.4269f, 19.425f, 19.425f),
            floatArrayOf(19f, 19f, 19.0067f, 19.098f, 19.2543f, 19.4218f, 19.5467f, 19.58f, 19.5559f, 19.4817f, 19.3755f, 19.256f, 19.1417f, 19.0513f, 19.0033f, 19f, 19f),
            floatArrayOf(5f, 5f, 5.1001f, 6.4694f, 8.8143f, 11.3273f, 13.2006f, 13.7f, 13.3386f, 12.2253f, 10.6326f, 8.8395f, 7.1253f, 5.7691f, 5.05f, 5f, 5f),
            floatArrayOf(4.575f, 4.575f, 4.678f, 6.086f, 8.4974f, 11.0816f, 13.008f, 13.5215f, 13.1499f, 12.005f, 10.3672f, 8.5233f, 6.7605f, 5.3659f, 4.6264f, 4.575f, 4.575f),
            floatArrayOf(4.2875f, 4.2875f, 4.3924f, 5.8267f, 8.283f, 10.9154f, 12.8776f, 13.4007f, 13.0222f, 11.856f, 10.1876f, 8.3094f, 6.5138f, 5.0931f, 4.3398f, 4.2875f, 4.2875f),
            floatArrayOf(4f, 4f, 4.1068f, 5.5673f, 8.0686f, 10.7492f, 12.7473f, 13.28f, 12.8945f, 11.707f, 10.0081f, 8.0955f, 6.267f, 4.8203f, 4.0533f, 4f, 4f),
            floatArrayOf(13f),
            floatArrayOf(13.425f),
            floatArrayOf(13.7125f),
            floatArrayOf(14f),
            floatArrayOf(5f),
            floatArrayOf(4.575f)
        )

        private fun layerManagerBarChart0Part1() = arrayOf(
            floatArrayOf(4.2875f),
            floatArrayOf(19.7125f, 19.7283f, 19.7662f, 19.8116f, 19.8503f, 19.8677f, 19.865f, 19.849f, 19.8227f, 19.7913f, 19.7598f, 19.733f, 19.716f, 19.7125f, 19.7125f, 19.7125f, 19.7125f),
            floatArrayOf(4f),
            floatArrayOf(19.425f, 19.4566f, 19.5323f, 19.6232f, 19.7005f, 19.7354f, 19.7301f, 19.6979f, 19.6455f, 19.5827f, 19.5195f, 19.4659f, 19.4319f, 19.425f, 19.425f, 19.425f, 19.425f),
            floatArrayOf(19f, 19.055f, 19.1866f, 19.3447f, 19.4792f, 19.5398f, 19.5306f, 19.4746f, 19.3834f, 19.2742f, 19.1644f, 19.0712f, 19.012f, 19f, 19f, 19f, 19f),
            floatArrayOf(10f, 10.5502f, 11.8664f, 13.4474f, 14.7917f, 15.398f, 15.3056f, 14.7465f, 13.8343f, 12.7423f, 11.6438f, 10.712f, 10.1203f, 10f, 10f, 10f, 10f),
            floatArrayOf(9.575f, 10.1485f, 11.5207f, 13.1689f, 14.5704f, 15.2024f, 15.1061f, 14.5232f, 13.5722f, 12.4338f, 11.2886f, 10.3173f, 9.7004f, 9.575f, 9.575f, 9.575f, 9.575f),
            floatArrayOf(9.2875f, 9.8769f, 11.2869f, 12.9805f, 14.4206f, 15.0701f, 14.9712f, 14.3722f, 13.395f, 12.2252f, 11.0484f, 10.0502f, 9.4163f, 9.2875f, 9.2875f, 9.2875f, 9.2875f),
            floatArrayOf(9f, 9.6052f, 11.0531f, 12.7921f, 14.2709f, 14.9378f, 14.8362f, 14.2211f, 13.2177f, 12.0165f, 10.8081f, 9.7832f, 9.1323f, 9f, 9f, 9f, 9f),
            floatArrayOf(7f),
            floatArrayOf(7.425f),
            floatArrayOf(7.7125f),
            floatArrayOf(8f)
        )

        private fun layerManagerDns0() = Layer(
            0.0f, Paint.Cap.BUTT, null,
            "MQQQQQQQQZMQQQQQQQQZMLQQLQQLQQLQQZMLQQLQQLQQLQQZ",
            intArrayOf(0, 1, 2, 1, 3, 4, 5, 6, 5, 7, 5, 8, 3, 9, 2, 10, 0, 10, 11, 10, 12, 9, 13, 8, 13, 7, 13, 6, 12, 4, 11, 1, 0, 1, 14, 15, 16, 15, 17, 18, 19, 20, 19, 21, 19, 22, 17, 23, 16, 24, 14, 24, 25, 24, 26, 23, 27, 22, 27, 21, 27, 20, 26, 18, 25, 15, 14, 15, 28, 29, 30, 29, 31, 29, 32, 33, 34, 35, 34, 28, 34, 36, 34, 37, 32, 38, 31, 39, 30, 39, 28, 39, 35, 39, 33, 38, 29, 37, 29, 36, 29, 28, 29, 35, 33, 33, 35, 29, 28, 29, 28, 40, 30, 40, 31, 40, 32, 41, 34, 42, 34, 43, 34, 34, 34, 44, 32, 45, 31, 46, 30, 46, 28, 46, 35, 46, 33, 45, 29, 44, 29, 34, 29, 43, 29, 42, 33, 41, 35, 40, 28, 40),
            layerManagerDns0Part0() +
                layerManagerDns0Part1()
        )

        private fun layerManagerDns0Part0() = arrayOf(
            floatArrayOf(7.5f, 8.3094f, 10.2823f, 12.736f, 14.9875f, 16.3541f, 16.4845f, 15.9258f, 14.7378f, 13.1564f, 11.4178f, 9.7577f, 8.4123f, 7.6174f, 7.5f, 7.5f, 7.5f),
            floatArrayOf(6f),
            floatArrayOf(6.875f, 7.6844f, 9.6573f, 12.111f, 14.3625f, 15.7291f, 15.8595f, 15.3008f, 14.1128f, 12.5314f, 10.7928f, 9.1327f, 7.7873f, 6.9924f, 6.875f, 6.875f, 6.875f),
            floatArrayOf(6.4375f, 7.2469f, 9.2198f, 11.6735f, 13.925f, 15.2916f, 15.422f, 14.8633f, 13.6753f, 12.0939f, 10.3553f, 8.6952f, 7.3498f, 6.5549f, 6.4375f, 6.4375f, 6.4375f),
            floatArrayOf(6.4375f),
            floatArrayOf(6f, 6.8094f, 8.7823f, 11.236f, 13.4875f, 14.8541f, 14.9845f, 14.4258f, 13.2378f, 11.6564f, 9.9178f, 8.2577f, 6.9123f, 6.1174f, 6f, 6f, 6f),
            floatArrayOf(6.875f),
            floatArrayOf(7.5f),
            floatArrayOf(8.125f),
            floatArrayOf(8.5625f),
            floatArrayOf(9f),
            floatArrayOf(8.125f, 8.9344f, 10.9073f, 13.361f, 15.6125f, 16.9791f, 17.1095f, 16.5508f, 15.3628f, 13.7814f, 12.0428f, 10.3827f, 9.0373f, 8.2424f, 8.125f, 8.125f, 8.125f),
            floatArrayOf(8.5625f, 9.3719f, 11.3448f, 13.7985f, 16.05f, 17.4166f, 17.547f, 16.9883f, 15.8003f, 14.2189f, 12.4803f, 10.8202f, 9.4748f, 8.6799f, 8.5625f, 8.5625f, 8.5625f),
            floatArrayOf(9f, 9.8094f, 11.7823f, 14.236f, 16.4875f, 17.8541f, 17.9845f, 17.4258f, 16.2378f, 14.6564f, 12.9178f, 11.2577f, 9.9123f, 9.1174f, 9f, 9f, 9f),
            floatArrayOf(7.5f, 7.5f, 7.5f, 7.7336f, 9.2333f, 11.5414f, 13.9751f, 15.8517f, 16.5f, 16.287f, 15.3716f, 13.9496f, 12.257f, 10.5298f, 9.0039f, 7.9153f, 7.5f),
            floatArrayOf(16f),
            floatArrayOf(6.875f, 6.875f, 6.875f, 7.1086f, 8.6083f, 10.9164f, 13.3501f, 15.2267f, 15.875f, 15.662f, 14.7466f, 13.3246f, 11.632f, 9.9048f, 8.3789f, 7.2903f, 6.875f),
            floatArrayOf(6.4375f, 6.4375f, 6.4375f, 6.6711f, 8.1708f, 10.4789f, 12.9126f, 14.7892f, 15.4375f, 15.2245f, 14.3091f, 12.8871f, 11.1945f, 9.4673f, 7.9414f, 6.8528f, 6.4375f),
            floatArrayOf(16.4375f),
            floatArrayOf(6f, 6f, 6f, 6.2336f, 7.7333f, 10.0414f, 12.4751f, 14.3517f, 15f, 14.787f, 13.8716f, 12.4496f, 10.757f, 9.0298f, 7.5039f, 6.4153f, 6f),
            floatArrayOf(16.875f),
            floatArrayOf(17.5f),
            floatArrayOf(18.125f),
            floatArrayOf(18.5625f),
            floatArrayOf(19f),
            floatArrayOf(8.125f, 8.125f, 8.125f, 8.3586f, 9.8583f, 12.1664f, 14.6001f, 16.4767f, 17.125f, 16.912f, 15.9966f, 14.5746f, 12.882f, 11.1548f, 9.6289f, 8.5403f, 8.125f),
            floatArrayOf(8.5625f, 8.5625f, 8.5625f, 8.7961f, 10.2958f, 12.6039f, 15.0376f, 16.9142f, 17.5625f, 17.3495f, 16.4341f, 15.0121f, 13.3195f, 11.5923f, 10.0664f, 8.9778f, 8.5625f),
            floatArrayOf(9f, 9f, 9f, 9.2336f, 10.7333f, 13.0414f, 15.4751f, 17.3517f, 18f, 17.787f, 16.8716f, 15.4496f, 13.757f, 12.0298f, 10.5039f, 9.4153f, 9f),
            floatArrayOf(4f),
            floatArrayOf(3f),
            floatArrayOf(20f),
            floatArrayOf(20.425f)
        )

        private fun layerManagerDns0Part1() = arrayOf(
            floatArrayOf(20.7125f),
            floatArrayOf(3.2875f),
            floatArrayOf(21f),
            floatArrayOf(3.575f),
            floatArrayOf(11f),
            floatArrayOf(11.425f),
            floatArrayOf(11.7125f),
            floatArrayOf(12f),
            floatArrayOf(13f),
            floatArrayOf(13.2875f),
            floatArrayOf(13.575f),
            floatArrayOf(14f),
            floatArrayOf(21.425f),
            floatArrayOf(21.7125f),
            floatArrayOf(22f)
        )

        private fun layerCampusMdSettings0() = Layer(
            0f, Paint.Cap.BUTT, floatArrayOf(0.0f, 1.112f, 4.174f, 8.776f, 14.51f, 20.964f, 27.73f, 34.398f, 40.557f, 45.799f, 49.714f, 51.891f, 52.449f, 54.191f, 56.724f, 59.008f, 60.0f),
            "MCLCLCLCLCLCLCLCLCLCCLCLCLCLCLCLCLCLCLCZMCCCCZ",
            intArrayOf(0, 1, 0, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16, 5, 17, 18, 19, 20, 21, 22, 23, 24, 25, 26, 16, 27, 28, 29, 30, 31, 32, 33, 34, 35, 34, 36, 34, 37, 34, 38, 32, 39, 30, 40, 28, 41, 16, 42, 25, 43, 23, 44, 21, 45, 19, 46, 17, 47, 16, 48, 49, 50, 51, 52, 10, 53, 54, 46, 55, 56, 4, 57, 2, 57, 1, 57, 58, 56, 59, 46, 60, 53, 61, 52, 62, 50, 63, 48, 64, 47, 65, 46, 66, 45, 67, 44, 68, 43, 69, 42, 70, 41, 65, 40, 71, 39, 72, 38, 73, 37, 74, 75, 74, 76, 74, 77, 74, 78, 73, 79, 72, 80, 71, 81, 65, 82, 70, 83, 69, 84, 68, 85, 67, 86, 66, 87, 65, 88, 64, 89, 63, 90, 91, 92, 61, 86, 60, 3, 59, 0, 58, 0, 1, 93, 94, 95, 94, 96, 97, 96, 1, 96, 98, 95, 99, 93, 99, 100, 99, 101, 98, 101, 1, 101, 97, 100, 94, 93, 94),
            layerCampusMdSettings0Part0() +
                layerCampusMdSettings0Part1() +
                layerCampusMdSettings0Part2() +
                layerCampusMdSettings0Part3()
        )

        private fun layerCampusMdSettings0Part0() = arrayOf(
            floatArrayOf(19.5f),
            floatArrayOf(12f),
            floatArrayOf(11.77f),
            floatArrayOf(19.49f),
            floatArrayOf(11.55f),
            floatArrayOf(19.47f),
            floatArrayOf(11.32f),
            floatArrayOf(21.33f),
            floatArrayOf(9.91f),
            floatArrayOf(21.73f),
            floatArrayOf(9.61f),
            floatArrayOf(21.84f),
            floatArrayOf(9.05f),
            floatArrayOf(21.59f),
            floatArrayOf(8.61f),
            floatArrayOf(19.72f),
            floatArrayOf(5.38f),
            floatArrayOf(4.94f),
            floatArrayOf(18.93f),
            floatArrayOf(4.76f),
            floatArrayOf(18.47f),
            floatArrayOf(4.96f),
            floatArrayOf(16.32f),
            floatArrayOf(5.87f),
            floatArrayOf(15.95f),
            floatArrayOf(5.61f),
            floatArrayOf(15.56f),
            floatArrayOf(15.15f),
            floatArrayOf(5.19f),
            floatArrayOf(14.86f),
            floatArrayOf(2.88f),
            floatArrayOf(14.8f)
        )

        private fun layerCampusMdSettings0Part1() = arrayOf(
            floatArrayOf(2.38f),
            floatArrayOf(14.37f),
            floatArrayOf(2f),
            floatArrayOf(13.87f),
            floatArrayOf(10.14f),
            floatArrayOf(9.63f),
            floatArrayOf(9.2f),
            floatArrayOf(9.14f),
            floatArrayOf(8.85f),
            floatArrayOf(8.44f),
            floatArrayOf(8.05f),
            floatArrayOf(7.68f),
            floatArrayOf(5.53f),
            floatArrayOf(5.07f),
            floatArrayOf(4.53f),
            floatArrayOf(4.28f),
            floatArrayOf(2.41f),
            floatArrayOf(8.62f),
            floatArrayOf(2.16f),
            floatArrayOf(9.06f),
            floatArrayOf(2.27f),
            floatArrayOf(2.67f),
            floatArrayOf(9.92f),
            floatArrayOf(11.33f),
            floatArrayOf(4.51f),
            floatArrayOf(4.5f),
            floatArrayOf(12.23f),
            floatArrayOf(12.45f),
            floatArrayOf(12.68f),
            floatArrayOf(14.09f),
            floatArrayOf(14.39f),
            floatArrayOf(14.95f)
        )

        private fun layerCampusMdSettings0Part2() = arrayOf(
            floatArrayOf(15.39f),
            floatArrayOf(18.62f),
            floatArrayOf(19.06f),
            floatArrayOf(19.24f),
            floatArrayOf(19.04f),
            floatArrayOf(18.13f),
            floatArrayOf(18.39f),
            floatArrayOf(18.81f),
            floatArrayOf(21.12f),
            floatArrayOf(21.62f),
            floatArrayOf(22f),
            floatArrayOf(10.13f),
            floatArrayOf(13.86f),
            floatArrayOf(14.36f),
            floatArrayOf(14.79f),
            floatArrayOf(14.85f),
            floatArrayOf(15.14f),
            floatArrayOf(15.55f),
            floatArrayOf(15.94f),
            floatArrayOf(16.31f),
            floatArrayOf(18.46f),
            floatArrayOf(18.92f),
            floatArrayOf(19.46f),
            floatArrayOf(19.71f),
            floatArrayOf(21.58f),
            floatArrayOf(21.83f),
            floatArrayOf(21.72f),
            floatArrayOf(14.4f),
            floatArrayOf(21.32f),
            floatArrayOf(12.04f),
            floatArrayOf(15.5f),
            floatArrayOf(10.11f)
        )

        private fun layerCampusMdSettings0Part3() = arrayOf(
            floatArrayOf(8.54f),
            floatArrayOf(13.93f),
            floatArrayOf(10.07f),
            floatArrayOf(8.5f),
            floatArrayOf(13.97f),
            floatArrayOf(15.54f)
        )
    }
}
