package com.honor600.procam.color

import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader
import java.util.Locale
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 3D LUT (Look-Up Table) Cinema Grading Engine, Procedural 3D Cube Generator,
 * and Adobe/Resolve `.cube` Parser & Exporter for Honor 600 ProCam.
 *
 * Includes 25 curated 3D LUT presets across 4 categories:
 * 1. Honor Signature & Studio Harcourt Paris Modes (reverse-engineered Honor 200/400/600 portrait science)
 * 2. Log-to-Rec.709 Technical Conversion LUTs (Magic-Log, S-Log3, ARRI LogC, C-Log3 -> Rec.709)
 * 3. Iconic Motion Picture Film Stock Emulations (Kodak 2383, Fuji Eterna 250D, Portra 400, CineStill 800T, etc.)
 * 4. Director & Blockbuster Stylized Grades (Teal & Orange, Dune Gold, Cyberpunk, Oppenheimer B&W, Bleach Bypass, etc.)
 */
object LutEngine {

    enum class LutCategory(val title: String) {
        BYPASS("Bypass"),
        HONOR_HARCOURT("Honor Harcourt & Signature"),
        LOG_CONVERSION("Log → Rec.709 Conversion"),
        FILM_EMULATION("Cinema Film Stocks"),
        CREATIVE_CINEMA("Director & Creative Grades"),
        CUSTOM_CUBE("Custom .CUBE File")
    }

    enum class BuiltInLut(
        val id: String,
        val displayName: String,
        val shortName: String,
        val category: LutCategory,
        val description: String
    ) {
        NONE(
            "none",
            "None (Bypass LUT)",
            "OFF",
            LutCategory.BYPASS,
            "Unmodified sensor or raw Log output with zero LUT transformation."
        ),

        // 1. Honor Harcourt & MagicOS Signature Looks
        HARCOURT_CLASSIC_BW(
            "harcourt_bw",
            "Harcourt Classic B&W (Honor Studio)",
            "Harcourt B&W",
            LutCategory.HONOR_HARCOURT,
            "Iconic Studio Harcourt Paris high-contrast sculpted monochrome portrait look."
        ),
        HARCOURT_COLOR(
            "harcourt_color",
            "Harcourt Radiant Color",
            "Harcourt Color",
            LutCategory.HONOR_HARCOURT,
            "Warm studio key-light skin tones with deep theatrical shadow roll-off."
        ),
        HARCOURT_VIBRANT(
            "harcourt_vibrant",
            "Harcourt Vibrant Portrait",
            "Harcourt Vivid",
            LutCategory.HONOR_HARCOURT,
            "Rich micro-contrast and luminous skin separation tuned for Honor 200MP/50MP sensors."
        ),
        HONOR_MASTER_TEXTURE(
            "honor_texture",
            "Honor Master Texture",
            "Master Texture",
            LutCategory.HONOR_HARCOURT,
            "Organic filmic contrast with subtle shadow depth and natural color fidelity."
        ),

        // 2. Technical Log -> Rec.709 Conversion 3D LUTs
        MAGIC_LOG_TO_709(
            "magic_log_709",
            "Magic-Log → Rec.709 Cinema",
            "M-Log→709",
            LutCategory.LOG_CONVERSION,
            "De-logs Honor Magic-Log curve into balanced Rec.709 with smooth highlight knee."
        ),
        SLOG3_TO_709_CINE(
            "slog3_709",
            "Sony S-Log3 → Rec.709 LC709A",
            "SLog3→709",
            LutCategory.LOG_CONVERSION,
            "Low-contrast ARRI-inspired Rec.709 conversion for Sony S-Log3 footage."
        ),
        ARRI_LOGC_TO_709(
            "logc_709",
            "ARRI LogC3/C4 → K1S1 Rec.709",
            "LogC→K1S1",
            LutCategory.LOG_CONVERSION,
            "Classic ARRI K1S1 photochemical tone map from LogC to Rec.709."
        ),
        CLOG3_TO_709_WIDE(
            "clog3_709",
            "Canon C-Log3 → Wide DR 709",
            "CLog3→WDR",
            LutCategory.LOG_CONVERSION,
            "Restores Canon skin-tone warmth and shadow density from C-Log3."
        ),
        VLOG_TO_709_NICEST(
            "vlog_709",
            "Panasonic V-Log → Nicest 709",
            "VLog→709",
            LutCategory.LOG_CONVERSION,
            "Converts V-Log to theatrical Rec.709 with controlled magenta/green balance."
        ),

        // 3. Motion Picture Film Stock Emulations
        KODAK_2383_D65(
            "kodak_2383",
            "Kodak Vision3 2383 Print (D65)",
            "Kodak 2383",
            LutCategory.FILM_EMULATION,
            "Hollywood standard print film emulation with dense blacks, golden mids, and cyan skies."
        ),
        KODAK_2383_D55(
            "kodak_2383_warm",
            "Kodak 2383 Warm Print (D55)",
            "2383 D55",
            LutCategory.FILM_EMULATION,
            "Warmer D55 white-point print stock emulation for nostalgic golden cinema."
        ),
        FUJI_ETERNA_250D(
            "fuji_eterna",
            "Fujifilm Eterna 250D (8563)",
            "Eterna 250D",
            LutCategory.FILM_EMULATION,
            "Soft pasture greens, pastel highlight roll-off, and gentle shadow contrast."
        ),
        KODAK_PORTRA_400(
            "portra_400",
            "Kodak Portra 400 Natural Skin",
            "Portra 400",
            LutCategory.FILM_EMULATION,
            "Velvety peach skin tones, warm highlights, and airy analog midtones."
        ),
        CINESTILL_800T(
            "cinestill_800t",
            "CineStill 800T Tungsten Night",
            "800T Night",
            LutCategory.FILM_EMULATION,
            "Tungsten-balanced motion picture stock with emerald-cyan shadows and warm halation."
        ),
        FUJI_VELVIA_50(
            "velvia_50",
            "Fujichrome Velvia 50 Landscape",
            "Velvia 50",
            LutCategory.FILM_EMULATION,
            "High-saturation slide film look with deep foliage greens and cobalt skies."
        ),
        KODAK_TRI_X_400(
            "trix_400",
            "Kodak Tri-X 400 Silver B&W",
            "Tri-X 400",
            LutCategory.FILM_EMULATION,
            "Classic silver-halide monochrome documentary stock with punchy midtone grit."
        ),

        // 4. Director & Blockbuster Creative Grades
        TEAL_ORANGE_BLOCKBUSTER(
            "teal_orange",
            "Teal & Orange Blockbuster",
            "Teal&Orange",
            LutCategory.CREATIVE_CINEMA,
            "Complementary cool slate-teal shadows paired with warm amber skin tones."
        ),
        DUNE_ARRAKIS_GOLD(
            "dune_gold",
            "Dune Arrakis Ochre & Sand",
            "Dune Gold",
            LutCategory.CREATIVE_CINEMA,
            "Desaturated monolithic desert gold with muted bronze shadows and compressed sky."
        ),
        CYBERPUNK_NEON_NOIR(
            "cyberpunk_neon",
            "Cyberpunk Neon Night",
            "Cyberpunk",
            LutCategory.CREATIVE_CINEMA,
            "Shifts blues toward electric cyan and reds toward vivid magenta for night cityscapes."
        ),
        BLEACH_BYPASS_SILVER(
            "bleach_bypass",
            "Silver Retention Bleach Bypass",
            "BleachBypass",
            LutCategory.CREATIVE_CINEMA,
            "Steely desaturated palette with crushed shadows and metallic specular highlights."
        ),
        OPPENHEIMER_IMAX_BW(
            "oppenheimer_bw",
            "Oppenheimer 65mm B&W",
            "65mm IMAX BW",
            LutCategory.CREATIVE_CINEMA,
            "Ultra-deep blacks and incandescent white highlights modeled on 65mm Double-X stock."
        ),
        MATRIX_EMERALD_TINT(
            "matrix_green",
            "Neo-Noir Emerald Matrix",
            "Neo Emerald",
            LutCategory.CREATIVE_CINEMA,
            "Phosphor emerald midtone matrix cast with crisp clinical contrast."
        ),
        VINTAGE_16MM_BOLEX(
            "vintage_16mm",
            "1970s 16mm Kodachrome",
            "70s 16mm",
            LutCategory.CREATIVE_CINEMA,
            "Faded chocolate shadows, warm amber cast, and nostalgic 16mm color compression."
        ),
        MOODY_NORDIC_FOREST(
            "nordic_forest",
            "Moody Nordic Pine & Slate",
            "Nordic Slate",
            LutCategory.CREATIVE_CINEMA,
            "Desaturated moss greens, cool overcast slate mids, and matte charcoal blacks."
        )
    }

    /**
     * Holds a 3D LUT cube of dimension `size x size x size` with RGB float triplets in `[0..1]`.
     * Memory layout: index = `(b * size * size + g * size + r) * 3` (standard `.cube` order where R varies fastest).
     */
    data class Lut3DCube(
        val title: String,
        val size: Int,
        val data: FloatArray
    ) {
        /**
         * Trilinear interpolation of an RGB pixel `(r, g, b)` in `[0..1]` through the 3D LUT cube,
         * blended with original color by `intensity` in `[0..1]`.
         */
        fun applyTrilinear(rIn: Float, gIn: Float, bIn: Float, intensity: Float = 1.0f): FloatArray {
            val r = rIn.coerceIn(0f, 1f)
            val g = gIn.coerceIn(0f, 1f)
            val b = bIn.coerceIn(0f, 1f)

            val maxIdx = size - 1
            val rf = r * maxIdx
            val gf = g * maxIdx
            val bf = b * maxIdx

            val r0 = rf.toInt().coerceIn(0, maxIdx)
            val g0 = gf.toInt().coerceIn(0, maxIdx)
            val b0 = bf.toInt().coerceIn(0, maxIdx)

            val r1 = min(r0 + 1, maxIdx)
            val g1 = min(g0 + 1, maxIdx)
            val b1 = min(b0 + 1, maxIdx)

            val dr = rf - r0
            val dg = gf - g0
            val db = bf - b0

            val out = FloatArray(3)
            for (ch in 0..2) {
                val c000 = sampleNode(r0, g0, b0, ch)
                val c100 = sampleNode(r1, g0, b0, ch)
                val c010 = sampleNode(r0, g1, b0, ch)
                val c110 = sampleNode(r1, g1, b0, ch)
                val c001 = sampleNode(r0, g0, b1, ch)
                val c101 = sampleNode(r1, g0, b1, ch)
                val c011 = sampleNode(r0, g1, b1, ch)
                val c111 = sampleNode(r1, g1, b1, ch)

                val c00 = c000 * (1f - dr) + c100 * dr
                val c01 = c001 * (1f - dr) + c101 * dr
                val c10 = c010 * (1f - dr) + c110 * dr
                val c11 = c011 * (1f - dr) + c111 * dr

                val c0 = c00 * (1f - dg) + c10 * dg
                val c1 = c01 * (1f - dg) + c11 * dg

                val lutVal = c0 * (1f - db) + c1 * db
                val origVal = when (ch) {
                    0 -> r
                    1 -> g
                    else -> b
                }
                out[ch] = (origVal * (1f - intensity) + lutVal * intensity).coerceIn(0f, 1f)
            }
            return out
        }

        private fun sampleNode(ri: Int, gi: Int, bi: Int, channel: Int): Float {
            val base = ((bi * size + gi) * size + ri) * 3
            return data[base + channel]
        }
    }

    /**
     * Generates a 3D LUT cube of dimension [cubeSize] (default 17x17x17 = 4,913 3D lattice nodes,
     * or 33x33x33 for `.cube` export) for any [BuiltInLut].
     */
    fun generate3DCube(preset: BuiltInLut, cubeSize: Int = 17): Lut3DCube {
        val n = cubeSize.coerceIn(8, 65)
        val data = FloatArray(n * n * n * 3)
        val denom = (n - 1).toFloat()

        var ptr = 0
        for (bi in 0 until n) {
            val b = bi / denom
            for (gi in 0 until n) {
                val g = gi / denom
                for (ri in 0 until n) {
                    val r = ri / denom
                    val graded = evaluatePresetColor(preset, r, g, b)
                    data[ptr++] = graded[0]
                    data[ptr++] = graded[1]
                    data[ptr++] = graded[2]
                }
            }
        }
        return Lut3DCube(title = preset.displayName, size = n, data = data)
    }

    /**
     * Parses a standard Adobe / DaVinci Resolve `.cube` 3D LUT file stream into a [Lut3DCube].
     */
    fun parseCubeFile(inputStream: InputStream, fallbackTitle: String = "Custom .CUBE LUT"): Lut3DCube {
        val reader = BufferedReader(InputStreamReader(inputStream))
        var title = fallbackTitle
        var lutSize = 0
        val floats = ArrayList<Float>(33 * 33 * 33 * 3)

        reader.forEachLine { rawLine ->
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("#")) return@forEachLine

            when {
                line.startsWith("TITLE", ignoreCase = true) -> {
                    title = line.substringAfter(" ").trim().removeSurrounding("\"")
                }
                line.startsWith("LUT_3D_SIZE", ignoreCase = true) -> {
                    val tokens = line.split(Regex("\\s+"))
                    if (tokens.size >= 2) {
                        lutSize = tokens[1].toIntOrNull() ?: 0
                    }
                }
                line.startsWith("DOMAIN_MIN", ignoreCase = true) ||
                    line.startsWith("DOMAIN_MAX", ignoreCase = true) ||
                    line.startsWith("LUT_1D_SIZE", ignoreCase = true) -> {
                    // Metadata line
                }
                else -> {
                    val parts = line.split(Regex("\\s+"))
                    if (parts.size >= 3) {
                        val r = parts[0].toFloatOrNull()
                        val g = parts[1].toFloatOrNull()
                        val b = parts[2].toFloatOrNull()
                        if (r != null && g != null && b != null) {
                            floats.add(r.coerceIn(0f, 1f))
                            floats.add(g.coerceIn(0f, 1f))
                            floats.add(b.coerceIn(0f, 1f))
                        }
                    }
                }
            }
        }

        if (lutSize <= 1) {
            val tripletCount = floats.size / 3
            lutSize = Math.cbrt(tripletCount.toDouble()).toInt().coerceAtLeast(2)
        }

        val expectedFloats = lutSize * lutSize * lutSize * 3
        require(floats.size >= expectedFloats && lutSize >= 2) {
            "Invalid .cube file: expected $expectedFloats values for ${lutSize}x${lutSize}x${lutSize} LUT, found ${floats.size}"
        }

        val arr = FloatArray(expectedFloats) { idx -> floats[idx] }
        return Lut3DCube(title = title, size = lutSize, data = arr)
    }

    /**
     * Exports any [Lut3DCube] to standard DaVinci Resolve / Premiere Pro `.cube` format text.
     */
    fun exportToCubeFormat(cube: Lut3DCube): String {
        val sb = StringBuilder(cube.data.size * 10 + 256)
        sb.appendLine("# Generated by Honor 600 ProCam LUT Engine")
        sb.appendLine("TITLE \"${cube.title}\"")
        sb.appendLine("LUT_3D_SIZE ${cube.size}")
        sb.appendLine("DOMAIN_MIN 0.0 0.0 0.0")
        sb.appendLine("DOMAIN_MAX 1.0 1.0 1.0")

        var i = 0
        while (i < cube.data.size) {
            sb.appendLine(
                String.format(
                    Locale.US,
                    "%.6f %.6f %.6f",
                    cube.data[i],
                    cube.data[i + 1],
                    cube.data[i + 2]
                )
            )
            i += 3
        }
        return sb.toString()
    }

    /**
     * Evaluates the exact color science transformation for each of the 25 [BuiltInLut] presets.
     */
    fun evaluatePresetColor(preset: BuiltInLut, rIn: Float, gIn: Float, bIn: Float): FloatArray {
        val r = rIn.coerceIn(0f, 1f)
        val g = gIn.coerceIn(0f, 1f)
        val b = bIn.coerceIn(0f, 1f)
        val luma = (0.2126f * r + 0.7152f * g + 0.0722f * b).coerceIn(0f, 1f)

        val out: FloatArray = when (preset) {
            BuiltInLut.NONE -> floatArrayOf(r, g, b)

            BuiltInLut.HARCOURT_CLASSIC_BW -> {
                // Studio Harcourt Paris monochrome: orange-filter skin luminance boost + theatrical S-curve
                val skinWeightedLuma = (0.34f * r + 0.56f * g + 0.10f * b).coerceIn(0f, 1f)
                val sculpted = sCurve(skinWeightedLuma, contrast = 1.48f, pivot = 0.44f)
                val highlightRoll = sculpted.pow(0.92f)
                floatArrayOf(highlightRoll, highlightRoll, highlightRoll * 0.99f)
            }

            BuiltInLut.HARCOURT_COLOR -> {
                // Studio Harcourt Color: sculpted theatrical shadows + warm golden key light
                val rc = sCurve(r, 1.25f, 0.45f)
                val gc = sCurve(g, 1.23f, 0.45f)
                val bc = sCurve(b, 1.28f, 0.47f)
                val shadowMask = (1f - luma).pow(1.6f)
                val hiMask = luma.pow(1.4f)
                floatArrayOf(
                    rc + 0.045f * hiMask - 0.015f * shadowMask,
                    gc + 0.018f * hiMask - 0.020f * shadowMask,
                    bc - 0.030f * hiMask + 0.015f * shadowMask
                )
            }

            BuiltInLut.HARCOURT_VIBRANT -> {
                val sat = adjustSaturation(r, g, b, 1.22f)
                floatArrayOf(
                    sCurve(sat[0], 1.30f, 0.46f) + 0.02f * luma,
                    sCurve(sat[1], 1.28f, 0.46f) + 0.01f * luma,
                    sCurve(sat[2], 1.32f, 0.46f)
                )
            }

            BuiltInLut.HONOR_MASTER_TEXTURE -> {
                val sat = adjustSaturation(r, g, b, 1.08f)
                floatArrayOf(
                    sCurve(sat[0], 1.18f, 0.43f),
                    sCurve(sat[1], 1.17f, 0.43f),
                    sCurve(sat[2], 1.20f, 0.44f)
                )
            }

            BuiltInLut.MAGIC_LOG_TO_709 -> {
                // Expands flat Honor Magic-Log (0.072 black floor, 0.38 mid-grey) to rich Rec.709
                val dr = expandLogTo709(r, blackFloor = 0.072f, midPivot = 0.38f, contrast = 1.42f)
                val dg = expandLogTo709(g, blackFloor = 0.072f, midPivot = 0.38f, contrast = 1.42f)
                val db = expandLogTo709(b, blackFloor = 0.072f, midPivot = 0.38f, contrast = 1.42f)
                adjustSaturation(dr, dg, db, 1.26f)
            }

            BuiltInLut.SLOG3_TO_709_CINE -> {
                val dr = expandLogTo709(r, blackFloor = 0.092f, midPivot = 0.41f, contrast = 1.46f)
                val dg = expandLogTo709(g, blackFloor = 0.092f, midPivot = 0.41f, contrast = 1.46f)
                val db = expandLogTo709(b, blackFloor = 0.092f, midPivot = 0.41f, contrast = 1.46f)
                adjustSaturation(dr, dg, db, 1.28f)
            }

            BuiltInLut.ARRI_LOGC_TO_709 -> {
                val dr = expandLogTo709(r, blackFloor = 0.090f, midPivot = 0.39f, contrast = 1.44f)
                val dg = expandLogTo709(g, blackFloor = 0.090f, midPivot = 0.39f, contrast = 1.44f)
                val db = expandLogTo709(b, blackFloor = 0.090f, midPivot = 0.39f, contrast = 1.44f)
                val sat = adjustSaturation(dr, dg, db, 1.24f)
                // Subtle ARRI K1S1 warm highlight shoulder
                floatArrayOf(sat[0] * 1.01f, sat[1], sat[2] * 0.985f)
            }

            BuiltInLut.CLOG3_TO_709_WIDE -> {
                val dr = expandLogTo709(r, blackFloor = 0.073f, midPivot = 0.34f, contrast = 1.38f)
                val dg = expandLogTo709(g, blackFloor = 0.073f, midPivot = 0.34f, contrast = 1.38f)
                val db = expandLogTo709(b, blackFloor = 0.073f, midPivot = 0.34f, contrast = 1.38f)
                val sat = adjustSaturation(dr, dg, db, 1.22f)
                floatArrayOf(sat[0] * 1.02f, sat[1] * 0.995f, sat[2] * 0.98f)
            }

            BuiltInLut.VLOG_TO_709_NICEST -> {
                val dr = expandLogTo709(r, blackFloor = 0.125f, midPivot = 0.42f, contrast = 1.48f)
                val dg = expandLogTo709(g, blackFloor = 0.125f, midPivot = 0.42f, contrast = 1.48f)
                val db = expandLogTo709(b, blackFloor = 0.125f, midPivot = 0.42f, contrast = 1.48f)
                adjustSaturation(dr, dg, db, 1.25f)
            }

            BuiltInLut.KODAK_2383_D65 -> {
                // Kodak 2383 print stock: dense toe, golden-warm mids, cyan shift in deep blues
                val rc = sCurve(r, 1.32f, 0.46f)
                val gc = sCurve(g, 1.28f, 0.45f)
                val bc = sCurve(b, 1.25f, 0.47f)
                val blueDominance = max(0f, b - max(r, g))
                val midMask = 4f * luma * (1f - luma)
                floatArrayOf(
                    rc + 0.035f * midMask - 0.04f * blueDominance,
                    gc + 0.015f * midMask + 0.045f * blueDominance,
                    bc - 0.025f * midMask + 0.015f * (1f - luma)
                )
            }

            BuiltInLut.KODAK_2383_D55 -> {
                val d65 = evaluatePresetColor(BuiltInLut.KODAK_2383_D65, r, g, b)
                val hi = luma.pow(0.9f)
                floatArrayOf(
                    d65[0] + 0.045f * hi,
                    d65[1] + 0.020f * hi,
                    d65[2] - 0.045f * hi
                )
            }

            BuiltInLut.FUJI_ETERNA_250D -> {
                // Soft highlight knee, lifted velvet blacks, pastel cyan/green fidelity
                val liftedR = 0.025f + r * 0.94f
                val liftedG = 0.028f + g * 0.945f
                val liftedB = 0.032f + b * 0.935f
                val sat = adjustSaturation(liftedR, liftedG, liftedB, 0.92f)
                floatArrayOf(
                    sCurve(sat[0], 1.10f, 0.45f),
                    sCurve(sat[1], 1.12f, 0.45f) + 0.012f * luma,
                    sCurve(sat[2], 1.10f, 0.45f) + 0.015f * (1f - luma)
                )
            }

            BuiltInLut.KODAK_PORTRA_400 -> {
                // Warm golden skin tones, airy shadows, creamy highlight roll-off
                val sat = adjustSaturation(r, g, b, 1.06f)
                val mid = 4f * luma * (1f - luma)
                floatArrayOf(
                    sCurve(sat[0], 1.14f, 0.44f) + 0.038f * mid + 0.02f * luma,
                    sCurve(sat[1], 1.12f, 0.44f) + 0.018f * mid + 0.01f * luma,
                    sCurve(sat[2], 1.10f, 0.46f) - 0.022f * luma
                )
            }

            BuiltInLut.CINESTILL_800T -> {
                // Cool tungsten cyan/emerald shadows + warm halation in red/orange highlights
                val shadow = (1f - luma).pow(1.3f)
                val hi = luma.pow(1.4f)
                val rc = sCurve(r, 1.24f, 0.45f) - 0.055f * shadow + 0.065f * hi
                val gc = sCurve(g, 1.22f, 0.45f) + 0.025f * shadow + 0.015f * hi
                val bc = sCurve(b, 1.20f, 0.44f) + 0.060f * shadow - 0.025f * hi
                floatArrayOf(rc, gc, bc)
            }

            BuiltInLut.FUJI_VELVIA_50 -> {
                val sat = adjustSaturation(r, g, b, 1.38f)
                floatArrayOf(
                    sCurve(sat[0], 1.28f, 0.46f),
                    sCurve(sat[1], 1.30f, 0.45f),
                    sCurve(sat[2], 1.32f, 0.45f)
                )
            }

            BuiltInLut.KODAK_TRI_X_400 -> {
                val mono = (0.28f * r + 0.62f * g + 0.10f * b).coerceIn(0f, 1f)
                val punchy = sCurve(mono, 1.40f, 0.46f)
                val silver = 0.018f + punchy * 0.975f
                floatArrayOf(silver, silver, silver * 0.985f)
            }

            BuiltInLut.TEAL_ORANGE_BLOCKBUSTER -> {
                val shadow = (1f - luma).pow(1.25f)
                val hi = luma.pow(1.1f)
                val skinLikely = max(0f, r - b)
                val rc = sCurve(r, 1.26f, 0.45f) - 0.065f * shadow + 0.060f * hi + 0.04f * skinLikely
                val gc = sCurve(g, 1.22f, 0.45f) + 0.015f * shadow + 0.015f * hi
                val bc = sCurve(b, 1.24f, 0.45f) + 0.075f * shadow - 0.060f * hi
                floatArrayOf(rc, gc, bc)
            }

            BuiltInLut.DUNE_ARRAKIS_GOLD -> {
                val desat = adjustSaturation(r, g, b, 0.62f)
                val mid = 4f * luma * (1f - luma)
                val hi = luma.pow(1.1f)
                floatArrayOf(
                    sCurve(desat[0], 1.22f, 0.46f) + 0.085f * mid + 0.065f * hi,
                    sCurve(desat[1], 1.20f, 0.46f) + 0.050f * mid + 0.035f * hi,
                    sCurve(desat[2], 1.25f, 0.48f) - 0.060f * mid - 0.055f * hi
                )
            }

            BuiltInLut.CYBERPUNK_NEON_NOIR -> {
                val sat = adjustSaturation(r, g, b, 1.32f)
                val shadow = (1f - luma).pow(1.2f)
                val blueEnergy = max(0f, b - r * 0.5f)
                val redEnergy = max(0f, r - g * 0.5f)
                floatArrayOf(
                    sCurve(sat[0], 1.25f, 0.45f) + 0.07f * redEnergy,
                    sCurve(sat[1], 1.20f, 0.46f) + 0.06f * blueEnergy - 0.03f * redEnergy,
                    sCurve(sat[2], 1.28f, 0.43f) + 0.08f * shadow + 0.06f * redEnergy + 0.05f * blueEnergy
                )
            }

            BuiltInLut.BLEACH_BYPASS_SILVER -> {
                // Blend 45% desaturated high-contrast silver luma with 55% base color
                val desat = adjustSaturation(r, g, b, 0.42f)
                val silver = sCurve(luma, 1.52f, 0.48f)
                floatArrayOf(
                    desat[0] * 0.55f + silver * 0.45f,
                    desat[1] * 0.55f + silver * 0.45f,
                    desat[2] * 0.55f + silver * 0.465f
                )
            }

            BuiltInLut.OPPENHEIMER_IMAX_BW -> {
                val imaxLuma = (0.31f * r + 0.59f * g + 0.10f * b).coerceIn(0f, 1f)
                val curve = sCurve(imaxLuma, 1.55f, 0.43f)
                floatArrayOf(curve, curve, curve)
            }

            BuiltInLut.MATRIX_EMERALD_TINT -> {
                val desat = adjustSaturation(r, g, b, 0.72f)
                val mid = 4f * luma * (1f - luma)
                floatArrayOf(
                    sCurve(desat[0], 1.30f, 0.47f) - 0.045f * mid,
                    sCurve(desat[1], 1.24f, 0.43f) + 0.075f * mid + 0.025f * (1f - luma),
                    sCurve(desat[2], 1.28f, 0.46f) - 0.025f * mid
                )
            }

            BuiltInLut.VINTAGE_16MM_BOLEX -> {
                val sat = adjustSaturation(r, g, b, 0.85f)
                val shadow = (1f - luma).pow(1.4f)
                val hi = luma.pow(1.2f)
                floatArrayOf(
                    0.045f + sat[0] * 0.90f + 0.045f * hi + 0.025f * shadow,
                    0.030f + sat[1] * 0.89f + 0.020f * hi + 0.010f * shadow,
                    0.020f + sat[2] * 0.84f - 0.045f * hi
                )
            }

            BuiltInLut.MOODY_NORDIC_FOREST -> {
                val sat = adjustSaturation(r, g, b, 0.78f)
                val shadow = (1f - luma).pow(1.3f)
                floatArrayOf(
                    0.02f + sCurve(sat[0], 1.20f, 0.46f) * 0.94f - 0.02f * shadow,
                    0.025f + sCurve(sat[1], 1.22f, 0.45f) * 0.96f + 0.015f * shadow,
                    0.03f + sCurve(sat[2], 1.22f, 0.45f) * 0.96f + 0.030f * shadow
                )
            }
        }

        return floatArrayOf(
            out[0].coerceIn(0f, 1f),
            out[1].coerceIn(0f, 1f),
            out[2].coerceIn(0f, 1f)
        )
    }

    private fun sCurve(x: Float, contrast: Float, pivot: Float = 0.45f): Float {
        val v = x.coerceIn(0.0001f, 0.9999f)
        val p = pivot.coerceIn(0.1f, 0.9f)
        return if (v < p) {
            p * (v / p).pow(contrast)
        } else {
            1f - (1f - p) * ((1f - v) / (1f - p)).pow(contrast)
        }
    }

    private fun expandLogTo709(v: Float, blackFloor: Float, midPivot: Float, contrast: Float): Float {
        val normalized = ((v - blackFloor) / (1f - blackFloor)).coerceIn(0f, 1f)
        return sCurve(normalized, contrast, midPivot)
    }

    private fun adjustSaturation(r: Float, g: Float, b: Float, sat: Float): FloatArray {
        val y = 0.2126f * r + 0.7152f * g + 0.0722f * b
        return floatArrayOf(
            (y + (r - y) * sat).coerceIn(0f, 1f),
            (y + (g - y) * sat).coerceIn(0f, 1f),
            (y + (b - y) * sat).coerceIn(0f, 1f)
        )
    }
}
