package com.example.fyp3d.arcoreprobe

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.Image
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Debug
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import android.text.InputType
import android.view.Gravity
import android.view.Surface
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.google.ar.core.ArCoreApk
import com.google.ar.core.CameraConfig
import com.google.ar.core.CameraConfigFilter
import com.google.ar.core.CameraIntrinsics
import com.google.ar.core.Config
import com.google.ar.core.Frame
import com.google.ar.core.Pose
import com.google.ar.core.Session
import com.google.ar.core.TrackingFailureReason
import com.google.ar.core.TrackingState
import com.google.ar.core.exceptions.CameraNotAvailableException
import com.google.ar.core.exceptions.DeadlineExceededException
import com.google.ar.core.exceptions.NotTrackingException
import com.google.ar.core.exceptions.NotYetAvailableException
import com.google.ar.core.exceptions.ResourceExhaustedException
import com.google.ar.core.exceptions.SessionPausedException
import com.google.ar.core.exceptions.UnavailableException
import org.json.JSONArray
import org.json.JSONObject
import java.util.EnumSet
import java.util.concurrent.atomic.AtomicReference
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Phase 4B ARCore Milestone 1 -- standalone measurement probe.
 *
 * THREADING
 *  - Session.update(), every Frame/Image access and all depth analysis run on
 *    the GLSurfaceView render thread.
 *  - Buttons never touch ARCore: they post a request (AtomicReference) that
 *    the render thread consumes on its next frame, so markers and samples use
 *    the exact frame and pose of that moment.
 *  - Session pause/close only after glView.onPause() has stopped the render
 *    thread, so no ARCore object is used from two threads at once.
 *
 * COORDINATES (ARCore documentation; recorded, not converted)
 *  - Camera.getPose(): pose of the PHYSICAL camera in the ARCore world frame,
 *    OpenGL camera axes (+X right, +Y up, -Z viewing direction) relative to
 *    the sensor readout, not the display. Translation in metres; rotation a
 *    Hamilton quaternion logged as [x, y, z, w]. Valid only while TRACKING.
 *  - The world frame belongs to ONE session: a new session is a new world,
 *    and ARCore may refine it during a session.
 *  - imageIntrinsics describe the CPU image, textureIntrinsics the GPU
 *    texture; both UNROTATED (sensor orientation). Logged exactly as returned.
 *  - Depth images: uint16 little-endian millimetres, 0 = no depth.
 */
class ProbeActivity : Activity() {

    // ------------------------------------------------------------ state
    private lateinit var glView: GLSurfaceView
    private lateinit var status: TextView
    private lateinit var result: TextView
    private lateinit var distanceField: EditText
    private lateinit var startStop: Button
    private lateinit var log: ProbeLog
    private val ui = Handler(Looper.getMainLooper())
    private val bg = BackgroundRenderer()

    @Volatile private var session: Session? = null
    @Volatile private var depthMode: Config.DepthMode = Config.DepthMode.DISABLED
    private var sessionCounter = 0

    // requests from UI -> render thread
    private val pendingMarker = AtomicReference<String?>(null)
    private val pendingSample = AtomicReference<Double?>(null)

    // render-thread-only state (reset per session)
    private var boundSession: Session? = null
    private var viewW = 0
    private var viewH = 0
    @Volatile private var geometryDirty = true
    @Volatile private var displayRotation = Surface.ROTATION_0
    private var g = GlStats()

    private class GlStats {
        var updates = 0L
        var newFrames = 0L
        var repeatedFrames = 0L
        var lastFrameTs = -1L
        var trackingFrames = 0L
        var lastState: TrackingState? = null
        var lastReason: TrackingFailureReason? = null
        var lastStateChangeNs = SystemClock.elapsedRealtimeNanos()
        val stateDurNs = HashMap<String, Long>()
        var lastIntrinsicsFrame = -1_000_000L
        // depth freshness
        var smoothAcq = 0L; var smoothFresh = 0L; var lastSmoothTs = -1L
        var smoothTsEqFrame = 0L; var smoothLagSumNs = 0L
        // Raw: a NEW MEASUREMENT = new timestamp AND >= 1 valid pixel (RawUpdateCounter).
        var rawAcq = 0L
        val raw = RawUpdateCounter()
        var rawTsEqFrame = 0L; var rawLagSumNs = 0L
        var lastRawStatsNs = 0L          // raw stats have their own 0.5 s tick
        var samplesDone = 0
        val sessionStartNs = SystemClock.elapsedRealtimeNanos()
        var nya = 0L; var notTracking = 0L; var deadline = 0L; var exhausted = 0L; var illegal = 0L
        var lastStatsNs = 0L
        var lastUiNs = 0L
        // rates
        var winStartNs = SystemClock.elapsedRealtimeNanos(); var winNew = 0L; var winRawFresh = 0L
        var fps = 0.0; var rawHz = 0.0
        // last analysed values for UI
        var smoothSummary: DepthStats.DepthSummary? = null
        var rawSummary: DepthStats.DepthSummary? = null
        var confSummary: DepthStats.ConfidenceSummary? = null
        var depthW = 0; var depthH = 0
        var lastPose: Pose? = null
        // loop
        var loopActive = false; var loopStart: Pose? = null; var loopPath = 0.0
        var loopLosses = 0; var loopStartTs = 0L; var markCount = 0
        // known-distance sampling
        var sampleDist: Double? = null; var sampleStartNs = 0L
        val sampleSmooth = ArrayList<Double>(); val sampleRaw = ArrayList<Double>()
        val sampleConf = ArrayList<Double>(); val sampleRawValidFrac = ArrayList<Double>()
        var sampleBox: IntArray? = null
    }

    // system monitor
    private var lastCpuMs = 0L
    private var lastCpuWallMs = 0L

    // ------------------------------------------------------------ lifecycle
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)   // window flag only; no setting changed
        log = ProbeLog(this)
        buildUi()
        logDeviceInfo()
        setStatus("Ready. Log: ${log.file.absolutePath}\nPress START.")
    }

    override fun onResume() {
        super.onResume()
        displayRotation = currentRotation()
        geometryDirty = true
        session?.let {
            try { it.resume(); log.record("session_resumed", flush = true) }
            catch (e: CameraNotAvailableException) { fail("resume: camera not available", e) }
        }
        glView.onResume()
        lastCpuMs = Process.getElapsedCpuTime(); lastCpuWallMs = SystemClock.elapsedRealtime()
        ui.post(sysMonitor)
    }

    override fun onPause() {
        super.onPause()
        ui.removeCallbacks(sysMonitor)
        glView.onPause()                       // render thread stopped before ARCore pauses
        session?.let { it.pause(); log.record("session_paused", flush = true) }
        log.flush()
    }

    override fun onDestroy() {
        super.onDestroy()
        session?.close()
        session = null
        log.record("app_destroyed", flush = true)
        log.close()
    }

    // ------------------------------------------------------------ session control
    private fun startSession() {
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.CAMERA), 1)
            return
        }
        checkAvailabilityThenCreate(0)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        val granted = grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED
        log.record("camera_permission", flush = true) { put("granted", granted) }
        if (granted) checkAvailabilityThenCreate(0) else setStatus("Camera permission denied; the probe cannot run.")
    }

    private fun checkAvailabilityThenCreate(attempt: Int) {
        val a = ArCoreApk.getInstance().checkAvailability(this)
        if (a.isTransient && attempt < 50) {          // UNKNOWN_CHECKING: poll, up to ~10 s
            ui.postDelayed({ checkAvailabilityThenCreate(attempt + 1) }, 200)
            return
        }
        log.record("arcore_availability", flush = true) { put("result", a.name); put("attempts", attempt + 1) }
        if (a != ArCoreApk.Availability.SUPPORTED_INSTALLED) {
            // Rule: no automatic install/update. Report and stop.
            setStatus("ARCore availability = ${a.name}\nThe probe does not install or update ARCore. STOPPED.")
            return
        }
        createSession(a)
    }

    private fun createSession(avail: ArCoreApk.Availability) {
        val s = try {
            Session(this)
        } catch (e: UnavailableException) {
            fail("Session creation failed: ${e.javaClass.simpleName}", e); return
        } catch (e: Exception) {
            fail("Session creation failed: ${e.javaClass.simpleName}", e); return
        }

        // Camera configs: log all, prefer 30 fps (ARCore otherwise prefers 60).
        val all = s.getSupportedCameraConfigs(CameraConfigFilter(s))
        log.record("camera_configs", flush = true) {
            put("count", all.size)
            put("configs", JSONArray().apply { all.forEach { put(cfgJson(it)) } })
        }
        val f30 = CameraConfigFilter(s).setTargetFps(EnumSet.of(CameraConfig.TargetFps.TARGET_FPS_30))
        val chosen = s.getSupportedCameraConfigs(f30).firstOrNull() ?: all.firstOrNull()
        if (chosen != null) s.cameraConfig = chosen

        val autoOk = s.isDepthModeSupported(Config.DepthMode.AUTOMATIC)
        val rawOk = s.isDepthModeSupported(Config.DepthMode.RAW_DEPTH_ONLY)
        val mode = when {
            autoOk -> Config.DepthMode.AUTOMATIC
            rawOk -> Config.DepthMode.RAW_DEPTH_ONLY
            else -> Config.DepthMode.DISABLED
        }
        val cfg = Config(s).apply {
            depthMode = mode
            planeFindingMode = Config.PlaneFindingMode.DISABLED      // not needed; saves compute
            lightEstimationMode = Config.LightEstimationMode.DISABLED
            updateMode = Config.UpdateMode.BLOCKING
        }
        try {
            s.configure(cfg)
        } catch (e: Exception) {
            s.close(); fail("configure() failed: ${e.javaClass.simpleName}", e); return
        }
        sessionCounter++
        log.record("session_start", flush = true) {
            put("session_index", sessionCounter)
            put("availability", avail.name)
            put("depth_supported_AUTOMATIC", autoOk)
            put("depth_supported_RAW_DEPTH_ONLY", rawOk)
            put("depth_mode_configured", mode.name)
            put("chosen_camera_config", if (chosen != null) cfgJson(chosen) else JSONObject.NULL)
            put("focus_mode", cfg.focusMode.name)
            put("plane_finding", cfg.planeFindingMode.name)
            put("update_mode", cfg.updateMode.name)
            put("world_frame_note", "new session = new world origin; poses not comparable across sessions")
        }
        try {
            s.resume()
        } catch (e: CameraNotAvailableException) {
            s.close(); fail("resume() failed: camera not available", e); return
        }
        g = GlStats()
        depthMode = mode
        geometryDirty = true
        session = s
        startStop.text = "STOP"
        if (mode == Config.DepthMode.DISABLED) {
            setStatus("SESSION RUNNING but Depth API NOT supported (AUTOMATIC=$autoOk, RAW=$rawOk).")
        }
    }

    private fun stopSession() {
        val s = session ?: return
        glView.onPause()                       // stop the render thread first
        session = null
        s.pause()
        logSessionSummary("session_end")
        s.close()
        boundSession = null
        glView.onResume()
        startStop.text = "START"
        setStatus("Session stopped. Log: ${log.file.absolutePath}")
        log.flush()
    }

    // ------------------------------------------------------------ render thread
    private val renderer = object : GLSurfaceView.Renderer {
        override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
            GLES20.glClearColor(0.05f, 0.05f, 0.05f, 1f)
            bg.createOnGlThread()
            boundSession = null
        }

        override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
            GLES20.glViewport(0, 0, width, height)
            viewW = width; viewH = height
            geometryDirty = true
        }

        override fun onDrawFrame(gl: GL10?) {
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT or GLES20.GL_DEPTH_BUFFER_BIT)
            val s = session ?: return
            if (boundSession !== s) {
                s.setCameraTextureName(bg.textureId)
                boundSession = s
                geometryDirty = true
            }
            if (geometryDirty && viewW > 0) {
                s.setDisplayGeometry(displayRotation, viewW, viewH)
                geometryDirty = false
            }
            val frame = try {
                s.update()
            } catch (e: SessionPausedException) {
                return
            } catch (e: CameraNotAvailableException) {
                log.record("update_error", flush = true) { put("error", "CameraNotAvailableException") }
                return
            } catch (e: Exception) {
                log.record("update_error", flush = true) { put("error", e.javaClass.simpleName); put("msg", e.message ?: "") }
                return
            }
            bg.draw(frame)
            try {
                processFrame(frame)
            } catch (e: Exception) {
                log.record("process_error", flush = true) { put("error", e.javaClass.simpleName); put("msg", e.message ?: "") }
            }
        }
    }

    private fun processFrame(frame: Frame) {
        val now = SystemClock.elapsedRealtimeNanos()
        g.updates++
        val ts = frame.timestamp
        val isNew = ts != g.lastFrameTs
        if (isNew) { g.newFrames++; g.winNew++ } else g.repeatedFrames++
        g.lastFrameTs = ts
        val androidTs = frame.androidCameraTimestamp
        val cam = frame.camera
        val state = cam.trackingState
        val reason = cam.trackingFailureReason

        // --- tracking-state transitions
        if (state != g.lastState || reason != g.lastReason) {
            g.lastState?.let { prev -> g.stateDurNs.merge(prev.name, now - g.lastStateChangeNs, Long::plus) }
            if (g.loopActive && g.lastState == TrackingState.TRACKING && state != TrackingState.TRACKING) g.loopLosses++
            log.record("tracking", flush = true) {
                put("state", state.name); put("reason", reason.name)
                put("frame_ts_ns", ts); put("android_camera_ts_ns", androidTs)
                put("prev_state", g.lastState?.name ?: JSONObject.NULL)
            }
            g.lastState = state; g.lastReason = reason; g.lastStateChangeNs = now
        }

        // --- pose (TRACKING only)
        var pose: Pose? = null
        if (state == TrackingState.TRACKING) {
            g.trackingFrames++
            pose = cam.pose
            if (isNew) {
                if (g.loopActive) g.lastPose?.let { g.loopPath += dist(it, pose) }
                log.record("pose") {
                    put("frame_ts_ns", ts); put("android_camera_ts_ns", androidTs)
                    put("t", JSONArray(listOf(pose.tx(), pose.ty(), pose.tz())))
                    put("q_xyzw", JSONArray(listOf(pose.qx(), pose.qy(), pose.qz(), pose.qw())))
                }
            }
            g.lastPose = pose
            if (g.newFrames - g.lastIntrinsicsFrame >= 300) {
                logIntrinsics(cam.imageIntrinsics, cam.textureIntrinsics, ts)
                g.lastIntrinsicsFrame = g.newFrames
            }
        }

        // --- UI requests (markers) -- consumed with this frame's pose/state
        pendingMarker.getAndSet(null)?.let { handleMarker(it, state, pose, ts) }
        pendingSample.getAndSet(null)?.let { d ->
            g.sampleDist = d; g.sampleStartNs = now
            g.sampleSmooth.clear(); g.sampleRaw.clear(); g.sampleConf.clear(); g.sampleRawValidFrac.clear()
            log.record("known_distance_started", flush = true) { put("entered_distance_m", d); put("tracking", state.name) }
        }

        // --- depth
        if (depthMode != Config.DepthMode.DISABLED && isNew) {
            val dueStats = now - g.lastStatsNs >= 500_000_000L
            val sampling = g.sampleDist != null
            if (depthMode == Config.DepthMode.AUTOMATIC) {
                if (acquireSmoothed(frame, ts, dueStats, sampling) && dueStats) g.lastStatsNs = now
            }
            acquireRaw(frame, ts, dueStats, sampling)
            if (sampling) maybeFinishSample(now, state, pose)
        }

        // --- per-second rates
        val win = now - g.winStartNs
        if (win >= 1_000_000_000L) {
            g.fps = g.winNew * 1e9 / win; g.rawHz = g.winRawFresh * 1e9 / win
            g.winNew = 0; g.winRawFresh = 0; g.winStartNs = now
        }
        if (now - g.lastUiNs >= 250_000_000L) { g.lastUiNs = now; postStatus(state, reason, pose) }
    }

    /** Smoothed full-image depth. Returns true if statistics were computed. */
    private fun acquireSmoothed(frame: Frame, frameTs: Long, due: Boolean, sampling: Boolean): Boolean {
        var img: Image? = null
        try {
            img = frame.acquireDepthImage16Bits()
            g.smoothAcq++
            val dts = img.timestamp
            val fresh = dts != g.lastSmoothTs
            if (dts == frameTs) g.smoothTsEqFrame++ else g.smoothLagSumNs += frameTs - dts
            if (!fresh) return false
            g.smoothFresh++; g.lastSmoothTs = dts
            if (!due && !sampling) return false
            val p = img.planes[0]
            val vals = DepthStats.decodeU16(p.buffer, img.width, img.height, p.rowStride, p.pixelStride)
            g.depthW = img.width; g.depthH = img.height
            if (sampling) {
                val (box, geo) = DepthStats.centreBox(vals, img.width, img.height, 0.10)
                DepthStats.medianValid(box)?.let { g.sampleSmooth.add(it) }
                g.sampleBox = geo
            }
            if (due) {
                val s = DepthStats.summarize(vals)
                g.smoothSummary = s
                log.record("depth_stats") {
                    put("kind", "smoothed"); put("frame_ts_ns", frameTs); put("depth_ts_ns", dts)
                    put("width", img.width); put("height", img.height); put("format", img.format)
                    put("row_stride", p.rowStride); put("pixel_stride", p.pixelStride)
                    put("buffer_bytes", p.buffer.limit()); put("units", "mm_uint16_le")
                    putSummary(this, s)
                }
            }
            return due
        } catch (e: NotYetAvailableException) { g.nya++
        } catch (e: NotTrackingException) { g.notTracking++
        } catch (e: DeadlineExceededException) { g.deadline++
        } catch (e: ResourceExhaustedException) { g.exhausted++
        } catch (e: IllegalStateException) { if (g.illegal++ == 0L) logOnce("smoothed", e)
        } finally { img?.close() }
        return false
    }

    /**
     * Raw sparse depth + confidence. A new MEASUREMENT requires a new
     * timestamp AND at least one valid pixel (see RawUpdateCounter): run 1
     * showed ~30 new-but-empty raw images per second while stationary.
     * Raw statistics have their own 0.5 s tick, triggered by the first fresh
     * raw image WITH DATA after the tick, so ~4 Hz raw updates are not missed.
     */
    @Suppress("UNUSED_PARAMETER")
    private fun acquireRaw(frame: Frame, frameTs: Long, dueUnused: Boolean, sampling: Boolean): Boolean {
        var raw: Image? = null
        var conf: Image? = null
        try {
            raw = frame.acquireRawDepthImage16Bits()
            g.rawAcq++
            val rts = raw.timestamp
            if (!g.raw.isNewTimestamp(rts)) { g.raw.record(rts, 0); return false }   // reprojection
            val rp = raw.planes[0]
            val d = DepthStats.decodeU16(rp.buffer, raw.width, raw.height, rp.rowStride, rp.pixelStride)
            val kind = g.raw.record(rts, DepthStats.countValid(d))
            g.depthW = raw.width; g.depthH = raw.height
            if (kind != RawUpdateCounter.Kind.NEW_WITH_DATA) return false             // new but empty
            g.winRawFresh++
            if (rts == frameTs) g.rawTsEqFrame++ else g.rawLagSumNs += frameTs - rts
            val now = SystemClock.elapsedRealtimeNanos()
            val due = now - g.lastRawStatsNs >= 500_000_000L
            if (!due && !sampling) return false
            conf = frame.acquireRawDepthConfidenceImage()
            val cp = conf.planes[0]
            val c = DepthStats.decodeU8(cp.buffer, conf.width, conf.height, cp.rowStride, cp.pixelStride)
            if (due) g.lastRawStatsNs = now
            if (sampling && c.size == d.size) {
                val (bd, geo) = DepthStats.centreBox(d, raw.width, raw.height, 0.10)
                // NB: only images WITH DATA reach here, so an empty frame can
                // no longer dilute the centre-valid-fraction statistic.
                val (bc, _) = DepthStats.centreBox(c, raw.width, raw.height, 0.10)
                DepthStats.medianValid(bd)?.let { g.sampleRaw.add(it) }
                g.sampleRawValidFrac.add(bd.count { it > 0 }.toDouble() / bd.size)
                val confOnValid = bd.indices.filter { bd[it] > 0 }.map { bc[it] }
                if (confOnValid.isNotEmpty()) g.sampleConf.add(confOnValid.sorted()[confOnValid.size / 2].toDouble())
                if (g.sampleBox == null) g.sampleBox = geo
            }
            if (due) {
                val s = DepthStats.summarize(d)
                val cs = if (c.size == d.size) DepthStats.confidence(c, d) else null
                g.rawSummary = s; g.confSummary = cs
                log.record("depth_stats") {
                    put("kind", "raw"); put("frame_ts_ns", frameTs); put("depth_ts_ns", rts)
                    put("width", raw.width); put("height", raw.height); put("format", raw.format)
                    put("row_stride", rp.rowStride); put("pixel_stride", rp.pixelStride)
                    put("buffer_bytes", rp.buffer.limit()); put("units", "mm_uint16_le")
                    putSummary(this, s)
                    put("conf_width", conf.width); put("conf_height", conf.height); put("conf_format", conf.format)
                    put("conf_row_stride", cp.rowStride); put("conf_pixel_stride", cp.pixelStride)
                    if (cs != null) {
                        put("conf_hist8_all_pixels", JSONArray(cs.histogram8.toList()))
                        put("conf_mean_on_valid", cs.meanOnValid ?: JSONObject.NULL)
                        put("conf_frac_valid_ge128", cs.fracValidAtOrAbove ?: JSONObject.NULL)
                        put("conf_frac_all_usable_ge128", cs.fracAllUsable)
                    } else put("conf_size_mismatch", true)
                }
            }
            return due
        } catch (e: NotYetAvailableException) { g.nya++
        } catch (e: NotTrackingException) { g.notTracking++
        } catch (e: DeadlineExceededException) { g.deadline++
        } catch (e: ResourceExhaustedException) { g.exhausted++
        } catch (e: IllegalStateException) { if (g.illegal++ == 0L) logOnce("raw", e)
        } finally { conf?.close(); raw?.close() }
        return false
    }

    private fun maybeFinishSample(now: Long, state: TrackingState, pose: Pose?) {
        val dist = g.sampleDist ?: return
        // Window: at least 3 s, so raw depth (a few updates/s, only while
        // moving) is captured too -- run 2 showed a 15-frame stop condition
        // ended in 0.5 s with zero raw frames. Ends early only after 3 s with
        // >= 15 smoothed AND >= 5 raw frames; hard stop at 6 s.
        val elapsed = now - g.sampleStartNs
        val enough = elapsed >= 3_000_000_000L && g.sampleRaw.size >= 5 &&
            (g.sampleSmooth.size >= 15 || depthMode == Config.DepthMode.RAW_DEPTH_ONLY)
        val timeout = elapsed > 6_000_000_000L
        if (!enough && !timeout) return
        fun med(a: List<Double>): Double? = if (a.isEmpty()) null else a.sorted().let { s ->
            if (s.size % 2 == 1) s[s.size / 2] else (s[s.size / 2 - 1] + s[s.size / 2]) / 2 }
        val sm = med(g.sampleSmooth); val rm = med(g.sampleRaw); val cm = med(g.sampleConf); val vf = med(g.sampleRawValidFrac)
        log.record("known_distance", flush = true) {
            put("entered_distance_m", dist)
            put("smoothed_centre_median_mm", sm ?: JSONObject.NULL)
            put("smoothed_frames", g.sampleSmooth.size)
            put("raw_centre_median_mm", rm ?: JSONObject.NULL)
            put("raw_fresh_frames", g.sampleRaw.size)
            put("raw_centre_valid_fraction_median", vf ?: JSONObject.NULL)
            put("raw_centre_conf_median", cm ?: JSONObject.NULL)
            put("centre_box_x0_y0_w_h", g.sampleBox?.let { JSONArray(it.toList()) } ?: JSONObject.NULL)
            put("depth_w", g.depthW); put("depth_h", g.depthH)
            put("tracking", state.name); put("timed_out", !enough)
            put("note", "centre box = central 10% of depth image; distance entered by operator; no calibration applied")
            pose?.let { put("t", JSONArray(listOf(it.tx(), it.ty(), it.tz()))) }
        }
        val txt = "SAMPLE %.2f m -> smoothed %s, raw %s (n=%d/%d, conf %s)".format(
            dist, sm?.let { "%.3f m".format(it / 1000) } ?: "none", rm?.let { "%.3f m".format(it / 1000) } ?: "none",
            g.sampleSmooth.size, g.sampleRaw.size, cm?.let { "%.0f".format(it) } ?: "-")
        g.samplesDone++
        ui.post { result.text = txt }
        g.sampleDist = null; g.sampleBox = null
    }

    private fun handleMarker(kind: String, state: TrackingState, pose: Pose?, ts: Long) {
        when (kind) {
            "loop_start" -> {
                if (state != TrackingState.TRACKING || pose == null) {
                    ui.post { result.text = "LOOP START refused: not TRACKING ($state)" }; return
                }
                g.loopActive = true; g.loopStart = pose; g.loopPath = 0.0; g.loopLosses = 0; g.loopStartTs = ts
                log.record("loop_start", flush = true) {
                    put("frame_ts_ns", ts)
                    put("t", JSONArray(listOf(pose.tx(), pose.ty(), pose.tz())))
                    put("q_xyzw", JSONArray(listOf(pose.qx(), pose.qy(), pose.qz(), pose.qw())))
                }
                ui.post { result.text = "LOOP STARTED at (%.3f, %.3f, %.3f)".format(pose.tx(), pose.ty(), pose.tz()) }
            }
            "loop_end" -> {
                val start = g.loopStart
                if (!g.loopActive || start == null) { ui.post { result.text = "LOOP END ignored: no loop started" }; return }
                if (state != TrackingState.TRACKING || pose == null) {
                    ui.post { result.text = "LOOP END refused: not TRACKING ($state); try again" }; return
                }
                val dx = pose.tx() - start.tx(); val dy = pose.ty() - start.ty(); val dz = pose.tz() - start.tz()
                val d = sqrt((dx * dx + dy * dy + dz * dz).toDouble())
                val dot = abs(start.qx() * pose.qx() + start.qy() * pose.qy() + start.qz() * pose.qz() + start.qw() * pose.qw())
                val angDeg = Math.toDegrees(2 * acos(min(1.0, dot.toDouble())))
                val path = g.loopPath
                log.record("loop_end", flush = true) {
                    put("frame_ts_ns", ts); put("duration_s", (ts - g.loopStartTs) / 1e9)
                    put("t", JSONArray(listOf(pose.tx(), pose.ty(), pose.tz())))
                    put("q_xyzw", JSONArray(listOf(pose.qx(), pose.qy(), pose.qz(), pose.qw())))
                    put("delta_t_m", JSONArray(listOf(dx, dy, dz)))
                    put("delta_dist_m", d); put("delta_rot_deg", angDeg)
                    put("path_length_m", path)
                    put("tracking_losses_during_loop", g.loopLosses)
                    put("note", "delta = end pose - start pose in the same session's world frame; " +
                        "includes any real placement offset of the operator at the end mark")
                }
                g.loopActive = false
                ui.post { result.text = "LOOP END: offset %.3f m, rot %.1f°, path %.2f m, losses %d".format(d, angDeg, path, g.loopLosses) }
            }
            "mark" -> {
                g.markCount++
                val n = g.markCount
                log.record("event_mark", flush = true) {
                    put("mark", n); put("frame_ts_ns", ts); put("tracking", state.name)
                    pose?.let { put("t", JSONArray(listOf(it.tx(), it.ty(), it.tz()))) }
                }
                ui.post { result.text = "MARK $n logged" }
            }
        }
    }

    // ------------------------------------------------------------ logging helpers
    private fun logDeviceInfo() {
        val arPkg = try {
            val pi = packageManager.getPackageInfo("com.google.ar.core", 0)
            JSONObject().put("versionName", pi.versionName).put("versionCode",
                if (Build.VERSION.SDK_INT >= 28) pi.longVersionCode else @Suppress("DEPRECATION") pi.versionCode.toLong())
        } catch (e: PackageManager.NameNotFoundException) { JSONObject().put("installed", false) }
        log.record("device_info", flush = true) {
            put("manufacturer", Build.MANUFACTURER); put("model", Build.MODEL); put("device", Build.DEVICE)
            put("android_release", Build.VERSION.RELEASE); put("sdk_int", Build.VERSION.SDK_INT)
            put("build_id", Build.ID); put("abis", JSONArray(Build.SUPPORTED_ABIS.toList()))
            put("arcore_runtime", arPkg); put("arcore_sdk", "1.57.0")
            put("probe_version", "0.3-probe")
        }
    }

    private fun logIntrinsics(img: CameraIntrinsics, tex: CameraIntrinsics, ts: Long) {
        fun j(ci: CameraIntrinsics) = JSONObject().apply {
            put("fx_fy", JSONArray(ci.focalLength.toList())); put("cx_cy", JSONArray(ci.principalPoint.toList()))
            put("w_h", JSONArray(ci.imageDimensions.toList()))
        }
        log.record("intrinsics", flush = true) {
            put("frame_ts_ns", ts)
            put("image_intrinsics_cpu_unrotated", j(img))
            put("texture_intrinsics_gpu_unrotated", j(tex))
            put("depth_w_h", JSONArray(listOf(g.depthW, g.depthH)))
        }
    }

    private fun logSessionSummary(type: String) {
        val now = SystemClock.elapsedRealtimeNanos()
        g.lastState?.let { g.stateDurNs.merge(it.name, now - g.lastStateChangeNs, Long::plus); g.lastStateChangeNs = now }
        log.record(type, flush = true) {
            put("session_index", sessionCounter)
            put("updates", g.updates); put("new_frames", g.newFrames); put("repeated_frames", g.repeatedFrames)
            put("tracking_frames", g.trackingFrames)
            put("state_seconds", JSONObject().apply { g.stateDurNs.forEach { (k, v) -> put(k, v / 1e9) } })
            put("smoothed_acquired", g.smoothAcq); put("smoothed_fresh", g.smoothFresh)
            put("smoothed_ts_eq_frame", g.smoothTsEqFrame)
            put("raw_acquired", g.rawAcq)
            put("raw_new_with_data", g.raw.newWithData); put("raw_new_empty", g.raw.newEmpty)
            put("raw_repeated", g.raw.repeated); put("raw_ts_eq_frame", g.rawTsEqFrame)
            put("known_distance_samples", g.samplesDone)
            put("not_yet_available", g.nya); put("not_tracking", g.notTracking)
            put("deadline_exceeded", g.deadline); put("resource_exhausted", g.exhausted); put("illegal_state", g.illegal)
        }
    }

    private fun logOnce(kind: String, e: Exception) =
        log.record("depth_illegal_state", flush = true) { put("kind", kind); put("msg", e.message ?: "") }

    private fun putSummary(o: JSONObject, s: DepthStats.DepthSummary) {
        o.put("total", s.total); o.put("valid", s.valid); o.put("zero", s.zero); o.put("valid_pct", s.validPct)
        o.put("min_mm", s.minMm ?: JSONObject.NULL); o.put("median_mm", s.medianMm ?: JSONObject.NULL)
        o.put("p90_mm", s.p90Mm ?: JSONObject.NULL); o.put("max_mm", s.maxMm ?: JSONObject.NULL)
    }

    private fun cfgJson(c: CameraConfig) = JSONObject().apply {
        put("camera_id", c.cameraId); put("facing", c.facingDirection.name)
        put("image_size", "${c.imageSize.width}x${c.imageSize.height}")
        put("texture_size", "${c.textureSize.width}x${c.textureSize.height}")
        put("fps_range", "${c.fpsRange.lower}-${c.fpsRange.upper}")
        put("depth_sensor_usage", c.depthSensorUsage.name)
        put("stereo_camera_usage", c.stereoCameraUsage.name)
    }

    // ------------------------------------------------------------ system monitor (every 5 s)
    private val sysMonitor = object : Runnable {
        override fun run() {
            val batt = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            val pm = getSystemService(POWER_SERVICE) as PowerManager
            val cpuMs = Process.getElapsedCpuTime()
            val wallMs = SystemClock.elapsedRealtime()
            val cpuPct = if (wallMs > lastCpuWallMs) 100.0 * (cpuMs - lastCpuMs) / (wallMs - lastCpuWallMs) else 0.0
            lastCpuMs = cpuMs; lastCpuWallMs = wallMs
            val snap = g
            log.record("system", flush = true) {
                put("session_running", session != null)
                put("process_cpu_pct_of_one_core", cpuPct)
                put("cores", Runtime.getRuntime().availableProcessors())
                put("java_heap_used_mb", (Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()) / 1048576.0)
                put("native_heap_mb", Debug.getNativeHeapAllocatedSize() / 1048576.0)
                if (batt != null) {
                    val lvl = batt.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
                    val sc = batt.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
                    put("battery_pct", if (lvl >= 0 && sc > 0) 100.0 * lvl / sc else JSONObject.NULL)
                    put("battery_temp_c", batt.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE).let { if (it == Int.MIN_VALUE) JSONObject.NULL else it / 10.0 })
                    put("battery_voltage_mv", batt.getIntExtra(BatteryManager.EXTRA_VOLTAGE, -1))
                    put("plugged", batt.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0))
                }
                if (Build.VERSION.SDK_INT >= 29) put("thermal_status", pm.currentThermalStatus)
                if (Build.VERSION.SDK_INT >= 30) put("thermal_headroom_10s", pm.getThermalHeadroom(10).toDouble().let { if (it.isNaN()) JSONObject.NULL else it })
                put("fps_new_frames", snap.fps); put("raw_data_hz", snap.rawHz)
                put("tracking", snap.lastState?.name ?: JSONObject.NULL)
                put("new_frames", snap.newFrames)
                put("raw_new_with_data", snap.raw.newWithData); put("raw_new_empty", snap.raw.newEmpty)
                put("raw_repeated", snap.raw.repeated)
                put("session_elapsed_s", if (session != null) (SystemClock.elapsedRealtimeNanos() - snap.sessionStartNs) / 1e9 else JSONObject.NULL)
            }
            ui.postDelayed(this, 5000)
        }
    }

    // ------------------------------------------------------------ UI
    private fun postStatus(state: TrackingState, reason: TrackingFailureReason, pose: Pose?) {
        val sm = g.smoothSummary; val rw = g.rawSummary; val cf = g.confSummary
        val txt = buildString {
            append("TRACKING: ").append(state.name)
            if (state != TrackingState.TRACKING) append(" (").append(reason.name).append(')')
            append("\nDepth mode: ").append(depthMode.name).append("  depth ").append(g.depthW).append('x').append(g.depthH)
            val el = (SystemClock.elapsedRealtimeNanos() - g.sessionStartNs) / 1e9
            append("\nTime %d:%02d   FPS %.1f   raw data %.1f Hz".format((el / 60).toInt(), (el % 60).toInt(), g.fps, g.rawHz))
            append("\nSamples ${g.samplesDone}   Loop ${if (g.loopActive) "ACTIVE %.2f m".format(g.loopPath) else "-"}   Marks ${g.markCount}")
            if (pose != null) append("\nPose t = (%.3f, %.3f, %.3f) m".format(pose.tx(), pose.ty(), pose.tz()))
            if (sm != null) append("\nSmoothed: valid %.1f%%  median %s".format(sm.validPct, sm.medianMm?.let { "%.2f m".format(it / 1000) } ?: "-"))
            if (rw != null) append("\nRaw: valid %.1f%%  median %s".format(rw.validPct, rw.medianMm?.let { "%.2f m".format(it / 1000) } ?: "-"))
            if (cf != null) append("\nConf mean %s  ≥128: %s".format(cf.meanOnValid?.let { "%.0f".format(it) } ?: "-",
                cf.fracValidAtOrAbove?.let { "%.0f%%".format(it * 100) } ?: "-"))
            append("\nNYA ${g.nya}  notTrk ${g.notTracking}  dl ${g.deadline}  rex ${g.exhausted}")
            append("\nLog: ").append(log.file.name)
        }
        ui.post { status.text = txt }
    }

    private fun setStatus(s: String) = ui.post { status.text = s }

    private fun fail(msg: String, e: Exception) {
        log.record("error", flush = true) { put("msg", msg); put("exception", e.javaClass.name); put("detail", e.message ?: "") }
        setStatus("ERROR: $msg\n${e.javaClass.simpleName}: ${e.message}\nSTOPPED (no workaround attempted).")
    }

    private fun buildUi() {
        glView = GLSurfaceView(this).apply {
            preserveEGLContextOnPause = true
            setEGLContextClientVersion(2)
            setEGLConfigChooser(8, 8, 8, 8, 16, 0)
            setRenderer(renderer)
            renderMode = GLSurfaceView.RENDERMODE_CONTINUOUSLY
        }
        val root = FrameLayout(this)
        root.addView(glView, FrameLayout.LayoutParams(-1, -1))

        // Crosshair at screen centre = centre of the (centre-cropped) camera image,
        // i.e. where the known-distance centre box samples.
        val cross = object : View(this) {
            val p = android.graphics.Paint().apply { color = Color.GREEN; strokeWidth = 4f; style = android.graphics.Paint.Style.STROKE }
            override fun onDraw(c: android.graphics.Canvas) {
                val cx = width / 2f; val cy = height / 2f; val r = width * 0.05f
                c.drawRect(cx - r, cy - r, cx + r, cy + r, p)
                c.drawLine(cx - 2 * r, cy, cx + 2 * r, cy, p); c.drawLine(cx, cy - 2 * r, cx, cy + 2 * r, p)
            }
        }
        root.addView(cross, FrameLayout.LayoutParams(-1, -1))

        status = TextView(this).apply {
            setTextColor(Color.WHITE); textSize = 12f; typeface = Typeface.MONOSPACE
            setBackgroundColor(0x99000000.toInt()); setPadding(16, 16, 16, 16)
        }
        root.addView(status, FrameLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP).apply { topMargin = 60 })

        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(16, 16, 16, 32)
            background = GradientDrawable().apply { setColor(0xAA000000.toInt()) }
        }
        result = TextView(this).apply { setTextColor(Color.YELLOW); textSize = 13f; typeface = Typeface.MONOSPACE }
        panel.addView(result)

        val row1 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        distanceField = EditText(this).apply {
            hint = "tape distance (m)"; setHintTextColor(Color.GRAY); setTextColor(Color.WHITE)
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
        }
        row1.addView(distanceField, LinearLayout.LayoutParams(0, -2, 1.4f))
        row1.addView(button("SAMPLE") {
            val d = distanceField.text.toString().toDoubleOrNull()
            when {
                session == null -> result.text = "Start the session first"
                depthMode == Config.DepthMode.DISABLED -> result.text = "Depth not supported"
                d == null || d <= 0 || d > 20 -> result.text = "Enter the tape distance in metres (e.g. 1.25)"
                else -> { pendingSample.set(d); result.text = "Sampling %.2f m for 3-6 s ... keep sliding slowly".format(d) }
            }
        }, LinearLayout.LayoutParams(0, -2, 1f))
        panel.addView(row1)

        val row2 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        startStop = button("START") { if (session == null) startSession() else stopSession() }
        row2.addView(startStop, LinearLayout.LayoutParams(0, -2, 1f))
        row2.addView(button("LOOP START") { requestMarker("loop_start") }, LinearLayout.LayoutParams(0, -2, 1f))
        row2.addView(button("LOOP END") { requestMarker("loop_end") }, LinearLayout.LayoutParams(0, -2, 1f))
        row2.addView(button("MARK") { requestMarker("mark") }, LinearLayout.LayoutParams(0, -2, 0.8f))
        panel.addView(row2)

        root.addView(panel, FrameLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
        setContentView(root)
    }

    private fun requestMarker(kind: String) {
        if (session == null) { result.text = "Start the session first"; return }
        pendingMarker.set(kind)
    }

    private fun button(label: String, onClick: () -> Unit) = Button(this).apply {
        text = label; textSize = 12f; isAllCaps = true; setOnClickListener { onClick() }
    }

    @Suppress("DEPRECATION")
    private fun currentRotation(): Int =
        if (Build.VERSION.SDK_INT >= 30) display?.rotation ?: Surface.ROTATION_0 else windowManager.defaultDisplay.rotation

    private fun dist(a: Pose, b: Pose): Double {
        val dx = (a.tx() - b.tx()).toDouble(); val dy = (a.ty() - b.ty()).toDouble(); val dz = (a.tz() - b.tz()).toDouble()
        return sqrt(dx * dx + dy * dy + dz * dz)
    }
}
