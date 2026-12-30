package com.matrushko.motoscreen

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Geocoder
import android.location.Location
import android.location.LocationManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.matrushko.motoscreen.databinding.ActivityMapPickerBinding
import java.util.Locale
import java.util.concurrent.Executors

class MapPickerActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMapPickerBinding
    private val mainHandler = Handler(Looper.getMainLooper())
    private val ioExecutor = Executors.newSingleThreadExecutor()
    private var geocodeRunnable: Runnable? = null

    private var currentLat: Double = 40.4168
    private var currentLon: Double = -3.7038
    private var lastResolvedLabel: String = ""
    private var pickOnly: Boolean = false
    private var mapReady: Boolean = false

    private val locationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        val granted = grants[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
            grants[Manifest.permission.ACCESS_COARSE_LOCATION] == true
        if (granted) {
            centerOnMyLocation()
        } else {
            Toast.makeText(
                this,
                "Permiso de ubicación denegado; mueve el mapa manualmente",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMapPickerBinding.inflate(layoutInflater)
        setContentView(binding.root)

        pickOnly = intent.getBooleanExtra(EXTRA_PICK_ONLY, false)
        setupWebViewMap()
        setupControls()
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupWebViewMap() {
        val webView = binding.mapWebView
        webView.settings.javaScriptEnabled = true
        webView.settings.domStorageEnabled = true
        webView.settings.userAgentString = "MotoScreen/1.1.0 (Android; $packageName)"
        webView.addJavascriptInterface(MapBridge(), "AndroidBridge")

        webView.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                mapReady = true
                val initialCoords = parseCoords(intent.getStringExtra(EXTRA_INITIAL_ADDRESS))
                if (initialCoords != null) {
                    setMapCenter(initialCoords.first, initialCoords.second, 16.0)
                } else if (hasLocationPermission() && centerOnMyLocation()) {
                    // Centered on last known location
                } else {
                    setMapCenter(40.4168, -3.7038, 6.5)
                }
            }
        }

        webView.loadUrl("file:///android_asset/map_picker.html")
    }

    private fun setupControls() {
        binding.btnMapBack.setOnClickListener { finish() }

        if (pickOnly) {
            binding.btnMapNavigateNow.visibility = View.GONE
            binding.btnMapUsePoint.text = "Confirmar este punto"
            binding.btnMapUsePoint.setBackgroundColor(getColor(R.color.accent_amber))
            binding.btnMapUsePoint.setTextColor(getColor(R.color.text_on_accent))
        }

        binding.btnMapUsePoint.setOnClickListener { returnSelection(navigateNow = false) }
        binding.btnMapNavigateNow.setOnClickListener { returnSelection(navigateNow = true) }

        binding.btnZoomIn.setOnClickListener {
            if (mapReady) binding.mapWebView.evaluateJavascript("window.zoomDelta(1)", null)
        }
        binding.btnZoomOut.setOnClickListener {
            if (mapReady) binding.mapWebView.evaluateJavascript("window.zoomDelta(-1)", null)
        }

        binding.fabMyLocation.setOnClickListener {
            if (hasLocationPermission()) {
                if (!centerOnMyLocation()) {
                    Toast.makeText(
                        this,
                        "No se pudo obtener tu ubicación todavía (activa el GPS)",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            } else {
                locationPermissionLauncher.launch(
                    arrayOf(
                        Manifest.permission.ACCESS_FINE_LOCATION,
                        Manifest.permission.ACCESS_COARSE_LOCATION
                    )
                )
            }
        }

        binding.btnMapSearch.setOnClickListener { performSearch() }
        binding.etMapSearch.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH || actionId == EditorInfo.IME_ACTION_DONE) {
                performSearch()
                true
            } else {
                false
            }
        }
    }

    private fun setMapCenter(lat: Double, lon: Double, zoom: Double) {
        currentLat = lat
        currentLon = lon
        if (mapReady) {
            val js = String.format(Locale.US, "window.setMapCenter(%.6f, %.6f, %.2f)", lat, lon, zoom)
            binding.mapWebView.evaluateJavascript(js, null)
        }
    }

    private fun returnSelection(navigateNow: Boolean) {
        val coordsStr = String.format(Locale.US, "%.5f, %.5f", currentLat, currentLon)
        val result = Intent().apply {
            putExtra(RESULT_COORDS, coordsStr)
            putExtra(RESULT_LABEL, lastResolvedLabel)
            putExtra(RESULT_NAVIGATE_NOW, navigateNow)
        }
        setResult(Activity.RESULT_OK, result)
        finish()
    }

    private inner class MapBridge {
        @JavascriptInterface
        fun onCenterChanged(lat: Double, lon: Double, zoom: Double) {
            currentLat = lat
            currentLon = lon
            mainHandler.post {
                binding.tvPickedCoords.text = String.format(Locale.US, "%.5f, %.5f", lat, lon)
                geocodeRunnable?.let { mainHandler.removeCallbacks(it) }
                val task = Runnable { resolvePlaceName(lat, lon) }
                geocodeRunnable = task
                mainHandler.postDelayed(task, 500L)
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun resolvePlaceName(lat: Double, lon: Double) {
        ioExecutor.execute {
            val resolved = try {
                if (!Geocoder.isPresent()) {
                    ""
                } else {
                    val geocoder = Geocoder(this, Locale("es", "ES"))
                    val results = geocoder.getFromLocation(lat, lon, 1)
                    val addr = results?.firstOrNull()
                    if (addr != null) {
                        val line = addr.getAddressLine(0)
                        if (!line.isNullOrBlank()) {
                            line
                        } else {
                            listOfNotNull(addr.thoroughfare, addr.locality)
                                .joinToString(", ")
                        }
                    } else {
                        ""
                    }
                }
            } catch (_: Exception) {
                ""
            }

            mainHandler.post {
                lastResolvedLabel = resolved
                binding.tvPickedPlace.text =
                    resolved.ifBlank { "Punto seleccionado en el mapa" }
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun performSearch() {
        val query = binding.etMapSearch.text?.toString()?.trim().orEmpty()
        if (query.isEmpty()) return

        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.hideSoftInputFromWindow(binding.etMapSearch.windowToken, 0)

        ioExecutor.execute {
            val found = try {
                if (!Geocoder.isPresent()) {
                    null
                } else {
                    val geocoder = Geocoder(this, Locale("es", "ES"))
                    geocoder.getFromLocationName(query, 1)?.firstOrNull()
                }
            } catch (_: Exception) {
                null
            }

            mainHandler.post {
                if (found != null) {
                    setMapCenter(found.latitude, found.longitude, 15.5)
                } else {
                    Toast.makeText(
                        this,
                        "No se encontró «$query». Mueve el mapa manualmente.",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }
    }

    private fun hasLocationPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.ACCESS_COARSE_LOCATION
            ) == PackageManager.PERMISSION_GRANTED
    }

    @SuppressLint("MissingPermission")
    private fun centerOnMyLocation(): Boolean {
        val lm = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        val providers = listOf(
            LocationManager.GPS_PROVIDER,
            LocationManager.NETWORK_PROVIDER,
            LocationManager.PASSIVE_PROVIDER
        )
        var best: Location? = null
        for (provider in providers) {
            try {
                val loc = lm.getLastKnownLocation(provider) ?: continue
                if (best == null || loc.time > best.time) {
                    best = loc
                }
            } catch (_: Exception) {
            }
        }
        val loc = best ?: return false
        setMapCenter(loc.latitude, loc.longitude, 15.5)
        return true
    }

    private fun parseCoords(raw: String?): Pair<Double, Double>? {
        if (raw.isNullOrBlank()) return null
        val parts = raw.split(",")
        if (parts.size != 2) return null
        val lat = parts[0].trim().toDoubleOrNull() ?: return null
        val lon = parts[1].trim().toDoubleOrNull() ?: return null
        if (lat !in -90.0..90.0 || lon !in -180.0..180.0) return null
        return Pair(lat, lon)
    }

    override fun onDestroy() {
        geocodeRunnable?.let { mainHandler.removeCallbacks(it) }
        ioExecutor.shutdownNow()
        binding.mapWebView.destroy()
        super.onDestroy()
    }

    companion object {
        const val EXTRA_PICK_ONLY = "extra_pick_only"
        const val EXTRA_INITIAL_ADDRESS = "extra_initial_address"
        const val RESULT_COORDS = "result_coords"
        const val RESULT_LABEL = "result_label"
        const val RESULT_NAVIGATE_NOW = "result_navigate_now"
    }
}
