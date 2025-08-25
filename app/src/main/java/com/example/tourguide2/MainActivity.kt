package com.example.tourguide2

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.util.Log
import android.view.LayoutInflater
import android.view.MotionEvent
import android.widget.*
import androidx.activity.ComponentActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.esri.arcgisruntime.ArcGISRuntimeEnvironment
import com.esri.arcgisruntime.concurrent.ListenableFuture
import com.esri.arcgisruntime.data.Feature
import com.esri.arcgisruntime.data.ServiceFeatureTable
import com.esri.arcgisruntime.geometry.GeometryEngine
import com.esri.arcgisruntime.geometry.Point
import com.esri.arcgisruntime.geometry.SpatialReferences
import com.esri.arcgisruntime.layers.FeatureLayer
import com.esri.arcgisruntime.mapping.ArcGISMap
import com.esri.arcgisruntime.mapping.Basemap
import com.esri.arcgisruntime.mapping.Viewpoint
import com.esri.arcgisruntime.mapping.view.DefaultMapViewOnTouchListener
import com.esri.arcgisruntime.mapping.view.Graphic
import com.esri.arcgisruntime.mapping.view.GraphicsOverlay
import com.esri.arcgisruntime.mapping.view.LocationDisplay
import com.esri.arcgisruntime.mapping.view.MapView
import com.esri.arcgisruntime.symbology.SimpleMarkerSymbol
import com.esri.arcgisruntime.tasks.geocode.GeocodeParameters
import com.esri.arcgisruntime.tasks.geocode.GeocodeResult
import com.esri.arcgisruntime.tasks.geocode.LocatorTask
import com.esri.arcgisruntime.tasks.geocode.SuggestParameters
import com.esri.arcgisruntime.tasks.geocode.SuggestResult
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import kotlinx.coroutines.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.logging.HttpLoggingInterceptor
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine

// ---------- Data classes ----------
data class Attraction(
    val attraction_id: String,
    val name: String,
    val description: String,
    val tourism: String,
    val website: String?,
    val lat: Double,
    val lon: Double,
    val created_at: String,
    val average_rating: Double? = null,
    val review_count: Int? = null
)

data class Review(
    val review_id: String,
    val attraction_id: String,
    val rating: Double,
    val comment: String,
    val user_id: String,
    val created_at: String
)

data class RatingInfo(
    val attraction_id: String,
    val average_rating: Double,
    val review_count: Int
)

/** 将 ArcGIS 的 ListenableFuture 安全地挂起等待（不会阻塞主线程） */
suspend fun <T> ListenableFuture<T>.await(): T =
    suspendCancellableCoroutine { cont ->
        addDoneListener {
            try { cont.resume(get()) } catch (e: Exception) { cont.resumeWithException(e) }
        }
        cont.invokeOnCancellation { try { cancel(true) } catch (_: Throwable) {} }
    }

class MainActivity : ComponentActivity() {

    // ---------- Views ----------
    private lateinit var mapView: MapView
    private lateinit var edtSearch: AutoCompleteTextView
    private lateinit var btnSearch: Button
    private lateinit var btnAddAttraction: Button
    private lateinit var btnTopAttractions: Button
    private lateinit var btnMyLocation: ImageButton
    private lateinit var btnZoomIn: Button
    private lateinit var btnZoomOut: Button

    // ---------- Config ----------
    private val apiUrl = "https://hxjm1csr9c.execute-api.us-east-1.amazonaws.com/prod"
    private val apiAttractions = "$apiUrl/attractions"

    // 若 API Gateway 启用 key，在这里填；未启用保持 null
    private val apiGatewayKey: String? = null

    // HTTP client with logging
    private val client: OkHttpClient by lazy {
        val logging = HttpLoggingInterceptor { msg -> Log.d(TAG, "HTTP: $msg") }
        logging.level = HttpLoggingInterceptor.Level.BODY
        OkHttpClient.Builder()
            .addInterceptor(logging)
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .build()
    }

    private fun Request.Builder.maybeApiKey(): Request.Builder {
        apiGatewayKey?.let { header("x-api-key", it) }
        return this
    }

    private val gson = Gson()

    private var isAddingAttraction = false
    private var locatorTask: LocatorTask? = null
    private val featureLayers = mutableListOf<FeatureLayer>()

    private val customGraphicsOverlay = GraphicsOverlay()
    private val customAttractionSymbol =
        SimpleMarkerSymbol(SimpleMarkerSymbol.Style.CIRCLE, Color.BLUE, 10f)

    private val featureServiceUrls = listOf(
        "https://services6.arcgis.com/Do88DoK2xjTUCXd1/arcgis/rest/services/OSM_NA_Tourism/FeatureServer/0",
        "https://services6.arcgis.com/Do88DoK2xjTUCXd1/arcgis/rest/services/OSM_SA_Tourism/FeatureServer/0",
        "https://services6.arcgis.com/Do88DoK2xjTUCXd1/arcgis/rest/services/OSM_CA_Tourism/FeatureServer/0",
        "https://services-eu1.arcgis.com/zci5bUiJ8olAal7N/arcgis/rest/services/OSM_AF_Tourism/FeatureServer/0",
        "https://services-ap1.arcgis.com/iA7fZQOnjY9D67Zx/arcgis/rest/services/OSM_AS_Tourism/FeatureServer/0",
        "https://services-ap1.arcgis.com/iA7fZQOnjY9D67Zx/arcgis/rest/services/OSM_AU_Tourism/FeatureServer/0",
        // 欧洲
        "https://services-eu1.arcgis.com/zci5bUiJ8olAal7N/arcgis/rest/services/OSM_EU_Tourism/FeatureServer/0"
    )

    // search suggestions
    private lateinit var suggestAdapter: ArrayAdapter<String>
    private var suggestResults: List<SuggestResult> = emptyList()
    private var suggestJob: Job? = null

    companion object {
        private const val LOCATION_PERMISSION_REQUEST_CODE = 1001
        private const val TAG = "TourGuide"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // ArcGIS API Key
        ArcGISRuntimeEnvironment.setApiKey(
            "AAPTxy8BH1VEsoebNVZXo8HurMWjno9mwrs9l8mY3d91btkcgz5RVAOLmqAkpKevkHfYxl4oRAG7sgxAFwv-3kBqMVRju4iHwt5MegNodkbon4NUzGucSexOosNqD5Zs2UAY88nF_c4545v2nJeF20axGQoEwvbop_MQKi8dnLLWFPhvl0uzY3J6gt12RQOJ-1XboRzuU0Rm5tp8zy4MDY3L6MEOozU25aIPhrqswgK99S3D2wY7kk9kpWMVezit6ixCAT1_Fi5I8kIJ"
        )

        setContentView(R.layout.activity_main)

        initializeViews()
        setupMap()
        setupGeocoding()
        setupSearchSuggestions()
        setupListeners()
        checkLocationPermission()
    }

    private fun initializeViews() {
        mapView = findViewById(R.id.mapView)
        edtSearch = findViewById(R.id.edtSearch)
        btnSearch = findViewById(R.id.btnSearch)
        btnAddAttraction = findViewById(R.id.btnAddAttraction)
        btnTopAttractions = findViewById(R.id.btnTopAttractions)
        btnMyLocation = findViewById(R.id.btnMyLocation)
        btnZoomIn = findViewById(R.id.btnZoomIn)
        btnZoomOut = findViewById(R.id.btnZoomOut)
    }

    private fun setupMap() {
        mapView.map = ArcGISMap(Basemap.createOpenStreetMap())
        mapView.graphicsOverlays.add(customGraphicsOverlay)
        mapView.setViewpointAsync(Viewpoint(43.0731, -89.4012, 70_000.0))
        mapView.selectionProperties.color = Color.YELLOW
        loadFeatureLayers()
        mapView.interactionOptions.apply {
            isZoomEnabled = true; isPanEnabled = true; isRotateEnabled = true
        }
        loadCustomAttractions()
    }

    private fun loadFeatureLayers() {
        featureServiceUrls.forEach { url ->
            try {
                val sft = ServiceFeatureTable(url).apply {
                    featureRequestMode = ServiceFeatureTable.FeatureRequestMode.ON_INTERACTION_CACHE
                }
                val fl = FeatureLayer(sft)
                mapView.map.operationalLayers.add(fl)
                featureLayers.add(fl)
            } catch (e: Exception) {
                Log.e(TAG, "Failed to load feature layer: $url", e)
            }
        }
        mapView.map.loadAsync()
    }

    private fun setupGeocoding() {
        locatorTask = LocatorTask("https://geocode-api.arcgis.com/arcgis/rest/services/World/GeocodeServer")
    }

    /** 建议搜索：使用你已有的 item_suggestion.xml（需包含 @+id/suggestion_text） */
    private fun setupSearchSuggestions() {
        suggestAdapter = ArrayAdapter(
            this,
            R.layout.item_suggestion,
            R.id.suggestion_text,
            mutableListOf()
        )
        edtSearch.setAdapter(suggestAdapter)
        edtSearch.threshold = 1

        val params = SuggestParameters().apply { maxResults = 5 }

        edtSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                val q = s?.toString()?.trim().orEmpty()
                if (q.isEmpty()) {
                    suggestAdapter.clear()
                    suggestAdapter.notifyDataSetChanged()
                    return
                }
                suggestJob?.cancel()
                suggestJob = CoroutineScope(Dispatchers.Main).launch {
                    delay(250)
                    try {
                        val future = locatorTask?.suggestAsync(q, params) ?: return@launch
                        val results = withContext(Dispatchers.IO) { future.await() }
                        suggestResults = results
                        val labels = results.map { it.label }
                        suggestAdapter.clear()
                        suggestAdapter.addAll(labels)
                        suggestAdapter.notifyDataSetChanged()
                        if (labels.isNotEmpty()) edtSearch.showDropDown()
                    } catch (e: Exception) {
                        Log.e(TAG, "Suggest error (async)", e)
                    }
                }
            }
        })

        edtSearch.setOnItemClickListener { _, _, position, _ ->
            val sr = suggestResults.getOrNull(position) ?: return@setOnItemClickListener
            val geocodeParams = GeocodeParameters().apply {
                maxResults = 1
                outputSpatialReference = SpatialReferences.getWgs84()
            }
            val f = locatorTask?.geocodeAsync(sr, geocodeParams) ?: return@setOnItemClickListener
            f.addDoneListener {
                try {
                    val results = f.get()
                    if (results.isNotEmpty()) {
                        mapView.setViewpointCenterAsync(results[0].displayLocation, 50_000.0)
                    }
                } catch (e: Exception) { Log.e(TAG, "Geocode(suggest) error", e) }
            }
        }
    }

    private fun setupListeners() {
        btnSearch.setOnClickListener { performSearch() }
        edtSearch.setOnEditorActionListener { _, _, _ -> performSearch(); true }

        btnAddAttraction.setOnClickListener { toggleAddAttractionMode() }
        btnTopAttractions.setOnClickListener { showTopAttractions() }
        btnMyLocation.setOnClickListener { goToMyLocation() }
        btnZoomIn.setOnClickListener { mapView.setViewpointScaleAsync(mapView.mapScale / 2) }
        btnZoomOut.setOnClickListener { mapView.setViewpointScaleAsync(mapView.mapScale * 2) }

        mapView.onTouchListener = object : DefaultMapViewOnTouchListener(this, mapView) {
            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                val screen = android.graphics.Point(e.x.toInt(), e.y.toInt())
                if (isAddingAttraction) {
                    showAddAttractionCallout(mapView.screenToLocation(screen))
                } else {
                    identifyFeatures(screen)
                }
                return true
            }
        }
    }

    private fun performSearch() {
        val query = edtSearch.text.toString().trim()
        if (query.isEmpty()) {
            Toast.makeText(this, "Please enter a location", Toast.LENGTH_SHORT).show()
            return
        }
        val p = GeocodeParameters().apply {
            maxResults = 1
            outputSpatialReference = SpatialReferences.getWgs84()
        }
        val f: ListenableFuture<List<GeocodeResult>> = locatorTask!!.geocodeAsync(query, p)
        f.addDoneListener {
            try {
                val results = f.get()
                if (results.isNotEmpty()) {
                    mapView.setViewpointCenterAsync(results[0].displayLocation, 50_000.0)
                    Toast.makeText(this, "Found: ${results[0].label}", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(this, "Location not found", Toast.LENGTH_SHORT).show()
                }
            } catch (e: Exception) {
                Log.e(TAG, "Geocoding error", e)
            }
        }
    }

    private fun toggleAddAttractionMode() {
        isAddingAttraction = !isAddingAttraction
        if (isAddingAttraction) {
            btnAddAttraction.text = "Cancel"
            btnAddAttraction.setBackgroundColor(Color.RED)
            Toast.makeText(this, "Tap on map to add attraction", Toast.LENGTH_LONG).show()
        } else {
            btnAddAttraction.text = "Add Attraction"
            btnAddAttraction.setBackgroundColor(Color.parseColor("#4CAF50"))
            mapView.callout.dismiss()
        }
    }

    private fun showAddAttractionCallout(mapPoint: Point) {
        val wgs84 = GeometryEngine.project(mapPoint, SpatialReferences.getWgs84()) as Point
        val view = LayoutInflater.from(this).inflate(R.layout.callout_add_attraction, null)
        val etName = view.findViewById<EditText>(R.id.etName)
        val etDescription = view.findViewById<EditText>(R.id.etDescription)
        val spinnerType = view.findViewById<Spinner>(R.id.spinnerType)
        val etWebsite = view.findViewById<EditText>(R.id.etWebsite)
        val btnSubmit = view.findViewById<Button>(R.id.btnSubmit)
        val btnCancel = view.findViewById<Button>(R.id.btnCancel)

        val types = arrayOf("attraction", "monument", "park", "museum", "restaurant", "hotel", "artwork", "gallery")
        val adapter = ArrayAdapter(this, R.layout.item_spinner, types).also {
            it.setDropDownViewResource(R.layout.item_spinner_dropdown)
        }
        spinnerType.adapter = adapter

        btnSubmit.setOnClickListener {
            val name = etName.text.toString().trim()
            val desc = etDescription.text.toString().trim()
            val type = spinnerType.selectedItem.toString()
            val website = etWebsite.text.toString().trim()
            if (name.isNotEmpty() && desc.isNotEmpty()) {
                submitNewAttraction(name, desc, type, website, wgs84.y, wgs84.x)
                mapView.callout.dismiss(); toggleAddAttractionMode()
            } else Toast.makeText(this, "Name and description are required", Toast.LENGTH_SHORT).show()
        }
        btnCancel.setOnClickListener { mapView.callout.dismiss(); toggleAddAttractionMode() }

        mapView.callout.apply { location = mapPoint; content = view; show() }
    }

    private fun identifyFeatures(screenPoint: android.graphics.Point) {
        mapView.callout.dismiss()
        val gFuture = mapView.identifyGraphicsOverlayAsync(customGraphicsOverlay, screenPoint, 10.0, false, 1)
        gFuture.addDoneListener {
            try {
                val result = gFuture.get()
                if (result.graphics.isNotEmpty()) {
                    val g = result.graphics[0]
                    val id = g.attributes["attraction_id"]?.toString()
                    val name = g.attributes["name"]?.toString() ?: "Unknown"
                    val tourism = g.attributes["tourism"]?.toString() ?: "attraction"
                    val desc = g.attributes["description"]?.toString() ?: ""   // ← 取描述
                    val site = g.attributes["website"]?.toString()
                    if (!id.isNullOrEmpty()) {
                        showFeatureCallout(g.geometry as Point, id, name, tourism, desc, site); return@addDoneListener
                    }
                }
            } catch (e: Exception) { Log.e(TAG, "Identify graphics error", e) }
            checkFeatureLayers(screenPoint)
        }
    }

    private fun checkFeatureLayers(screenPoint: android.graphics.Point) {
        featureLayers.forEach { layer ->
            val f = mapView.identifyLayerAsync(layer, screenPoint, 10.0, false, 1)
            f.addDoneListener {
                try {
                    val r = f.get()
                    val features = r.elements.filterIsInstance<Feature>()
                    if (features.isNotEmpty()) { showFeatureFromLayer(features[0]); return@addDoneListener }
                } catch (e: Exception) { Log.e(TAG, "Identify error", e) }
            }
        }
    }

    private fun showFeatureFromLayer(feature: Feature) {
        val name = feature.attributes["name"]?.toString() ?: "Unknown"
        val tourism = feature.attributes["tourism"]?.toString() ?: "attraction"
        val website = feature.attributes["website"]?.toString()

        // 多字段兜底拿描述  ← 新增
        val description = when {
            !feature.attributes["description"]?.toString().isNullOrBlank() ->
                feature.attributes["description"]!!.toString()
            !feature.attributes["note"]?.toString().isNullOrBlank() ->
                feature.attributes["note"]!!.toString()
            !feature.attributes["info"]?.toString().isNullOrBlank() ->
                feature.attributes["info"]!!.toString()
            else -> ""
        }

        val osmId = feature.attributes["osm_id"]?.toString() ?: ""
        val attractionId = if (osmId.isNotEmpty()) "osm_$osmId" else "feat_${System.currentTimeMillis()}"

        showFeatureCallout(feature.geometry.extent.center, attractionId, name, tourism, description, website)
    }

    // ---------- 包含 description 的 Callout ----------
    private fun showFeatureCallout(
        location: Point,
        attractionId: String,
        name: String,
        tourism: String,
        description: String,          // ← 新增参数
        website: String?
    ) {
        val view = LayoutInflater.from(this).inflate(R.layout.callout_content, null)

        val txtName = view.findViewById<TextView>(R.id.txtName)
        val txtTourism = view.findViewById<TextView>(R.id.txtTourism)
        val txtWebsite = view.findViewById<TextView>(R.id.txtWebsite)
        val txtDescription = view.findViewById<TextView>(R.id.txtDescription) // ← 绑定描述
        val ratingBar = view.findViewById<RatingBar>(R.id.ratingBar)
        val txtRatingInfo = view.findViewById<TextView>(R.id.txtRatingInfo)
        val btnAddReview = view.findViewById<Button>(R.id.btnAddReview)
        val btnViewReviews = view.findViewById<Button>(R.id.btnViewReviews)

        txtName.text = name
        txtTourism.text = tourism
        txtWebsite.text = website?.takeIf { it.isNotBlank() } ?: "No website"
        txtDescription.text = description.takeIf { it.isNotBlank() } ?: "No description" // ← 显示描述

        loadRatingInfo(attractionId) { info ->
            runOnUiThread {
                if (info != null && info.review_count > 0) {
                    ratingBar.rating = info.average_rating.toFloat()
                    txtRatingInfo.text = String.format("%.1f (%d reviews)", info.average_rating, info.review_count)
                } else {
                    ratingBar.rating = 0f
                    txtRatingInfo.text = "No reviews yet"
                }
            }
        }

        btnAddReview.setOnClickListener {
            mapView.callout.dismiss()
            val wgs84 = GeometryEngine.project(location, SpatialReferences.getWgs84()) as Point
            ensureAttractionExists(attractionId, name, tourism, website, wgs84.y, wgs84.x) {
                showAddReviewDialog(attractionId, name)
            }
        }
        btnViewReviews.setOnClickListener {
            mapView.callout.dismiss()
            showReviewsList(attractionId, name)
        }

        mapView.callout.apply {
            this.location = location
            content = view
            show()
        }
    }

    private fun showAddReviewDialog(attractionId: String, attractionName: String) {
        val dialogView = LayoutInflater.from(this).inflate(R.layout.dialog_add_review, null)
        val ratingBar = dialogView.findViewById<RatingBar>(R.id.ratingBar)
        val etComment = dialogView.findViewById<EditText>(R.id.etComment)
        val etUserId = dialogView.findViewById<EditText>(R.id.etUserId)

        ratingBar.rating = 4.0f
        ratingBar.stepSize = 1.0f
        ratingBar.setIsIndicator(false) // 可交互

        AlertDialog.Builder(this)
            .setTitle("Review: $attractionName")
            .setView(dialogView)
            .setPositiveButton("Submit") { _, _ ->
                val rating = ratingBar.rating.toDouble()
                val comment = etComment.text.toString().trim()
                val userId = etUserId.text.toString().trim().ifEmpty { "anonymous" }
                if (rating < 1) {
                    Toast.makeText(this, "Please select a rating", Toast.LENGTH_SHORT).show(); return@setPositiveButton
                }
                if (comment.isEmpty()) {
                    Toast.makeText(this, "Please enter a comment", Toast.LENGTH_SHORT).show(); return@setPositiveButton
                }
                submitReview(attractionId, rating, comment, userId)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // ------- API calls --------
    private fun showReviewsList(attractionId: String, attractionName: String) {
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val req = Request.Builder()
                    .url("$apiAttractions/$attractionId/reviews")
                    .maybeApiKey()
                    .build()
                client.newCall(req).execute().use { resp ->
                    val bodyStr = resp.body?.string()
                    if (resp.isSuccessful) {
                        val reviews: List<Review> =
                            gson.fromJson(bodyStr, object : TypeToken<List<Review>>() {}.type)
                        runOnUiThread {
                            if (reviews.isEmpty()) {
                                Toast.makeText(this@MainActivity, "No reviews yet", Toast.LENGTH_SHORT).show()
                            } else {
                                val text = reviews.joinToString("\n\n") { r ->
                                    "★ ${r.rating}/5.0 - ${r.user_id}\n${r.comment}"
                                }
                                AlertDialog.Builder(this@MainActivity)
                                    .setTitle("Reviews: $attractionName")
                                    .setMessage(text)
                                    .setPositiveButton("OK", null)
                                    .show()
                            }
                        }
                    } else {
                        Log.e(TAG, "Load reviews failed ${resp.code}: $bodyStr")
                        runOnUiThread {
                            Toast.makeText(
                                this@MainActivity,
                                "Failed to load reviews (${resp.code}) ${bodyStr?.take(80) ?: ""}",
                                Toast.LENGTH_LONG
                            ).show()
                        }
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Load reviews error", e)
            }
        }
    }

    private fun submitNewAttraction(
        name: String,
        description: String,
        tourism: String,
        website: String,
        lat: Double,
        lon: Double
    ) {
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val payload = mapOf(
                    "name" to name,
                    "description" to description,
                    "tourism" to tourism,
                    "website" to website.ifEmpty { null },
                    "lat" to lat,
                    "lon" to lon
                )
                val body = gson.toJson(payload).toRequestBody("application/json".toMediaType())
                val req = Request.Builder().url(apiAttractions).maybeApiKey().post(body).build()
                client.newCall(req).execute().use { resp ->
                    val b = resp.body?.string()
                    if (resp.isSuccessful && !b.isNullOrEmpty()) {
                        val created = gson.fromJson(b, Attraction::class.java)
                        runOnUiThread {
                            Toast.makeText(this@MainActivity, "Attraction added!", Toast.LENGTH_SHORT).show()
                            val p = Point(created.lon, created.lat, SpatialReferences.getWgs84())
                            val g = Graphic(p, customAttractionSymbol).apply {
                                attributes["attraction_id"] = created.attraction_id
                                attributes["name"] = created.name
                                attributes["tourism"] = created.tourism
                                attributes["description"] = created.description
                                attributes["website"] = created.website
                            }
                            customGraphicsOverlay.graphics.add(g)
                        }
                    } else runOnUiThread {
                        Toast.makeText(this@MainActivity, "Failed to add attraction (${resp.code})", Toast.LENGTH_SHORT).show()
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Submit attraction error", e)
            }
        }
    }

    private fun submitReview(attractionId: String, rating: Double, comment: String, userId: String) {
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val payload = mapOf(
                    "rating" to rating,
                    "comment" to comment,
                    "user_id" to userId
                )
                val body = gson.toJson(payload).toRequestBody("application/json".toMediaType())
                val req = Request.Builder()
                    .url("$apiAttractions/$attractionId/reviews")
                    .maybeApiKey()
                    .post(body)
                    .build()
                client.newCall(req).execute().use { resp ->
                    val b = resp.body?.string()
                    Log.d(TAG, "Submit review: code=${resp.code}, body=$b")
                    runOnUiThread {
                        if (resp.isSuccessful) Toast.makeText(this@MainActivity, "Review submitted!", Toast.LENGTH_SHORT).show()
                        else Toast.makeText(this@MainActivity, "Failed to submit review (${resp.code})", Toast.LENGTH_SHORT).show()
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Submit review error", e)
            }
        }
    }

    private fun loadRatingInfo(attractionId: String, callback: (RatingInfo?) -> Unit) {
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val req = Request.Builder()
                    .url("$apiAttractions/$attractionId/rating")
                    .maybeApiKey()
                    .build()
                client.newCall(req).execute().use { resp ->
                    val body = resp.body?.string()
                    if (resp.isSuccessful && !body.isNullOrEmpty()) {
                        callback(gson.fromJson(body, RatingInfo::class.java))
                    } else {
                        Log.e(TAG, "Load rating failed ${resp.code}: $body")
                        callback(RatingInfo(attractionId, 0.0, 0))
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Load rating error: ${e.message}", e)
                callback(RatingInfo(attractionId, 0.0, 0))
            }
        }
    }

    private fun loadCustomAttractions() {
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val req = Request.Builder().url(apiAttractions).maybeApiKey().build()
                client.newCall(req).execute().use { resp ->
                    val body = resp.body?.string()
                    if (resp.isSuccessful && !body.isNullOrEmpty()) {
                        val list: List<Attraction> =
                            gson.fromJson(body, object : TypeToken<List<Attraction>>() {}.type)
                        runOnUiThread {
                            list.forEach { a ->
                                if (a.attraction_id.startsWith("attr_") || a.attraction_id.startsWith("osm_")) {
                                    val p = Point(a.lon, a.lat, SpatialReferences.getWgs84())
                                    val g = Graphic(p, customAttractionSymbol).apply {
                                        attributes["attraction_id"] = a.attraction_id
                                        attributes["name"] = a.name
                                        attributes["tourism"] = a.tourism
                                        attributes["description"] = a.description
                                        attributes["website"] = a.website
                                    }
                                    customGraphicsOverlay.graphics.add(g)
                                }
                            }
                        }
                    } else Log.e(TAG, "Load attractions failed: ${resp.code} ${body}")
                }
            } catch (e: Exception) { Log.e(TAG, "Load custom attractions error", e) }
        }
    }

    private fun showTopAttractions() {
        val options = arrayOf(
            "Top 10 Attractions (Min 2 reviews)",
            "Top 20 Attractions (Min 1 review)",
            "Top 50 All Reviewed"
        )
        AlertDialog.Builder(this).setTitle("Select Range").setItems(options) { _, which ->
            when (which) {
                0 -> loadTopAttractions(10, 2)
                1 -> loadTopAttractions(20, 1)
                2 -> loadTopAttractions(50, 1)
            }
        }.show()
    }

    private fun loadTopAttractions(limit: Int, minReviews: Int) {
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val req = Request.Builder()
                    .url("$apiAttractions/top-rated?limit=$limit&min_reviews=$minReviews")
                    .maybeApiKey()
                    .build()

                client.newCall(req).execute().use { resp ->
                    val bodyStr = resp.body?.string().orEmpty()

                    if (!resp.isSuccessful) {
                        Log.e(TAG, "Top-rated failed ${resp.code}: $bodyStr")
                        runOnUiThread {
                            Toast.makeText(
                                this@MainActivity,
                                "Top attractions failed (${resp.code})",
                                Toast.LENGTH_LONG
                            ).show()
                        }
                        return@use
                    }

                    val trimmed = bodyStr.trimStart()
                    if (trimmed.startsWith("[")) {
                        val list: List<Attraction> = try {
                            gson.fromJson(bodyStr, object : TypeToken<List<Attraction>>() {}.type)
                        } catch (e: Exception) {
                            Log.e(TAG, "Parse top-rated JSON error: ${e.message}\n$bodyStr", e)
                            emptyList()
                        }

                        runOnUiThread { showTopAttractionsList(list) }
                    } else {
                        Log.e(TAG, "Top-rated returned object: $bodyStr")
                        runOnUiThread {
                            Toast.makeText(
                                this@MainActivity,
                                "Top attractions not available",
                                Toast.LENGTH_LONG
                            ).show()
                        }
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Load top attractions error", e)
                runOnUiThread {
                    Toast.makeText(this@MainActivity, "Top attractions error: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun showTopAttractionsList(attractions: List<Attraction>) {
        if (attractions.isEmpty()) {
            Toast.makeText(this, "No top attractions found", Toast.LENGTH_SHORT).show(); return
        }
        val arr = attractions.mapIndexed { i, a ->
            "${i + 1}. ${a.name}\n★ ${a.average_rating ?: 0}/5.0 (${a.review_count ?: 0} reviews)"
        }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Top Attractions")
            .setItems(arr) { _, which ->
                val a = attractions[which]
                val p = Point(a.lon, a.lat, SpatialReferences.getWgs84())
                mapView.setViewpointCenterAsync(p, 50_000.0)
            }
            .setPositiveButton("Close", null)
            .show()
    }

    @SuppressLint("MissingPermission")
    private fun goToMyLocation() {
        try {
            if (mapView.locationDisplay.isStarted) {
                val loc = mapView.locationDisplay.location
                if (loc?.position != null) mapView.setViewpointCenterAsync(loc.position, 50_000.0)
                else Toast.makeText(this, "Location not available yet", Toast.LENGTH_SHORT).show()
            } else { enableLocationDisplay(); Toast.makeText(this, "Starting location service...", Toast.LENGTH_SHORT).show() }
        } catch (e: Exception) { Log.e(TAG, "Go to location error", e) }
    }

    private fun checkLocationPermission() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.ACCESS_FINE_LOCATION), LOCATION_PERMISSION_REQUEST_CODE)
        } else enableLocationDisplay()
    }

    @SuppressLint("MissingPermission")
    private fun enableLocationDisplay() {
        try {
            mapView.locationDisplay.apply {
                autoPanMode = LocationDisplay.AutoPanMode.RECENTER
                startAsync()
            }
        } catch (e: Exception) { Log.e(TAG, "Enable location error", e) }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == LOCATION_PERMISSION_REQUEST_CODE && grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            enableLocationDisplay()
        }
    }

    override fun onResume() { super.onResume(); mapView.resume() }
    override fun onPause() { mapView.pause(); super.onPause() }
    override fun onDestroy() { mapView.dispose(); super.onDestroy() }

    // 确保景点存在（用于 OSM 点击后第一次评论）
    private fun ensureAttractionExists(
        attractionId: String, name: String, tourism: String, website: String?,
        lat: Double, lon: Double, onReady: () -> Unit
    ) {
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val getReq = Request.Builder()
                    .url("$apiAttractions/$attractionId")
                    .maybeApiKey()
                    .build()
                client.newCall(getReq).execute().use { resp ->
                    if (resp.isSuccessful) { runOnUiThread { onReady() }; return@use }
                }
            } catch (_: Exception) {}

            val payload = mapOf(
                "attraction_id" to attractionId,
                "name" to name.ifEmpty { "Unknown" },
                "description" to "placeholder",
                "tourism" to tourism.ifEmpty { "attraction" },
                "website" to (website?.takeIf { it.isNotBlank() }),
                "lat" to lat, "lon" to lon
            )
            val body = gson.toJson(payload).toRequestBody("application/json".toMediaType())
            val postReq = Request.Builder().url(apiAttractions).maybeApiKey().post(body).build()
            try {
                client.newCall(postReq).execute().use { resp ->
                    val b = resp.body?.string()
                    if (resp.isSuccessful) { runOnUiThread { onReady() } }
                    else {
                        Log.e(TAG, "ensureAttraction create failed: ${resp.code} $b")
                        runOnUiThread { Toast.makeText(this@MainActivity, "Cannot prepare attraction (${resp.code})", Toast.LENGTH_SHORT).show() }
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "ensureAttraction error: ${e.message}", e)
                runOnUiThread { Toast.makeText(this@MainActivity, "Network error creating attraction", Toast.LENGTH_SHORT).show() }
            }
        }
    }
}
