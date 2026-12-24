package com.cx.sign.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color as AndroidColor
import android.graphics.Paint
import android.graphics.Path
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.baidu.mapapi.map.BaiduMap
import com.baidu.mapapi.map.BitmapDescriptor
import com.baidu.mapapi.map.BitmapDescriptorFactory
import com.baidu.mapapi.map.MapStatus
import com.baidu.mapapi.map.MapStatusUpdateFactory
import com.baidu.mapapi.map.MarkerOptions
import com.baidu.mapapi.map.Overlay
import com.baidu.mapapi.map.TextureMapView
import com.baidu.mapapi.model.LatLng
import com.cx.sign.CxApp
import com.cx.sign.data.BaiduDarkStyle
import com.cx.sign.data.BaiduMapSdk
import com.cx.sign.data.BaiduPageResult
import com.cx.sign.data.BaiduPlace
import com.cx.sign.data.BaiduPlaceName
import com.cx.sign.data.BaiduPlaceSearcher
import com.cx.sign.data.BaiduSuggestion
import com.cx.sign.data.BaiduSdkInitResult
import com.cx.sign.data.SavedLocation
import com.cx.sign.ui.theme.CxColors
import com.cx.sign.ui.theme.CxTheme
import com.cx.sign.ui.theme.SignColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class PickerPhase { Checking, Consent, Setup, Ready, Error }

/**
 * 百度地图选点页（独立全屏 Activity）。
 *
 * 交互：搜索联想 / 搜索 POI → 地图点选或点击结果 → 调百度逆地理得到全名与 BD-09 六位坐标 →
 * 底部卡片「确定」把结果回填到原表单；「保存地点」可填备注名（≤24 字）并写入已保存地点。
 */
class BaiduMapPickerActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT)
        )
        val initLat = intent.getStringExtra(BaiduMapPickerContract.EXTRA_LAT).orEmpty()
        val initLng = intent.getStringExtra(BaiduMapPickerContract.EXTRA_LNG).orEmpty()
        setContent {
            CxTheme {
                BaiduMapPickerScreen(
                    initLat = initLat,
                    initLng = initLng,
                    onClose = { finish() },
                    onConfirmPlace = { place -> deliver(place) }
                )
            }
        }
    }

    private fun deliver(place: BaiduPlace) {
        setResult(RESULT_OK, BaiduMapPickerContract.resultIntent(place))
        finish()
    }
}

@Composable
private fun BaiduMapPickerScreen(
    initLat: String,
    initLng: String,
    onClose: () -> Unit,
    onConfirmPlace: (BaiduPlace) -> Unit
) {
    val context = LocalContext.current
    val settings = remember { CxApp.instance.settings }
    val scope = rememberCoroutineScope()

    var phase by remember { mutableStateOf(PickerPhase.Checking) }
    var errorText by remember { mutableStateOf("") }
    var lastCenterRaw by remember { mutableStateOf("") }
    var showConsent by remember { mutableStateOf(false) }

    fun proceedAfterConsent() {
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                BaiduMapSdk.ensureInitialized(context, privacyAgreed = true)
            }
            when (result) {
                BaiduSdkInitResult.Ok -> {
                    lastCenterRaw = runCatching { settings.getBaiduLastCenter() }.getOrDefault("")
                    phase = PickerPhase.Ready
                }
                BaiduSdkInitResult.NoApiKey -> {
                    phase = PickerPhase.Setup
                }
                BaiduSdkInitResult.NotAgreed -> {
                    showConsent = true
                    phase = PickerPhase.Consent
                }
                BaiduSdkInitResult.ApiKeyChanged -> {
                    errorText = "检测到百度地图 AK 已更换。\n请从最近任务中划掉本软件后重新打开，再进入地图选点即可生效。"
                    phase = PickerPhase.Error
                }
                is BaiduSdkInitResult.Failed -> {
                    errorText = "百度地图初始化失败：${result.message}"
                    phase = PickerPhase.Error
                }
            }
        }
    }

    LaunchedEffect(Unit) {
        if (BaiduMapSdk.apiKey(context).isBlank()) {
            phase = PickerPhase.Setup
            return@LaunchedEffect
        }
        val agreed = runCatching { settings.isBaiduPrivacyAgreed() }.getOrDefault(false)
        if (agreed) {
            proceedAfterConsent()
        } else {
            showConsent = true
            phase = PickerPhase.Consent
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(CxColors.Background)
    ) {
        when (phase) {
            PickerPhase.Checking -> {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .statusBarsPadding(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    CircularProgressIndicator(
                        color = CxColors.Accent,
                        strokeWidth = 2.dp,
                        modifier = Modifier.size(28.dp)
                    )
                    Spacer(Modifier.height(12.dp))
                    Text("正在准备百度地图…", fontSize = 13.sp, color = CxColors.TextSecondary)
                }
            }

            PickerPhase.Error -> {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .statusBarsPadding()
                ) {
                    PickerTopBar(onClose = onClose)
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        Text(
                            text = "地图选点暂不可用",
                            fontSize = 17.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = CxColors.TextPrimary
                        )
                        Spacer(Modifier.height(10.dp))
                        Text(
                            text = errorText,
                            fontSize = 13.sp,
                            color = CxColors.TextSecondary,
                            lineHeight = 20.sp,
                            textAlign = TextAlign.Center
                        )
                        Spacer(Modifier.height(18.dp))
                        CxPrimaryButton(
                            text = "填写 / 修改 AK",
                            onClick = {
                                showConsent = false
                                phase = PickerPhase.Setup
                            },
                            modifier = Modifier.width(200.dp),
                            icon = Icons.Filled.LocationOn
                        )
                        Spacer(Modifier.height(8.dp))
                        CxSecondaryButton(
                            text = "返回",
                            onClick = onClose,
                            modifier = Modifier.width(160.dp)
                        )
                    }
                }
            }

            PickerPhase.Setup -> {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .statusBarsPadding()
                ) {
                    PickerTopBar(onClose = onClose)
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f)
                    ) {
                        BaiduAkSetupContent(
                            initialAk = BaiduMapSdk.apiKey(context),
                            onAkSaved = {
                                scope.launch {
                                    val agreed = runCatching { settings.isBaiduPrivacyAgreed() }.getOrDefault(false)
                                    if (agreed) {
                                        phase = PickerPhase.Checking
                                        proceedAfterConsent()
                                    } else {
                                        showConsent = true
                                        phase = PickerPhase.Consent
                                    }
                                }
                            },
                            onAkCleared = {},
                            modifier = Modifier.fillMaxSize(),
                            showTitle = true,
                            saveButtonLabel = "保存并启用地图"
                        )
                    }
                }
            }

            PickerPhase.Ready -> {
                BaiduMapPickerContent(
                    initLat = initLat,
                    initLng = initLng,
                    lastCenterRaw = lastCenterRaw,
                    onClose = onClose,
                    onConfirmPlace = onConfirmPlace
                )
            }

            PickerPhase.Consent -> {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .statusBarsPadding()
                ) {
                    PickerTopBar(onClose = onClose)
                }
            }
        }

        if (showConsent && phase == PickerPhase.Consent) {
            BaiduPrivacyConsentDialog(
                onDecline = {
                    showConsent = false
                    onClose()
                },
                onAgree = {
                    scope.launch {
                        runCatching { settings.setBaiduPrivacyAgreed(true) }
                        showConsent = false
                        phase = PickerPhase.Checking
                        proceedAfterConsent()
                    }
                }
            )
        }
    }
}

@Composable
private fun PickerTopBar(onClose: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(48.dp)
            .padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        CxIconButton(
            icon = Icons.AutoMirrored.Filled.ArrowBack,
            onClick = onClose,
            contentDescription = "返回"
        )
        Text(
            text = "百度地图选点",
            fontSize = 17.sp,
            fontWeight = FontWeight.SemiBold,
            color = CxColors.TextPrimary,
            modifier = Modifier.weight(1f)
        )
        Surface(
            shape = RoundedCornerShape(8.dp),
            color = CxColors.AccentSoft,
            border = BorderStroke(1.dp, CxColors.Accent.copy(alpha = 0.35f))
        ) {
            Text(
                text = "BD-09",
                fontSize = 10.sp,
                color = CxColors.Accent,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
            )
        }
        Spacer(Modifier.width(10.dp))
    }
}

@Composable
private fun BaiduPrivacyConsentDialog(
    onDecline: () -> Unit,
    onAgree: () -> Unit
) {
    Dialog(onDismissRequest = onDecline) {
        CxDialogSurface(Modifier.fillMaxWidth()) {
            Text(
                text = "使用百度地图服务",
                fontSize = 17.sp,
                fontWeight = FontWeight.SemiBold,
                color = CxColors.TextPrimary
            )
            Spacer(Modifier.height(10.dp))
            Text(
                text = "地点搜索、地图选点和地址解析由百度地图 SDK 提供。继续使用前，请阅读并同意《百度地图开放平台服务协议》与《百度地图隐私政策》。",
                fontSize = 13.sp,
                color = CxColors.TextSecondary,
                lineHeight = 19.sp
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = "• 使用你在本机填写并加密保存的百度地图 AK 初始化 SDK\n" +
                    "• 仅在打开地图选点页并同意后初始化百度地图 SDK\n" +
                    "• 搜索关键词、地图点坐标与设备网络信息会发送给百度地图，用于返回地点结果\n" +
                    "• 选中的地点全名和坐标保存在本机，并在你提交签到时随原有地点字段上传",
                fontSize = 12.sp,
                color = CxColors.TextSecondary,
                lineHeight = 18.sp
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = "地点全名：中国 + 省 + 市 + 区/县 + 街道/乡镇 + 地点名；坐标为 BD-09，保留 6 位小数。",
                fontSize = 11.sp,
                color = CxColors.TextTertiary,
                lineHeight = 16.sp
            )
            Spacer(Modifier.height(16.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                CxSecondaryButton(
                    text = "暂不使用",
                    onClick = onDecline,
                    modifier = Modifier.weight(1f)
                )
                CxPrimaryButton(
                    text = "同意并继续",
                    onClick = onAgree,
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

@Composable
private fun BaiduMapPickerContent(
    initLat: String,
    initLng: String,
    lastCenterRaw: String,
    onClose: () -> Unit,
    onConfirmPlace: (BaiduPlace) -> Unit
) {
    val context = LocalContext.current
    val hostActivity = context as? ComponentActivity
    val settings = remember { CxApp.instance.settings }
    val scope = rememberCoroutineScope()
    val savedLocs by settings.savedLocations.collectAsState(initial = emptyList())
    val pickerUi = rememberLocationPickerUiState()
    val searcher = remember { BaiduPlaceSearcher() }
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current

    val initial = remember { resolveInitialCenter(initLat, initLng, lastCenterRaw) }
    val mapViewRef = remember { mutableStateOf<TextureMapView?>(null) }
    val markerRef = remember { mutableStateOf<Overlay?>(null) }
    val pinDescriptor = remember { createPinDescriptor(context) }

    var mapLoaded by remember { mutableStateOf(false) }
    var mapError by remember { mutableStateOf<String?>(null) }
    var mapRetryKey by remember { mutableIntStateOf(0) }
    var lastPickPoint by remember { mutableStateOf<LatLng?>(null) }

    var keyword by remember { mutableStateOf("") }
    var suppressSuggestFor by remember { mutableStateOf<String?>(null) }
    var suggestions by remember { mutableStateOf<List<BaiduSuggestion>>(emptyList()) }
    var results by remember { mutableStateOf<List<BaiduPlace>>(emptyList()) }
    var resultPage by remember { mutableIntStateOf(0) }
    var resultTotalPage by remember { mutableIntStateOf(0) }
    var lastQuery by remember { mutableStateOf("") }
    var searching by remember { mutableStateOf(false) }
    var loadingMore by remember { mutableStateOf(false) }
    var searchError by remember { mutableStateOf<String?>(null) }
    var overlayVisible by remember { mutableStateOf(false) }
    var searchSeq by remember { mutableIntStateOf(0) }
    var requestSeq by remember { mutableIntStateOf(0) }

    var selected by remember { mutableStateOf<BaiduPlace?>(null) }
    var reverseMain by remember { mutableStateOf<BaiduPlace?>(null) }
    var nearby by remember { mutableStateOf<List<BaiduPlace>>(emptyList()) }
    var searchingPlace by remember { mutableStateOf(false) }
    var placeError by remember { mutableStateOf<String?>(null) }

    fun showMarker(point: LatLng) {
        if (!mapLoaded) return
        val map = mapViewRef.value?.map ?: return
        runCatching {
            markerRef.value?.remove()
            markerRef.value = map.addOverlay(
                MarkerOptions()
                    .position(point)
                    .icon(pinDescriptor)
                    .anchor(0.5f, 1f)
            )
        }
    }

    fun removeMarker() {
        runCatching { markerRef.value?.remove() }
        markerRef.value = null
    }

    fun animateTo(point: LatLng, zoom: Float) {
        val map = mapViewRef.value?.map ?: return
        runCatching { map.animateMapStatus(MapStatusUpdateFactory.newLatLngZoom(point, zoom)) }
    }

    fun saveLastCenter(point: LatLng) {
        val text = "${point.latitude},${point.longitude}"
        scope.launch { runCatching { settings.setBaiduLastCenter(text) } }
    }

    fun clearSelection() {
        requestSeq++
        searchSeq++
        selected = null
        reverseMain = null
        nearby = emptyList()
        placeError = null
        searchingPlace = false
        removeMarker()
    }

    fun pickPointOnMap(latLng: LatLng) {
        lastPickPoint = latLng
        val seq = ++requestSeq
        searchSeq++
        searching = false
        loadingMore = false
        selected = null
        nearby = emptyList()
        reverseMain = null
        placeError = null
        searchingPlace = true
        overlayVisible = false
        focusManager.clearFocus()
        keyboard?.hide()
        showMarker(latLng)
        scope.launch {
            val (res, err) = searcher.reverse(latLng)
            if (seq != requestSeq) return@launch
            searchingPlace = false
            if (res == null) {
                placeError = err ?: "获取地点信息失败，请重试"
            } else {
                reverseMain = res.place
                selected = res.place
                nearby = res.nearby
            }
        }
    }

    fun selectSearchPlace(place: BaiduPlace) {
        val ll = place.toLatLng() ?: return
        searchSeq++
        searching = false
        loadingMore = false
        overlayVisible = false
        results = emptyList()
        suggestions = emptyList()
        nearby = emptyList()
        reverseMain = null
        placeError = null
        searchingPlace = false
        selected = place
        focusManager.clearFocus()
        keyboard?.hide()
        showMarker(ll)
        animateTo(ll, 17f)
        // 少数 POI 结果缺省/市/区，用逆地理补齐后按统一规则重算全名
        val needEnrich = place.province.isBlank() || place.city.isBlank() || place.district.isBlank()
        if (needEnrich) {
            val seq = ++requestSeq
            scope.launch {
                val (res, _) = searcher.reverse(ll)
                val rev = res?.place ?: return@launch
                if (seq != requestSeq) return@launch
                val cur = selected ?: return@launch
                if (cur.lat != place.lat || cur.lng != place.lng) return@launch
                val prov = cur.province.ifBlank { rev.province }
                val city = cur.city.ifBlank { rev.city }
                val dist = cur.district.ifBlank { rev.district }
                val town = cur.town.ifBlank { rev.town }
                val full = BaiduPlaceName.fullName(
                    province = prov,
                    city = city,
                    district = dist,
                    town = town,
                    name = cur.name,
                    formattedAddress = if (cur.name.isBlank()) cur.detailAddress else ""
                ).ifBlank { cur.fullName }
                selected = cur.copy(
                    fullName = full,
                    province = prov,
                    city = city,
                    district = dist,
                    town = town
                )
            }
        }
    }

    fun runSearch(
        rawQuery: String,
        city: String = "",
        preferUid: String = "",
        fallbackPoint: LatLng? = null
    ) {
        val kw = rawQuery.trim()
        if (kw.isEmpty()) return
        val seq = ++searchSeq
        overlayVisible = true
        searching = true
        loadingMore = false
        searchError = null
        results = emptyList()
        resultPage = 0
        resultTotalPage = 0
        lastQuery = kw
        scope.launch {
            val (page, err) = searcher.searchPoi(kw, city, 0)
            if (seq != searchSeq) return@launch
            searching = false
            if (page == null) {
                if (fallbackPoint != null) {
                    overlayVisible = false
                    pickPointOnMap(fallbackPoint)
                    return@launch
                }
                searchError = err ?: "搜索失败，请稍后重试"
                return@launch
            }
            val exact = if (preferUid.isNotBlank()) page.places.firstOrNull { it.uid == preferUid } else null
            if (exact != null) {
                selectSearchPlace(exact)
                return@launch
            }
            if (page.places.isEmpty() && fallbackPoint != null) {
                overlayVisible = false
                pickPointOnMap(fallbackPoint)
                return@launch
            }
            results = page.places
            resultPage = page.pageNum
            resultTotalPage = page.totalPage
            if (page.places.isEmpty()) {
                searchError = err ?: "未找到相关地点，试试更具体的关键词"
            }
        }
    }

    fun loadMoreSearchResults() {
        if (searching || loadingMore) return
        val kw = lastQuery
        if (kw.isBlank() || results.isEmpty()) return
        val next = resultPage + 1
        if (next >= resultTotalPage || results.size >= 60) return
        val seq = searchSeq
        loadingMore = true
        searchError = null
        scope.launch {
            val (page, err) = searcher.searchPoi(kw, "", next)
            if (seq != searchSeq) return@launch
            loadingMore = false
            if (page == null) {
                searchError = err ?: "加载更多失败，请重试"
                return@launch
            }
            val existing = results.map { it.uid.ifBlank { it.fullName + it.lat + it.lng } }.toSet()
            results = results + page.places.filter {
                it.uid.ifBlank { it.fullName + it.lat + it.lng } !in existing
            }
            resultPage = maxOf(resultPage, page.pageNum, next)
            resultTotalPage = maxOf(resultTotalPage, page.totalPage)
        }
    }

    fun openSuggestion(s: BaiduSuggestion) {
        suppressSuggestFor = s.key
        keyword = s.key
        suggestions = emptyList()
        focusManager.clearFocus()
        keyboard?.hide()
        val fallback = s.lat?.let { la -> s.lng?.let { ln -> LatLng(la, ln) } }
        runSearch(s.key, s.city, preferUid = s.uid, fallbackPoint = fallback)
    }

    fun submitSearch() {
        val kw = keyword.trim()
        if (kw.isEmpty()) return
        focusManager.clearFocus()
        keyboard?.hide()
        runSearch(kw)
    }

    fun confirmSelection(place: BaiduPlace) {
        onConfirmPlace(place)
    }

    fun onKeywordChange(value: String) {
        if (value == keyword) return
        keyword = value
        searchSeq++
        results = emptyList()
        resultPage = 0
        resultTotalPage = 0
        searchError = null
        searching = false
        loadingMore = false
        overlayVisible = value.isNotBlank()
        if (value.isBlank()) {
            suggestions = emptyList()
            overlayVisible = false
        }
    }

    // 搜索联想：300ms 防抖；选中联想词时跳过触发
    LaunchedEffect(keyword) {
        val kw = keyword.trim()
        if (kw.isEmpty()) {
            suggestions = emptyList()
            return@LaunchedEffect
        }
        if (suppressSuggestFor == kw) {
            suppressSuggestFor = null
            return@LaunchedEffect
        }
        delay(320)
        val (list, _) = searcher.suggest(kw)
        if (keyword.trim() != kw) return@LaunchedEffect
        suggestions = list
        if (list.isNotEmpty() && results.isEmpty() && !searching) overlayVisible = true
    }

    // 地图 15 秒未加载成功则提示（可重试）
    LaunchedEffect(mapRetryKey) {
        if (mapLoaded) return@LaunchedEffect
        delay(15_000)
        if (!mapLoaded) {
            mapError = "地图加载失败或较慢：请检查网络；若持续失败，请确认 AK 有效、包名与签名 SHA1 匹配，并已启用地图 SDK、地点检索、逆地理编码服务"
        }
    }

    DisposableEffect(Unit) {
        val observer = object : DefaultLifecycleObserver {
            override fun onResume(owner: LifecycleOwner) {
                mapViewRef.value?.let { runCatching { it.onResume() } }
            }

            override fun onPause(owner: LifecycleOwner) {
                mapViewRef.value?.let { runCatching { it.onPause() } }
            }
        }
        hostActivity?.lifecycle?.addObserver(observer)
        onDispose {
            runCatching { hostActivity?.lifecycle?.removeObserver(observer) }
            runCatching { mapViewRef.value?.onPause() }
            runCatching { mapViewRef.value?.onDestroy() }
            mapViewRef.value = null
            markerRef.value = null
            searcher.destroy()
        }
    }

    BackHandler(enabled = overlayVisible) {
        overlayVisible = false
        focusManager.clearFocus()
        keyboard?.hide()
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(CxColors.Background)
            .statusBarsPadding()
            .imePadding()
    ) {
        PickerTopBar(onClose = onClose)
        PickerSearchField(
            value = keyword,
            onValueChange = { onKeywordChange(it) },
            onClear = {
                onKeywordChange("")
                suggestions = emptyList()
                results = emptyList()
                searchError = null
            },
            onSearch = { submitSearch() },
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
        )

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
        ) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { c ->
                    TextureMapView(c).also { mv ->
                        mapViewRef.value = mv
                        runCatching { BaiduDarkStyle.apply(mv, c) }
                        runCatching {
                            mv.showZoomControls(false)
                            mv.showScaleControl(false)
                            val map = mv.map
                            map.setMapType(BaiduMap.MAP_TYPE_NORMAL)
                            map.uiSettings.apply {
                                setCompassEnabled(false)
                                setRotateGesturesEnabled(false)
                                setOverlookingGesturesEnabled(false)
                            }
                            map.setMapStatus(MapStatusUpdateFactory.newLatLngZoom(initial.first, initial.second))
                            map.setOnMapLoadedCallback {
                                mapLoaded = true
                                mapError = null
                                val point = selected?.toLatLng() ?: lastPickPoint
                                if (point != null) showMarker(point)
                            }
                            map.setOnMapClickListener(object : BaiduMap.OnMapClickListener {
                                override fun onMapClick(point: LatLng?) {
                                    if (point != null) pickPointOnMap(point)
                                }

                                override fun onMapPoiClick(mapPoi: com.baidu.mapapi.map.MapPoi?) {
                                    // 点击地图上的 POI 图标/名称同样视为用户主动点选该位置
                                    val point = mapPoi?.position ?: return
                                    pickPointOnMap(point)
                                }
                            })
                            map.setOnMapStatusChangeListener(object : BaiduMap.OnMapStatusChangeListener {
                                override fun onMapStatusChangeStart(status: MapStatus) = Unit
                                override fun onMapStatusChangeStart(status: MapStatus, reason: Int) = Unit
                                override fun onMapStatusChange(status: MapStatus) = Unit
                                override fun onMapStatusChangeFinish(status: MapStatus) {
                                    // 拖动或缩放地图只记录视野中心，便于下次打开时恢复；
                                    // 不在这里重新选点，只有用户实际点击地图（或选择搜索结果）才更新指示标和地点信息。
                                    val target: LatLng? = status.target
                                    if (target == null || !target.latitude.isFinite() || !target.longitude.isFinite()) return
                                    saveLastCenter(target)
                                }
                            })
                        }
                    }
                }
            )

            // 地图加载中
            if (!mapLoaded && mapError == null) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        CircularProgressIndicator(
                            color = CxColors.Accent,
                            strokeWidth = 2.dp,
                            modifier = Modifier.size(26.dp)
                        )
                        Spacer(Modifier.height(8.dp))
                        Text("正在加载百度地图…", fontSize = 12.sp, color = CxColors.TextSecondary)
                    }
                }
            }

            // 地图错误横幅
            mapError?.let { msg ->
                Surface(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    shape = RoundedCornerShape(12.dp),
                    color = CxColors.Surface,
                    border = BorderStroke(1.dp, SignColors.Danger.copy(alpha = 0.5f))
                ) {
                    Row(
                        modifier = Modifier.padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = msg,
                            fontSize = 12.sp,
                            color = SignColors.Danger,
                            lineHeight = 17.sp,
                            modifier = Modifier.weight(1f)
                        )
                        CxTextButton(
                            text = "重试",
                            onClick = {
                                mapError = null
                                mapRetryKey++
                                val mv = mapViewRef.value
                                if (mv != null) {
                                    runCatching {
                                        mv.onResume()
                                        mv.map.setMapStatus(
                                            MapStatusUpdateFactory.newLatLngZoom(initial.first, initial.second)
                                        )
                                    }
                                }
                            },
                            color = CxColors.Accent
                        )
                    }
                }
            }

            // 空闲提示
            if (mapLoaded && mapError == null && selected == null && !searchingPlace && placeError == null && !overlayVisible) {
                Surface(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = 10.dp),
                    shape = RoundedCornerShape(16.dp),
                    color = CxColors.Background.copy(alpha = 0.72f),
                    border = BorderStroke(1.dp, CxColors.Border)
                ) {
                    Text(
                        text = "拖动可移动视野，点击地图选择位置",
                        fontSize = 11.sp,
                        color = CxColors.TextSecondary,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                    )
                }
            }

            // 搜索联想 + 搜索结果面板
            if (overlayVisible) {
                Surface(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    shape = RoundedCornerShape(16.dp),
                    color = CxColors.Surface,
                    border = BorderStroke(1.dp, CxColors.Border)
                ) {
                    Column(Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 14.dp, end = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            CxDotText(
                                text = when {
                                    searching -> "正在搜索「${keyword.trim()}」…"
                                    results.isNotEmpty() -> "已找到 ${results.size} 个地点"
                                    suggestions.isNotEmpty() -> "联想词 · 点击直接搜索"
                                    else -> "搜索地点"
                                },
                                fontSize = 11.sp,
                                color = CxColors.TextTertiary,
                                chipFontSize = 10.sp,
                                modifier = Modifier.weight(1f)
                            )
                            CxTextButton(
                                text = "收起",
                                onClick = {
                                    overlayVisible = false
                                    focusManager.clearFocus()
                                    keyboard?.hide()
                                },
                                color = CxColors.TextSecondary
                            )
                        }
                        HorizontalDivider(color = CxColors.Divider)
                        LazyColumn(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 430.dp),
                            contentPadding = PaddingValues(bottom = 6.dp)
                        ) {
                            if (searching && results.isEmpty()) {
                                item {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 14.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        CircularProgressIndicator(
                                            color = CxColors.Accent,
                                            strokeWidth = 2.dp,
                                            modifier = Modifier.size(16.dp)
                                        )
                                        Spacer(Modifier.width(10.dp))
                                        Text("正在搜索，请稍候…", fontSize = 13.sp, color = CxColors.TextSecondary)
                                    }
                                }
                            }
                            if (suggestions.isNotEmpty()) {
                                item { OverlaySectionLabel("联想词") }
                                itemsIndexed(
                                    suggestions,
                                    key = { index, s -> "sug_${index}_${s.key}_${s.city}" }
                                ) { _, s ->
                                    SuggestionRow(item = s, onClick = { openSuggestion(s) })
                                }
                            }
                            if (results.isNotEmpty()) {
                                item { OverlaySectionLabel("地点结果 · 点击选中并定位") }
                                itemsIndexed(
                                    results,
                                    key = { index, p -> "poi_${p.uid.ifBlank { p.fullName }}_$index" }
                                ) { _, p ->
                                    SearchResultRow(item = p, onClick = { selectSearchPlace(p) })
                                }
                                if (resultPage + 1 < resultTotalPage && results.size < 60) {
                                    item {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(horizontal = 14.dp, vertical = 6.dp),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            CxSecondaryButton(
                                                text = if (loadingMore) "加载中…" else "加载更多",
                                                onClick = { loadMoreSearchResults() },
                                                enabled = !loadingMore,
                                                loading = loadingMore,
                                                minHeight = 38.dp
                                            )
                                        }
                                    }
                                }
                            }
                            if (!searching && searchError != null) {
                                item {
                                    Text(
                                        text = searchError.orEmpty(),
                                        fontSize = 12.sp,
                                        color = SignColors.Warning,
                                        lineHeight = 17.sp,
                                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp)
                                    )
                                }
                            }
                            if (!searching && suggestions.isEmpty() && results.isEmpty() && searchError == null) {
                                item {
                                    Text(
                                        text = "输入关键词后按键盘搜索键或右侧放大镜搜索",
                                        fontSize = 12.sp,
                                        color = CxColors.TextTertiary,
                                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 14.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // 底部：已选地点卡片 / 正在获取 / 错误重试
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp)
                    .padding(bottom = 12.dp)
                    .navigationBarsPadding()
            ) {
                val current = selected
                when {
                    current != null -> {
                        SelectedPlaceCard(
                            place = current,
                            reverseMain = reverseMain,
                            nearby = nearby,
                            onSelectChip = { place ->
                                selected = place
                                placeError = null
                                val ll = place.toLatLng()
                                if (ll != null) showMarker(ll)
                            },
                            onSave = { pickerUi.prepareSaveFromPlace(current) },
                            onConfirm = { confirmSelection(current) },
                            onClose = { clearSelection() }
                        )
                    }

                    searchingPlace -> {
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(16.dp),
                            color = CxColors.Surface,
                            border = BorderStroke(1.dp, CxColors.Border)
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                CircularProgressIndicator(
                                    color = CxColors.Accent,
                                    strokeWidth = 2.dp,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(Modifier.width(12.dp))
                                Text(
                                    text = "正在获取该位置的地点全名与坐标…",
                                    fontSize = 13.sp,
                                    color = CxColors.TextSecondary
                                )
                            }
                        }
                    }

                    placeError != null -> {
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(16.dp),
                            color = CxColors.Surface,
                            border = BorderStroke(1.dp, SignColors.Danger.copy(alpha = 0.45f))
                        ) {
                            Column(Modifier.padding(14.dp)) {
                                Text(
                                    text = "获取地点失败",
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = SignColors.Danger
                                )
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    text = placeError.orEmpty(),
                                    fontSize = 12.sp,
                                    color = CxColors.TextSecondary,
                                    lineHeight = 17.sp
                                )
                                Spacer(Modifier.height(8.dp))
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    CxSecondaryButton(
                                        text = "重试",
                                        onClick = { lastPickPoint?.let { pickPointOnMap(it) } },
                                        modifier = Modifier.weight(1f),
                                        minHeight = 38.dp
                                    )
                                    CxSecondaryButton(
                                        text = "取消",
                                        onClick = { clearSelection() },
                                        modifier = Modifier.weight(1f),
                                        minHeight = 38.dp
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    LocationPickerOverlays(
        uiState = pickerUi,
        savedLocations = savedLocs,
        onPickSaved = { saved ->
            val sign = saved.toSignLocationOrNull()
            if (sign != null) {
                confirmSelection(
                    BaiduPlace(
                        uid = saved.poiUid,
                        fullName = sign.text,
                        lat = sign.latitude,
                        lng = sign.longitude,
                        province = saved.province,
                        city = saved.city,
                        district = saved.district,
                        sourceType = if (saved.isBaidu) BaiduPlace.SOURCE_TYPE_POI else BaiduPlace.SOURCE_TYPE_MAP_TAP
                    )
                )
            }
        },
        onOpenMap = {}
    )
}

@Composable
private fun PickerSearchField(
    value: String,
    onValueChange: (String) -> Unit,
    onClear: () -> Unit,
    onSearch: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .height(48.dp),
        shape = RoundedCornerShape(14.dp),
        color = CxColors.SurfaceAlt,
        border = BorderStroke(1.dp, CxColors.BorderStrong)
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(start = 12.dp, end = 2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Filled.Search,
                contentDescription = null,
                tint = CxColors.TextTertiary,
                modifier = Modifier.size(18.dp)
            )
            Spacer(Modifier.width(8.dp))
            Box(
                modifier = Modifier.weight(1f),
                contentAlignment = Alignment.CenterStart
            ) {
                if (value.isEmpty()) {
                    Text(
                        text = "搜索地点 / 地址，如：北京故宫",
                        fontSize = 14.sp,
                        color = CxColors.TextTertiary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                BasicTextField(
                    value = value,
                    onValueChange = onValueChange,
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    textStyle = TextStyle(fontSize = 14.sp, color = CxColors.TextPrimary),
                    cursorBrush = SolidColor(CxColors.Accent),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { onSearch() }),
                    decorationBox = { innerTextField -> innerTextField() }
                )
            }
            if (value.isNotEmpty()) {
                CxIconButton(
                    icon = Icons.Filled.Close,
                    onClick = onClear,
                    modifier = Modifier.size(36.dp),
                    contentDescription = "清空关键词",
                    tint = CxColors.TextTertiary
                )
            }
            CxIconButton(
                icon = Icons.Filled.Search,
                onClick = { onSearch() },
                modifier = Modifier.size(36.dp),
                contentDescription = "搜索",
                tint = CxColors.Accent
            )
        }
    }
}

@Composable
private fun OverlaySectionLabel(text: String) {
    CxDotText(
        text = text,
        fontSize = 11.sp,
        color = CxColors.TextTertiary,
        chipFontSize = 10.sp,
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 14.dp, end = 14.dp, top = 8.dp, bottom = 2.dp)
    )
}

@Composable
private fun SuggestionRow(item: BaiduSuggestion, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = Icons.Filled.Search,
            contentDescription = null,
            tint = CxColors.TextTertiary,
            modifier = Modifier.size(15.dp)
        )
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = item.key,
                fontSize = 14.sp,
                color = CxColors.TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            val sub = listOf(item.city, item.district, item.address)
                .filter { it.isNotBlank() }
                .distinct()
                .joinToString(" · ")
            if (sub.isNotBlank()) {
                CxDotText(
                    text = sub,
                    fontSize = 11.sp,
                    color = CxColors.TextTertiary,
                    chipFontSize = 10.sp,
                    chipMaxLines = 1
                )
            }
        }
    }
}

@Composable
private fun SearchResultRow(item: BaiduPlace, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = Icons.Filled.LocationOn,
            contentDescription = null,
            tint = CxColors.Accent,
            modifier = Modifier.size(16.dp)
        )
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = item.displayName,
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                color = CxColors.TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (item.fullName != item.displayName) {
                Text(
                    text = item.fullName,
                    fontSize = 11.sp,
                    color = CxColors.TextSecondary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    lineHeight = 15.sp
                )
            }
            if (item.detailAddress.isNotBlank() &&
                item.detailAddress != item.fullName &&
                !item.fullName.contains(item.detailAddress)
            ) {
                Text(
                    text = item.detailAddress,
                    fontSize = 11.sp,
                    color = CxColors.TextTertiary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        Spacer(Modifier.width(8.dp))
        Text(
            text = "${item.lat}, ${item.lng}",
            fontSize = 9.sp,
            color = CxColors.TextTertiary,
            fontFamily = FontFamily.Monospace,
            maxLines = 2,
            textAlign = TextAlign.End,
            lineHeight = 12.sp
        )
    }
}

@Composable
private fun SelectedPlaceCard(
    place: BaiduPlace,
    reverseMain: BaiduPlace?,
    nearby: List<BaiduPlace>,
    onSelectChip: (BaiduPlace) -> Unit,
    onSave: () -> Unit,
    onConfirm: () -> Unit,
    onClose: () -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = CxColors.Surface,
        border = BorderStroke(1.dp, CxColors.Border)
    ) {
        Column(Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, top = 10.dp, bottom = 14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CxChip(text = "百度地图", color = CxColors.Accent)
                Spacer(Modifier.width(6.dp))
                Text(
                    text = if (place.sourceType == BaiduPlace.SOURCE_TYPE_POI) "已选地点" else "地图位置",
                    fontSize = 11.sp,
                    color = CxColors.TextTertiary,
                    modifier = Modifier.weight(1f)
                )
                CxIconButton(
                    icon = Icons.Filled.Close,
                    onClick = onClose,
                    modifier = Modifier.size(32.dp),
                    contentDescription = "取消当前选点",
                    tint = CxColors.TextTertiary
                )
            }
            Spacer(Modifier.height(4.dp))
            Text(
                text = "地点全名（回填并上传用）",
                fontSize = 11.sp,
                color = CxColors.TextTertiary
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = place.fullName,
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
                color = CxColors.TextPrimary,
                lineHeight = 22.sp
            )
            val addr = place.detailAddress.trim()
            if (addr.isNotBlank() && addr != place.fullName && !place.fullName.contains(addr)) {
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "地址：$addr",
                    fontSize = 12.sp,
                    color = CxColors.TextSecondary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    lineHeight = 16.sp
                )
            }
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Surface(
                    shape = RoundedCornerShape(4.dp),
                    color = CxColors.AccentSoft
                ) {
                    Text(
                        text = "BD-09",
                        fontSize = 10.sp,
                        color = CxColors.Accent,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp)
                    )
                }
                Spacer(Modifier.width(6.dp))
                Text(
                    text = "${place.lat}, ${place.lng}",
                    fontSize = 12.sp,
                    color = CxColors.TextSecondary,
                    fontFamily = FontFamily.Monospace,
                    modifier = Modifier.weight(1f)
                )
            }

            val chips = remember(reverseMain, nearby) {
                val list = ArrayList<BaiduPlace>()
                if (reverseMain != null) list.add(reverseMain)
                list.addAll(nearby)
                list.distinctBy { it.uid.ifBlank { it.fullName + it.lat + it.lng } }.take(8)
            }
            if (chips.size > 1) {
                Spacer(Modifier.height(10.dp))
                Text(
                    text = "附近地点（点击切换）",
                    fontSize = 11.sp,
                    color = CxColors.TextTertiary
                )
                Spacer(Modifier.height(6.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    chips.forEach { item ->
                        val active = item.uid == place.uid &&
                            item.fullName == place.fullName &&
                            item.lat == place.lat &&
                            item.lng == place.lng
                        val label = if (item.sourceType == BaiduPlace.SOURCE_TYPE_POI) {
                            item.displayName
                        } else {
                            "地图点"
                        }
                        Surface(
                            onClick = { onSelectChip(item) },
                            shape = RoundedCornerShape(16.dp),
                            color = if (active) CxColors.AccentSoft else CxColors.SurfaceHigh,
                            border = BorderStroke(1.dp, if (active) CxColors.Accent else CxColors.Border)
                        ) {
                            Text(
                                text = label,
                                fontSize = 11.sp,
                                color = if (active) CxColors.Accent else CxColors.TextSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                CxSecondaryButton(
                    text = "保存地点",
                    onClick = onSave,
                    modifier = Modifier.weight(1f),
                    icon = Icons.Filled.Star,
                    minHeight = 42.dp
                )
                CxPrimaryButton(
                    text = "确定",
                    onClick = onConfirm,
                    modifier = Modifier.weight(1f),
                    enabled = place.fullName.isNotBlank(),
                    icon = Icons.Filled.Check,
                    minHeight = 42.dp
                )
            }
        }
    }
}

private fun resolveInitialCenter(initLat: String, initLng: String, lastCenterRaw: String): Pair<LatLng, Float> {
    validChinaLatLng(initLat, initLng)?.let { return it to 16f }
    parseCenter(lastCenterRaw)?.let { return it to 13.5f }
    // 默认中心：北京故宫
    return LatLng(39.916345, 116.397155) to 12f
}

private fun validChinaLatLng(latText: String, lngText: String): LatLng? {
    val lat = latText.trim().toDoubleOrNull() ?: return null
    val lng = lngText.trim().toDoubleOrNull() ?: return null
    if (!lat.isFinite() || !lng.isFinite()) return null
    if (lat !in 3.0..54.0 || lng !in 73.0..136.0) return null
    return LatLng(lat, lng)
}

private fun parseCenter(raw: String): LatLng? {
    val parts = raw.split(",")
    if (parts.size != 2) return null
    return validChinaLatLng(parts[0], parts[1])
}

private fun BaiduPlace.toLatLng(): LatLng? {
    val la = lat.trim().toDoubleOrNull() ?: return null
    val ln = lng.trim().toDoubleOrNull() ?: return null
    if (!la.isFinite() || !ln.isFinite()) return null
    return LatLng(la, ln)
}

/** 生成蓝色水滴形定位针（顶部圆 + 底部尖 + 白色内点，带深色描边和轻微阴影）。 */
private fun createPinDescriptor(context: Context): BitmapDescriptor {
    val density = context.resources.displayMetrics.density.coerceAtLeast(1f)
    val w = (36f * density).toInt().coerceAtLeast(24)
    val h = (46f * density).toInt().coerceAtLeast(32)
    val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    val cx = w / 2f
    val cy = 17f * density
    val radius = 12.5f * density
    val tipY = h - 2f * density

    fun pinPath(r: Float, tipOffset: Float): Path = Path().apply {
        val half = r * 0.78f
        moveTo(cx - half, cy + r * 0.55f)
        lineTo(cx, tipY - tipOffset)
        lineTo(cx + half, cy + r * 0.55f)
        close()
        addCircle(cx, cy, r, Path.Direction.CW)
    }

    val shadow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = AndroidColor.parseColor("#99000000")
        style = Paint.Style.FILL
        maskFilter = BlurMaskFilter(3.5f * density, BlurMaskFilter.Blur.NORMAL)
    }
    canvas.drawCircle(cx, cy + 2.5f * density, radius + 1f * density, shadow)

    val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = AndroidColor.parseColor("#061322")
        style = Paint.Style.FILL
    }
    canvas.drawPath(pinPath(radius + 2f * density, 0f), strokePaint)

    val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = AndroidColor.parseColor("#7CB8FF")
        style = Paint.Style.FILL
    }
    canvas.drawPath(pinPath(radius, 2f * density), fillPaint)

    val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = AndroidColor.parseColor("#F8FAFC")
        style = Paint.Style.FILL
    }
    canvas.drawCircle(cx, cy, radius * 0.34f, dotPaint)

    return BitmapDescriptorFactory.fromBitmap(bitmap)
}