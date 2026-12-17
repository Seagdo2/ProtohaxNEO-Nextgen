package dev.sora.protohax.ui.overlay.menu

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.PixelFormat
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ExperimentalAnimationApi
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Feed
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.AndroidUiDispatcher
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.compositionContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.view.isInvisible
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.navigation.NavGraph
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.createGraph
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.google.accompanist.navigation.animation.AnimatedNavHost
import com.google.accompanist.navigation.animation.composable
import com.google.accompanist.navigation.animation.rememberAnimatedNavController
import dev.sora.protohax.R
import dev.sora.protohax.relay.MinecraftRelay
import dev.sora.protohax.ui.components.clickableNoRipple
import dev.sora.protohax.ui.components.screen.settings.Settings
import dev.sora.protohax.ui.navigation.PHaxRoute
import dev.sora.protohax.ui.overlay.MyLifecycleOwner
import dev.sora.protohax.ui.overlay.OverlayManager
import dev.sora.protohax.ui.overlay.menu.tabs.CheatCategoryTab
import dev.sora.protohax.ui.overlay.menu.tabs.HudCategoryTab
import dev.sora.protohax.ui.overlay.menu.tabs.ConfigTab
import dev.sora.protohax.ui.theme.MyApplicationTheme
import dev.sora.relay.cheat.module.CheatCategory
import dev.sora.relay.cheat.module.CheatModule
import dev.sora.relay.cheat.module.EventModuleToggle
import dev.sora.relay.game.event.EventHook
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.launch

class ConfigureMenu(private val overlayManager: OverlayManager) {

//	val hasDisplay: Boolean
//		get() = menuLayout != null

	private var menuLayout: View? = null
	private val lifecycleOwner = MyLifecycleOwner()
	private val viewModelStore = ViewModelStore()
	private val recomposer: Recomposer
	private val composeScope: CoroutineScope

	private var firstRun = true

	var visibility = false
		set(value) {
			if (field != value) {
				listeners.forEach {
					it(value)
				}
				field = value
			}
		}

	private val listeners = mutableListOf<(Boolean) -> Unit>()

	init {
		lifecycleOwner.performRestore(null)

		val coroutineContext = AndroidUiDispatcher.CurrentThread
		composeScope = CoroutineScope(coroutineContext)
		recomposer = Recomposer(coroutineContext)
	}

	@OptIn(ExperimentalCoroutinesApi::class, ExperimentalAnimationApi::class)
	@SuppressLint("ClickableViewAccessibility")
	fun display(wm: WindowManager, ctx: Context) {
		// v1.4.5: 菜单打开时窗口覆盖全屏以截获所有触摸：点击菜单面板外任意位置关闭菜单，且该触摸不会穿透到游戏。
		// 菜单隐藏时通过 FLAG_NOT_TOUCHABLE + INVISIBLE 继续透传，不影响入口图标/快捷键与边玩游戏边操作悬浮窗。
		// 菜单面板本身仍按屏幕 86% x 90% 居中显示（在 Compose 外层 Box 内约束）。
		val params = WindowManager.LayoutParams(
			WindowManager.LayoutParams.MATCH_PARENT,
			WindowManager.LayoutParams.MATCH_PARENT,
			WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
			WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
				WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
				WindowManager.LayoutParams.FLAG_SPLIT_TOUCH or
				WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
				WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
			PixelFormat.TRANSLUCENT
		)
		params.gravity = Gravity.TOP or Gravity.START
		params.x = 0
		params.y = 0

		val composeView = ComposeView(ctx)
		// 初始菜单是隐藏的：窗口必须透明且不拦截任何触摸/焦点，避免盖住入口图标和主界面。
		composeView.visibility = View.INVISIBLE
		composeView.setContent {
			MyApplicationTheme(
				isActivity = false
			) {
				val displayState = displayState(wm, params)

				// states to remember
				val modules = moduleState()
				val expandModules = remember { mutableStateListOf<CheatModule>() }
				val navController = rememberAnimatedNavController()
				val navGraph = remember {
					val categories = CheatCategory.values()
					navController.createGraph(categories[0].choiceName) {
						composable(PHaxRoute.CONFIG) {
							Box(modifier = Modifier.fillMaxSize()) {
								ConfigTab()
							}
						}
						categories.forEach { category ->
							composable(category.choiceName) {
								Box(modifier = Modifier.fillMaxSize()) {
									if (category == CheatCategory.HUD) {
										HudCategoryTab(overlayManager)
									} else {
										CheatCategoryTab(category, modules, expandModules, overlayManager)
									}
								}
							}
						}
					}
				}
				val scrollState = rememberScrollState()

				// 全屏透明层：点击菜单面板以外的任意位置都会关闭菜单，并消费该触摸不传给下层游戏。
				Box(
					modifier = Modifier
						.fillMaxSize()
						.clickableNoRipple { visibility = false },
					contentAlignment = Alignment.Center
				) {
					AnimatedVisibility(
						visible = displayState.value,
						enter = fadeIn() + scaleIn(initialScale = 0.5f),
						exit = fadeOut() + scaleOut(targetScale = 0.5f)
					) {
						// 菜单面板保持屏幕 86% x 90% 居中；Content 自身的 Card 会消费面板内触摸。
						Box(
							modifier = Modifier
								.fillMaxWidth(0.86f)
								.fillMaxHeight(0.90f)
						) {
							Content(navController, navGraph, scrollState)
						}
					}
				}
			}
		}

		// Trick The ComposeView into thinking we are tracking lifecycle
		lifecycleOwner.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
		composeView.setViewTreeLifecycleOwner(lifecycleOwner)
		composeView.setViewTreeViewModelStoreOwner(object : ViewModelStoreOwner {
			override val viewModelStore: ViewModelStore
				get() = this@ConfigureMenu.viewModelStore
		})
		composeView.setViewTreeSavedStateRegistryOwner(lifecycleOwner)
		composeView.compositionContext = recomposer
		if (firstRun) {
			composeScope.launch {
				recomposer.runRecomposeAndApplyChanges()
			}
			firstRun = false
		}

		wm.addView(composeView, params)
		menuLayout = composeView
	}

	fun destroy(wm: WindowManager) {
		val layout = menuLayout ?: return
		menuLayout = null
		runCatching { wm.removeView(layout) }
	}

	private fun NavHostController.safeNavigate(dst: String) {
		navigate(dst) {
			// Pop up to the start destination of the graph to
			// avoid building up a large stack of destinations
			// on the back stack as users select items
			popUpTo(graph.findStartDestination().id) {
				saveState = true
			}
			// Avoid multiple copies of the same destination when
			// reselecting the same item
			launchSingleTop = true
			// Restore state when reselecting a previously selected item
			restoreState = true
		}
	}

	@OptIn(ExperimentalAnimationApi::class)
	@Composable
	private fun Content(navController: NavHostController, navGraph: NavGraph, scrollState: ScrollState) {
		Card(
			colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
			modifier = Modifier
				.fillMaxSize()
				.clickableNoRipple { }
		) {
			Row {
				val categories = CheatCategory.values()
				val icons = mapOf(CheatCategory.COMBAT to painterResource(id = R.drawable.mdi_swords), CheatCategory.MOVEMENT to painterResource(id = R.drawable.mdi_sprint),
					CheatCategory.VISUAL to painterResource(id = R.drawable.mdi_view_in_ar), CheatCategory.MISC to painterResource(id = R.drawable.mdi_list_alt),
					CheatCategory.LUMINA to painterResource(id = R.drawable.mdi_lumina), CheatCategory.SOLSTICE to painterResource(id = R.drawable.mdi_solstice),
					CheatCategory.HUD to painterResource(id = R.drawable.mdi_hud))

				val navBackStackEntry by navController.currentBackStackEntryAsState()
				val selectedDestination = navBackStackEntry?.destination?.route ?: categories[0].choiceName

				NavigationRail(
					containerColor = MaterialTheme.colorScheme.surface,
					modifier = Modifier
						.fillMaxHeight()
						.verticalScroll(scrollState)
				) {
					Spacer(Modifier.weight(1f))
					categories.forEach { item ->
						NavigationRailItem(
							icon = { Icon(painter = icons[item]!!, contentDescription = item.choiceName) },
							label = { Text(if(MinecraftRelay.chineseMode) item.chinese else item.choiceName) },
							selected = selectedDestination == item.choiceName,
							onClick = { navController.safeNavigate(item.choiceName) }
						)
					}
					NavigationRailItem(
						icon = { Icon(Icons.Outlined.Feed, contentDescription = stringResource(id = R.string.tab_configs)) },
						label = { Text(stringResource(id = R.string.tab_configs)) },
						selected = selectedDestination == PHaxRoute.CONFIG,
						onClick = { navController.safeNavigate(PHaxRoute.CONFIG) }
					)
					Spacer(Modifier.weight(1f))
				}

				Box(modifier = Modifier.fillMaxSize()) {
					Card(modifier = Modifier.fillMaxSize(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
						val stack = categories.map { it.choiceName }.toMutableSet().also {
							it.add(PHaxRoute.CONFIG)
						}
						AnimatedNavHost(
							navController = navController,
							graph = navGraph,
							enterTransition = {
								if (stack.indexOf(this.initialState.destination.route ?: "") > stack.indexOf(this.targetState.destination.route ?: "")) {
									slideInVertically { -it / 2 } + fadeIn()
								} else {
									slideInVertically { it / 2 } + fadeIn()
								}
							},
							exitTransition = {
								if (stack.indexOf(this.initialState.destination.route ?: "") > stack.indexOf(this.targetState.destination.route ?: "")) {
									slideOutVertically { it / 2 } + fadeOut()
								} else {
									slideOutVertically { -it / 2 } + fadeOut()
								}
							}
						)
					}
					if (selectedDestination == CheatCategory.HUD.choiceName) {
						IconButton(
							onClick = {
								visibility = false
								overlayManager.startHudEditMode()
							},
							modifier = Modifier
								.align(Alignment.BottomEnd)
								.padding(12.dp)
						) {
							Icon(
								imageVector = Icons.Outlined.Edit,
								contentDescription = "HUD Edit",
								tint = MaterialTheme.colorScheme.onSecondaryContainer
							)
						}
					}
				}
			}
		}
	}

	@ExperimentalCoroutinesApi
	@Composable
	private fun moduleState(): SnapshotStateMap<CheatModule, Boolean> {
		val stateMap = remember { mutableStateMapOf<CheatModule, Boolean>() }

		LaunchedEffect(Unit) {
			callbackFlow {
				val listener = EventHook(EventModuleToggle::class.java, handler = {
					trySend(it)
				})

				MinecraftRelay.session.eventManager.register(listener)

				MinecraftRelay.moduleManager.modules.forEach { module ->
					stateMap[module] = module.state
				}

				// Remove callback when not used
				awaitClose {
					MinecraftRelay.session.eventManager.removeHandler(listener)
				}
			}.collect {
				if (it.module.canToggle) {
					stateMap[it.module] = it.targetState
				}
			}
		}

		return stateMap
	}

	@ExperimentalCoroutinesApi
	@Composable
	private fun displayState(wm: WindowManager, params: WindowManager.LayoutParams): State<Boolean> {
		// Creates a State<ConnectionState> with current connectivity state as initial value
		return produceState(initialValue = visibility) {
			// In a coroutine, can make suspend calls
			observeStateAsFlow().collect {
				value = it
				menuLayout?.let { l ->
					params.flags = if (it) {
						// 显示时去掉 NOT_TOUCH_MODAL：全屏模态截获面板外触摸用于关闭菜单，游戏不会收到这次点击。
						WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
							WindowManager.LayoutParams.FLAG_SPLIT_TOUCH or
							WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
					} else {
						WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
							WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
							WindowManager.LayoutParams.FLAG_SPLIT_TOUCH or
							WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
							WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
					}
					// 隐藏时 View 始终 INVISIBLE，避免透明窗口在 Android 12+ 拦截下层游戏触摸。
					l.isInvisible = !it
					runCatching { wm.updateViewLayout(l, params) }
				}
				overlayManager.toggleRenderLayerViewVisibility(!it)
			}
		}
	}

	@ExperimentalCoroutinesApi
	private fun observeStateAsFlow() = callbackFlow {
		val listener: (Boolean) -> Unit = {
			trySend(it)
		}
		listeners.add(listener)

		// Set current state
		trySend(visibility)

		// Remove callback when not used
		awaitClose {
			listeners.remove(listener)
		}
	}
}
