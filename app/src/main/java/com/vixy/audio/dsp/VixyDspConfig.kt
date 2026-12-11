package com.vixy.audio.dsp

/**
 * Mandatory processing stage order in Vixy's DSP pipeline:
 * [NORMALIZER] MUST execute before [ENHANCER] so loudness is stabilized first
 * and tonal enhancement never drives the output into clipping or saturation.
 */
enum class DspStage {
    NORMALIZER,
    ENHANCER
}

enum class VixyDspPreset(
    val key: String,
    val labelEs: String,
    val summaryEs: String
) {
    NEUTRO(
        key = "neutro",
        labelEs = "Neutro",
        summaryEs = "Sin coloración tonal; conserva la dinámica original"
    ),
    EQUILIBRADO(
        key = "equilibrado",
        labelEs = "Equilibrado",
        summaryEs = "Calidez controlada en graves y presencia suave"
    ),
    ACTITUD(
        key = "actitud",
        labelEs = "Actitud",
        summaryEs = "Pegada firme en subgraves y brillo definido"
    ),
    CLARIDAD(
        key = "claridad",
        labelEs = "Claridad",
        summaryEs = "Voces en primer plano y agudos más aireados"
    );

    companion object {
        fun fromKey(raw: String?): VixyDspPreset =
            entries.firstOrNull { it.key.equals(raw, ignoreCase = true) } ?: NEUTRO
    }
}

data class NormalizerStageSpec(
    val enabled: Boolean,
    val mbcThresholdDb: Float,
    val mbcRatio: Float,
    val mbcPostGainDb: Float,
    val limiterThresholdDb: Float,
    val limiterRatio: Float,
    val fallbackGainMb: Int
)

data class EnhancerStageSpec(
    val enabled: Boolean,
    val bandCutoffsHz: FloatArray,
    val bandGainsDb: FloatArray,
    val bassBoostStrength: Short
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is EnhancerStageSpec) return false
        return enabled == other.enabled &&
            bandCutoffsHz.contentEquals(other.bandCutoffsHz) &&
            bandGainsDb.contentEquals(other.bandGainsDb) &&
            bassBoostStrength == other.bassBoostStrength
    }

    override fun hashCode(): Int {
        var result = enabled.hashCode()
        result = 31 * result + bandCutoffsHz.contentHashCode()
        result = 31 * result + bandGainsDb.contentHashCode()
        result = 31 * result + bassBoostStrength
        return result
    }
}

data class VixyResolvedDspChain(
    val orderedStages: List<DspStage>,
    val preset: VixyDspPreset,
    val normalizer: NormalizerStageSpec,
    val enhancer: EnhancerStageSpec,
    val peakCeilingDb: Float
)

data class AudioDspConfig(
    val preset: VixyDspPreset = VixyDspPreset.NEUTRO,
    val normalizerEnabled: Boolean = false,
    val enhancerEnabled: Boolean = false,
    val bassBoostEnabled: Boolean = false
) {
    val stageOrder: List<DspStage> = listOf(DspStage.NORMALIZER, DspStage.ENHANCER)

    fun resolveChain(): VixyResolvedDspChain {
        val profile = VixyDspPresets.forPreset(preset)
        val effectiveEnhancerEnabled = enhancerEnabled && preset != VixyDspPreset.NEUTRO
        val maxBoostDb = if (effectiveEnhancerEnabled) {
            profile.bandGainsDb.maxOrNull()?.coerceAtLeast(0f) ?: 0f
        } else {
            0f
        }

        // Protective ceiling: tighten limiter headroom proportionally when enhancer boosts bands,
        // preventing digital saturation or clipping after Stage 1 (Normalizer) -> Stage 2 (Enhancer).
        val safeLimiterThreshold = (profile.limiterThresholdDb - maxBoostDb * 0.15f)
            .coerceIn(-3.0f, -1.2f)
        val safePostGainDb = if (effectiveEnhancerEnabled) {
            (profile.mbcPostGainDb - maxBoostDb * 0.20f).coerceIn(0f, 2.5f)
        } else {
            profile.mbcPostGainDb.coerceIn(0f, 2.5f)
        }

        val normalizerSpec = NormalizerStageSpec(
            enabled = normalizerEnabled || effectiveEnhancerEnabled,
            mbcThresholdDb = profile.mbcThresholdDb,
            mbcRatio = if (normalizerEnabled) profile.mbcRatio else 1.25f,
            mbcPostGainDb = if (normalizerEnabled) safePostGainDb else 0.0f,
            limiterThresholdDb = safeLimiterThreshold,
            limiterRatio = 10.0f,
            fallbackGainMb = if (normalizerEnabled) {
                if (effectiveEnhancerEnabled) 250 else 350
            } else {
                0
            }
        )

        val bandGains = if (effectiveEnhancerEnabled) {
            FloatArray(profile.bandGainsDb.size) { idx ->
                profile.bandGainsDb[idx].coerceIn(-4.5f, 4.5f)
            }
        } else {
            FloatArray(profile.bandGainsDb.size) { 0f }
        }

        val effectiveBassStrength: Short = when {
            bassBoostEnabled && effectiveEnhancerEnabled ->
                maxOf(profile.bassBoostStrength.toInt(), 360).coerceAtMost(450).toShort()
            bassBoostEnabled -> 450
            effectiveEnhancerEnabled -> profile.bassBoostStrength
            else -> 0
        }

        val enhancerSpec = EnhancerStageSpec(
            enabled = effectiveEnhancerEnabled || bassBoostEnabled,
            bandCutoffsHz = DEFAULT_BAND_CUTOFFS_HZ.copyOf(),
            bandGainsDb = bandGains,
            bassBoostStrength = effectiveBassStrength
        )

        return VixyResolvedDspChain(
            orderedStages = listOf(DspStage.NORMALIZER, DspStage.ENHANCER),
            preset = preset,
            normalizer = normalizerSpec,
            enhancer = enhancerSpec,
            peakCeilingDb = safeLimiterThreshold
        )
    }

    companion object {
        val DEFAULT_BAND_CUTOFFS_HZ = floatArrayOf(80f, 250f, 1_000f, 4_000f, 16_000f)
    }
}

data class VixyDspPresetProfile(
    val preset: VixyDspPreset,
    val mbcThresholdDb: Float,
    val mbcRatio: Float,
    val mbcPostGainDb: Float,
    val limiterThresholdDb: Float,
    val bandGainsDb: FloatArray,
    val bassBoostStrength: Short
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is VixyDspPresetProfile) return false
        return preset == other.preset &&
            mbcThresholdDb == other.mbcThresholdDb &&
            mbcRatio == other.mbcRatio &&
            mbcPostGainDb == other.mbcPostGainDb &&
            limiterThresholdDb == other.limiterThresholdDb &&
            bandGainsDb.contentEquals(other.bandGainsDb) &&
            bassBoostStrength == other.bassBoostStrength
    }

    override fun hashCode(): Int {
        var result = preset.hashCode()
        result = 31 * result + mbcThresholdDb.hashCode()
        result = 31 * result + mbcRatio.hashCode()
        result = 31 * result + mbcPostGainDb.hashCode()
        result = 31 * result + limiterThresholdDb.hashCode()
        result = 31 * result + bandGainsDb.contentHashCode()
        result = 31 * result + bassBoostStrength
        return result
    }
}

object VixyDspPresets {

    private val profiles: Map<VixyDspPreset, VixyDspPresetProfile> = mapOf(
        VixyDspPreset.NEUTRO to VixyDspPresetProfile(
            preset = VixyDspPreset.NEUTRO,
            mbcThresholdDb = -18.0f,
            mbcRatio = 1.8f,
            mbcPostGainDb = 2.0f,
            limiterThresholdDb = -1.5f,
            bandGainsDb = floatArrayOf(0.0f, 0.0f, 0.0f, 0.0f, 0.0f),
            bassBoostStrength = 0
        ),
        VixyDspPreset.EQUILIBRADO to VixyDspPresetProfile(
            preset = VixyDspPreset.EQUILIBRADO,
            mbcThresholdDb = -18.0f,
            mbcRatio = 2.0f,
            mbcPostGainDb = 2.2f,
            limiterThresholdDb = -1.5f,
            bandGainsDb = floatArrayOf(1.8f, 0.9f, 0.0f, 1.1f, 1.5f),
            bassBoostStrength = 220
        ),
        VixyDspPreset.ACTITUD to VixyDspPresetProfile(
            preset = VixyDspPreset.ACTITUD,
            mbcThresholdDb = -17.0f,
            mbcRatio = 2.2f,
            mbcPostGainDb = 2.4f,
            limiterThresholdDb = -1.8f,
            bandGainsDb = floatArrayOf(3.6f, 1.8f, -0.4f, 2.2f, 3.0f),
            bassBoostStrength = 380
        ),
        VixyDspPreset.CLARIDAD to VixyDspPresetProfile(
            preset = VixyDspPreset.CLARIDAD,
            mbcThresholdDb = -19.0f,
            mbcRatio = 2.0f,
            mbcPostGainDb = 2.1f,
            limiterThresholdDb = -1.5f,
            bandGainsDb = floatArrayOf(-0.6f, 0.7f, 2.8f, 3.4f, 2.2f),
            bassBoostStrength = 100
        )
    )

    fun forPreset(preset: VixyDspPreset): VixyDspPresetProfile =
        profiles[preset] ?: profiles.getValue(VixyDspPreset.NEUTRO)
}
