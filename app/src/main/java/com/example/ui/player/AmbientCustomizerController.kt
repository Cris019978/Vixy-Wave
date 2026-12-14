package com.example.ui.player

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import com.example.R
import com.example.data.preferences.AmbientAction
import com.example.data.preferences.AmbientCustomConfig
import com.example.data.preferences.AmbientCustomGesture
import com.example.data.preferences.AmbientElementId
import com.example.data.preferences.AmbientGestureSensitivity
import com.example.data.preferences.AmbientPoint
import com.example.data.preferences.AmbientRingMode
import com.example.databinding.LayoutWireframeAmbientCustomizerBinding
import com.example.theme.VeyraResolvedColors
import com.example.ui.views.AmbientGesturePadView
import com.example.ui.views.AmbientGestureRecognizer
import com.example.ui.views.AmbientGestureThumbnailView
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.materialswitch.MaterialSwitch
import kotlin.math.roundToInt

/**
 * Controller for the Settings -> Appearance -> Ambient Mode Grid Customizer sub-screen.
 * Lets users rearrange elements with 1:1 moving touchboxes, remap every button/option action,
 * configure activation triggers & sensitivity, and create or live-test custom gestures saved
 * in compact cache format.
 */
class AmbientCustomizerController(
    private val context: Context,
    private val binding: LayoutWireframeAmbientCustomizerBinding,
    private val onBack: () -> Unit,
    private val onUpdateConfig: ((AmbientCustomConfig) -> AmbientCustomConfig) -> Unit,
    private val onUpdateElementPosition: (AmbientElementId, Float, Float) -> Unit,
    private val onAddCustomGesture: (String, AmbientAction, List<AmbientPoint>) -> Unit,
    private val onToggleCustomGesture: (String, Boolean) -> Unit,
    private val onDeleteCustomGesture: (String) -> Unit,
    private val onResetDefaults: () -> Unit,
    private val onTestAction: (AmbientAction) -> Unit
) {

    private val density = context.resources.displayMetrics.density
    private var latestConfig: AmbientCustomConfig = AmbientCustomConfig()
    private var latestPalette: VeyraResolvedColors? = null
    private var selectedElementId: AmbientElementId? = null
    private var isSyncingSwitch = false

    private val gridCards: Map<AmbientElementId, View> = mapOf(
        AmbientElementId.CURRENT_DISC to binding.cardGridCurrentDisc,
        AmbientElementId.NEXT_DISC to binding.cardGridNextDisc,
        AmbientElementId.TOP_HEADER to binding.cardGridHeader,
        AmbientElementId.TIME_BAR to binding.cardGridTimeBar,
        AmbientElementId.LYRICS to binding.cardGridLyrics,
        AmbientElementId.FAVORITE_BTN to binding.cardGridFavBtn,
        AmbientElementId.EXIT_BTN to binding.cardGridExitBtn,
        AmbientElementId.EXTRA_ACTION_BTN to binding.cardGridExtraBtn
    )

    init {
        binding.btnAmbientCustomBack.setOnClickListener { onBack() }
        binding.btnAmbientCustomReset.setOnClickListener {
            selectedElementId = null
            onResetDefaults()
        }

        binding.rowShowAmbientTouchboxes.setOnClickListener {
            binding.switchShowAmbientTouchboxes.toggle()
        }
        binding.switchShowAmbientTouchboxes.setOnCheckedChangeListener { _, isChecked ->
            if (!isSyncingSwitch) {
                onUpdateConfig { it.copy(showTouchboxesInAmbient = isChecked) }
            }
        }

        binding.ambientLayoutEditor.onElementTapped = { id ->
            selectedElementId = id
            binding.ambientLayoutEditor.setSelectedElement(id)
            showElementSheet(id)
        }
        binding.ambientLayoutEditor.onElementMovedLive = { id, _, _ ->
            selectedElementId = id
        }
        binding.ambientLayoutEditor.onElementMoveCommitted = { id, xNorm, yNorm ->
            selectedElementId = id
            onUpdateElementPosition(id, xNorm, yNorm)
        }

        gridCards.forEach { (id, card) ->
            card.setOnClickListener {
                selectedElementId = id
                binding.ambientLayoutEditor.setSelectedElement(id)
                showElementSheet(id)
            }
        }
        binding.cardGridActivation.setOnClickListener { showActivationSheet() }
        binding.cardGridGestureStudio.setOnClickListener { showGestureStudioSheet() }
    }

    fun render(config: AmbientCustomConfig, cacheBytes: Int, palette: VeyraResolvedColors) {
        latestConfig = config
        latestPalette = palette

        binding.tvAmbientCacheSize.text = context.getString(R.string.ambient_custom_cache_fmt, cacheBytes)
        binding.tvAmbientCacheSize.background = makeRoundedRect(
            fill = palette.elevatedSurface,
            stroke = palette.hairline,
            radiusDp = 12f
        )
        binding.tvAmbientCacheSize.setTextColor(palette.textSecondary)
        binding.btnAmbientCustomReset.setTextColor(palette.accent)
        binding.tvAmbientCustomTitle.setTextColor(palette.textPrimary)
        binding.btnAmbientCustomBack.imageTintList = ColorStateList.valueOf(palette.textPrimary)

        binding.cardAmbientLayoutStage.background = makeRoundedRect(
            fill = palette.elevatedSurface,
            stroke = palette.hairline,
            radiusDp = 18f
        )
        binding.tvAmbientStageTitle.setTextColor(palette.textPrimary)
        binding.tvAmbientStageHint.setTextColor(palette.textSecondary)
        binding.tvShowAmbientTouchboxes.setTextColor(palette.textPrimary)
        binding.tvAmbientGridHeader.setTextColor(palette.textPrimary)
        binding.tvAmbientGesturesSectionTitle.setTextColor(palette.textPrimary)
        binding.cardAmbientCustomGesturesList.background = makeRoundedRect(
            fill = palette.elevatedSurface,
            stroke = palette.hairline,
            radiusDp = 18f
        )
        binding.tvAmbientGesturesEmpty.setTextColor(palette.textSecondary)

        isSyncingSwitch = true
        if (binding.switchShowAmbientTouchboxes.isChecked != config.showTouchboxesInAmbient) {
            binding.switchShowAmbientTouchboxes.isChecked = config.showTouchboxesInAmbient
        }
        isSyncingSwitch = false
        styleSwitch(binding.switchShowAmbientTouchboxes, palette)

        binding.ambientLayoutEditor.setThemeColors(
            accent = palette.accent,
            stageBg = if (palette.isLightTheme) 0xFF1F2422.toInt() else 0xFF0E1110.toInt(),
            foreground = Color.WHITE,
            stroke = palette.hairline
        )
        binding.ambientLayoutEditor.setConfig(config, selectedElementId)

        // Theme and populate grid tiles
        val cardBg = makeRoundedRect(palette.elevatedSurface, palette.hairline, 16f)
        val accentTint = ColorStateList.valueOf(palette.accent)
        val primaryTitles = listOf(
            binding.tvGridCurrentDiscTitle,
            binding.tvGridNextDiscTitle,
            binding.tvGridHeaderTitle,
            binding.tvGridTimeBarTitle,
            binding.tvGridLyricsTitle,
            binding.tvGridFavBtnTitle,
            binding.tvGridExitBtnTitle,
            binding.tvGridExtraBtnTitle,
            binding.tvGridActivationTitle,
            binding.tvGridGestureStudioTitle
        )
        primaryTitles.forEach { it.setTextColor(palette.textPrimary) }

        val subs = listOf(
            binding.tvGridCurrentDiscSub,
            binding.tvGridNextDiscSub,
            binding.tvGridHeaderSub,
            binding.tvGridTimeBarSub,
            binding.tvGridLyricsSub,
            binding.tvGridFavBtnSub,
            binding.tvGridExitBtnSub,
            binding.tvGridExtraBtnSub,
            binding.tvGridActivationSub,
            binding.tvGridGestureStudioSub
        )
        subs.forEach { it.setTextColor(palette.textSecondary) }

        listOf(
            binding.ivGridCurrentDisc,
            binding.ivGridNextDisc,
            binding.ivGridHeader,
            binding.ivGridTimeBar,
            binding.ivGridLyrics,
            binding.ivGridFavBtn,
            binding.ivGridExitBtn,
            binding.ivGridExtraBtn,
            binding.ivGridActivation,
            binding.ivGridGestureStudio
        ).forEach { it.imageTintList = accentTint }

        gridCards.values.forEach { card ->
            card.background = makeRoundedRect(palette.elevatedSurface, palette.hairline, 16f)
        }
        binding.cardGridActivation.background = cardBg
        binding.cardGridGestureStudio.background = makeRoundedRect(palette.elevatedSurface, palette.hairline, 16f)

        binding.tvGridCurrentDiscSub.text = elementSummary(config, AmbientElementId.CURRENT_DISC)
        binding.tvGridNextDiscSub.text = elementSummary(config, AmbientElementId.NEXT_DISC)
        binding.tvGridHeaderSub.text = actionLabel(config.headerDoubleTapAction)
        binding.tvGridTimeBarSub.text = elementSummary(config, AmbientElementId.TIME_BAR)
        binding.tvGridLyricsSub.text = actionLabel(config.lyricsTapAction)
        binding.tvGridFavBtnSub.text = elementSummary(config, AmbientElementId.FAVORITE_BTN)
        binding.tvGridExitBtnSub.text = elementSummary(config, AmbientElementId.EXIT_BTN)
        binding.tvGridExtraBtnSub.text = elementSummary(config, AmbientElementId.EXTRA_ACTION_BTN)
        binding.tvGridActivationSub.text =
            "${context.getString(config.gestureSensitivity.labelRes)} · ${context.getString(config.ringMode.labelRes)}"
        binding.tvGridGestureStudioSub.text =
            context.getString(R.string.ambient_grid_gesture_sub_fmt, config.customGestures.size)

        renderSavedGesturesList(config.customGestures, palette)
    }

    private fun elementSummary(config: AmbientCustomConfig, id: AmbientElementId): String {
        val el = config.element(id)
        val scalePct = (el.scale * 100f).roundToInt()
        if (!el.visible) return "Oculto · $scalePct%"
        return if (id.supportsActions && el.primaryAction != AmbientAction.NONE) {
            "${actionLabel(el.primaryAction)} · $scalePct%"
        } else {
            "Visible · $scalePct%"
        }
    }

    private fun renderSavedGesturesList(gestures: List<AmbientCustomGesture>, palette: VeyraResolvedColors) {
        val container = binding.ambientSavedGesturesContainer
        container.removeAllViews()
        binding.tvAmbientGesturesEmpty.visibility = if (gestures.isEmpty()) View.VISIBLE else View.GONE
        if (gestures.isEmpty()) return

        gestures.forEachIndexed { idx, gesture ->
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(4), dp(8), dp(2), dp(8))
            }

            val thumb = AmbientGestureThumbnailView(context).apply {
                layoutParams = LinearLayout.LayoutParams(dp(46), dp(46))
                background = makeRoundedRect(palette.cardElevated, palette.hairline, 12f)
                setGesture(gesture.points, palette.accent)
            }
            row.addView(thumb)

            val info = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginStart = dp(12)
                    marginEnd = dp(8)
                }
            }
            val tvName = TextView(context).apply {
                text = gesture.name
                textSize = 14f
                setTypeface(null, Typeface.BOLD)
                setTextColor(palette.textPrimary)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            val tvAction = TextView(context).apply {
                text = actionLabel(gesture.action)
                textSize = 12f
                setTextColor(palette.textSecondary)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            info.addView(tvName)
            info.addView(tvAction)
            row.addView(info)

            val toggle = MaterialSwitch(context).apply {
                isChecked = gesture.enabled
                styleSwitch(this, palette)
                setOnCheckedChangeListener { _, isChecked ->
                    onToggleCustomGesture(gesture.id, isChecked)
                }
            }
            row.addView(toggle)

            val btnDelete = ImageButton(context).apply {
                layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
                setImageResource(R.drawable.ic_delete)
                imageTintList = ColorStateList.valueOf(palette.textSecondary)
                background = null
                contentDescription = "Eliminar gesto ${gesture.name}"
                setPadding(dp(12), dp(12), dp(12), dp(12))
                scaleType = ImageView.ScaleType.CENTER_INSIDE
                setOnClickListener { onDeleteCustomGesture(gesture.id) }
            }
            row.addView(btnDelete)

            container.addView(row)
            if (idx < gestures.lastIndex) {
                container.addView(View(context).apply {
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1))
                    setBackgroundColor(palette.hairline)
                })
            }
        }
    }

    private fun showElementSheet(id: AmbientElementId) {
        val palette = latestPalette ?: return
        val dialog = BottomSheetDialog(context, R.style.Theme_Vixy_BottomSheetDialog)
        val scroll = ScrollView(context)
        val root = createSheetRoot(palette)
        scroll.addView(root)

        val current = latestConfig.element(id)

        // Header + Reset element
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(TextView(context).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            text = context.getString(id.titleRes)
            textSize = 18f
            setTypeface(null, Typeface.BOLD)
            setTextColor(palette.textPrimary)
        })
        header.addView(TextView(context).apply {
            text = context.getString(R.string.ambient_custom_reset)
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            setTextColor(palette.accent)
            setPadding(dp(10), dp(12), dp(6), dp(12))
            setOnClickListener {
                val def = AmbientCustomConfig.defaultElements().getValue(id)
                onUpdateConfig { cfg -> cfg.withUpdatedElement(id) { def } }
                dialog.dismiss()
            }
        })
        root.addView(header)

        // Visible Switch
        val visRow = createSwitchRow(
            title = "Mostrar elemento",
            checked = current.visible,
            palette = palette
        ) { isChecked ->
            onUpdateConfig { cfg -> cfg.withUpdatedElement(id) { it.copy(visible = isChecked) } }
        }
        root.addView(visRow)

        // Position X Slider (moves touchbox horizontally)
        val tvX = createSectionLabel("Posición horizontal: ${(current.xNorm * 100f).roundToInt()}%", palette)
        root.addView(tvX)
        val seekX = createPercentSeekBar(
            minPct = 5,
            maxPct = 95,
            currentPct = (current.xNorm * 100f).roundToInt(),
            palette = palette
        ) { pct ->
            tvX.text = "Posición horizontal: $pct%"
            onUpdateConfig { cfg -> cfg.withUpdatedElement(id) { it.copy(xNorm = pct / 100f) } }
        }
        root.addView(seekX)

        // Position Y Slider (moves touchbox vertically)
        val tvY = createSectionLabel("Posición vertical: ${(current.yNorm * 100f).roundToInt()}%", palette)
        root.addView(tvY)
        val seekY = createPercentSeekBar(
            minPct = 6,
            maxPct = 94,
            currentPct = (current.yNorm * 100f).roundToInt(),
            palette = palette
        ) { pct ->
            tvY.text = "Posición vertical: $pct%"
            onUpdateConfig { cfg -> cfg.withUpdatedElement(id) { it.copy(yNorm = pct / 100f) } }
        }
        root.addView(seekY)

        // Scale Slider
        val tvScale = createSectionLabel("Tamaño / touchbox: ${(current.scale * 100f).roundToInt()}%", palette)
        root.addView(tvScale)
        val seekScale = createPercentSeekBar(
            minPct = 65,
            maxPct = 145,
            currentPct = (current.scale * 100f).roundToInt(),
            palette = palette
        ) { pct ->
            tvScale.text = "Tamaño / touchbox: $pct%"
            onUpdateConfig { cfg -> cfg.withUpdatedElement(id) { it.copy(scale = pct / 100f) } }
        }
        root.addView(seekScale)

        if (id.supportsActions) {
            root.addView(createSectionLabel("Acción principal (al tocar)", palette))
            root.addView(buildActionChipRow(current.primaryAction, palette) { chosen ->
                onUpdateConfig { cfg -> cfg.withUpdatedElement(id) { it.copy(primaryAction = chosen) } }
            })

            if (id == AmbientElementId.FAVORITE_BTN ||
                id == AmbientElementId.EXIT_BTN ||
                id == AmbientElementId.EXTRA_ACTION_BTN
            ) {
                root.addView(createSectionLabel("Acción secundaria (mantener pulsado)", palette))
                root.addView(buildActionChipRow(current.secondaryAction, palette) { chosen ->
                    onUpdateConfig { cfg -> cfg.withUpdatedElement(id) { it.copy(secondaryAction = chosen) } }
                })
            }
        }

        dialog.setContentView(scroll)
        dialog.show()
    }

    private fun showActivationSheet() {
        val palette = latestPalette ?: return
        val dialog = BottomSheetDialog(context, R.style.Theme_Vixy_BottomSheetDialog)
        val scroll = ScrollView(context)
        val root = createSheetRoot(palette)
        scroll.addView(root)

        val cfg = latestConfig
        root.addView(TextView(context).apply {
            text = context.getString(R.string.ambient_grid_activation_title)
            textSize = 18f
            setTypeface(null, Typeface.BOLD)
            setTextColor(palette.textPrimary)
            setPadding(0, 0, 0, dp(8))
        })

        root.addView(createSwitchRow(
            title = "Mostrar botón flotante al girar horizontal",
            checked = cfg.autoTiltPromptEnabled,
            palette = palette
        ) { checked ->
            onUpdateConfig { it.copy(autoTiltPromptEnabled = checked) }
        })

        root.addView(createSwitchRow(
            title = "Entrar automático al girar en horizontal",
            checked = cfg.autoEnterOnLandscape,
            palette = palette
        ) { checked ->
            onUpdateConfig { it.copy(autoEnterOnLandscape = checked) }
        })

        root.addView(createSwitchRow(
            title = "Doble toque en carátula (modo vertical)",
            checked = cfg.portraitDoubleTapEnter,
            palette = palette
        ) { checked ->
            onUpdateConfig { it.copy(portraitDoubleTapEnter = checked) }
        })

        root.addView(createSectionLabel("Sensibilidad de gestos", palette))
        val sensGroup = ChipGroup(context).apply {
            isSingleSelection = true
            isSelectionRequired = true
        }
        AmbientGestureSensitivity.entries.forEach { sens ->
            val chip = createThemedChip(context.getString(sens.labelRes), sens == cfg.gestureSensitivity, palette)
            chip.setOnClickListener {
                onUpdateConfig { c -> c.copy(gestureSensitivity = sens) }
            }
            sensGroup.addView(chip)
        }
        root.addView(sensGroup)

        root.addView(createSectionLabel("Anillo negro del disco principal", palette))
        val ringGroup = ChipGroup(context).apply {
            isSingleSelection = true
            isSelectionRequired = true
        }
        AmbientRingMode.entries.forEach { mode ->
            val chip = createThemedChip(context.getString(mode.labelRes), mode == cfg.ringMode, palette)
            chip.setOnClickListener {
                onUpdateConfig { c -> c.copy(ringMode = mode) }
            }
            ringGroup.addView(chip)
        }
        root.addView(ringGroup)

        root.addView(createSectionLabel("Doble toque arriba (encabezado)", palette))
        root.addView(buildActionChipRow(cfg.headerDoubleTapAction, palette) { act ->
            onUpdateConfig { c -> c.copy(headerDoubleTapAction = act) }
        })

        root.addView(createSectionLabel("Deslizar encabezado hacia abajo", palette))
        root.addView(buildActionChipRow(cfg.headerSwipeDownAction, palette) { act ->
            onUpdateConfig { c -> c.copy(headerSwipeDownAction = act) }
        })

        root.addView(createSectionLabel("Deslizar disco derecho a la izquierda", palette))
        root.addView(buildActionChipRow(cfg.discSwipeLeftAction, palette) { act ->
            onUpdateConfig { c -> c.copy(discSwipeLeftAction = act) }
        })

        root.addView(createSectionLabel("Deslizar disco actual a la derecha", palette))
        root.addView(buildActionChipRow(cfg.discSwipeRightAction, palette) { act ->
            onUpdateConfig { c -> c.copy(discSwipeRightAction = act) }
        })

        root.addView(createSectionLabel("Toque en letras", palette))
        root.addView(buildActionChipRow(cfg.lyricsTapAction, palette) { act ->
            onUpdateConfig { c -> c.copy(lyricsTapAction = act) }
        })

        dialog.setContentView(scroll)
        dialog.show()
    }

    private fun showGestureStudioSheet() {
        val palette = latestPalette ?: return
        val dialog = BottomSheetDialog(context, R.style.Theme_Vixy_BottomSheetDialog)
        val scroll = ScrollView(context)
        val root = createSheetRoot(palette)
        scroll.addView(root)

        root.addView(TextView(context).apply {
            text = context.getString(R.string.ambient_grid_gesture_title)
            textSize = 18f
            setTypeface(null, Typeface.BOLD)
            setTextColor(palette.textPrimary)
            setPadding(0, 0, 0, dp(8))
        })

        var isDetectMode = false
        var chosenAction = AmbientAction.TOGGLE_EQ
        var capturedPoints: List<AmbientPoint> = emptyList()

        val modeGroup = ChipGroup(context).apply {
            isSingleSelection = true
            isSelectionRequired = true
        }
        val chipCreate = createThemedChip("Crear gesto", true, palette)
        val chipDetect = createThemedChip("Detectar en vivo", false, palette)
        modeGroup.addView(chipCreate)
        modeGroup.addView(chipDetect)
        root.addView(modeGroup)

        val pad = AmbientGesturePadView(context).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(196)).apply {
                topMargin = dp(10)
            }
            setThemeColors(
                accent = palette.accent,
                bg = if (palette.isLightTheme) 0xFF1F2422.toInt() else 0xFF0E1110.toInt(),
                guide = 0x26FFFFFF,
                hint = 0x88FFFFFF.toInt()
            )
            savedGestures = latestConfig.customGestures
            sensitivity = latestConfig.gestureSensitivity
        }
        root.addView(pad)

        val statusBar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(6), 0, dp(4))
        }
        val tvPadStatus = TextView(context).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            text = "Dibuja un trazo (ej. V, Z, círculo, flecha)"
            textSize = 12.5f
            setTextColor(palette.textSecondary)
        }
        val btnClear = TextView(context).apply {
            text = "Limpiar"
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            setTextColor(palette.accent)
            setPadding(dp(10), dp(10), dp(4), dp(10))
            setOnClickListener {
                pad.clearStroke(notify = true)
            }
        }
        statusBar.addView(tvPadStatus)
        statusBar.addView(btnClear)
        root.addView(statusBar)

        val createPanel = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val etName = EditText(context).apply {
            hint = "Nombre del gesto (ej. Trazo EQ)"
            setTextColor(palette.textPrimary)
            setHintTextColor(palette.textMuted)
            textSize = 14.5f
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = makeRoundedRect(palette.cardElevated, palette.hairline, 12f)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(6)
            }
        }
        createPanel.addView(etName)
        createPanel.addView(createSectionLabel("Acción al detectar este gesto", palette))
        createPanel.addView(buildActionChipRow(chosenAction, palette) { act ->
            chosenAction = act
        })

        val btnSave = MaterialButton(context).apply {
            text = "Guardar gesto en caché"
            isEnabled = false
            setTextColor(if (ColorUtils.calculateLuminance(palette.accent) > 0.5) Color.BLACK else Color.WHITE)
            backgroundTintList = ColorStateList.valueOf(palette.accent)
            cornerRadius = dp(14)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48)).apply {
                topMargin = dp(12)
            }
            setOnClickListener {
                if (capturedPoints.size >= AmbientGestureRecognizer.SAMPLE_COUNT) {
                    onAddCustomGesture(etName.text.toString(), chosenAction, capturedPoints)
                    dialog.dismiss()
                }
            }
        }
        createPanel.addView(btnSave)
        root.addView(createPanel)

        val detectPanel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(dp(12), dp(12), dp(12), dp(12))
            background = makeRoundedRect(palette.cardElevated, palette.hairline, 14f)
        }
        val tvDetectTitle = TextView(context).apply {
            text = "Dibuja uno de tus gestos arriba para probar la detección"
            textSize = 14f
            setTypeface(null, Typeface.BOLD)
            setTextColor(palette.textPrimary)
        }
        val tvDetectDetail = TextView(context).apply {
            text = "Gestos activos: ${latestConfig.customGestures.count { it.enabled }}"
            textSize = 12.5f
            setTextColor(palette.textSecondary)
            setPadding(0, dp(4), 0, 0)
        }
        detectPanel.addView(tvDetectTitle)
        detectPanel.addView(tvDetectDetail)
        root.addView(detectPanel)

        pad.onStrokeCaptured = { pts ->
            capturedPoints = pts
            btnSave.isEnabled = true
            tvPadStatus.text = "Trazo capturado (${pts.size} puntos compactos)"
            tvPadStatus.setTextColor(palette.accent)
        }
        pad.onStrokeCleared = {
            capturedPoints = emptyList()
            btnSave.isEnabled = false
            tvPadStatus.text = if (isDetectMode) {
                "Dibuja un gesto guardado para detectarlo"
            } else {
                "Dibuja un trazo (ej. V, Z, círculo, flecha)"
            }
            tvPadStatus.setTextColor(palette.textSecondary)
        }
        pad.onGestureTested = { match ->
            if (match != null) {
                val pct = (match.confidence * 100f).roundToInt()
                tvDetectTitle.text = "Detectado: ${match.gesture.name} ($pct%)"
                tvDetectTitle.setTextColor(palette.accent)
                tvDetectDetail.text = "Acción ejecutada: ${actionLabel(match.gesture.action)}"
                onTestAction(match.gesture.action)
            } else {
                tvDetectTitle.text = "Sin coincidencia"
                tvDetectTitle.setTextColor(palette.textPrimary)
                tvDetectDetail.text = if (latestConfig.customGestures.none { it.enabled }) {
                    "Primero crea y activa al menos un gesto en la pestaña Crear."
                } else {
                    "Intenta dibujar el trazo más similar o ajusta la sensibilidad."
                }
            }
        }

        chipCreate.setOnClickListener {
            isDetectMode = false
            pad.isTestMode = false
            pad.hintLabel = "Dibuja aquí tu gesto con un trazo"
            pad.clearStroke(notify = true)
            createPanel.visibility = View.VISIBLE
            detectPanel.visibility = View.GONE
        }
        chipDetect.setOnClickListener {
            isDetectMode = true
            pad.isTestMode = true
            pad.savedGestures = latestConfig.customGestures
            pad.sensitivity = latestConfig.gestureSensitivity
            pad.hintLabel = "Traza para probar detección en vivo"
            pad.clearStroke(notify = true)
            createPanel.visibility = View.GONE
            detectPanel.visibility = View.VISIBLE
        }

        dialog.setContentView(scroll)
        dialog.show()
    }

    private fun createSheetRoot(palette: VeyraResolvedColors): LinearLayout =
        LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(18), dp(20), dp(24))
            setBackgroundColor(palette.elevatedSurface)
        }

    private fun createSectionLabel(label: String, palette: VeyraResolvedColors): TextView =
        TextView(context).apply {
            text = label
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            setTextColor(palette.textPrimary)
            setPadding(0, dp(12), 0, dp(4))
        }

    private fun createSwitchRow(
        title: String,
        checked: Boolean,
        palette: VeyraResolvedColors,
        onToggle: (Boolean) -> Unit
    ): LinearLayout {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(48)
        }
        val tv = TextView(context).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            text = title
            textSize = 14f
            setTextColor(palette.textPrimary)
        }
        val sw = MaterialSwitch(context).apply {
            isChecked = checked
            styleSwitch(this, palette)
            setOnCheckedChangeListener { _, isChecked -> onToggle(isChecked) }
        }
        row.setOnClickListener { sw.toggle() }
        row.addView(tv)
        row.addView(sw)
        return row
    }

    private fun createPercentSeekBar(
        minPct: Int,
        maxPct: Int,
        currentPct: Int,
        palette: VeyraResolvedColors,
        onChanged: (Int) -> Unit
    ): SeekBar = SeekBar(context).apply {
        max = (maxPct - minPct).coerceAtLeast(1)
        progress = (currentPct - minPct).coerceIn(0, max)
        progressTintList = ColorStateList.valueOf(palette.accent)
        thumbTintList = ColorStateList.valueOf(palette.textPrimary)
        minimumHeight = dp(44)
        setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) onChanged(minPct + progress)
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
        })
    }

    private fun buildActionChipRow(
        selected: AmbientAction,
        palette: VeyraResolvedColors,
        onSelect: (AmbientAction) -> Unit
    ): HorizontalScrollView {
        val scroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
        }
        val group = ChipGroup(context).apply {
            isSingleSelection = true
            isSelectionRequired = true
            setChipSpacing(dp(8))
        }
        AmbientAction.entries.forEach { act ->
            val chip = createThemedChip(actionLabel(act), act == selected, palette)
            chip.setOnClickListener { onSelect(act) }
            group.addView(chip)
        }
        scroll.addView(group)
        return scroll
    }

    private fun createThemedChip(
        label: String,
        selected: Boolean,
        palette: VeyraResolvedColors
    ): Chip = Chip(context).apply {
        text = label
        isCheckable = true
        isChecked = selected
        val states = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
        chipBackgroundColor = ColorStateList(
            states,
            intArrayOf(
                ColorUtils.setAlphaComponent(palette.accent, 52),
                palette.cardElevated
            )
        )
        chipStrokeWidth = 1f * density
        chipStrokeColor = ColorStateList(
            states,
            intArrayOf(palette.accent, palette.hairline)
        )
        setTextColor(
            ColorStateList(states, intArrayOf(palette.accent, palette.textPrimary))
        )
    }

    private fun styleSwitch(sw: MaterialSwitch, palette: VeyraResolvedColors) {
        val states = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
        sw.trackTintList = ColorStateList(
            states,
            intArrayOf(palette.accent, ColorUtils.setAlphaComponent(palette.textSecondary, 60))
        )
        sw.thumbTintList = ColorStateList.valueOf(Color.WHITE)
    }

    private fun actionLabel(action: AmbientAction): String =
        context.getString(action.labelRes)

    private fun makeRoundedRect(fill: Int, stroke: Int, radiusDp: Float): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radiusDp * density
            setColor(fill)
            setStroke((1f * density).toInt().coerceAtLeast(1), stroke)
        }

    private fun dp(value: Int): Int = (value * density).roundToInt()
}
