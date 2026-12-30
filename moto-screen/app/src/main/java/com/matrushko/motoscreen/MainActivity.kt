package com.matrushko.motoscreen

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.speech.RecognizerIntent
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.chip.Chip
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.matrushko.motoscreen.databinding.ActivityMainBinding

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var prefs: MotoPrefs
    private var suppressToggleCallbacks = false

    // Temporary draft when picking a map point from inside the Add/Edit favorite dialog
    private var pendingFavoriteIndex: Int? = null
    private var pendingFavoriteLabel: String = ""
    private var pickingForFavoriteDialog: Boolean = false

    private val stateListener: () -> Unit = {
        runOnUiThread { renderState() }
    }

    private val notifPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {
        renderPermissions()
    }

    private val voiceSearchLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val matches = result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
            val spoken = matches?.firstOrNull()?.trim()
            if (!spoken.isNullOrEmpty()) {
                binding.etDestination.setText(spoken)
                launchDirectNavigation(spoken)
            }
        }
    }

    private val mapPickerLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode != Activity.RESULT_OK || result.data == null) {
            pickingForFavoriteDialog = false
            return@registerForActivityResult
        }
        val coords = result.data?.getStringExtra(MapPickerActivity.RESULT_COORDS).orEmpty()
        val label = result.data?.getStringExtra(MapPickerActivity.RESULT_LABEL).orEmpty()
        val navigateNow = result.data?.getBooleanExtra(MapPickerActivity.RESULT_NAVIGATE_NOW, false) == true

        if (pickingForFavoriteDialog) {
            pickingForFavoriteDialog = false
            val prefillLabel = pendingFavoriteLabel.ifBlank {
                label.substringBefore(",").trim()
            }
            showFavoriteDialog(
                editIndex = pendingFavoriteIndex,
                prefillLabel = prefillLabel,
                prefillAddress = coords
            )
        } else {
            if (coords.isNotBlank()) {
                binding.etDestination.setText(coords)
                if (navigateNow) {
                    launchDirectNavigation(coords)
                } else {
                    Toast.makeText(
                        this,
                        "Punto cargado. Toca la flecha para ir o «+ Guardar destino».",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        prefs = MotoPrefs(this)
        setupControls()
        renderFavorites()
        renderState()
        renderPermissions()
    }

    override fun onStart() {
        super.onStart()
        MotoState.addListener(stateListener)
        renderState()
        renderPermissions()
    }

    override fun onStop() {
        MotoState.removeListener(stateListener)
        super.onStop()
    }

    private fun setupControls() {
        binding.btnToggleMoto.setOnClickListener {
            if (MotoState.isRunning) {
                sendServiceAction(MotoKeepAwakeService.ACTION_STOP)
            } else {
                startMotoService()
            }
        }

        binding.btnBlackoutNow.setOnClickListener {
            if (!Settings.canDrawOverlays(this)) {
                Toast.makeText(this, R.string.toast_need_overlay, Toast.LENGTH_LONG).show()
                openOverlayPermissionSettings()
                return@setOnClickListener
            }
            val intent = Intent(this, MotoKeepAwakeService::class.java).apply {
                action = MotoKeepAwakeService.ACTION_TOGGLE_BLACKOUT
            }
            ContextCompat.startForegroundService(this, intent)
        }

        binding.toggleBrightness.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (suppressToggleCallbacks || !isChecked) return@addOnButtonCheckedListener
            val level = when (checkedId) {
                R.id.btnBrightMax -> BrightnessLevel.MAX
                R.id.btnBrightMid -> BrightnessLevel.MID
                R.id.btnBrightLow -> BrightnessLevel.LOW
                R.id.btnBrightAuto -> BrightnessLevel.AUTO
                else -> BrightnessLevel.MAX
            }
            prefs.brightnessLevel = level
            if (MotoState.isRunning) {
                val intent = Intent(this, MotoKeepAwakeService::class.java).apply {
                    action = MotoKeepAwakeService.ACTION_SET_BRIGHTNESS
                    putExtra(MotoKeepAwakeService.EXTRA_BRIGHTNESS, level.name)
                }
                startService(intent)
            } else {
                MotoState.update(brightness = level)
            }
        }

        binding.etDestination.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_GO || actionId == EditorInfo.IME_ACTION_DONE) {
                val dest = binding.etDestination.text?.toString()?.trim().orEmpty()
                if (dest.isNotEmpty()) launchDirectNavigation(dest)
                true
            } else {
                false
            }
        }

        binding.btnGoNav.setOnClickListener {
            val dest = binding.etDestination.text?.toString()?.trim().orEmpty()
            if (dest.isEmpty()) {
                Toast.makeText(this, "Escribe, dicta o elige un punto en el mapa", Toast.LENGTH_SHORT).show()
            } else {
                launchDirectNavigation(dest)
            }
        }

        binding.btnVoiceDest.setOnClickListener {
            val speechIntent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(
                    RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                    RecognizerIntent.LANGUAGE_MODEL_FREE_FORM
                )
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, "es-ES")
                putExtra(RecognizerIntent.EXTRA_PROMPT, "¿A dónde quieres ir?")
            }
            try {
                voiceSearchLauncher.launch(speechIntent)
            } catch (_: Exception) {
                Toast.makeText(
                    this,
                    "No hay reconocimiento de voz disponible en este móvil",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }

        binding.btnPickOnMap.setOnClickListener {
            pickingForFavoriteDialog = false
            val intent = Intent(this, MapPickerActivity::class.java).apply {
                putExtra(MapPickerActivity.EXTRA_PICK_ONLY, false)
                putExtra(
                    MapPickerActivity.EXTRA_INITIAL_ADDRESS,
                    binding.etDestination.text?.toString()?.trim().orEmpty()
                )
            }
            mapPickerLauncher.launch(intent)
        }

        binding.toggleNavApp.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (suppressToggleCallbacks || !isChecked) return@addOnButtonCheckedListener
            prefs.navApp = if (checkedId == R.id.btnNavWaze) {
                NavApp.WAZE
            } else {
                NavApp.GOOGLE_MAPS
            }
        }

        binding.switchMaxBrightness.isChecked = prefs.maxBrightnessOnStart
        binding.switchMaxBrightness.setOnCheckedChangeListener { _, isChecked ->
            prefs.maxBrightnessOnStart = isChecked
        }

        binding.switchFloating.isChecked = prefs.showFloatingPill
        binding.switchFloating.setOnCheckedChangeListener { _, isChecked ->
            prefs.showFloatingPill = isChecked
            if (MotoState.isRunning) {
                sendServiceAction(MotoKeepAwakeService.ACTION_REFRESH_OVERLAY)
            }
        }

        binding.toggleWakeGesture.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (suppressToggleCallbacks || !isChecked) return@addOnButtonCheckedListener
            prefs.wakeGesture = if (checkedId == R.id.btnWakeLongPress) {
                WakeGesture.LONG_PRESS
            } else {
                WakeGesture.DOUBLE_TAP
            }
            if (MotoState.isRunning) {
                sendServiceAction(MotoKeepAwakeService.ACTION_REFRESH_OVERLAY)
            }
        }

        binding.btnPermOverlay.setOnClickListener { openOverlayPermissionSettings() }
        binding.btnPermNotif.setOnClickListener {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        binding.btnPermBattery.setOnClickListener { openBatterySettings() }
    }

    private fun startMotoService() {
        val intent = Intent(this, MotoKeepAwakeService::class.java).apply {
            action = MotoKeepAwakeService.ACTION_START
        }
        ContextCompat.startForegroundService(this, intent)
    }

    private fun sendServiceAction(action: String) {
        val intent = Intent(this, MotoKeepAwakeService::class.java).apply {
            this.action = action
        }
        startService(intent)
    }

    private fun launchDirectNavigation(destination: String) {
        if (!MotoState.isRunning) {
            startMotoService()
        }
        if (prefs.navApp == NavApp.WAZE) {
            launchWaze(destination)
        } else {
            launchGoogleMaps(destination)
        }
    }

    private fun launchWaze(destination: String) {
        val coords = parseLatLon(destination)
        val wazeUri = if (coords != null) {
            Uri.parse("https://waze.com/ul?ll=${coords.first},${coords.second}&navigate=yes")
        } else {
            Uri.parse("https://waze.com/ul?q=${Uri.encode(destination)}&navigate=yes")
        }
        val wazeIntent = Intent(Intent.ACTION_VIEW, wazeUri).apply {
            setPackage("com.waze")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            startActivity(wazeIntent)
        } catch (_: Exception) {
            Toast.makeText(
                this,
                "Waze no está instalado; abriendo en Google Maps",
                Toast.LENGTH_SHORT
            ).show()
            launchGoogleMaps(destination)
        }
    }

    private fun launchGoogleMaps(destination: String) {
        val uri = Uri.parse("google.navigation:q=${Uri.encode(destination)}&mode=d")
        val mapsIntent = Intent(Intent.ACTION_VIEW, uri).apply {
            setPackage("com.google.android.apps.maps")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            startActivity(mapsIntent)
        } catch (_: Exception) {
            val fallbackUri = Uri.parse(
                "https://www.google.com/maps/dir/?api=1&destination=${Uri.encode(destination)}&travelmode=driving"
            )
            startActivity(Intent(Intent.ACTION_VIEW, fallbackUri))
        }
    }

    private fun parseLatLon(raw: String): Pair<Double, Double>? {
        val parts = raw.split(",")
        if (parts.size != 2) return null
        val lat = parts[0].trim().toDoubleOrNull() ?: return null
        val lon = parts[1].trim().toDoubleOrNull() ?: return null
        if (lat !in -90.0..90.0 || lon !in -180.0..180.0) return null
        return Pair(lat, lon)
    }

    private fun renderFavorites() {
        val group = binding.chipGroupFavorites
        group.removeAllViews()

        val favorites = prefs.getFavorites()
        favorites.forEachIndexed { index, fav ->
            val chip = Chip(this).apply {
                text = fav.label
                chipBackgroundColor = ColorStateList.valueOf(getColor(R.color.surface_elevated))
                setTextColor(getColor(R.color.text_primary))
                chipStrokeColor = ColorStateList.valueOf(getColor(R.color.stroke_subtle))
                chipStrokeWidth = resources.displayMetrics.density
                isCloseIconVisible = false
                setOnClickListener { launchDirectNavigation(fav.address) }
                setOnLongClickListener {
                    showFavoriteDialog(
                        editIndex = index,
                        prefillLabel = fav.label,
                        prefillAddress = fav.address
                    )
                    true
                }
            }
            group.addView(chip)
        }

        val addChip = Chip(this).apply {
            text = "+ Guardar destino"
            chipBackgroundColor = ColorStateList.valueOf(getColor(R.color.accent_amber_soft))
            setTextColor(getColor(R.color.accent_amber))
            chipStrokeColor = ColorStateList.valueOf(getColor(R.color.accent_amber))
            chipStrokeWidth = resources.displayMetrics.density
            setOnClickListener {
                showFavoriteDialog(
                    editIndex = null,
                    prefillLabel = "",
                    prefillAddress = binding.etDestination.text?.toString()?.trim().orEmpty()
                )
            }
        }
        group.addView(addChip)
    }

    private fun showFavoriteDialog(
        editIndex: Int?,
        prefillLabel: String,
        prefillAddress: String
    ) {
        val isEditing = editIndex != null
        val density = resources.displayMetrics.density
        val pad = (20 * density).toInt()
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
        }
        val etLabel = EditText(this).apply {
            hint = "Nombre corto (ej. Casa, Trabajo)"
            setText(prefillLabel)
            setSelection(text.length)
        }
        val etAddress = EditText(this).apply {
            hint = "Dirección o coordenadas"
            setText(prefillAddress)
            setSelection(text.length)
        }
        val btnMap = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = "Seleccionar punto en el mapa"
            isAllCaps = false
            setTextColor(getColor(R.color.accent_amber))
            strokeColor = ColorStateList.valueOf(getColor(R.color.stroke_subtle))
            icon = ContextCompat.getDrawable(this@MainActivity, R.drawable.ic_map_pin)
            iconTint = ColorStateList.valueOf(getColor(R.color.accent_amber))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = (10 * density).toInt()
            }
        }

        container.addView(etLabel)
        container.addView(etAddress)
        container.addView(btnMap)

        val builder = MaterialAlertDialogBuilder(this)
            .setTitle(if (isEditing) "Editar destino rápido" else "Nuevo destino rápido")
            .setView(container)
            .setNegativeButton("Cancelar", null)
            .setPositiveButton("Guardar") { _, _ ->
                val label = etLabel.text.toString().trim()
                val address = etAddress.text.toString().trim()
                if (label.isEmpty() || address.isEmpty()) {
                    Toast.makeText(
                        this,
                        "Introduce nombre y dirección o punto del mapa",
                        Toast.LENGTH_SHORT
                    ).show()
                    return@setPositiveButton
                }
                val updated = prefs.getFavorites().toMutableList()
                if (editIndex != null && editIndex in updated.indices) {
                    updated[editIndex] = FavoriteDest(label, address)
                } else {
                    updated.add(FavoriteDest(label, address))
                }
                prefs.saveFavorites(updated)
                renderFavorites()
            }

        if (isEditing && editIndex != null) {
            builder.setNeutralButton("Eliminar") { _, _ ->
                val updated = prefs.getFavorites().toMutableList()
                if (editIndex in updated.indices) {
                    updated.removeAt(editIndex)
                    prefs.saveFavorites(updated)
                    renderFavorites()
                }
            }
        }

        val dialog = builder.create()
        btnMap.setOnClickListener {
            pendingFavoriteIndex = editIndex
            pendingFavoriteLabel = etLabel.text.toString().trim()
            pickingForFavoriteDialog = true
            dialog.dismiss()
            val intent = Intent(this, MapPickerActivity::class.java).apply {
                putExtra(MapPickerActivity.EXTRA_PICK_ONLY, true)
                putExtra(
                    MapPickerActivity.EXTRA_INITIAL_ADDRESS,
                    etAddress.text.toString().trim()
                )
            }
            mapPickerLauncher.launch(intent)
        }
        dialog.show()
    }

    private fun updateShowWhenLocked(active: Boolean) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(active)
        } else {
            @Suppress("DEPRECATION")
            if (active) {
                window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED)
            } else {
                window.clearFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED)
            }
        }
    }

    private fun renderState() {
        val active = MotoState.isRunning
        updateShowWhenLocked(active)

        if (active) {
            binding.tvStatusBadge.setText(R.string.status_active)
            binding.tvStatusBadge.setTextColor(getColor(R.color.status_ok))
            binding.tvStatusBadge.backgroundTintList =
                ColorStateList.valueOf(getColor(R.color.status_ok_soft))
            binding.tvStatusDesc.setText(R.string.status_desc_active)
            binding.btnToggleMoto.setText(R.string.btn_deactivate)
            binding.btnToggleMoto.backgroundTintList =
                ColorStateList.valueOf(getColor(R.color.surface_elevated))
            binding.btnToggleMoto.setTextColor(getColor(R.color.accent_amber))
            binding.btnToggleMoto.iconTint = ColorStateList.valueOf(getColor(R.color.accent_amber))
            binding.btnToggleMoto.strokeColor = ColorStateList.valueOf(getColor(R.color.accent_amber))
            binding.btnToggleMoto.strokeWidth = (1.5f * resources.displayMetrics.density).toInt()
        } else {
            binding.tvStatusBadge.setText(R.string.status_inactive)
            binding.tvStatusBadge.setTextColor(getColor(R.color.text_secondary))
            binding.tvStatusBadge.backgroundTintList =
                ColorStateList.valueOf(getColor(R.color.status_off_soft))
            binding.tvStatusDesc.setText(R.string.status_desc_inactive)
            binding.btnToggleMoto.setText(R.string.btn_activate)
            binding.btnToggleMoto.backgroundTintList =
                ColorStateList.valueOf(getColor(R.color.accent_amber))
            binding.btnToggleMoto.setTextColor(getColor(R.color.text_on_accent))
            binding.btnToggleMoto.iconTint = ColorStateList.valueOf(getColor(R.color.text_on_accent))
            binding.btnToggleMoto.strokeWidth = 0
        }

        suppressToggleCallbacks = true
        val level = if (active) MotoState.currentBrightness else prefs.brightnessLevel
        val brightnessBtnId = when (level) {
            BrightnessLevel.MAX -> R.id.btnBrightMax
            BrightnessLevel.MID -> R.id.btnBrightMid
            BrightnessLevel.LOW -> R.id.btnBrightLow
            BrightnessLevel.AUTO -> R.id.btnBrightAuto
        }
        binding.toggleBrightness.check(brightnessBtnId)

        val wakeBtnId = if (prefs.wakeGesture == WakeGesture.LONG_PRESS) {
            R.id.btnWakeLongPress
        } else {
            R.id.btnWakeDoubleTap
        }
        binding.toggleWakeGesture.check(wakeBtnId)

        val navBtnId = if (prefs.navApp == NavApp.WAZE) {
            R.id.btnNavWaze
        } else {
            R.id.btnNavMaps
        }
        binding.toggleNavApp.check(navBtnId)
        suppressToggleCallbacks = false
    }

    private fun renderPermissions() {
        val hasOverlay = Settings.canDrawOverlays(this)
        val hasNotif = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        val ignoringBattery = pm.isIgnoringBatteryOptimizations(packageName)

        binding.rowPermNotif.visibility =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) View.VISIBLE else View.GONE

        stylePermButton(binding.btnPermOverlay, hasOverlay)
        stylePermButton(binding.btnPermNotif, hasNotif)
        stylePermButton(binding.btnPermBattery, ignoringBattery)

        val allGranted = hasOverlay && hasNotif && ignoringBattery
        if (allGranted) {
            binding.tvPermHeader.text = "✓ ${getString(R.string.perm_all_ready)}"
            binding.tvPermHeader.setTextColor(getColor(R.color.status_ok))
            binding.permRowsContainer.visibility = View.GONE
        } else {
            binding.tvPermHeader.setText(R.string.section_permissions)
            binding.tvPermHeader.setTextColor(getColor(R.color.text_primary))
            binding.permRowsContainer.visibility = View.VISIBLE
        }
    }

    private fun stylePermButton(button: MaterialButton, granted: Boolean) {
        if (granted) {
            button.setText(R.string.perm_btn_ok)
            button.isEnabled = false
            button.backgroundTintList = ColorStateList.valueOf(getColor(R.color.status_ok_soft))
            button.setTextColor(getColor(R.color.status_ok))
        } else {
            button.setText(R.string.perm_btn_grant)
            button.isEnabled = true
            button.backgroundTintList = ColorStateList.valueOf(getColor(R.color.accent_amber_soft))
            button.setTextColor(getColor(R.color.accent_amber))
        }
    }

    private fun openOverlayPermissionSettings() {
        val intent = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:$packageName")
        )
        startActivity(intent)
    }

    @SuppressLint("BatteryLife")
    private fun openBatterySettings() {
        try {
            val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                data = Uri.parse("package:$packageName")
            }
            startActivity(intent)
        } catch (_: Exception) {
            startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        }
    }
}
