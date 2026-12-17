package dev.sora.protohax.ui.components.screen

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.ManagedActivityResultLauncher
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.ActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.accompanist.drawablepainter.rememberDrawablePainter
import dev.sora.protohax.BuildConfig
import dev.sora.protohax.MyApplication
import dev.sora.protohax.MyApplication.Companion.overlayManager
import dev.sora.protohax.R
import dev.sora.protohax.relay.RelayConfig
import dev.sora.protohax.relay.service.AppService
import dev.sora.protohax.ui.activities.AppPickerActivity
import dev.sora.protohax.ui.activities.MainActivity
import dev.sora.protohax.ui.components.AppIcon
import dev.sora.protohax.ui.components.CardLoginAlert
import dev.sora.protohax.ui.components.HyperlinkText
import dev.sora.protohax.ui.components.PHaxAppBar
import dev.sora.protohax.ui.navigation.PHaxTopLevelDestination
import dev.sora.protohax.util.ContextUtils.getApplicationName
import dev.sora.protohax.util.ContextUtils.getPackageInfo
import dev.sora.protohax.util.ContextUtils.isAppExists
import dev.sora.protohax.util.ContextUtils.toast
import dev.sora.protohax.util.NavigationType
import dev.sora.protohax.util.SoundUtils
import dev.sora.relay.game.GameSession
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private fun getTargetPackage(ctx: Context): String {
    return MainActivity.targetPackage.let {
        if(ctx.packageManager.isAppExists(it)) it else {
            MainActivity.targetPackage = ""
            ""
        }
    }
}

@Composable
fun DashboardScreen(
    navigationType: NavigationType,
    connectionState: State<Boolean>,
    navigateToTopLevelDestination: (PHaxTopLevelDestination) -> Unit
) {
    val ctx = LocalContext.current
    val menuCreate = remember { mutableStateOf(false) }
    val dialogAbout = remember { mutableStateOf(false) }
    val applicationSelected = remember { mutableStateOf(getTargetPackage(ctx)) }
    val pickAppActivityLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        applicationSelected.value = getTargetPackage(ctx)
    }
    val serverHost = remember { mutableStateOf(RelayConfig.host(ctx)) }
    val serverPort = remember { mutableStateOf(RelayConfig.port(ctx).toString()) }

    MenuDashboard(menuCreate, dialogAbout)
    DialogAbout(dialogAbout)

    PHaxAppBar(
        title = stringResource(id = R.string.app_name),
        navigationType = navigationType,
        actions = {
            IconButton(onClick = { menuCreate.value = true }) {
                Icon(
                    imageVector = Icons.Default.MoreVert,
                    contentDescription = stringResource(id = R.string.dashboard_more)
                )
            }
        }
    ) {
        Column(
            modifier = Modifier
                .padding(it)
                .verticalScroll(rememberScrollState())
                .padding(bottom = 96.dp)
        ) {
            CardLoginAlert(navigateToTopLevelDestination)
            CardServerConfig(serverHost, serverPort)
            CardCurrentApplication(applicationSelected, pickAppActivityLauncher)
        }
    }

    BottomFloatingActionButton(connectionState, applicationSelected, pickAppActivityLauncher)
}

@Composable
private fun BottomFloatingActionButton(
    connectionState: State<Boolean>,
    applicationSelected: State<String>,
    pickAppActivityLauncher: ManagedActivityResultLauncher<Intent, ActivityResult>
) {
    val mContext = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    // 点击后立即进入“启动中/运行中”视觉状态，服务回调到达后再以真实状态为准。
    val startRequested = remember { mutableStateOf(false) }
    val isRunning = connectionState.value || startRequested.value

    LaunchedEffect(connectionState.value, startRequested.value) {
        if (connectionState.value) {
            startRequested.value = false
        } else if (startRequested.value) {
            delay(1500)
            if (!connectionState.value) startRequested.value = false
        }
    }

    fun connectRelay() {
        // 必须使用显式组件 Intent：AppService 已改为普通 Service 且 exported=false，
        // 旧的隐式 action + setPackage 无法解析到没有 intent-filter 的 Service，导致点击无任何反应。
        val intent = Intent(mContext, AppService::class.java).setAction(AppService.ACTION_START)
        try {
            val component = mContext.startForegroundService(intent)
            if (component == null) {
                mContext.toast("无法启动中继服务")
                startRequested.value = false
                return
            }
            startRequested.value = true
        } catch (t: Throwable) {
            startRequested.value = false
            mContext.toast(t.message ?: t.javaClass.simpleName)
            return
        }

        scope.launch {
            val result = snackbarHostState.showSnackbar(
                message = mContext.getString(R.string.mitm_connected, RelayConfig.LAN_PORT),
                actionLabel = if (applicationSelected.value.isNotEmpty()) mContext.getString(R.string.mitm_connected_launch) else null,
                duration = SnackbarDuration.Long
            )
            if (result == SnackbarResult.ActionPerformed && applicationSelected.value.isNotEmpty()) {
                val intent1 = mContext.packageManager.getLaunchIntentForPackage(applicationSelected.value)
                if (intent1 != null) mContext.startActivity(intent1)
            }
        }
    }

    fun disconnectRelay() {
        val intent = Intent(mContext, AppService::class.java).setAction(AppService.ACTION_STOP)
        try {
            mContext.startService(intent)
        } catch (t: Throwable) {
            mContext.toast(t.message ?: t.javaClass.simpleName)
        }
        startRequested.value = false

        scope.launch {
            snackbarHostState.showSnackbar(
                message = mContext.getString(R.string.mitm_disconnected),
                duration = SnackbarDuration.Short
            )
        }
    }

    val overlayRequestLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (Settings.canDrawOverlays(mContext)) {
            connectRelay()
        }
    }

    val batteryRequestLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        connectRelay()
    }

    fun needsBatteryWhitelistRequest(): Boolean {
        val pm = mContext.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return false
        if (pm.isIgnoringBatteryOptimizations(mContext.packageName)) return false
        val prefs = mContext.getSharedPreferences("protohax_ui", Context.MODE_PRIVATE)
        return !prefs.getBoolean("battery_opt_prompted_v137", false)
    }

    fun checkConfigAndStart() {
        if (!RelayConfig.isConfigured(mContext)) {
            scope.launch {
                snackbarHostState.showSnackbar(
                    message = mContext.getString(R.string.relay_need_server),
                    duration = SnackbarDuration.Short
                )
            }
            return
        }
        if (!Settings.canDrawOverlays(mContext)) {
            mContext.toast(R.string.request_overlay)
            overlayRequestLauncher.launch(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION))
        } else if (needsBatteryWhitelistRequest()) {
            // 开启 VPN/加速器时系统极易清理后台；申请忽略电池优化，避免 TCP 19132 前端和中继服务被冻结/杀死。
            mContext.getSharedPreferences("protohax_ui", Context.MODE_PRIVATE)
                .edit().putBoolean("battery_opt_prompted_v137", true).apply()
            try {
                batteryRequestLauncher.launch(
                    Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${mContext.packageName}"))
                )
            } catch (t: Throwable) {
                connectRelay()
            }
        } else {
            connectRelay()
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        SnackbarHost(
            snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(0.dp, 70.dp)
        )

        ExtendedFloatingActionButton(
            onClick = {
                if (AppService.isActive || connectionState.value) {
                    disconnectRelay()
                } else {
                    checkConfigAndStart()
                }
            },
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(16.dp),
            elevation = FloatingActionButtonDefaults.elevation(0.dp, 0.dp, 0.dp, 0.dp),
            containerColor = if (isRunning) MaterialTheme.colorScheme.tertiaryContainer else MaterialTheme.colorScheme.primaryContainer,
            contentColor = if (isRunning) MaterialTheme.colorScheme.onTertiaryContainer else MaterialTheme.colorScheme.onPrimaryContainer
        ) {
            Icon(
                painter = painterResource(id = R.drawable.notification_icon),
                contentDescription = stringResource(id = if (isRunning) R.string.dashboard_fab_running else R.string.dashboard_fab_connect),
            )
            Spacer(modifier = Modifier.size(8.dp, 0.dp))
            Text(
                text = stringResource(id = if (isRunning) R.string.dashboard_fab_running else R.string.dashboard_fab_connect),
                textAlign = TextAlign.Center
            )
        }
    }
}

@Composable
private fun MenuDashboard(state: MutableState<Boolean>, aboutState: MutableState<Boolean>) {
    Box(
        modifier = Modifier
			.fillMaxSize()
			.wrapContentSize(Alignment.TopEnd)
			.padding(12.dp, 0.dp),
        contentAlignment = Alignment.TopEnd
    ) {
        DropdownMenu(
            expanded = state.value,
            onDismissRequest = { state.value = false }
        ) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.dashboard_about)) },
                onClick = { aboutState.value = true }
            )
        }
    }
}

@Composable
private fun DialogAbout(state: MutableState<Boolean>) {
    if (state.value) {
        AlertDialog(
            icon = { AppIcon() },
            onDismissRequest = { state.value = false },
            title = { Text(stringResource(R.string.app_name)) },
            text = {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = BuildConfig.VERSION_NAME,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth()
                    )
                    val hyperlinks = mutableMapOf(
                        "GPLv3" to "https://www.gnu.org/licenses/gpl-3.0.en.html",
                        "BiliBili" to "https://space.bilibili.com/384053269"
                    )
                    Spacer(modifier = Modifier.size(12.dp))
                    HyperlinkText(
                        fullText = stringResource(R.string.dashboard_about_info, formatArgs = hyperlinks.keys.toTypedArray()),
                        hyperLinks = hyperlinks,
                        textStyle = TextStyle(
                            textAlign = TextAlign.Center,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        ),
                        linkTextColor = MaterialTheme.colorScheme.primary,
                        linkTextDecoration = TextDecoration.Underline,
                        linkTextFontWeight = FontWeight.Bold
                    )
                }
            },
            confirmButton = {}
        )
    }
}


@Composable
private fun CardServerConfig(
    host: MutableState<String>,
    port: MutableState<String>
) {
    val ctx = LocalContext.current
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(18.dp, 0.dp, 18.dp, 10.dp)
    ) {
        Column(modifier = Modifier.padding(15.dp)) {
            Text(
                stringResource(R.string.relay_server_title),
                color = MaterialTheme.colorScheme.onBackground,
                fontWeight = FontWeight.Bold
            )
            Spacer(modifier = Modifier.size(0.dp, 6.dp))
            OutlinedTextField(
                value = host.value,
                onValueChange = {
                    host.value = it
                    RelayConfig.setHost(ctx, it)
                },
                label = { Text(stringResource(R.string.relay_server_host)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(modifier = Modifier.size(0.dp, 4.dp))
            OutlinedTextField(
                value = port.value,
                onValueChange = {
                    val digits = it.filter(Char::isDigit).take(5)
                    port.value = digits
                    RelayConfig.setPort(ctx, digits)
                },
                label = { Text(stringResource(R.string.relay_server_port)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(modifier = Modifier.size(0.dp, 6.dp))
            Text(
                stringResource(R.string.relay_lan_hint, RelayConfig.LAN_PORT),
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CardCurrentApplication(
	applicationSelected: MutableState<String>,
	pickAppActivityLauncher: ManagedActivityResultLauncher<Intent, ActivityResult>
) {
	val ctx = LocalContext.current

	Card(
		modifier = Modifier
			.fillMaxWidth()
			.padding(18.dp, 10.dp),
		onClick = {
			pickAppActivityLauncher.launch(Intent(ctx, AppPickerActivity::class.java))
		}
	) {
		Column(
			modifier = Modifier.padding(15.dp)
		) {
			Text(
				stringResource(if (applicationSelected.value.isEmpty()) R.string.dashboard_select_application else R.string.dashboard_selected_application),
				color = MaterialTheme.colorScheme.onBackground
			)
			Spacer(modifier = Modifier.size(0.dp, 8.dp))
			if (applicationSelected.value.isEmpty()) {
				Text(
					stringResource(R.string.dashboard_no_application),
					fontSize = 14.sp,
					color = MaterialTheme.colorScheme.onBackground
				)
			} else {
				val lineHeight = 14.sp
				Row(verticalAlignment = Alignment.CenterVertically) {
					Image(
						painter = rememberDrawablePainter(ctx.packageManager.getApplicationIcon(applicationSelected.value)),
						contentDescription = applicationSelected.value,
						modifier = Modifier
							.size(with(LocalDensity.current) { lineHeight.toDp() } + 6.dp)
							.clip(CircleShape)
					)
					Spacer(modifier = Modifier.size(6.dp, 0.dp))
					Text(
						"${ctx.packageManager.getApplicationName(applicationSelected.value)} (${applicationSelected.value})",
						fontSize = lineHeight,
						color = MaterialTheme.colorScheme.onBackground,
						maxLines = 1,
						overflow = TextOverflow.Ellipsis,
						fontWeight = FontWeight.Bold
					)
				}
				Spacer(modifier = Modifier.size(0.dp, 6.dp))
				Text(
					stringResource(
						R.string.dashboard_current_version,
						ctx.packageManager.getPackageInfo(applicationSelected.value).versionName
					),
					fontSize = lineHeight,
					color = MaterialTheme.colorScheme.onBackground
				)
				Text(
					stringResource(R.string.dashboard_recommended_version, GameSession.RECOMMENDED_VERSION),
					fontSize = lineHeight,
					color = MaterialTheme.colorScheme.onBackground
				)
				Text(
					stringResource(R.string.dashboard_core_version, GameSession.CORE_VERSION),
					fontSize = lineHeight,
					color = MaterialTheme.colorScheme.onBackground
				)
				Text(
					stringResource(R.string.dashboard_core, GameSession.CORE),
					fontSize = lineHeight,
					color = MaterialTheme.colorScheme.onBackground
				)
			}
		}
	}
}

