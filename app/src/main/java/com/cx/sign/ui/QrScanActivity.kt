package com.cx.sign.ui

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.media.Image
import android.media.ImageReader
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.Size
import android.view.Gravity
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import android.animation.ValueAnimator
import com.cx.sign.network.QrCodePayload
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 后置摄像头二维码扫描页：识别到学习通签到二维码后自动返回原始内容，
 * 由调用方（课程签到弹窗）解析并提交签到。
 */
class QrScanActivity : ComponentActivity() {

    companion object {
        const val EXTRA_QR_RESULT = "qr_scan_result"
        private const val REQUEST_CAMERA = 7301
    }

    private lateinit var textureView: TextureView
    private lateinit var overlayView: ScanOverlayView
    private lateinit var permissionPanel: LinearLayout
    private lateinit var permissionText: TextView
    private lateinit var permissionButton: Button

    private var panelAction: (() -> Unit)? = null
    private var panelIsPermission = false
    private var requestedCameraPermission = false

    private val mainHandler = Handler(Looper.getMainLooper())
    private var backgroundThread: HandlerThread? = null
    private var backgroundHandler: Handler? = null
    private val scanExecutor = Executors.newSingleThreadExecutor()
    private val decoding = AtomicBoolean(false)

    @Volatile private var resumed = false
    @Volatile private var surfaceReady = false
    @Volatile private var finishedResult = false
    @Volatile private var sensorOrientation = 90
    @Volatile private var previewSize: Size? = null
    @Volatile private var cameraDevice: CameraDevice? = null
    @Volatile private var captureSession: CameraCaptureSession? = null
    @Volatile private var imageReader: ImageReader? = null
    @Volatile private var previewSurface: Surface? = null
    private var openingCamera = false
    private var lastDecodeRequestAt = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.statusBarColor = Color.BLACK
        window.navigationBarColor = Color.BLACK

        textureView = TextureView(this)
        overlayView = ScanOverlayView(this)
        permissionPanel = buildPermissionPanel()

        val root = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            val statusH = systemBarHeight("status_bar_height")
            val navH = systemBarHeight("navigation_bar_height")
            setPadding(0, statusH, 0, navH)
        }
        root.addView(textureView, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        root.addView(overlayView, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        root.addView(buildTopBar(), FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, dp(52)).apply {
            gravity = Gravity.TOP
        })
        root.addView(buildBottomHint(), FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            bottomMargin = dp(46)
        })
        root.addView(permissionPanel, FrameLayout.LayoutParams(dp(300), FrameLayout.LayoutParams.WRAP_CONTENT).apply {
            gravity = Gravity.CENTER
        })
        setContentView(root)

        textureView.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(surface: android.graphics.SurfaceTexture, width: Int, height: Int) {
                surfaceReady = true
                updatePreviewTransform()
                startCameraIfReady()
            }

            override fun onSurfaceTextureSizeChanged(surface: android.graphics.SurfaceTexture, width: Int, height: Int) {
                updatePreviewTransform()
            }

            override fun onSurfaceTextureDestroyed(surface: android.graphics.SurfaceTexture): Boolean {
                surfaceReady = false
                closeCamera()
                return true
            }

            override fun onSurfaceTextureUpdated(surface: android.graphics.SurfaceTexture) = Unit
        }

        if (hasCameraPermission()) {
            hidePermissionPanel()
        } else {
            requestedCameraPermission = true
            requestPermissions(arrayOf(Manifest.permission.CAMERA), REQUEST_CAMERA)
            showPermissionPanel("需要相机权限才能打开后置摄像头扫描二维码签到", "授权相机", true) {
                requestCameraPermission()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        if (hasCameraPermission()) {
            if (panelIsPermission) hidePermissionPanel()
            startCameraIfReady()
        }
    }

    override fun onPause() {
        resumed = false
        closeCamera()
        super.onPause()
    }

    override fun onDestroy() {
        finishedResult = true
        resumed = false
        closeCamera()
        scanExecutor.shutdownNow()
        backgroundThread?.quitSafely()
        backgroundThread = null
        backgroundHandler = null
        super.onDestroy()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQUEST_CAMERA) return
        val granted = grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED
        if (granted) {
            hidePermissionPanel()
            startCameraIfReady()
        } else {
            val canAskAgain = shouldShowRequestPermissionRationale(Manifest.permission.CAMERA)
            if (canAskAgain) {
                showPermissionPanel("需要相机权限才能打开后置摄像头扫描二维码签到", "重新授权", true) {
                    requestCameraPermission()
                }
            } else {
                showPermissionPanel("相机权限已被拒绝，请到系统设置中为本应用开启相机权限", "打开系统设置", true) {
                    openAppSettings()
                }
            }
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density + 0.5f).toInt()

    private fun systemBarHeight(name: String): Int {
        val id = resources.getIdentifier(name, "dimen", "android")
        return if (id > 0) resources.getDimensionPixelSize(id) else 0
    }

    private fun hasCameraPermission(): Boolean =
        checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    private fun requestCameraPermission() {
        requestedCameraPermission = true
        requestPermissions(arrayOf(Manifest.permission.CAMERA), REQUEST_CAMERA)
    }

    private fun openAppSettings() {
        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null))
        runCatching { startActivity(intent) }.onFailure {
            showPermissionPanel("无法打开系统设置，请手动在系统设置中开启相机权限", "重试", true) {
                requestCameraPermission()
            }
        }
    }

    private fun buildTopBar(): View {
        val bar = FrameLayout(this)
        val cancel = TextView(this).apply {
            text = "取消"
            textSize = 14f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(dp(16), 0, dp(16), 0)
            background = GradientDrawable().apply {
                cornerRadius = dp(12).toFloat()
                setColor(Color.argb(195, 5, 10, 18))
                setStroke(dp(1), Color.argb(120, 51, 65, 85))
            }
            setOnClickListener { finish() }
        }
        bar.addView(cancel, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, dp(36)).apply {
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            leftMargin = dp(12)
        })
        val title = TextView(this).apply {
            text = "扫描二维码"
            textSize = 16f
            setTextColor(Color.WHITE)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setPadding(dp(16), 0, dp(16), 0)
            background = GradientDrawable().apply {
                cornerRadius = dp(12).toFloat()
                setColor(Color.argb(170, 5, 10, 18))
                setStroke(dp(1), Color.argb(95, 124, 184, 255))
            }
        }
        bar.addView(title, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, dp(36)).apply {
            gravity = Gravity.CENTER
        })
        return bar
    }

    private fun buildBottomHint(): View {
        return TextView(this).apply {
            text = "将老师屏幕上的二维码放入取景框\n识别成功后会自动返回并提交签到"
            textSize = 13f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setLineSpacing(dp(4).toFloat(), 1f)
            setPadding(dp(18), dp(12), dp(18), dp(12))
            background = GradientDrawable().apply {
                cornerRadius = dp(16).toFloat()
                setColor(Color.argb(190, 5, 10, 18))
                setStroke(dp(1), Color.argb(110, 124, 184, 255))
            }
        }
    }

    private fun buildPermissionPanel(): LinearLayout {
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(22), dp(22), dp(22), dp(20))
            background = GradientDrawable().apply {
                cornerRadius = dp(20).toFloat()
                setColor(Color.parseColor("#F20B1018"))
                setStroke(dp(1), Color.parseColor("#55334155"))
            }
            visibility = View.GONE
        }
        permissionText = TextView(this).apply {
            textSize = 14f
            setTextColor(Color.parseColor("#F8FAFC"))
            gravity = Gravity.CENTER
            setLineSpacing(dp(4).toFloat(), 1f)
        }
        panel.addView(permissionText, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        permissionButton = Button(this).apply {
            isAllCaps = false
            textSize = 14f
            setTextColor(Color.parseColor("#061322"))
            backgroundTintList = ColorStateList.valueOf(Color.parseColor("#7CB8FF"))
            setOnClickListener { panelAction?.invoke() }
        }
        panel.addView(permissionButton, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(44)).apply {
            topMargin = dp(14)
        })
        return panel
    }

    private fun showPermissionPanel(message: String, buttonText: String, permissionRelated: Boolean, action: () -> Unit) {
        panelIsPermission = permissionRelated
        panelAction = action
        permissionText.text = message
        permissionButton.text = buttonText
        permissionPanel.visibility = View.VISIBLE
    }

    private fun hidePermissionPanel() {
        permissionPanel.visibility = View.GONE
        panelAction = null
        panelIsPermission = false
    }

    private fun showCameraError(message: String) {
        mainHandler.post {
            if (finishedResult || isFinishing) return@post
            showPermissionPanel(message, "重试", false) {
                mainHandler.post {
                    closeCamera()
                    startCameraIfReady()
                }
            }
        }
    }

    private fun startBackgroundThreadIfNeeded() {
        if (backgroundThread != null) return
        val thread = HandlerThread("QrScanCamera").also { it.start() }
        backgroundThread = thread
        backgroundHandler = Handler(thread.looper)
    }

    private fun startCameraIfReady() {
        if (!resumed || !surfaceReady || finishedResult) return
        if (!hasCameraPermission()) return
        if (cameraDevice != null || openingCamera) return

        startBackgroundThreadIfNeeded()
        val handler = backgroundHandler ?: return
        val manager = getSystemService(Context.CAMERA_SERVICE) as? CameraManager ?: run {
            showCameraError("无法访问相机服务")
            return
        }

        try {
            var backId: String? = null
            var fallbackId: String? = null
            for (id in manager.cameraIdList) {
                val facing = runCatching {
                    manager.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING)
                }.getOrNull()
                if (facing == CameraCharacteristics.LENS_FACING_BACK) {
                    backId = id
                    break
                }
                if (fallbackId == null) fallbackId = id
            }
            val cameraId = backId ?: fallbackId ?: run {
                showCameraError("未找到可用的后置摄像头")
                return
            }
            val characteristics = manager.getCameraCharacteristics(cameraId)
            sensorOrientation = characteristics.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
            val map = characteristics.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            val previewChoices = map?.getOutputSizes(android.graphics.SurfaceTexture::class.java)?.toList().orEmpty()
            val scanChoices = map?.getOutputSizes(android.graphics.ImageFormat.YUV_420_888)?.toList().orEmpty()
            val chosenPreview = choosePreviewSize(previewChoices)
            val chosenScan = chooseScanSize(scanChoices)
            previewSize = chosenPreview

            val texture = textureView.surfaceTexture ?: return
            texture.setDefaultBufferSize(chosenPreview.width, chosenPreview.height)
            val preview = Surface(texture)
            previewSurface = preview

            val reader = ImageReader.newInstance(chosenScan.width, chosenScan.height, android.graphics.ImageFormat.YUV_420_888, 2)
            reader.setOnImageAvailableListener({ r -> onFrameAvailable(r) }, handler)
            imageReader = reader

            updatePreviewTransform()
            openingCamera = true
            @Suppress("MissingPermission")
            manager.openCamera(cameraId, object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    openingCamera = false
                    if (!resumed || finishedResult) {
                        runCatching { camera.close() }
                        return
                    }
                    cameraDevice = camera
                    createPreviewSession(camera)
                }

                override fun onDisconnected(camera: CameraDevice) {
                    openingCamera = false
                    if (cameraDevice === camera) cameraDevice = null
                    runCatching { camera.close() }
                }

                override fun onError(camera: CameraDevice, error: Int) {
                    openingCamera = false
                    if (cameraDevice === camera) cameraDevice = null
                    runCatching { camera.close() }
                    showCameraError("相机启动失败（错误码 $error）")
                }
            }, handler)
        } catch (e: Exception) {
            openingCamera = false
            showCameraError("打开后置摄像头失败：${e.message}")
        }
    }

    private fun createPreviewSession(device: CameraDevice) {
        val preview = previewSurface ?: return
        val reader = imageReader ?: return
        val handler = backgroundHandler ?: return
        try {
            device.createCaptureSession(
                listOf(preview, reader.surface),
                object : CameraCaptureSession.StateCallback() {
                    override fun onConfigured(session: CameraCaptureSession) {
                        if (finishedResult || !resumed || cameraDevice !== device) {
                            runCatching { session.close() }
                            return
                        }
                        captureSession = session
                        try {
                            val request = device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW)
                            request.addTarget(preview)
                            request.addTarget(reader.surface)
                            val afModes = runCatching {
                                getSystemService(Context.CAMERA_SERVICE).let { service ->
                                    (service as CameraManager).getCameraCharacteristics(device.id)
                                        .get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES)
                                }
                            }.getOrNull()
                            if (afModes != null && afModes.any { it == CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE }) {
                                request.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                            } else if (afModes != null && afModes.any { it == CaptureRequest.CONTROL_AF_MODE_AUTO }) {
                                request.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_AUTO)
                            }
                            request.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
                            request.set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_AUTO)
                            session.setRepeatingRequest(request.build(), null, handler)
                        } catch (e: Exception) {
                            showCameraError("相机预览启动失败：${e.message}")
                        }
                    }

                    override fun onConfigureFailed(session: CameraCaptureSession) {
                        runCatching { session.close() }
                        showCameraError("相机预览配置失败")
                    }
                },
                handler
            )
        } catch (e: Exception) {
            showCameraError("相机预览启动失败：${e.message}")
        }
    }

    private fun closeCamera() {
        openingCamera = false
        runCatching { captureSession?.stopRepeating() }
        runCatching { captureSession?.close() }
        captureSession = null
        val device = cameraDevice
        cameraDevice = null
        runCatching { device?.close() }
        runCatching { imageReader?.close() }
        imageReader = null
        runCatching { previewSurface?.release() }
        previewSurface = null
    }

    private fun choosePreviewSize(sizes: List<Size>): Size {
        if (sizes.isEmpty()) return Size(1280, 720)
        val candidates = sizes.filter { it.width >= it.height && it.width in 640..1920 }
        return candidates.minByOrNull { size ->
            val ratioDiff = kotlin.math.abs(size.width.toFloat() / size.height - 16f / 9f)
            val sizeBias = if (size.width in 960..1440) 0f else 0.15f
            ratioDiff + sizeBias
        } ?: sizes.maxByOrNull { it.width.toLong() * it.height.toLong() } ?: Size(1280, 720)
    }

    private fun chooseScanSize(sizes: List<Size>): Size {
        if (sizes.isEmpty()) return Size(1280, 720)
        val landscape = sizes.filter { it.width >= it.height }
        val pool = if (landscape.isNotEmpty()) landscape else sizes
        return pool.minByOrNull { size ->
            kotlin.math.abs(size.width - 1280) + kotlin.math.abs(size.height - 720)
        } ?: Size(1280, 720)
    }

    /**
     * Camera2 + TextureView 的 SurfaceTexture 已自动携带相机 HAL 的缓冲区方向变换（传感器方向/镜像），
     * 这里不能再手动旋转 90/270，否则会二次旋转导致竖屏预览横躺、裁切错位。
     * 仅按有效预览宽高做中心裁切（centerCrop）缩放，让预览保持正确比例并铺满取景区域。
     */
    private fun updatePreviewTransform() {
        val viewWidth = textureView.width
        val viewHeight = textureView.height
        val size = previewSize ?: return
        if (viewWidth <= 0 || viewHeight <= 0) return
        val bufferWidth = size.width.toFloat()
        val bufferHeight = size.height.toFloat()
        if (bufferWidth <= 0f || bufferHeight <= 0f) return
        val vw = viewWidth.toFloat()
        val vh = viewHeight.toFloat()
        val angle = ((sensorOrientation % 360) + 360) % 360
        val rotated = angle == 90 || angle == 270
        val effectiveWidth = if (rotated) bufferHeight else bufferWidth
        val effectiveHeight = if (rotated) bufferWidth else bufferHeight
        val scale = maxOf(vw / effectiveWidth, vh / effectiveHeight)
        val matrix = Matrix()
        matrix.setScale(scale, scale, vw / 2f, vh / 2f)
        textureView.setTransform(matrix)
    }

    private data class GrayFrame(val data: ByteArray, val width: Int, val height: Int)

    private fun onFrameAvailable(reader: ImageReader) {
        val image: Image = try {
            reader.acquireLatestImage()
        } catch (_: Exception) {
            null
        } ?: return
        try {
            val now = SystemClock.elapsedRealtime()
            if (finishedResult || decoding.get() || now - lastDecodeRequestAt < 160L) return
            lastDecodeRequestAt = now
            val frame = extractGrayFrame(image) ?: return
            if (!decoding.compareAndSet(false, true)) return
            scanExecutor.execute {
                try {
                    val text = decodeQr(frame)
                    if (!text.isNullOrBlank() && resumed && QrCodePayload.parse(text) != null && !finishedResult) {
                        mainHandler.post { deliverResult(text) }
                    }
                } finally {
                    decoding.set(false)
                }
            }
        } finally {
            runCatching { image.close() }
        }
    }

    private fun extractGrayFrame(image: Image): GrayFrame? {
        if (image.planes.isEmpty()) return null
        val width = image.width
        val height = image.height
        if (width <= 0 || height <= 0) return null
        val plane = image.planes[0]
        val buffer = plane.buffer
        val rowStride = plane.rowStride
        val pixelStride = plane.pixelStride
        val out = ByteArray(width * height)
        try {
            if (pixelStride == 1 && rowStride == width) {
                buffer.position(0)
                val len = minOf(out.size, buffer.remaining())
                buffer.get(out, 0, len)
            } else {
                val row = ByteArray(rowStride)
                for (r in 0 until height) {
                    val offset = r * rowStride
                    if (offset >= buffer.limit()) break
                    buffer.position(offset)
                    val len = minOf(rowStride, buffer.limit() - offset)
                    buffer.get(row, 0, len)
                    if (pixelStride == 1) {
                        System.arraycopy(row, 0, out, r * width, minOf(width, len))
                    } else {
                        for (c in 0 until width) {
                            val p = c * pixelStride
                            if (p < len) out[r * width + c] = row[p]
                        }
                    }
                }
            }
        } catch (_: Exception) {
            return null
        }
        return GrayFrame(out, width, height)
    }

    private fun rotateGray(frame: GrayFrame, degrees: Int): GrayFrame {
        val w = frame.width
        val h = frame.height
        val src = frame.data
        return when (((degrees % 360) + 360) % 360) {
            90 -> {
                val out = ByteArray(w * h)
                val nw = h
                for (y in 0 until h) {
                    val row = y * w
                    for (x in 0 until w) {
                        out[x * nw + (h - 1 - y)] = src[row + x]
                    }
                }
                GrayFrame(out, h, w)
            }
            180 -> {
                val out = ByteArray(w * h)
                for (i in 0 until w * h) out[w * h - 1 - i] = src[i]
                GrayFrame(out, w, h)
            }
            270 -> {
                val out = ByteArray(w * h)
                val nw = h
                for (y in 0 until h) {
                    val row = y * w
                    for (x in 0 until w) {
                        out[(w - 1 - x) * nw + y] = src[row + x]
                    }
                }
                GrayFrame(out, h, w)
            }
            else -> frame
        }
    }

    private fun decodeQr(frame: GrayFrame): String? {
        val angle = ((sensorOrientation % 360) + 360) % 360
        val candidates = linkedSetOf(angle, (360 - angle) % 360)
        val hints = mapOf<DecodeHintType, Any>(
            DecodeHintType.TRY_HARDER to true,
            DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE)
        )
        for (degrees in candidates) {
            val rotated = rotateGray(frame, degrees)
            val source = PlanarYUVLuminanceSource(
                rotated.data, rotated.width, rotated.height,
                0, 0, rotated.width, rotated.height, false
            )
            val binary = BinaryBitmap(HybridBinarizer(source))
            val text = try {
                QRCodeReader().decode(binary, hints).text
            } catch (_: Exception) {
                null
            }
            if (!text.isNullOrBlank()) return text
        }
        return null
    }

    private fun deliverResult(text: String) {
        if (finishedResult || isFinishing || !resumed) return
        finishedResult = true
        val data = Intent().putExtra(EXTRA_QR_RESULT, text)
        setResult(Activity.RESULT_OK, data)
        finish()
    }

    /** 取景遮罩：四周半透明暗色、中间镂空圆角扫描框、四角取景角标与上下往返的扫描线。 */
    private class ScanOverlayView(context: Context) : View(context) {
        private val frameRect = RectF()
        private val dimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(150, 0, 0, 0)
            style = Paint.Style.FILL
        }
        private val framePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(210, 124, 184, 255)
            style = Paint.Style.STROKE
            strokeWidth = dp(context, 2f)
        }
        private val bracketPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(245, 248, 250, 252)
            style = Paint.Style.STROKE
            strokeWidth = dp(context, 4f)
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val scanLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(235, 124, 184, 255)
            style = Paint.Style.STROKE
            strokeWidth = dp(context, 2.5f)
            strokeCap = Paint.Cap.ROUND
        }
        private val scanGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(55, 124, 184, 255)
            style = Paint.Style.STROKE
            strokeWidth = dp(context, 10f)
            strokeCap = Paint.Cap.ROUND
        }
        private var radius = dp(context, 22f)
        private var scanProgress = 0f
        private val animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 2200L
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.REVERSE
            addUpdateListener {
                scanProgress = it.animatedValue as Float
                invalidate()
            }
        }

        private fun dp(context: Context, value: Float): Float = value * context.resources.displayMetrics.density

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            val side = minOf(w * 0.74f, h * 0.42f)
            val left = (w - side) / 2f
            val top = h * 0.25f
            frameRect.set(left, top, left + side, top + side)
        }

        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            animator.start()
        }

        override fun onDetachedFromWindow() {
            animator.cancel()
            super.onDetachedFromWindow()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            if (frameRect.isEmpty) return
            val path = Path().apply {
                fillType = Path.FillType.EVEN_ODD
                addRect(0f, 0f, width.toFloat(), height.toFloat(), Path.Direction.CW)
                addRoundRect(frameRect, radius, radius, Path.Direction.CW)
            }
            canvas.drawPath(path, dimPaint)
            canvas.drawRoundRect(frameRect, radius, radius, framePaint)

            // 四角取景角标
            val len = frameRect.width() * 0.12f
            val l = frameRect.left
            val t = frameRect.top
            val r = frameRect.right
            val b = frameRect.bottom
            val cornerPath = Path().apply {
                moveTo(l, t + len); lineTo(l, t); lineTo(l + len, t)
                moveTo(r - len, t); lineTo(r, t); lineTo(r, t + len)
                moveTo(l, b - len); lineTo(l, b); lineTo(l + len, b)
                moveTo(r - len, b); lineTo(r, b); lineTo(r, b - len)
            }
            canvas.drawPath(cornerPath, bracketPaint)

            // 上下往返的扫描线
            val innerTop = frameRect.top + dp(context, 14f)
            val innerBottom = frameRect.bottom - dp(context, 14f)
            val y = innerTop + (innerBottom - innerTop) * scanProgress
            val lineLeft = frameRect.left + dp(context, 18f)
            val lineRight = frameRect.right - dp(context, 18f)
            canvas.drawLine(lineLeft, y, lineRight, y, scanGlowPaint)
            canvas.drawLine(lineLeft, y, lineRight, y, scanLinePaint)
        }
    }
}